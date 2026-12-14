package org.openmetadata.service.alerting.matching;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.PipelineStatus;
import org.openmetadata.schema.entity.events.AlertType;
import org.openmetadata.schema.entity.events.Effect;
import org.openmetadata.schema.entity.events.EventFilterRule;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.entity.events.FilteringRules;
import org.openmetadata.schema.entity.events.PrefixCondition;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.type.Status;
import org.openmetadata.schema.type.StatusType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.util.PipelineStatusUtils;

/**
 * Alerts notify on a pipeline run's outcome, not on every write of the run
 * (ADR:2026-12-14-pipeline-alerts-notify-on-a-run-outcome-not-on-every-write). Each case is a way
 * the rule could either repeat an alert users already had or silence a new one.
 */
class RepeatedPipelineOutcomeTest {

  private static final long KEY = 1_700_000_000_000L;
  private static final long MINUTE = 60_000L;
  private static final long TASK_START = KEY + 60 * MINUTE;
  private static final long TASK_END = TASK_START + 5 * MINUTE;

  private static PipelineStatus run(StatusType status) {
    return new PipelineStatus()
        .withTimestamp(KEY)
        .withExecutionStatus(status)
        .withTaskStatus(
            List.of(
                new Status()
                    .withName("t1")
                    .withExecutionStatus(status)
                    .withStartTime(TASK_START)
                    .withEndTime(TASK_END)));
  }

  private static ChangeEvent event(Object before, Object after) {
    return new ChangeEvent()
        .withId(UUID.randomUUID())
        .withEventType(EventType.ENTITY_UPDATED)
        .withEntityType(Entity.PIPELINE)
        .withChangeDescription(
            new ChangeDescription()
                .withFieldsUpdated(
                    List.of(
                        new FieldChange()
                            .withName("pipelineStatus")
                            .withOldValue(before)
                            .withNewValue(after)))
                .withFieldsAdded(Collections.emptyList()));
  }

  @Test
  @DisplayName("a failed run re-sent with its start and end times is not a new failure")
  void failedRunGainingItsTimesIsRepeated() {
    PipelineStatus timed =
        run(StatusType.Failed).withStartTime(TASK_START - MINUTE).withEndTime(TASK_END);

    assertTrue(AlertMatching.isRepeatedPipelineOutcome(event(run(StatusType.Failed), timed)));
  }

  @Test
  @DisplayName("a run that changes status is a new outcome")
  void statusChangeIsNew() {
    assertFalse(
        AlertMatching.isRepeatedPipelineOutcome(
            event(run(StatusType.Pending), run(StatusType.Failed))));
  }

  @Test
  @DisplayName("a run first seen is a new outcome")
  void firstSeenRunIsNew() {
    assertFalse(AlertMatching.isRepeatedPipelineOutcome(event(null, run(StatusType.Failed))));
  }

  @Test
  @DisplayName("a run that started again after it ended and failed again is a new failure")
  void rerunThatFailsAgainIsNew() {
    PipelineStatus rerun =
        run(StatusType.Failed)
            .withStartTime(TASK_END + 60 * MINUTE)
            .withEndTime(TASK_END + 70 * MINUTE);

    assertFalse(AlertMatching.isRepeatedPipelineOutcome(event(run(StatusType.Failed), rerun)));
  }

  @Test
  @DisplayName("a rerun sent without a start is a new failure once the server fills it in")
  void rerunWithoutSentStartIsNew() {
    long rerunTaskStart = TASK_END + 60 * MINUTE;
    PipelineStatus rerun =
        new PipelineStatus()
            .withTimestamp(KEY)
            .withExecutionStatus(StatusType.Failed)
            .withTaskStatus(
                List.of(
                    new Status()
                        .withName("t1")
                        .withExecutionStatus(StatusType.Failed)
                        .withStartTime(rerunTaskStart)
                        .withEndTime(rerunTaskStart + 5 * MINUTE)));

    assertFalse(
        AlertMatching.isRepeatedPipelineOutcome(
            event(run(StatusType.Failed), PipelineStatusUtils.withStartTime(rerun))));
  }

