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
import static org.openmetadata.it.tests.OntologyDraftFixtures.draft;
import static org.openmetadata.it.tests.OntologyDraftFixtures.lease;
import static org.openmetadata.it.tests.OntologyMappingFixtures.ORDER;
import static org.openmetadata.it.tests.OntologyMappingFixtures.admin;
import static org.openmetadata.it.tests.OntologyMappingFixtures.column;
import static org.openmetadata.it.tests.OntologyMappingFixtures.filter;
import static org.openmetadata.it.tests.OntologyMappingFixtures.schema;
import static org.openmetadata.it.tests.OntologyMappingFixtures.table;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.util.RdfAccessFixtures;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.AcquireOntologyEditLock;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyChangeSet;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.OntologyBindingRole;
import org.openmetadata.schema.type.OntologyEditLeaseToken;
import org.openmetadata.schema.type.OntologyRowFilterOperator;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;

/**
 * Every endpoint that acts on one change set asks the draft read right, which is edit on the
 * ontology it targets. An editor of change sets with no right on the ontology is refused before
 * anything is written or answered, and a viewer reads no snapshot of the draft from the history.
 */
@ExtendWith(TestNamespaceExtension.class)
class OntologyChangeSetCommandReadIT extends BaseOntologyApprovalIT {
  private static final String COLUMN = "command_read_column";
  private static final String VALUE = "command_read_value";
  private static final String LEASES = "/v1/ontologyEditLocks";
  private static final int FORBIDDEN = 403;

  private record Scene(
      OntologyChangeSet draft,
      Table table,
      OpenMetadataClient author,
      OpenMetadataClient editor,
      OpenMetadataClient viewer,
      OntologyEditLeaseToken authorLease,
      long startedAt) {
    String path() {
      return CHANGE_SETS + "/" + draft.getId();
    }

    Map<String, Object> asAuthor() {
      return Map.of("lease", authorLease);
    }

    void assertNoSecretIn(final String body) {
      assertFalse(body.contains(table.getId().toString()), body);
      assertFalse(body.contains(COLUMN), body);
      assertFalse(body.contains(VALUE), body);
    }
  }

  @Test
  void aViewerOfChangeSetsReadsNoSnapshotOfTheDraftFromTheHistory(final TestNamespace ns) {
    try (var authors = new RdfAccessFixtures("cmdHist" + ns.shortPrefix());
        var others = new RdfAccessFixtures("cmdHistOther" + ns.shortPrefix())) {
      final Scene scene = scene(ns, authors, others);
      send(scene.author(), HttpMethod.POST, scene.path() + "/undo", scene.asAuthor());
      send(scene.author(), HttpMethod.POST, scene.path() + "/redo", scene.asAuthor());
      final String history =
          CHANGE_SETS + "/history?limit=500&startTs=" + scene.startedAt() + "&endTs=" + later();
      final String id = scene.draft().getId().toString();

      final String viewed = send(scene.viewer(), HttpMethod.GET, history, null);

      assertFalse(viewed.contains(id), viewed);
      scene.assertNoSecretIn(viewed);
      for (final OpenMetadataClient reader : List.of(scene.author(), admin())) {
        final String read = send(reader, HttpMethod.GET, history, null);
        assertTrue(read.contains(id), read);
        assertTrue(read.contains(scene.table().getId().toString()), read);
      }
    }
  }

  @Test
  void anEditorWithoutTheOntologyEditRightIsRefusedEveryCommandAndNothingChanges(
      final TestNamespace ns) {
    try (var authors = new RdfAccessFixtures("cmdEdit" + ns.shortPrefix());
        var others = new RdfAccessFixtures("cmdEditOther" + ns.shortPrefix())) {
      final Scene scene = scene(ns, authors, others);
      final String refusal = refusalOfRead(scene);
      final JsonNode operations = stored(scene).path("operations");
      final Map<String, Object> replacement =
          Map.of("lease", scene.authorLease(), "operations", operations, "undoCursor", 1);
      final Map<String, Object> removal =
          Map.of("lease", scene.authorLease(), "operations", List.of(), "undoCursor", 0);
      final JsonNode before = stored(scene);

      for (final Attempt attempt :
          List.of(
              new Attempt("undo", HttpMethod.POST, scene.path() + "/undo", scene.asAuthor()),
              new Attempt("redo", HttpMethod.POST, scene.path() + "/redo", scene.asAuthor()),
              new Attempt("discard", HttpMethod.POST, scene.path() + "/discard", scene.asAuthor()),
              new Attempt("replace", HttpMethod.PUT, scene.path() + "/operations", replacement),
              new Attempt("replace none", HttpMethod.PUT, scene.path() + "/operations", removal),
              new Attempt(
                  "soft delete", HttpMethod.DELETE, scene.path() + "?hardDelete=false", null),
              new Attempt(
                  "hard delete", HttpMethod.DELETE, scene.path() + "?hardDelete=true", null),
              new Attempt(
                  "restore",
                  HttpMethod.PUT,
                  CHANGE_SETS + "/restore",
                  Map.of("id", scene.draft().getId().toString())))) {
        assertRefusedLikeTheRead(scene, attempt, refusal);
        assertEquals(before, stored(scene), attempt.label());
      }
    }
  }

