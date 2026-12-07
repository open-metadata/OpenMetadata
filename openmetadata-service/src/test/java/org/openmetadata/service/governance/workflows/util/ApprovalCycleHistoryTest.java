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
package org.openmetadata.service.governance.workflows.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mockStatic;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.PreconditionFailedException;
import org.openmetadata.service.governance.approval.ApprovalGate;
import org.openmetadata.service.governance.approval.GovernanceApprovalRegistry;
import org.openmetadata.service.governance.workflows.WorkflowEventConsumer;
import org.openmetadata.service.governance.workflows.util.ApprovalCycle.ReviewedRange;
import org.openmetadata.service.governance.workflows.util.ApprovalCycleHistory.CycleChanges;
import org.openmetadata.service.governance.workflows.util.ChangePreviewUtils.CyclePreview;
import org.openmetadata.service.governance.workflows.util.ChangePreviewUtils.FieldDiff;
import org.slf4j.LoggerFactory;

class ApprovalCycleHistoryTest {
  private static final UUID TERM_ID = UUID.randomUUID();
  private static final String REVIEWER = "reviewer";
  private static final String AUTHOR = "author";
  private static final String BOT = "bot";

  private final Map<Double, EntityInterface<?>> rows = new HashMap<>();
  private final List<Double> reads = new ArrayList<>();
  private final List<ILoggingEvent> warnings = new ArrayList<>();
  private final ApprovalCycleHistory history = new ApprovalCycleHistory(this::readVersion);
  private final ApprovalCycleHistory governedHistory =
      new ApprovalCycleHistory(this::readVersion, version -> !BOT.equals(version.getUpdatedBy()));

  private Optional<EntityInterface<?>> readVersion(UUID id, double version) {
    reads.add(version);
    return Optional.<EntityInterface<?>>ofNullable(rows.get(version))
        .filter(row -> row.getId().equals(id));
  }

  @Test
  void changesSince_stopsAtTheBaseAndListsTheChangesOldestFirst() {
    store(term(0.2, 0.1, description("D0", "D1")));
    GlossaryTerm inReview =
        store(term(0.3, 0.2, status(EntityStatus.APPROVED, EntityStatus.IN_REVIEW)));
    GlossaryTerm current = term(0.4, 0.3, description("D1", "D2"));

    CycleChanges changes = history.changesSince(current, 0.2);

    assertEquals(new CycleChanges(changesOf(inReview, current), true), changes);
    assertEquals(List.of(0.3, 0.2), reads);
  }

  // A major change moves the version by 1.0, and the history list sorts 10.0 before 9.0, so the
  // walk follows each change's recorded previous version instead of counting down.
  @Test
  void changesSince_followsTheRecordedPreviousVersionPastVersionTen() {
    store(term(9.8, 9.7, null));
    GlossaryTerm minor = store(term(9.9, 9.8, description("D0", "D1")));
    GlossaryTerm major = store(term(10.9, 9.9, description("D1", "D2")));
    GlossaryTerm current = term(11.0, 10.9, description("D2", "D3"));

    CycleChanges changes = history.changesSince(current, 9.8);

    assertEquals(new CycleChanges(changesOf(minor, major, current), true), changes);
  }

  @Test
  void changesSince_aBaseAtTheCurrentVersionListsNothing() {
    GlossaryTerm current = term(0.4, 0.3, description("D1", "D2"));

    assertEquals(new CycleChanges(List.of(), true), history.changesSince(current, 0.4));
    assertTrue(reads.isEmpty());
  }

  @Test
  void changesSince_aCreateBaseListsEveryChangeAfterTheCreate() {
    store(term(0.1, 0.0, null));
    GlossaryTerm inReview =
        store(term(0.2, 0.1, status(EntityStatus.DRAFT, EntityStatus.IN_REVIEW)));
    GlossaryTerm current = term(0.3, 0.2, description("D0", "D1"));

    CycleChanges changes = history.changesSince(current, 0.0);

    assertEquals(new CycleChanges(changesOf(inReview, current), true), changes);
  }

