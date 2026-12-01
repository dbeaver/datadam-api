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

public record DDRemoteDamHandshakeResponse(
    @NotNull String damSessionId,
    @NotNull DDRemoteDamSettings settings,
    boolean authenticationRefresh,
    @Nullable DDRemoteDamReconnectSecret reconnectSecret
) {
    public DDRemoteDamHandshakeResponse(
        @NotNull String damSessionId, @NotNull DDRemoteDamSettings settings, boolean authenticationRefresh
    ) {
        this(damSessionId, settings, authenticationRefresh, null);
    }

    public DDRemoteDamHandshakeResponse(@NotNull String damSessionId, @NotNull DDRemoteDamSettings settings) {
        this(damSessionId, settings, false);
    }

    public DDRemoteDamHandshakeResponse(@NotNull String damSessionId) {
        this(damSessionId, DDRemoteDamSettings.EMPTY);
    }

    public DDRemoteDamHandshakeResponse {
        Objects.requireNonNull(settings);
        DDRemoteDamMessage.requireText(damSessionId, "damSessionId");
        if (damSessionId.length() > DDRemoteDamRegistrationRequest.Resume.MAX_SESSION_ID_LENGTH) {
            throw new IllegalArgumentException("Dam session ID is too long");
        }
    }
}
