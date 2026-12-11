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

import com.dbeaver.messaging.rpc.MessagingRpcCodec;
import com.dbeaver.datadam.dam.remote.api.transport.DDRemoteDamStreams;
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
    @Nullable
    private final DDRemoteDamStreams streams;

    public DDRemoteDamGsonRpcCodec(@NotNull Gson gson) {
        this.gson = configure(gson);
        this.streams = null;
    }

    /** Passes arguments and results of type InputStream as IDs of streams of the same connection. */
    public DDRemoteDamGsonRpcCodec(@NotNull Gson gson, @NotNull DDRemoteDamStreams streams) {
        this.streams = streams;
        this.gson = configure(Objects.requireNonNull(gson).newBuilder()
            .registerTypeHierarchyAdapter(InputStream.class, new TypeAdapter<InputStream>() {
                @Override
                public void write(@NotNull JsonWriter out, @NotNull InputStream value) throws IOException {
                    out.value(streams.publish(value).toString());
                }

                @Override
                @NotNull
                public InputStream read(@NotNull JsonReader in) throws IOException {
                    return streams.open(UUID.fromString(in.nextString()));
                }
            }.nullSafe())
            .create());
    }

    @Override
    @Nullable
    public Object encode(@Nullable Object value, @NotNull Type type) {
        return gson.fromJson(gson.toJsonTree(value, Objects.requireNonNull(type)), Object.class);
    }

    @Override
    @Nullable
    public Object decode(@Nullable Object payload, @NotNull Type type) {
        return gson.fromJson(gson.toJsonTree(payload), Objects.requireNonNull(type));
    }

    @Override
    public void release(@Nullable Object payload, @NotNull Type type) {
        if (streams != null && type == InputStream.class && payload instanceof String streamId) {
            streams.discard(UUID.fromString(streamId));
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
