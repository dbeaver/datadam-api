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
package com.dbeaver.messaging.requestreply;

import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;

/** Handles incoming requests and returns response payloads. */
@FunctionalInterface
public interface MessagingRequestHandler<P> {
    @Nullable
    P handle(@NotNull P request) throws Exception;

    /** Produces a reply that owns its resources until the transport accepts it. */
    @FunctionalInterface
    interface Managed<P> {
        @NotNull
        Reply<P> handle(@NotNull P request) throws Exception;
    }

    record Reply<P>(@Nullable P payload, @Nullable Runnable onDiscard) {
        public void discard() {
            if (onDiscard != null) {
                onDiscard.run();
            }
        }
    }
}
