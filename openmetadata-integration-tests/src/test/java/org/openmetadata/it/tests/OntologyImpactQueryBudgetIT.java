/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.tests.OntologyImpactIT.assertUnchanged;
import static org.openmetadata.it.tests.OntologyImpactIT.createHierarchy;
import static org.openmetadata.it.tests.OntologyImpactIT.createTerm;
import static org.openmetadata.it.tests.OntologyImpactIT.deleteRequest;
import static org.openmetadata.it.tests.OntologyImpactIT.restrictedClient;

import org.jdbi.v3.core.statement.StatementContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.it.tests.OntologyImpactIT.Hierarchy;
import org.openmetadata.it.util.NamespaceCleanup;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.SqlQueryCounter;
import org.openmetadata.it.util.TestLane;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.DeleteOntologyResource;
import org.openmetadata.schema.api.data.OntologyDeleteResult;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.ForbiddenException;
import org.openmetadata.service.Entity;

/**
 * SQL statement budgets of the ontology delete authorization.
 *
 * <p>Runs alone: {@link SqlQueryCounter#forRequests} joins the server's Jdbi SQL logger while it
 * is open and counts the matching statements of every request the server handles, not only this
 * test's. The budgets (every select of a denied delete, glossary subtree reads, containment reads)
 * would move with whatever another class runs at the same time.
 */
@Tag(TestLane.SERIAL)
@ExtendWith(TestNamespaceExtension.class)
public class OntologyImpactQueryBudgetIT {

  @AfterEach
  void cleanup(final TestNamespace namespace) {
    NamespaceCleanup.deleteRoots(namespace.drainTrackedRoots());
  }

  @Test
  void descendantAuthorizationQueriesStayBoundedForWideSubtrees(final TestNamespace namespace) {
    final OpenMetadataClient caller = restrictedClient(namespace, MetadataOperation.DELETE);
    final Hierarchy narrow = createHierarchy(namespace, true);
    final Hierarchy wide = createHierarchy(namespace, true);
    addChildren(namespace, wide, 30);

    final int narrowQueries = deniedCascadeQueries(caller, narrow.parent());
    final int wideQueries = deniedCascadeQueries(caller, wide.parent());

    // Row order can short-circuit the deny before a policy loads the shared glossary's owners.
    assertTrue(
        wideQueries <= narrowQueries + 4,
        "Thirty additional descendants must not add per-term queries: narrow="
            + narrowQueries
            + ", wide="
            + wideQueries);
    assertUnchanged(wide.parent());
    assertUnchanged(wide.child());
    assertUnchanged(wide.protectedTerm());
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void adminCascadeSkipsDescendantAuthorizationReads(
      final boolean hardDelete, final TestNamespace namespace) {
    final Hierarchy hierarchy = createHierarchy(namespace, true);
    addChildren(namespace, hierarchy, 30);
    final OpenMetadataClient admin = SdkClients.adminClient();
    final DeleteOntologyResource request =
        deleteRequest(admin, hierarchy.parent())
            .withCascadeConfirmed(true)
            .withHardDelete(hardDelete);

    try (var subtreeQueries =
            SqlQueryCounter.forRequests(
                Entity.getJdbi(), "select json from glossary_term_entity where fqnhash like");
        var childQueries =
            SqlQueryCounter.forRequests(
                Entity.getJdbi(),
                "select toId, toEntity, json from entity_relationship where fromId =",
                OntologyImpactQueryBudgetIT::isContainmentRead)) {
      final OntologyDeleteResult result =
          admin.ontologyImpacts().deleteGlossaryTerm(hierarchy.parent().getId(), request);

      assertTrue(result.getCascaded());
      assertEquals(hardDelete, result.getHardDeleted());
      assertEquals(
          0, subtreeQueries.count(), "Admins must not discover descendants for policy checks");
      assertEquals(
          1, childQueries.count(), "Only the impact snapshot may look up children individually");
    }
  }

  private static boolean isContainmentRead(final StatementContext context) {
    return context
        .getBinding()
        .findForName("relation", context)
        .map(
            argument ->
                Integer.toString(Relationship.CONTAINS.ordinal()).equals(argument.toString()))
        .orElse(false);
  }

  private static int deniedCascadeQueries(
      final OpenMetadataClient caller, final GlossaryTerm parent) {
    final DeleteOntologyResource request = deleteRequest(caller, parent).withCascadeConfirmed(true);
    assertThrows(
        ForbiddenException.class,
        () -> caller.ontologyImpacts().deleteGlossaryTerm(parent.getId(), request));
    try (var queries =
        SqlQueryCounter.forRequests(
            Entity.getJdbi(), "select", SqlQueryCounter.excludingSubjectCacheReloads())) {
      assertThrows(
          ForbiddenException.class,
          () -> caller.ontologyImpacts().deleteGlossaryTerm(parent.getId(), request));
      return queries.count();
    }
  }

  private static void addChildren(
      final TestNamespace namespace, final Hierarchy hierarchy, final int count) {
    for (int index = 0; index < count; index++) {
      createTerm(
          SdkClients.adminClient(),
          hierarchy.glossary(),
          namespace.prefix("child" + index),
          hierarchy.parent().getFullyQualifiedName());
    }
  }
}
