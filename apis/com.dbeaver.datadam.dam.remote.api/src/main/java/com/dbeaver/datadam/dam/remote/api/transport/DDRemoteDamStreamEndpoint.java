/*
 * DBeaver - Universal Database Manager
 * Copyright (C) 2010-2026 DBeaver Corp
 *
 * All Rights Reserved.
 *
 * NOTICE:  All information contained herein is, and remains
 * the property of DBeaver Corp and its suppliers, if any.
 * The intellectual and technical concepts contained
 * herein are proprietary to DBeaver Corp and its suppliers
 * and may be covered by U.S. and Foreign Patents,
 * patents in process, and are protected by trade secret or copyright law.
 * Dissemination of this information or reproduction of this material
 * is strictly forbidden unless prior written permission is obtained
 * from DBeaver Corp.
 */
package com.dbeaver.datadam.dam.remote.api.transport;

import com.dbeaver.datadam.dam.remote.api.model.DDRemoteDamMessage;
import com.dbeaver.datadam.dam.remote.api.transport.DDRemoteDamStreamProtocol.Chunk;
import com.dbeaver.datadam.dam.remote.api.transport.DDRemoteDamStreamProtocol.Command;
import com.dbeaver.datadam.dam.remote.api.transport.DDRemoteDamStreamProtocol.Control;
import org.jkiss.code.NotNull;
import org.jkiss.utils.IOUtils;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

public final class DDRemoteDamStreamEndpoint implements DDRemoteDamStreams {
    private static final Duration PULL_TIMEOUT = Duration.ofMinutes(5);
    private static final Duration CHUNK_TIMEOUT = Duration.ofMinutes(1);

    private final Function<DDRemoteDamMessage, CompletionStage<Void>> messages;
    private final Function<ByteBuffer, CompletionStage<Void>> frames;
    private final int maxStreams;
    private final Duration pullTimeout;
    private final Map<UUID, Source> sources = new ConcurrentHashMap<>();
    private final Map<UUID, BlockingQueue<CompletableFuture<ByteBuffer>>> reads = new ConcurrentHashMap<>();

    public DDRemoteDamStreamEndpoint(
        @NotNull Function<DDRemoteDamMessage, CompletionStage<Void>> messages,
        @NotNull Function<ByteBuffer, CompletionStage<Void>> frames,
        int maxStreams
    ) {
        this(messages, frames, maxStreams, PULL_TIMEOUT);
    }

    DDRemoteDamStreamEndpoint(
        @NotNull Function<DDRemoteDamMessage, CompletionStage<Void>> messages,
        @NotNull Function<ByteBuffer, CompletionStage<Void>> frames,
        int maxStreams,
        @NotNull Duration pullTimeout
    ) {
        this.messages = messages;
        this.frames = frames;
        this.maxStreams = maxStreams;
        this.pullTimeout = pullTimeout;
    }

    @Override
    @NotNull
    public UUID publish(@NotNull InputStream input) {
        synchronized (sources) {
            if (sources.size() < maxStreams) {
                return new Source(input).publish();
            }
        }
        IOUtils.close(input);
        throw new IllegalStateException("Too many active streams");
    }

    @Override
    @NotNull
    public InputStream open(@NotNull UUID streamId) {
        return new Incoming(streamId);
    }

    @Override
    public void discard(@NotNull UUID streamId) {
        if (drop(streamId)) {
            send(Command.ABORT, streamId);
        }
    }

    public void receive(@NotNull Control control) {
        UUID id = control.streamId();
        switch (control.command()) {
            case PULL -> pulled(id);
            case END -> deliver(id, CompletableFuture.completedFuture(ByteBuffer.allocate(0)));
            case ABORT -> {
                drop(id);
                deliver(id, CompletableFuture.failedFuture(new IOException("Stream was aborted by the peer")));
            }
            default -> throw new IllegalStateException("Unknown stream command");
        }
    }

    public void receive(@NotNull Chunk chunk) {
        deliver(chunk.streamId(), CompletableFuture.completedFuture(chunk.data()));
    }

    public void reset() {
        sources.keySet().forEach(this::drop);
        reads.values().forEach(replies -> fail(replies, "Connection is closed"));
    }

    private void pulled(@NotNull UUID id) {
        var source = sources.get(id);
        if (source == null) {
            send(Command.ABORT, id);
            return;
        }
        if (source.pull()) {
            Thread.startVirtualThread(() -> serve(id, source));
        }
    }

