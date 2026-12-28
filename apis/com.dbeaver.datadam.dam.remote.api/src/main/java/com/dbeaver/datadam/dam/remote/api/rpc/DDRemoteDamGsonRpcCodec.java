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

import com.dbeaver.datadam.dam.remote.api.transport.DDRemoteDamStreamRefs;
import com.dbeaver.datadam.dam.remote.api.transport.DDRemoteDamStreams;
import com.dbeaver.messaging.rpc.MessagingRpcCodec;
import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import com.google.gson.ToNumberPolicy;
import com.google.gson.TypeAdapter;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonWriter;
import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Type;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

public final class DDRemoteDamGsonRpcCodec implements MessagingRpcCodec<Object> {
    private static final TypeAdapter<LocalDateTime> LOCAL_DATE_TIME = new TypeAdapter<LocalDateTime>() {
        @Override
        public void write(@NotNull JsonWriter out, @NotNull LocalDateTime value) throws IOException {
            out.value(value.toString());
        }

        @Override
        @NotNull
        public LocalDateTime read(@NotNull JsonReader in) throws IOException {
            try {
                return LocalDateTime.parse(in.nextString());
            } catch (DateTimeParseException e) {
                throw new JsonParseException("Invalid RPC date", e);
            }
        }
    }.nullSafe();

    private static final TypeAdapter<OffsetDateTime> OFFSET_DATE_TIME = new TypeAdapter<OffsetDateTime>() {
        @Override
        public void write(@NotNull JsonWriter out, @NotNull OffsetDateTime value) throws IOException {
            out.value(value.toString());
        }

        @Override
        @NotNull
        public OffsetDateTime read(@NotNull JsonReader in) throws IOException {
            try {
                return OffsetDateTime.parse(in.nextString());
            } catch (DateTimeParseException e) {
                throw new JsonParseException("Invalid RPC date", e);
            }
        }
    }.nullSafe();

    private final Gson gson;
    private final ScopedValue<List<UUID>> publications = ScopedValue.newInstance();
    @Nullable
    private final DDRemoteDamStreams streams;

    public DDRemoteDamGsonRpcCodec(@NotNull Gson gson) {
        this.gson = configure(gson);
        this.streams = null;
    }

    public DDRemoteDamGsonRpcCodec(@NotNull Gson gson, @NotNull DDRemoteDamStreams streams) {
        this.streams = streams;
        this.gson = configure(Objects.requireNonNull(gson).newBuilder()
            .registerTypeHierarchyAdapter(InputStream.class, new TypeAdapter<InputStream>() {
                @Override
                public void write(@NotNull JsonWriter out, @NotNull InputStream value) throws IOException {
                    UUID id = streams.publish(value);
                    if (publications.isBound()) {
                        publications.get().add(id);
                    }
                    out.beginObject().name(DDRemoteDamStreamRefs.FIELD).value(id.toString()).endObject();
                }

                @Override
                @NotNull
                public InputStream read(@NotNull JsonReader in) throws IOException {
                    in.beginObject();
                    if (!DDRemoteDamStreamRefs.FIELD.equals(in.nextName())) {
                        throw new JsonParseException("Invalid RPC stream reference");
                    }
                    UUID streamId = UUID.fromString(in.nextString());
                    in.endObject();
                    return streams.open(streamId);
                }
            }.nullSafe())
            .create());
    }

    @Override
    @Nullable
    public Object encode(@Nullable Object value, @NotNull Type type) {
        if (streams == null) {
            return encodeValue(value, type);
        }
        List<UUID> published = new ArrayList<>();
        try {
            return ScopedValue.where(publications, published).call(() -> encodeValue(value, type));
        } catch (RuntimeException | Error e) {
            for (UUID id : published) {
                try {
                    streams.discard(id);
                } catch (RuntimeException failure) {
                    e.addSuppressed(failure);
                }
            }
            throw e;
        }
    }

    @Nullable
    private Object encodeValue(@Nullable Object value, @NotNull Type type) {
        return gson.fromJson(gson.toJsonTree(value, Objects.requireNonNull(type)), Object.class);
    }

    @Override
    @Nullable
    public Object decode(@Nullable Object payload, @NotNull Type type) {
        return gson.fromJson(gson.toJsonTree(payload), Objects.requireNonNull(type));
    }

    @Override
    public void release(@Nullable Object payload, @NotNull Type type) {
        if (streams != null) {
            DDRemoteDamStreamRefs.find(payload).forEach(streams::discard);
        }
    }

    @NotNull
    private static Gson configure(@NotNull Gson gson) {
        return Objects.requireNonNull(gson).newBuilder()
            .registerTypeAdapter(LocalDateTime.class, LOCAL_DATE_TIME)
            .registerTypeAdapter(OffsetDateTime.class, OFFSET_DATE_TIME)
            .serializeNulls()
            .setObjectToNumberStrategy(ToNumberPolicy.BIG_DECIMAL).create();
    }
}
