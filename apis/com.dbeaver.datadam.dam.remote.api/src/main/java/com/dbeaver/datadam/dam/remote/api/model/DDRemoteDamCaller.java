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

public record DDRemoteDamCaller(
    @NotNull UUID accountId,
    @NotNull UUID userId,
    @NotNull Set<String> permissions,
    @NotNull String damSessionId
) {
    private static final ThreadLocal<DDRemoteDamCaller> CURRENT = new ThreadLocal<>();

    public DDRemoteDamCaller {
        Objects.requireNonNull(accountId);
        Objects.requireNonNull(userId);
        permissions = Set.copyOf(permissions);
        DDRemoteDamMessage.requireText(damSessionId, "damSessionId");
    }

    @NotNull
    public static DDRemoteDamCaller current() {
        var caller = CURRENT.get();
        if (caller == null) {
            throw new IllegalStateException("Not inside a Remote Dam call");
        }
        return caller;
    }

    @Nullable
    public static DDRemoteDamCaller of(@NotNull DDRemoteDamSessionInfo session) {
        return session.userId() == null ? null
            : new DDRemoteDamCaller(session.accountId(), session.userId(), session.permissions(), session.damSessionId());
    }

    public static void run(@Nullable DDRemoteDamCaller caller, @NotNull Runnable action) {
        var previous = CURRENT.get();
        CURRENT.set(caller);
        try {
            action.run();
        } finally {
            if (previous == null) {
                CURRENT.remove();
            } else {
                CURRENT.set(previous);
            }
        }
    }

    @NotNull
    public static Runnable bind(@NotNull Runnable action) {
        var caller = CURRENT.get();
        return caller == null ? action : () -> run(caller, action);
    }
}
