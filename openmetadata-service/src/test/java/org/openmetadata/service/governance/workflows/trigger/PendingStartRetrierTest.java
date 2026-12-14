package org.openmetadata.service.governance.workflows.trigger;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.openmetadata.service.events.consumer.api.FencedWork;
import org.openmetadata.service.events.consumer.api.Lease;
import org.openmetadata.service.events.consumer.api.TimedTurn;
import org.openmetadata.service.governance.workflows.trigger.PendingStarts.PendingStart;

/** Pending starts retried with backoff, each entity's oldest first, then marked for attention. */
// A turn also sets WorkflowTriggerMetrics' pending-start gauges on the global Micrometer registry;
// no test reads them.
// TODO(issue): inject the trigger metrics into PendingStartRetrier, off the global registry
class PendingStartRetrierTest {
  private final InMemoryPendingStarts pending = new InMemoryPendingStarts();
  private final List<UUID> started = new ArrayList<>();

  @Test
  void aStartThatWorksNowClearsItsPendingStart() {
    stored(1, 0);
    new PendingStartRetrier(pending, starting()).run(turn());
    assertEquals(List.of(), pending.all(), "pending starts after a start that worked");
  }

  @ParameterizedTest(name = "a start that failed {0} times is kept with {1} attempts")
  @CsvSource({"0, 1", "3, 4"})
  void aStartThatFailsAgainIsKeptWithOneMoreAttempt(int attemptsBefore, int attempts) {
    WorkflowStart start = stored(1, attemptsBefore);
    new PendingStartRetrier(pending, failing()).run(turn());
    assertEquals(
        List.of(new PendingStart(start, 1, attempts, PendingStarts.PENDING, "still down")),
        pending.all());
  }

  // The wait doubles from five seconds with each attempt made.
  @ParameterizedTest(name = "a start that failed {0} times is not due within {1} ms")
  @CsvSource({"0, 10000", "1, 20000", "3, 80000"})
  void aStartThatFailsAgainIsNotDueBeforeItsWait(int attemptsBefore, long waitMillis) {
    stored(1, attemptsBefore);
    new PendingStartRetrier(pending, failing()).run(turn());
    pending.advance(Duration.ofMillis(waitMillis - 1));
    assertEquals(List.of(), pending.due(10), "due before the wait has passed");
  }

  @ParameterizedTest(name = "a start that failed {0} times is due again after {1} ms")
  @CsvSource({"0, 10000", "1, 20000", "3, 80000"})
  void aStartThatFailsAgainIsDueOnceItsWaitHasPassed(int attemptsBefore, long waitMillis) {
    WorkflowStart start = stored(1, attemptsBefore);
    new PendingStartRetrier(pending, failing()).run(turn());
    pending.advance(Duration.ofMillis(waitMillis));
    assertEquals(List.of(start.runId()), dueRuns(), "due once the wait has passed");
  }

  @Test
  void aStartThatFailsItsFifthAttemptNeedsAttention() {
    WorkflowStart start = stored(1, 4);
    new PendingStartRetrier(pending, failing()).run(turn());
    assertEquals(
        List.of(new PendingStart(start, 1, 5, PendingStarts.ATTENTION, "still down")),
        pending.all());
  }

  // A suspended workflow keeps its start, and its attempts stay at 0.
  @Test
  void aSuspendedWorkflowsStartIsKeptWithoutCountingAnAttempt() {
    WorkflowStart start = stored(1, 0);
    new PendingStartRetrier(pending, suspended()).run(turn());
    assertEquals(
        List.of(new PendingStart(start, 1, 0, PendingStarts.PENDING, null)), pending.all());
  }

  @Test
  void aSuspendedWorkflowsStartIsNotDueBeforeTheFirstWait() {
    stored(1, 0);
    new PendingStartRetrier(pending, suspended()).run(turn());
    pending.advance(Duration.ofMillis(4_999));
    assertEquals(List.of(), pending.due(10), "due before the first wait has passed");
  }

  @Test
  void aSuspendedWorkflowsStartIsDueOnceTheFirstWaitHasPassed() {
    WorkflowStart start = stored(1, 0);
    new PendingStartRetrier(pending, suspended()).run(turn());
    pending.advance(Duration.ofMillis(5_000));
    assertEquals(List.of(start.runId()), dueRuns(), "due once the first wait has passed");
  }

  @Test
  void aTurnAskedToStopRetriesNoMoreStarts() {
    stored(1, 0);
    WorkflowStart second = stored(2, 0);
    new PendingStartRetrier(pending, starting()).run(turn(() -> !started.isEmpty()));
    assertEquals(
        List.of(new PendingStart(second, 2, 0, PendingStarts.PENDING, null)), pending.all());
  }

  // A start the dispatcher kept after its quick retries, as earlier turns left it.
  private WorkflowStart stored(long offset, int attemptsBefore) {
    WorkflowStart start =
        new WorkflowStart(
            UUID.randomUUID(), "w", "wTrigger", "s", UUID.randomUUID(), Map.of(), Map.of());
    pending.add(PendingStartRetrierTest::noDao, start, offset, null);
    pending.retryLater(start.runId(), attemptsBefore, 0, null);
    return start;
  }

  private List<UUID> dueRuns() {
    return pending.due(10).stream().map(due -> due.start().runId()).toList();
  }

  private static <D> D noDao(Class<D> daoType) {
    throw new UnsupportedOperationException("the in-memory store attaches no " + daoType);
  }

  private WorkflowStarter starting() {
    return start -> {
      started.add(start.runId());
      return WorkflowStarter.Outcome.STARTED;
    };
  }

  private static WorkflowStarter suspended() {
    return start -> WorkflowStarter.Outcome.SUSPENDED;
  }

  private static WorkflowStarter failing() {
    return start -> {
      throw new IllegalStateException("still down");
    };
  }

  private static TimedTurn turn() {
    return turn(() -> false);
  }

  private static TimedTurn turn(BooleanSupplier stop) {
    return new TimedTurn() {
      @Override
      public Optional<Instant> previousRun() {
        return Optional.empty();
      }

      @Override
      public Lease lease() {
        return () -> true;
      }

      @Override
      public boolean shouldStop() {
        return stop.getAsBoolean();
      }

      @Override
      public <T> T fenced(FencedWork<T> work) {
        throw new UnsupportedOperationException();
      }
    };
  }
}