  // The edits older than the read cap cannot be attributed, so the preview and the rollback reach
  // back to the base version instead of stopping at the cap.
  @Test
  void changesSince_pastTheCapRestoresTheFieldsOlderThanTheCapFromTheBase() {
    GlossaryTerm current = chainOf(ApprovalCycleHistory.MAX_VERSIONS + 5);

    CycleChanges changes = withWarnings(() -> history.changesSince(current, 0.1));

    assertFalse(changes.complete());
    assertEquals(
        Map.of(
            Entity.FIELD_DESCRIPTION,
            new FieldDiff(List.of(current.getDescription()), List.of("D1"))),
        ChangePreviewUtils.foldChanges(current, changes.changes()));
    assertEquals(
        "D1",
        history
            .undoReviewedChanges(current, new ReviewedRange(0.1, current.getVersion()))
            .path(Entity.FIELD_DESCRIPTION)
            .asText());
    assertTrue(warnings.stream().anyMatch(event -> event.getLevel() == Level.WARN));
  }

  // The edit stored in the missing version is still on the entity. With the base readable, the
  // preview lists it and rejecting the cycle restores the base value instead of keeping it.
  @Test
  void aMissingVersionPreviewsAndRestoresTheFieldsBehindTheGapFromTheBase() {
    store(described(0.1, 0.0, null, "Original").withSynonyms(List.of()));
    store(
        term(0.3, 0.2, synonymAdded("Alias"))
            .withDescription("Edited")
            .withSynonyms(List.of("Alias")));
    GlossaryTerm current =
        store(
            described(0.4, 0.3, "Edited", "Edited again")
                .withSynonyms(List.of("Alias"))
                .withEntityStatus(EntityStatus.IN_REVIEW));

    CycleChanges changes = withWarnings(() -> history.changesSince(current, 0.1));
    ObjectNode restored = history.undoReviewedChanges(current, new ReviewedRange(0.1, 0.4));

    assertFalse(changes.complete());
    assertEquals(
        Map.of(
            Entity.FIELD_DESCRIPTION,
            new FieldDiff(List.of("Edited again"), List.of("Original")),
            "synonyms",
            new FieldDiff(List.of("Alias"), List.of())),
        ChangePreviewUtils.foldChanges(current, changes.changes()));
    assertEquals("Original", restored.path(Entity.FIELD_DESCRIPTION).asText());
    assertTrue(restored.path("synonyms").isEmpty());
    assertEquals(
        EntityStatus.IN_REVIEW.value(), restored.path(Entity.FIELD_ENTITY_STATUS).asText());
  }

  @Test
  void aBotEditAfterTheGapSurvivesTheGapRestore() {
    store(described(0.1, 0.0, null, "Original").withSynonyms(List.of()));
    store(described(0.3, 0.2, "Original", "Edited").withSynonyms(List.of()));
    store(
        term(0.4, 0.3, synonymAdded("BotAlias"))
            .withDescription("Edited")
            .withSynonyms(List.of("BotAlias"))
            .withUpdatedBy(BOT));
    GlossaryTerm current =
        store(described(0.5, 0.4, "Edited", "Edited again").withSynonyms(List.of("BotAlias")));

    CycleChanges changes = withWarnings(() -> governedHistory.changesSince(current, 0.1));
    ObjectNode restored = governedHistory.undoReviewedChanges(current, new ReviewedRange(0.1, 0.5));

    assertFalse(changes.complete());
    assertEquals(
        Map.of(
            Entity.FIELD_DESCRIPTION, new FieldDiff(List.of("Edited again"), List.of("Original"))),
        ChangePreviewUtils.foldChanges(current, changes.changes()));
    assertEquals("Original", restored.path(Entity.FIELD_DESCRIPTION).asText());
    assertEquals("BotAlias", restored.path("synonyms").path(0).asText());
  }

