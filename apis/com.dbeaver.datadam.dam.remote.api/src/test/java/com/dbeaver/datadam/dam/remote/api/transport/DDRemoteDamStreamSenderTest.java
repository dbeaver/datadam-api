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
import com.dbeaver.datadam.dam.remote.api.transport.DDRemoteDamStreamProtocol.Credit;
import com.dbeaver.datadam.dam.remote.api.transport.DDRemoteDamStreamProtocol.End;
import com.dbeaver.datadam.dam.remote.api.transport.DDRemoteDamStreamProtocol.Error;
import com.dbeaver.datadam.dam.remote.api.transport.DDRemoteDamStreamProtocol.Start;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class DDRemoteDamStreamSenderTest {
    private static final UUID TRANSFER = UUID.randomUUID();

    @Test
    void updatesCreditAndAcknowledgementIndependently() {
        try (var sender = new DDRemoteDamStreamSender(new Start(TRANSFER, null))) {
            assertEquals(0, sender.writableBytes());
            assertThrows(IllegalArgumentException.class, () -> sender.chunk(ByteBuffer.allocate(1)));

            sender.receive(new Credit(TRANSFER, 3L, null));
            var first = sender.chunk(ByteBuffer.wrap(new byte[] {1, 2}));
            assertEquals(TRANSFER, first.transferId());
            assertEquals(0, first.offset());
            assertEquals(1, sender.writableBytes());

            sender.receive(new Credit(TRANSFER, null, 2L));
            assertEquals(2, sender.receivedOffset());
            assertEquals(1, sender.writableBytes());

            sender.receive(new Credit(TRANSFER, 5L, null));
            sender.receive(new Credit(TRANSFER, 3L, 1L));
            assertEquals(2, sender.receivedOffset());
            assertEquals(3, sender.writableBytes());

            var second = sender.chunk(ByteBuffer.wrap(new byte[] {3, 4, 5}));
            assertEquals(2, second.offset());
            assertEquals(0, sender.writableBytes());
            assertEquals(new End(TRANSFER, 5), sender.end());
        }
    }

    @Test
    void rejectsCreditForAnotherTransferOrUnsentDataWithoutChangingTheWindow() {
        try (var sender = new DDRemoteDamStreamSender(new Start(TRANSFER, null))) {
            assertThrows(IllegalArgumentException.class, () -> sender.receive(new Credit(UUID.randomUUID(), 3L, null)));
            assertThrows(IllegalArgumentException.class, () -> sender.receive(new Credit(TRANSFER, 3L, 1L)));
            assertEquals(0, sender.writableBytes());
            assertEquals(0, sender.receivedOffset());
        }
    }

    @Test
    void limitsEachChunkEvenWithMoreCredit() {
        try (var sender = new DDRemoteDamStreamSender(new Start(TRANSFER, null))) {
            int chunkLimit = DDRemoteDamStreamProtocol.MAX_CHUNK_BYTES;
            sender.receive(new Credit(TRANSFER, (long) chunkLimit + 1, null));
            assertEquals(chunkLimit, sender.writableBytes());
            assertThrows(IllegalArgumentException.class, () -> sender.chunk(ByteBuffer.allocate(chunkLimit + 1)));
            assertEquals(0, sender.chunk(ByteBuffer.allocate(chunkLimit)).offset());
            assertEquals(1, sender.writableBytes());
        }
    }

    @Test
    void respectsAnnouncedLengthAndDoesNotWaitForAnAcknowledgementToEnd() {
        try (var sender = new DDRemoteDamStreamSender(new Start(TRANSFER, 3L))) {
            sender.receive(new Credit(TRANSFER, 8L, null));
            assertEquals(3, sender.writableBytes());
            assertThrows(IllegalStateException.class, sender::end);
            sender.chunk(ByteBuffer.wrap(new byte[] {1, 2, 3}));

            assertEquals(0, sender.writableBytes());
            assertEquals(new End(TRANSFER, 3), sender.end());
            assertEquals(0, sender.receivedOffset());

            sender.receive(new Credit(TRANSFER, 12L, 3L));
            assertEquals(3, sender.receivedOffset());
            assertEquals(0, sender.writableBytes());
            assertThrows(IllegalStateException.class, sender::end);
        }
    }

    @Test
    void cannotSendDataOrASuccessfulEndAfterAnAbnormalStop() {
        for (Stop stop : Stop.values()) {
            try (var sender = new DDRemoteDamStreamSender(new Start(TRANSFER, null))) {
                sender.receive(new Credit(TRANSFER, 4L, null));
                switch (stop) {
                    case CANCEL -> sender.cancel(new Cancel(TRANSFER));
                    case ERROR -> sender.fail(new Error(TRANSFER));
                    case CLOSE -> sender.close();
                    default -> throw new AssertionError("Unexpected stop: " + stop);
                }
                sender.receive(new Credit(TRANSFER, 8L, null));

                assertEquals(0, sender.writableBytes());
                assertThrows(IllegalStateException.class, () -> sender.chunk(ByteBuffer.allocate(1)), stop.name());
                assertThrows(IllegalStateException.class, sender::end, stop.name());
            }
        }
    }

    private enum Stop {
        CANCEL, ERROR, CLOSE
    }
}
