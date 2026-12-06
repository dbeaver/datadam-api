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

import com.dbeaver.datadam.api.base.DDExceptionRemote;
import com.dbeaver.datadam.api.base.DDRemoteService;
import com.dbeaver.datadam.mcp.api.exception.DDMcpFunctionException;
import com.dbeaver.datadam.mcp.api.model.DDMcpDatabaseAuthentication;
import com.dbeaver.datadam.mcp.api.model.DDMcpDatasource;
import com.dbeaver.datadam.mcp.api.model.DDMcpFunctionCall;
import com.dbeaver.datadam.mcp.api.model.DDMcpFunctionDescriptor;
import com.dbeaver.datadam.mcp.api.model.DDMcpFunctionErrorCode;
import com.dbeaver.datadam.mcp.api.model.DDMcpFunctionParameter;
import com.dbeaver.datadam.mcp.api.model.DDMcpFunctionResult;
import com.dbeaver.datadam.mcp.api.model.DDMcpListDatasourcesResult;
import com.dbeaver.datadam.mcp.api.model.DDMcpListProjectsResult;
import com.dbeaver.datadam.mcp.api.model.DDMcpProject;
import com.dbeaver.datadam.mcp.api.service.desktop.DDMcpDatabaseAuthenticationService;
import com.dbeaver.datadam.mcp.api.service.desktop.DDMcpFunctionService;
import com.google.gson.ExclusionStrategy;
import com.google.gson.FieldAttributes;
import com.google.gson.FieldNamingPolicy;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.Strictness;
import com.google.gson.ToNumberPolicy;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