  // The version that ends the gap is the bot's own write, so its value is kept like any later
  // write outside review, while the human edit after it is still undone.
  @Test
  void aBotEditThatEndsTheGapIsKept() {
    store(described(0.1, 0.0, null, "Original").withSynonyms(List.of()));
    store(described(0.3, 0.2, "Original", "Bot").withSynonyms(List.of()).withUpdatedBy(BOT));
    GlossaryTerm current =
        store(
            term(0.4, 0.3, synonymAdded("GM")).withDescription("Bot").withSynonyms(List.of("GM")));

    CycleChanges changes = withWarnings(() -> governedHistory.changesSince(current, 0.1));
    ObjectNode restored = governedHistory.undoReviewedChanges(current, new ReviewedRange(0.1, 0.4));

    assertFalse(changes.complete());
    assertEquals(
        Map.of("synonyms", new FieldDiff(List.of("GM"), List.of())),
        ChangePreviewUtils.foldChanges(current, changes.changes()));
    assertEquals("Bot", restored.path(Entity.FIELD_DESCRIPTION).asText());
    assertTrue(restored.path("synonyms").isEmpty());
  }

  // The column edit behind the gap is listed as a change to the columns field and undone from the
  // base, and the payload still says the history was incomplete.
  @Test
  void aMissingHopWithAnExistingColumnEditRestoresTheColumnAndMarksThePayloadIncomplete() {
    UUID tableId = UUID.randomUUID();
    Table before =
        new Table()
            .withId(tableId)
            .withVersion(0.1)
            .withColumns(List.of(new Column().withName("customer_id").withDescription("Old")));
    Table current =
        new Table()
            .withId(tableId)
            .withVersion(0.3)
            .withChangeDescription(new ChangeDescription().withPreviousVersion(0.2))
            .withColumns(List.of(new Column().withName("customer_id").withDescription("New")));
    rows.put(before.getVersion(), before);
    rows.put(current.getVersion(), current);

    CycleChanges changes = history.changesSince(current, before.getVersion());
    Object payload =
        ChangePreviewUtils.withCyclePreview(
            current,
            null,
            () -> new CyclePreview(before.getVersion(), changes.changes(), changes.complete()));

    assertTrue(
        ChangePreviewUtils.foldChanges(current, changes.changes())
            .containsKey(Entity.FIELD_COLUMNS));
    assertEquals(
        Boolean.TRUE,
        ((Map<?, ?>) payload).get(ChangePreviewUtils.PROPOSED_CHANGES_INCOMPLETE_KEY));
    assertEquals(
        "Old",
        history
            .undoReviewedChanges(current, new ReviewedRange(before.getVersion(), 0.3))
            .path(Entity.FIELD_COLUMNS)
            .path(0)
            .path(Entity.FIELD_DESCRIPTION)
            .asText());
  }

  // Without the base version there is nothing to compare with, so the preview keeps the changes
  // after the gap and says it is incomplete.
  @Test
  void changesSince_withoutTheBaseVersionListsTheChangesAfterTheGapAsIncomplete() {
    store(described(0.3, 0.2, "Edited", "Edited twice"));
    GlossaryTerm current = store(described(0.4, 0.3, "Edited twice", "Edited thrice"));

    CycleChanges changes = withWarnings(() -> history.changesSince(current, 0.1));

    assertFalse(changes.complete());
    assertEquals(
        Map.of(
            Entity.FIELD_DESCRIPTION,
            new FieldDiff(List.of("Edited thrice"), List.of("Edited twice"))),
        ChangePreviewUtils.foldChanges(current, changes.changes()));
    assertEquals(
        "Edited twice",
        history
            .undoReviewedChanges(current, new ReviewedRange(0.1, 0.4))
            .path(Entity.FIELD_DESCRIPTION)
            .asText());
    assertTrue(warnings.stream().anyMatch(event -> event.getLevel() == Level.WARN));
  }

