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

import java.util.Base64;
import java.util.regex.Pattern;

public record DDRemoteDamReconnectSecret(@NotNull String value) {
    public static final int BYTE_LENGTH = 32;
    private static final Pattern ENCODED = Pattern.compile("[A-Za-z0-9_-]{43}");
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();

    public DDRemoteDamReconnectSecret {
        if (!isCanonicalEncoding(value)) {
            throw new IllegalArgumentException("Invalid reconnect secret");
        }
    }

    static boolean isCanonicalEncoding(@Nullable String value) {
        return value != null && ENCODED.matcher(value).matches()
            && ENCODER.encodeToString(Base64.getUrlDecoder().decode(value)).equals(value);
    }

    @NotNull
    public static DDRemoteDamReconnectSecret fromBytes(@NotNull byte[] bytes) {
        if (bytes.length != BYTE_LENGTH) {
            throw new IllegalArgumentException("Invalid reconnect secret length");
        }
        return new DDRemoteDamReconnectSecret(ENCODER.encodeToString(bytes));
    }

    @Override
    @NotNull
    public String toString() {
        return "DDRemoteDamReconnectSecret[<redacted>]";
    }
}
