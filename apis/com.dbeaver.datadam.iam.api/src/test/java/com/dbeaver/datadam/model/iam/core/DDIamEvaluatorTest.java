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

import org.assertj.core.api.Assertions;
import org.jkiss.dbeaver.DBException;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

class DDIamEvaluatorTest {
    @Test
    void distinguishesLiteralIdentifiersFromAssignmentPatterns() {
        var root = DDIamLocator.root("library", "a:b");
        var folder = root.child("folder", "*/%");
        var document = folder.child("document", "42");
        var sibling = root.child("folder", "other");

        Assertions.assertThat(document.path()).isEqualTo("library/a%3Ab:folder/%2A%2F%25:document/42");
        Assertions.assertThat(document.rootId("library")).isEqualTo("a:b");
        Assertions.assertThat(document.childId(root, "folder")).isEqualTo("*/%");
        Assertions.assertThat(document.childId(root, "document")).isNull();
        Assertions.assertThat(folder.contains(document)).isTrue();
        Assertions.assertThat(folder.contains(root.child("folder", "*/%2"))).isFalse();
        Assertions.assertThat(folder.matcher().test(sibling)).isFalse();
        var pattern = new DDIamLocator("library/a%3Ab:folder/*");
        Assertions.assertThat(pattern.childId(root, "folder")).isNull();
        Assertions.assertThat(pattern.matcher().test(sibling)).isTrue();
    }

    @Test
    void evaluatesEachActionAndLocatorIndependently() {
        var library = DDIamLocator.root("library", "1");
        var document = library.child("folder", "drafts").child("document", "42");
        var targets = List.of(new DDIamTarget("read", document), new DDIamTarget("edit", document));
        var evaluator = new DDIamEvaluator(targets);
        evaluator.apply(library, DDIamPermission.allow("read"));
        evaluator.apply(new DDIamLocator("library/1:*:document/42"), DDIamPermission.deny("edit"));
        evaluator.apply(new DDIamLocator("library/1:folder/*"), DDIamPermission.allow("edit"));

        Assertions.assertThat(evaluator.hasAccessToAll()).isFalse();
        Assertions.assertThat(evaluator.allowedLocators("read")).containsExactly(document);
        Assertions.assertThat(evaluator.allowedLocators("edit")).isEmpty();
    }

    @Test
    void keepsIndependentRootsAndRequiresExplicitGrants() {
        var library = DDIamLocator.root("library", "1");
        var publish = new DDIamTarget("document:publish", library.child("document", "42"));
        var review = new DDIamTarget("review", new DDIamLocator("editorial"));
        var evaluator = new DDIamEvaluator(List.of(publish, review));
        evaluator.apply(library, DDIamPermission.allow("document:publish"));
        evaluator.apply(library, DDIamPermission.allow("review"));

        Assertions.assertThat(evaluator.hasAccessToAll()).isFalse();
        evaluator.apply(review.locator(), DDIamPermission.allow("review"));
        Assertions.assertThat(evaluator.hasAccessToAll()).isTrue();
        Assertions.assertThat(new DDIamEvaluator(List.of(publish, review)).hasAccessToAll()).isFalse();
    }

    @Test
    void keepsOnlyExactRequestedPairsFromPrecomputedDecisions() {
        var library = DDIamLocator.root("library", "1");
        var document = library.child("document", "42");
        var readLibrary = new DDIamTarget("read", library);
        var readDocument = new DDIamTarget("read", document);
        var editDocument = new DDIamTarget("edit", document);
        var result = DDIamEvaluator.fromAllowedTargets(
            List.of(readLibrary, readDocument, editDocument, readLibrary),
            Set.of(readLibrary, editDocument, new DDIamTarget("edit", library))
        );

        Assertions.assertThat(result.allowedTargets()).containsExactlyInAnyOrder(readLibrary, editDocument);
        Assertions.assertThatThrownBy(() -> result.allowedTargets().clear()).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void readsOncePerBatchAndKeepsResultsIndependent() throws DBException {
        String principalId = "editor:alice";
        var publicDoc = new DDIamTarget("read", new DDIamLocator("library/1:public"));
        var privateDoc = new DDIamTarget("read", new DDIamLocator("library/1:private"));
        var targets = List.of(publicDoc, privateDoc, publicDoc);
        var reads = new ArrayList<List<DDIamTarget>>();
        var engine = new DDJavaIamEngine<String>((id, requested) -> {
            Assertions.assertThat(id).isEqualTo(principalId);
            reads.add(requested);
            return reads.size() == 1 ? List.of(
                new DDIamAssignedPermission(DDIamLocator.root("library", "1"), DDIamPermission.allow("read")),
                new DDIamAssignedPermission(privateDoc.locator(), DDIamPermission.deny("read"))
            ) : List.of();
        });

        var first = engine.evaluate(principalId, targets);
        Assertions.assertThat(first.hasAccessToAll()).isFalse();
        Assertions.assertThat(first.allowedTargets()).containsExactly(publicDoc);
        Assertions.assertThat(first.allowedActions()).containsExactly("read");
        Assertions.assertThatThrownBy(() -> first.allowedLocators("read").clear()).isInstanceOf(UnsupportedOperationException.class);
        Assertions.assertThat(engine.evaluate(principalId, List.of()).hasAccessToAll()).isFalse();
        Assertions.assertThat(engine.evaluate(principalId, targets).allowedActions()).isEmpty();
        Assertions.assertThat(first.allowedLocators("read")).containsExactly(publicDoc.locator());
        Assertions.assertThat(reads).containsExactly(targets, targets);
    }
}