  @Test
  void changesSince_pastTheCapWithoutTheBaseVersionIsIncomplete() {
    GlossaryTerm current = chainOf(ApprovalCycleHistory.MAX_VERSIONS + 5);

    CycleChanges changes = withWarnings(() -> history.changesSince(current, 0.0));

    assertEquals(
        Map.of(
            Entity.FIELD_DESCRIPTION,
            new FieldDiff(List.of(current.getDescription()), List.of("D5"))),
        ChangePreviewUtils.foldChanges(current, changes.changes()));
    assertFalse(changes.complete());
  }

  @Test
  void aMissingBaseMakesThePreviewIncompleteAndDoesNotGuessTheInverse() {
    GlossaryTerm current = described(0.2, 0.1, "Original", "Edited");

    CycleChanges preview = withWarnings(() -> history.changesSince(current, 0.1));
    assertFalse(preview.complete());
    assertTrue(ChangePreviewUtils.foldChanges(current, preview.changes()).isEmpty());
    assertEquals(
        "Edited",
        history
            .undoReviewedChanges(current, new ReviewedRange(0.1, 0.2))
            .path(Entity.FIELD_DESCRIPTION)
            .asText());
  }

  // A CSV import row stores its version without field changes. The cycle reads them against the
  // version before it and leaves the stored row as it is.
  @Test
  void anImportRowIsReadAgainstTheVersionBeforeIt() {
    GlossaryTerm before = store(described(0.2, 0.1, "D0", "D1"));
    GlossaryTerm imported = term(0.3, 0.2, new ChangeDescription()).withDescription("D2");
    ChangeDescription read = description("D1", "D2").withPreviousVersion(0.2);

    CycleChanges changes;
    try (MockedStatic<ApprovalGate> gate = mockStatic(ApprovalGate.class)) {
      gate.when(() -> ApprovalGate.importChangeDescription(before, imported)).thenReturn(read);
      changes = history.changesSince(imported, 0.2);
    }

    assertEquals(new CycleChanges(List.of(read), true), changes);
    assertEquals(new ChangeDescription().withPreviousVersion(0.2), imported.getChangeDescription());
  }

  @Test
  void aVersionThatNamesItsFieldsIsNotReadAgain() {
    store(described(0.2, 0.1, "D0", "D1"));
    GlossaryTerm current = described(0.3, 0.2, "D1", "D2");

    CycleChanges changes;
    try (MockedStatic<ApprovalGate> gate = mockStatic(ApprovalGate.class)) {
      changes = history.changesSince(current, 0.2);
      gate.verifyNoInteractions();
    }

    assertEquals(new CycleChanges(changesOf(current), true), changes);
  }

  @Test
  void priorDecision_findsAnApprovalTransitionBeforeAnInheritedApproval() {
    store(reviewedTerm(0.2, 0.1, REVIEWER, status(EntityStatus.IN_REVIEW, EntityStatus.APPROVED)));
    store(reviewedTerm(0.3, 0.2, AUTHOR, description("D0", "D1")));
    GlossaryTerm current =
        reviewedTerm(0.4, 0.3, AUTHOR, status(EntityStatus.APPROVED, EntityStatus.IN_REVIEW))
            .withEntityStatus(EntityStatus.IN_REVIEW);

    assertEquals(Optional.of(EntityStatus.APPROVED.value()), history.priorDecision(current, 0.3));
  }

  // The walk stops at the most recent recorded decision, so a reject reads only the versions
  // between that decision and the cycle's base, not the whole capped history.
  @Test
  void priorDecision_readsBackOnlyToTheMostRecentDecision() {
    store(reviewedTerm(0.2, 0.1, REVIEWER, status(EntityStatus.IN_REVIEW, EntityStatus.APPROVED)));
    store(reviewedTerm(0.3, 0.2, BOT, description("D0", "D1")));
    store(reviewedTerm(0.4, 0.3, BOT, description("D1", "D2")));
    GlossaryTerm current = reviewedTerm(0.5, 0.4, AUTHOR, description("D2", "D3"));

    assertEquals(Optional.of(EntityStatus.APPROVED.value()), history.priorDecision(current, 0.4));
    assertEquals(List.of(0.4, 0.3, 0.2), reads);
  }

