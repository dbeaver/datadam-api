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

import com.dbeaver.datadam.dam.remote.api.transport.DDRemoteDamStreamProtocol.Cancel;
import com.dbeaver.datadam.dam.remote.api.transport.DDRemoteDamStreamProtocol.Chunk;
import com.dbeaver.datadam.dam.remote.api.transport.DDRemoteDamStreamProtocol.Credit;
import com.dbeaver.datadam.dam.remote.api.transport.DDRemoteDamStreamProtocol.End;
import com.dbeaver.datadam.dam.remote.api.transport.DDRemoteDamStreamProtocol.Error;
import com.dbeaver.datadam.dam.remote.api.transport.DDRemoteDamStreamProtocol.Start;
import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;

public final class DDRemoteDamStreams implements AutoCloseable {
    private final Map<UUID, Incoming> incoming = new HashMap<>();
    private final Map<UUID, Outgoing> outgoing = new HashMap<>();
    private final int maxTransfers;
    private final int windowBytes;
    private final int maxReceiveBytes;
    private int reservedBytes;
    private boolean closed;

    public DDRemoteDamStreams(int maxTransfers, int windowBytes, int maxReceiveBytes) {
        if (maxTransfers <= 0 || windowBytes <= 0 || maxReceiveBytes < 0) {
            throw new IllegalArgumentException("Invalid stream limits");
        }
        this.maxTransfers = maxTransfers;
        this.windowBytes = windowBytes;
        this.maxReceiveBytes = maxReceiveBytes;
    }

    @NotNull
    public synchronized Incoming accept(@NotNull Start start) {
        requireSlot(start.transferId());
        boolean empty = start.totalBytes() != null && start.totalBytes() == 0;
        int window = empty ? windowBytes : Math.min(windowBytes, maxReceiveBytes - reservedBytes);
        if (window == 0) {
            throw new IllegalStateException("Stream receive budget exhausted");
        }
        var stream = new Incoming(start, window);
        reservedBytes += stream.receiver.capacity();
        incoming.put(start.transferId(), stream);
        return stream;
    }

    @NotNull
    public synchronized Outgoing open(@NotNull Start start) {
        requireSlot(start.transferId());
        var stream = new Outgoing(start);
        outgoing.put(start.transferId(), stream);
        return stream;
    }

    @Nullable
    public Credit receive(@NotNull Chunk chunk) {
        Credit acknowledgement;
        CompletableFuture<Void> waiter;
        synchronized (this) {
            Incoming stream = incoming(chunk.transferId());
            if (stream == null) {
                return null;
            }
            acknowledgement = stream.receiver.receive(chunk);
            waiter = stream.readiness.take();
        }
        if (waiter != null) {
            waiter.complete(null);
        }
        return acknowledgement;
    }

    public void receive(@NotNull End end) {
        CompletableFuture<Void> waiter;
        synchronized (this) {
            Incoming stream = incoming(end.transferId());
            if (stream == null) {
                return;
            }
            stream.receiver.end(end);
            if (stream.receiver.finished()) {
                release(stream);
            }
            waiter = stream.readiness.take();
        }
        if (waiter != null) {
            waiter.complete(null);
        }
    }

    public void receive(@NotNull Credit credit) {
        CompletableFuture<Integer> waiter;
        int writable;
        synchronized (this) {
            Outgoing stream = outgoing.get(credit.transferId());
            if (stream == null) {
                if (incoming.containsKey(credit.transferId())) {
                    throw new IllegalArgumentException("Credit belongs to an incoming transfer");
                }
                return;
            }
            stream.sender.receive(credit);
            writable = stream.sender.writableBytes();
            waiter = writable == 0 ? null : stream.readiness.take();
        }
        if (waiter != null) {
            waiter.complete(writable);
        }
    }

    public void receive(@NotNull Error error) {
        abort(error.transferId(), receiver -> receiver.fail(error), sender -> sender.fail(error), "Remote stream failed");
    }

    public void receive(@NotNull Cancel cancel) {
        abort(cancel.transferId(), receiver -> receiver.cancel(cancel), sender -> sender.cancel(cancel), "Remote stream was cancelled");
    }

    private void abort(
        @NotNull UUID transferId,
        @NotNull Consumer<DDRemoteDamStreamReceiver> stopReceiving,
        @NotNull Consumer<DDRemoteDamStreamSender> stopSending,
        @NotNull String reason
    ) {
        CompletableFuture<?> waiter;
        CompletableFuture<Void> completion = null;
        synchronized (this) {
            Incoming stream = incoming.get(transferId);
            if (stream != null) {
                stopReceiving.accept(stream.receiver);
                release(stream);
                waiter = stream.readiness.take();
            } else {
                Outgoing outbound = outgoing.remove(transferId);
                if (outbound == null) {
                    return;
                }
                stopSending.accept(outbound.sender);
                waiter = outbound.readiness.take();
                completion = outbound.completion;
            }
        }
        failWaiter(waiter, reason);
        failWaiter(completion, reason);
    }

    @Override
    public void close() {
        var waiters = new ArrayList<CompletableFuture<?>>();
        synchronized (this) {
            closed = true;
            for (Incoming stream : incoming.values()) {
                stream.receiver.close();
                collectWaiter(waiters, stream.readiness);
            }
            for (Outgoing stream : outgoing.values()) {
                stream.sender.close();
                collectWaiter(waiters, stream.readiness);
                waiters.add(stream.completion);
            }
            incoming.clear();
            outgoing.clear();
            reservedBytes = 0;
        }
        for (var waiter : waiters) {
            failWaiter(waiter, "Stream connection is closed");
        }
    }

