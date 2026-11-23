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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.tests.OntologyDraftFixtures.CHANGE_SETS;
import static org.openmetadata.it.tests.OntologyDraftFixtures.apply;
import static org.openmetadata.it.tests.OntologyDraftFixtures.callerWithout;
import static org.openmetadata.it.tests.OntologyDraftFixtures.creates;
import static org.openmetadata.it.tests.OntologyDraftFixtures.discard;
import static org.openmetadata.it.tests.OntologyDraftFixtures.draft;
import static org.openmetadata.it.tests.OntologyDraftFixtures.evidence;
import static org.openmetadata.it.tests.OntologyDraftFixtures.lease;
import static org.openmetadata.it.tests.OntologyDraftFixtures.path;
import static org.openmetadata.it.tests.OntologyDraftFixtures.proposedClass;
import static org.openmetadata.it.tests.OntologyDraftFixtures.read;
import static org.openmetadata.it.tests.OntologyDraftFixtures.release;
import static org.openmetadata.it.tests.OntologyDraftFixtures.replaceOperations;
import static org.openmetadata.it.tests.OntologyMappingFixtures.CUSTOMER;
import static org.openmetadata.it.tests.OntologyMappingFixtures.ORDER;
import static org.openmetadata.it.tests.OntologyMappingFixtures.admin;
import static org.openmetadata.it.tests.OntologyMappingFixtures.column;
import static org.openmetadata.it.tests.OntologyMappingFixtures.ownedTable;
import static org.openmetadata.it.tests.OntologyMappingFixtures.schema;
import static org.openmetadata.it.tests.OntologyMappingFixtures.table;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.util.List;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.util.RdfAccessFixtures;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.ApplyOntologyChangeSet;
import org.openmetadata.schema.api.data.OntologyChangeSetCommand;
import org.openmetadata.schema.api.data.RestoreEntity;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyChangeSet;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.OntologyChangeEvidence;
import org.openmetadata.schema.type.OntologyChangeEvidenceKind;
import org.openmetadata.schema.type.OntologyChangeOperation;
import org.openmetadata.schema.type.OntologyEditLeaseToken;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.locator.ConnectionType;

/**
 * The evidence of a draft's operations as each caller reads and writes it. Each endpoint that
 * answers with operations leaves out the entries whose table its caller may not view and counts
 * them. A save stores no entry about such a table and keeps the entries its writer was not shown. No
 * stored change event and no recorded change carries an entry, because neither has a single reader.
 */
@ExtendWith(TestNamespaceExtension.class)
class OntologyChangeSetEvidenceIT extends BaseOntologyApprovalIT {
  private static final List<List<String>> ID_COLUMN = List.of(List.of("id"));
  private static final String CREATED = "entityCreated";
  private static final String UPDATED = "entityUpdated";
  private static final String APPLIED = "ontologyChangeSetApplied";

