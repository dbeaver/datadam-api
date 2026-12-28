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
package com.dbeaver.datadam.dam.remote.api.rpc;

import com.dbeaver.datadam.dam.remote.api.transport.DDRemoteDamStreamEndpoint;
import com.dbeaver.datadam.dam.remote.api.transport.DDRemoteDamStreamRefs;
import com.dbeaver.datadam.dam.remote.api.transport.DDRemoteDamStreams;
import com.google.gson.FieldNamingPolicy;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

class DDRemoteDamGsonRpcCodecTest {
    private final DDRemoteDamGsonRpcCodec codec = new DDRemoteDamGsonRpcCodec(new Gson());

    @Test
    void encodesOrdinaryAndPrimitiveValues() {
        Assertions.assertEquals("Hello", codec.encode("Hello", String.class));
        Assertions.assertEquals("Hello", codec.decode("Hello", String.class));
        Assertions.assertEquals(new BigDecimal("2"), codec.encode(2, int.class));
        Assertions.assertEquals(2, codec.decode(new BigDecimal("2"), int.class));
    }

    @Test
    void normalizesJsonNullAndSupportsNullableValues() {
        Assertions.assertNull(codec.encode(null, String.class));
        Assertions.assertNull(codec.decode(null, String.class));
    }

    @Test
    void usesDeclaredGenericTypesForApplicationRecords() {
        Type type = new TypeToken<List<Item>>() { }.getType();
        List<Item> values = List.of(new Item("Hello", List.of(1, 2)));

        Object decoded = codec.decode(codec.encode(values, type), type);

        Assertions.assertEquals(values, decoded);
        Assertions.assertInstanceOf(Item.class, ((List<?>) decoded).getFirst());
    }

    @Test
    void preservesApplicationGsonConfiguration() {
        var configured = new DDRemoteDamGsonRpcCodec(new GsonBuilder()
            .setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES).create());
        Item value = new Item("configured", List.of(3));

        Object encoded = configured.encode(value, Item.class);

        Assertions.assertEquals("configured", ((Map<?, ?>) encoded).get("message_text"));
        Assertions.assertEquals(value, configured.decode(encoded, Item.class));
    }

    @Test
    void requiresAnExplicitGsonAndDeclaredTypes() {
        Assertions.assertThrows(NullPointerException.class, () -> new DDRemoteDamGsonRpcCodec(null));
        Assertions.assertThrows(NullPointerException.class, () -> codec.encode("Hello", null));
        Assertions.assertThrows(NullPointerException.class, () -> codec.decode(null, null));
    }

    @Test
    void releasesStreamsNestedInArguments() {
        var discarded = new ArrayList<UUID>();
        var streams = new DDRemoteDamStreams() {
            @Override
            public UUID publish(InputStream source) {
                throw new UnsupportedOperationException();
            }

            @Override
            public InputStream open(UUID streamId) {
                throw new UnsupportedOperationException();
            }

            @Override
            public void discard(UUID streamId) {
                discarded.add(streamId);
            }
        };
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        Map<String, Object> upload = Map.of("title", "report", "files", List.of(
            Map.of(DDRemoteDamStreamRefs.FIELD, first.toString()), Map.of(DDRemoteDamStreamRefs.FIELD, second.toString())));

        new DDRemoteDamGsonRpcCodec(new Gson(), streams).release(upload, Upload.class);

        Assertions.assertEquals(Set.of(first, second), Set.copyOf(discarded));
    }

    @Test
    void failedEncodingDiscardsOnlyStreamsPublishedByThatCall() throws IOException {
        var streams = new DDRemoteDamStreamEndpoint(message -> CompletableFuture.completedFuture(null),
            chunk -> CompletableFuture.completedFuture(null), 2);
        var streaming = new DDRemoteDamGsonRpcCodec(new Gson(), streams);
        try (var other = new BufferedInputStream(InputStream.nullInputStream());
             var first = new BufferedInputStream(InputStream.nullInputStream());
             var second = new BufferedInputStream(InputStream.nullInputStream())) {
            streams.publish(other);
            var upload = new Upload("files", List.of(first, second));

            Assertions.assertThrows(IllegalStateException.class, () -> streaming.encode(upload, Upload.class));
            Assertions.assertThrows(IOException.class, first::read);
            Assertions.assertEquals(-1, other.read());
        } finally {
            streams.reset();
        }
    }

    private record Item(String messageText, List<Integer> numbers) {
    }

    private record Upload(String title, List<InputStream> files) {
    }
}
