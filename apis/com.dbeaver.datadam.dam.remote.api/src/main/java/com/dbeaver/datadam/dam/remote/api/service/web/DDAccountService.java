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

import com.dbeaver.datadam.api.base.DDProtocolVersion;
import com.dbeaver.datadam.api.base.DDRemoteService;
import com.dbeaver.datadam.dam.remote.api.exception.DDRemoteDamException;
import com.dbeaver.datadam.dam.remote.api.model.DDAccountInfo;
import org.jkiss.api.ApiVersion;
import org.jkiss.code.NotNull;

import java.util.List;

public interface DDAccountService extends DDRemoteService {
    String SERVICE_ID = "datadam.account";

    @ApiVersion(version = DDProtocolVersion.BASELINE)
    @NotNull
    DDAccountInfo getAccountInfo() throws DDRemoteDamException;

    @ApiVersion(version = DDProtocolVersion.BASELINE)
    @NotNull
    List<String> getPermissions() throws DDRemoteDamException;
}
