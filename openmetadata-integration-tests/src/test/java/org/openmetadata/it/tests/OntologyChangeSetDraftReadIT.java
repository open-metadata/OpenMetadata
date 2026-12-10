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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.tests.OntologyDraftFixtures.CHANGE_SETS;
import static org.openmetadata.it.tests.OntologyDraftFixtures.bindingOf;
import static org.openmetadata.it.tests.OntologyDraftFixtures.binds;
import static org.openmetadata.it.tests.OntologyDraftFixtures.callerWithout;
import static org.openmetadata.it.tests.OntologyDraftFixtures.creates;
import static org.openmetadata.it.tests.OntologyDraftFixtures.draft;
import static org.openmetadata.it.tests.OntologyDraftFixtures.proposedClass;
import static org.openmetadata.it.tests.OntologyDraftFixtures.workingRevision;
import static org.openmetadata.it.tests.OntologyMappingFixtures.CUSTOMER;
import static org.openmetadata.it.tests.OntologyMappingFixtures.ORDER;
import static org.openmetadata.it.tests.OntologyMappingFixtures.admin;
import static org.openmetadata.it.tests.OntologyMappingFixtures.column;
import static org.openmetadata.it.tests.OntologyMappingFixtures.filter;
import static org.openmetadata.it.tests.OntologyMappingFixtures.schema;
import static org.openmetadata.it.tests.OntologyMappingFixtures.table;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.util.RdfAccessFixtures;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateOntologyChangeSet;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyChangeSet;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.OntologyBindingRole;
import org.openmetadata.schema.type.OntologyRowFilterOperator;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;

/**
 * The audit log of a change set holds its operations, so it is read with the right that reads the
 * draft: edit on the ontology the change set targets. View rights on change sets and on the table
 * are not enough, and a deleted change set leaves only the audit-log permission.
 */
@ExtendWith(TestNamespaceExtension.class)
class OntologyChangeSetDraftReadIT extends BaseOntologyApprovalIT {
  private static final String COLUMN = "draft_read_column";
  private static final String VALUE = "draft_read_value";
  private static final String AUDIT = "/v1/audit/logs?limit=50&entityType=ontologyChangeSet";
  private static final int FORBIDDEN = 403;

  private record Scene(
      OntologyChangeSet draft, Table table, OpenMetadataClient author, OpenMetadataClient viewer) {
    String fqn() {
      return draft.getFullyQualifiedName();
    }

    void assertNoSecretIn(final String body) {
      assertFalse(body.contains(table.getId().toString()), body);
      assertFalse(body.contains(COLUMN), body);
      assertFalse(body.contains(VALUE), body);
    }
  }

  @Test
  void aUserWhoMayOnlyViewChangeSetsIsRefusedItsAuditLogAndTheEditorsAndAdminAreNot(
      final TestNamespace ns) {
    try (var fixtures = new RdfAccessFixtures("auditRead" + ns.shortPrefix());
        var viewers = new RdfAccessFixtures("auditReadViewer" + ns.shortPrefix())) {
      final Scene scene = scene(ns, fixtures, viewers);
      awaitCreated(scene);

      final OpenMetadataException refusal =
          assertThrows(OpenMetadataException.class, () -> audit(scene.viewer(), scene.fqn()));

      assertEquals(FORBIDDEN, refusal.getStatusCode());
      scene.assertNoSecretIn(refusal.getMessage());
      assertReadsTheEventsOnly(audit(scene.author(), scene.fqn()), scene);
      assertReadsTheEventsOnly(audit(admin(), scene.fqn()), scene);
    }
  }

