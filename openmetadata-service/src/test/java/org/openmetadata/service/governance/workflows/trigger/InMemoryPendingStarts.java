package org.openmetadata.service.governance.workflows.trigger;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import org.openmetadata.service.events.consumer.api.TurnTransaction;
import org.openmetadata.service.events.consumer.runtime.fake.InMemoryTurnTransaction;

/**
 * {@link PendingStarts} in memory, keeping the promises {@link PendingStartsContract} pins on the
 * table: one row per run, each workflow and entity's oldest pending start due first, and every
 * time on the store's own clock, which the test moves. A start added in a transaction of the fake
 * database is stored when that transaction commits; in any other, at once.
 */
final class InMemoryPendingStarts implements PendingStarts {
  private final List<PendingStart> rows = new ArrayList<>();
  private final Map<UUID, Long> nextAttemptAt = new HashMap<>();
  private long now = 1_000_000L;

  @Override
  public void add(TurnTransaction tx, WorkflowStart start, long eventOffset, String error) {
    Runnable insert = () -> insertOnce(new PendingStart(start, eventOffset, 0, PENDING, error));
    if (tx instanceof InMemoryTurnTransaction staged) {
      staged.stage(insert);
    } else {
      insert.run();
    }
  }

  @Override
  public synchronized Set<Held> held(Collection<UUID> entityIds) {
    return rows.stream()
        .filter(row -> PENDING.equals(row.status()))
        .filter(row -> entityIds.contains(row.start().entityId()))
        .map(row -> new Held(row.start().entityId(), row.start().workflowKey()))
        .collect(Collectors.toUnmodifiableSet());
  }

  @Override
  public synchronized List<PendingStart> due(int limit) {
    return rows.stream()
        .filter(row -> PENDING.equals(row.status()))
        .filter(row -> nextAttemptAt.getOrDefault(row.start().runId(), 0L) <= now)
        .filter(this::oldestOfItsWorkflow)
        .sorted(Comparator.comparingLong(PendingStart::eventOffset))
        .limit(limit)
        .toList();
  }

  /** Every stored start, oldest event first within each entity, as a test reads the table. */
  synchronized List<PendingStart> all() {
    return rows.stream()
        .sorted(
            Comparator.comparing((PendingStart row) -> row.start().entityId().toString())
                .thenComparingLong(PendingStart::eventOffset))
        .toList();
  }

  @Override
  public synchronized void started(UUID runId) {
    rows.removeIf(row -> row.start().runId().equals(runId));
    nextAttemptAt.remove(runId);
  }

  @Override
  public void retryLater(UUID runId, int attempts, long delayMillis, String error) {
    reschedule(runId, delayMillis, row -> attempted(row, attempts, PENDING, error));
  }

  @Override
  public void needsAttention(UUID runId, int attempts, String error) {
    reschedule(runId, 0, row -> attempted(row, attempts, ATTENTION, error));
  }

  @Override
  public synchronized Map<String, Long> countsByStatus() {
    return rows.stream()
        .collect(Collectors.groupingBy(PendingStart::status, Collectors.counting()));
  }

  /** Moves the store's clock, as time passes on the database. */
  synchronized void advance(Duration duration) {
    now += duration.toMillis();
  }

  /**
   * The stored rows, live, for a test that seeds a row as the table would hold it; a seeded row is
   * due at once.
   */
  List<PendingStart> rows() {
    return rows;
  }

  private synchronized void insertOnce(PendingStart row) {
    UUID runId = row.start().runId();
    if (rows.stream().noneMatch(stored -> stored.start().runId().equals(runId))) {
      rows.add(row);
      nextAttemptAt.put(runId, now);
    }
  }

  private synchronized void reschedule(
      UUID runId, long delayMillis, UnaryOperator<PendingStart> change) {
    rows.replaceAll(row -> row.start().runId().equals(runId) ? change.apply(row) : row);
    nextAttemptAt.computeIfPresent(runId, (id, at) -> now + delayMillis);
  }

  private boolean oldestOfItsWorkflow(PendingStart row) {
    return rows.stream()
            .filter(other -> PENDING.equals(other.status()))
            .filter(other -> other.start().entityId().equals(row.start().entityId()))
            .filter(other -> other.start().workflowKey().equals(row.start().workflowKey()))
            .mapToLong(PendingStart::eventOffset)
            .min()
            .orElseThrow()
        == row.eventOffset();
  }

  private static PendingStart attempted(
      PendingStart row, int attempts, String status, String error) {
    return new PendingStart(row.start(), row.eventOffset(), attempts, status, error);
  }
}
