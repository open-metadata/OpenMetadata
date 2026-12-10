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

package org.openmetadata.service.ontology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.ws.rs.BadRequestException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.openmetadata.schema.entity.data.OntologyChangeSet;
import org.openmetadata.schema.type.OntologyChangeEvidence;
import org.openmetadata.schema.type.OntologyChangeEvidenceKind;
import org.openmetadata.schema.type.OntologyChangeOperation;
import org.openmetadata.schema.type.OntologyChangeOperationType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.exception.PreconditionFailedException;
import org.openmetadata.service.secrets.masker.MaskedFields;

/** Evidence as a reader sees it, what a save by that reader stores, and what no reader is sent. */
class OntologyChangeEvidenceViewTest {
  private static final UUID OPERATION_ID = UUID.fromString("7a1c0f5e-3f0b-4f43-9a5c-6a0d6de0b001");
  private static final UUID SHOWN = UUID.fromString("9d2f6f0a-51b7-4b0e-8a44-0f4a4a1c0002");
  private static final UUID HIDDEN = UUID.fromString("9d2f6f0a-51b7-4b0e-8a44-0f4a4a1c0003");

  private final List<List<UUID>> lookups = new ArrayList<>();
  private final OntologyChangeEvidenceView view =
      new OntologyChangeEvidenceView(
          tableIds -> {
            lookups.add(tableIds);
            final Set<UUID> viewable = new HashSet<>(tableIds);
            viewable.retainAll(Set.of(SHOWN));
            return viewable;
          });

  @Test
  void aReaderSeesOnlyTheEvidenceOfTablesTheReaderMayView() {
    final OntologyChangeSet changeSet =
        changeSet(
            operation(OPERATION_ID, name(SHOWN), profile(HIDDEN), lineage(SHOWN)),
            operation(UUID.randomUUID()));

    view.apply(changeSet);

    final OntologyChangeOperation supported = changeSet.getOperations().getFirst();
    final OntologyChangeOperation unsupported = changeSet.getOperations().getLast();
    assertEquals(List.of(name(SHOWN), lineage(SHOWN)), supported.getEvidence());
    assertEquals(1, supported.getWithheldEvidenceCount());
    assertNull(unsupported.getEvidence());
    assertNull(unsupported.getWithheldEvidenceCount());
  }

  @Test
  void aReaderWhoMayViewEveryTableSeesEveryEntryAndACountOfZero() {
    final OntologyChangeSet changeSet =
        changeSet(operation(OPERATION_ID, name(SHOWN), lineage(SHOWN)));

    view.apply(changeSet);

    final OntologyChangeOperation operation = changeSet.getOperations().getFirst();
    assertEquals(List.of(name(SHOWN), lineage(SHOWN)), operation.getEvidence());
    assertEquals(0, operation.getWithheldEvidenceCount());
  }

  @ParameterizedTest
  @EnumSource(OntologyChangeEvidenceKind.class)
  void evidenceOfEachKindIsWithheldWhenItsTableIsHidden(final OntologyChangeEvidenceKind kind) {
    final OntologyChangeSet changeSet =
        changeSet(operation(OPERATION_ID, entry(HIDDEN, kind), entry(SHOWN, kind)));

    view.apply(changeSet);

    final OntologyChangeOperation operation = changeSet.getOperations().getFirst();
    assertEquals(List.of(entry(SHOWN, kind)), operation.getEvidence());
    assertEquals(1, operation.getWithheldEvidenceCount());
  }

  @Test
  void aRecordedChangeHoldsTheOperationsWithNoEvidence() {
    final OntologyChangeOperation supported = operation(OPERATION_ID, name(SHOWN), profile(HIDDEN));
    final OntologyChangeOperation unsupported = operation(UUID.randomUUID());

    final List<OntologyChangeOperation> recorded =
        OntologyChangeEvidenceView.withoutEvidence(List.of(supported, unsupported));

    assertEquals(List.of(operation(OPERATION_ID), unsupported), recorded);
    assertEquals(List.of(name(SHOWN), profile(HIDDEN)), supported.getEvidence());
  }

