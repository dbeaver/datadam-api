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

import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;

public final class DDMcpDatabaseAuthentication {
    private DDMcpDatabaseAuthentication() {
    }

    public record Request(
        @NotNull String functionId,
        @NotNull UUID requestId,
        @Nullable String username,
        @Nullable String password
    ) {
        @Override
        @NotNull
        public String toString() {
            return "Database authentication request";
        }
    }

    public record Response(@NotNull Status status, @Nullable String connectionName) {
        public Response {
            Objects.requireNonNull(status, "status");
        }
    }

    public record Challenge(@NotNull UUID databaseAuthenticationRequestId) {
    }

    @Nullable
    public static UUID requestId(@Nullable DDMcpFunctionResult result) {
        if (result == null || !result.error()) {
            return null;
        }
        if (result.value() instanceof Challenge challenge) {
            return challenge.databaseAuthenticationRequestId();
        }
        if (result.value() instanceof Map<?, ?> fields && fields.get("databaseAuthenticationRequestId") instanceof String id) {
            try {
                UUID parsed = UUID.fromString(id);
                return parsed.toString().equalsIgnoreCase(id) ? parsed : null;
            } catch (IllegalArgumentException ignored) {
                return null;
            }
        }
        return null;
    }

    public enum Status {
        PENDING,
        CONNECTED,
        FAILED,
        EXPIRED
    }
}
