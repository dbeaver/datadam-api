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
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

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
    public synchronized Credit receive(@NotNull Chunk chunk) {
        Incoming stream = incoming(chunk.transferId());
        return stream == null ? null : stream.receiver.receive(chunk);
    }

    public synchronized void receive(@NotNull End end) {
        Incoming stream = incoming(end.transferId());
        if (stream != null) {
            stream.receiver.end(end);
            if (stream.receiver.finished()) {
                release(stream);
            }
        }
    }

    public synchronized void receive(@NotNull Credit credit) {
        Outgoing stream = outgoing.get(credit.transferId());
        if (stream != null) {
            stream.sender.receive(credit);
        } else if (incoming.containsKey(credit.transferId())) {
            throw new IllegalArgumentException("Credit belongs to an incoming transfer");
        }
    }

    public synchronized void receive(@NotNull Error error) {
        Incoming stream = incoming.get(error.transferId());
        if (stream != null) {
            stream.receiver.fail(error);
            release(stream);
        } else {
            Outgoing outbound = outgoing.remove(error.transferId());
            if (outbound != null) {
                outbound.sender.fail(error);
            }
        }
    }

    public synchronized void receive(@NotNull Cancel cancel) {
        Incoming stream = incoming.get(cancel.transferId());
        if (stream != null) {
            stream.receiver.cancel(cancel);
            release(stream);
        } else {
            Outgoing outbound = outgoing.remove(cancel.transferId());
            if (outbound != null) {
                outbound.sender.cancel(cancel);
            }
        }
    }

    @Override
    public synchronized void close() {
        closed = true;
        incoming.values().forEach(stream -> stream.receiver.close());
        outgoing.values().forEach(stream -> stream.sender.close());
        incoming.clear();
        outgoing.clear();
        reservedBytes = 0;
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

    public final class Incoming implements AutoCloseable {
        private final DDRemoteDamStreamReceiver receiver;
        private final Credit initialCredit;

        private Incoming(@NotNull Start start, int window) {
            receiver = new DDRemoteDamStreamReceiver(start, window);
            initialCredit = receiver.initialCredit();
        }

        @NotNull
        public Credit initialCredit() {
            return initialCredit;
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
            synchronized (DDRemoteDamStreams.this) {
                receiver.close();
                release(this);
            }
        }
    }

    public final class Outgoing implements AutoCloseable {
        private final UUID transferId;
        private final DDRemoteDamStreamSender sender;

        private Outgoing(@NotNull Start start) {
            transferId = start.transferId();
            sender = new DDRemoteDamStreamSender(start);
        }

        public int writableBytes() {
            return sender.writableBytes();
        }

        @NotNull
        public Chunk chunk(@NotNull ByteBuffer data) {
            synchronized (DDRemoteDamStreams.this) {
                return sender.chunk(data);
            }
        }

        @NotNull
        public End end() {
            synchronized (DDRemoteDamStreams.this) {
                End end = sender.end();
                outgoing.remove(transferId, this);
                return end;
            }
        }

        @Override
        public void close() {
            synchronized (DDRemoteDamStreams.this) {
                sender.close();
                outgoing.remove(transferId, this);
            }
        }
    }
}
