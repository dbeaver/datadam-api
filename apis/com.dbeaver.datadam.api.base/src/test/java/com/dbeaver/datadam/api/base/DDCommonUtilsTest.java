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

import org.jkiss.dbeaver.DBException;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;

class DDCommonUtilsTest {
    @Test
    void clearsMissingOrWhitespaceOnlyDescriptions() throws DBException {
        Assertions.assertNull(DDCommonUtils.normalizeDescription(null, 3));
        Assertions.assertNull(DDCommonUtils.normalizeDescription(" \t\u00A0\r\n\u2003", 3));
    }

    @Test
    void normalizesLineEndingsAndEdgeWhitespaceWithoutChangingInternalSpacing() throws DBException {
        Assertions.assertEquals("First  line\nSecond\nThird", DDCommonUtils.normalizeDescription(
            "\u00A0\uFEFF First  line\r\nSecond\rThird \u2003", 26));
    }

    @Test
    void rejectsInvisibleTextAndControlCharacters() {
        for (String value : List.of("\u200B", " \u00A0\u200B ")) {
            Assertions.assertEquals(DDCommonUtils.DescriptionValidationReason.INVISIBLE_TEXT,
                Assertions.assertThrows(DDCommonUtils.DescriptionValidationException.class,
                    () -> DDCommonUtils.normalizeDescription(value, 1000)).getReason());
        }
        for (String value : List.of("First\0second", "First\tsecond")) {
            Assertions.assertEquals(DDCommonUtils.DescriptionValidationReason.CONTROL_CHARACTERS,
                Assertions.assertThrows(DDCommonUtils.DescriptionValidationException.class,
                    () -> DDCommonUtils.normalizeDescription(value, 1000)).getReason());
        }
    }

    @Test
    void limitsUnicodeCodePointsAfterNormalization() throws DBException {
        String description = "\uD83D\uDE80".repeat(3);
        Assertions.assertEquals(description, DDCommonUtils.normalizeDescription(" " + description + " ", 3));
        Assertions.assertEquals(DDCommonUtils.DescriptionValidationReason.TOO_LONG,
            Assertions.assertThrows(DDCommonUtils.DescriptionValidationException.class,
                () -> DDCommonUtils.normalizeDescription(description + "x", 3)).getReason());
    }
}
