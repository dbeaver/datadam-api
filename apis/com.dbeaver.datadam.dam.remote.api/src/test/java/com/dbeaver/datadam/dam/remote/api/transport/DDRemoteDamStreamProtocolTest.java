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

import com.dbeaver.datadam.dam.remote.api.DDRemoteDamProtocol;
import com.dbeaver.datadam.dam.remote.api.model.DDRemoteDamMessage;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class DDRemoteDamStreamProtocolTest {
    private static final UUID TRANSFER = UUID.fromString("00112233-4455-6677-8899-aabbccddeeff");
    private static final String TRANSFER_ID = "transferId";
    private static final String LIMIT_OFFSET = "limitOffset";
    private static final String RECEIVED_OFFSET = "receivedOffset";
    private static final String CREDIT = "stream.credit";

    @Test
    void roundTripsStreamControlsAsTopiclessJsonMessages() {
        var controls = List.of(
            new DDRemoteDamStreamProtocol.Start(TRANSFER, null),
            new DDRemoteDamStreamProtocol.Start(TRANSFER, 0L),
            new DDRemoteDamStreamProtocol.Credit(TRANSFER, 96L, null),
            new DDRemoteDamStreamProtocol.Credit(TRANSFER, null, 32L),
            new DDRemoteDamStreamProtocol.Credit(TRANSFER, 128L, 64L),
            new DDRemoteDamStreamProtocol.End(TRANSFER, 0),
            new DDRemoteDamStreamProtocol.Error(TRANSFER),
            new DDRemoteDamStreamProtocol.Cancel(TRANSFER)
        );
        for (var control : controls) {
            String json = DDRemoteDamProtocol.encode(DDRemoteDamStreamProtocol.encodeControl(control));
            DDRemoteDamMessage message = DDRemoteDamProtocol.decode(json);
            assertNull(message.topic());
            assertEquals(control, DDRemoteDamStreamProtocol.decodeControl(message));
        }
        assertNull(DDRemoteDamStreamProtocol.decodeControl(new DDRemoteDamMessage("projects", CREDIT, Map.of())));
        assertNull(DDRemoteDamStreamProtocol.decodeControl(new DDRemoteDamMessage(null, "test.direct", Map.of())));
    }

    @Test
    void encodesAnAbsoluteLimitAndAcknowledgementIndependently() {
        var grant = DDRemoteDamStreamProtocol.encodeControl(new DDRemoteDamStreamProtocol.Credit(TRANSFER, 96L, null));
        var acknowledgement = DDRemoteDamStreamProtocol.encodeControl(new DDRemoteDamStreamProtocol.Credit(TRANSFER, null, 32L));
        var both = DDRemoteDamStreamProtocol.encodeControl(new DDRemoteDamStreamProtocol.Credit(TRANSFER, 128L, 64L));

        assertEquals(CREDIT, both.type());
        assertEquals(Set.of(TRANSFER_ID, LIMIT_OFFSET), grant.payload().keySet());
        assertEquals(Set.of(TRANSFER_ID, RECEIVED_OFFSET), acknowledgement.payload().keySet());
        assertEquals(Map.of(TRANSFER_ID, TRANSFER.toString(), LIMIT_OFFSET, BigDecimal.valueOf(128),
            RECEIVED_OFFSET, BigDecimal.valueOf(64)), both.payload());
    }

    @Test
    void rejectsMalformedControlsAndInvalidBytePositions() {
        for (var payload : List.<Map<String, Object>>of(
            Map.of(TRANSFER_ID, TRANSFER.toString()),
            Map.of(TRANSFER_ID, TRANSFER.toString(), LIMIT_OFFSET, -1),
            Map.of(TRANSFER_ID, TRANSFER.toString(), LIMIT_OFFSET, "32"),
            Map.of(TRANSFER_ID, TRANSFER.toString(), LIMIT_OFFSET, new BigDecimal("1.5")),
            Map.of(TRANSFER_ID, TRANSFER.toString(), LIMIT_OFFSET, new BigDecimal("9223372036854775808")),
            Map.of(TRANSFER_ID, TRANSFER.toString(), LIMIT_OFFSET, 16, RECEIVED_OFFSET, 32),
            Map.of(TRANSFER_ID, "1-2-3-4-5", LIMIT_OFFSET, 32)
        )) {
            assertThrows(IllegalArgumentException.class,
                () -> DDRemoteDamStreamProtocol.decodeControl(new DDRemoteDamMessage(null, CREDIT, payload)));
        }
    }

    @Test
    void preservesRawBytesAfterTheBigEndianHeader() {
        long offset = 0x0102030405060708L;
        byte[] data = HexFormat.of().parseHex("8000ff");
        var input = ByteBuffer.allocate(data.length + 1).order(ByteOrder.LITTLE_ENDIAN).position(1);
        input.put(data).flip().position(1);

        var frame = DDRemoteDamStreamProtocol.encodeChunk(TRANSFER, offset, input);
        assertEquals(1, input.position());
        assertEquals(ByteBuffer.wrap(HexFormat.of().parseHex("00112233445566778899aabbccddeeff01020304050607088000ff")), frame);

        var decoded = DDRemoteDamStreamProtocol.decodeChunk(frame.order(ByteOrder.LITTLE_ENDIAN));
        assertEquals(0, frame.position());
        assertEquals(TRANSFER, decoded.transferId());
        assertEquals(offset, decoded.offset());
        frame.put(DDRemoteDamStreamProtocol.CHUNK_HEADER_BYTES, (byte) 0);
        var received = new byte[data.length];
        decoded.bytes().get(received);
        assertArrayEquals(data, received);
    }

    @Test
    void boundsChunkSizeAndRejectsOffsetsThatOverflow() {
        int limit = DDRemoteDamStreamProtocol.MAX_CHUNK_BYTES;
        int header = DDRemoteDamStreamProtocol.CHUNK_HEADER_BYTES;
        long lastOffset = Long.MAX_VALUE - limit;
        var frame = DDRemoteDamStreamProtocol.encodeChunk(TRANSFER, lastOffset, ByteBuffer.allocate(limit));
        assertEquals(limit, DDRemoteDamStreamProtocol.decodeChunk(frame).bytes().remaining());

        assertThrows(IllegalArgumentException.class,
            () -> DDRemoteDamStreamProtocol.encodeChunk(TRANSFER, lastOffset + 1, ByteBuffer.allocate(limit)));
        frame.putLong(header - Long.BYTES, -1);
        assertThrows(IllegalArgumentException.class, () -> DDRemoteDamStreamProtocol.decodeChunk(frame));
        assertThrows(IllegalArgumentException.class, () -> DDRemoteDamStreamProtocol.decodeChunk(ByteBuffer.allocate(header)));
        assertThrows(IllegalArgumentException.class, () -> DDRemoteDamStreamProtocol.decodeChunk(ByteBuffer.allocate(header + limit + 1)));
    }
}
