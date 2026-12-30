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
import com.dbeaver.datadam.mcp.api.model.DDMcpDatasource;
import com.dbeaver.datadam.mcp.api.model.DDMcpFunctionCall;
import com.dbeaver.datadam.mcp.api.model.DDMcpFunctionDescriptor;
import com.dbeaver.datadam.mcp.api.model.DDMcpFunctionErrorCode;
import com.dbeaver.datadam.mcp.api.model.DDMcpFunctionParameter;
import com.dbeaver.datadam.mcp.api.model.DDMcpFunctionResult;
import com.dbeaver.datadam.mcp.api.model.DDMcpListDatasourcesResult;
import com.dbeaver.datadam.mcp.api.model.DDMcpListProjectsResult;
import com.dbeaver.datadam.mcp.api.model.DDMcpProject;
import com.dbeaver.datadam.mcp.api.model.DDMcpRequestContext;
import com.dbeaver.datadam.mcp.api.service.desktop.DDMcpFunctionService;
import com.google.gson.ExclusionStrategy;
import com.google.gson.FieldAttributes;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.ToNumberPolicy;
import org.jkiss.code.NotNull;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Arrays;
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
    void rawFunctionCallRejectsDuplicateArgumentKeys() {
        var wire = """
            {"functionId":"query","arguments":{"limit":10,"limit":20}}
            """;
        Assertions.assertThrows(JsonParseException.class, () -> gson.fromJson(wire, DDMcpFunctionCall.class));
    }

    @Test
    void functionCallHonorsClassSpecificArgumentExclusion() {
        var codec = gson.newBuilder().addSerializationExclusionStrategy(new ExclusionStrategy() {
            @Override
            public boolean shouldSkipField(@NotNull FieldAttributes field) {
                return field.getDeclaringClass() == DDMcpFunctionCall.class && field.getName().equals("arguments");
            }

            @Override
            public boolean shouldSkipClass(@NotNull Class<?> type) {
                return false;
            }
        }).create();
        var args = Map.<String, Object>of("secret", "private");
        var expected = JsonParser.parseString("""
            {"functionId":"query","requestContext":null,"clientBinding":null,"requiredDatabaseSession":null}
            """).getAsJsonObject();
        Assertions.assertEquals(expected, JsonParser.parseString(codec.toJson(new DDMcpFunctionCall("query", args))));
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
    void readsFunctionCallsWithMissingOrNullContext() {
        var legacy = gson.fromJson("""
            {"functionId":"database_query","arguments":{"query":"SELECT 1"}}
            """, DDMcpFunctionCall.class);
        Assertions.assertEquals("database_query", legacy.functionId());
        Assertions.assertEquals(Map.of("query", "SELECT 1"), legacy.arguments());
        Assertions.assertNull(legacy.requestContext());

        var call = new DDMcpFunctionCall(legacy.functionId(), legacy.arguments());
        Assertions.assertNull(gson.fromJson(gson.toJson(call), DDMcpFunctionCall.class).requestContext());
    }

    @Test
    void sessionBindingSurvivesRpcOutsideToolArguments() {
        var id = UUID.randomUUID();
        var call = new DDMcpFunctionCall("query", Map.of("clientBinding", "tool-value"), null, "client", id);
        var wire = gson.toJsonTree(call).getAsJsonObject();
        Assertions.assertEquals("client", wire.get("clientBinding").getAsString());
        Assertions.assertEquals(id.toString(), wire.get("requiredDatabaseSession").getAsString());
        Assertions.assertEquals(call, gson.fromJson(wire, DDMcpFunctionCall.class));
        Assertions.assertEquals(new LegacyCall("query", call.arguments()), gson.fromJson(wire, LegacyCall.class));
        wire.addProperty("requiredDatabaseSession", "1-1-1-1-1");
        Assertions.assertThrows(JsonParseException.class, () -> gson.fromJson(wire, DDMcpFunctionCall.class));
        wire.addProperty("requiredDatabaseSession", id.toString());
        wire.addProperty("clientBinding", 123);
        Assertions.assertThrows(JsonParseException.class, () -> gson.fromJson(wire, DDMcpFunctionCall.class));
        wire.remove("clientBinding");
        Assertions.assertThrows(RuntimeException.class, () -> gson.fromJson(wire, DDMcpFunctionCall.class));
    }

    @Test
    void legacyReadersIgnoreCallerMetadata() {
        var context = new DDMcpRequestContext(UUID.randomUUID().toString(), UUID.randomUUID(), "127.0.0.1",
            UUID.randomUUID(), "Example", "user@example.test");
        var call = new DDMcpFunctionCall("listProjects", Map.of(), context);
        var payload = gson.toJsonTree(call);
        Assertions.assertFalse(payload.getAsJsonObject().getAsJsonObject("requestContext").has("limits"));
        Assertions.assertEquals(call, gson.fromJson(payload, DDMcpFunctionCall.class));
        Assertions.assertEquals(new LegacyCall("listProjects", Map.of()), gson.fromJson(payload, LegacyCall.class));
    }

    private record LegacyCall(@NotNull String functionId, @NotNull Map<String, Object> arguments) {
    }

    @Test
    void readsCallerMetadataWithoutAccount() {
        var userId = UUID.randomUUID();
        var call = gson.fromJson("""
            {"functionId":"listProjects","arguments":{},"requestContext":{"clientId":"client","userId":"%s","clientAddress":"127.0.0.1"}}
            """.formatted(userId), DDMcpFunctionCall.class);
        Assertions.assertEquals(new DDMcpRequestContext("client", userId, "127.0.0.1"), call.requestContext());
    }

    @Test
    void preservesMapArgumentsWithoutLosingNullsOrNumericPrecision() {
        Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("id", new BigInteger("9007199254740993"));
        arguments.put("amount", new BigDecimal("0.1234567890123456789"));
        arguments.put("value", null);
        arguments.put("nested", Map.of("items", Arrays.asList(null, true, "text", new BigInteger("9223372036854775808"))));
        var context = new DDMcpRequestContext("client", UUID.randomUUID(), "127.0.0.1", UUID.randomUUID());
        var call = new DDMcpFunctionCall("database_query", arguments, context);
        var decoded = gson.fromJson(gson.toJson(call), DDMcpFunctionCall.class);
        Assertions.assertEquals(context, decoded.requestContext());
        Assertions.assertEquals(call.functionId(), decoded.functionId());
        Assertions.assertEquals(new BigDecimal("9007199254740993"), decoded.arguments().get("id"));
        Assertions.assertEquals(new BigDecimal("0.1234567890123456789"), decoded.arguments().get("amount"));
        Assertions.assertTrue(decoded.arguments().containsKey("value"));
        Assertions.assertNull(decoded.arguments().get("value"));
        Map<?, ?> nested = Assertions.assertInstanceOf(Map.class, decoded.arguments().get("nested"));
        Assertions.assertEquals(Arrays.asList(null, true, "text", new BigDecimal("9223372036854775808")), nested.get("items"));
    }

    @Test
    void preservesAccessDenialWithoutReclassifyingToolResults() {
        var denied = DDMcpFunctionResult.accessDenied("MCP limit reached");
        var payload = gson.toJsonTree(denied);
        Assertions.assertEquals(JsonParser.parseString("""
            {"value":{"mcpErrorCode":"ACCESS_DENIED","message":"MCP limit reached"},"error":true}
            """), payload);
        Assertions.assertEquals("MCP limit reached", gson.fromJson(payload, DDMcpFunctionResult.class).accessDeniedMessage());
        Assertions.assertNull(new DDMcpFunctionResult(denied.value(), false).accessDeniedMessage());
        Assertions.assertNull(new DDMcpFunctionResult(Map.of("message", "MCP limit reached"), true).accessDeniedMessage());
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
        var projects = new DDMcpListProjectsResult(List.of(new DDMcpProject("project-1", "Project", null)), 2);
        Assertions.assertEquals(JsonParser.parseString("""
            {"projects":[{"id":"project-1","name":"Project","description":null}],"lockedProjects":2}
            """), gson.toJsonTree(projects));
        Assertions.assertEquals(projects, gson.fromJson(gson.toJson(projects), DDMcpListProjectsResult.class));

        var datasources = new DDMcpListDatasourcesResult(List.of(
            new DDMcpDatasource("connection-1", "Connection", "project-1", "Project", "PostgreSQL", true)), 2);
        Assertions.assertEquals(JsonParser.parseString("""
            {"datasources":[{"datasourceId":"connection-1","name":"Connection","projectId":"project-1",
            "projectName":"Project","databaseType":"PostgreSQL","requiresManualConnection":true}],"lockedProjects":2}
            """), gson.toJsonTree(datasources));
        Assertions.assertEquals(datasources, gson.fromJson(gson.toJson(datasources), DDMcpListDatasourcesResult.class));
    }

    @Test
    void defaultsLockedProjectsToZeroForLegacyDiscoveryResults() {
        var projects = gson.fromJson("{\"projects\":[]}", DDMcpListProjectsResult.class);
        Assertions.assertEquals(new DDMcpListProjectsResult(List.of()), projects);
        Assertions.assertEquals(JsonParser.parseString("{\"projects\":[],\"lockedProjects\":0}"), gson.toJsonTree(projects));

        var datasources = gson.fromJson("{\"datasources\":[]}", DDMcpListDatasourcesResult.class);
        Assertions.assertEquals(new DDMcpListDatasourcesResult(List.of()), datasources);
        Assertions.assertEquals(JsonParser.parseString("{\"datasources\":[],\"lockedProjects\":0}"), gson.toJsonTree(datasources));
    }
}
