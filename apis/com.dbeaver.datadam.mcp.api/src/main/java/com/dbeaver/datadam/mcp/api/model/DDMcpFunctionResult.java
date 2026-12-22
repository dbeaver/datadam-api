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
package com.dbeaver.datadam.mcp.api.model;

import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;

import java.util.Map;

public record DDMcpFunctionResult(@NotNull Object value, boolean error) {
    private static final String ERROR_CODE = "mcpErrorCode";
    private static final String MESSAGE = "message";

    @NotNull
    public static DDMcpFunctionResult accessDenied(@NotNull String message) {
        return new DDMcpFunctionResult(Map.of(ERROR_CODE, DDMcpFunctionErrorCode.ACCESS_DENIED.name(), MESSAGE, message), true);
    }

    @Nullable
    public String accessDeniedMessage() {
        if (error && value instanceof Map<?, ?> details
            && DDMcpFunctionErrorCode.ACCESS_DENIED.name().equals(details.get(ERROR_CODE))
            && details.get(MESSAGE) instanceof String message) {
            return message;
        }
        return null;
    }
}
