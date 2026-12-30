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

import com.dbeaver.datadam.mcp.api.model.DDMcpDatabaseAuthentication;
import com.dbeaver.datadam.mcp.api.model.DDMcpDatabaseAuthentication.Request;
import com.dbeaver.datadam.mcp.api.model.DDMcpFunctionResult;
import com.google.gson.FieldNamingPolicy;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

class DDMcpDatabaseAuthenticationContractTest {
    private final GsonBuilder gsonBuilder = new GsonBuilder().serializeNulls();

    @Test
    void redirectRequiresPkceAndDoesNotAcceptFormFieldsOrSecrets() {
        var gson = gsonBuilder.setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES).create();
        String provider = "login.example.org";
        String state = UUID.randomUUID().toString();
        String url = "https://" + provider + "/authorize?response_type=code&code_challenge_method=S256"
            + "&code_challenge=" + "a".repeat(43) + "&redirect_uri=https%3A%2F%2Faccount.example.org&state=" + state;
        var auth = DDMcpDatabaseAuthentication.Authentication.redirect(provider, url);
        Assertions.assertFalse(auth.accepts(Map.of()));
        Assertions.assertTrue(auth.matchesRedirect(state, "https://account.example.org"));
        Assertions.assertFalse(auth.matchesRedirect(state, "https://other.example.org"));
        Assertions.assertFalse(auth.toString().contains(state));
        Assertions.assertEquals(auth, gson.fromJson(gson.toJson(auth), DDMcpDatabaseAuthentication.Authentication.class));
        for (var unsafe : List.of(url.replace("https:", "http:"), url + "&state=second", url + "&client%5Fsecret=test",
            url + "&code_verifier=test", url.replace("S256", "plain"), url.replace(provider, "other.example.org"),
            url.replace("response_type=code", "response_type=token"), url.replace("a".repeat(43), "a".repeat(42)),
            url.replace("&state=" + state, ""), url.replace("&redirect_uri=https%3A%2F%2Faccount.example.org", ""))) {
            Assertions.assertThrows(IllegalArgumentException.class,
                () -> DDMcpDatabaseAuthentication.Authentication.redirect(provider, unsafe));
        }
        var complete = new Request(null, "query", UUID.randomUUID(), Map.of("state", state, "code", "test-code"),
            DDMcpDatabaseAuthentication.Operation.COMPLETE_OAUTH);
        Assertions.assertEquals(complete, gson.fromJson(gson.toJson(complete), Request.class));
        Assertions.assertFalse(complete.toString().contains("test-code"));
    }

    @Test
    void keepsCredentialWireNamesAndRedactsThePassword() {
        var gson = gsonBuilder.setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES).create();
        var id = UUID.randomUUID();
        var request = Request.submit("query", id, "native", Map.of("userName", "test-user", "userPassword", "fixture-password"));
        var wire = gson.toJsonTree(request).getAsJsonObject();
        Assertions.assertEquals("SUBMIT", wire.get("operation").getAsString());
        Assertions.assertEquals("native", wire.get("authModel").getAsString());
        Assertions.assertEquals("query", wire.get("functionId").getAsString());
        Assertions.assertEquals("test-user", wire.getAsJsonObject("credentials").get("userName").getAsString());
        Assertions.assertEquals("fixture-password", wire.getAsJsonObject("credentials").get("userPassword").getAsString());
        Assertions.assertFalse(wire.has("username"));
        Assertions.assertFalse(wire.has("password"));
        Assertions.assertEquals(id.toString(), wire.get("requestId").getAsString());
        Assertions.assertEquals(request, gson.fromJson(wire, DDMcpDatabaseAuthentication.Request.class));
        Assertions.assertFalse(request.toString().contains("fixture-password"));

        var lookup = Request.describe("query", id);
        var json = gson.toJsonTree(lookup).getAsJsonObject();
        Assertions.assertTrue(json.getAsJsonObject("credentials").isEmpty());
        Assertions.assertEquals(lookup, gson.fromJson(json, Request.class));
        Assertions.assertTrue(json.get("authModel").isJsonNull());
        Assertions.assertEquals("DESCRIBE", json.remove("operation").getAsString());
        Assertions.assertThrows(JsonParseException.class, () -> gson.fromJson(json, Request.class));
        wire.addProperty("operation", "DESCRIBE");
        Assertions.assertThrows(IllegalArgumentException.class, () -> gson.fromJson(wire, Request.class));
        Assertions.assertThrows(IllegalArgumentException.class, () -> Request.submit("query", id, "native", Map.of()));
    }

    @Test
    void propertyFormsValidateTheExactSetOfFieldsWithoutPublishingSecrets() {
        var gson = gsonBuilder.setFieldNamingPolicy(FieldNamingPolicy.UPPER_CAMEL_CASE).create();
        var fields = List.of(
            new DDMcpDatabaseAuthentication.Field("identity", DDMcpDatabaseAuthentication.FieldType.TEXT, true, null, "Identity", null),
            new DDMcpDatabaseAuthentication.Field("secret", DDMcpDatabaseAuthentication.FieldType.PASSWORD, true, null, "Secret", null),
            new DDMcpDatabaseAuthentication.Field(
                "region", DDMcpDatabaseAuthentication.FieldType.SELECT, true, null, "Region", List.of("East", "West")),
            new DDMcpDatabaseAuthentication.Field("flag", DDMcpDatabaseAuthentication.FieldType.BOOLEAN, true, "true", "Flag", null)
        );
        var form = new DDMcpDatabaseAuthentication.Authentication(
            "properties:example", DDMcpDatabaseAuthentication.Interaction.FORM, fields);
        var values = Map.of("identity", "app", "secret", "fixture-secret", "flag", "false", "region", "West");
        var request = Request.submit("query", UUID.randomUUID(), form.modelId(), values);
        Assertions.assertEquals(request, gson.fromJson(gson.toJson(request), Request.class));
        Assertions.assertEquals(form, gson.fromJson(gson.toJson(form), form.getClass()));
        Assertions.assertFalse(request.toString().contains("fixture-secret"));
        Assertions.assertTrue(form.accepts(values));
        for (String key : values.keySet()) {
            var invalid = new java.util.HashMap<>(values);
            invalid.remove(key);
            Assertions.assertFalse(form.accepts(invalid));
            invalid.put("extra", "x");
            Assertions.assertFalse(form.accepts(invalid));
            invalid.remove("extra");
            invalid.put(key, "");
            Assertions.assertFalse(form.accepts(invalid));
        }
        Assertions.assertFalse(fields.get(2).accepts("other"));
        Assertions.assertFalse(fields.get(3).accepts("1"));
        var changed = new java.util.HashMap<>(values);
        changed.put("authType", "interactive");
        Assertions.assertFalse(form.accepts(changed));
        Assertions.assertThrows(IllegalArgumentException.class, () -> new DDMcpDatabaseAuthentication.Authentication(
            form.modelId(), form.type(), List.of(fields.get(1), fields.get(1))));
        Assertions.assertThrows(IllegalArgumentException.class, () -> Request.submit("query", UUID.randomUUID(),
            form.modelId(), Map.of("secret", "x".repeat(8193))));
        Assertions.assertThrows(IllegalArgumentException.class, () -> Request.submit("query", UUID.randomUUID(),
            "properties:native", values));
    }

    @Test
    void handlesEmptyInputAccordingToFieldType() {
        var text = new DDMcpDatabaseAuthentication.Field("name", DDMcpDatabaseAuthentication.FieldType.TEXT, false, null);
        var choice = new DDMcpDatabaseAuthentication.Field(
            "mode", DDMcpDatabaseAuthentication.FieldType.SELECT, false, null, "Mode", List.of("Full"));
        var password = new DDMcpDatabaseAuthentication.Field("secret", DDMcpDatabaseAuthentication.FieldType.PASSWORD, true, null);
        var flag = new DDMcpDatabaseAuthentication.Field("flag", DDMcpDatabaseAuthentication.FieldType.BOOLEAN, false, null);

        Assertions.assertTrue(text.accepts(""));
        Assertions.assertFalse(text.accepts("\n"));
        Assertions.assertTrue(choice.accepts(""));
        Assertions.assertFalse(choice.accepts(" "));
        Assertions.assertFalse(password.accepts(""));
        Assertions.assertTrue(password.accepts(" "));
        Assertions.assertFalse(flag.accepts(""));
    }

    @Test
    void formAndRequestUseTheSamePasswordLimits() {
        var nativeForm = DDMcpDatabaseAuthentication.Authentication.nativeForm(null, true);
        var propertyForm = new DDMcpDatabaseAuthentication.Authentication(
            "properties:example", DDMcpDatabaseAuthentication.Interaction.FORM,
            List.of(new DDMcpDatabaseAuthentication.Field(
                "userPassword", DDMcpDatabaseAuthentication.FieldType.PASSWORD, true, null, "Password", null))
        );
        var id = UUID.randomUUID();
        var atLimit = Map.of("userName", "user", "userPassword", "x".repeat(4096));
        var tooLong = Map.of("userName", "user", "userPassword", "x".repeat(4097));
        Assertions.assertTrue(nativeForm.accepts(atLimit));
        Assertions.assertDoesNotThrow(() -> Request.submit("query", id, nativeForm.modelId(), atLimit));
        Assertions.assertFalse(nativeForm.accepts(tooLong));
        Assertions.assertThrows(IllegalArgumentException.class, () -> Request.submit("query", id, nativeForm.modelId(), tooLong));

        var token = Map.of("userPassword", "x".repeat(8192));
        Assertions.assertTrue(propertyForm.accepts(token));
        Assertions.assertDoesNotThrow(() -> Request.submit("query", id, propertyForm.modelId(), token));
        Assertions.assertFalse(propertyForm.accepts(Map.of("userPassword", "x".repeat(8193))));
    }

    @Test
    void validatesNativeCredentials() {
        var id = UUID.randomUUID();
        Assertions.assertNotNull(Request.submit("query", id, "native", Map.of("userName", "user", "userPassword", "")));
        Assertions.assertThrows(IllegalArgumentException.class, () -> Request.submit("query", id, "other", Map.of()));
        Assertions.assertThrows(IllegalArgumentException.class,
            () -> Request.submit("query", id, "native", Map.of("userName", "user", "userPassword", "", "other", "property")));
        Assertions.assertThrows(IllegalArgumentException.class,
            () -> Request.submit("query", id, "native", Map.of("userName", "user")));
        Assertions.assertThrows(IllegalArgumentException.class,
            () -> Request.submit("query", id, "native", Map.of("userPassword", "password")));
        Assertions.assertThrows(IllegalArgumentException.class,
            () -> Request.submit(" ", id, "native", Map.of("userName", "user", "userPassword", "password")));
        Assertions.assertThrows(IllegalArgumentException.class,
            () -> Request.submit("query", id, "native", Map.of("userName", " ", "userPassword", "password")));
    }

    @Test
    void pendingFormExposesOnlyTheUsernameDefault() {
        var gson = gsonBuilder.setFieldNamingPolicy(FieldNamingPolicy.UPPER_CAMEL_CASE).create();
        var form = DDMcpDatabaseAuthentication.Authentication.nativeForm("db-user", true);
        var pending = new DDMcpDatabaseAuthentication.Response(DDMcpDatabaseAuthentication.Status.PENDING, "Warehouse", form);
        var wire = gson.toJsonTree(pending).getAsJsonObject();
        var authentication = wire.getAsJsonObject("authentication");
        Assertions.assertEquals("native", authentication.get("modelId").getAsString());
        Assertions.assertEquals("FORM", authentication.get("type").getAsString());
        var fields = authentication.getAsJsonArray("fields");
        Assertions.assertEquals("db-user", fields.get(0).getAsJsonObject().get("defaultValue").getAsString());
        Assertions.assertTrue(fields.get(1).getAsJsonObject().get("required").getAsBoolean());
        Assertions.assertTrue(fields.get(1).getAsJsonObject().get("defaultValue").isJsonNull());
        Assertions.assertEquals(pending, gson.fromJson(wire, DDMcpDatabaseAuthentication.Response.class));
        Assertions.assertThrows(IllegalArgumentException.class,
            () -> new DDMcpDatabaseAuthentication.Response(DDMcpDatabaseAuthentication.Status.CONNECTED, "Warehouse", form));
        fields.get(1).getAsJsonObject().addProperty("defaultValue", "forbidden");
        Assertions.assertThrows(RuntimeException.class, () -> gson.fromJson(wire, DDMcpDatabaseAuthentication.Response.class));
        fields.get(1).getAsJsonObject().addProperty("type", "TEXT");
        Assertions.assertThrows(RuntimeException.class, () -> gson.fromJson(wire, DDMcpDatabaseAuthentication.Response.class));
        wire.remove("authentication");
        Assertions.assertThrows(RuntimeException.class, () -> gson.fromJson(wire, DDMcpDatabaseAuthentication.Response.class));
    }

    @Test
    void keepsResponseWireNamesAndAcceptsExistingAliases() {
        var gson = gsonBuilder.setFieldNamingPolicy(FieldNamingPolicy.UPPER_CAMEL_CASE).create();
        var response = new DDMcpDatabaseAuthentication.Response(DDMcpDatabaseAuthentication.Status.CONNECTED, "Warehouse");
        var type = DDMcpDatabaseAuthentication.Response.class;
        var wire = gson.toJsonTree(response).getAsJsonObject();
        Assertions.assertEquals("CONNECTED", wire.get("status").getAsString());
        Assertions.assertEquals("Warehouse", wire.get("connectionName").getAsString());
        for (String json : List.of(
            wire.toString(),
            """
            {"status":"CONNECTED","connection_name":"Warehouse"}
            """,
            """
            {"Status":"CONNECTED","ConnectionName":"Warehouse"}
            """
        )) {
            Assertions.assertEquals(response, gson.fromJson(json, type));
        }
        Assertions.assertThrows(RuntimeException.class, () -> gson.fromJson("{}", type));
        Assertions.assertThrows(RuntimeException.class, () -> gson.fromJson("{\"status\":\"UNKNOWN\"}", type));
    }

    @Test
    void readsChallengesFromTheFunctionResult() {
        var gson = gsonBuilder.setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES).create();
        var id = UUID.randomUUID();
        var challenge = new DDMcpDatabaseAuthentication.Challenge(id, true);
        var result = new DDMcpFunctionResult(challenge, true);
        String json = gson.toJson(result);
        JsonElement value = JsonParser.parseString(json).getAsJsonObject().get("value");
        for (var candidate : List.of(result, gson.fromJson(json, DDMcpFunctionResult.class), new DDMcpFunctionResult(value, true),
            new DDMcpFunctionResult(Map.of("databaseAuthenticationRequestId", id, "authenticatedResume", true), true))) {
            Assertions.assertEquals(challenge, DDMcpDatabaseAuthentication.readChallenge(candidate));
        }
        Assertions.assertNull(DDMcpDatabaseAuthentication.readChallenge(new DDMcpFunctionResult(value, false)));
        var malformed = new DDMcpFunctionResult(Map.of("databaseAuthenticationRequestId", "1-1-1-1-1"), true);
        Assertions.assertNull(DDMcpDatabaseAuthentication.readChallenge(malformed));
        var invalidFlag = new DDMcpFunctionResult(Map.of("databaseAuthenticationRequestId", id, "authenticatedResume", "true"), true);
        Assertions.assertEquals(new DDMcpDatabaseAuthentication.Challenge(id), DDMcpDatabaseAuthentication.readChallenge(invalidFlag));
    }
}
