package org.openmetadata.service.governance.workflows.trigger;

import java.time.Duration;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.service.events.consumer.api.ConsumerKey;
import org.openmetadata.service.events.consumer.api.Priority;
import org.openmetadata.service.events.consumer.api.TimedConsumer;
import org.openmetadata.service.events.consumer.api.TimedTurn;
import org.openmetadata.service.events.consumer.api.TurnResult;

/**
 * Retries pending starts, the oldest of each workflow and entity first, with backoff, and marks a
 * start for attention after its last attempt, as change-request delivery does. A started run, or
 * one made already, clears its pending start and lets that workflow's next one for the entity
 * through; a start marked for attention lets it through too.
 */
@Slf4j
public final class PendingStartRetrier implements TimedConsumer {
  public static final ConsumerKey KEY = new ConsumerKey("system.workflowPendingStarts");
  private static final int MOST_ATTEMPTS = 5;
  private static final Duration INTERVAL = Duration.ofSeconds(5);
  private static final int BATCH = 50;
  private static final long FIRST_DELAY_MILLIS = 5_000;

  private final PendingStarts pending;
  private final WorkflowStarter starter;

  public PendingStartRetrier(PendingStarts pending, WorkflowStarter starter) {
    this.pending = pending;
    this.starter = starter;
  }

  @Override
  public ConsumerKey key() {
    return KEY;
  }

  @Override
  public Priority priority() {
    return Priority.SYSTEM;
  }

  @Override
  public Duration interval() {
    return INTERVAL;
  }

  @Override
  public TurnResult run(TimedTurn turn) {
    List<PendingStarts.PendingStart> due = pending.due(BATCH);
    for (int i = 0; i < due.size() && !turn.shouldStop(); i++) {
      retry(due.get(i));
    }
    PendingStartGauges.pending(pending.countsByStatus());
    return new TurnResult.CaughtUp(Duration.ZERO);
  }

  private void retry(PendingStarts.PendingStart start) {
    try {
      WorkflowStarter.Outcome outcome = starter.start(start.start());
      // A suspended workflow keeps its start until it resumes; a workflow that is gone takes none.
      if (outcome == WorkflowStarter.Outcome.SUSPENDED) {
        pending.retryLater(start.start().runId(), start.attempts(), delay(start.attempts()), null);
      } else {
        pending.started(start.start().runId());
      }
    } catch (RuntimeException failed) {
      failedAgain(start, failed);
    }
  }

  private void failedAgain(PendingStarts.PendingStart start, RuntimeException failed) {
    int attempts = start.attempts() + 1;
    String error = String.valueOf(failed.getMessage());
    LOG.warn("Pending start {} failed on attempt {}", start.start().runId(), attempts, failed);
    if (attempts >= MOST_ATTEMPTS) {
      pending.needsAttention(start.start().runId(), attempts, error);
    } else {
      pending.retryLater(start.start().runId(), attempts, delay(attempts), error);
    }
  }

  // Doubles from five seconds. A due start has made fewer than MOST_ATTEMPTS attempts, since the
  // last one marks it for attention, so the longest wait is the one before the fifth attempt, 80 s.
  private static long delay(int attempts) {
    return FIRST_DELAY_MILLIS << attempts;
  }
}