  @Test
  void aReadLeavesOutTheEvidenceOfTablesTheReaderMayNotViewAndCountsIt(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns);
    try (var fixtures = new RdfAccessFixtures("readEvidence" + ns.shortPrefix())) {
      final Scene scene = scene(ns, fixtures);
      final OntologyConcept customer = proposedClass(ontology, "Customer", CUSTOMER);
      final OntologyChangeOperation supported =
          creates(customer).withEvidence(scene.evidenceOfBothTables());
      final OntologyChangeSet draft = draft(admin(), ns, ontology, supported);
      final OntologyEditLeaseToken lease = lease(admin(), draft);
      customer.setDescription("A party that buys");
      replaceOperations(admin(), draft, lease, List.of(supported));
      release(admin(), draft, lease);

      final OntologyChangeOperation seen = read(scene.reader(), draft).getOperations().getFirst();
      final OntologyChangeOperation stored = read(admin(), draft).getOperations().getFirst();

      assertEquals(List.of(scene.aboutTheShownTable()), seen.getEvidence());
      assertEquals(1, seen.getWithheldEvidenceCount());
      assertEquals(scene.evidenceOfBothTables(), stored.getEvidence());
      assertEquals(0, stored.getWithheldEvidenceCount());
      final String versions = path(draft) + "/versions";
      scene.assertReaderView("get", get(scene.reader(), path(draft)));
      scene.assertReaderView(
          "list", get(scene.reader(), CHANGE_SETS + "?ontologyId=" + ontology.getId()));
      scene.assertReaderView("versions", get(scene.reader(), versions));
      scene.assertReaderView("version", get(scene.reader(), versions + "/0.1"));
      assertTrue(get(admin(), versions).contains(scene.hidden().getId().toString()));
      assertEquals(
          2, admin().ontologyChangeSets().getVersionList(draft.getId()).getVersions().size());
    }
  }

  @Test
  void aWriteAnswersItsCallerWithTheSameViewAndKeepsTheEntriesTheCallerWasNotShown(
      final TestNamespace ns) {
    final Ontology ontology = createOntology(ns);
    try (var fixtures = new RdfAccessFixtures("writeEvidence" + ns.shortPrefix())) {
      final Scene scene = scene(ns, fixtures);
      final OpenMetadataClient reader = scene.reader();
      final OntologyChangeEvidence added =
          evidence(scene.shown(), OntologyChangeEvidenceKind.LINEAGE);
      final OntologyChangeSet draft =
          draft(
              admin(),
              ns,
              ontology,
              creates(proposedClass(ontology, "Customer", CUSTOMER))
                  .withEvidence(scene.evidenceOfBothTables()));
      final OntologyChangeOperation seen = read(reader, draft).getOperations().getFirst();
      final OntologyEditLeaseToken lease = lease(reader, draft);
      final OntologyChangeSetCommand command = new OntologyChangeSetCommand().withLease(lease);

      final OntologyChangeOperation saved =
          replaceOperations(
                  reader,
                  draft,
                  lease,
                  List.of(seen.withEvidence(List.of(scene.aboutTheShownTable(), added))))
              .getOperations()
              .getFirst();

      assertEquals(List.of(scene.aboutTheShownTable(), added), saved.getEvidence());
      assertEquals(1, saved.getWithheldEvidenceCount());
      assertEquals(
          List.of(scene.aboutTheShownTable(), scene.aboutTheHiddenTable(), added),
          read(admin(), draft).getOperations().getFirst().getEvidence());
      scene.assertReaderView("undo", post(reader, path(draft) + "/undo", command));
      scene.assertReaderView("redo", post(reader, path(draft) + "/redo", command));
      scene.assertReaderView("submit", post(reader, path(draft) + "/submit", command));
      scene.assertReaderView(
          "apply",
          post(reader, path(draft) + "/apply", new ApplyOntologyChangeSet().withLease(lease)));
      scene.assertReaderView(
          "delete", reader.getHttpClient().executeForString(HttpMethod.DELETE, path(draft), null));
      scene.assertReaderView(
          "restore",
          reader
              .getHttpClient()
              .executeForString(
                  HttpMethod.PUT,
                  CHANGE_SETS + "/restore",
                  new RestoreEntity().withId(draft.getId())));

      final OntologyChangeSet discarded =
          discard(
              reader,
              draft(
                  admin(),
                  ns,
                  ontology,
                  creates(proposedClass(ontology, "Order", ORDER))
                      .withEvidence(scene.evidenceOfBothTables())));
      assertEquals(
          List.of(scene.aboutTheShownTable()), discarded.getOperations().getFirst().getEvidence());
      assertEquals(1, discarded.getOperations().getFirst().getWithheldEvidenceCount());
    }
  }

  @Test
  void aSaveStoresNoEvidenceAboutATableItsWriterMayNotView(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns);
    try (var fixtures = new RdfAccessFixtures("saveEvidence" + ns.shortPrefix())) {
      final Scene scene = scene(ns, fixtures);
      final OpenMetadataClient writer = scene.reader();
      final OntologyChangeOperation supported =
          creates(proposedClass(ontology, "Customer", CUSTOMER))
              .withEvidence(scene.evidenceOfBothTables());

      final OntologyChangeSet created = draft(writer, ns, ontology, supported);

      final OntologyChangeOperation answered = created.getOperations().getFirst();
      assertEquals(List.of(scene.aboutTheShownTable()), answered.getEvidence());
      assertEquals(0, answered.getWithheldEvidenceCount());
      assertEquals(
          List.of(scene.aboutTheShownTable()),
          read(admin(), created).getOperations().getFirst().getEvidence());

      final OntologyEditLeaseToken byAdmin = lease(admin(), created);
      replaceOperations(admin(), created, byAdmin, List.of(supported));
      release(admin(), created, byAdmin);
      final OntologyChangeOperation reread = read(writer, created).getOperations().getFirst();
      assertEquals(1, reread.getWithheldEvidenceCount());
      final OntologyChangeOperation guessed =
          replaceOperations(
                  writer,
                  created,
                  lease(writer, created),
                  List.of(
                      reread.withEvidence(
                          List.of(
                              scene.aboutTheShownTable(),
                              scene.aboutTheHiddenTable(),
                              evidence(scene.hidden(), OntologyChangeEvidenceKind.LINEAGE)))))
              .getOperations()
              .getFirst();

      assertEquals(List.of(scene.aboutTheShownTable()), guessed.getEvidence());
      assertEquals(1, guessed.getWithheldEvidenceCount());
      assertEquals(
          scene.evidenceOfBothTables(),
          read(admin(), created).getOperations().getFirst().getEvidence());
    }
  }

  @Test
  void anEditOfEvidenceAloneIsStoredWithoutANewVersion(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns);
    final Table customers = table(schema(ns), "customers", column("id", ColumnDataType.BIGINT));
    final OntologyChangeOperation supported =
        creates(proposedClass(ontology, "Customer", CUSTOMER))
            .withEvidence(List.of(evidence(customers, OntologyChangeEvidenceKind.NAME)));
    final OntologyChangeSet draft = draft(admin(), ns, ontology, supported);
    final List<OntologyChangeEvidence> profiled =
        List.of(evidence(customers, OntologyChangeEvidenceKind.PROFILE).withColumns(ID_COLUMN));

    final OntologyChangeSet edited =
        replaceOperations(
            admin(), draft, lease(admin(), draft), List.of(supported.withEvidence(profiled)));

    final OntologyChangeSet stored = read(admin(), draft);
    assertEquals(profiled, edited.getOperations().getFirst().getEvidence());
    assertEquals(profiled, stored.getOperations().getFirst().getEvidence());
    assertEquals(draft.getVersion(), stored.getVersion());
    assertEquals(
        1, admin().ontologyChangeSets().getVersionList(draft.getId()).getVersions().size());
  }

  @Test
  void noRecordedChangeAndNoStoredChangeEventCarriesTheEvidenceOfADraft(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns);
    final Table customers = table(schema(ns), "customers", column("id", ColumnDataType.BIGINT));
    final OntologyConcept customer = proposedClass(ontology, "Customer", CUSTOMER);
    final List<OntologyChangeEvidence> named =
        List.of(evidence(customers, OntologyChangeEvidenceKind.NAME));
    final OntologyChangeOperation supported = creates(customer).withEvidence(named);
    final OntologyChangeSet draft = draft(admin(), ns, ontology, supported);
    final OntologyEditLeaseToken lease = lease(admin(), draft);
    customer.setDescription("A party that buys");

    final OntologyChangeSet changed = replaceOperations(admin(), draft, lease, List.of(supported));
    final OntologyChangeSet applied = apply(admin(), draft, lease);

    final String recorded = JsonUtils.pojoToJson(changed.getChangeDescription());
    assertTrue(changed.getVersion() > draft.getVersion());
    assertTrue(recorded.contains(supported.getId().toString()), recorded);
    assertFalse(recorded.contains(customers.getId().toString()), recorded);
    final List<String> events = storedEvents(draft, CREATED, UPDATED, APPLIED);
    for (final String event : events) {
      assertFalse(event.contains(customers.getId().toString()), event);
      for (final JsonNode operation : storedOperations(event)) {
        assertFalse(operation.has("evidence"), event);
        assertFalse(operation.has("withheldEvidenceCount"), event);
      }
    }
    for (final String type : List.of(CREATED, APPLIED)) {
      final JsonNode operations = storedOperations(ofType(events, type).getFirst());
      assertEquals(supported.getId().toString(), operations.path(0).path("id").asText(), type);
    }
    assertEquals(named, applied.getOperations().getFirst().getEvidence());
    assertEquals(named, read(admin(), draft).getOperations().getFirst().getEvidence());
  }

  /** A reader who may view the tables they own and no other, with one table of each kind. */
  private record Scene(OpenMetadataClient reader, Table shown, Table hidden) {
    private OntologyChangeEvidence aboutTheShownTable() {
      return evidence(shown, OntologyChangeEvidenceKind.NAME);
    }

    private OntologyChangeEvidence aboutTheHiddenTable() {
      return evidence(hidden, OntologyChangeEvidenceKind.PROFILE).withColumns(ID_COLUMN);
    }

    private List<OntologyChangeEvidence> evidenceOfBothTables() {
      return List.of(aboutTheShownTable(), aboutTheHiddenTable());
    }

    /** What the reader is sent: the evidence about the table it may view, and no other table. */
    private void assertReaderView(final String endpoint, final String body) {
      assertTrue(body.contains(shown.getId().toString()), endpoint);
      assertFalse(body.contains(hidden.getId().toString()), endpoint);
    }
  }

  private static Scene scene(final TestNamespace ns, final RdfAccessFixtures fixtures) {
    final DatabaseSchema schema = schema(ns);
    final OpenMetadataClient reader =
        callerWithout(fixtures, MetadataOperation.VIEW_BASIC, Entity.TABLE, "!isOwner()");
    final Table shown =
        ownedTable(
            schema,
            "customers",
            OntologyBindingFixtures.readerReference(reader),
            column("id", ColumnDataType.BIGINT));
    final Table hidden = table(schema, "payments", column("id", ColumnDataType.BIGINT));
    return new Scene(reader, shown, hidden);
  }

  private static String get(final OpenMetadataClient caller, final String path) {
    return caller.getHttpClient().executeForString(HttpMethod.GET, path, null);
  }

  private static String post(
      final OpenMetadataClient caller, final String path, final Object body) {
    return caller.getHttpClient().executeForString(HttpMethod.POST, path, body);
  }

  /**
   * The change events stored for a draft, once one of each of these types is stored. The event of a
   * request is written after its response is sent.
   */
  private static List<String> storedEvents(final OntologyChangeSet draft, final String... types) {
    return Awaitility.await("the change events of the draft")
        .atMost(Duration.ofSeconds(30))
        .pollInterval(Duration.ofMillis(250))
        .until(
            () -> eventsOf(draft),
            events -> List.of(types).stream().noneMatch(type -> ofType(events, type).isEmpty()));
  }

  private static List<String> eventsOf(final OntologyChangeSet draft) {
    final String sql =
        TestSuiteBootstrap.getConnectionType() == ConnectionType.MYSQL
            ? "SELECT CAST(json AS CHAR) FROM change_event WHERE json ->> '$.entityId' = :id"
            : "SELECT json::text FROM change_event WHERE json ->> 'entityId' = :id";
    return Entity.getJdbi()
        .withHandle(
            handle ->
                handle
                    .createQuery(sql)
                    .bind("id", draft.getId().toString())
                    .mapTo(String.class)
                    .list());
  }

  private static List<String> ofType(final List<String> events, final String type) {
    return events.stream()
        .filter(event -> type.equals(JsonUtils.readTree(event).path("eventType").asText()))
        .toList();
  }

  /** The operations of the change set an event stores. An event holds its entity as JSON text. */
  private static JsonNode storedOperations(final String event) {
    final JsonNode entity = JsonUtils.readTree(event).path("entity");
    return (entity.isTextual() ? JsonUtils.readTree(entity.asText()) : entity).path("operations");
  }
}
