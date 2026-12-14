package org.openmetadata.service.governance.workflows.trigger;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.openmetadata.service.events.consumer.api.TurnTransaction;
import org.openmetadata.service.governance.workflows.trigger.PendingStarts.Held;
import org.openmetadata.service.governance.workflows.trigger.PendingStarts.PendingStart;

/**
 * What every {@link PendingStarts} promises: a workflow's starts of an entity wait behind its
 * oldest, other workflows of the entity go on, a start waiting for attention holds nothing back, a
 * start to retry later waits for its time and keeps its workflow held, a run is kept once with the
 * attempts, status and error it was last given, and the starts are counted by status. Each test
 * uses an entity of its own and reads only its rows, except the count, which reads a store the test
 * has to itself, as every implementation's test gives it.
 */
public abstract class PendingStartsContract {
  private static final int EVERY_DUE = 10_000;
  private final UUID entity = UUID.randomUUID();

  protected abstract PendingStarts pending();

  /** Runs the work in a transaction that commits when it returns, as the dispatcher's commit. */
  protected abstract void inTransaction(Consumer<TurnTransaction> work);

  @Test
  void aWorkflowsLaterStartWaitsBehindItsOldest() {
    add("Reviews", 1);
    add("Reviews", 2);
    assertEquals(List.of(1L), dueOffsets(), "only the oldest is due");
  }

  @Test
  void theNextStartIsDueOnceTheOldestIsMade() {
    WorkflowStart first = add("Reviews", 1);
    add("Reviews", 2);
    pending().started(first.runId());
    assertEquals(List.of(2L), dueOffsets());
  }

  @Test
  void aWorkflowWithAPendingStartIsHeld() {
    add("Reviews", 1);
    assertEquals(Set.of(new Held(entity, "Reviews")), pending().held(List.of(entity)));
  }

  @Test
  void aWorkflowWhoseStartsWereMadeIsNotHeld() {
    WorkflowStart first = add("Reviews", 1);
    pending().started(first.runId());
    assertEquals(Set.of(), pending().held(List.of(entity)));
  }

  @Test
  void anotherWorkflowOfTheEntityDoesNotWaitBehindIt() {
    add("Reviews", 1);
    add("Audits", 2);
    assertEquals(List.of(1L, 2L), dueOffsets(), "each workflow's oldest is due");
  }

  @Test
  void eachWorkflowOfTheEntityIsHeldByItsOwnStart() {
    add("Reviews", 1);
    add("Audits", 2);
    assertEquals(
        Set.of(new Held(entity, "Reviews"), new Held(entity, "Audits")),
        pending().held(List.of(entity)));
  }

  @Test
  void theVariablesComeBackAsStored() {
    WorkflowStart start =
        start("Reviews", Map.of("global_relatedEntity", "<#E::glossaryTerm::g.t>"));
    inTransaction(tx -> pending().add(tx, start, 1, "kept to retry"));
    assertEquals(
        List.of(Map.of("global_relatedEntity", "<#E::glossaryTerm::g.t>")),
        dueOf().stream().map(due -> due.start().variables()).toList());
  }

  @Test
  void aStartWaitingForAttentionNoLongerHoldsBackTheNext() {
    WorkflowStart first = add("Reviews", 1);
    add("Reviews", 2);
    pending().needsAttention(first.runId(), 5, "the start failed");
    assertEquals(List.of(2L), dueOffsets());
  }

  @Test
  void aStartWaitingForAttentionHoldsNothing() {
    WorkflowStart first = add("Reviews", 1);
    pending().needsAttention(first.runId(), 5, "the start failed");
    assertEquals(Set.of(), pending().held(List.of(entity)));
  }

  @Test
  void aStartWaitingForAttentionIsCountedApartFromThosePending() {
    WorkflowStart first = add("Reviews", 1);
    add("Reviews", 2);
    pending().needsAttention(first.runId(), 5, "the start failed");
    assertEquals(
        Map.of(PendingStarts.PENDING, 1L, PendingStarts.ATTENTION, 1L),
        pending().countsByStatus(),
        "starts by status");
  }

  @Test
  void aStartToRetryLaterIsNotDueBeforeItsTime() {
    WorkflowStart start = add("Reviews", 1);
    pending().retryLater(start.runId(), 1, 60_000, "the start failed");
    assertEquals(List.of(), dueOffsets());
  }

  @Test
  void aStartToRetryLaterKeepsItsWorkflowHeld() {
    WorkflowStart start = add("Reviews", 1);
    pending().retryLater(start.runId(), 1, 60_000, "the start failed");
    assertEquals(Set.of(new Held(entity, "Reviews")), pending().held(List.of(entity)));
  }

  @Test
  void aStartToRetryNowIsDueWithItsAttemptsAndError() {
    WorkflowStart start = add("Reviews", 1);
    pending().retryLater(start.runId(), 2, 0, "still down");
    assertEquals(
        List.of(new PendingStart(start, 1, 2, PendingStarts.PENDING, "still down")), dueOf());
  }

  @Test
  void aStartAddedTwiceIsKeptOnce() {
    WorkflowStart start = add("Reviews", 1);
    inTransaction(tx -> pending().add(tx, start, 1, "kept to retry"));
    assertEquals(
        List.of(new PendingStart(start, 1, 0, PendingStarts.PENDING, "kept to retry")), dueOf());
  }

  private WorkflowStart add(String workflow, long offset) {
    WorkflowStart start = start(workflow, Map.of());
    inTransaction(tx -> pending().add(tx, start, offset, "kept to retry"));
    return start;
  }

  private WorkflowStart start(String workflow, Map<String, Object> variables) {
    return new WorkflowStart(
        UUID.randomUUID(),
        workflow,
        workflow + "Trigger",
        "glossaryTerm-entityUpdated",
        entity,
        variables,
        Map.of());
  }

  private List<PendingStart> dueOf() {
    return pending().due(EVERY_DUE).stream()
        .filter(due -> due.start().entityId().equals(entity))
        .toList();
  }

  private List<Long> dueOffsets() {
    return dueOf().stream().map(PendingStart::eventOffset).sorted().toList();
  }
}
