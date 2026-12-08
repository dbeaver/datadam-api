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

import java.nio.ByteBuffer;
import java.util.UUID;

public final class DDRemoteDamStreamSender implements AutoCloseable {
    private final Start start;
    private final long maxOffset;
    private long limitOffset;
    private long receivedOffset;
    private long sentOffset;
    private boolean closed;

    public DDRemoteDamStreamSender(@NotNull Start start) {
        this.start = start;
        this.maxOffset = start.totalBytes() == null ? Long.MAX_VALUE : start.totalBytes();
    }

    public synchronized void receive(@NotNull Credit credit) {
        requireTransfer(credit.transferId());
        Long acknowledged = credit.receivedOffset();
        if (acknowledged != null && acknowledged > sentOffset) {
            throw new IllegalArgumentException("Acknowledgement exceeds the stream position");
        }
        if (acknowledged != null) {
            receivedOffset = Math.max(receivedOffset, acknowledged);
        }
        if (credit.limitOffset() != null) {
            limitOffset = Math.max(limitOffset, credit.limitOffset());
        }
    }

    public synchronized long receivedOffset() {
        return receivedOffset;
    }

    public synchronized int writableBytes() {
        if (closed) {
            return 0;
        }
        long remaining = Math.min(limitOffset, maxOffset) - sentOffset;
        return (int) Math.min(DDRemoteDamStreamProtocol.MAX_CHUNK_BYTES, remaining);
    }

    @NotNull
    public synchronized Chunk chunk(@NotNull ByteBuffer data) {
        requireOpen();
        int size = data.remaining();
        if (size == 0 || size > writableBytes()) {
            throw new IllegalArgumentException("Unexpected stream chunk size");
        }
        var chunk = new Chunk(start.transferId(), sentOffset, data);
        sentOffset += size;
        return chunk;
    }

    @NotNull
    public synchronized End end() {
        requireOpen();
        if (start.totalBytes() != null && sentOffset != maxOffset) {
            throw new IllegalStateException("Unexpected stream length");
        }
        closed = true;
        return new End(start.transferId(), sentOffset);
    }

    public synchronized void fail(@NotNull Error error) {
        requireTransfer(error.transferId());
        closed = true;
    }

    public synchronized void cancel(@NotNull Cancel cancel) {
        requireTransfer(cancel.transferId());
        closed = true;
    }

    @Override
    public synchronized void close() {
        closed = true;
    }

    private void requireTransfer(@NotNull UUID transferId) {
        if (!start.transferId().equals(transferId)) {
            throw new IllegalArgumentException("Unexpected stream transfer ID");
        }
    }

    private void requireOpen() {
        if (closed) {
            throw new IllegalStateException("Stream is no longer sending data");
        }
    }
}
