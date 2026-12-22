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
package com.dbeaver.datadam.mcp.api.service.desktop;

import com.dbeaver.datadam.api.base.DDProtocolVersion;
import com.dbeaver.datadam.api.base.DDRemoteService;
import com.dbeaver.datadam.mcp.api.exception.DDMcpFunctionException;
import com.dbeaver.datadam.mcp.api.model.DDMcpDatabaseAuthentication;
import com.dbeaver.datadam.mcp.api.model.DDMcpFunctionCall;
import com.dbeaver.datadam.mcp.api.model.DDMcpFunctionDescriptor;
import com.dbeaver.datadam.mcp.api.model.DDMcpFunctionErrorCode;
import com.dbeaver.datadam.mcp.api.model.DDMcpFunctionResult;
import org.jkiss.api.ApiVersion;
import org.jkiss.code.NotNull;

import java.util.List;

/**
 * Remotely available MCP functions of one authenticated desktop.
 */
public interface DDMcpFunctionService extends DDRemoteService {
    String SERVICE_ID = "dbeaver.mcp.functions";

    /** Keep access denials out of generic RPC handler failures. Older clients still receive an error result. */
    @NotNull
    static DDMcpFunctionService forRpc(@NotNull DDMcpFunctionService delegate) {
        return new DDMcpFunctionService() {
            @Override
            @NotNull
            public DDMcpDatabaseAuthentication.Response authenticateDatabase(@NotNull DDMcpDatabaseAuthentication.Request request)
                throws DDMcpFunctionException {
                return delegate.authenticateDatabase(request);
            }

            @Override
            @NotNull
            public DDMcpFunctionResult callAuthenticatedFunction(@NotNull DDMcpFunctionCall call) throws DDMcpFunctionException {
                return delegate.callAuthenticatedFunction(call);
            }

            @Override
            @NotNull
            public List<DDMcpFunctionDescriptor> getFunctions() throws DDMcpFunctionException {
                return delegate.getFunctions();
            }

            @Override
            @NotNull
            public DDMcpFunctionResult callFunction(@NotNull DDMcpFunctionCall call) throws DDMcpFunctionException {
                try {
                    return delegate.callFunction(call);
                } catch (DDMcpFunctionException e) {
                    if (e.getCode() != DDMcpFunctionErrorCode.ACCESS_DENIED) {
                        throw e;
                    }
                    return DDMcpFunctionResult.accessDenied(e.getMessage());
                }
            }
        };
    }

    @ApiVersion(version = DDProtocolVersion.BASELINE)
    @NotNull
    List<DDMcpFunctionDescriptor> getFunctions() throws DDMcpFunctionException;

    @ApiVersion(version = DDProtocolVersion.BASELINE)
    @NotNull
    DDMcpFunctionResult callFunction(@NotNull DDMcpFunctionCall call) throws DDMcpFunctionException;

    /**
     * The protected Remote Dam codec attaches {@link DDMcpDatabaseAuthentication#CLIENT_BINDING_FIELD} and
     * {@link DDMcpDatabaseAuthentication#REQUIRED_SESSION_FIELD} to the RPC payload outside tool arguments.
     * Desktop must reject a call without this binding and session.
     */
    @NotNull
    DDMcpFunctionResult callAuthenticatedFunction(@NotNull DDMcpFunctionCall call) throws DDMcpFunctionException;

    @NotNull
    DDMcpDatabaseAuthentication.Response authenticateDatabase(@NotNull DDMcpDatabaseAuthentication.Request request)
        throws DDMcpFunctionException;
}
