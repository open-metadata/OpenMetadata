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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.tests.OntologyDraftFixtures.callerWithout;
import static org.openmetadata.it.tests.OntologyDraftFixtures.creates;
import static org.openmetadata.it.tests.OntologyDraftFixtures.draft;
import static org.openmetadata.it.tests.OntologyDraftFixtures.evidence;
import static org.openmetadata.it.tests.OntologyDraftFixtures.lease;
import static org.openmetadata.it.tests.OntologyDraftFixtures.proposedClass;
import static org.openmetadata.it.tests.OntologyDraftFixtures.read;
import static org.openmetadata.it.tests.OntologyDraftFixtures.release;
import static org.openmetadata.it.tests.OntologyDraftFixtures.replaceOperations;
import static org.openmetadata.it.tests.OntologyMappingFixtures.CUSTOMER;
import static org.openmetadata.it.tests.OntologyMappingFixtures.admin;
import static org.openmetadata.it.tests.OntologyMappingFixtures.column;
import static org.openmetadata.it.tests.OntologyMappingFixtures.ownedTable;
import static org.openmetadata.it.tests.OntologyMappingFixtures.schema;
import static org.openmetadata.it.tests.OntologyMappingFixtures.table;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.util.RdfAccessFixtures;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyChangeSet;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.OntologyChangeEvidence;
import org.openmetadata.schema.type.OntologyChangeEvidenceKind;
import org.openmetadata.schema.type.OntologyChangeOperation;
import org.openmetadata.schema.type.OntologyEditLeaseToken;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.service.Entity;

/**
 * A save stores the evidence its writer read, so a writer whose sight of a table changed after the
 * read must read again. The client sends back the number of entries its read withheld, and a save is
 * a 412 when the stored operation withholds a different number from that writer now.
 */
@ExtendWith(TestNamespaceExtension.class)
class OntologyChangeSetSaveSightIT extends BaseOntologyApprovalIT {
  private static final int PRECONDITION_FAILED = 412;
  private static final List<List<String>> ID_COLUMN = List.of(List.of("id"));

  @Test
  void aTableDeletedAtTheReadAndRestoredBeforeTheSaveRefusesTheSaveAndKeepsItsEvidence(
      final TestNamespace ns) {
    final Ontology ontology = createOntology(ns);
    final Table table = table(schema(ns), "payments", column("id", ColumnDataType.BIGINT));
    final OntologyChangeOperation operation =
        creates(proposedClass(ontology, "Customer", CUSTOMER)).withEvidence(List.of(about(table)));
    final OntologyChangeSet draft = draft(admin(), ns, ontology, operation);
    admin().tables().delete(table.getId());
    final OntologyChangeOperation seen = read(admin(), draft).getOperations().getFirst();
    assertEquals(1, seen.getWithheldEvidenceCount());
    admin().tables().restore(table.getId().toString());

    final OpenMetadataException refusal = saveRefused(admin(), draft, seen);

    assertEquals(PRECONDITION_FAILED, refusal.getStatusCode());
    assertTrue(refusal.getMessage().contains("operation '" + operation.getId() + "'"));
    assertTrue(refusal.getMessage().contains("Read the change set again"));
    assertEquals(
        List.of(about(table)), read(admin(), draft).getOperations().getFirst().getEvidence());
    final OntologyChangeOperation again = read(admin(), draft).getOperations().getFirst();
    assertEquals(0, again.getWithheldEvidenceCount());
    assertEquals(List.of(about(table)), save(admin(), draft, again).getEvidence());
  }

