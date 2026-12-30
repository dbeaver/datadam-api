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

import com.dbeaver.datadam.dam.remote.api.transport.DDRemoteDamStreamProtocol.Chunk;
import com.dbeaver.datadam.dam.remote.api.transport.DDRemoteDamStreamProtocol.Command;
import com.dbeaver.datadam.dam.remote.api.transport.DDRemoteDamStreamProtocol.Control;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.Arrays;
import java.util.Collections;
import java.util.Random;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

class DDRemoteDamStreamEndpointTest {
    private final BlockingQueue<Control> controls = new LinkedBlockingQueue<>();
    private final BlockingQueue<Chunk> chunks = new LinkedBlockingQueue<>();
    private final DDRemoteDamStreamEndpoint endpoint = new DDRemoteDamStreamEndpoint(
        message -> {
            controls.add(DDRemoteDamStreamProtocol.decode(message));
            return CompletableFuture.completedFuture(null);
        },
        frame -> {
            chunks.add(DDRemoteDamStreamProtocol.decodeChunk(frame));
            return CompletableFuture.completedFuture(null);
        },
        1,
        Duration.ofMillis(500));

    @Test
    @Timeout(3)
    void onlyOneConcurrentPublisherCanClaimTheLastSlot() throws Exception {
        int publishers = 8;
        var start = new CyclicBarrier(publishers);
        Callable<Boolean> publish = () -> {
            var input = InputStream.nullInputStream();
            start.await(1, TimeUnit.SECONDS);
            try {
                endpoint.publish(input);
                return true;
            } catch (IllegalStateException e) {
                Assertions.assertThrows(IOException.class, input::read);
                return false;
            }
        };

        try (var executor = Executors.newFixedThreadPool(publishers)) {
            for (int round = 0; round < 10; round++) {
                int accepted = 0;
                for (var result : executor.invokeAll(Collections.nCopies(publishers, publish))) {
                    if (result.get()) {
                        accepted++;
                    }
                }
                endpoint.reset();
                Assertions.assertEquals(1, accepted);
            }
        }
    }

    @Test
    @Timeout(3)
    void abortsAnAbandonedSourceAndReleasesItsSlotAfterTheLastPull() throws Exception {
        var closed = new AtomicBoolean();
        var input = new ByteArrayInputStream(new byte[DDRemoteDamStreamProtocol.MAX_CHUNK_BYTES + 1]) {
            @Override
            public void close() {
                closed.set(true);
            }
        };
        var id = endpoint.publish(input);
        endpoint.receive(new Control(Command.PULL, id));
        Assertions.assertEquals(id, chunks.take().streamId());
        Assertions.assertEquals(new Control(Command.ABORT, id), controls.poll(2, TimeUnit.SECONDS));
        Assertions.assertTrue(closed.get());

        var next = endpoint.publish(InputStream.nullInputStream());
        endpoint.receive(new Control(Command.PULL, next));
        Assertions.assertEquals(new Control(Command.END, next), controls.take());
    }

    @Test
    @Timeout(3)
    void resumesBeforeThePullTimeoutAndDeliversTheRemainingBytes() throws Exception {
        int size = DDRemoteDamStreamProtocol.MAX_CHUNK_BYTES;
        byte[] data = new byte[size + 1];
        new Random().nextBytes(data);
        var id = endpoint.publish(new ByteArrayInputStream(data));
        var pull = new Control(Command.PULL, id);
        long pauseMillis = 300;

        endpoint.receive(pull);
        Assertions.assertEquals(new Chunk(id, ByteBuffer.wrap(data, 0, size)), chunks.take());
        Assertions.assertNull(controls.poll(pauseMillis, TimeUnit.MILLISECONDS));

        endpoint.receive(pull);
        Assertions.assertEquals(new Chunk(id, ByteBuffer.wrap(data, size, 1)), chunks.take());
        Assertions.assertNull(controls.poll(pauseMillis, TimeUnit.MILLISECONDS));

        endpoint.receive(pull);
        Assertions.assertEquals(new Control(Command.END, id), controls.take());
    }

    @Test
    @Timeout(20)
    void transfersAStreamAskingForChunksAhead() throws Exception {
        var ends = new DDRemoteDamStreamEndpoint[2];
        var sent = new CountDownLatch(DDRemoteDamStreamProtocol.WINDOW);
        for (int i = 0; i < ends.length; i++) {
            int peer = 1 - i;
            ends[i] = new DDRemoteDamStreamEndpoint(
                message -> {
                    ends[peer].receive(DDRemoteDamStreamProtocol.decode(message));
                    return CompletableFuture.completedFuture(null);
                },
                frame -> {
                    sent.countDown();
                    ends[peer].receive(DDRemoteDamStreamProtocol.decodeChunk(frame));
                    return CompletableFuture.completedFuture(null);
                },
                1);
        }
        byte[] data = new byte[3 * DDRemoteDamStreamProtocol.WINDOW * DDRemoteDamStreamProtocol.MAX_CHUNK_BYTES + 1];
        new Random().nextBytes(data);

        try (var stream = ends[1].open(ends[0].publish(new ByteArrayInputStream(data)))) {
            int first = stream.read();
            Assertions.assertTrue(sent.await(5, TimeUnit.SECONDS));
            Assertions.assertEquals(Byte.toUnsignedInt(data[0]), first);
            Assertions.assertArrayEquals(Arrays.copyOfRange(data, 1, data.length), stream.readAllBytes());
        }
    }
}