  @Test
  void priorDecision_excludesAnApprovalAfterTheCycleBase() {
    store(reviewedTerm(0.1, 0.0, AUTHOR, null).withEntityStatus(EntityStatus.DRAFT));
    GlossaryTerm current =
        reviewedTerm(0.2, 0.1, REVIEWER, status(EntityStatus.DRAFT, EntityStatus.APPROVED));

    assertEquals(Optional.empty(), history.priorDecision(current, 0.1));
  }

  @Test
  void priorDecision_isAbsentForAnEntityWithoutLifecycleStatus() {
    UUID teamId = UUID.randomUUID();
    rows.put(0.1, new Team().withId(teamId).withVersion(0.1));
    Team current = new Team().withId(teamId).withVersion(0.2);

    assertEquals(Optional.empty(), history.priorDecision(current, 0.1));
  }

  @Test
  void priorDecision_findsTheRejectionAfterAnEarlierApproval() {
    store(reviewedTerm(0.2, 0.1, REVIEWER, status(EntityStatus.IN_REVIEW, EntityStatus.APPROVED)));
    store(
        reviewedTerm(0.3, 0.2, REVIEWER, status(EntityStatus.IN_REVIEW, EntityStatus.REJECTED))
            .withEntityStatus(EntityStatus.REJECTED));
    GlossaryTerm current = reviewedTerm(0.4, 0.3, AUTHOR, description("D0", "D1"));

    assertEquals(Optional.of(EntityStatus.REJECTED.value()), history.priorDecision(current, 0.3));
  }

  @Test
  void priorDecision_ignoresAnInheritedApprovalEvenWithoutReviewers() {
    store(described(0.1, 0.0, null, "Original"));
    store(described(0.2, 0.1, "Original", "Edit one"));
    GlossaryTerm current = described(0.3, 0.2, "Edit one", "Edit two");

    assertEquals(Optional.empty(), history.priorDecision(current, 0.2));
  }

  @Test
  void aLaterBotEditWinsOnTheSameField() {
    store(described(0.1, 0.0, null, "Original"));
    store(described(0.2, 0.1, "Original", "Human"));
    GlossaryTerm current = described(0.3, 0.2, "Human", "Bot").withUpdatedBy(BOT);

    CycleChanges preview = governedHistory.changesSince(current, 0.1);
    assertTrue(preview.complete());
    assertTrue(ChangePreviewUtils.foldChanges(current, preview.changes()).isEmpty());
    assertEquals(
        "Bot",
        governedHistory
            .undoReviewedChanges(current, new ReviewedRange(0.1, 0.2))
            .path(Entity.FIELD_DESCRIPTION)
            .asText());
  }

  @Test
  void aHumanEditAfterABotPreviewsAndRestoresTheBotsValue() {
    store(described(0.1, 0.0, null, "Original"));
    store(described(0.2, 0.1, "Original", "Human"));
    store(described(0.3, 0.2, "Human", "Bot").withUpdatedBy(BOT));
    GlossaryTerm current = described(0.4, 0.3, "Bot", "Last human edit");

    CycleChanges preview = governedHistory.changesSince(current, 0.1);
    assertEquals(
        Map.of(Entity.FIELD_DESCRIPTION, new FieldDiff(List.of("Last human edit"), List.of("Bot"))),
        ChangePreviewUtils.foldChanges(current, preview.changes()));
    assertEquals(
        "Bot",
        governedHistory
            .undoReviewedChanges(current, new ReviewedRange(0.1, 0.4))
            .path(Entity.FIELD_DESCRIPTION)
            .asText());
  }

