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
package com.dbeaver.datadam.model.iam.core;

import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;

import java.io.Serializable;

public record DDIamPermission(
    @NotNull String action,
    @NotNull Effect effect
) implements Serializable {
    @NotNull
    public static DDIamPermission allow(@NotNull String action) {
        return new DDIamPermission(action, Effect.ALLOW);
    }

    @NotNull
    public static DDIamPermission deny(@NotNull String action) {
        return new DDIamPermission(action, Effect.DENY);
    }

    public enum Effect {
        ALLOW,
        DENY;

        @NotNull
        public static Effect combine(@Nullable Effect current, @NotNull Effect next) {
            return current == DENY ? DENY : next;
        }
    }
}
