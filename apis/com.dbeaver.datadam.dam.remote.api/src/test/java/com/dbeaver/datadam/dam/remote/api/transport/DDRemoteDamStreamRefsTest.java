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
package com.dbeaver.datadam.dam.remote.api.transport;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

class DDRemoteDamStreamRefsTest {
    private static final UUID FIRST = UUID.randomUUID();
    private static final UUID SECOND = UUID.randomUUID();
    private static final UUID THIRD = UUID.randomUUID();

    @Test
    void parsesOnlyMarkedReferences() {
        Assertions.assertEquals(FIRST, DDRemoteDamStreamRefs.parse(ref(FIRST)));
        Assertions.assertNull(DDRemoteDamStreamRefs.parse(FIRST.toString()));
        Assertions.assertNull(DDRemoteDamStreamRefs.parse(Map.of("$stream", "not-a-uuid")));
        Assertions.assertNull(DDRemoteDamStreamRefs.parse(Map.of("$stream", FIRST.toString(), "other", 1)));
    }

    @Test
    void findsReferencesInAStableOrderWhateverTheMapOrder() {
        var payload = Map.of("b", List.of(ref(SECOND), ref(THIRD)), "a", ref(FIRST), "text", "value");

        Assertions.assertEquals(List.of(FIRST, SECOND, THIRD), DDRemoteDamStreamRefs.find(payload));
    }

    @Test
    void replacesReferencesWithoutTouchingTheRest() {
        var payload = Map.of("file", ref(FIRST), "name", "report", "list", List.of(ref(SECOND), 7));

        var replaced = DDRemoteDamStreamRefs.replace(payload, id -> THIRD);

        Assertions.assertEquals(Map.of("file", ref(THIRD), "name", "report", "list", List.of(ref(THIRD), 7)), replaced);
    }

    private static Map<String, String> ref(UUID id) {
        return Map.of("$stream", id.toString());
    }
}
