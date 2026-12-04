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
package com.dbeaver.datadam.mcp.api.model;

import com.google.gson.JsonDeserializationContext;
import com.google.gson.JsonDeserializer;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonPrimitive;
import com.google.gson.annotations.JsonAdapter;
import com.google.gson.annotations.SerializedName;
import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;

import java.lang.reflect.Type;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

public final class DDMcpDatabaseAuthentication {
    private DDMcpDatabaseAuthentication() {
    }

    @JsonAdapter(RequestDeserializer.class)
    public record Request(
        @SerializedName("functionId") @NotNull String functionId,
        @SerializedName("requestId") @NotNull UUID requestId,
        @SerializedName("username") @Nullable String username,
        @SerializedName("password") @Nullable String password
    ) {
        public Request {
            Objects.requireNonNull(functionId, "functionId");
            Objects.requireNonNull(requestId, "requestId");
        }

        @Override
        @NotNull
        public String toString() {
            return "Database authentication request";
        }
    }

    // Gson's reflective record adapter includes constructor arguments in failure messages.
    private static final class RequestDeserializer implements JsonDeserializer<Request> {
        @Override
        @NotNull
        public Request deserialize(@NotNull JsonElement json, @NotNull Type type, @NotNull JsonDeserializationContext context) {
            if (!json.isJsonObject()) {
                throw new JsonParseException("Expected a database authentication request object");
            }
            var fields = json.getAsJsonObject();
            String text = context.deserialize(fields.get("requestId"), String.class);
            UUID requestId = text == null ? null : parseRequestId(text);
            if (text != null && requestId == null) {
                throw new JsonParseException("Invalid database authentication requestId");
            }
            return new Request(
                context.deserialize(fields.get("functionId"), String.class),
                requestId,
                context.deserialize(fields.get("username"), String.class),
                context.deserialize(fields.get("password"), String.class)
            );
        }
    }

    public record Response(
        @SerializedName(value = "status", alternate = "Status") @NotNull Status status,
        @SerializedName(value = "connectionName", alternate = "connection_name") @Nullable String connectionName
    ) {
        public Response {
            Objects.requireNonNull(status, "status");
        }
    }

    public record Challenge(@SerializedName("databaseAuthenticationRequestId") @NotNull UUID databaseAuthenticationRequestId) {
    }

    @Nullable
    public static UUID requestId(@Nullable DDMcpFunctionResult result) {
        if (result == null || !result.error()) {
            return null;
        }
        if (result.value() instanceof Challenge challenge) {
            return challenge.databaseAuthenticationRequestId();
        }
        if (result.value() instanceof Map<?, ?> fields) {
            Object value = fields.get("databaseAuthenticationRequestId");
            if (value instanceof UUID id) {
                return id;
            }
            return value instanceof String id ? parseRequestId(id) : null;
        }
        if (result.value() instanceof JsonObject fields
            && fields.get("databaseAuthenticationRequestId") instanceof JsonPrimitive id && id.isString()) {
            return parseRequestId(id.getAsString());
        }
        return null;
    }

    @Nullable
    private static UUID parseRequestId(@NotNull String id) {
        try {
            UUID parsed = UUID.fromString(id);
            return parsed.toString().equalsIgnoreCase(id) ? parsed : null;
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    public enum Status {
        PENDING,
        CONNECTED,
        FAILED,
        EXPIRED
    }
}