  @Test
  void aPolicyThatHidesATableAfterTheReadRefusesTheSave(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns);
    try (var fixtures = new RdfAccessFixtures("sightPolicy" + ns.shortPrefix())) {
      final DatabaseSchema schema = schema(ns);
      final var everything = fixtures.allowRole(MetadataOperation.ALL, "All");
      final var deny =
          fixtures.denyRole(
              MetadataOperation.VIEW_BASIC, Entity.TABLE, "matchAnyTag('PII.Sensitive')");
      final OpenMetadataClient writer =
          OntologyBindingFixtures.client(
              fixtures.userToken("writer", List.of(everything.getId(), deny.getId())));
      final Table first = table(schema, "first", column("id", ColumnDataType.BIGINT));
      final Table second = table(schema, "second", column("id", ColumnDataType.BIGINT));
      final OntologyChangeSet draft =
          draft(
              writer,
              ns,
              ontology,
              creates(proposedClass(ontology, "Customer", CUSTOMER))
                  .withEvidence(List.of(about(first), about(second))));
      final OntologyChangeOperation seen = read(writer, draft).getOperations().getFirst();
      assertEquals(0, seen.getWithheldEvidenceCount());
      sensitive(second);
      Awaitility.await("the policy hides the table from the writer")
          .atMost(Duration.ofSeconds(30))
          .until(() -> hidesFrom(writer, second));

      final OpenMetadataException refusal = saveRefused(writer, draft, seen);

      assertEquals(PRECONDITION_FAILED, refusal.getStatusCode());
      assertEquals(
          List.of(about(first), about(second)),
          read(admin(), draft).getOperations().getFirst().getEvidence());
    }
  }

  @Test
  void aSaveThatSendsBackTheCountItsReadWithheldIsAcceptedAndKeepsTheWithheldEntry(
      final TestNamespace ns) {
    final Ontology ontology = createOntology(ns);
    try (var fixtures = new RdfAccessFixtures("sightEqual" + ns.shortPrefix())) {
      final Scene scene = scene(ns, fixtures);
      final OntologyChangeSet draft = bothTablesDraft(ns, ontology, scene);
      final OntologyChangeOperation seen = read(scene.reader(), draft).getOperations().getFirst();
      assertEquals(1, seen.getWithheldEvidenceCount());

      final OntologyChangeOperation saved = save(scene.reader(), draft, seen);

      assertEquals(1, saved.getWithheldEvidenceCount());
      assertEquals(
          List.of(about(scene.shown()), about(scene.hidden())),
          read(admin(), draft).getOperations().getFirst().getEvidence());
    }
  }

  @Test
  void aSaveThatSendsALargerOrASmallerCountThanTheOperationWithholdsIsRefused(
      final TestNamespace ns) {
    final Ontology ontology = createOntology(ns);
    try (var fixtures = new RdfAccessFixtures("sightCount" + ns.shortPrefix())) {
      final Scene scene = scene(ns, fixtures);
      final OntologyChangeSet draft = bothTablesDraft(ns, ontology, scene);
      final OntologyChangeOperation seen = read(scene.reader(), draft).getOperations().getFirst();

      assertEquals(
          PRECONDITION_FAILED,
          saveRefused(scene.reader(), draft, seen.withWithheldEvidenceCount(2)).getStatusCode());
      assertEquals(
          PRECONDITION_FAILED,
          saveRefused(scene.reader(), draft, seen.withWithheldEvidenceCount(0)).getStatusCode());
      assertEquals(
          List.of(about(scene.shown()), about(scene.hidden())),
          read(admin(), draft).getOperations().getFirst().getEvidence());
    }
  }

  @Test
  void aCountSentWhenNothingIsWithheldIsAcceptedAtZeroAndRefusedAboveIt(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns);
    final Table table = table(schema(ns), "payments", column("id", ColumnDataType.BIGINT));
    final OntologyChangeSet draft =
        draft(
            admin(),
            ns,
            ontology,
            creates(proposedClass(ontology, "Customer", CUSTOMER))
                .withEvidence(List.of(about(table))));
    final OntologyChangeOperation seen = read(admin(), draft).getOperations().getFirst();
    assertEquals(0, seen.getWithheldEvidenceCount());

    assertEquals(
        PRECONDITION_FAILED,
        saveRefused(admin(), draft, seen.withWithheldEvidenceCount(3)).getStatusCode());
    assertEquals(
        List.of(about(table)),
        save(admin(), draft, seen.withWithheldEvidenceCount(0)).getEvidence());
  }

  @Test
  void aSaveThatSendsNoCountIsNotChecked(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns);
    try (var fixtures = new RdfAccessFixtures("sightNone" + ns.shortPrefix())) {
      final Scene scene = scene(ns, fixtures);
      final OntologyChangeSet draft = bothTablesDraft(ns, ontology, scene);
      final OntologyChangeOperation seen = read(scene.reader(), draft).getOperations().getFirst();

      final OntologyChangeOperation saved =
          save(scene.reader(), draft, seen.withWithheldEvidenceCount(null));

      assertEquals(1, saved.getWithheldEvidenceCount());
      assertEquals(
          List.of(about(scene.shown()), about(scene.hidden())),
          read(admin(), draft).getOperations().getFirst().getEvidence());
    }
  }

  @Test
  void aCountOnAnOperationTheDraftDoesNotStoreYetIsNotChecked(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns);
    final OntologyChangeSet draft =
        draft(admin(), ns, ontology, creates(proposedClass(ontology, "Customer", CUSTOMER)));
    final OntologyChangeOperation added =
        creates(proposedClass(ontology, "Order", OntologyMappingFixtures.ORDER))
            .withWithheldEvidenceCount(4);
    final List<OntologyChangeOperation> operations =
        new ArrayList<>(read(admin(), draft).getOperations());
    operations.add(added);
    final OntologyEditLeaseToken lease = lease(admin(), draft);

    final OntologyChangeSet saved = replaceOperations(admin(), draft, lease, operations);
    release(admin(), draft, lease);

    assertEquals(2, saved.getOperations().size());
    assertNull(read(admin(), draft).getOperations().getLast().getEvidence());
  }

  private static OntologyChangeOperation save(
      final OpenMetadataClient writer,
      final OntologyChangeSet draft,
      final OntologyChangeOperation operation) {
    final OntologyEditLeaseToken lease = lease(writer, draft);
    try {
      return replaceOperations(writer, draft, lease, List.of(operation)).getOperations().getFirst();
    } finally {
      release(writer, draft, lease);
    }
  }

  private static OpenMetadataException saveRefused(
      final OpenMetadataClient writer,
      final OntologyChangeSet draft,
      final OntologyChangeOperation operation) {
    return assertThrows(OpenMetadataException.class, () -> save(writer, draft, operation));
  }

  private static OntologyChangeEvidence about(final Table table) {
    return evidence(table, OntologyChangeEvidenceKind.NAME).withColumns(ID_COLUMN);
  }

  private static void sensitive(final Table table) {
    final Table stored = admin().tables().get(table.getId().toString(), "tags");
    stored.setTags(
        new ArrayList<>(
            List.of(
                new TagLabel()
                    .withTagFQN("PII.Sensitive")
                    .withSource(TagLabel.TagSource.CLASSIFICATION)
                    .withLabelType(TagLabel.LabelType.MANUAL)
                    .withState(TagLabel.State.CONFIRMED))));
    admin().tables().update(table.getId(), stored);
  }

  private static boolean hidesFrom(final OpenMetadataClient caller, final Table table) {
    try {
      caller.tables().get(table.getId().toString());
      return false;
    } catch (OpenMetadataException refused) {
      return true;
    }
  }

  private static OntologyChangeSet bothTablesDraft(
      final TestNamespace ns, final Ontology ontology, final Scene scene) {
    return draft(
        admin(),
        ns,
        ontology,
        creates(proposedClass(ontology, "Customer", CUSTOMER))
            .withEvidence(List.of(about(scene.shown()), about(scene.hidden()))));
  }

  /** A writer who may view the tables it owns and no other, with one table of each kind. */
  private record Scene(OpenMetadataClient reader, Table shown, Table hidden) {}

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
    return new Scene(reader, shown, table(schema, "payments", column("id", ColumnDataType.BIGINT)));
  }
}
