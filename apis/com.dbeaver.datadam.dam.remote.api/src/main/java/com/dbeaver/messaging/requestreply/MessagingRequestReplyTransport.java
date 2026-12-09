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

import java.time.Duration;
import java.util.concurrent.CompletionStage;

/** Provides asynchronous request/reply message transport for a selected peer. */
public interface MessagingRequestReplyTransport<P> {
    @NotNull
    MessagingSubscription subscribe(@NotNull Listener<P> listener) throws MessagingRequestReplyException;

    @NotNull
    CompletionStage<Void> send(@NotNull MessagingRequestReplyMessage<P> message);

    @NotNull
    default CompletionStage<Void> sendRequest(@NotNull MessagingRequestReplyMessage<P> request, @NotNull Duration timeout) {
        return send(request);
    }

    default void executeRequest(@NotNull Runnable request) {
        request.run();
    }

    default void discardResponse(@NotNull P response) {
        // By default, discarded responses require no explicit cleanup.
    }

    @FunctionalInterface
    interface ReplySender<P> {
        @NotNull
        CompletionStage<Void> send(@NotNull MessagingRequestReplyMessage<P> reply);
    }

    /** Receives endpoint messages and disconnection notifications. */
    interface Listener<P> {
        void onMessage(@NotNull MessagingRequestReplyMessage<P> message);

        default void onRequest(@NotNull MessagingRequestReplyMessage<P> request, @NotNull ReplySender<P> replySender) {
            onMessage(request);
        }

        void onDisconnect();
    }
}
