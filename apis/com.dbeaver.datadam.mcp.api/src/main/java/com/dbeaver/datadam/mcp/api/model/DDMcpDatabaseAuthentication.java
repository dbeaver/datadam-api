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
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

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

    public static final String PROPERTY_MODEL_PREFIX = "properties:";
    private static final Pattern ID = Pattern.compile("[a-zA-Z][a-zA-Z0-9_.-]{0,127}");
    private static final int MAX_FIELDS = 32;

    private static final String CHALLENGE_ID_FIELD = "databaseAuthenticationRequestId";
    private static final String AUTHENTICATED_RESUME_FIELD = "authenticatedResume";

    private DDMcpDatabaseAuthentication() {
    }

    public enum Operation {
        DESCRIBE, SUBMIT, START_OAUTH, COMPLETE_OAUTH, CANCEL_OAUTH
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

        private static boolean oauthParameters(@NotNull Map<String, String> values, @NotNull String key) {
            String value = values.get(key);
            return values.size() == 2 && values.containsKey("state") && parseRequestId(values.get("state")) != null
                && value != null && !value.isBlank() && value.length() <= 8192 && !value.contains("\r") && !value.contains("\n");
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
            } else if (operation != Operation.SUBMIT) {
                boolean valid = switch (operation) {
                    case START_OAUTH -> credentials.isEmpty() || oauthParameters(credentials, "redirectUri");
                    case COMPLETE_OAUTH -> oauthParameters(credentials, "code");
                    case CANCEL_OAUTH -> credentials.size() == 1 && credentials.containsKey("state")
                        && parseRequestId(credentials.get("state")) != null;
                    default -> false;
                };
                if (!valid || authModel != null) {
                    throw new IllegalArgumentException("Invalid OAuth operation");
                }
            } else {
                if (NATIVE_AUTH_MODEL.equals(authModel)) {
                    Native.validate(credentials);
                } else if (!isPropertyModel(authModel) || credentials.isEmpty() || credentials.size() > MAX_FIELDS
                    || credentials.entrySet().stream().anyMatch(e -> !validId(e.getKey()) || e.getValue().length() > 8192)) {
                    throw new IllegalArgumentException("Invalid database authentication properties");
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
                case "START_OAUTH" -> Operation.START_OAUTH;
                case "COMPLETE_OAUTH" -> Operation.COMPLETE_OAUTH;
                case "CANCEL_OAUTH" -> Operation.CANCEL_OAUTH;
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
        FORM, REDIRECT
    }

    private static boolean isPropertyModel(@Nullable String modelId) {
        return modelId != null && modelId.startsWith(PROPERTY_MODEL_PREFIX)
            && validId(modelId.substring(PROPERTY_MODEL_PREFIX.length()))
            && !modelId.equals(PROPERTY_MODEL_PREFIX + NATIVE_AUTH_MODEL);
    }

    private static boolean validId(@NotNull String id) {
        return ID.matcher(id).matches() && !"constructor".equals(id) && !"prototype".equals(id);
    }

    public enum FieldType {
        TEXT, PASSWORD, BOOLEAN, SELECT
    }

    public record Field(
        @SerializedName("id") @NotNull String id,
        @SerializedName("type") @NotNull FieldType type,
        @SerializedName("required") boolean required,
        @SerializedName("defaultValue") @Nullable String defaultValue,
        @SerializedName("label") @Nullable String label,
        @SerializedName("options") @Nullable List<String> options
    ) {
        public Field(@NotNull String id, @NotNull FieldType type, boolean required, @Nullable String defaultValue) {
            this(id, type, required, defaultValue, null, null);
        }

        public Field {
            Objects.requireNonNull(type, "type");
            if (!validId(id) || label != null && !validText(label, 128)) {
                throw new IllegalArgumentException("Invalid database authentication field");
            }
            if (options != null) {
                options = List.copyOf(options);
            }
            if (type == FieldType.SELECT ? options == null || options.isEmpty() || options.size() > 64
                || new HashSet<>(options).size() != options.size() || options.stream().anyMatch(value -> !validText(value, 128))
                : options != null) {
                throw new IllegalArgumentException("Invalid database authentication options");
            }
            if (defaultValue != null && !(type == FieldType.TEXT && NATIVE_USER_NAME.equals(id) && validText(defaultValue, 1024))
                && !(type == FieldType.BOOLEAN && isBooleanValue(defaultValue))) {
                throw new IllegalArgumentException("Invalid authentication field default");
            }
        }

        private static boolean validText(@NotNull String value, int limit) {
            return !value.isBlank() && isSingleLine(value, limit);
        }

        private static boolean isBooleanValue(@NotNull String value) {
            return "true".equals(value) || "false".equals(value);
        }

        private static boolean isSingleLine(@NotNull String value, int limit) {
            return value.length() <= limit && !value.contains("\r") && !value.contains("\n");
        }

        public boolean accepts(@Nullable String value) {
            if (value == null) {
                return false;
            }
            return switch (type) {
                case TEXT -> required ? validText(value, 1024) : isSingleLine(value, 1024);
                case PASSWORD -> value.length() <= 8192 && (!required || !value.isEmpty());
                case BOOLEAN -> isBooleanValue(value);
                case SELECT -> value.isEmpty() ? !required : options.contains(value);
            };
        }
    }

    public record Authentication(
        @SerializedName("modelId") @NotNull String modelId,
        @SerializedName("type") @NotNull Interaction type,
        @SerializedName("fields") @NotNull List<Field> fields,
        @SerializedName("provider") @Nullable String provider,
        @SerializedName("authorizationUrl") @Nullable String authorizationUrl
    ) {
        public Authentication(@NotNull String modelId, @NotNull Interaction type, @NotNull List<Field> fields) {
            this(modelId, type, fields, null, null);
        }

        @NotNull
        public static Authentication redirect(@NotNull String provider, @Nullable String url) {
            return new Authentication("oauth", Interaction.REDIRECT, List.of(), provider, url);
        }

        public Authentication {
            fields = List.copyOf(fields);
            if (type == Interaction.REDIRECT) {
                if (!"oauth".equals(modelId) || !fields.isEmpty() || provider == null || !provider.matches("[a-zA-Z0-9][a-zA-Z0-9.-]{0,252}")
                    || authorizationUrl != null && !validAuthorizationUrl(provider, authorizationUrl)) {
                    throw new IllegalArgumentException("Invalid OAuth redirect");
                }
            } else if (provider != null || authorizationUrl != null) {
                throw new IllegalArgumentException("Unexpected redirect parameters");
            } else if (NATIVE_AUTH_MODEL.equals(modelId)) {
                Native.validate(type, fields);
            } else if (!isPropertyModel(modelId) || type != Interaction.FORM || fields.isEmpty() || fields.size() > MAX_FIELDS
                || fields.stream().map(Field::id).distinct().count() != fields.size()
                || fields.stream().noneMatch(field -> field.type() == FieldType.PASSWORD)
                || fields.stream().anyMatch(field -> field.label() == null
                    || field.type() != FieldType.BOOLEAN && field.defaultValue() != null)) {
                throw new IllegalArgumentException("Unsupported database authentication form");
            }
        }

        private static boolean validAuthorizationUrl(@NotNull String provider, @NotNull String url) {
            try {
                var uri = URI.create(url);
                if (url.length() > 16384 || !"https".equalsIgnoreCase(uri.getScheme()) || !provider.equalsIgnoreCase(uri.getHost())
                    || uri.getRawUserInfo() != null || uri.getRawFragment() != null || uri.getRawQuery() == null) {
                    return false;
                }
                return validAuthorizationParameters(parameters(uri));
            } catch (IllegalArgumentException ignored) {
                return false;
            }
        }

        private static boolean validAuthorizationParameters(@NotNull Map<String, String> query) {
            return "code".equals(query.get("response_type")) && "S256".equals(query.get("code_challenge_method"))
                && query.getOrDefault("code_challenge", "").matches("[A-Za-z0-9_-]{43}")
                && !query.containsKey("client_secret") && !query.containsKey("code_verifier")
                && query.containsKey("state") && query.containsKey("redirect_uri");
        }

        @NotNull
        private static Map<String, String> parameters(@NotNull URI uri) {
            var values = new LinkedHashMap<String, String>();
            for (String parameter : uri.getRawQuery().split("&")) {
                var pair = parameter.split("=", 2);
                String key = URLDecoder.decode(pair[0], StandardCharsets.UTF_8);
                String value = pair.length == 2 ? URLDecoder.decode(pair[1], StandardCharsets.UTF_8) : "";
                if (values.putIfAbsent(key, value) != null) {
                    throw new IllegalArgumentException("Duplicate OAuth parameter");
                }
            }
            return values;
        }

        public boolean matchesRedirect(@NotNull String state, @NotNull String redirectUri) {
            if (authorizationUrl == null) {
                return false;
            }
            var query = parameters(URI.create(authorizationUrl));
            return state.equals(query.get("state")) && redirectUri.equals(query.get("redirect_uri"));
        }

        @NotNull
        @Override
        public String toString() {
            return "Database authentication " + type;
        }

        public boolean accepts(@NotNull Map<String, String> credentials) {
            if (type != Interaction.FORM) {
                return false;
            }
            if (NATIVE_AUTH_MODEL.equals(modelId) && !Native.acceptsPassword(credentials.get(NATIVE_USER_PASSWORD))) {
                return false;
            }
            return credentials.size() == fields.size() && fields.stream().allMatch(field -> field.accepts(credentials.get(field.id())));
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

        static boolean acceptsPassword(@Nullable String password) {
            return password != null && password.length() <= 4096;
        }

        static void validate(@NotNull Map<String, String> credentials) {
            String username = credentials.get(NATIVE_USER_NAME);
            String password = credentials.get(NATIVE_USER_PASSWORD);
            if (credentials.size() != 2 || username == null || username.isBlank() || username.length() > 1024
                || !acceptsPassword(password)) {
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
