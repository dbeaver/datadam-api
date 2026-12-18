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

import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.google.gson.annotations.SerializedName;
import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;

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

    public static final String NATIVE_AUTH_MODEL = "native";
    public static final String NATIVE_USER_NAME = "userName";
    public static final String NATIVE_USER_PASSWORD = "userPassword";

    private static final String CHALLENGE_ID_FIELD = "databaseAuthenticationRequestId";
    private static final String AUTHENTICATED_RESUME_FIELD = "authenticatedResume";

    private DDMcpDatabaseAuthentication() {
    }

    public record Request(
        @SerializedName("authModel") @NotNull String authModel,
        @SerializedName("functionId") @NotNull String functionId,
        @SerializedName("requestId") @NotNull UUID requestId,
        @SerializedName("credentials") @NotNull Map<String, String> credentials
    ) {
        public Request {
            Objects.requireNonNull(functionId, "functionId");
            Objects.requireNonNull(requestId, "requestId");
            if (!NATIVE_AUTH_MODEL.equals(authModel)) {
                throw new IllegalArgumentException("Unsupported database authentication model");
            }
            if (functionId.isBlank() || functionId.length() > 256) {
                throw new IllegalArgumentException("Invalid database authentication function ID");
            }
            Objects.requireNonNull(credentials, "credentials");
            if (!credentials.isEmpty()) {
                String username = credentials.get(NATIVE_USER_NAME);
                String password = credentials.get(NATIVE_USER_PASSWORD);
                if (credentials.size() != 2 || username == null || username.isBlank() || username.length() > 1024
                    || password == null || password.length() > 4096) {
                    throw new IllegalArgumentException("Invalid database credentials");
                }
            }
            credentials = Map.copyOf(credentials);
        }

        @Override
        @NotNull
        public String toString() {
            return "Database authentication request";
        }
    }

    public record Response(
        @SerializedName(value = "status", alternate = "Status") @NotNull Status status,
        @SerializedName(value = "connectionName", alternate = {"connection_name", "ConnectionName"}) @Nullable String connectionName
    ) {
        public Response {
            Objects.requireNonNull(status, "status");
        }
    }

    public record Challenge(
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

    @Nullable
    public static Challenge readChallenge(@Nullable DDMcpFunctionResult result) {
        if (result == null || !result.error()) {
            return null;
        }
        Object value = result.value();
        if (value instanceof Challenge challenge) {
            return challenge;
        }
        UUID requestId = readRequestId(value);
        return requestId == null ? null : new Challenge(requestId, readResumeFlag(value));
    }

    @Nullable
    private static UUID readRequestId(@Nullable Object value) {
        return switch (value) {
            case Map<?, ?> fields -> switch (fields.get(CHALLENGE_ID_FIELD)) {
                case UUID id -> id;
                case String id -> parseRequestId(id);
                case null, default -> null;
            };
            case JsonObject fields -> fields.get(CHALLENGE_ID_FIELD) instanceof JsonPrimitive id && id.isString()
                ? parseRequestId(id.getAsString()) : null;
            case null, default -> null;
        };
    }

    @Nullable
    private static Boolean readResumeFlag(@Nullable Object value) {
        return switch (value) {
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
