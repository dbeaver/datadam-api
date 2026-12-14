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

import java.util.UUID;

/**
 * Trusted gateway metadata for a Desktop tool invocation, separate from tool arguments.
 * Client ID and source IP are optional. Older gateways may omit account and policy information.
 */
public record DDMcpRequestContext(
    @Nullable String clientId,
    @NotNull UUID userId,
    @Nullable String sourceIp,
    @Nullable UUID accountId,
    @Nullable Limits limits
) {
    public DDMcpRequestContext(@Nullable String clientId, @NotNull UUID userId, @Nullable String sourceIp) {
        this(clientId, userId, sourceIp, null, null);
    }

    @NotNull
    public static DDMcpRequestContext forAccount(
        @NotNull UUID accountId,
        @NotNull UUID userId,
        @Nullable Integer connectionsPerHour
    ) {
        return new DDMcpRequestContext(null, userId, null, accountId,
            connectionsPerHour == null ? null : new Limits(connectionsPerHour));
    }

    /** Distinct project/datasource pairs per caller and account in a rolling hour. */
    public record Limits(@Nullable Integer connectionsPerHour) {
    }
}
