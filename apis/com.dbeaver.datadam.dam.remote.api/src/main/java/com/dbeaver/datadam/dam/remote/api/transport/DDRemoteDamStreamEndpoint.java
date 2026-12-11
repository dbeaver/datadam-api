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
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

/** Streams of one connection: serves the published sources to the peer and reads the sources the peer publishes. */
public final class DDRemoteDamStreamEndpoint implements DDRemoteDamStreams {
    private static final Duration CLAIM_TIMEOUT = Duration.ofMinutes(5);
    private static final Duration CHUNK_TIMEOUT = Duration.ofMinutes(1);

    private final Function<DDRemoteDamMessage, CompletionStage<Void>> messages;
    private final Function<ByteBuffer, CompletionStage<Void>> frames;
    private final int maxStreams;
    private final Map<UUID, Source> sources = new ConcurrentHashMap<>();
    private final Map<UUID, BlockingQueue<CompletableFuture<ByteBuffer>>> reads = new ConcurrentHashMap<>();

    public DDRemoteDamStreamEndpoint(
        @NotNull Function<DDRemoteDamMessage, CompletionStage<Void>> messages,
        @NotNull Function<ByteBuffer, CompletionStage<Void>> frames,
        int maxStreams
    ) {
        this.messages = messages;
        this.frames = frames;
        this.maxStreams = maxStreams;
    }

    @Override
    @NotNull
    public UUID publish(@NotNull InputStream input) {
        if (sources.size() >= maxStreams) {
            close(input);
            throw new IllegalStateException("Too many active streams");
        }
        var id = UUID.randomUUID();
        var claim = new CompletableFuture<Void>();
        sources.put(id, new Source(input, claim, new AtomicInteger()));
        claim.orTimeout(CLAIM_TIMEOUT.toNanos(), TimeUnit.NANOSECONDS).whenComplete((ignored, timeout) -> {
            if (timeout != null) {
                drop(id);
            }
        });
        return id;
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
        }
    }

    public void receive(@NotNull Chunk chunk) {
        deliver(chunk.streamId(), CompletableFuture.completedFuture(chunk.data()));
    }

    /** Closes the published sources and fails the pending reads once the connection is gone. */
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
        source.claim().complete(null);
        var pulls = source.pulls();
        if (pulls.get() <= DDRemoteDamStreamProtocol.WINDOW && pulls.getAndIncrement() == 0) {
            Thread.startVirtualThread(() -> serve(id, source));
        }
    }

    private void serve(@NotNull UUID id, @NotNull Source source) {
        try {
            do {
                byte[] data = source.input().readNBytes(DDRemoteDamStreamProtocol.MAX_CHUNK_BYTES);
                if (sources.get(id) != source) {
                    return;
                }
                if (data.length == 0) {
                    send(Command.END, id);
                    drop(id);
                    return;
                }
                frames.apply(DDRemoteDamStreamProtocol.encodeChunk(id, data));
            } while (source.pulls().decrementAndGet() > 0);
        } catch (IOException | RuntimeException e) {
            if (drop(id)) {
                send(Command.ABORT, id);
            }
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
        var source = sources.remove(id);
        if (source == null) {
            return false;
        }
        source.claim().complete(null);
        close(source.input());
        return true;
    }

    @NotNull
    private CompletionStage<Void> send(@NotNull Command command, @NotNull UUID id) {
        return messages.apply(DDRemoteDamStreamProtocol.encode(command, id));
    }

    private static void close(@NotNull InputStream input) {
        try {
            input.close();
        } catch (IOException ignored) {
            // Nothing can be done with a source that is being discarded.
        }
    }

    private record Source(@NotNull InputStream input, @NotNull CompletableFuture<Void> claim, @NotNull AtomicInteger pulls) {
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