  @Test
  void aBotPropertySurvivesUndoOfTheFirstHumanPropertyInAnExtension() {
    store(term(0.1, 0.0, null));
    store(
        term(0.2, 0.1, propertyAdded("human", "Human value"))
            .withExtension(Map.of("human", "Human value")));
    GlossaryTerm current =
        term(0.3, 0.2, propertyAdded("bot", "Bot value"))
            .withUpdatedBy(BOT)
            .withExtension(Map.of("human", "Human value", "bot", "Bot value"));

    CycleChanges preview = governedHistory.changesSince(current, 0.1);
    assertEquals(
        Map.of("extension.human", new FieldDiff(List.of("Human value"), List.of())),
        ChangePreviewUtils.foldChanges(current, preview.changes()));
    var extension =
        governedHistory
            .undoReviewedChanges(current, new ReviewedRange(0.1, 0.3))
            .path(Entity.FIELD_EXTENSION);
    assertFalse(extension.has("human"));
    assertEquals("Bot value", extension.path("bot").asText());
  }

  @Test
  void rollbackDoesNotUseAnEditConsolidatedAfterTheTaskOpened() {
    store(described(0.1, 0.0, null, "Original"));
    GlossaryTerm current =
        described(0.2, 0.1, "Original", "Consolidated after review").withUpdatedAt(200L);
    ReviewedRange reviewed = new ReviewedRange(TERM_ID, 0.1, 0.2, 100L);

    assertThrows(
        PreconditionFailedException.class, () -> history.undoReviewedChanges(current, reviewed));
  }

  @Test
  void previousVersion_usesTheRecordedVersionElseTheOneBefore() {
    assertEquals(
        0.9,
        ApprovalCycleHistory.previousVersion(
            1.9, new ChangeDescription().withPreviousVersion(0.9)));
    assertEquals(0.3, ApprovalCycleHistory.previousVersion(0.4, null));
    assertEquals(
        0.3,
        ApprovalCycleHistory.previousVersion(
            0.4, new ChangeDescription().withPreviousVersion(0.4)));
  }

  @Test
  void isGovernedVersion_includesTriggeringBotsAndSkipsUnlistedBotsAndWorkflowAutomation() {
    String workflow = "GlossaryTermApprovalWorkflow";
    User listedBot = new User().withName("custom-bot").withIsBot(true);
    User unlistedBot = new User().withName("ingestion-bot").withIsBot(true);
    User human = new User().withName(AUTHOR).withIsBot(false);

    try (MockedStatic<Entity> entity = mockStatic(Entity.class);
        MockedStatic<GovernanceApprovalRegistry> registry =
            mockStatic(GovernanceApprovalRegistry.class)) {
      entity
          .when(() -> Entity.findByNameOrNull(Entity.USER, "custom-bot", Include.ALL))
          .thenReturn(listedBot);
      entity
          .when(() -> Entity.findByNameOrNull(Entity.USER, "ingestion-bot", Include.ALL))
          .thenReturn(unlistedBot);
      entity
          .when(() -> Entity.findByNameOrNull(Entity.USER, AUTHOR, Include.ALL))
          .thenReturn(human);
      registry
          .when(() -> GovernanceApprovalRegistry.isTriggeringBotOfWorkflow(workflow, "custom-bot"))
          .thenReturn(true);
      registry
          .when(
              () ->
                  GovernanceApprovalRegistry.isTriggeringBotOfWorkflow(
                      "OtherWorkflow", "custom-bot"))
          .thenReturn(false);
      registry
          .when(
              () -> GovernanceApprovalRegistry.isTriggeringBotOfWorkflow(workflow, "ingestion-bot"))
          .thenReturn(false);

      GlossaryTerm listedEdit = described(0.2, 0.1, "D0", "D1").withUpdatedBy("custom-bot");
      GlossaryTerm unlistedEdit = described(0.3, 0.2, "D1", "D2").withUpdatedBy("ingestion-bot");
      GlossaryTerm humanEdit = described(0.4, 0.3, "D2", "D3").withUpdatedBy(AUTHOR);
      GlossaryTerm automationWriteForListedBot =
          term(0.5, 0.4, status(EntityStatus.APPROVED, EntityStatus.IN_REVIEW))
              .withUpdatedBy("custom-bot")
              .withImpersonatedBy(WorkflowEventConsumer.GOVERNANCE_BOT);

      assertTrue(ApprovalCycleHistory.isGovernedVersion(workflow, null, listedEdit));
      assertTrue(ApprovalCycleHistory.isGovernedVersion("OtherWorkflow", "custom-bot", listedEdit));
      assertFalse(ApprovalCycleHistory.isGovernedVersion("OtherWorkflow", null, listedEdit));
      assertFalse(ApprovalCycleHistory.isGovernedVersion(workflow, "custom-bot", unlistedEdit));
      assertTrue(ApprovalCycleHistory.isGovernedVersion(workflow, null, humanEdit));
      assertFalse(
          ApprovalCycleHistory.isGovernedVersion(
              workflow, "custom-bot", automationWriteForListedBot));
      assertFalse(ApprovalCycleHistory.isGovernedVersion(null, null, unlistedEdit));
      assertTrue(ApprovalCycleHistory.isGovernedVersion(null, null, humanEdit));
    }
  }

