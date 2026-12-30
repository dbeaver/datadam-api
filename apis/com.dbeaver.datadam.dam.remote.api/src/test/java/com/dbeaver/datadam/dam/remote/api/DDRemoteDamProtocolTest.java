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
import com.dbeaver.datadam.dam.remote.api.model.DDRemoteDamRegistrationRequest;
import com.dbeaver.datadam.dam.remote.api.model.DDRemoteDamSecret;
import com.dbeaver.datadam.dam.remote.api.model.DDRemoteDamSettings;
import com.dbeaver.datadam.dam.remote.api.service.desktop.DDRemoteDamSettingsService;
import com.dbeaver.datadam.dam.remote.api.service.desktop.DDSharedProjectEventsService;
import com.dbeaver.datadam.dam.remote.api.service.web.DDGatewayKeyService;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class DDRemoteDamProtocolTest {
    private static final UUID ACCOUNT_ID = UUID.fromString("961f685b-84a7-488e-b649-25604ab160c0");
    private static final String WIRE_VERSION_FIELD = "wireVersion";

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
    void registrationCarriesTheProtocolVersionIndependentlyOfTheProductVersion() {
        var hello = new DDRemoteDamHandshakeRequest(
            "deployment", "run", "workspace", "client", "DBeaver", "product-build", null, "26.3.1");
        String encoded = DDRemoteDamProtocol.encodeHandshakeRequest(hello);
        assertEquals(hello, DDRemoteDamProtocol.decodeHandshakeRequest(encoded));

        JsonObject frame = JsonParser.parseString(encoded).getAsJsonObject();
        JsonObject payload = frame.getAsJsonObject("payload");
        assertEquals(DDRemoteDamProtocol.WIRE_VERSION, payload.get(WIRE_VERSION_FIELD).getAsInt());
        assertEquals(hello.protocolVersion(), payload.get("protocolVersion").getAsString());
        payload.remove("protocolVersion");
        assertNull(DDRemoteDamProtocol.decodeHandshakeRequest(frame.toString()).protocolVersion());
        payload.addProperty("protocolVersion", "26.3.1-SNAPSHOT");
        assertThrows(IllegalArgumentException.class, () -> DDRemoteDamProtocol.decodeHandshakeRequest(frame.toString()));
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
    void negotiatesAuthenticationRenewal() {
        var supported = new DDRemoteDamHandshakeResponse("launch", DDRemoteDamSettings.EMPTY, true, ACCOUNT_ID);
        assertEquals(supported, DDRemoteDamProtocol.decodeHandshakeResponse(DDRemoteDamProtocol.encodeHandshakeResponse(supported)));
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
    void roundTripsDirectApplicationMessagesWithoutATopic() {
        var message = new DDRemoteDamMessage(null, "test.direct", Map.of("value", "result"));
        String encoded = DDRemoteDamProtocol.encode(message);

        assertFalse(JsonParser.parseString(encoded).getAsJsonObject().has("topic"));
        assertEquals(message, DDRemoteDamProtocol.decode(encoded));
        assertEquals(message, DDRemoteDamProtocol.decodeSessionRequest(encoded));
    }

    @Test
    void roundTripsVersionedHelloWithoutAccountCredentials() {
        DDRemoteDamHandshakeRequest hello = new DDRemoteDamHandshakeRequest(
            "DI_remoteDam", "run-1", "workspace-1", "client-dam_1", "DBeaver", "26.2.4");
        String encoded = DDRemoteDamProtocol.encodeHandshakeRequest(hello);
        JsonObject envelope = JsonParser.parseString(encoded).getAsJsonObject();

        assertEquals(hello, DDRemoteDamProtocol.decodeHandshakeRequest(encoded));
        assertEquals("hello", envelope.get("type").getAsString());
        assertEquals(2, envelope.size());
        var payload = envelope.getAsJsonObject("payload");
        assertEquals(7, payload.size());
        assertEquals(new JsonPrimitive(2), payload.get(WIRE_VERSION_FIELD));
        assertEquals(hello.version(), payload.get("version").getAsString());
        assertEquals("workspace-1", envelope.getAsJsonObject("payload").get("workspaceId").getAsString());
        assertEquals("client-dam_1", envelope.getAsJsonObject("payload").get("clientDamId").getAsString());
        assertFalse(encoded.contains("accountId"));
        assertFalse(encoded.contains("accessToken"));
    }

    @Test
    void carriesThePermanentDamSecretOnlyOnRegistrationRequests() {
        var metadata = new DDRemoteDamHandshakeRequest("deployment", "run", "workspace", "desktop", "DBeaver", "1", "Work Dam");
        var damSecret = new DDRemoteDamSecret("C" + "A".repeat(42));
        var hello = new DDRemoteDamRegistrationRequest.Hello(metadata, damSecret);
        var ready = new DDRemoteDamHandshakeResponse("session-1", DDRemoteDamSettings.EMPTY, true, ACCOUNT_ID);
        var resume = new DDRemoteDamRegistrationRequest.Resume(ready.damSessionId(), damSecret);
        String encodedHello = DDRemoteDamProtocol.encodeHandshakeRequest(metadata, damSecret);
        String encodedResume = DDRemoteDamProtocol.encodeReconnectRequest(resume);
        String encodedReady = DDRemoteDamProtocol.encodeHandshakeResponse(ready);

        var helloPayload = JsonParser.parseString(encodedHello).getAsJsonObject().getAsJsonObject("payload");
        assertEquals(damSecret.value(), helloPayload.get("damSecret").getAsString());
        var resumePayload = JsonParser.parseString(encodedResume).getAsJsonObject().getAsJsonObject("payload");
        assertEquals(Set.of("damSessionId", "damSecret", WIRE_VERSION_FIELD), resumePayload.keySet());
        assertEquals(new JsonPrimitive(2), resumePayload.get(WIRE_VERSION_FIELD));
        var readyPayload = JsonParser.parseString(encodedReady).getAsJsonObject().getAsJsonObject("payload");
        assertEquals(Set.of("damSessionId", "settings", "authenticationRefresh", "accountId", WIRE_VERSION_FIELD), readyPayload.keySet());
        assertEquals(new JsonPrimitive(2), readyPayload.get(WIRE_VERSION_FIELD));
        assertEquals(metadata, DDRemoteDamProtocol.decodeRegistrationRequest(DDRemoteDamProtocol.encodeHandshakeRequest(metadata)));
        assertEquals(hello, DDRemoteDamProtocol.decodeRegistrationRequest(encodedHello));
        assertEquals(resume, DDRemoteDamProtocol.decodeRegistrationRequest(encodedResume));
        assertEquals(ready, DDRemoteDamProtocol.decodeHandshakeResponse(encodedReady));
        assertEquals(metadata, DDRemoteDamProtocol.decodeHandshakeRequest(encodedHello));
        assertThrows(IllegalArgumentException.class, () -> DDRemoteDamProtocol.decodeHandshakeRequest(encodedResume));
        assertFalse(damSecret.toString().contains(damSecret.value()));
        assertFalse(hello.toString().contains(damSecret.value()));
        assertFalse(resume.toString().contains(damSecret.value()));
    }

    @Test
    void rejectsMissingOrIncompatibleWireVersionsInHelloResumeAndReady() {
        var metadata = new DDRemoteDamHandshakeRequest(
            "deployment", "run", "workspace", "desktop", "DBeaver", "product-build", null, "26.3.1");
        var secret = new DDRemoteDamSecret("A".repeat(43));
        String hello = DDRemoteDamProtocol.encodeHandshakeRequest(metadata, secret);
        String resume = DDRemoteDamProtocol.encodeReconnectRequest(new DDRemoteDamRegistrationRequest.Resume("session", secret));
        String ready = readyFrame().toString();
        for (String version : new String[] {null, "null", "1", "3", "\"2\"", "2.0", "4294967298"}) {
            assertThrows(DDRemoteDamProtocol.VersionMismatchException.class,
                () -> DDRemoteDamProtocol.decodeRegistrationRequest(withWireVersion(hello, version)));
            assertThrows(DDRemoteDamProtocol.VersionMismatchException.class,
                () -> DDRemoteDamProtocol.decodeRegistrationRequest(withWireVersion(resume, version)));
            assertThrows(DDRemoteDamProtocol.VersionMismatchException.class,
                () -> DDRemoteDamProtocol.decodeHandshakeResponse(withWireVersion(ready, version)));
        }
    }

    @Test
    void negotiatesBothWireFormatsOnOpenAndResume() {
        var metadata = new DDRemoteDamHandshakeRequest(
            "deployment", "run", "workspace", "desktop", "DBeaver", "product-build", null, "26.3.1");
        var secret = new DDRemoteDamSecret("A".repeat(43));
        String hello = DDRemoteDamProtocol.encodeHandshakeRequest(metadata, secret);
        String resume = DDRemoteDamProtocol.encodeReconnectRequest(new DDRemoteDamRegistrationRequest.Resume("session", secret));
        for (String frame : List.of(hello, resume)) {
            var request = DDRemoteDamProtocol.decodeRegistrationRequest(frame);
            assertEquals(new DDRemoteDamProtocol.NegotiatedRegistration(DDRemoteDamProtocol.WireVersion.V2, request),
                DDRemoteDamProtocol.negotiateRegistration(frame));
            for (String version : new String[] {null, "1"}) {
                assertEquals(new DDRemoteDamProtocol.NegotiatedRegistration(DDRemoteDamProtocol.WireVersion.V1, request),
                    DDRemoteDamProtocol.negotiateRegistration(withWireVersion(frame, version)));
            }
            for (String version : List.of("null", "0", "3", "\"1\"", "\"2\"", "1.0", "2.0", "4294967298")) {
                assertThrows(DDRemoteDamProtocol.VersionMismatchException.class,
                    () -> DDRemoteDamProtocol.negotiateRegistration(withWireVersion(frame, version)));
            }
        }
    }

    @Test
    void negotiatesReadyWithoutTreatingInvalidVersionsAsLegacy() {
        var ready = new DDRemoteDamHandshakeResponse("session", DDRemoteDamSettings.EMPTY, true, ACCOUNT_ID);
        String frame = DDRemoteDamProtocol.encodeHandshakeResponse(ready);
        assertEquals(new DDRemoteDamProtocol.NegotiatedReady(DDRemoteDamProtocol.WireVersion.V2, ready),
            DDRemoteDamProtocol.negotiateReady(frame));
        for (String version : new String[] {null, "1"}) {
            assertEquals(new DDRemoteDamProtocol.NegotiatedReady(DDRemoteDamProtocol.WireVersion.V1, ready),
                DDRemoteDamProtocol.negotiateReady(withWireVersion(frame, version)));
        }
        for (String version : List.of("null", "0", "3", "\"1\"", "\"2\"", "1.0", "2.0", "4294967298")) {
            assertThrows(DDRemoteDamProtocol.VersionMismatchException.class,
                () -> DDRemoteDamProtocol.negotiateReady(withWireVersion(frame, version)));
        }
    }

    @Test
    void v1ReadyOmitsTheWireVersionButKeepsTheOtherFields() {
        var ready = new DDRemoteDamHandshakeResponse("session", DDRemoteDamSettings.EMPTY, true, ACCOUNT_ID);
        var expected = JsonParser.parseString(withWireVersion(DDRemoteDamProtocol.encodeHandshakeResponse(ready), null));
        String encoded = DDRemoteDamProtocol.encodeV1HandshakeResponse(ready);

        assertEquals(expected, JsonParser.parseString(encoded));
        assertThrows(DDRemoteDamProtocol.VersionMismatchException.class, () -> DDRemoteDamProtocol.decodeHandshakeResponse(encoded));
    }

    @Test
    void rejectsMalformedDamSecretsWhenDecodingRegistrationRequests() {
        var metadata = new DDRemoteDamHandshakeRequest("deployment", "run", "workspace", "desktop", "DBeaver", "1");
        var resume = new DDRemoteDamRegistrationRequest.Resume("session-1", new DDRemoteDamSecret("A".repeat(43)));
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
    void rejectsIncompleteResumeRequestsAndInvalidSessionIds() {
        var resume = new DDRemoteDamRegistrationRequest.Resume("session-1", new DDRemoteDamSecret("A".repeat(43)));
        var frame = JsonParser.parseString(DDRemoteDamProtocol.encodeReconnectRequest(resume)).getAsJsonObject();
        for (String field : List.of("damSessionId", "damSecret")) {
            JsonObject missing = frame.deepCopy();
            missing.getAsJsonObject("payload").remove(field);
            assertThrows(IllegalArgumentException.class, () -> DDRemoteDamProtocol.decodeRegistrationRequest(missing.toString()));
        }
        for (String value : List.of("null", "42", "\" \"", "\"" + "s".repeat(257) + "\"")) {
            frame.getAsJsonObject("payload").add("damSessionId", JsonParser.parseString(value));
            assertThrows(IllegalArgumentException.class, () -> DDRemoteDamProtocol.decodeRegistrationRequest(frame.toString()));
        }
        assertThrows(NullPointerException.class, () -> new DDRemoteDamRegistrationRequest.Resume("session-1", null));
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
            new DDRemoteDamSettings(Map.of("feature", "false"), Map.of("label", "Desktop")), false, ACCOUNT_ID);
        String encoded = DDRemoteDamProtocol.encodeHandshakeResponse(ready);
        JsonObject envelope = JsonParser.parseString(encoded).getAsJsonObject();

        assertEquals(ready, DDRemoteDamProtocol.decodeHandshakeResponse(encoded));
        assertEquals("ready", envelope.get("type").getAsString());
        assertEquals(4, envelope.getAsJsonObject("payload").size());
    }

    @Test
    void readyRequiresVerifiedAccountId() {
        var ready = new DDRemoteDamHandshakeResponse("session", DDRemoteDamSettings.EMPTY, true, ACCOUNT_ID);
        String encoded = DDRemoteDamProtocol.encodeHandshakeResponse(ready);
        assertEquals(ACCOUNT_ID.toString(), JsonParser.parseString(encoded).getAsJsonObject()
            .getAsJsonObject("payload").get("accountId").getAsString());
        assertEquals(ready, DDRemoteDamProtocol.decodeHandshakeResponse(encoded));

        assertThrows(NullPointerException.class, () -> new DDRemoteDamHandshakeResponse(
            "session", DDRemoteDamSettings.EMPTY, true, null));
        var frame = readyFrame();
        var payload = frame.getAsJsonObject("payload");
        payload.remove("accountId");
        assertThrows(IllegalArgumentException.class, () -> DDRemoteDamProtocol.decodeHandshakeResponse(frame.toString()));
        for (String invalid : List.of("null", "true", "\"\"", "\"not-a-uuid\"")) {
            payload.add("accountId", JsonParser.parseString(invalid));
            assertThrows(IllegalArgumentException.class, () -> DDRemoteDamProtocol.decodeHandshakeResponse(frame.toString()));
        }
    }

    @Test
    void missingSettingsDefaultToEmpty() {
        var frame = readyFrame();
        frame.getAsJsonObject("payload").remove("settings");
        assertEquals(DDRemoteDamSettings.EMPTY, DDRemoteDamProtocol.decodeHandshakeResponse(frame.toString()).settings());
        assertFalse(DDRemoteDamSettings.EMPTY.isEnabled(DDRemoteDamSettingKeys.MCP_ENABLED, true, false));
    }

    @Test
    void rejectsMalformedInitialSettings() {
        var frame = readyFrame();
        for (String settings : List.of("null", "[]", "{}", "{\"account\":{},\"dam\":null}",
            "{\"account\":{},\"dam\":{\"feature\":true}}")) {
            frame.getAsJsonObject("payload").add("settings", JsonParser.parseString(settings));
            assertThrows(IllegalArgumentException.class, () -> DDRemoteDamProtocol.decodeHandshakeResponse(frame.toString()));
        }
    }

    @Test
    void keepsControlMessagesSeparateFromTopicMessages() {
        String hello = DDRemoteDamProtocol.encodeHandshakeRequest(
            new DDRemoteDamHandshakeRequest("DI_remoteDam", "run-1", "workspace-1", "client-dam_1", "DBeaver", "26.2.4"));
        String ready = DDRemoteDamProtocol.encodeHandshakeResponse(new DDRemoteDamHandshakeResponse(
            "session-1", DDRemoteDamSettings.EMPTY, false, ACCOUNT_ID));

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
            DDRemoteDamProtocol.encodeHandshakeResponse(new DDRemoteDamHandshakeResponse(
                "session-1", DDRemoteDamSettings.EMPTY, false, ACCOUNT_ID))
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
            "{\"type\":\"updated\"}"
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
    void rejectsHandshakeResponseWithoutAValidSessionId() {
        var frame = readyFrame();
        var payload = frame.getAsJsonObject("payload");
        for (String sessionId : List.of("null", "42", "\" \"", "\"" + "x".repeat(257) + "\"")) {
            payload.add("damSessionId", JsonParser.parseString(sessionId));
            assertThrows(IllegalArgumentException.class, () -> DDRemoteDamProtocol.decodeHandshakeResponse(frame.toString()));
        }
        payload.remove("damSessionId");
        assertThrows(IllegalArgumentException.class, () -> DDRemoteDamProtocol.decodeHandshakeResponse(frame.toString()));
    }

    @NotNull
    private static JsonObject readyFrame() {
        var ready = new DDRemoteDamHandshakeResponse("session", DDRemoteDamSettings.EMPTY, false, ACCOUNT_ID);
        return JsonParser.parseString(DDRemoteDamProtocol.encodeHandshakeResponse(ready)).getAsJsonObject();
    }

    @NotNull
    private static String withWireVersion(@NotNull String encoded, @Nullable String version) {
        var frame = JsonParser.parseString(encoded).getAsJsonObject();
        var payload = frame.getAsJsonObject("payload");
        if (version == null) {
            payload.remove(WIRE_VERSION_FIELD);
        } else {
            payload.add(WIRE_VERSION_FIELD, JsonParser.parseString(version));
        }
        return frame.toString();
    }
}