  @Test
  void anEditorCannotTakeReadOrReleaseTheLeaseOfADraftItMayNotRead(final TestNamespace ns) {
    try (var authors = new RdfAccessFixtures("cmdLease" + ns.shortPrefix());
        var others = new RdfAccessFixtures("cmdLeaseOther" + ns.shortPrefix())) {
      final Scene scene = scene(ns, authors, others);
      final String refusal = refusalOfRead(scene);
      final String lease = LEASES + "/" + Entity.ONTOLOGY_CHANGE_SET + "/" + scene.draft().getId();
      final Object request =
          new AcquireOntologyEditLock()
              .withResourceType(Entity.ONTOLOGY_CHANGE_SET)
              .withResourceId(scene.draft().getId())
              .withSessionId(UUID.randomUUID().toString())
              .withLeaseSeconds(60);
      final String held = send(scene.author(), HttpMethod.GET, lease, null);

      for (final Attempt attempt :
          List.of(
              new Attempt("acquire", HttpMethod.POST, LEASES + "/acquire", request),
              new Attempt("renew", HttpMethod.PUT, LEASES + "/renew", request),
              new Attempt("get", HttpMethod.GET, lease, null),
              new Attempt(
                  "release",
                  HttpMethod.DELETE,
                  lease + "?sessionId=" + scene.authorLease().getSessionId(),
                  null))) {
        assertRefusedLikeTheRead(scene, attempt, refusal);
      }

      assertEquals(held, send(scene.author(), HttpMethod.GET, lease, null));
      assertEquals(
          scene.authorLease().getSessionId(), JsonUtils.readTree(held).path("sessionId").asText());
    }
  }

  @Test
  void theAuthorCanStillRunEveryCommandAndTheDraftAnswersWithItsOperations(final TestNamespace ns) {
    try (var authors = new RdfAccessFixtures("cmdAuthor" + ns.shortPrefix());
        var others = new RdfAccessFixtures("cmdAuthorOther" + ns.shortPrefix())) {
      final Scene scene = scene(ns, authors, others);
      final JsonNode operations = stored(scene).path("operations");

      for (final String command : List.of("/undo", "/redo")) {
        final String answer =
            send(scene.author(), HttpMethod.POST, scene.path() + command, scene.asAuthor());
        assertTrue(answer.contains(scene.table().getId().toString()), command);
      }
      final String replaced =
          send(
              scene.author(),
              HttpMethod.PUT,
              scene.path() + "/operations",
              Map.of("lease", scene.authorLease(), "operations", operations, "undoCursor", 1));
      assertTrue(replaced.contains(scene.table().getId().toString()));
      final String discarded =
          send(scene.author(), HttpMethod.POST, scene.path() + "/discard", scene.asAuthor());
      assertEquals("DISCARDED", JsonUtils.readTree(discarded).path("state").asText());
      assertTrue(discarded.contains(scene.table().getId().toString()));
    }
  }

