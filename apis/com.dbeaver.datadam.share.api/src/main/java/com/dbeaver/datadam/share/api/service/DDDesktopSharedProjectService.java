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
package com.dbeaver.datadam.share.api.service;

import com.dbeaver.datadam.api.base.DDRemoteService;
import com.dbeaver.datadam.share.api.exception.DDShareException;
import com.dbeaver.datadam.share.api.model.DDSharedProject;
import com.dbeaver.datadam.share.api.model.DDSharedProjectRevision;
import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/** Shared-project operations over an authenticated desktop WebSocket session. */
public interface DDDesktopSharedProjectService extends DDRemoteService {
    String SERVICE_ID = "dbeaver.dam.shared-projects";
    int MAX_PAGE_SIZE = 10;
    int MAX_CHUNK_BYTES = 16 * 1024;

    /** Request pages until a page contains fewer than {@code limit} entries. */
    @NotNull
    List<DDSharedProject> listProjects(int offset, int limit) throws DDShareException;

    @NotNull
    DDSharedProject createProject(
        @NotNull UUID apiKeyId, @NotNull UUID projectId, @NotNull String name, @Nullable String description
    ) throws DDShareException;

    @NotNull
    DDSharedProject updateProject(
        @NotNull UUID projectId, @NotNull String name, @Nullable String description
    ) throws DDShareException;

    boolean deleteProject(@NotNull UUID projectId) throws DDShareException;

    @NotNull
    DDSharedProjectRevision getCurrentProjectRevision(@NotNull UUID projectId) throws DDShareException;

    /** Request pages until a page contains fewer than {@code limit} entries. */
    @NotNull
    List<DDSharedProjectRevision> getProjectRevisions(
        @NotNull UUID projectId, @Nullable LocalDateTime startTime, @Nullable LocalDateTime endTime,
        int offset, int limit
    ) throws DDShareException;

    /** Starts a session-scoped, immutable snapshot of a serialized DDSharedProjectPullResponse. */
    @NotNull
    UUID beginPull(@NotNull UUID projectId) throws DDShareException;

    /** Returns a Base64-encoded UTF-8 JSON chunk, or null after the final chunk. */
    @Nullable
    String readPullChunk(@NotNull UUID transferId, int index) throws DDShareException;

    void endPull(@NotNull UUID transferId) throws DDShareException;

    /** Starts a session-scoped upload of a serialized DDSharedProjectConfiguration. */
    @NotNull
    UUID beginPush(
        @NotNull UUID apiKeyId, @NotNull UUID projectId, @NotNull String lastKnownConfigurationFingerprint
    ) throws DDShareException;

    /** Appends the next Base64-encoded UTF-8 JSON chunk; the decoded chunk must not exceed MAX_CHUNK_BYTES. */
    void appendPushChunk(@NotNull UUID transferId, int index, @NotNull String chunk) throws DDShareException;

    /** Applies the completed upload with the usual atomic fingerprint check. */
    @NotNull
    DDSharedProjectRevision commitPush(@NotNull UUID transferId) throws DDShareException;

    void discardPush(@NotNull UUID transferId) throws DDShareException;
}
