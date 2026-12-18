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

import java.util.Objects;
import java.util.UUID;

public class MessagingRequestReplyException extends Exception {
    public enum Reason {
        CLOSED, DISCONNECTED, OVERLOADED, SEND_FAILED, TIMEOUT, REMOTE_ERROR
    }

    private final Reason reason;
    @Nullable
    private final MessagingRequestReplyMessage.Error remoteError;
    @Nullable
    private final UUID requestId;

    public MessagingRequestReplyException(@NotNull Reason reason) {
        this(reason, null);
    }

    public MessagingRequestReplyException(@NotNull Reason reason, @Nullable Throwable cause) {
        this(reason, cause, null);
    }

    public MessagingRequestReplyException(@NotNull MessagingRequestReplyMessage.Error remoteError) {
        this(remoteError, null);
    }

    MessagingRequestReplyException(@NotNull Reason reason, @Nullable Throwable cause, @Nullable UUID requestId) {
        this(reason, null, cause, requestId);
    }

    MessagingRequestReplyException(@NotNull MessagingRequestReplyMessage.Error remoteError, @Nullable UUID requestId) {
        this(Reason.REMOTE_ERROR, Objects.requireNonNull(remoteError), null, requestId);
    }

    private MessagingRequestReplyException(
        @NotNull Reason reason,
        @Nullable MessagingRequestReplyMessage.Error remoteError,
        @Nullable Throwable cause,
        @Nullable UUID requestId
    ) {
        super(remoteError == null ? message(Objects.requireNonNull(reason)) : "Remote request failed: " + remoteError, cause);
        this.reason = reason;
        this.remoteError = remoteError;
        this.requestId = requestId;
    }

    @NotNull
    MessagingRequestReplyException forRequest(@NotNull UUID requestId) {
        return new MessagingRequestReplyException(reason, remoteError, this, requestId);
    }

    @NotNull
    public Reason reason() {
        return reason;
    }

    @Nullable
    public MessagingRequestReplyMessage.Error remoteError() {
        return remoteError;
    }

    @Nullable
    public UUID requestId() {
        return requestId;
    }

    @NotNull
    private static String message(@NotNull Reason reason) {
        return switch (reason) {
            case CLOSED -> "Request/reply endpoint is closed";
            case DISCONNECTED -> "Request/reply transport was disconnected";
            case OVERLOADED -> "Request/reply capacity is unavailable";
            case SEND_FAILED -> "Request/reply message could not be sent";
            case TIMEOUT -> "Request/reply deadline expired";
            case REMOTE_ERROR -> "Remote request failed";
        };
    }
}
