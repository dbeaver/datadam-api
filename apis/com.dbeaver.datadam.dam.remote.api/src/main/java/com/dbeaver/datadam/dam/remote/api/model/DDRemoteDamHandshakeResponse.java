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

import java.util.Objects;
import java.util.UUID;

public record DDRemoteDamHandshakeResponse(
    @NotNull String damSessionId,
    @NotNull DDRemoteDamSettings settings,
    boolean authenticationRefresh,
    @NotNull UUID accountId,
    boolean streaming
) {
    public DDRemoteDamHandshakeResponse(
        @NotNull String damSessionId, @NotNull DDRemoteDamSettings settings, boolean authenticationRefresh, @NotNull UUID accountId
    ) {
        this(damSessionId, settings, authenticationRefresh, accountId, false);
    }

    public DDRemoteDamHandshakeResponse {
        Objects.requireNonNull(settings);
        Objects.requireNonNull(accountId);
        DDRemoteDamMessage.requireText(damSessionId, "damSessionId");
        if (damSessionId.length() > DDRemoteDamRegistrationRequest.Resume.MAX_SESSION_ID_LENGTH) {
            throw new IllegalArgumentException("Dam session ID is too long");
        }
    }
}
