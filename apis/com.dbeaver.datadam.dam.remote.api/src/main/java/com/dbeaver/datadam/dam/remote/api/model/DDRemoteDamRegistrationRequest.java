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

public sealed interface DDRemoteDamRegistrationRequest
    permits DDRemoteDamHandshakeRequest, DDRemoteDamRegistrationRequest.Hello, DDRemoteDamRegistrationRequest.Resume {

    record Hello(
        @NotNull DDRemoteDamHandshakeRequest request,
        @NotNull DDRemoteDamSecret damSecret,
        boolean streaming
    ) implements DDRemoteDamRegistrationRequest {
        public Hello(@NotNull DDRemoteDamHandshakeRequest request, @NotNull DDRemoteDamSecret damSecret) {
            this(request, damSecret, false);
        }

        public Hello {
            Objects.requireNonNull(request);
            Objects.requireNonNull(damSecret);
        }
    }

    record Resume(
        @NotNull String damSessionId,
        @NotNull DDRemoteDamSecret damSecret,
        boolean streaming
    ) implements DDRemoteDamRegistrationRequest {
        static final int MAX_SESSION_ID_LENGTH = 256;

        public Resume(@NotNull String damSessionId, @NotNull DDRemoteDamSecret damSecret) {
            this(damSessionId, damSecret, false);
        }

        public Resume {
            Objects.requireNonNull(damSecret);
            DDRemoteDamMessage.requireText(damSessionId, "damSessionId");
            if (damSessionId.length() > MAX_SESSION_ID_LENGTH) {
                throw new IllegalArgumentException("Dam session ID is too long");
            }
        }
    }
}
