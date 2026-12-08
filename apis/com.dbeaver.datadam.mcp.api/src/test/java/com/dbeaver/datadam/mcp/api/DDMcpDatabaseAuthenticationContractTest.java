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
package com.dbeaver.datadam.mcp.api;

import com.dbeaver.datadam.api.base.DDRemoteService;
import com.dbeaver.datadam.mcp.api.model.DDMcpDatabaseAuthentication;
import com.dbeaver.datadam.mcp.api.model.DDMcpFunctionCall;
import com.dbeaver.datadam.mcp.api.model.DDMcpFunctionResult;
import com.dbeaver.datadam.mcp.api.service.desktop.DDMcpDatabaseAuthenticationService;
import com.dbeaver.datadam.mcp.api.service.desktop.DDMcpFunctionService;
import com.google.gson.FieldNamingPolicy;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.google.gson.ToNumberPolicy;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

class DDMcpDatabaseAuthenticationContractTest {
    private final Gson gson = new GsonBuilder().serializeNulls().setObjectToNumberStrategy(ToNumberPolicy.BIG_DECIMAL).create();

    @Test
    void responseStatusIsStableAcrossNamingPolicies() {
        var upperCamel = new GsonBuilder().setFieldNamingPolicy(FieldNamingPolicy.UPPER_CAMEL_CASE).create();
        var response = new DDMcpDatabaseAuthentication.Response(DDMcpDatabaseAuthentication.Status.CONNECTED, "PostgreSQL");
        Assertions.assertEquals(response, gson.fromJson(upperCamel.toJson(response), DDMcpDatabaseAuthentication.Response.class));
    }

    @Test
    void credentialRequestsRejectAbbreviatedChallengeIds() {
        var request = """
            {"functionId":"query","requestId":"1-1-1-1-1","username":"user","password":"test-password"}
            """;
        var error = Assertions.assertThrows(JsonParseException.class,
            () -> gson.fromJson(request, DDMcpDatabaseAuthentication.Request.class));
        Assertions.assertEquals("Invalid database authentication requestId", error.getMessage());
    }

    @Test
    void nullCredentialArgumentFailsBeforeServiceInvocation() throws NoSuchMethodException {
        var method = DDMcpDatabaseAuthenticationService.class.getMethod("authenticateDatabase", DDMcpDatabaseAuthentication.Request.class);
        var type = method.getGenericParameterTypes()[0];
        DDMcpDatabaseAuthenticationService service = request -> Assertions.fail("Unexpected credential submission");
        Assertions.assertThrows(JsonParseException.class, () -> {
            Object request = gson.fromJson(JsonNull.INSTANCE, type);
            method.invoke(service, request);
        });
    }

    @Test
    void credentialSubmissionsRejectNonStringFields() {
        var request = new DDMcpDatabaseAuthentication.Request("query", UUID.randomUUID(), "user", "password");
        for (String field : List.of("functionId", "username", "password")) {
            var wire = gson.toJsonTree(request).getAsJsonObject();
            wire.addProperty(field, false);
            Assertions.assertThrows(JsonParseException.class, () -> gson.fromJson(wire, request.getClass()));
            wire.addProperty(field, 123);
            Assertions.assertThrows(JsonParseException.class, () -> gson.fromJson(wire, request.getClass()));
        }
    }

    @Test
    void credentialSubmissionsRejectIncompletePairs() {
        var request = new DDMcpDatabaseAuthentication.Request("query", UUID.randomUUID(), "user", "password");
        for (String field : List.of("username", "password")) {
            var wire = gson.toJsonTree(request).getAsJsonObject();
            wire.remove(field);
            Assertions.assertThrows(IllegalArgumentException.class, () -> gson.fromJson(wire, request.getClass()));
            wire.add(field, JsonNull.INSTANCE);
            Assertions.assertThrows(IllegalArgumentException.class, () -> gson.fromJson(wire, request.getClass()));
        }
    }

    @Test
    void credentialSubmissionsAcceptMissingAndNullOptionalFields() {
        var request = new DDMcpDatabaseAuthentication.Request("query", UUID.randomUUID(), null, null);
        var wire = gson.toJsonTree(request).getAsJsonObject();
        Assertions.assertEquals(request, gson.fromJson(wire, request.getClass()));
        wire.remove("username");
        wire.remove("password");
        Assertions.assertEquals(request, gson.fromJson(wire, request.getClass()));
    }

