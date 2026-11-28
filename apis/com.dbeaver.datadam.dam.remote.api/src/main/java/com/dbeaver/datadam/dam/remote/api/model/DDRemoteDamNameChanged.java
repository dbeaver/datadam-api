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

import java.util.Map;

/** Notification that the server has persisted an actual Dam name change. */
public record DDRemoteDamNameChanged(@NotNull String damName) {
    public static final String TOPIC = "dam.name";
    public static final String TYPE_CHANGED = "changed";
    private static final String FIELD_DAM_NAME = "damName";

    public DDRemoteDamNameChanged {
        damName = DDRemoteDam.normalizeName(damName);
    }

    @NotNull
    public DDRemoteDamMessage toMessage() {
        return new DDRemoteDamMessage(TOPIC, TYPE_CHANGED, Map.of(FIELD_DAM_NAME, damName));
    }

    public static boolean isNameChanged(@NotNull DDRemoteDamMessage message) {
        return TOPIC.equals(message.topic()) && TYPE_CHANGED.equals(message.type());
    }

    @NotNull
    public static DDRemoteDamNameChanged fromMessage(@NotNull DDRemoteDamMessage message) {
        if (!isNameChanged(message) || !(message.payload().get(FIELD_DAM_NAME) instanceof String name)) {
            throw new IllegalArgumentException("Expected a Dam name change notification");
        }
        return new DDRemoteDamNameChanged(name);
    }
}
