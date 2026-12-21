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
import com.dbeaver.datadam.dam.remote.api.rpc.DDRemoteDamGsonRpcCodec;
import com.dbeaver.datadam.dam.remote.api.transport.DDRemoteDamStreamProtocol.Command;
import com.dbeaver.datadam.dam.remote.api.transport.DDRemoteDamStreamProtocol.Control;
import com.google.gson.Gson;
import org.jkiss.code.NotNull;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

class DDRemoteDamStreamProtocolTest {
    private static final UUID STREAM_ID = UUID.randomUUID();

    @Test
    void roundTripsControlsAndChunks() {
        var message = DDRemoteDamStreamProtocol.encode(Command.PULL, STREAM_ID);
        var chunk = DDRemoteDamStreamProtocol.decodeChunk(DDRemoteDamStreamProtocol.encodeChunk(STREAM_ID, new byte[] {1, 2}));

        Assertions.assertEquals(new Control(Command.PULL, STREAM_ID),
            DDRemoteDamStreamProtocol.decode(DDRemoteDamProtocol.decode(DDRemoteDamProtocol.encode(message))));
        Assertions.assertEquals(STREAM_ID, chunk.streamId());
        Assertions.assertEquals(2, chunk.data().remaining());
    }

    @Test
    void passesInputStreamsThroughTheCodecAsStreamIds() throws Exception {
        var source = new ByteArrayInputStream(new byte[0]);
        var discarded = new ArrayList<UUID>();
        var codec = new DDRemoteDamGsonRpcCodec(new Gson(), new DDRemoteDamStreams() {
            @Override
            @NotNull
            public UUID publish(@NotNull InputStream published) {
                return STREAM_ID;
            }

            @Override
            @NotNull
            public InputStream open(@NotNull UUID streamId) {
                Assertions.assertEquals(STREAM_ID, streamId);
                return source;
            }

            @Override
            public void discard(@NotNull UUID streamId) {
                discarded.add(streamId);
            }
        });

        Object encoded = codec.encode(new ByteArrayInputStream(new byte[] {1}), InputStream.class);

        Assertions.assertEquals(Map.of(DDRemoteDamStreamRefs.FIELD, STREAM_ID.toString()), encoded);
        Assertions.assertSame(source, codec.decode(encoded, InputStream.class));
        codec.release(encoded, InputStream.class);
        Assertions.assertEquals(List.of(STREAM_ID), discarded);
    }
}
