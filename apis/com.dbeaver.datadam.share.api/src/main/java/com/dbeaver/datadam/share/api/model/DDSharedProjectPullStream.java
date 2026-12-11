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
package com.dbeaver.datadam.share.api.model;

import org.jkiss.code.NotNull;

import java.io.InputStream;
import java.util.List;

/** The current project configuration: {@code ciphertext} carries the files one after another in the listed order. */
public record DDSharedProjectPullStream(
    @NotNull DDSharedProjectRevision currentRevision,
    @NotNull List<DDSharedProjectUpload.FileMetadata> files,
    @NotNull InputStream ciphertext
) {
}
