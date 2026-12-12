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
package com.dbeaver.datadam.dam.remote.api.model;

import com.dbeaver.datadam.api.base.DDProtocolVersion;
import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;

public record DDRemoteDamHandshakeRequest(
    @NotNull String appDeploymentId,
    @NotNull String appInstanceId,
    @NotNull String workspaceId,
    @NotNull String clientDamId,
    @NotNull String product,
    @NotNull String version,
    @Nullable String suggestedName,
    @Nullable String protocolVersion
) implements DDRemoteDamRegistrationRequest {
    public static final int MAX_WORKSPACE_ID_LENGTH = 256;
    public static final int MAX_CLIENT_DAM_ID_LENGTH = 2048;

    public DDRemoteDamHandshakeRequest(
        @NotNull String appDeploymentId, @NotNull String appInstanceId, @NotNull String workspaceId,
        @NotNull String clientDamId, @NotNull String product, @NotNull String version
    ) {
        this(appDeploymentId, appInstanceId, workspaceId, clientDamId, product, version, null);
    }

    public DDRemoteDamHandshakeRequest(
        @NotNull String appDeploymentId, @NotNull String appInstanceId, @NotNull String workspaceId,
        @NotNull String clientDamId, @NotNull String product, @NotNull String version, @Nullable String suggestedName
    ) {
        this(appDeploymentId, appInstanceId, workspaceId, clientDamId, product, version, suggestedName, null);
    }

    public DDRemoteDamHandshakeRequest {
        DDRemoteDamMessage.requireText(appDeploymentId, "appDeploymentId");
        DDRemoteDamMessage.requireText(appInstanceId, "appInstanceId");
        DDRemoteDamMessage.requireText(workspaceId, "workspaceId");
        if (workspaceId.length() > MAX_WORKSPACE_ID_LENGTH) {
            throw new IllegalArgumentException("Invalid workspaceId");
        }
        DDRemoteDamMessage.requireText(clientDamId, "clientDamId");
        if (!isValidClientDamId(clientDamId)) {
            throw new IllegalArgumentException("Invalid clientDamId");
        }
        DDRemoteDamMessage.requireText(product, "product");
        DDRemoteDamMessage.requireText(version, "version");
        if (protocolVersion != null && !DDProtocolVersion.isValid(protocolVersion)) {
            throw new IllegalArgumentException("Invalid protocol version");
        }
        if (suggestedName != null) {
            suggestedName = DDRemoteDam.normalizeName(suggestedName);
        }
    }

    public static boolean isValidClientDamId(@Nullable String clientDamId) {
        return clientDamId != null && clientDamId.length() <= MAX_CLIENT_DAM_ID_LENGTH && clientDamId.matches("[A-Za-z0-9_-]+");
    }
}