  @Test
  void aSoftDeletedChangeSetIsStillCheckedAgainstTheDraftReadRight(final TestNamespace ns) {
    try (var fixtures = new RdfAccessFixtures("auditSoft" + ns.shortPrefix());
        var viewers = new RdfAccessFixtures("auditSoftViewer" + ns.shortPrefix())) {
      final Scene scene = scene(ns, fixtures, viewers);
      awaitCreated(scene);
      delete(scene, false);

      final OpenMetadataException refusal =
          assertThrows(OpenMetadataException.class, () -> audit(scene.viewer(), scene.fqn()));

      assertEquals(FORBIDDEN, refusal.getStatusCode());
      scene.assertNoSecretIn(refusal.getMessage());
      assertReadsTheEventsOnly(audit(scene.author(), scene.fqn()), scene);
      assertReadsTheEventsOnly(audit(admin(), scene.fqn()), scene);
    }
  }

  @Test
  void aHardDeletedChangeSetLeavesOnlyTheAuditLogPermission(final TestNamespace ns) {
    try (var fixtures = new RdfAccessFixtures("auditHard" + ns.shortPrefix());
        var viewers = new RdfAccessFixtures("auditHardViewer" + ns.shortPrefix())) {
      final Scene scene = scene(ns, fixtures, viewers);
      awaitCreated(scene);
      delete(scene, true);

      final OpenMetadataException refusal =
          assertThrows(OpenMetadataException.class, () -> audit(scene.viewer(), scene.fqn()));
      assertEquals(FORBIDDEN, refusal.getStatusCode());
      scene.assertNoSecretIn(refusal.getMessage());
      assertReadsTheEventsOnly(audit(admin(), scene.fqn()), scene);
    }
  }

  @Test
  void theServiceNamePathIsNotAWayRoundTheDraftReadRight(final TestNamespace ns) {
    try (var fixtures = new RdfAccessFixtures("auditService" + ns.shortPrefix());
        var viewers = new RdfAccessFixtures("auditServiceViewer" + ns.shortPrefix())) {
      final Scene scene = scene(ns, fixtures, viewers);
      awaitCreated(scene);

      for (final String serviceName : List.of(scene.fqn(), scene.draft().getName())) {
        final OpenMetadataException refusal =
            assertThrows(
                OpenMetadataException.class,
                () -> get(scene.viewer(), AUDIT + "&serviceName=" + serviceName));
        assertEquals(FORBIDDEN, refusal.getStatusCode(), serviceName);
        scene.assertNoSecretIn(refusal.getMessage());
      }
      assertReadsTheEventsOnly(get(scene.author(), AUDIT + "&serviceName=" + scene.fqn()), scene);
    }
  }

  @Test
  void aNameFreedByAHardDeleteDoesNotOpenTheRowsOfTheDeletedDraft(final TestNamespace ns) {
    try (var fixtures = new RdfAccessFixtures("auditReuse" + ns.shortPrefix());
        var viewers = new RdfAccessFixtures("auditReuseViewer" + ns.shortPrefix());
        var reusers = new RdfAccessFixtures("auditReuseUser" + ns.shortPrefix())) {
      final Scene scene = scene(ns, fixtures, viewers);
      awaitCreated(scene);
      delete(scene, true);
      final var create = reusers.allowRole(MetadataOperation.CREATE, Entity.ONTOLOGY_CHANGE_SET);
      final var noTables = reusers.denyRole(MetadataOperation.VIEW_BASIC, Entity.TABLE, null);
      final OpenMetadataClient reuser =
          OntologyBindingFixtures.client(
              reusers.userToken("reuser", List.of(create.getId(), noTables.getId())));
      final User me = JsonUtils.readValue(get(reuser, "/v1/users/loggedInUser"), User.class);
      final Ontology second =
          admin()
              .ontologies()
              .create(
                  request(ns)
                      .withName(ns.prefix("auditReuseSecond"))
                      .withIri(URI.create("https://example.org/model/" + ns.shortPrefix() + "r"))
                      .withOwners(List.of(me.getEntityReference())));
      ns.trackRoot("ontology", second);

      final OntologyChangeSet reused =
          ns.trackRoot(
              "ontologyChangeSet",
              reuser
                  .ontologyChangeSets()
                  .create(
                      new CreateOntologyChangeSet()
                          .withName(scene.draft().getName())
                          .withDisplayName("Reused name")
                          .withDescription("A draft that takes a name the first one freed")
                          .withOntology(second.getFullyQualifiedName())
                          .withBaseWorkingRevision(workingRevision(second))
                          .withOperations(
                              List.of(creates(proposedClass(second, "Customer", CUSTOMER))))));
      Awaitility.await("the audit events of both drafts")
          .atMost(Duration.ofSeconds(60))
          .until(() -> entityIds(audit(admin(), scene.fqn())).size() == 2);

      assertEquals(Set.of(reused.getId().toString()), entityIds(audit(reuser, scene.fqn())));
      assertEquals(
          Set.of(reused.getId().toString()),
          entityIds(get(reuser, AUDIT + "&serviceName=" + scene.fqn())));
      assertEquals(
          Set.of(scene.draft().getId().toString(), reused.getId().toString()),
          entityIds(audit(admin(), scene.fqn())));
      scene.assertNoSecretIn(audit(reuser, scene.fqn()));
    }
  }

