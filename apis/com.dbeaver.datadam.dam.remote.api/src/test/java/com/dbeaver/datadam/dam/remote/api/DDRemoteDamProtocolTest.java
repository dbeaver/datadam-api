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

import com.dbeaver.datadam.api.base.DDExceptionRemote;
import com.dbeaver.datadam.api.base.DDRemoteService;
import com.dbeaver.datadam.dam.remote.api.exception.DDRemoteDamException;
import com.dbeaver.datadam.dam.remote.api.model.DDRemoteDamAuthenticationRequest;
import com.dbeaver.datadam.dam.remote.api.model.DDRemoteDamHandshakeRequest;
import com.dbeaver.datadam.dam.remote.api.model.DDRemoteDamHandshakeResponse;
import com.dbeaver.datadam.dam.remote.api.model.DDRemoteDamMessage;
import com.dbeaver.datadam.dam.remote.api.model.DDRemoteDamReconnectSecret;
import com.dbeaver.datadam.dam.remote.api.model.DDRemoteDamRegistrationRequest;
import com.dbeaver.datadam.dam.remote.api.model.DDRemoteDamSecret;
import com.dbeaver.datadam.dam.remote.api.model.DDRemoteDamSettings;
import com.dbeaver.datadam.dam.remote.api.service.desktop.DDRemoteDamSettingsService;
import com.dbeaver.datadam.dam.remote.api.service.desktop.DDSharedProjectEventsService;
import com.dbeaver.datadam.dam.remote.api.service.web.DDGatewayKeyService;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DDRemoteDamProtocolTest {
    @Test
    void remoteContractsShareServiceAndExceptionBaseTypes() {
        DDRemoteService settings = (DDRemoteDamSettingsService) value -> { };
        DDRemoteService events = (DDSharedProjectEventsService) value -> { };
        assertInstanceOf(DDRemoteDamSettingsService.class, settings);
        assertInstanceOf(DDSharedProjectEventsService.class, events);
        assertTrue(DDRemoteService.class.isAssignableFrom(DDGatewayKeyService.class));

        var cause = new IllegalArgumentException("Invalid request");
        DDExceptionRemote exception = new DDRemoteDamException("Remote operation failed", cause);
        assertEquals("Remote operation failed", exception.getMessage());
        assertSame(cause, exception.getCause());
    }

    @Test
    void registrationCarriesAnOptionalValidatedNameWithoutChangingLegacyRequests() {
        var hello = new DDRemoteDamHandshakeRequest("deployment", "run", "workspace", "client", "DBeaver", "1",
            "  DBeaver: workstation  ");
        assertEquals("DBeaver: workstation", hello.suggestedName());
        assertEquals(hello, DDRemoteDamProtocol.decodeHandshakeRequest(DDRemoteDamProtocol.encodeHandshakeRequest(hello)));
        var legacy = new DDRemoteDamHandshakeRequest("deployment", "run", "workspace", "client", "DBeaver", "1");
        String encoded = DDRemoteDamProtocol.encodeHandshakeRequest(legacy);
        assertFalse(encoded.contains("suggestedName"));
        assertEquals(legacy, DDRemoteDamProtocol.decodeHandshakeRequest(encoded));
        for (String name : List.of(" ", "invalid\nname", "a".repeat(257))) {
            assertThrows(IllegalArgumentException.class,
                () -> new DDRemoteDamHandshakeRequest("deployment", "run", "workspace", "client", "DBeaver", "1", name));
        }
        JsonObject invalid = JsonParser.parseString(encoded).getAsJsonObject();
        invalid.getAsJsonObject("payload").addProperty("suggestedName", true);
        assertThrows(IllegalArgumentException.class, () -> DDRemoteDamProtocol.decodeHandshakeRequest(invalid.toString()));
    }

    @Test
    void decodesSessionRequestsIntoTypedRecords() {
        assertEquals(new DDRemoteDamAuthenticationRequest("renewed-token"),
            DDRemoteDamProtocol.decodeSessionRequest(DDRemoteDamProtocol.encodeAuthenticationRequest("renewed-token")));
        for (String type : List.of("updated", "authenticate", "hello", "ready", "future.event")) {
            DDRemoteDamMessage message = new DDRemoteDamMessage("projects", type, Map.of());
            assertEquals(message, DDRemoteDamProtocol.decodeSessionRequest(DDRemoteDamProtocol.encode(message)));
        }
        assertFalse(new DDRemoteDamAuthenticationRequest("secret-token").toString().contains("secret-token"));
    }

    @Test
    void rejectsMalformedAuthenticationSessionRequests() {
        for (String token : List.of("null", "true", "42", "[]", "{}", "\"\"", "\" \"")) {
            assertThrows(IllegalArgumentException.class, () -> DDRemoteDamProtocol.decodeSessionRequest(
                "{\"type\":\"authenticate\",\"payload\":{\"accessToken\":" + token + "}}"));
        }
        for (String message : List.of(
            "", "null", "[]", "{", "{}", "{\"type\":\"authenticate\"}",
            "{\"type\":\"authenticate\",\"payload\":{}}",
            "{\"type\":\"authenticate\",\"payload\":null}",
            "{\"type\":\"authenticate\",\"payload\":[]}",
            "{\"type\":\"hello\",\"payload\":{}}",
            "{\"topic\":null,\"type\":\"authenticate\",\"payload\":{\"accessToken\":\"token\"}}",
            "{\"topic\":42,\"type\":\"authenticate\",\"payload\":{\"accessToken\":\"token\"}}"
        )) {
            assertThrows(IllegalArgumentException.class, () -> DDRemoteDamProtocol.decodeSessionRequest(message), message);
        }
    }

    @Test
    void rejectsMissingAndBlankCredentialsBeforeEncoding() {
        for (String token : new String[] {null, "", " ", "\t\r\n"}) {
            assertThrows(IllegalArgumentException.class, () -> DDRemoteDamProtocol.encodeAuthenticationRequest(token));
        }
    }

    @Test
    void negotiatesAuthenticationRenewalWithoutChangingLegacyHandshakes() {
        var supported = new DDRemoteDamHandshakeResponse("launch", DDRemoteDamSettings.EMPTY, true);
        assertEquals(supported, DDRemoteDamProtocol.decodeHandshakeResponse(DDRemoteDamProtocol.encodeHandshakeResponse(supported)));
        assertFalse(DDRemoteDamProtocol.decodeHandshakeResponse(
            "{\"type\":\"ready\",\"payload\":{\"damSessionId\":\"legacy\"}}").authenticationRefresh());
    }

    @Test
    void authenticationRenewalIsAControlFrameNotAnApplicationMessage() {
        String encoded = DDRemoteDamProtocol.encodeAuthenticationRequest("renewed-token");
        assertTrue(DDRemoteDamProtocol.isAuthenticationRequest(encoded));
        assertEquals("renewed-token", DDRemoteDamProtocol.decodeAuthenticationRequest(encoded));
        assertThrows(IllegalArgumentException.class, () -> DDRemoteDamProtocol.decode(encoded));
        String application = DDRemoteDamProtocol.encode(new DDRemoteDamMessage("topic", "authenticate", Map.of()));
        assertFalse(DDRemoteDamProtocol.isAuthenticationRequest(application));
        assertThrows(IllegalArgumentException.class, () -> DDRemoteDamProtocol.decodeAuthenticationRequest(application));
        assertThrows(IllegalArgumentException.class, () ->
            DDRemoteDamProtocol.decodeAuthenticationRequest("{\"type\":\"authenticate\",\"payload\":{\"accessToken\":\" \"}}"));
    }

    @Test
    void roundTripsApplicationMessagesWithTopicTypeAndPayload() {
        Map<String, Object> payload = Map.of("projectId", "project-1");
        DDRemoteDamMessage message = new DDRemoteDamMessage("projects", "project.updated", payload);
        String encoded = DDRemoteDamProtocol.encode(message);

        assertEquals(JsonParser.parseString("""
            {"topic":"projects","type":"project.updated","payload":{"projectId":"project-1"}}
            """), JsonParser.parseString(encoded));
        assertEquals(message, DDRemoteDamProtocol.decode(encoded));
    }

    @Test
    void roundTripsHandshakeRequestWithoutAccountCredentialsOrProtocolVersion() {
        DDRemoteDamHandshakeRequest hello = new DDRemoteDamHandshakeRequest(
            "DI_remoteDam", "run-1", "workspace-1", "client-dam_1", "DBeaver", "26.2.4");
        String encoded = DDRemoteDamProtocol.encodeHandshakeRequest(hello);
        JsonObject envelope = JsonParser.parseString(encoded).getAsJsonObject();

        assertEquals(hello, DDRemoteDamProtocol.decodeHandshakeRequest(encoded));
        assertEquals("hello", envelope.get("type").getAsString());
        assertEquals(2, envelope.size());
        assertEquals(6, envelope.getAsJsonObject("payload").size());
        assertEquals("workspace-1", envelope.getAsJsonObject("payload").get("workspaceId").getAsString());
        assertEquals("client-dam_1", envelope.getAsJsonObject("payload").get("clientDamId").getAsString());
        assertFalse(encoded.contains("accountId"));
        assertFalse(encoded.contains("accessToken"));
        assertFalse(encoded.contains("protocolVersion"));
    }

    @Test
    void distinguishesNewRegistrationsFromReconnectAndRedactsTheSecret() {
        var hello = new DDRemoteDamHandshakeRequest("deployment", "run", "workspace", "desktop", "DBeaver", "1", "Work Dam");
        var secret = DDRemoteDamReconnectSecret.fromBytes(new byte[DDRemoteDamReconnectSecret.BYTE_LENGTH]);
        var nextSecret = new DDRemoteDamReconnectSecret("B" + "A".repeat(42));
        var ready = new DDRemoteDamHandshakeResponse("session-1", DDRemoteDamSettings.EMPTY, true, secret);
        var resume = new DDRemoteDamRegistrationRequest.Resume(ready.damSessionId(), secret, nextSecret);
        String encodedResume = DDRemoteDamProtocol.encodeReconnectRequest(resume);
        var payload = JsonParser.parseString(encodedResume).getAsJsonObject().getAsJsonObject("payload");

        assertEquals(hello, DDRemoteDamProtocol.decodeRegistrationRequest(DDRemoteDamProtocol.encodeHandshakeRequest(hello)));
        assertEquals(ready, DDRemoteDamProtocol.decodeHandshakeResponse(DDRemoteDamProtocol.encodeHandshakeResponse(ready)));
        assertEquals(Set.of("damSessionId", "reconnectSecret", "nextReconnectSecret"), payload.keySet());
        assertEquals(resume, DDRemoteDamProtocol.decodeRegistrationRequest(encodedResume));
        assertThrows(IllegalArgumentException.class, () -> DDRemoteDamProtocol.decodeHandshakeRequest(encodedResume));
        assertFalse(ready.toString().contains(secret.value()));
        assertFalse(resume.toString().contains(secret.value()));
        assertFalse(resume.toString().contains(nextSecret.value()));
    }

    @Test
    void carriesThePermanentDamSecretOnlyOnRegistrationRequests() {
        var metadata = new DDRemoteDamHandshakeRequest("deployment", "run", "workspace", "desktop", "DBeaver", "1", "Work Dam");
        var damSecret = new DDRemoteDamSecret("C" + "A".repeat(42));
        var reconnectSecret = DDRemoteDamReconnectSecret.fromBytes(new byte[DDRemoteDamReconnectSecret.BYTE_LENGTH]);
        var nextReconnectSecret = new DDRemoteDamReconnectSecret("B" + "A".repeat(42));
        var hello = new DDRemoteDamRegistrationRequest.Hello(metadata, damSecret);
        var resume = new DDRemoteDamRegistrationRequest.Resume("session-1", reconnectSecret, nextReconnectSecret, damSecret);
        var ready = new DDRemoteDamHandshakeResponse("session-1", DDRemoteDamSettings.EMPTY, true, reconnectSecret);
        String encodedHello = DDRemoteDamProtocol.encodeHandshakeRequest(metadata, damSecret);
        String encodedResume = DDRemoteDamProtocol.encodeReconnectRequest(resume);

        for (String registration : List.of(encodedHello, encodedResume)) {
            var payload = JsonParser.parseString(registration).getAsJsonObject().getAsJsonObject("payload");
            assertEquals(damSecret.value(), payload.get("damSecret").getAsString());
        }
        assertEquals(hello, DDRemoteDamProtocol.decodeRegistrationRequest(encodedHello));
        assertEquals(resume, DDRemoteDamProtocol.decodeRegistrationRequest(encodedResume));
        assertEquals(metadata, DDRemoteDamProtocol.decodeHandshakeRequest(encodedHello));
        assertFalse(DDRemoteDamProtocol.encodeHandshakeResponse(ready).contains("damSecret"));
        assertFalse(damSecret.toString().contains(damSecret.value()));
        assertFalse(hello.toString().contains(damSecret.value()));
        assertFalse(resume.toString().contains(damSecret.value()));
    }

    @Test
    void rejectsMalformedDamSecretsWhenDecodingRegistrationRequests() {
        var metadata = new DDRemoteDamHandshakeRequest("deployment", "run", "workspace", "desktop", "DBeaver", "1");
        var reconnectSecret = DDRemoteDamReconnectSecret.fromBytes(new byte[DDRemoteDamReconnectSecret.BYTE_LENGTH]);
        var nextReconnectSecret = new DDRemoteDamReconnectSecret("B" + "A".repeat(42));
        var resume = new DDRemoteDamRegistrationRequest.Resume("session-1", reconnectSecret, nextReconnectSecret);
        var helloFrame = JsonParser.parseString(DDRemoteDamProtocol.encodeHandshakeRequest(metadata)).getAsJsonObject();
        var resumeFrame = JsonParser.parseString(DDRemoteDamProtocol.encodeReconnectRequest(resume)).getAsJsonObject();

        for (String value : List.of("null", "42", "\" \"", "\"too-short\"",
            "\"" + "A".repeat(43) + "=\"", "\"" + "!".repeat(43) + "\"", "\"" + "A".repeat(42) + "B\"")) {
            for (JsonObject frame : List.of(helloFrame, resumeFrame)) {
                frame.getAsJsonObject("payload").add("damSecret", JsonParser.parseString(value));
                assertThrows(IllegalArgumentException.class, () -> DDRemoteDamProtocol.decodeRegistrationRequest(frame.toString()));
            }
            assertEquals(metadata, DDRemoteDamProtocol.decodeHandshakeRequest(helloFrame.toString()));
        }
    }

    @Test
    void rejectsMissingOrInvalidReconnectCredentials() {
        var hello = new DDRemoteDamHandshakeRequest("deployment", "run", "workspace", "desktop", "DBeaver", "1");
        var secret = DDRemoteDamReconnectSecret.fromBytes(new byte[DDRemoteDamReconnectSecret.BYTE_LENGTH]);
        var nextSecret = new DDRemoteDamReconnectSecret("B" + "A".repeat(42));
        var resume = new DDRemoteDamRegistrationRequest.Resume("session-1", secret, nextSecret);
        var frame = JsonParser.parseString(DDRemoteDamProtocol.encodeReconnectRequest(resume)).getAsJsonObject();
        var payload = frame.getAsJsonObject("payload");

        var helloFrame = JsonParser.parseString(DDRemoteDamProtocol.encodeHandshakeRequest(hello)).getAsJsonObject();
        helloFrame.getAsJsonObject("payload").addProperty("reconnectSecret", secret.value());
        assertThrows(IllegalArgumentException.class, () -> DDRemoteDamProtocol.decodeRegistrationRequest(helloFrame.toString()));
        payload.remove("damSessionId");
        assertThrows(IllegalArgumentException.class, () -> DDRemoteDamProtocol.decodeRegistrationRequest(frame.toString()));
        payload.addProperty("damSessionId", "session-1");
        payload.remove("reconnectSecret");
        assertThrows(IllegalArgumentException.class, () -> DDRemoteDamProtocol.decodeRegistrationRequest(frame.toString()));
        for (String value : List.of("too-short", secret.value() + "=", "A".repeat(42) + "B", "!".repeat(43))) {
            payload.addProperty("reconnectSecret", value);
            assertThrows(IllegalArgumentException.class, () -> DDRemoteDamProtocol.decodeRegistrationRequest(frame.toString()));
        }
        payload.addProperty("reconnectSecret", secret.value());
        payload.remove("nextReconnectSecret");
        assertThrows(IllegalArgumentException.class, () -> DDRemoteDamProtocol.decodeRegistrationRequest(frame.toString()));
        payload.addProperty("nextReconnectSecret", secret.value());
        assertThrows(IllegalArgumentException.class, () -> DDRemoteDamProtocol.decodeRegistrationRequest(frame.toString()));
    }

    @Test
    void acceptsWorkspaceIdLengthBoundariesAndRejectsNullBlankAndOversizedIds() {
        for (String workspaceId : List.of("w", "w".repeat(256))) {
            DDRemoteDamHandshakeRequest hello = new DDRemoteDamHandshakeRequest(
                "DI_remoteDam", "run-1", workspaceId, "client-dam_1", "DBeaver", "26.2.4");

            assertEquals(hello, DDRemoteDamProtocol.decodeHandshakeRequest(DDRemoteDamProtocol.encodeHandshakeRequest(hello)));
        }
        for (String workspaceId : new String[] {null, "", " ", "\t\n", "w".repeat(257)}) {
            assertThrows(IllegalArgumentException.class, () ->
                new DDRemoteDamHandshakeRequest("DI_remoteDam", "run-1", workspaceId, "client-dam_1", "DBeaver", "26.2.4"));
        }
        JsonObject oversized = JsonParser.parseString(DDRemoteDamProtocol.encodeHandshakeRequest(
            new DDRemoteDamHandshakeRequest("DI_remoteDam", "run-1", "workspace-1", "client-dam_1", "DBeaver", "26.2.4")))
            .getAsJsonObject();
        oversized.getAsJsonObject("payload").addProperty("workspaceId", "w".repeat(257));

        assertThrows(IllegalArgumentException.class, () -> DDRemoteDamProtocol.decodeHandshakeRequest(oversized.toString()));
    }

    @Test
    void acceptsClientDamIdAlphabetAndLengthBoundaries() {
        for (String clientDamId : List.of(
            "A", "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_-", "a".repeat(2048)
        )) {
            assertTrue(DDRemoteDamHandshakeRequest.isValidClientDamId(clientDamId));
            DDRemoteDamHandshakeRequest hello = new DDRemoteDamHandshakeRequest(
                "DI_remoteDam", "run-1", "workspace-1", clientDamId, "DBeaver", "26.2.4");

            assertEquals(hello, DDRemoteDamProtocol.decodeHandshakeRequest(DDRemoteDamProtocol.encodeHandshakeRequest(hello)));
        }
    }

    @Test
    void rejectsNullBlankOversizedAndNonUrlSafeClientDamIds() {
        String valid = DDRemoteDamProtocol.encodeHandshakeRequest(
            new DDRemoteDamHandshakeRequest("DI_remoteDam", "run-1", "workspace-1", "client-dam_1", "DBeaver", "26.2.4"));
        for (String clientDamId : new String[] {
            null, "", " ", "\t\n", "a".repeat(2049), "a+b", "a/b", "YQ=", "YQ==", "a b", "a\nb", "a:b", "a.b", "é"
        }) {
            assertFalse(DDRemoteDamHandshakeRequest.isValidClientDamId(clientDamId));
            assertThrows(IllegalArgumentException.class, () ->
                new DDRemoteDamHandshakeRequest("DI_remoteDam", "run-1", "workspace-1", clientDamId, "DBeaver", "26.2.4"));
            JsonObject invalid = JsonParser.parseString(valid).getAsJsonObject();
            invalid.getAsJsonObject("payload").addProperty("clientDamId", clientDamId);

            assertThrows(IllegalArgumentException.class, () -> DDRemoteDamProtocol.decodeHandshakeRequest(invalid.toString()));
        }
    }

    @Test
    void roundTripsHandshakeResponseWithAllSettings() {
        DDRemoteDamHandshakeResponse ready = new DDRemoteDamHandshakeResponse("session-1",
            new DDRemoteDamSettings(Map.of("feature", "false"), Map.of("label", "Desktop")));
        String encoded = DDRemoteDamProtocol.encodeHandshakeResponse(ready);
        JsonObject envelope = JsonParser.parseString(encoded).getAsJsonObject();

        assertEquals(ready, DDRemoteDamProtocol.decodeHandshakeResponse(encoded));
        assertEquals("ready", envelope.get("type").getAsString());
        assertEquals(2, envelope.getAsJsonObject("payload").size());
    }

    @Test
    void missingSettingsFromOlderBrokerDefaultToEmpty() {
        assertEquals(DDRemoteDamSettings.EMPTY, DDRemoteDamProtocol.decodeHandshakeResponse(
            "{\"type\":\"ready\",\"payload\":{\"damSessionId\":\"session\"}}").settings());
        assertFalse(DDRemoteDamSettings.EMPTY.isEnabled(DDRemoteDamSettingKeys.MCP_ENABLED, true, false));
    }

    @Test
    void rejectsMalformedInitialSettings() {
        for (String settings : List.of("null", "[]", "{}", "{\"account\":{},\"dam\":null}",
            "{\"account\":{},\"dam\":{\"feature\":true}}")) {
            String message = "{\"type\":\"ready\",\"payload\":{\"damSessionId\":\"session\",\"settings\":" + settings + "}}";
            assertThrows(IllegalArgumentException.class, () -> DDRemoteDamProtocol.decodeHandshakeResponse(message));
        }
    }

    @Test
    void keepsControlMessagesSeparateFromTopicMessages() {
        String hello = DDRemoteDamProtocol.encodeHandshakeRequest(
            new DDRemoteDamHandshakeRequest("DI_remoteDam", "run-1", "workspace-1", "client-dam_1", "DBeaver", "26.2.4"));
        String ready = DDRemoteDamProtocol.encodeHandshakeResponse(new DDRemoteDamHandshakeResponse("session-1"));

        assertThrows(IllegalArgumentException.class, () -> DDRemoteDamProtocol.decode(hello));
        assertThrows(IllegalArgumentException.class, () -> DDRemoteDamProtocol.decode(ready));
        assertThrows(IllegalArgumentException.class, () -> DDRemoteDamProtocol.decodeHandshakeRequest(ready));
        assertThrows(IllegalArgumentException.class, () -> DDRemoteDamProtocol.decodeHandshakeResponse(hello));
        String event = """
            {"topic":"projects","type":"project.updated","payload":{}}
            """;
        assertThrows(IllegalArgumentException.class, () -> DDRemoteDamProtocol.decodeHandshakeRequest(event));
        assertThrows(IllegalArgumentException.class, () -> DDRemoteDamProtocol.decodeHandshakeResponse(event));
    }

    @Test
    void rejectsControlMessagesWithAnyTopicField() {
        for (String control : List.of(
            DDRemoteDamProtocol.encodeHandshakeRequest(
                new DDRemoteDamHandshakeRequest("DI_remoteDam", "run-1", "workspace-1", "client-dam_1", "DBeaver", "26.2.4")),
            DDRemoteDamProtocol.encodeHandshakeResponse(new DDRemoteDamHandshakeResponse("session-1"))
        )) {
            for (String topic : List.of("\"projects\"", "null", "\"\"", "\" \"", "42", "true", "[]", "{}")) {
                JsonObject envelope = JsonParser.parseString(control).getAsJsonObject();
                envelope.add("topic", JsonParser.parseString(topic));
                String message = envelope.toString();

                assertThrows(IllegalArgumentException.class, () -> DDRemoteDamProtocol.decodeHandshakeRequest(message));
                assertThrows(IllegalArgumentException.class, () -> DDRemoteDamProtocol.decodeHandshakeResponse(message));
            }
        }
    }

    @Test
    void allowsControlTypeNamesInApplicationMessages() {
        for (String type : List.of(DDRemoteDamProtocol.TYPE_HANDSHAKE_REQUEST, DDRemoteDamProtocol.TYPE_HANDSHAKE_RESPONSE)) {
            DDRemoteDamMessage message = new DDRemoteDamMessage("projects", type, Map.of());

            assertEquals(message, DDRemoteDamProtocol.decode(DDRemoteDamProtocol.encode(message)));
        }
    }

    @Test
    void preservesUnknownApplicationTypesAndAdditionalEnvelopeFields() {
        DDRemoteDamMessage message = DDRemoteDamProtocol.decode("""
            {"topic":"future","type":"future.event","payload":{"value":42},"additional":true}
            """);

        assertEquals("future", message.topic());
        assertEquals("future.event", message.type());
        assertEquals(new BigDecimal("42"), message.payload().get("value"));
    }

    @Test
    void rejectsMalformedEnvelopesAndMissingFields() {
        for (String message : List.of(
            "", "null", "[]", "true", "42", "{", "{}",
            "{\"topic\":\"projects\",\"type\":\"updated\"}",
            "{\"topic\":\"projects\",\"payload\":{}}",
            "{\"type\":\"updated\",\"payload\":{}}"
        )) {
            assertThrows(IllegalArgumentException.class, () -> DDRemoteDamProtocol.decode(message), message);
            assertThrows(IllegalArgumentException.class, () -> DDRemoteDamProtocol.decodeSessionRequest(message), message);
        }
    }

    @Test
    void rejectsNonStringAndBlankTopicAndTypeFields() {
        for (String field : List.of("topic", "type")) {
            for (String value : List.of("null", "true", "42", "[]", "{}", "\"\"", "\" \"")) {
                JsonObject envelope = JsonParser.parseString("""
                    {"topic":"projects","type":"updated","payload":{}}
                    """).getAsJsonObject();
                envelope.add(field, JsonParser.parseString(value));

                assertThrows(IllegalArgumentException.class, () -> DDRemoteDamProtocol.decode(envelope.toString()));
                assertThrows(IllegalArgumentException.class, () -> DDRemoteDamProtocol.decodeSessionRequest(envelope.toString()));
            }
        }
    }

    @Test
    void rejectsNonObjectPayloads() {
        for (String payload : List.of("null", "true", "42", "[]", "\"value\"")) {
            String message = "{\"topic\":\"projects\",\"type\":\"updated\",\"payload\":" + payload + "}";

            assertThrows(IllegalArgumentException.class, () -> DDRemoteDamProtocol.decode(message));
            assertThrows(IllegalArgumentException.class, () -> DDRemoteDamProtocol.decodeSessionRequest(message));
        }
    }

    @Test
    void rejectsMissingAndMalformedHandshakeRequestFields() {
        String valid = DDRemoteDamProtocol.encodeHandshakeRequest(
            new DDRemoteDamHandshakeRequest("DI_remoteDam", "run-1", "workspace-1", "client-dam_1", "DBeaver", "26.2.4"));
        for (String field : List.of("appDeploymentId", "appInstanceId", "workspaceId", "clientDamId", "product", "version")) {
            JsonObject missing = JsonParser.parseString(valid).getAsJsonObject();
            missing.getAsJsonObject("payload").remove(field);
            assertThrows(IllegalArgumentException.class, () -> DDRemoteDamProtocol.decodeHandshakeRequest(missing.toString()));
        }
        for (String field : List.of("appDeploymentId", "appInstanceId", "workspaceId", "clientDamId", "product", "version")) {
            for (String value : List.of("null", "true", "42", "[]", "{}", "\"\"", "\" \"", "\"\\t\\n\"")) {
                JsonObject invalid = JsonParser.parseString(valid).getAsJsonObject();
                invalid.getAsJsonObject("payload").add(field, JsonParser.parseString(value));

                assertThrows(IllegalArgumentException.class, () -> DDRemoteDamProtocol.decodeHandshakeRequest(invalid.toString()));
            }
        }
    }

    @Test
    void rejectsHandshakeResponseWithoutAStringSessionId() {
        for (String payload : List.of("{}", "{\"damSessionId\":null}", "{\"damSessionId\":42}", "{\"damSessionId\":\" \"}")) {
            String message = "{\"type\":\"ready\",\"payload\":" + payload + "}";

            assertThrows(IllegalArgumentException.class, () -> DDRemoteDamProtocol.decodeHandshakeResponse(message));
        }
    }
}