  @Test
  void aMaskedCopyOfADraftLeavesOutEveryOperationAndSoItsEvidence() {
    final OntologyChangeSet changeSet =
        changeSet(
                operation(OPERATION_ID, name(SHOWN), profile(HIDDEN)).withWithheldEvidenceCount(1))
            .withName("draft");

    final JsonNode stored = JsonUtils.readTree(JsonUtils.pojoToMaskedJson(changeSet));

    assertTrue(MaskedFields.anyIn(OntologyChangeSet.class));
    assertEquals(List.of("operations"), MaskedFields.wholeFieldsOf(OntologyChangeSet.class));
    assertTrue(stored.path("operations").isMissingNode());
    assertEquals("draft", stored.path("name").asText());
  }

  @Test
  void onePageOfChangeSetsDecidesEachTableOnce() {
    final OntologyChangeSet first = changeSet(operation(OPERATION_ID, name(SHOWN), name(HIDDEN)));
    final OntologyChangeSet second =
        changeSet(operation(UUID.randomUUID(), profile(HIDDEN), profile(SHOWN)));

    view.applyAll(List.of(first, second));
    view.apply(changeSet(operation(UUID.randomUUID(), lineage(HIDDEN))));

    assertEquals(List.of(List.of(SHOWN, HIDDEN)), lookups);
    assertEquals(List.of(profile(SHOWN)), second.getOperations().getFirst().getEvidence());
  }

  @Test
  void aSaveKeepsTheEvidenceItsWriterWasNotShown() {
    final List<OntologyChangeOperation> stored =
        List.of(operation(OPERATION_ID, name(SHOWN), profile(HIDDEN), lineage(SHOWN)));

    assertEquals(
        List.of(name(SHOWN), profile(HIDDEN), lineage(SHOWN)),
        saved(stored, operation(OPERATION_ID, name(SHOWN), lineage(SHOWN))));
    assertEquals(
        List.of(lineage(SHOWN), profile(HIDDEN)),
        saved(stored, operation(OPERATION_ID, lineage(SHOWN))));
    assertEquals(
        List.of(name(SHOWN), profile(HIDDEN), lineage(SHOWN), testCase(SHOWN)),
        saved(stored, operation(OPERATION_ID, name(SHOWN), lineage(SHOWN), testCase(SHOWN))));
    assertEquals(List.of(profile(HIDDEN)), saved(stored, operation(OPERATION_ID)));
  }

  @Test
  void anEntrySentAboutAHiddenTableIsNotStoredWhetherOrNotItRepeatsAWithheldOne() {
    final List<OntologyChangeOperation> stored =
        List.of(operation(OPERATION_ID, name(SHOWN), profile(HIDDEN)));

    assertEquals(
        List.of(name(SHOWN), profile(HIDDEN)),
        saved(stored, operation(OPERATION_ID, name(SHOWN), profile(HIDDEN))));
    assertEquals(
        List.of(name(SHOWN), profile(HIDDEN)),
        saved(stored, operation(OPERATION_ID, name(SHOWN), lineage(HIDDEN))));
  }

  @Test
  void anOperationTheDraftDoesNotStoreKeepsTheEntriesItsWriterMayView() {
    final List<OntologyChangeOperation> stored =
        List.of(operation(OPERATION_ID, name(SHOWN), profile(HIDDEN)));

    assertEquals(
        List.of(name(SHOWN)),
        saved(stored, operation(UUID.randomUUID(), lineage(HIDDEN), name(SHOWN))));
    assertEquals(
        List.of(testCase(SHOWN)),
        saved(List.of(), operation(OPERATION_ID, profile(HIDDEN), testCase(SHOWN))));
    assertEquals(List.of(), saved(List.of(), operation(OPERATION_ID, lineage(HIDDEN))));
    assertNull(saved(stored, operation(UUID.randomUUID())));
  }

  @Test
  void aSaveRefusesMoreEvidenceThanAnOperationHolds() {
    final List<OntologyChangeOperation> stored =
        List.of(operation(OPERATION_ID, profile(HIDDEN), lineage(HIDDEN)));
    final OntologyChangeEvidence[] sent =
        IntStream.range(0, 19)
            .mapToObj(index -> name(SHOWN).withColumns(List.of(List.of("column_" + index))))
            .toArray(OntologyChangeEvidence[]::new);

    final BadRequestException refusal =
        assertThrows(
            BadRequestException.class,
            () -> view.savedByReader(stored, List.of(operation(OPERATION_ID, sent))));

    assertEquals(
        "Ontology operation '"
            + OPERATION_ID
            + "' is invalid: evidence holds at most 20 entries, counting the 2 that a read withheld",
        refusal.getMessage());
  }

