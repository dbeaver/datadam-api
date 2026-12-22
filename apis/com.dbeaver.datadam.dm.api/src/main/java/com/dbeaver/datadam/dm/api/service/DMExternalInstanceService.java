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

package com.dbeaver.datadam.dm.api.service;

import com.dbeaver.datadam.dm.api.model.DMAwsMarketplaceInstanceInfo;
import com.dbeaver.datadam.dm.api.model.DMException;
import com.dbeaver.datadam.dm.api.model.DMGcpMarketplaceInstanceInfo;
import org.jkiss.code.NotNull;
import org.jkiss.utils.rest.RequestMapping;

/**
 * External instance service.
 */
public interface DMExternalInstanceService {

    /**
     * Controller for validating aws marketplace product and generating license.
     */
    @NotNull
    String validateMarketplaceAws(@NotNull DMAwsMarketplaceInstanceInfo instanceInfo) throws DMException;

    /**
     * Controller for validating GCP marketplace product and generating license.
     */
    @NotNull
    @RequestMapping(timeout = 10)
    String validateMarketplaceGcp(@NotNull DMGcpMarketplaceInstanceInfo instanceInfo) throws DMException;
}