    @Test
    void typedChallengeRejectsAbbreviatedRequestId() {
        var type = DDMcpDatabaseAuthentication.Challenge.class;
        var challenge = new DDMcpDatabaseAuthentication.Challenge(UUID.randomUUID());
        Assertions.assertEquals(challenge, gson.fromJson(gson.toJson(challenge), type));
        var wire = """
            {"databaseAuthenticationRequestId":"1-1-1-1-1"}
            """;
        Assertions.assertThrows(JsonParseException.class, () -> gson.fromJson(wire, type));
    }

    @Test
    void typedChallengeRequiresRequestId() {
        var type = DDMcpDatabaseAuthentication.Challenge.class;
        for (String wire : List.of("{}", "{\"databaseAuthenticationRequestId\":null}")) {
            var error = Assertions.assertThrows(RuntimeException.class, () -> gson.fromJson(wire, type));
            var cause = Assertions.assertInstanceOf(NullPointerException.class, error.getCause());
            Assertions.assertEquals("databaseAuthenticationRequestId", cause.getMessage());
        }
    }

    @Test
    void invalidCredentialLengthsAndBlankIdentifiersFailBeforeTheDriver() {
        var valid = new DDMcpDatabaseAuthentication.Request("query", UUID.randomUUID(), "test-user", "");
        Assertions.assertEquals(valid, gson.fromJson(gson.toJson(valid), DDMcpDatabaseAuthentication.Request.class));
        for (var invalid : Map.of("functionId", " ", "username", " ", "password", "x".repeat(4097)).entrySet()) {
            var json = gson.toJsonTree(valid).getAsJsonObject();
            json.addProperty(invalid.getKey(), invalid.getValue());
            Assertions.assertThrows(IllegalArgumentException.class, () -> gson.fromJson(json, DDMcpDatabaseAuthentication.Request.class));
        }
        var longUsername = gson.toJsonTree(valid).getAsJsonObject();
        longUsername.addProperty("username", "x".repeat(1025));
        Assertions.assertThrows(IllegalArgumentException.class,
            () -> gson.fromJson(longUsername, DDMcpDatabaseAuthentication.Request.class));
    }

    @Test
    void rejectsNonStringNamesUnderEveryResponseAlias() {
        for (String alias : List.of("connectionName", "connection_name", "ConnectionName")) {
            var json = JsonParser.parseString("{\"status\":\"CONNECTED\"}").getAsJsonObject();
            json.addProperty(alias, false);
            Assertions.assertThrows(JsonParseException.class, () -> gson.fromJson(json, DDMcpDatabaseAuthentication.Response.class));
        }
    }

    @Test
    void databaseAuthenticationHasItsOwnRpcContract() throws NoSuchMethodException {
        Assertions.assertThrows(NoSuchMethodException.class, () ->
            DDMcpFunctionService.class.getMethod("authenticateDatabase", DDMcpDatabaseAuthentication.Request.class));
        Assertions.assertNotEquals(DDMcpFunctionService.SERVICE_ID, DDMcpDatabaseAuthenticationService.SERVICE_ID);
        Assertions.assertTrue(DDRemoteService.class.isAssignableFrom(DDMcpDatabaseAuthenticationService.class));
        var method = DDMcpDatabaseAuthenticationService.class.getMethod("authenticateDatabase", DDMcpDatabaseAuthentication.Request.class);
        Assertions.assertFalse(method.isDefault());
        Assertions.assertEquals(DDMcpDatabaseAuthentication.Response.class, method.getReturnType());
    }