  @Test
  void theAuthorCanStillReplaceWithNoOperationsAndDeleteAndRestoreTheDraft(final TestNamespace ns) {
    try (var authors = new RdfAccessFixtures("cmdDelete" + ns.shortPrefix());
        var others = new RdfAccessFixtures("cmdDeleteOther" + ns.shortPrefix())) {
      final Scene scene = scene(ns, authors, others);

      send(
          scene.author(),
          HttpMethod.PUT,
          scene.path() + "/operations",
          Map.of("lease", scene.authorLease(), "operations", List.of(), "undoCursor", 0));
      final String afterReplace =
          send(admin(), HttpMethod.GET, scene.path() + "?fields=operations", null);
      assertEquals(0, JsonUtils.readTree(afterReplace).path("operations").size());
      // The binding still shows in the draft's recorded change, as the value the save removed,
      // which
      // is how a replace with no operations can look as if it left the binding in place.
      assertTrue(afterReplace.contains(COLUMN));
      assertEquals(
          "operations",
          JsonUtils.readTree(afterReplace)
              .path("changeDescription")
              .path("fieldsUpdated")
              .get(0)
              .path("name")
              .asText());
      final String softDeleted =
          send(scene.author(), HttpMethod.DELETE, scene.path() + "?hardDelete=false", null);
      assertTrue(JsonUtils.readTree(softDeleted).path("deleted").asBoolean());
      final String restored =
          send(
              scene.author(),
              HttpMethod.PUT,
              CHANGE_SETS + "/restore",
              Map.of("id", scene.draft().getId().toString()));
      assertFalse(JsonUtils.readTree(restored).path("deleted").asBoolean());
      send(scene.author(), HttpMethod.DELETE, scene.path() + "?hardDelete=true", null);
      assertEquals(
          404,
          assertThrows(
                  OpenMetadataException.class,
                  () -> send(admin(), HttpMethod.GET, scene.path(), null))
              .getStatusCode());
    }
  }

  private record Attempt(String label, HttpMethod method, String path, Object body) {}

  private static String refusalOfRead(final Scene scene) {
    final OpenMetadataException read =
        assertThrows(
            OpenMetadataException.class,
            () -> send(scene.editor(), HttpMethod.GET, scene.path(), null));
    assertEquals(FORBIDDEN, read.getStatusCode());
    return read.getMessage();
  }

  /**
   * The editor holds the author's lease token, so a command that skipped the read right would meet
   * a different refusal, and one that skipped the lease check would write.
   */
  private static void assertRefusedLikeTheRead(
      final Scene scene, final Attempt attempt, final String readRefusal) {
    final OpenMetadataException refused =
        assertThrows(
            OpenMetadataException.class,
            () -> send(scene.editor(), attempt.method(), attempt.path(), attempt.body()),
            attempt.label());
    assertEquals(FORBIDDEN, refused.getStatusCode(), attempt.label());
    assertEquals(readRefusal, refused.getMessage(), attempt.label());
    scene.assertNoSecretIn(refused.getMessage());
  }

  /** What an admin reads of the draft, with the version, the deleted flag and the operations. */
  private static JsonNode stored(final Scene scene) {
    return JsonUtils.readTree(
        send(admin(), HttpMethod.GET, scene.path() + "?fields=operations&include=all", null));
  }

  private static Scene scene(
      final TestNamespace ns, final RdfAccessFixtures authors, final RdfAccessFixtures others) {
    final long startedAt = System.currentTimeMillis() - 1000;
    final Ontology ontology = createOntology(ns);
    declareClass(ontology, "Order", ORDER);
    final OpenMetadataClient author =
        callerWithout(authors, MetadataOperation.VIEW_BASIC, Entity.TABLE, null);
    final var edit = others.allowRole(MetadataOperation.EDIT_ALL, Entity.ONTOLOGY_CHANGE_SET);
    final var remove = others.allowRole(MetadataOperation.DELETE, Entity.ONTOLOGY_CHANGE_SET);
    final var viewAll = others.allowRole(MetadataOperation.VIEW_ALL, Entity.ONTOLOGY_CHANGE_SET);
    final var viewBasic =
        others.allowRole(MetadataOperation.VIEW_BASIC, Entity.ONTOLOGY_CHANGE_SET);
    final var noTables = others.denyRole(MetadataOperation.VIEW_BASIC, Entity.TABLE, null);
    final OpenMetadataClient editor =
        OntologyBindingFixtures.client(
            others.userToken("editor", List.of(edit.getId(), remove.getId(), noTables.getId())));
    final OpenMetadataClient viewer =
        OntologyBindingFixtures.client(
            others.userToken(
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
    return new Scene(draft, table, author, editor, viewer, lease(author, draft), startedAt);
  }

  private static long later() {
    return System.currentTimeMillis() + 60_000;
  }

  private static String send(
      final OpenMetadataClient caller,
      final HttpMethod method,
      final String path,
      final Object body) {
    return caller.getHttpClient().executeForString(method, path, body);
  }
}