    private void serve(@NotNull UUID id, @NotNull Source source) {
        try {
            do {
                byte[] data = source.input.readNBytes(DDRemoteDamStreamProtocol.MAX_CHUNK_BYTES);
                if (sources.get(id) != source) {
                    return;
                }
                if (data.length == 0) {
                    send(Command.END, id);
                    drop(id);
                    return;
                }
                frames.apply(DDRemoteDamStreamProtocol.encodeChunk(id, data)).toCompletableFuture().join();
            } while (source.chunkSent());
        } catch (IOException | RuntimeException e) {
            discard(id);
        }
    }

    private void deliver(@NotNull UUID id, @NotNull CompletableFuture<ByteBuffer> reply) {
        var replies = reads.get(id);
        if (replies != null) {
            replies.offer(reply);
        }
    }

    private static void fail(@NotNull BlockingQueue<CompletableFuture<ByteBuffer>> replies, @NotNull String reason) {
        replies.clear();
        replies.offer(CompletableFuture.failedFuture(new IOException(reason)));
    }

    private boolean drop(@NotNull UUID id) {
        Source source;
        synchronized (sources) {
            source = sources.remove(id);
        }
        if (source == null) {
            return false;
        }
        source.stopWaiting();
        IOUtils.close(source.input);
        return true;
    }

    @NotNull
    private CompletionStage<Void> send(@NotNull Command command, @NotNull UUID id) {
        return messages.apply(DDRemoteDamStreamProtocol.encode(command, id));
    }

    private final class Source {
        private final UUID id = UUID.randomUUID();
        private final InputStream input;
        private CompletableFuture<Void> waiting;
        private int pulls;

        private Source(@NotNull InputStream input) {
            this.input = input;
        }

        @NotNull
        private synchronized UUID publish() {
            sources.put(id, this);
            waitForPull();
            return id;
        }

        private synchronized boolean pull() {
            if (pulls == 0 && !waiting.complete(null)) {
                return false;
            }
            if (pulls > DDRemoteDamStreamProtocol.WINDOW) {
                return false;
            }
            pulls++;
            return pulls == 1;
        }

        private synchronized boolean chunkSent() {
            if (sources.get(id) != this) {
                return false;
            }
            if (--pulls > 0) {
                return true;
            }
            waitForPull();
            return false;
        }

        private void waitForPull() {
            waiting = new CompletableFuture<>();
            waiting.orTimeout(pullTimeout.toNanos(), TimeUnit.NANOSECONDS).exceptionallyAsync(timeout -> {
                discard(id);
                return null;
            });
        }

        private synchronized void stopWaiting() {
            waiting.complete(null);
        }
    }

    private final class Incoming extends InputStream {
        private final UUID id;
        private final BlockingQueue<CompletableFuture<ByteBuffer>> replies =
            new LinkedBlockingQueue<>(DDRemoteDamStreamProtocol.WINDOW + 1);
        private ByteBuffer chunk = ByteBuffer.allocate(0);
        private boolean ended;

        private Incoming(@NotNull UUID id) {
            this.id = id;
        }

        @Override
        public int read() throws IOException {
            byte[] single = new byte[1];
            return read(single, 0, 1) < 0 ? -1 : Byte.toUnsignedInt(single[0]);
        }

        @Override
        public int read(@NotNull byte[] bytes, int offset, int length) throws IOException {
            if (length == 0) {
                return 0;
            }
            if (!ended && !chunk.hasRemaining()) {
                chunk = pull();
                ended = !chunk.hasRemaining();
            }
            if (ended) {
                return -1;
            }
            int count = Math.min(length, chunk.remaining());
            chunk.get(bytes, offset, count);
            return count;
        }

        @Override
        public void close() {
            if (!ended) {
                send(Command.ABORT, id);
                reads.remove(id);
                fail(replies, "Stream is closed");
            }
        }

        @NotNull
        private ByteBuffer pull() throws IOException {
            if (reads.putIfAbsent(id, replies) == null) {
                for (int i = 0; i < DDRemoteDamStreamProtocol.WINDOW; i++) {
                    request();
                }
            }
            try {
                var reply = replies.poll(CHUNK_TIMEOUT.toNanos(), TimeUnit.NANOSECONDS);
                if (reply == null) {
                    abandon();
                    throw new IOException("Timed out waiting for a stream chunk");
                }
                var data = reply.get();
                if (data.hasRemaining()) {
                    request();
                } else {
                    reads.remove(id);
                }
                return data;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                abandon();
                throw new InterruptedIOException("Interrupted while reading a stream");
            } catch (ExecutionException e) {
                reads.remove(id);
                throw new IOException("Could not read a stream", e.getCause());
            }
        }

        private void request() {
            send(Command.PULL, id).whenComplete((ignored, failure) -> {
                if (failure != null) {
                    replies.offer(CompletableFuture.failedFuture(failure));
                }
            });
        }

        private void abandon() {
            send(Command.ABORT, id);
            reads.remove(id);
        }
    }
}
