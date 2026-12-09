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
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DDRemoteDamStreamsTest {
    private static final UUID FIRST = UUID.randomUUID();
    private static final UUID SECOND = UUID.randomUUID();
    private static final UUID THIRD = UUID.randomUUID();

    @Test
    void sharesTheReceiveBudgetAndKeepsUnreadDataReservedAfterEnd() throws IOException {
        try (var streams = new DDRemoteDamStreams(3, 4, 6)) {
            var first = streams.accept(new Start(FIRST, 4L));
            var second = streams.accept(new Start(SECOND, null));
            assertEquals(new Credit(FIRST, 4L, null), first.initialCredit());
            assertEquals(new Credit(SECOND, 2L, null), second.initialCredit());

            streams.receive(chunk(FIRST, 0, "ab"));
            streams.receive(chunk(SECOND, 0, "xy"));
            streams.receive(chunk(FIRST, 2, "cd"));
            streams.receive(new End(FIRST, 4));
            assertThrows(IllegalStateException.class, () -> streams.accept(new Start(THIRD, null)));

            var empty = streams.accept(new Start(THIRD, 0L));
            assertEquals(new Credit(THIRD, 0L, null), empty.initialCredit());
            streams.receive(new End(THIRD, 0));
            assertEquals(new Read(-1, null), empty.read(ByteBuffer.allocate(1)));

            var output = ByteBuffer.allocate(4);
            assertEquals(new Read(4, null), first.read(output));
            assertEquals("abcd", new String(output.array(), StandardCharsets.US_ASCII));
            assertEquals(new Read(-1, null), first.read(output.clear()));

            UUID next = UUID.randomUUID();
            assertEquals(new Credit(next, 4L, null), streams.accept(new Start(next, null)).initialCredit());
            var otherOutput = ByteBuffer.allocate(2);
            assertEquals(new Read(2, new Credit(SECOND, 4L, 2L)), second.read(otherOutput));
            assertEquals("xy", new String(otherOutput.array(), StandardCharsets.US_ASCII));
        }
    }

    @Test
    void countsBothDirectionsAndDoesNotRouteATransferIntoTheOtherDirection() {
        try (var streams = new DDRemoteDamStreams(2, 4, 8)) {
            streams.accept(new Start(FIRST, null));
            assertThrows(IllegalArgumentException.class, () -> streams.open(new Start(FIRST, null)));
            var outbound = streams.open(new Start(SECOND, null));
            assertThrows(IllegalStateException.class, () -> streams.accept(new Start(THIRD, null)));
            assertThrows(IllegalArgumentException.class, () -> streams.receive(new Credit(FIRST, 1L, null)));
            assertThrows(IllegalArgumentException.class, () -> streams.receive(chunk(SECOND, 0, "x")));

            streams.receive(new Credit(SECOND, 2L, null));
            assertEquals(2, outbound.writableBytes());
            assertEquals(SECOND, outbound.chunk(ByteBuffer.allocate(2)).transferId());
            assertEquals(new End(SECOND, 2), outbound.end());
            streams.receive(new Credit(SECOND, null, 2L));

            assertEquals(0, outbound.writableBytes());
            assertEquals(new Credit(THIRD, 4L, null), streams.accept(new Start(THIRD, null)).initialCredit());
        }
    }

    @Test
    void signalsIncomingDataAndEndWithoutRunningContinuationsUnderTheLock() throws Exception {
        try (var streams = new DDRemoteDamStreams(1, 4, 4)) {
            var stream = streams.accept(new Start(FIRST, null));
            var ready = stream.whenReadable();
            assertSame(ready, stream.whenReadable());
            assertTrue(ready.toCompletableFuture().cancel(false));
            var holdsLock = ready.thenApply(ignored -> Thread.holdsLock(streams)).toCompletableFuture();
            assertFalse(holdsLock.isDone());

            streams.receive(chunk(FIRST, 0, "a"));
            assertFalse(holdsLock.get(1, TimeUnit.SECONDS));
            assertTrue(stream.whenReadable().toCompletableFuture().isDone());

            var target = ByteBuffer.allocate(1);
            assertEquals(1, stream.read(target).bytesRead());
            var end = stream.whenReadable().toCompletableFuture();
            assertFalse(end.isDone());
            streams.receive(new End(FIRST, 1));
            end.get(1, TimeUnit.SECONDS);
            assertEquals(-1, stream.read(target.clear()).bytesRead());
        }
    }

    @Test
    void waitsForMoreCreditButNotForCreditPastTheDeclaredLength() throws Exception {
        try (var streams = new DDRemoteDamStreams(1, 4, 4)) {
            var stream = streams.open(new Start(FIRST, 3L));
            var initial = stream.whenWritable().toCompletableFuture();
            assertFalse(initial.isDone());
            streams.receive(new Credit(FIRST, 2L, null));
            assertEquals(2, initial.get(1, TimeUnit.SECONDS).intValue());
            stream.chunk(ByteBuffer.allocate(2));

            var next = stream.whenWritable().toCompletableFuture();
            streams.receive(new Credit(FIRST, null, 2L));
            assertFalse(next.isDone());
            streams.receive(new Credit(FIRST, 8L, null));
            assertEquals(1, next.get(1, TimeUnit.SECONDS).intValue());
            stream.chunk(ByteBuffer.allocate(1));

            assertEquals(0, stream.whenWritable().toCompletableFuture().getNow(-1).intValue());
            assertEquals(new End(FIRST, 3), stream.end());
            stream.completion().toCompletableFuture().get(1, TimeUnit.SECONDS);
        }
    }

    @Test
    void releasesFailedOrCancelledWindowsOnlyOnce() {
        try (var streams = new DDRemoteDamStreams(2, 4, 4)) {
            var first = streams.accept(new Start(FIRST, null));
            var failed = first.whenReadable();
            UUID outboundId = UUID.randomUUID();
            var outbound = streams.open(new Start(outboundId, null));
            var writable = outbound.whenWritable();
            streams.receive(new Cancel(outboundId));
            assertStopped(writable);
            assertStopped(outbound.completion());
            assertFalse(failed.toCompletableFuture().isDone());
            streams.receive(new Error(FIRST));
            assertStopped(failed);
            assertThrows(IOException.class, () -> first.read(ByteBuffer.allocate(1)));

            var second = streams.accept(new Start(SECOND, null));
            var cancelled = second.whenReadable();
            first.close();
            assertThrows(IllegalStateException.class, () -> streams.accept(new Start(THIRD, null)));

            streams.receive(new Cancel(SECOND));
            assertStopped(cancelled);
            streams.receive(new Cancel(SECOND));
            assertNull(streams.receive(chunk(SECOND, 0, "late")));
            streams.receive(new End(SECOND, 4));
            assertThrows(IOException.class, () -> second.read(ByteBuffer.allocate(1)));
            assertEquals(new Credit(THIRD, 4L, null), streams.accept(new Start(THIRD, null)).initialCredit());
        }
    }

    @Test
    void closingTheConnectionStopsBothDirections() {
        var streams = new DDRemoteDamStreams(3, 4, 8);
        try (streams) {
            var inbound = streams.accept(new Start(FIRST, null));
            var outbound = streams.open(new Start(SECOND, null));
            var waiting = streams.accept(new Start(THIRD, null));
            var readable = waiting.whenReadable();
            var writable = outbound.whenWritable();
            streams.receive(chunk(FIRST, 0, "a"));

            streams.close();

            assertStopped(readable);
            assertStopped(writable);
            assertStopped(outbound.completion());
            assertThrows(IOException.class, () -> inbound.read(ByteBuffer.allocate(1)));
            assertEquals(0, outbound.writableBytes());
            assertThrows(IllegalStateException.class, outbound::end);
            assertThrows(IllegalStateException.class, () -> streams.open(new Start(THIRD, null)));
        }
    }

    private static void assertStopped(@NotNull CompletionStage<?> readiness) {
        var future = readiness.toCompletableFuture();
        assertTrue(future.isCompletedExceptionally());
        assertInstanceOf(IOException.class, assertThrows(CompletionException.class, future::join).getCause());
    }

    @NotNull
    private static Chunk chunk(@NotNull UUID transferId, long offset, @NotNull String data) {
        return new Chunk(transferId, offset, ByteBuffer.wrap(data.getBytes(StandardCharsets.US_ASCII)));
    }
}
