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

import com.dbeaver.datadam.model.iam.core.DDIamPermission.Effect;
import org.jkiss.code.NotNull;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Stream;

public final class DDIamEvaluator implements DDIamEvaluation {
    @NotNull
    private final DDIamTarget[] targets;
    @NotNull
    private final Effect[] effects;

    DDIamEvaluator(@NotNull List<DDIamTarget> targets) {
        this.targets = targets.toArray(DDIamTarget[]::new);
        this.effects = new Effect[this.targets.length];
    }

    @NotNull
    public static DDIamEvaluation fromAllowedTargets(@NotNull List<DDIamTarget> targets, @NotNull Set<DDIamTarget> allowed) {
        var evaluator = new DDIamEvaluator(targets);
        for (int i = 0; i < evaluator.targets.length; i++) {
            evaluator.effects[i] = allowed.contains(evaluator.targets[i]) ? Effect.ALLOW : Effect.DENY;
        }
        return evaluator;
    }

    void apply(@NotNull DDIamLocator locator, @NotNull DDIamPermission permission) {
        var matchesLocator = locator.matcher();
        for (int i = 0; i < targets.length; i++) {
            var target = targets[i];
            if (permission.action().equals(target.action()) && matchesLocator.test(target.locator())) {
                effects[i] = Effect.combine(effects[i], permission.effect());
            }
        }
    }

    @Override
    public boolean hasAccessToAll() {
        for (var effect : effects) {
            if (effect != Effect.ALLOW) {
                return false;
            }
        }
        return effects.length > 0;
    }

    @Override
    @NotNull
    public Set<DDIamTarget> allowedTargets() {
        var allowed = new HashSet<DDIamTarget>();
        for (int i = 0; i < targets.length; i++) {
            if (effects[i] == Effect.ALLOW) {
                allowed.add(targets[i]);
            }
        }
        return Collections.unmodifiableSet(allowed);
    }

    @Override
    @NotNull
    public Set<DDIamLocator> allowedLocators(@NotNull String action) {
        var locators = new HashSet<DDIamLocator>();
        for (int i = 0; i < targets.length; i++) {
            var target = targets[i];
            if (effects[i] == Effect.ALLOW && action.equals(target.action())) {
                locators.add(target.locator());
            }
        }
        return Collections.unmodifiableSet(locators);
    }

    @Override
    @NotNull
    public Set<String> allowedActions() {
        var actions = new HashSet<String>();
        for (int i = 0; i < targets.length; i++) {
            if (effects[i] == Effect.ALLOW) {
                actions.add(targets[i].action());
            }
        }
        return Collections.unmodifiableSet(actions);
    }

    @NotNull
    public static Map<DDIamTarget, List<DDIamTarget>> findBlockingDenials(
        @NotNull Stream<DDIamTarget> grants,
        @NotNull Stream<DDIamTarget> denials
    ) {
        record Denial(@NotNull DDIamTarget target, @NotNull Predicate<DDIamLocator> matchesLocator) {
            boolean blocks(@NotNull DDIamTarget grant) {
                return target.action().equals(grant.action()) && matchesLocator.test(grant.locator());
            }
        }

        var blockers = denials
            .map(denial -> new Denial(denial, denial.locator().matcher()))
            .toList();
        var result = new LinkedHashMap<DDIamTarget, List<DDIamTarget>>();
        grants.forEachOrdered(grant -> {
            for (var denial : blockers) {
                if (denial.blocks(grant)) {
                    result.computeIfAbsent(grant, key -> new ArrayList<>()).add(denial.target());
                }
            }
        });
        return result;
    }
}
