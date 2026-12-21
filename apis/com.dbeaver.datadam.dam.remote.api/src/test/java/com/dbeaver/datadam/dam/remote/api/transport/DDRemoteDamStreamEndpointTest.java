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

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.ByteArrayInputStream;
import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

class DDRemoteDamStreamEndpointTest {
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