    private static void collectWaiter(@NotNull List<CompletableFuture<?>> waiters, @NotNull Readiness<?> readiness) {
        var waiter = readiness.take();
        if (waiter != null) {
            waiters.add(waiter);
        }
    }

    private static void failWaiter(@Nullable CompletableFuture<?> waiter, @NotNull String reason) {
        if (waiter != null) {
            waiter.completeExceptionally(new IOException(reason));
        }
    }

    private void requireSlot(@NotNull UUID transferId) {
        if (closed) {
            throw new IllegalStateException("Stream connection is closed");
        }
        if (incoming.containsKey(transferId) || outgoing.containsKey(transferId)) {
            throw new IllegalArgumentException("Stream transfer ID is already in use");
        }
        if (incoming.size() >= maxTransfers - outgoing.size()) {
            throw new IllegalStateException("Too many active stream transfers");
        }
    }

    @Nullable
    private Incoming incoming(@NotNull UUID transferId) {
        Incoming stream = incoming.get(transferId);
        if (stream == null && outgoing.containsKey(transferId)) {
            throw new IllegalArgumentException("Incoming frame belongs to an outgoing transfer");
        }
        return stream;
    }

    private void release(@NotNull Incoming stream) {
        if (incoming.remove(stream.initialCredit.transferId(), stream)) {
            reservedBytes -= stream.receiver.capacity();
        }
    }

    public record Read(int bytesRead, @Nullable Credit credit) {
    }

    private static final class Readiness<T> {
        @Nullable
        private Waiter<T> waiter;

        @NotNull
        CompletionStage<T> await() {
            if (waiter == null) {
                var future = new CompletableFuture<T>();
                waiter = new Waiter<>(future, future.minimalCompletionStage());
            }
            return waiter.stage();
        }

        @Nullable
        CompletableFuture<T> take() {
            if (waiter == null) {
                return null;
            }
            var future = waiter.future();
            waiter = null;
            return future;
        }

        private record Waiter<T>(@NotNull CompletableFuture<T> future, @NotNull CompletionStage<T> stage) {
        }
    }

    public final class Incoming implements AutoCloseable {
        private final DDRemoteDamStreamReceiver receiver;
        private final Credit initialCredit;
        private final Readiness<Void> readiness = new Readiness<>();

        private Incoming(@NotNull Start start, int window) {
            receiver = new DDRemoteDamStreamReceiver(start, window);
            initialCredit = receiver.initialCredit();
        }

        @NotNull
        public Credit initialCredit() {
            return initialCredit;
        }

        @NotNull
        public CompletionStage<Void> whenReadable() {
            synchronized (DDRemoteDamStreams.this) {
                try {
                    return receiver.isReadable() ? CompletableFuture.completedStage(null) : readiness.await();
                } catch (IOException e) {
                    return CompletableFuture.failedStage(e);
                }
            }
        }

        @NotNull
        public Read read(@NotNull ByteBuffer target) throws IOException {
            synchronized (DDRemoteDamStreams.this) {
                var read = receiver.read(target);
                if (receiver.finished()) {
                    release(this);
                }
                return read;
            }
        }

        @Override
        public void close() {
            CompletableFuture<Void> waiter;
            synchronized (DDRemoteDamStreams.this) {
                receiver.close();
                release(this);
                waiter = readiness.take();
            }
            failWaiter(waiter, "Stream was closed");
        }
    }

    public final class Outgoing implements AutoCloseable {
        private final UUID transferId;
        private final DDRemoteDamStreamSender sender;
        private final Readiness<Integer> readiness = new Readiness<>();
        private final CompletableFuture<Void> completion = new CompletableFuture<>();

        private Outgoing(@NotNull Start start) {
            transferId = start.transferId();
            sender = new DDRemoteDamStreamSender(start);
        }

        public int writableBytes() {
            return sender.writableBytes();
        }

        @NotNull
        public CompletionStage<Void> completion() {
            return completion.minimalCompletionStage();
        }

        @NotNull
        public CompletionStage<Integer> whenWritable() {
            synchronized (DDRemoteDamStreams.this) {
                try {
                    Integer writable = sender.readyBytes();
                    return writable == null ? readiness.await() : CompletableFuture.completedStage(writable);
                } catch (IOException e) {
                    return CompletableFuture.failedStage(e);
                }
            }
        }

        @NotNull
        public Chunk chunk(@NotNull ByteBuffer data) {
            synchronized (DDRemoteDamStreams.this) {
                return sender.chunk(data);
            }
        }

        @NotNull
        public End end() {
            End end;
            CompletableFuture<Integer> waiter;
            synchronized (DDRemoteDamStreams.this) {
                end = sender.end();
                outgoing.remove(transferId, this);
                waiter = readiness.take();
            }
            failWaiter(waiter, "Stream has ended");
            completion.complete(null);
            return end;
        }

        @Override
        public void close() {
            CompletableFuture<Integer> waiter;
            synchronized (DDRemoteDamStreams.this) {
                sender.close();
                outgoing.remove(transferId, this);
                waiter = readiness.take();
            }
            failWaiter(waiter, "Stream was closed");
            failWaiter(completion, "Stream was closed");
        }
    }
}
