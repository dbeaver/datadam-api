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
package com.dbeaver.datadam.dam.remote.api.transport;

import org.jkiss.code.NotNull;

import java.io.InputStream;
import java.util.UUID;

/** Byte streams of one message connection. An RPC argument or result declared as InputStream travels as a stream ID. */
public interface DDRemoteDamStreams {
    /** Offers a source to the peer and returns the ID to hand over. The source is closed once the peer is done with it. */
    @NotNull
    UUID publish(@NotNull InputStream source);

    /** Reads the stream the peer has published under this ID. */
    @NotNull
    InputStream open(@NotNull UUID streamId);

    /** Withdraws a published source: it is closed and the peer can read no more of it. */
    void discard(@NotNull UUID streamId);
}
