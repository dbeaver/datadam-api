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
import java.util.LinkedHashMap;
import java.util.List;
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
    public static final String RPC_DEADLINE_FIELD = "rpcDeadlineEpochMillis";

    public static final String NATIVE_AUTH_MODEL = "native";
    public static final String NATIVE_USER_NAME = "userName";
    public static final String NATIVE_USER_PASSWORD = "userPassword";

    private static final String CHALLENGE_ID_FIELD = "databaseAuthenticationRequestId";
    private static final String AUTHENTICATED_RESUME_FIELD = "authenticatedResume";

    private DDMcpDatabaseAuthentication() {
    }

    public enum Operation {
        DESCRIBE, SUBMIT
    }

    @JsonAdapter(value = RequestReader.class, nullSafe = false)
    public record Request(
        @SerializedName("authModel") @Nullable String authModel,
        @SerializedName("functionId") @NotNull String functionId,
        @SerializedName("requestId") @NotNull UUID requestId,
        @SerializedName("credentials") @NotNull Map<String, String> credentials,
        @SerializedName("operation") @NotNull Operation operation,
        @SerializedName(RPC_DEADLINE_FIELD) @Nullable Long rpcDeadlineEpochMillis
    ) {
        public Request(
            @Nullable String authModel, @NotNull String functionId, @NotNull UUID requestId,
            @NotNull Map<String, String> credentials, @NotNull Operation operation
        ) {
            this(authModel, functionId, requestId, credentials, operation, null);
        }

        @NotNull
        public static Request describe(@NotNull String functionId, @NotNull UUID requestId) {
            return new Request(null, functionId, requestId, Map.of(), Operation.DESCRIBE);
        }

        @NotNull
        public static Request submit(
            @NotNull String functionId, @NotNull UUID requestId, @NotNull String modelId, @NotNull Map<String, String> values
        ) {
            return new Request(modelId, functionId, requestId, values, Operation.SUBMIT);
        }

        public Request {
            Objects.requireNonNull(functionId, "functionId");
            Objects.requireNonNull(requestId, "requestId");
            Objects.requireNonNull(operation, "operation");
            if (functionId.isBlank() || functionId.length() > 256) {
                throw new IllegalArgumentException("Invalid database authentication function ID");
            }
            credentials = Map.copyOf(credentials);
            if (operation == Operation.DESCRIBE) {
                if (!credentials.isEmpty() || authModel != null) {
                    throw new IllegalArgumentException("Invalid database authentication lookup");
                }
            } else {
                switch (authModel) {
                    case NATIVE_AUTH_MODEL -> Native.validate(credentials);
                    case null, default -> throw new IllegalArgumentException("Unsupported database authentication model");
                }
            }
        }

        @Override
        @NotNull
        public String toString() {
            return "Database authentication request";
        }
    }

    // Gson's default record reader coerces values to strings and can include credentials in constructor errors.
    private static final class RequestReader implements JsonDeserializer<Request> {
        @Override
        @NotNull
        public Request deserialize(@NotNull JsonElement json, @NotNull Type type, @NotNull JsonDeserializationContext context) {
            if (!(json instanceof JsonObject fields) || !(fields.get("credentials") instanceof JsonObject properties)) {
                throw new JsonParseException("Invalid database authentication request");
            }
            UUID id = parseRequestId(string(fields.get("requestId")));
            if (id == null) {
                throw new JsonParseException("Invalid database authentication request ID");
            }
            var credentials = new LinkedHashMap<String, String>();
            properties.entrySet().forEach(entry -> credentials.put(entry.getKey(), string(entry.getValue())));
            var modelId = fields.get("authModel");
            String model = modelId == null || modelId.isJsonNull() ? null : string(modelId);
            String function = string(fields.get("functionId"));
            Operation operation = switch (string(fields.get("operation"))) {
                case "DESCRIBE" -> Operation.DESCRIBE;
                case "SUBMIT" -> Operation.SUBMIT;
                default -> throw new JsonParseException("Unknown database authentication operation");
            };
            return new Request(model, function, id, credentials, operation, readDeadline(fields.get(RPC_DEADLINE_FIELD)));
        }

        @Nullable
        private static Long readDeadline(@Nullable JsonElement deadline) {
            if (deadline == null || deadline.isJsonNull()) {
                return null;
            }
            if (deadline instanceof JsonPrimitive number && number.isNumber()) {
                try {
                    return number.getAsBigDecimal().longValueExact();
                } catch (ArithmeticException | NumberFormatException ignored) {
                    // Do not include request data in the error.
                }
            }
            throw new JsonParseException("Invalid database authentication deadline");
        }

        @NotNull
        private static String string(@Nullable JsonElement value) {
            if (value instanceof JsonPrimitive primitive && primitive.isString()) {
                return primitive.getAsString();
            }
            throw new JsonParseException("Invalid database authentication field");
        }
    }

    public enum Interaction {
        FORM
    }

    public enum FieldType {
        TEXT, PASSWORD
    }

    public record Field(
        @SerializedName("id") @NotNull String id,
        @SerializedName("type") @NotNull FieldType type,
        @SerializedName("required") boolean required,
        @SerializedName("defaultValue") @Nullable String defaultValue
    ) {
        public Field {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(type, "type");
            if (defaultValue != null && (type != FieldType.TEXT || defaultValue.isBlank() || defaultValue.length() > 1024
                || defaultValue.contains("\r") || defaultValue.contains("\n"))) {
                throw new IllegalArgumentException("Invalid authentication field default");
            }
        }
    }

    /** Only explicitly supported models and fields may cross the Desktop/browser boundary. */
    public record Authentication(
        @SerializedName("modelId") @NotNull String modelId,
        @SerializedName("type") @NotNull Interaction type,
        @SerializedName("fields") @NotNull List<Field> fields
    ) {
        public Authentication {
            fields = List.copyOf(fields);
            switch (modelId) {
                case NATIVE_AUTH_MODEL -> Native.validate(type, fields);
                case null, default -> throw new IllegalArgumentException("Unsupported database authentication model");
            }
        }

        @NotNull
        public static Authentication nativeForm(@Nullable String username, boolean passwordRequired) {
            return new Authentication(NATIVE_AUTH_MODEL, Interaction.FORM, Native.fields(username, passwordRequired));
        }
    }

    private static final class Native {
        @NotNull
        static List<Field> fields(@Nullable String username, boolean passwordRequired) {
            return List.of(new Field(NATIVE_USER_NAME, FieldType.TEXT, true, username),
                new Field(NATIVE_USER_PASSWORD, FieldType.PASSWORD, passwordRequired, null));
        }

        static void validate(@NotNull Interaction type, @NotNull List<Field> fields) {
            if (type != Interaction.FORM || fields.size() != 2
                || !fields(fields.getFirst().defaultValue(), fields.getLast().required()).equals(fields)) {
                throw new IllegalArgumentException("Unsupported database authentication form");
            }
        }

        static void validate(@NotNull Map<String, String> credentials) {
            String username = credentials.get(NATIVE_USER_NAME);
            String password = credentials.get(NATIVE_USER_PASSWORD);
            if (credentials.size() != 2 || username == null || username.isBlank() || username.length() > 1024
                || password == null || password.length() > 4096) {
                throw new IllegalArgumentException("Invalid database credentials");
            }
        }
    }

    public record Response(
        @SerializedName(value = "status", alternate = "Status") @NotNull Status status,
        @SerializedName(value = "connectionName", alternate = {"connection_name", "ConnectionName"}) @Nullable String connectionName,
        @SerializedName("authentication") @Nullable Authentication authentication
    ) {
        public Response(@NotNull Status status, @Nullable String connectionName) {
            this(status, connectionName, null);
        }

        public Response {
            if ((status == Status.PENDING) != (authentication != null)) {
                throw new IllegalArgumentException("Authentication description required exactly for pending requests");
            }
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
    static UUID parseRequestId(@NotNull String id) {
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
