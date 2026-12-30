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
package com.dbeaver.datadam.model.iam.core;

import org.jkiss.code.NotNull;
import org.jkiss.dbeaver.DBException;

import java.util.List;

public final class DDJavaIamEngine<ID> implements DDIamEngine<ID> {
    @NotNull
    private final DDIamPermissionSource<ID> source;

    public DDJavaIamEngine(@NotNull DDIamPermissionSource<ID> source) {
        this.source = source;
    }

    @Override
    @NotNull
    public DDIamEvaluation evaluate(@NotNull ID principalId, @NotNull List<DDIamTarget> targets) throws DBException {
        var evaluator = new DDIamEvaluator(targets);
        if (!targets.isEmpty()) {
            for (var fact : source.find(principalId, targets)) {
                evaluator.apply(fact.locator(), fact.permission());
            }
        }
        return evaluator;
    }
}
