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
import com.google.gson.JsonParseException;
import com.google.gson.JsonPrimitive;
import com.google.gson.annotations.JsonAdapter;
import com.google.gson.annotations.SerializedName;
import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;

import java.lang.reflect.Type;
import java.util.Map;
import java.util.UUID;

public record DDMcpFunctionCall(
    @NotNull String functionId,
    @NotNull Map<String, Object> arguments,
    @Nullable DDMcpRequestContext requestContext,
    @JsonAdapter(SessionFieldReader.class)
    @SerializedName(DDMcpDatabaseAuthentication.CLIENT_BINDING_FIELD) @Nullable String clientBinding,
    @JsonAdapter(SessionFieldReader.class)
    @SerializedName(DDMcpDatabaseAuthentication.REQUIRED_SESSION_FIELD) @Nullable UUID requiredDatabaseSession
) {
    // The default Gson adapters accept numeric bindings and abbreviated UUIDs.
    private static final class SessionFieldReader implements JsonDeserializer<Object> {
        @Override
        @NotNull
        public Object deserialize(@NotNull JsonElement json, @NotNull Type type, @NotNull JsonDeserializationContext context) {
            if (json instanceof JsonPrimitive primitive && primitive.isString()) {
                String value = primitive.getAsString();
                if (type == String.class && !value.isBlank()) {
                    return value;
                }
                if (type == UUID.class) {
                    UUID id = DDMcpDatabaseAuthentication.parseRequestId(value);
                    if (id != null) {
                        return id;
                    }
                }
            }
            throw new JsonParseException("Invalid database session binding");
        }
    }

    public DDMcpFunctionCall {
        if (clientBinding != null && (clientBinding.isBlank() || arguments == null)
            || requiredDatabaseSession != null && clientBinding == null) {
            throw new IllegalArgumentException("Invalid database session binding");
        }
    }

    public DDMcpFunctionCall(
        @NotNull String functionId, @NotNull Map<String, Object> arguments, @Nullable DDMcpRequestContext requestContext
    ) {
        this(functionId, arguments, requestContext, null, null);
    }

    public DDMcpFunctionCall(@NotNull String functionId, @NotNull Map<String, Object> arguments) {
        this(functionId, arguments, null);
    }
}
