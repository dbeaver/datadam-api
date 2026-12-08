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

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

public final class DDRemoteDamStreamProtocol {
    public static final int MAX_CHUNK_BYTES = 32 * 1024;
    public static final int CHUNK_HEADER_BYTES = 3 * Long.BYTES;

    private static final int TRANSFER_ID_TEXT_LENGTH = 36;

    private static final String START = "stream.start";
    private static final String CREDIT = "stream.credit";
    private static final String END = "stream.end";
    private static final String ERROR = "stream.error";
    private static final String CANCEL = "stream.cancel";

    private static final String FIELD_TRANSFER_ID = "transferId";
    private static final String FIELD_TOTAL_BYTES = "totalBytes";
    private static final String FIELD_LIMIT_OFFSET = "limitOffset";
    private static final String FIELD_RECEIVED_OFFSET = "receivedOffset";
    private static final String FIELD_BYTES_SENT = "bytesSent";

    private DDRemoteDamStreamProtocol() {
    }

    public sealed interface Control permits Start, Credit, End, Error, Cancel {
        @NotNull
        UUID transferId();
    }

    public record Start(@NotNull UUID transferId, @Nullable Long totalBytes) implements Control {
        public Start {
            Objects.requireNonNull(transferId);
            if (totalBytes != null) {
                requireNonNegative(totalBytes, FIELD_TOTAL_BYTES);
            }
        }
    }

    public record Credit(@NotNull UUID transferId, @Nullable Long limitOffset, @Nullable Long receivedOffset) implements Control {
        public Credit {
            Objects.requireNonNull(transferId);
            if (limitOffset == null && receivedOffset == null) {
                throw new IllegalArgumentException("Expected a credit or an acknowledgement");
            }
            if (limitOffset != null) {
                requireNonNegative(limitOffset, FIELD_LIMIT_OFFSET);
            }
            if (receivedOffset != null) {
                requireNonNegative(receivedOffset, FIELD_RECEIVED_OFFSET);
                if (limitOffset != null && receivedOffset > limitOffset) {
                    throw new IllegalArgumentException("Acknowledgement exceeds the credit limit");
                }
            }
        }
    }

    public record End(@NotNull UUID transferId, long bytesSent) implements Control {
        public End {
            Objects.requireNonNull(transferId);
            requireNonNegative(bytesSent, FIELD_BYTES_SENT);
        }
    }

    public record Error(@NotNull UUID transferId) implements Control {
        public Error {
            Objects.requireNonNull(transferId);
        }
    }

    public record Cancel(@NotNull UUID transferId) implements Control {
        public Cancel {
            Objects.requireNonNull(transferId);
        }
    }

    public record Chunk(@NotNull UUID transferId, long offset, @NotNull ByteBuffer bytes) {
        public Chunk {
            Objects.requireNonNull(transferId);
            int size = bytes.remaining();
            requireChunkRange(offset, size);
            bytes = ByteBuffer.allocate(size).put(bytes.duplicate()).flip().asReadOnlyBuffer();
        }

        @Override
        @NotNull
        public ByteBuffer bytes() {
            return bytes.asReadOnlyBuffer();
        }
    }

    @NotNull
    public static DDRemoteDamMessage encodeControl(@NotNull Control control) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put(FIELD_TRANSFER_ID, control.transferId().toString());
        String type = switch (control) {
            case Start start -> {
                putIfPresent(payload, FIELD_TOTAL_BYTES, start.totalBytes());
                yield START;
            }
            case Credit credit -> {
                putIfPresent(payload, FIELD_LIMIT_OFFSET, credit.limitOffset());
                putIfPresent(payload, FIELD_RECEIVED_OFFSET, credit.receivedOffset());
                yield CREDIT;
            }
            case End end -> {
                payload.put(FIELD_BYTES_SENT, end.bytesSent());
                yield END;
            }
            case Error ignored -> ERROR;
            case Cancel ignored -> CANCEL;
        };
        return new DDRemoteDamMessage(null, type, payload);
    }

    @Nullable
    public static Control decodeControl(@NotNull DDRemoteDamMessage message) {
        if (message.topic() != null) {
            return null;
        }
        var payload = message.payload();
        return switch (message.type()) {
            case START -> new Start(transferId(payload), optionalNumber(payload, FIELD_TOTAL_BYTES));
            case CREDIT -> new Credit(transferId(payload),
                optionalNumber(payload, FIELD_LIMIT_OFFSET), optionalNumber(payload, FIELD_RECEIVED_OFFSET));
            case END -> new End(transferId(payload), number(payload, FIELD_BYTES_SENT));
            case ERROR -> new Error(transferId(payload));
            case CANCEL -> new Cancel(transferId(payload));
            default -> null;
        };
    }

    @NotNull
    public static ByteBuffer encodeChunk(@NotNull UUID transferId, long offset, @NotNull ByteBuffer bytes) {
        int size = bytes.remaining();
        requireChunkRange(offset, size);
        return ByteBuffer.allocate(CHUNK_HEADER_BYTES + size).order(ByteOrder.BIG_ENDIAN)
            .putLong(transferId.getMostSignificantBits())
            .putLong(transferId.getLeastSignificantBits())
            .putLong(offset)
            .put(bytes.duplicate())
            .flip();
    }

    @NotNull
    public static Chunk decodeChunk(@NotNull ByteBuffer message) {
        if (message.remaining() <= CHUNK_HEADER_BYTES) {
            throw new IllegalArgumentException("Expected a stream chunk header and data");
        }
        var frame = message.duplicate().order(ByteOrder.BIG_ENDIAN);
        var transferId = new UUID(frame.getLong(), frame.getLong());
        return new Chunk(transferId, frame.getLong(), frame);
    }

    private static void putIfPresent(@NotNull Map<String, Object> payload, @NotNull String field, @Nullable Long value) {
        if (value != null) {
            payload.put(field, value);
        }
    }

    @NotNull
    private static UUID transferId(@NotNull Map<String, Object> payload) {
        if (payload.get(FIELD_TRANSFER_ID) instanceof String value && value.length() == TRANSFER_ID_TEXT_LENGTH) {
            UUID id = UUID.fromString(value);
            if (id.toString().equalsIgnoreCase(value)) {
                return id;
            }
        }
        throw new IllegalArgumentException("Invalid stream transfer ID");
    }

    @Nullable
    private static Long optionalNumber(@NotNull Map<String, Object> payload, @NotNull String field) {
        return payload.containsKey(field) ? number(payload, field) : null;
    }

    private static long number(@NotNull Map<String, Object> payload, @NotNull String field) {
        if (payload.get(field) instanceof BigDecimal value) {
            try {
                return value.longValueExact();
            } catch (ArithmeticException e) {
                throw new IllegalArgumentException("Invalid stream field: " + field, e);
            }
        }
        throw new IllegalArgumentException("Invalid stream field: " + field);
    }

    private static void requireNonNegative(long value, @NotNull String field) {
        if (value < 0) {
            throw new IllegalArgumentException("Negative stream field: " + field);
        }
    }

    private static void requireChunkRange(long offset, int size) {
        if (size <= 0 || size > MAX_CHUNK_BYTES || offset < 0 || offset > Long.MAX_VALUE - size) {
            throw new IllegalArgumentException("Invalid stream chunk range");
        }
    }
}