  private static Set<String> entityIds(final String auditBody) {
    return JsonUtils.readTree(auditBody).path("data").findValuesAsText("entityId").stream()
        .collect(Collectors.toSet());
  }

  /** The audit rows are readable, and no row of a change set holds its operations. */
  private static void assertReadsTheEventsOnly(final String body, final Scene scene) {
    assertTrue(body.contains("entityCreated"), body);
    scene.assertNoSecretIn(body);
    assertFalse(body.contains("operations"), body);
  }

  private static Scene scene(
      final TestNamespace ns, final RdfAccessFixtures fixtures, final RdfAccessFixtures viewers) {
    final Ontology ontology = createOntology(ns);
    declareClass(ontology, "Order", ORDER);
    final OpenMetadataClient author =
        callerWithout(fixtures, MetadataOperation.VIEW_BASIC, Entity.TABLE, null);
    final var viewAll = viewers.allowRole(MetadataOperation.VIEW_ALL, Entity.ONTOLOGY_CHANGE_SET);
    final var viewBasic =
        viewers.allowRole(MetadataOperation.VIEW_BASIC, Entity.ONTOLOGY_CHANGE_SET);
    final var noTables = viewers.denyRole(MetadataOperation.VIEW_BASIC, Entity.TABLE, null);
    final OpenMetadataClient viewer =
        OntologyBindingFixtures.client(
            viewers.userToken(
                "viewer", List.of(viewAll.getId(), viewBasic.getId(), noTables.getId())));
    final Table table = table(schema(ns), "hidden", column(COLUMN, ColumnDataType.VARCHAR));
    final OntologyChangeSet draft =
        draft(
            author,
            ns,
            ontology,
            binds(
                bindingOf(ORDER, table)
                    .withRole(OntologyBindingRole.IDENTITY)
                    .withSubjectKey(List.of(List.of(COLUMN)))
                    .withRowFilter(filter(COLUMN, OntologyRowFilterOperator.EQUALS, VALUE))));
    return new Scene(draft, table, author, viewer);
  }

  private static void awaitCreated(final Scene scene) {
    Awaitility.await("the audit event of the draft")
        .atMost(Duration.ofSeconds(60))
        .until(() -> audit(admin(), scene.fqn()).contains("entityCreated"));
  }

  private static void delete(final Scene scene, final boolean hard) {
    admin()
        .getHttpClient()
        .executeForString(
            HttpMethod.DELETE,
            CHANGE_SETS + "/" + scene.draft().getId() + "?hardDelete=" + hard,
            null);
  }

  private static String audit(final OpenMetadataClient caller, final String fqn) {
    return get(caller, AUDIT + "&entityFQN=" + fqn);
  }

  private static String get(final OpenMetadataClient caller, final String path) {
    return caller.getHttpClient().executeForString(HttpMethod.GET, path, null);
  }
}
