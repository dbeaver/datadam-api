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
import com.dbeaver.datadam.dam.remote.api.transport.DDRemoteDamStreams.Read;
import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Objects;
import java.util.UUID;

final class DDRemoteDamStreamReceiver implements AutoCloseable {
    private static final Read NO_DATA = new Read(0, null);
    private static final Read EOF = new Read(-1, null);

    private final Start start;
    private final int capacity;
    private final long maxOffset;
    @Nullable
    private byte[] buffer;
    private int head;
    private int buffered;
    private long receivedOffset;
    private long limitOffset;
    private boolean ended;
    @Nullable
    private String failure;

    DDRemoteDamStreamReceiver(@NotNull Start start, int windowBytes) {
        if (windowBytes <= 0) {
            throw new IllegalArgumentException("Expected a positive stream window");
        }
        this.start = start;
        this.maxOffset = start.totalBytes() == null ? Long.MAX_VALUE : start.totalBytes();
        this.capacity = (int) Math.min(windowBytes, maxOffset);
        this.buffer = new byte[capacity];
        this.limitOffset = capacity;
    }

    @NotNull
    Credit initialCredit() {
        return new Credit(start.transferId(), (long) capacity, null);
    }

    @NotNull
    synchronized Credit receive(@NotNull Chunk chunk) {
        requireOpen(chunk.transferId());
        ByteBuffer bytes = chunk.bytes();
        int size = bytes.remaining();
        if (chunk.offset() != receivedOffset || size > limitOffset - receivedOffset) {
            throw new IllegalArgumentException("Unexpected stream chunk offset or size");
        }
        int tail = advance(head, buffered);
        int first = Math.min(size, capacity - tail);
        byte[] data = Objects.requireNonNull(buffer);
        bytes.get(data, tail, first).get(data, 0, size - first);
        buffered += size;
        receivedOffset += size;
        return new Credit(start.transferId(), null, receivedOffset);
    }

    @NotNull
    synchronized Read read(@NotNull ByteBuffer target) throws IOException {
        checkFailure();
        if (!target.hasRemaining()) {
            return NO_DATA;
        }
        if (buffered == 0) {
            return ended ? EOF : NO_DATA;
        }

        int count = Math.min(target.remaining(), buffered);
        int first = Math.min(count, capacity - head);
        byte[] data = Objects.requireNonNull(buffer);
        target.put(data, head, first).put(data, 0, count - first);
        head = advance(head, count);
        buffered -= count;
        if (ended && buffered == 0) {
            release();
        }
        return new Read(count, ended ? null : grant());
    }

    synchronized boolean isReadable() throws IOException {
        checkFailure();
        return buffered != 0 || ended;
    }

    synchronized void end(@NotNull End end) {
        requireOpen(end.transferId());
        if (end.bytesSent() != receivedOffset || start.totalBytes() != null && receivedOffset != maxOffset) {
            throw new IllegalArgumentException("Stream ended with an unexpected length");
        }
        ended = true;
        if (buffered == 0) {
            release();
        }
    }

    synchronized void fail(@NotNull Error error) {
        requireOpen(error.transferId());
        stop("Remote stream failed");
    }

    synchronized void cancel(@NotNull Cancel cancel) {
        requireOpen(cancel.transferId());
        stop("Remote stream was cancelled");
    }

    @Override
    public synchronized void close() {
        if (failure == null && (!ended || buffered != 0)) {
            stop("Stream closed before all data was read");
        }
    }

    int capacity() {
        return capacity;
    }

    synchronized boolean finished() {
        return buffer == null;
    }

    @Nullable
    private Credit grant() {
        long consumedOffset = receivedOffset - buffered;
        long nextLimit = consumedOffset + Math.min(capacity, maxOffset - consumedOffset);
        if (nextLimit == limitOffset) {
            return null;
        }
        limitOffset = nextLimit;
        return new Credit(start.transferId(), limitOffset, receivedOffset);
    }

    private int advance(int position, int count) {
        int tailRoom = capacity - position;
        return count < tailRoom ? position + count : count - tailRoom;
    }

    private void requireOpen(@NotNull UUID transferId) {
        if (!start.transferId().equals(transferId)) {
            throw new IllegalArgumentException("Unexpected stream transfer ID");
        }
        if (ended || failure != null) {
            throw new IllegalStateException("Stream is no longer receiving data");
        }
    }

    private void checkFailure() throws IOException {
        if (failure != null) {
            throw new IOException(failure);
        }
    }

    private void stop(@NotNull String reason) {
        failure = reason;
        release();
    }

    private void release() {
        buffer = null;
        buffered = 0;
    }
}