  @Test
  @DisplayName("a queued run that starts running, still pending, is not a new outcome")
  void queuedRunStartingIsRepeated() {
    PipelineStatus queued =
        new PipelineStatus()
            .withTimestamp(KEY)
            .withExecutionStatus(StatusType.Pending)
            .withStartTime(TASK_START - MINUTE);
    PipelineStatus running =
        run(StatusType.Pending).withStartTime(TASK_START).withTaskStatus(Collections.emptyList());

    assertTrue(AlertMatching.isRepeatedPipelineOutcome(event(queued, running)));
  }

  @Test
  @DisplayName("two different runs are never one repeated outcome")
  void differentRunsAreNew() {
    PipelineStatus other = run(StatusType.Failed).withTimestamp(KEY + MINUTE);

    assertFalse(AlertMatching.isRepeatedPipelineOutcome(event(run(StatusType.Failed), other)));
  }

  @Test
  @DisplayName("values stored as JSON text are compared like objects")
  void jsonTextValuesAreRead() {
    String failed = JsonUtils.pojoToJson(run(StatusType.Failed));

    assertTrue(AlertMatching.isRepeatedPipelineOutcome(event(failed, failed)));
  }

  @Test
  @DisplayName("an unreadable value is delivered, not suppressed")
  void unreadableValueIsDelivered() {
    assertFalse(
        AlertMatching.isRepeatedPipelineOutcome(event("not a status", run(StatusType.Failed))));
  }

  @Test
  @DisplayName("events about other entities are untouched")
  void otherEntitiesAreUntouched() {
    ChangeEvent tableEvent =
        event(run(StatusType.Failed), run(StatusType.Failed)).withEntityType(Entity.TABLE);

    assertFalse(AlertMatching.isRepeatedPipelineOutcome(tableEvent));
  }

  @Test
  @DisplayName("alerts drop a repeated outcome; integrations still receive it")
  void onlyAlertsDropRepeatedOutcomes() {
    ChangeEvent repeated =
        event(run(StatusType.Failed), run(StatusType.Failed).withEndTime(TASK_END));
    ChangeEvent newFailure = event(run(StatusType.Pending), run(StatusType.Failed));
    Map<ChangeEvent, Set<UUID>> batch = new LinkedHashMap<>();
    batch.put(repeated, Set.of(UUID.randomUUID()));
    batch.put(newFailure, Set.of(UUID.randomUUID()));

    assertEquals(
        Set.of(newFailure),
        AlertMatching.getFilteredEvents(failedRunAlert(AlertType.OBSERVABILITY), batch, null)
            .keySet());
    assertEquals(
        Set.of(repeated, newFailure),
        AlertMatching.getFilteredEvents(failedRunAlert(AlertType.CUSTOM), batch, null).keySet());
  }

  @Test
  @DisplayName("an EXCLUDE rule never turns a dropped repeat into a delivery")
  void repeatedOutcomeIsDroppedUnderAnExcludeRule() {
    // The check sits before the rules: EXCLUDE compiles to !(condition), so a rule-level check
    // would deliver exactly the repeats it should drop.
    ChangeEvent repeated =
        event(run(StatusType.Failed), run(StatusType.Failed).withEndTime(TASK_END));
    EventSubscription alert =
        failedRunAlert(AlertType.OBSERVABILITY)
            .withFilteringRules(rules(Effect.EXCLUDE, "matchPipelineState({'Successful'})"));

    assertFalse(
        AlertMatching.alertFilter(alert, null, AlertMatching.LOG_EVALUATION_ERROR).test(repeated));
  }

  private static EventSubscription failedRunAlert(AlertType alertType) {
    return new EventSubscription()
        .withId(UUID.randomUUID())
        .withAlertType(alertType)
        .withFilteringRules(rules(Effect.INCLUDE, "matchPipelineState({'Failed'})"));
  }

  private static FilteringRules rules(Effect effect, String condition) {
    return new FilteringRules()
        .withResources(List.of(Entity.PIPELINE))
        .withRules(Collections.emptyList())
        .withActions(
            List.of(
                new EventFilterRule()
                    .withName("trigger")
                    .withEffect(effect)
                    .withCondition(condition)
                    .withPrefixCondition(PrefixCondition.AND)));
  }
}
