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
package com.dbeaver.datadam.share.api;

import com.dbeaver.datadam.api.base.DDExceptionRemote;
import com.dbeaver.datadam.api.base.DDRemoteService;
import com.dbeaver.datadam.share.api.exception.DDShareException;
import com.dbeaver.datadam.share.api.service.DDSharedProjectService;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

class DDShareContractTest {
    @Test
    void remoteContractsShareServiceAndExceptionBaseTypes() {
        Assertions.assertTrue(DDRemoteService.class.isAssignableFrom(DDSharedProjectService.class));
        DDExceptionRemote plain = new DDShareException("Project operation failed");
        Assertions.assertEquals("Project operation failed", plain.getMessage());
        Assertions.assertNull(plain.getCause());

        var cause = new IllegalArgumentException("Invalid request");
        DDExceptionRemote wrapped = new DDShareException("Project operation failed", cause);
        Assertions.assertEquals("Project operation failed", wrapped.getMessage());
        Assertions.assertSame(cause, wrapped.getCause());
    }
}
