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
package com.dbeaver.datadam.dam.remote.api.service.web;

import com.dbeaver.datadam.api.base.DDRemoteService;
import com.dbeaver.datadam.dam.remote.api.exception.DDRemoteDamException;
import com.dbeaver.datadam.dam.remote.api.model.DDConnectedRemoteDam;
import com.dbeaver.datadam.dam.remote.api.model.DDDesktopAccountInfo;
import com.dbeaver.datadam.dam.remote.api.model.DDDesktopCryptoState;
import com.dbeaver.datadam.dam.remote.api.model.DDDesktopDamSettingsState;
import com.dbeaver.datadam.dam.remote.api.model.DDRemoteDamSettings;
import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;

import java.util.UUID;

/** Account operations available to an authenticated desktop WebSocket session. */
public interface DDDesktopAccountService extends DDRemoteService {
    String SERVICE_ID = "dbeaver.dam.account";

    @NotNull
    DDDesktopAccountInfo getAccountInfo() throws DDRemoteDamException;

    @NotNull
    DDDesktopCryptoState getCryptoState() throws DDRemoteDamException;

    boolean canRenameDam() throws DDRemoteDamException;

    @NotNull
    DDDesktopDamSettingsState getDamSettings(@NotNull String clientDamId) throws DDRemoteDamException;

    boolean canManageDamSettings() throws DDRemoteDamException;

    @NotNull
    DDRemoteDamSettings setDamSetting(
        @NotNull String clientDamId, @NotNull String key, @NotNull String value, @NotNull UUID expectedAccountId
    ) throws DDRemoteDamException;

    @Nullable
    DDConnectedRemoteDam getDam(@NotNull String clientDamId) throws DDRemoteDamException;

    @NotNull
    DDConnectedRemoteDam renameDam(@NotNull String clientDamId, @NotNull String damName) throws DDRemoteDamException;
}