  @Test
  void aSaveThatSendsBackTheCountItsReadWithheldIsAccepted() {
    final List<OntologyChangeOperation> stored =
        List.of(operation(OPERATION_ID, name(SHOWN), profile(HIDDEN)));

    assertEquals(
        List.of(name(SHOWN), profile(HIDDEN)),
        view.savedByReader(
                stored,
                List.of(operation(OPERATION_ID, name(SHOWN))),
                java.util.Map.of(OPERATION_ID, 1))
            .getFirst()
            .getEvidence());
  }

  @Test
  void
      aSaveIsRefusedWhenTheCountItsReadWithheldIsLargerOrSmallerThanTheStoredOperationWithholdsNow() {
    final List<OntologyChangeOperation> stored =
        List.of(operation(OPERATION_ID, name(SHOWN), profile(HIDDEN)));

    for (final int read : new int[] {0, 2}) {
      final PreconditionFailedException refusal =
          assertThrows(
              PreconditionFailedException.class,
              () ->
                  view.savedByReader(
                      stored,
                      List.of(operation(OPERATION_ID, name(SHOWN))),
                      java.util.Map.of(OPERATION_ID, read)));
      assertEquals(
          "The evidence of operation '"
              + OPERATION_ID
              + "' changed for you since you read this change set. Read the change set again,"
              + " then save.",
          refusal.getMessage());
    }
  }

  @Test
  void aCountSentWhenNothingIsWithheldIsRefusedOnlyWhenItIsNotZero() {
    final List<OntologyChangeOperation> stored = List.of(operation(OPERATION_ID, name(SHOWN)));
    final List<OntologyChangeOperation> sent = List.of(operation(OPERATION_ID, name(SHOWN)));

    assertEquals(
        List.of(name(SHOWN)),
        view.savedByReader(stored, sent, java.util.Map.of(OPERATION_ID, 0))
            .getFirst()
            .getEvidence());
    assertThrows(
        PreconditionFailedException.class,
        () -> view.savedByReader(stored, sent, java.util.Map.of(OPERATION_ID, 3)));
  }

  @Test
  void aCountForAnOperationTheDraftDoesNotStoreIsNotChecked() {
    final UUID added = UUID.randomUUID();

    assertNull(
        view.savedByReader(List.of(), List.of(operation(added)), java.util.Map.of(added, 4))
            .getFirst()
            .getEvidence());
  }

  private List<OntologyChangeEvidence> saved(
      final List<OntologyChangeOperation> stored, final OntologyChangeOperation sent) {
    return view.savedByReader(stored, List.of(sent)).getFirst().getEvidence();
  }

  private static OntologyChangeSet changeSet(final OntologyChangeOperation... operations) {
    return new OntologyChangeSet().withOperations(List.of(operations));
  }

  private static OntologyChangeOperation operation(
      final UUID id, final OntologyChangeEvidence... evidence) {
    return new OntologyChangeOperation()
        .withId(id)
        .withOperationType(OntologyChangeOperationType.UPSERT_CONCEPT)
        .withEvidence(evidence.length == 0 ? null : List.of(evidence));
  }

  private static OntologyChangeEvidence name(final UUID tableId) {
    return entry(tableId, OntologyChangeEvidenceKind.NAME);
  }

  private static OntologyChangeEvidence profile(final UUID tableId) {
    return entry(tableId, OntologyChangeEvidenceKind.PROFILE);
  }

  private static OntologyChangeEvidence lineage(final UUID tableId) {
    return entry(tableId, OntologyChangeEvidenceKind.LINEAGE);
  }

  private static OntologyChangeEvidence testCase(final UUID tableId) {
    return entry(tableId, OntologyChangeEvidenceKind.TEST_CASE);
  }

  private static OntologyChangeEvidence entry(
      final UUID tableId, final OntologyChangeEvidenceKind kind) {
    return new OntologyChangeEvidence().withTableId(tableId).withKind(kind);
  }
}