class DDMcpFunctionContractTest {
    @Test
    void remoteContractsShareServiceAndExceptionBaseTypes() {
        Assertions.assertTrue(DDRemoteService.class.isAssignableFrom(DDMcpFunctionService.class));
        DDMcpFunctionErrorCode code = DDMcpFunctionErrorCode.INVALID_ARGUMENTS;
        DDExceptionRemote exception = new DDMcpFunctionException(code, "Function failed");
        Assertions.assertEquals("Function failed", exception.getMessage());
        Assertions.assertEquals(code, ((DDMcpFunctionException) exception).getCode());
    }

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
    void rawFunctionCallRejectsDuplicateArgumentKeys() {
        var wire = """
            {"functionId":"query","arguments":{"limit":10,"limit":20}}
            """;
        Assertions.assertThrows(JsonParseException.class, () -> gson.fromJson(wire, DDMcpFunctionCall.class));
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
    void functionCallHonorsClassSpecificArgumentExclusion() {
        var codec = gson.newBuilder().addSerializationExclusionStrategy(new ExclusionStrategy() {
            @Override
            public boolean shouldSkipField(FieldAttributes field) {
                return field.getDeclaringClass() == DDMcpFunctionCall.class && field.getName().equals("arguments");
            }

            @Override
            public boolean shouldSkipClass(Class<?> type) {
                return false;
            }
        }).create();
        var args = Map.<String, Object>of("secret", "private");
        var expected = JsonParser.parseString("{\"functionId\":\"query\"}").getAsJsonObject();
        Assertions.assertEquals(expected, JsonParser.parseString(codec.toJson(new DDMcpFunctionCall("query", args))));
    }

    @Test
    void strictFunctionCallsPreserveLargeFiniteNumbers() {
        var codec = gson.newBuilder().setStrictness(Strictness.STRICT).create();
        var args = Map.<String, Object>of("amount", new BigDecimal("1E+400"));
        var call = new DDMcpFunctionCall("query", args);
        Assertions.assertEquals(call, codec.fromJson(codec.toJson(call), DDMcpFunctionCall.class));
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
        Assertions.assertThrows(IllegalArgumentException.class, () -> gson.fromJson(longUsername, DDMcpDatabaseAuthentication.Request.class));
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
        var result = new DDMcpFunctionResult(new DDMcpDatabaseAuthentication.Challenge(id), true);
        var decoded = codec.fromJson(codec.toJson(result), DDMcpFunctionResult.class);
        Assertions.assertEquals(id, DDMcpDatabaseAuthentication.requestId(decoded));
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
        Assertions.assertNull(DDMcpDatabaseAuthentication.requestId(result));

        UUID id = UUID.randomUUID();
        var challenge = new DDMcpFunctionResult(new DDMcpDatabaseAuthentication.Challenge(id), true);
        var decoded = gson.fromJson(gson.toJson(challenge), DDMcpFunctionResult.class);
        Assertions.assertEquals(id, DDMcpDatabaseAuthentication.requestId(decoded));
        Assertions.assertNull(DDMcpDatabaseAuthentication.requestId(new DDMcpFunctionResult(decoded.value(), false)));
        var malformed = gson.fromJson("""
            {"value":{"databaseAuthenticationRequestId":"1-1-1-1-1"},"error":true}
            """, DDMcpFunctionResult.class);
        Assertions.assertNull(DDMcpDatabaseAuthentication.requestId(malformed));
        var request = new DDMcpDatabaseAuthentication.Request("query", id, "testUser", "testPassword");
        Assertions.assertEquals(request, gson.fromJson(gson.toJson(request), DDMcpDatabaseAuthentication.Request.class));
        Assertions.assertFalse(request.toString().contains("testPassword"));
    }

    @Test
    void recognizesUuidInChallengeMapBeforeAndAfterRoundTrip() {
        UUID id = UUID.randomUUID();
        var result = new DDMcpFunctionResult(Map.of("databaseAuthenticationRequestId", id), true);
        Assertions.assertEquals(id, DDMcpDatabaseAuthentication.requestId(result));
        var decoded = gson.fromJson(gson.toJson(result), DDMcpFunctionResult.class);
        Assertions.assertEquals(id, DDMcpDatabaseAuthentication.requestId(decoded));
    }

    @Test
    void recognizesJsonChallengeBeforeAndAfterRoundTrip() {
        UUID id = UUID.randomUUID();
        var value = new JsonObject();
        value.addProperty("databaseAuthenticationRequestId", id.toString());
        var result = new DDMcpFunctionResult(value, true);
        Assertions.assertEquals(id, DDMcpDatabaseAuthentication.requestId(result));
        var decoded = gson.fromJson(gson.toJson(result), DDMcpFunctionResult.class);
        Assertions.assertEquals(id, DDMcpDatabaseAuthentication.requestId(decoded));

        value.addProperty("databaseAuthenticationRequestId", "1-1-1-1-1");
        Assertions.assertNull(DDMcpDatabaseAuthentication.requestId(result));
        value.addProperty("databaseAuthenticationRequestId", 123);
        Assertions.assertNull(DDMcpDatabaseAuthentication.requestId(result));
    }

    @Test
    void preservesTypedParametersAndOptionalDescription() {
        var descriptor = new DDMcpFunctionDescriptor("database_query", "Query", null, List.of(
            new DDMcpFunctionParameter("query", DDMcpFunctionParameter.Type.STRING, "SQL query", true, null, null),
            new DDMcpFunctionParameter("limit", DDMcpFunctionParameter.Type.INTEGER, null, false, "100", List.of("10", "100")),
            new DDMcpFunctionParameter("ratio", DDMcpFunctionParameter.Type.NUMBER, null, false, "0.5", null),
            new DDMcpFunctionParameter("readOnly", DDMcpFunctionParameter.Type.BOOLEAN, null, false, "true", null)
        ));
        Assertions.assertEquals(descriptor, gson.fromJson(gson.toJson(descriptor), DDMcpFunctionDescriptor.class));
    }

    @Test
    void readsLegacyDescriptorsWithoutAnnotations() {
        var descriptor = gson.fromJson("""
            {"id":"database_query","name":"Query","parameters":[]}
            """, DDMcpFunctionDescriptor.class);
        Assertions.assertEquals(new DDMcpFunctionDescriptor("database_query", "Query", null, List.of()), descriptor);
        Assertions.assertNull(descriptor.readOnlyHint());
        Assertions.assertNull(descriptor.destructiveHint());
        Assertions.assertNull(descriptor.idempotentHint());
    }

    @Test
    void preservesExplicitFalseAndPartialAnnotations() {
        var descriptor = new DDMcpFunctionDescriptor("database_query", "Query", null, List.of(), true, false, true);
        var json = gson.toJsonTree(descriptor).getAsJsonObject();
        Assertions.assertTrue(json.get("readOnlyHint").getAsBoolean());
        Assertions.assertFalse(json.get("destructiveHint").getAsBoolean());
        Assertions.assertTrue(json.get("idempotentHint").getAsBoolean());
        Assertions.assertEquals(descriptor, gson.fromJson(json, DDMcpFunctionDescriptor.class));

        var partial = gson.fromJson("""
            {"id":"database_query","name":"Query","parameters":[],"destructiveHint":false}
            """, DDMcpFunctionDescriptor.class);
        Assertions.assertNull(partial.readOnlyHint());
        Assertions.assertEquals(Boolean.FALSE, partial.destructiveHint());
        Assertions.assertNull(partial.idempotentHint());
    }

    @Test
    void preservesMapArgumentsWithoutLosingNullsOrNumericPrecision() {
        Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("id", new BigInteger("9007199254740993"));
        arguments.put("amount", new BigDecimal("0.1234567890123456789"));
        arguments.put("value", null);
        arguments.put("nested", Map.of("items", Arrays.asList(null, true, "text", new BigInteger("9223372036854775808"))));
        var call = new DDMcpFunctionCall("database_query", arguments);
        var decoded = gson.fromJson(gson.toJson(call), DDMcpFunctionCall.class);
        Assertions.assertEquals(call.functionId(), decoded.functionId());
        Assertions.assertEquals(new BigDecimal("9007199254740993"), decoded.arguments().get("id"));
        Assertions.assertEquals(new BigDecimal("0.1234567890123456789"), decoded.arguments().get("amount"));
        Assertions.assertTrue(decoded.arguments().containsKey("value"));
        Assertions.assertNull(decoded.arguments().get("value"));
        Map<?, ?> nested = Assertions.assertInstanceOf(Map.class, decoded.arguments().get("nested"));
        Assertions.assertEquals(Arrays.asList(null, true, "text", new BigDecimal("9223372036854775808")), nested.get("items"));
    }

    @Test
    void preservesExecutionFailureAndStructuredResult() {
        var result = new DDMcpFunctionResult(Map.of("message", "Permission denied", "rows", List.of()), true);
        Assertions.assertEquals(result, gson.fromJson(gson.toJson(result), DDMcpFunctionResult.class));
    }

    @Test
    void serializesPojoResultsWithoutChangingTheWireFormat() {
        var result = new DDMcpFunctionResult(new DDMcpProject("project-1", "Project", null), false);
        var expected = JsonParser.parseString("""
            {"value":{"id":"project-1","name":"Project","description":null},"error":false}
            """);
        Assertions.assertEquals(expected, gson.toJsonTree(result));
        var decoded = gson.fromJson(gson.toJson(result), DDMcpFunctionResult.class);
        Assertions.assertEquals(expected, gson.toJsonTree(decoded));
        Assertions.assertEquals(new DDMcpFunctionResult("text result", false),
            gson.fromJson("{\"value\":\"text result\",\"error\":false}", DDMcpFunctionResult.class));
    }

    @Test
    void preservesDiscoveryResultFieldNamesAndTypedRoundTrips() {
        var projects = new DDMcpListProjectsResult(List.of(new DDMcpProject("project-1", "Project", null)));
        Assertions.assertEquals(JsonParser.parseString("""
            {"projects":[{"id":"project-1","name":"Project","description":null}]}
            """), gson.toJsonTree(projects));
        Assertions.assertEquals(projects, gson.fromJson(gson.toJson(projects), DDMcpListProjectsResult.class));

        var datasources = new DDMcpListDatasourcesResult(List.of(
            new DDMcpDatasource("connection-1", "Connection", "project-1", "Project", "PostgreSQL", true)));
        Assertions.assertEquals(JsonParser.parseString("""
            {"datasources":[{"id":"connection-1","name":"Connection","project_id":"project-1",
            "project_name":"Project","database_type":"PostgreSQL","requires_manual_connection":true}]}
            """), gson.toJsonTree(datasources));
        Assertions.assertEquals(datasources, gson.fromJson(gson.toJson(datasources), DDMcpListDatasourcesResult.class));
    }
}
