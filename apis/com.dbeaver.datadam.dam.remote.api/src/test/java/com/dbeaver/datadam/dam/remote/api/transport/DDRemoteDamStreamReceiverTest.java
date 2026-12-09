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
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class DDRemoteDamStreamReceiverTest {
    private static final UUID TRANSFER = UUID.randomUUID();

    @Test
    void grantsMoreCreditOnlyAfterReadingAndMaintainsOrderAcrossBufferWrap() throws IOException {
        try (var receiver = new DDRemoteDamStreamReceiver(new Start(TRANSFER, null), 4)) {
            assertEquals(new Credit(TRANSFER, 4L, null), receiver.initialCredit());
            assertEquals(new Credit(TRANSFER, null, 3L), receiver.receive(chunk(0, "abc")));
            assertThrows(IllegalArgumentException.class, () -> receiver.receive(chunk(3, "def")));

            var output = ByteBuffer.allocate(6).limit(2);
            assertEquals(new Read(2, new Credit(TRANSFER, 6L, 3L)), receiver.read(output));
            assertEquals(new Credit(TRANSFER, null, 6L), receiver.receive(chunk(3, "def")));
            assertEquals(new Read(4, new Credit(TRANSFER, 10L, 6L)), receiver.read(output.limit(6)));
            assertEquals("abcdef", new String(output.array(), StandardCharsets.US_ASCII));
            assertEquals(new Read(0, null), receiver.read(ByteBuffer.allocate(1)));
        }
    }

    @Test
    void rejectsChunksForAnotherTransferOrAnUnexpectedOffsetWithoutAdvancing() {
        try (var receiver = new DDRemoteDamStreamReceiver(new Start(TRANSFER, null), 4)) {
            assertThrows(IllegalArgumentException.class,
                () -> receiver.receive(new Chunk(UUID.randomUUID(), 0, ByteBuffer.wrap(new byte[] {1}))));
            assertThrows(IllegalArgumentException.class, () -> receiver.receive(chunk(1, "b")));
            assertEquals(new Credit(TRANSFER, null, 1L), receiver.receive(chunk(0, "a")));
            assertThrows(IllegalArgumentException.class, () -> receiver.receive(chunk(0, "a")));
            assertEquals(new Credit(TRANSFER, null, 2L), receiver.receive(chunk(1, "b")));
        }
    }

    @Test
    void waitsForTheDeclaredLengthAndDrainsReceivedDataBeforeEof() throws IOException {
        try (var receiver = new DDRemoteDamStreamReceiver(new Start(TRANSFER, 3L), 4)) {
            assertEquals(new Credit(TRANSFER, 3L, null), receiver.initialCredit());
            receiver.receive(chunk(0, "a"));
            assertThrows(IllegalArgumentException.class, () -> receiver.end(new End(TRANSFER, 1)));
            receiver.receive(chunk(1, "bc"));
            assertThrows(IllegalArgumentException.class, () -> receiver.end(new End(TRANSFER, 2)));

            receiver.end(new End(TRANSFER, 3));
            assertThrows(IllegalStateException.class, () -> receiver.receive(chunk(3, "d")));
            var output = ByteBuffer.allocate(4);
            assertEquals(new Read(3, null), receiver.read(output));
            assertEquals("abc", new String(output.array(), 0, output.position(), StandardCharsets.US_ASCII));
            assertEquals(new Read(-1, null), receiver.read(output));
        }
    }

    @Test
    void finishesAnEmptyStreamOnlyAfterEnd() throws IOException {
        try (var receiver = new DDRemoteDamStreamReceiver(new Start(TRANSFER, 0L), 4)) {
            assertEquals(new Credit(TRANSFER, 0L, null), receiver.initialCredit());
            var output = ByteBuffer.allocate(1);
            assertEquals(new Read(0, null), receiver.read(output));

            receiver.end(new End(TRANSFER, 0));
            assertEquals(new Read(-1, null), receiver.read(output));
        }
    }

    @Test
    void doesNotDeliverBufferedDataOrEofAfterAnAbnormalStop() {
        for (Stop stop : Stop.values()) {
            try (var receiver = new DDRemoteDamStreamReceiver(new Start(TRANSFER, null), 4)) {
                receiver.receive(chunk(0, "abc"));
                switch (stop) {
                    case ERROR -> receiver.fail(new Error(TRANSFER));
                    case CANCEL -> receiver.cancel(new Cancel(TRANSFER));
                    case CLOSE -> receiver.close();
                    default -> throw new AssertionError("Unexpected stop: " + stop);
                }

                var output = ByteBuffer.allocate(4);
                assertThrows(IOException.class, () -> receiver.read(output), stop.name());
                assertEquals(0, output.position());
                assertThrows(IllegalStateException.class, () -> receiver.receive(chunk(3, "d")), stop.name());
            }
        }
    }

    @NotNull
    private static Chunk chunk(long offset, @NotNull String data) {
        return new Chunk(TRANSFER, offset, ByteBuffer.wrap(data.getBytes(StandardCharsets.US_ASCII)));
    }

    private enum Stop {
        ERROR, CANCEL, CLOSE
    }
}
