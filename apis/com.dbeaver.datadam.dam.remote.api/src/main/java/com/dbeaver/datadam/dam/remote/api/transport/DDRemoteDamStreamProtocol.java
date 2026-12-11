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
import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;

import java.nio.ByteBuffer;
import java.util.Map;
import java.util.UUID;

/**
 * Wire format of byte streams. The receiver sends {@code PULL} for every chunk. The sender answers with one binary
 * message (16 bytes of the stream ID followed by up to 32 KiB of data), {@code END} or {@code ABORT}.
 * The receiver sends {@code ABORT} to give a stream up.
 */
public final class DDRemoteDamStreamProtocol {
    public static final int MAX_CHUNK_BYTES = 32 * 1024;
    public static final int MAX_FRAME_BYTES = 2 * Long.BYTES + MAX_CHUNK_BYTES;
    public static final int WINDOW = 8;

    private static final String TYPE_PREFIX = "stream.";
    private static final String FIELD_STREAM_ID = "streamId";

    public enum Command {
        PULL, END, ABORT
    }

    public record Control(@NotNull Command command, @NotNull UUID streamId) {
    }

    public record Chunk(@NotNull UUID streamId, @NotNull ByteBuffer data) {
    }

    private DDRemoteDamStreamProtocol() {
    }

    @NotNull
    public static DDRemoteDamMessage encode(@NotNull Command command, @NotNull UUID streamId) {
        return new DDRemoteDamMessage(null, TYPE_PREFIX + command.name().toLowerCase(), Map.of(FIELD_STREAM_ID, streamId.toString()));
    }

    /** Returns null for a message that does not control a stream. */
    @Nullable
    public static Control decode(@NotNull DDRemoteDamMessage message) {
        if (message.topic() != null || !message.type().startsWith(TYPE_PREFIX)) {
            return null;
        }
        return new Control(
            Command.valueOf(message.type().substring(TYPE_PREFIX.length()).toUpperCase()),
            UUID.fromString(String.valueOf(message.payload().get(FIELD_STREAM_ID))));
    }

    @NotNull
    public static ByteBuffer encodeChunk(@NotNull UUID streamId, @NotNull byte[] data) {
        return ByteBuffer.allocate(2 * Long.BYTES + data.length)
            .putLong(streamId.getMostSignificantBits())
            .putLong(streamId.getLeastSignificantBits())
            .put(data)
            .flip();
    }

    @NotNull
    public static Chunk decodeChunk(@NotNull ByteBuffer frame) {
        var data = frame.duplicate();
        if (data.remaining() <= 2 * Long.BYTES) {
            throw new IllegalArgumentException("Invalid stream frame");
        }
        var streamId = new UUID(data.getLong(), data.getLong());
        return new Chunk(streamId, ByteBuffer.allocate(data.remaining()).put(data).flip());
    }
}