    @Test
    void recognizesTypedChallengeAfterRoundTripWithConfiguredNamingPolicy() {
        var codec = gson.newBuilder().setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES).create();
        UUID id = UUID.randomUUID();
        var challenge = new DDMcpDatabaseAuthentication.Challenge(id, true);
        var result = new DDMcpFunctionResult(challenge, true);
        var decoded = codec.fromJson(codec.toJson(result), DDMcpFunctionResult.class);
        Assertions.assertEquals(challenge, DDMcpDatabaseAuthentication.readChallenge(result));
        Assertions.assertEquals(challenge, DDMcpDatabaseAuthentication.readChallenge(decoded));
    }

    @Test
    void credentialSubmissionsKeepWireNamesWithConfiguredNamingPolicy() {
        var codec = gson.newBuilder().setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES).create();
        var request = new DDMcpDatabaseAuthentication.Request("query", UUID.randomUUID(), "testUser", "testPassword");
        var json = codec.toJsonTree(request);
        Assertions.assertEquals(gson.toJsonTree(request), json);
        Assertions.assertEquals(request, codec.fromJson(json, DDMcpDatabaseAuthentication.Request.class));
    }

    @Test
    void credentialSubmissionsRequireBothIdentifiers() {
        var request = new DDMcpDatabaseAuthentication.Request("query", UUID.randomUUID(), "testUser", "testPassword");
        for (String field : List.of("functionId", "requestId")) {
            var json = gson.toJsonTree(request).getAsJsonObject();
            json.remove(field);
            var missing = Assertions.assertThrows(NullPointerException.class, () -> gson.fromJson(json, request.getClass()));
            Assertions.assertEquals(field, missing.getMessage());

            json.add(field, JsonNull.INSTANCE);
            var explicitNull = Assertions.assertThrows(NullPointerException.class, () -> gson.fromJson(json, request.getClass()));
            Assertions.assertEquals(field, explicitNull.getMessage());
        }
    }

    @Test
    void databaseAuthenticationResponsePreservesConnectionNameAcrossNamingPolicies() {
        var codec = gson.newBuilder().setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES).create();
        var response = new DDMcpDatabaseAuthentication.Response(DDMcpDatabaseAuthentication.Status.CONNECTED, "Warehouse");
        var type = DDMcpDatabaseAuthentication.Response.class;
        var wire = codec.toJsonTree(response).getAsJsonObject();
        Assertions.assertEquals("Warehouse", wire.get("connectionName").getAsString());
        Assertions.assertEquals(response, gson.fromJson(wire, type));
        Assertions.assertEquals(response, codec.fromJson(gson.toJson(response), type));
        Assertions.assertEquals(response, gson.fromJson("""
            {"status":"CONNECTED","connection_name":"Warehouse"}
            """, type));
        Assertions.assertEquals(response, gson.fromJson("""
            {"Status":"CONNECTED","ConnectionName":"Warehouse"}
            """, type));
    }

    @Test
    void nullDatabaseAuthenticationReplyFailsToDecode() throws NoSuchMethodException {
        var method = DDMcpDatabaseAuthenticationService.class.getMethod("authenticateDatabase", DDMcpDatabaseAuthentication.Request.class);
        Assertions.assertThrows(JsonParseException.class, () -> gson.fromJson(JsonNull.INSTANCE, method.getGenericReturnType()));
    }

    @Test
    void databaseAuthenticationResponseRequiresAKnownStatus() {
        var type = DDMcpDatabaseAuthentication.Response.class;
        Assertions.assertThrows(RuntimeException.class, () -> gson.fromJson("{}", type));
        Assertions.assertThrows(RuntimeException.class, () -> gson.fromJson("{\"status\":\"UNKNOWN\"}", type));
        Assertions.assertEquals(DDMcpDatabaseAuthentication.Status.CONNECTED, gson.fromJson("{\"status\":\"CONNECTED\"}", type).status());
    }

    @Test
    void databaseAuthenticationExtendsTheFunctionWireFormat() {
        var call = gson.fromJson("{\"functionId\":\"query\",\"arguments\":{}}", DDMcpFunctionCall.class);
        switch (call) {
            case DDMcpFunctionCall(var id, var arguments) -> {
                Assertions.assertEquals("query", id);
                Assertions.assertEquals(Map.of(), arguments);
            }
        }
        var boundWire = gson.toJsonTree(call).getAsJsonObject();
        boundWire.addProperty(DDMcpDatabaseAuthentication.CLIENT_BINDING_FIELD, "gateway-binding");
        Assertions.assertEquals(call, gson.fromJson(boundWire, DDMcpFunctionCall.class));
        Assertions.assertFalse(gson.toJsonTree(call).getAsJsonObject().has(DDMcpDatabaseAuthentication.CLIENT_BINDING_FIELD));
        var result = gson.fromJson("{\"value\":\"ok\",\"error\":false}", DDMcpFunctionResult.class);
        Assertions.assertNull(DDMcpDatabaseAuthentication.readChallenge(result));

        UUID id = UUID.randomUUID();
        var challenge = new DDMcpDatabaseAuthentication.Challenge(id);
        var failure = new DDMcpFunctionResult(challenge, true);
        var decoded = gson.fromJson(gson.toJson(failure), DDMcpFunctionResult.class);
        Assertions.assertEquals(challenge, DDMcpDatabaseAuthentication.readChallenge(decoded));
        Assertions.assertNull(DDMcpDatabaseAuthentication.readChallenge(new DDMcpFunctionResult(decoded.value(), false)));
        var malformed = gson.fromJson("""
            {"value":{"databaseAuthenticationRequestId":"1-1-1-1-1"},"error":true}
            """, DDMcpFunctionResult.class);
        Assertions.assertNull(DDMcpDatabaseAuthentication.readChallenge(malformed));
        var request = new DDMcpDatabaseAuthentication.Request("query", id, "testUser", "testPassword");
        Assertions.assertEquals(request, gson.fromJson(gson.toJson(request), DDMcpDatabaseAuthentication.Request.class));
        Assertions.assertFalse(request.toString().contains("testPassword"));
    }

    @Test
    void recognizesUuidInChallengeMapBeforeAndAfterRoundTrip() {
        UUID id = UUID.randomUUID();
        var challenge = new DDMcpDatabaseAuthentication.Challenge(id, false);
        var result = new DDMcpFunctionResult(Map.of("databaseAuthenticationRequestId", id, "authenticatedResume", false), true);
        Assertions.assertEquals(challenge, DDMcpDatabaseAuthentication.readChallenge(result));
        var decoded = gson.fromJson(gson.toJson(result), DDMcpFunctionResult.class);
        Assertions.assertEquals(challenge, DDMcpDatabaseAuthentication.readChallenge(decoded));
    }

    @Test
    void javaMapsRequireNativeChallengeFieldTypes() {
        UUID requestId = UUID.randomUUID();
        var invalidId = new DDMcpFunctionResult(Map.of("databaseAuthenticationRequestId", new JsonPrimitive(requestId.toString())), true);
        Assertions.assertNull(DDMcpDatabaseAuthentication.readChallenge(invalidId));

        var invalidFlag = new DDMcpFunctionResult(Map.of("databaseAuthenticationRequestId", requestId,
            "authenticatedResume", new JsonPrimitive(true)), true);
        Assertions.assertEquals(new DDMcpDatabaseAuthentication.Challenge(requestId),
            DDMcpDatabaseAuthentication.readChallenge(invalidFlag));
    }

    @Test
    @SuppressWarnings("deprecation")
    void legacyResumeFlagDoesNotRequireAnAuthenticationError() {
        var result = new DDMcpFunctionResult(Map.of("authenticatedResume", true), false);
        Assertions.assertTrue(DDMcpDatabaseAuthentication.supportsAuthenticatedResume(result));
        Assertions.assertNull(DDMcpDatabaseAuthentication.readChallenge(result));
    }

    @Test
    void recognizesJsonChallengeBeforeAndAfterRoundTrip() {
        UUID id = UUID.randomUUID();
        var value = new JsonObject();
        value.addProperty("databaseAuthenticationRequestId", id.toString());
        value.addProperty("authenticatedResume", true);
        var result = new DDMcpFunctionResult(value, true);
        var challenge = new DDMcpDatabaseAuthentication.Challenge(id, true);
        Assertions.assertEquals(challenge, DDMcpDatabaseAuthentication.readChallenge(result));
        var decoded = gson.fromJson(gson.toJson(result), DDMcpFunctionResult.class);
        Assertions.assertEquals(challenge, DDMcpDatabaseAuthentication.readChallenge(decoded));

        value.addProperty("authenticatedResume", "true");
        Assertions.assertEquals(
            new DDMcpDatabaseAuthentication.Challenge(id), DDMcpDatabaseAuthentication.readChallenge(result)
        );
        value.addProperty("databaseAuthenticationRequestId", "1-1-1-1-1");
        Assertions.assertNull(DDMcpDatabaseAuthentication.readChallenge(result));
        value.addProperty("databaseAuthenticationRequestId", 123);
        Assertions.assertNull(DDMcpDatabaseAuthentication.readChallenge(result));
    }
}
