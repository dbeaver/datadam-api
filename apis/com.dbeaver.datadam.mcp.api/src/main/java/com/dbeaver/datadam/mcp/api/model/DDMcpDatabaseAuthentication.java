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
    /**
     * Remote Dam metadata on a tool call, set by the MCP gateway after client authentication.
     * A credential request uses the challenge ID to address the authorized pending session.
     */
    public static final String CLIENT_BINDING_FIELD = "clientBinding";
    public static final String REQUIRED_SESSION_FIELD = "requiredDatabaseSession";

    private static final String CHALLENGE_ID_FIELD = "databaseAuthenticationRequestId";
    private static final String AUTHENTICATED_RESUME_FIELD = "authenticatedResume";

    private DDMcpDatabaseAuthentication() {
    }

    @JsonAdapter(value = RequestDeserializer.class, nullSafe = false)
    public record Request(
        @SerializedName("functionId") @NotNull String functionId,
        @SerializedName("requestId") @NotNull UUID requestId,
        @SerializedName("username") @Nullable String username,
        @SerializedName("password") @Nullable String password
    ) {
        public Request {
            Objects.requireNonNull(functionId, "functionId");
            Objects.requireNonNull(requestId, "requestId");
            if ((username == null) != (password == null)) {
                throw new IllegalArgumentException("Username and password must be supplied together");
            }
            if (functionId.isBlank() || functionId.length() > 256) {
                throw new IllegalArgumentException("Invalid database authentication function ID");
            }
            if (username != null && (username.isBlank() || username.length() > 1024 || password.length() > 4096)) {
                throw new IllegalArgumentException("Invalid database credentials");
            }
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
            String text = readString(fields.get("requestId"), "requestId");
            return new Request(
                readString(fields.get("functionId"), "functionId"),
                text == null ? null : requireRequestId(text),
                readString(fields.get("username"), "username"),
                readString(fields.get("password"), "password")
            );
        }

    }

    @Nullable
    private static String readString(@Nullable JsonElement value, @NotNull String name) {
        if (value == null || value.isJsonNull()) {
            return null;
        }
        if (value instanceof JsonPrimitive primitive && primitive.isString()) {
            return primitive.getAsString();
        }
        throw new JsonParseException("Expected a string for " + name);
    }

    @JsonAdapter(value = ResponseDeserializer.class, nullSafe = false)
    public record Response(
        @SerializedName(value = "status", alternate = "Status") @NotNull Status status,
        @SerializedName(value = "connectionName", alternate = {"connection_name", "ConnectionName"}) @Nullable String connectionName
    ) {
        public Response {
            Objects.requireNonNull(status, "status");
        }
    }

    private static final class ResponseDeserializer implements JsonDeserializer<Response> {
        private record Fields(
            @SerializedName(value = "status", alternate = "Status") Status status,
            @SerializedName(value = "connectionName", alternate = {"connection_name", "ConnectionName"}) JsonElement connectionName
        ) {
        }

        @Override
        @NotNull
        public Response deserialize(@NotNull JsonElement json, @NotNull Type type, @NotNull JsonDeserializationContext context) {
            if (!json.isJsonObject()) {
                throw new JsonParseException("Expected a database authentication response object");
            }
            Fields fields = context.deserialize(json, Fields.class);
            return new Response(fields.status(), readString(fields.connectionName(), "connectionName"));
        }
    }

    public record Challenge(
        @JsonAdapter(RequestIdDeserializer.class)
        @SerializedName(CHALLENGE_ID_FIELD) @NotNull UUID databaseAuthenticationRequestId,
        @SerializedName(AUTHENTICATED_RESUME_FIELD) @Nullable Boolean authenticatedResume
    ) {
        public Challenge(@NotNull UUID databaseAuthenticationRequestId) {
            this(databaseAuthenticationRequestId, null);
        }

        public Challenge {
            Objects.requireNonNull(databaseAuthenticationRequestId, "databaseAuthenticationRequestId");
        }
    }

    private static final class RequestIdDeserializer implements JsonDeserializer<UUID> {
        @Override
        @NotNull
        public UUID deserialize(@NotNull JsonElement json, @NotNull Type type, @NotNull JsonDeserializationContext context) {
            if (json instanceof JsonPrimitive primitive && primitive.isString()) {
                return requireRequestId(primitive.getAsString());
            }
            throw new JsonParseException("Invalid database authentication requestId");
        }
    }

    @NotNull
    private static UUID requireRequestId(@NotNull String text) {
        UUID id = parseRequestId(text);
        if (id == null) {
            throw new JsonParseException("Invalid database authentication requestId");
        }
        return id;
    }

    @Nullable
    public static Challenge readChallenge(@Nullable DDMcpFunctionResult result) {
        if (result == null || !result.error()) {
            return null;
        }
        Object value = result.value();
        if (value instanceof Challenge challenge) {
            return challenge;
        }
        UUID requestId = switch (value) {
            case Map<?, ?> fields -> switch (fields.get(CHALLENGE_ID_FIELD)) {
                case UUID id -> id;
                case String id -> parseRequestId(id);
                case null, default -> null;
            };
            case JsonObject fields -> fields.get(CHALLENGE_ID_FIELD) instanceof JsonPrimitive id && id.isString()
                ? parseRequestId(id.getAsString()) : null;
            case null, default -> null;
        };
        return requestId == null ? null : new Challenge(requestId, readResumeFlag(value));
    }

    /**
     * Returns the ID of a database authentication challenge.
     *
     * @deprecated Use {@link #readChallenge(DDMcpFunctionResult)}.
     */
    @Deprecated
    @Nullable
    public static UUID requestId(@Nullable DDMcpFunctionResult result) {
        var challenge = readChallenge(result);
        return challenge == null ? null : challenge.databaseAuthenticationRequestId();
    }

    /**
     * Returns whether a database authentication challenge supports resuming the function.
     *
     * @deprecated Use {@link #readChallenge(DDMcpFunctionResult)}.
     */
    @Deprecated
    public static boolean supportsAuthenticatedResume(@NotNull DDMcpFunctionResult result) {
        return Boolean.TRUE.equals(readResumeFlag(result.value()));
    }

    @Nullable
    private static Boolean readResumeFlag(@Nullable Object value) {
        return switch (value) {
            case Challenge challenge -> challenge.authenticatedResume();
            case Map<?, ?> fields -> fields.get(AUTHENTICATED_RESUME_FIELD) instanceof Boolean flag ? flag : null;
            case JsonObject fields -> fields.get(AUTHENTICATED_RESUME_FIELD) instanceof JsonPrimitive flag && flag.isBoolean()
                ? flag.getAsBoolean() : null;
            case null, default -> null;
        };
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