  private <T> T withWarnings(Supplier<T> read) {
    Logger logger = (Logger) LoggerFactory.getLogger(ApprovalCycleHistory.class);
    ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.start();
    logger.addAppender(appender);
    try {
      return read.get();
    } finally {
      logger.detachAppender(appender);
      appender.stop();
      warnings.addAll(appender.list);
    }
  }

  private GlossaryTerm store(GlossaryTerm version) {
    rows.put(version.getVersion(), version);
    return version;
  }

  private static List<ChangeDescription> changesOf(GlossaryTerm... versions) {
    return Arrays.stream(versions).map(GlossaryTerm::getChangeDescription).toList();
  }

  private GlossaryTerm chainOf(int versions) {
    GlossaryTerm newest = null;
    for (int step = 1; step <= versions; step++) {
      newest = store(described(step / 10.0, (step - 1) / 10.0, "D" + (step - 1), "D" + step));
    }
    return newest;
  }

  private static GlossaryTerm term(double version, double previous, ChangeDescription change) {
    return new GlossaryTerm()
        .withId(TERM_ID)
        .withName("term")
        .withFullyQualifiedName("glossary.term")
        .withVersion(version)
        .withEntityStatus(EntityStatus.APPROVED)
        .withChangeDescription(change == null ? null : change.withPreviousVersion(previous));
  }

  private static GlossaryTerm described(
      double version, double previous, String oldDescription, String newDescription) {
    return term(
            version,
            previous,
            oldDescription == null ? null : description(oldDescription, newDescription))
        .withDescription(newDescription);
  }

  private static GlossaryTerm reviewedTerm(
      double version, double previous, String updatedBy, ChangeDescription change) {
    return term(version, previous, change)
        .withUpdatedBy(updatedBy)
        .withReviewers(
            List.of(
                new EntityReference()
                    .withId(UUID.randomUUID())
                    .withType(Entity.USER)
                    .withName(REVIEWER)));
  }

  private static ChangeDescription description(String oldValue, String newValue) {
    return new ChangeDescription()
        .withFieldsUpdated(
            List.of(
                new FieldChange()
                    .withName(Entity.FIELD_DESCRIPTION)
                    .withOldValue(oldValue)
                    .withNewValue(newValue)));
  }

  private static ChangeDescription synonymAdded(String synonym) {
    return new ChangeDescription()
        .withFieldsAdded(
            List.of(new FieldChange().withName("synonyms").withNewValue(List.of(synonym))));
  }

  private static ChangeDescription propertyAdded(String name, String value) {
    return new ChangeDescription()
        .withFieldsAdded(
            List.of(
                new FieldChange()
                    .withName(Entity.FIELD_EXTENSION + Entity.SEPARATOR + name)
                    .withNewValue(value)));
  }

  private static ChangeDescription status(EntityStatus oldStatus, EntityStatus newStatus) {
    return new ChangeDescription()
        .withFieldsUpdated(
            List.of(
                new FieldChange()
                    .withName(Entity.FIELD_ENTITY_STATUS)
                    .withOldValue(oldStatus.value())
                    .withNewValue(newStatus.value())));
  }
}
