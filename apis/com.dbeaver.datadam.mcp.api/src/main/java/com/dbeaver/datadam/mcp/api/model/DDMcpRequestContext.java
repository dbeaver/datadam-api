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
 * The client ID identifies an OAuth registration. Client name and username are display data only.
 * The address is the HTTP peer seen by the gateway and may identify a proxy.
 */
public record DDMcpRequestContext(
    @Nullable String clientId,
    @NotNull UUID userId,
    @Nullable String clientAddress,
    @Nullable UUID accountId,
    @Nullable Limits limits,
    @Nullable String clientName,
    @Nullable String username
) {
    public DDMcpRequestContext(
        @Nullable String clientId,
        @NotNull UUID userId,
        @Nullable String clientAddress,
        @Nullable UUID accountId,
        @Nullable Limits limits
    ) {
        this(clientId, userId, clientAddress, accountId, limits, null, null);
    }

    public DDMcpRequestContext(@Nullable String clientId, @NotNull UUID userId, @Nullable String clientAddress) {
        this(clientId, userId, clientAddress, null, null);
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
