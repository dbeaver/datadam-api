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
package com.dbeaver.datadam.dam.remote.api.model;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

class DDRemoteDamCallerTest {
    private static final DDRemoteDamCaller CALLER = new DDRemoteDamCaller(
        UUID.randomUUID(), UUID.randomUUID(), Set.of("project.read"), "socket");

    @Test
    void isAvailableOnlyInsideTheCall() {
        Assertions.assertThrows(IllegalStateException.class, DDRemoteDamCaller::current);

        var seen = new AtomicReference<DDRemoteDamCaller>();
        DDRemoteDamCaller.run(CALLER, () -> seen.set(DDRemoteDamCaller.current()));

        Assertions.assertEquals(CALLER, seen.get());
        Assertions.assertThrows(IllegalStateException.class, DDRemoteDamCaller::current);
    }

    @Test
    void followsTheWorkHandedToAnotherThread() throws Exception {
        var seen = new AtomicReference<DDRemoteDamCaller>();
        var worker = new Thread[1];
        DDRemoteDamCaller.run(CALLER, () -> {
            worker[0] = new Thread(DDRemoteDamCaller.bind(() -> seen.set(DDRemoteDamCaller.current())));
            worker[0].start();
        });
        worker[0].join();

        Assertions.assertEquals(CALLER, seen.get());
    }

    @Test
    void takesTheIdentityFromTheVerifiedSession() {
        var userId = UUID.randomUUID();
        var accountId = UUID.randomUUID();
        var session = new DDRemoteDamSessionInfo(
            "dam", "run", "socket", DDRemoteDamSettings.EMPTY, accountId, userId, Set.of("project.read"));

        Assertions.assertEquals(new DDRemoteDamCaller(accountId, userId, Set.of("project.read"), "socket"),
            DDRemoteDamCaller.of(session));
        Assertions.assertNull(DDRemoteDamCaller.of(
            new DDRemoteDamSessionInfo("dam", "run", "socket", DDRemoteDamSettings.EMPTY, accountId)));
    }
}
