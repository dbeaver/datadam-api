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
package com.dbeaver.datadam.dam.remote.api;

import com.dbeaver.datadam.dam.remote.api.model.DDRemoteDamAuthenticationRequest;
import com.dbeaver.datadam.dam.remote.api.model.DDRemoteDamHandshakeRequest;
import com.dbeaver.datadam.dam.remote.api.model.DDRemoteDamHandshakeResponse;
import com.dbeaver.datadam.dam.remote.api.model.DDRemoteDamMessage;
import com.dbeaver.datadam.dam.remote.api.model.DDRemoteDamPayload;
import com.dbeaver.datadam.dam.remote.api.model.DDRemoteDamRegistrationRequest;
import com.dbeaver.datadam.dam.remote.api.model.DDRemoteDamSecret;
import com.dbeaver.datadam.dam.remote.api.model.DDRemoteDamSessionRequest;
import com.dbeaver.datadam.dam.remote.api.model.DDRemoteDamSettings;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.google.gson.ToNumberPolicy;
import com.google.gson.reflect.TypeToken;
import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public final class DDRemoteDamProtocol {
    private static final Gson GSON = new GsonBuilder().serializeNulls().setObjectToNumberStrategy(ToNumberPolicy.BIG_DECIMAL).create();
    private static final TypeToken<Map<String, Object>> PAYLOAD_TYPE = new TypeToken<>() { };
    public static final String WEBSOCKET_PATH = "/ws";
    public static final int WIRE_VERSION = 2;
    public static final String TYPE_HANDSHAKE_REQUEST = "hello";
    public static final String TYPE_HANDSHAKE_RESPONSE = "ready";
    public static final String TYPE_AUTHENTICATION_REQUEST = "authenticate";
    private static final String TYPE_RECONNECT_REQUEST = "resume";
    public static final int PROTOCOL_ERROR = 1002;
    public static final int REGISTRATION_LIMIT_EXCEEDED = 4409;
    public static final int RESUME_REJECTED = 4410;
    public static final int RESUME_EXPIRED = 4411;
    public static final int DAM_REGISTRATION_REJECTED = 4412;
    public static final int PROTOCOL_VERSION_UNSUPPORTED = 4413;
    private static final Set<String> CONTROL_TYPES = Set.of(
        TYPE_HANDSHAKE_REQUEST, TYPE_HANDSHAKE_RESPONSE, TYPE_AUTHENTICATION_REQUEST, TYPE_RECONNECT_REQUEST);

    private static final String FIELD_TOPIC = "topic";
    private static final String FIELD_TYPE = "type";
    private static final String FIELD_PAYLOAD = "payload";
    private static final String FIELD_WIRE_VERSION = "wireVersion";
    private static final String FIELD_APP_DEPLOYMENT_ID = "appDeploymentId";
    private static final String FIELD_APP_INSTANCE_ID = "appInstanceId";
    private static final String FIELD_WORKSPACE_ID = "workspaceId";
    private static final String FIELD_CLIENT_DAM_ID = "clientDamId";
    private static final String FIELD_PRODUCT = "product";
    private static final String FIELD_VERSION = "version";
    private static final String FIELD_PROTOCOL_VERSION = "protocolVersion";
    private static final String FIELD_SUGGESTED_NAME = "suggestedName";
    private static final String FIELD_DAM_SESSION_ID = "damSessionId";
    private static final String FIELD_DAM_SECRET = "damSecret";
    private static final String FIELD_ACCOUNT_ID = "accountId";

    private DDRemoteDamProtocol() {
    }

    @NotNull
    public static String encode(@NotNull DDRemoteDamMessage message) {
        JsonObject envelope = envelope(message.type(), GSON.toJsonTree(message.payload()).getAsJsonObject());
        if (message.topic() != null) {
            envelope.addProperty(FIELD_TOPIC, message.topic());
        } else {
            requireDirectMessageType(message.type());
        }
        return envelope.toString();
    }

    @NotNull
    public static Map<String, Object> decodePayload(@NotNull String payload) {
        return DDRemoteDamPayload.copyOf(GSON.fromJson(parseEnvelope(payload), PAYLOAD_TYPE));
    }

    @NotNull
    public static DDRemoteDamMessage decode(@NotNull String message) {
        return decodeMessage(parseEnvelope(message));
    }

    /** Parses once and returns a typed control request or application message, never an envelope tree. */
    @NotNull
    public static DDRemoteDamSessionRequest decodeSessionRequest(@NotNull String message) {
        JsonObject envelope = parseEnvelope(message);
        if (!envelope.has(FIELD_TOPIC) && TYPE_AUTHENTICATION_REQUEST.equals(readString(envelope, FIELD_TYPE))) {
            return new DDRemoteDamAuthenticationRequest(readString(readPayload(envelope), "accessToken"));
        }
        return decodeMessage(envelope);
    }

    @NotNull
    private static DDRemoteDamMessage decodeMessage(@NotNull JsonObject envelope) {
        String type = readString(envelope, FIELD_TYPE);
        String topic = envelope.has(FIELD_TOPIC) ? readString(envelope, FIELD_TOPIC) : null;
        if (topic == null) {
            requireDirectMessageType(type);
        }
        return new DDRemoteDamMessage(
            topic,
            type,
            GSON.fromJson(readPayload(envelope), PAYLOAD_TYPE)
        );
    }

    private static void requireDirectMessageType(@NotNull String type) {
        if (CONTROL_TYPES.contains(type)) {
            throw new IllegalArgumentException("Expected an application message");
        }
    }

    /** Renews the authenticated identity without replacing the desktop connection. */
    @NotNull
    public static String encodeAuthenticationRequest(@NotNull String accessToken) {
        if (accessToken == null || accessToken.isBlank()) {
            throw new IllegalArgumentException("Expected a non-blank access token");
        }
        JsonObject payload = new JsonObject();
        payload.addProperty("accessToken", accessToken);
        return envelope(TYPE_AUTHENTICATION_REQUEST, payload).toString();
    }

    public static boolean isAuthenticationRequest(@NotNull String message) {
        JsonObject envelope = parseEnvelope(message);
        return !envelope.has(FIELD_TOPIC) && TYPE_AUTHENTICATION_REQUEST.equals(readString(envelope, FIELD_TYPE));
    }

    @NotNull
    public static String decodeAuthenticationRequest(@NotNull String message) {
        return readString(readControlPayload(message, TYPE_AUTHENTICATION_REQUEST), "accessToken");
    }

    @NotNull
    public static String encodeHandshakeRequest(@NotNull DDRemoteDamHandshakeRequest hello) {
        return envelope(TYPE_HANDSHAKE_REQUEST, writeHandshakePayload(hello)).toString();
    }

    @NotNull
    public static String encodeHandshakeRequest(@NotNull DDRemoteDamHandshakeRequest hello, @NotNull DDRemoteDamSecret damSecret) {
        JsonObject payload = writeHandshakePayload(hello);
        payload.addProperty(FIELD_DAM_SECRET, damSecret.value());
        return envelope(TYPE_HANDSHAKE_REQUEST, payload).toString();
    }

    @NotNull
    private static JsonObject writeHandshakePayload(@NotNull DDRemoteDamHandshakeRequest hello) {
        JsonObject payload = wireVersionedPayload();
        payload.addProperty(FIELD_APP_DEPLOYMENT_ID, hello.appDeploymentId());
        payload.addProperty(FIELD_APP_INSTANCE_ID, hello.appInstanceId());
        payload.addProperty(FIELD_WORKSPACE_ID, hello.workspaceId());
        payload.addProperty(FIELD_CLIENT_DAM_ID, hello.clientDamId());
        payload.addProperty(FIELD_PRODUCT, hello.product());
        payload.addProperty(FIELD_VERSION, hello.version());
        if (hello.protocolVersion() != null) {
            payload.addProperty(FIELD_PROTOCOL_VERSION, hello.protocolVersion());
        }
        if (hello.suggestedName() != null) {
            payload.addProperty(FIELD_SUGGESTED_NAME, hello.suggestedName());
        }
        return payload;
    }

    @NotNull
    public static String encodeReconnectRequest(@NotNull DDRemoteDamRegistrationRequest.Resume request) {
        JsonObject payload = wireVersionedPayload();
        payload.addProperty(FIELD_DAM_SESSION_ID, request.damSessionId());
        payload.addProperty(FIELD_DAM_SECRET, request.damSecret().value());
        return envelope(TYPE_RECONNECT_REQUEST, payload).toString();
    }

    @NotNull
    public static DDRemoteDamHandshakeRequest decodeHandshakeRequest(@NotNull String message) {
        var payload = readControlPayload(message, TYPE_HANDSHAKE_REQUEST);
        requireWireVersion(payload);
        return readHandshakeRequest(payload);
    }

    @NotNull
    public static DDRemoteDamRegistrationRequest decodeRegistrationRequest(@NotNull String message) {
        var frame = readRegistrationFrame(message);
        requireWireVersion(frame.payload());
        return readRegistrationRequest(frame);
    }

    @NotNull
    public static NegotiatedRegistration negotiateRegistration(@NotNull String message) {
        var frame = readRegistrationFrame(message);
        var version = selectWireVersion(frame.payload());
        return new NegotiatedRegistration(version, readRegistrationRequest(frame));
    }

    @NotNull
    private static RegistrationFrame readRegistrationFrame(@NotNull String message) {
        JsonObject envelope = parseEnvelope(message);
        if (envelope.has(FIELD_TOPIC)) {
            throw new IllegalArgumentException("Expected a registration request");
        }
        String type = readString(envelope, FIELD_TYPE);
        if (!TYPE_HANDSHAKE_REQUEST.equals(type) && !TYPE_RECONNECT_REQUEST.equals(type)) {
            throw new IllegalArgumentException("Expected a registration request");
        }
        return new RegistrationFrame(type, readPayload(envelope));
    }

    @NotNull
    private static DDRemoteDamRegistrationRequest readRegistrationRequest(@NotNull RegistrationFrame frame) {
        JsonObject payload = frame.payload();
        if (TYPE_RECONNECT_REQUEST.equals(frame.type())) {
            return new DDRemoteDamRegistrationRequest.Resume(readString(payload, FIELD_DAM_SESSION_ID), readDamSecret(payload));
        }
        var hello = readHandshakeRequest(payload);
        return payload.has(FIELD_DAM_SECRET) ? new DDRemoteDamRegistrationRequest.Hello(hello, readDamSecret(payload)) : hello;
    }

    @NotNull
    private static DDRemoteDamSecret readDamSecret(@NotNull JsonObject payload) {
        return new DDRemoteDamSecret(readString(payload, FIELD_DAM_SECRET));
    }

    @NotNull
    private static DDRemoteDamHandshakeRequest readHandshakeRequest(@NotNull JsonObject payload) {
        if (payload.has(FIELD_DAM_SESSION_ID)) {
            throw new IllegalArgumentException("Dam session ID requires a resume request");
        }
        return new DDRemoteDamHandshakeRequest(
            readString(payload, FIELD_APP_DEPLOYMENT_ID),
            readString(payload, FIELD_APP_INSTANCE_ID),
            readString(payload, FIELD_WORKSPACE_ID),
            readString(payload, FIELD_CLIENT_DAM_ID),
            readString(payload, FIELD_PRODUCT),
            readString(payload, FIELD_VERSION),
            payload.has(FIELD_SUGGESTED_NAME) && !payload.get(FIELD_SUGGESTED_NAME).isJsonNull()
                ? readString(payload, FIELD_SUGGESTED_NAME) : null,
            payload.has(FIELD_PROTOCOL_VERSION) && !payload.get(FIELD_PROTOCOL_VERSION).isJsonNull()
                ? readString(payload, FIELD_PROTOCOL_VERSION) : null
        );
    }

    @NotNull
    public static String encodeHandshakeResponse(@NotNull DDRemoteDamHandshakeResponse ready) {
        return writeHandshakeResponse(ready, wireVersionedPayload());
    }

    @NotNull
    public static String encodeV1HandshakeResponse(@NotNull DDRemoteDamHandshakeResponse ready) {
        return writeHandshakeResponse(ready, new JsonObject());
    }

    @NotNull
    private static String writeHandshakeResponse(@NotNull DDRemoteDamHandshakeResponse ready, @NotNull JsonObject payload) {
        payload.addProperty(FIELD_DAM_SESSION_ID, ready.damSessionId());
        payload.addProperty(FIELD_ACCOUNT_ID, ready.accountId().toString());
        payload.add("settings", new Gson().toJsonTree(ready.settings()));
        if (ready.authenticationRefresh()) {
            payload.addProperty("authenticationRefresh", true);
        }
        return envelope(TYPE_HANDSHAKE_RESPONSE, payload).toString();
    }

    @NotNull
    public static DDRemoteDamHandshakeResponse decodeHandshakeResponse(@NotNull String message) {
        JsonObject payload = readControlPayload(message, TYPE_HANDSHAKE_RESPONSE);
        requireWireVersion(payload);
        return readHandshakeResponse(payload);
    }

    @NotNull
    public static NegotiatedReady negotiateReady(@NotNull String message) {
        var payload = readControlPayload(message, TYPE_HANDSHAKE_RESPONSE);
        var version = selectWireVersion(payload);
        return new NegotiatedReady(version, readHandshakeResponse(payload));
    }

    @NotNull
    private static DDRemoteDamHandshakeResponse readHandshakeResponse(@NotNull JsonObject payload) {
        DDRemoteDamSettings settings = DDRemoteDamSettings.EMPTY;
        if (payload.has("settings")) {
            JsonElement value = payload.get("settings");
            if (!value.isJsonObject()) {
                throw new IllegalArgumentException("Expected a settings object");
            }
            settings = new DDRemoteDamSettings(readSettings(value.getAsJsonObject().get("account")),
                readSettings(value.getAsJsonObject().get("dam")));
        }
        JsonElement authenticationRefresh = payload.get("authenticationRefresh");
        if (authenticationRefresh != null
            && (!authenticationRefresh.isJsonPrimitive() || !authenticationRefresh.getAsJsonPrimitive().isBoolean())) {
            throw new IllegalArgumentException("Expected an authenticationRefresh boolean");
        }
        UUID accountId = UUID.fromString(readString(payload, FIELD_ACCOUNT_ID));
        return new DDRemoteDamHandshakeResponse(readString(payload, FIELD_DAM_SESSION_ID), settings,
            authenticationRefresh != null && authenticationRefresh.getAsBoolean(), accountId);
    }

    @NotNull
    private static JsonObject wireVersionedPayload() {
        var payload = new JsonObject();
        payload.addProperty(FIELD_WIRE_VERSION, WIRE_VERSION);
        return payload;
    }

    private static void requireWireVersion(@NotNull JsonObject payload) {
        if (selectWireVersion(payload) != WireVersion.V2) {
            throw new VersionMismatchException();
        }
    }

    @NotNull
    private static WireVersion selectWireVersion(@NotNull JsonObject payload) {
        JsonElement offered = payload.get(FIELD_WIRE_VERSION);
        if (offered == null) {
            return WireVersion.V1;
        }
        if (offered instanceof JsonPrimitive version && version.isNumber()) {
            for (var candidate : WireVersion.values()) {
                if (candidate.literal.equals(version.getAsString())) {
                    return candidate;
                }
            }
        }
        throw new VersionMismatchException();
    }

    @NotNull
    private static Map<String, String> readSettings(@Nullable JsonElement value) {
        if (value == null || !value.isJsonObject()) {
            throw new IllegalArgumentException("Expected a settings map");
        }
        Map<String, String> settings = new HashMap<>();
        for (var entry : value.getAsJsonObject().entrySet()) {
            if (!entry.getValue().isJsonPrimitive() || !entry.getValue().getAsJsonPrimitive().isString()) {
                throw new IllegalArgumentException("Expected a string setting value");
            }
            settings.put(entry.getKey(), entry.getValue().getAsString());
        }
        return settings;
    }

    @NotNull
    private static JsonObject envelope(@NotNull String type, @NotNull JsonObject payload) {
        JsonObject envelope = new JsonObject();
        envelope.addProperty(FIELD_TYPE, type);
        envelope.add(FIELD_PAYLOAD, payload);
        return envelope;
    }

    @NotNull
    private static JsonObject parseEnvelope(@NotNull String message) {
        try {
            JsonElement parsed = JsonParser.parseString(message);
            if (!parsed.isJsonObject()) {
                throw new IllegalArgumentException("Expected a message object");
            }
            return parsed.getAsJsonObject();
        } catch (JsonParseException e) {
            throw new IllegalArgumentException("Invalid message JSON", e);
        }
    }

    @NotNull
    private static JsonObject readControlPayload(@NotNull String message, @NotNull String expectedType) {
        JsonObject envelope = parseEnvelope(message);
        if (envelope.has(FIELD_TOPIC) || !expectedType.equals(readString(envelope, FIELD_TYPE))) {
            throw new IllegalArgumentException("Expected a " + expectedType + " message");
        }
        return readPayload(envelope);
    }

    @NotNull
    private static JsonObject readPayload(@NotNull JsonObject envelope) {
        JsonElement payload = envelope.get(FIELD_PAYLOAD);
        if (payload == null || !payload.isJsonObject()) {
            throw new IllegalArgumentException("Expected a payload object");
        }
        return payload.getAsJsonObject();
    }

    @NotNull
    private static String readString(@NotNull JsonObject object, @NotNull String field) {
        JsonElement value = object.get(field);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()
            || value.getAsString().isBlank()) {
            throw new IllegalArgumentException("Expected a non-blank string for " + field);
        }
        return value.getAsString();
    }

    public enum WireVersion {
        V1(1), V2(WIRE_VERSION);

        private final String literal;

        WireVersion(int number) {
            this.literal = Integer.toString(number);
        }
    }

    public record NegotiatedRegistration(@NotNull WireVersion version, @NotNull DDRemoteDamRegistrationRequest request) {
    }

    public record NegotiatedReady(@NotNull WireVersion version, @NotNull DDRemoteDamHandshakeResponse response) {
    }

    private record RegistrationFrame(@NotNull String type, @NotNull JsonObject payload) {
    }

    public static final class VersionMismatchException extends IllegalArgumentException {
        private VersionMismatchException() {
            super("Update DBeaver to connect to DataDam");
        }
    }
}
