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
package com.dbeaver.datadam.api.base;

import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;
import org.jkiss.dbeaver.DBException;

import java.util.regex.Pattern;

public final class DDCommonUtils {
    private static final Pattern EDGE_WHITESPACE = Pattern.compile("\\A[\\s\\p{Z}\\x{FEFF}]+|[\\s\\p{Z}\\x{FEFF}]+\\z");

    private DDCommonUtils() {
    }

    @Nullable
    public static String normalizeDescription(@Nullable String value, int maxLength) throws DescriptionValidationException {
        if (value == null) {
            return null;
        }
        String description = EDGE_WHITESPACE.matcher(value.replace("\r\n", "\n").replace('\r', '\n'))
            .replaceAll("");
        if (description.isEmpty()) {
            return null;
        }
        if (description.codePoints().allMatch(codePoint ->
            Character.isSpaceChar(codePoint) || Character.getType(codePoint) == Character.FORMAT)) {
            throw new DescriptionValidationException(DescriptionValidationReason.INVISIBLE_TEXT,
                "Description must contain visible text");
        }
        if (description.codePoints().anyMatch(codePoint -> codePoint != '\n' && Character.isISOControl(codePoint))) {
            throw new DescriptionValidationException(DescriptionValidationReason.CONTROL_CHARACTERS,
                "Description must not contain control characters");
        }
        if (description.codePointCount(0, description.length()) > maxLength) {
            throw new DescriptionValidationException(DescriptionValidationReason.TOO_LONG,
                "Description must not exceed " + maxLength + " Unicode code points");
        }
        return description;
    }

    public enum DescriptionValidationReason {
        INVISIBLE_TEXT,
        CONTROL_CHARACTERS,
        TOO_LONG
    }

    public static final class DescriptionValidationException extends DBException {
        @NotNull
        private final DescriptionValidationReason reason;

        private DescriptionValidationException(@NotNull DescriptionValidationReason reason, @NotNull String message) {
            super(message);
            this.reason = reason;
        }

        @NotNull
        public DescriptionValidationReason getReason() {
            return reason;
        }
    }
}
