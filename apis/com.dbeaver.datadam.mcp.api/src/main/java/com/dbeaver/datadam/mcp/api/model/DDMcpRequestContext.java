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
 * Gateway metadata for one Desktop tool invocation.
 *
 * @param clientId OAuth client registration from the verified access token. Older Account peers may omit it.
 * @param userId DataDam UUID of the authenticated caller
 * @param sourceIp IPv4 or IPv6 literal reported by a trusted ingress. Absent without a reliable address.
 */
public record DDMcpRequestContext(@Nullable String clientId, @NotNull UUID userId, @Nullable String sourceIp) {
}
