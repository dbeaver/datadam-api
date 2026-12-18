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

import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;

import java.util.Objects;
import java.util.Set;
import java.util.UUID;

public record DDRemoteDamSessionInfo(
    @NotNull String appDeploymentId,
    @NotNull String appInstanceId,
    @NotNull String damSessionId,
    @NotNull DDRemoteDamSettings settings,
    @NotNull UUID accountId,
    @Nullable UUID userId,
    @NotNull Set<String> permissions
) {
    public DDRemoteDamSessionInfo {
        Objects.requireNonNull(settings);
        Objects.requireNonNull(accountId);
        permissions = Set.copyOf(permissions);
        DDRemoteDamMessage.requireText(appDeploymentId, "appDeploymentId");
        DDRemoteDamMessage.requireText(appInstanceId, "appInstanceId");
        DDRemoteDamMessage.requireText(damSessionId, "damSessionId");
    }

    public DDRemoteDamSessionInfo(
        @NotNull String appDeploymentId,
        @NotNull String appInstanceId,
        @NotNull String damSessionId,
        @NotNull DDRemoteDamSettings settings,
        @NotNull UUID accountId
    ) {
        this(appDeploymentId, appInstanceId, damSessionId, settings, accountId, null, Set.of());
    }

    public boolean isSameSession(@Nullable DDRemoteDamSessionInfo other) {
        return other != null && appDeploymentId.equals(other.appDeploymentId)
            && appInstanceId.equals(other.appInstanceId) && damSessionId.equals(other.damSessionId)
            && accountId.equals(other.accountId);
    }
}
