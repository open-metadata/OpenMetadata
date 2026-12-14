package org.openmetadata.service.governance.workflows.trigger;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.jdbi.v3.core.Jdbi;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.events.consumer.api.TurnTransaction;

/** {@link PendingStarts} in {@code workflow_pending_start}; the start itself is its JSON column. */
public final class JdbiPendingStarts implements PendingStarts {
  private final Jdbi jdbi;

  public JdbiPendingStarts(Jdbi jdbi) {
    this.jdbi = jdbi;
  }

  /** What a pending start keeps of its start; transient variables are not kept. */
  record StoredStart(String triggerProcessKey, String signal, Map<String, Object> variables) {}

  @Override
  public void add(TurnTransaction tx, WorkflowStart start, long eventOffset, String error) {
    tx.attach(StartsDao.class)
        .insertPending(
            start.runId().toString(),
            start.workflowKey(),
            String.valueOf(start.entityId()),
            eventOffset,
            error,
            JsonUtils.pojoToJson(
                new StoredStart(start.triggerProcessKey(), start.signal(), start.variables())));
  }

  @Override
  public Set<Held> held(Collection<UUID> entityIds) {
    return entityIds.isEmpty()
        ? Set.of()
        : jdbi
            .withExtension(
                StartsDao.class, dao -> dao.held(entityIds.stream().map(UUID::toString).toList()))
            .stream()
            .map(row -> new Held(UUID.fromString(row.entityId()), row.workflowKey()))
            .collect(Collectors.toUnmodifiableSet());
  }

  @Override
  public List<PendingStart> due(int limit) {
    return jdbi.withExtension(StartsDao.class, dao -> dao.due(limit)).stream()
        .map(JdbiPendingStarts::pending)
        .toList();
  }

  @Override
  public Map<String, Long> countsByStatus() {
    return jdbi.withExtension(StartsDao.class, StartsDao::countsByStatus).stream()
        .collect(
            Collectors.toUnmodifiableMap(
                StartsDao.StatusCount::status, StartsDao.StatusCount::starts));
  }

  @Override
  public void started(UUID runId) {
    jdbi.useExtension(StartsDao.class, dao -> dao.deletePending(runId.toString()));
  }

  @Override
  public void retryLater(UUID runId, int attempts, long delayMillis, String error) {
    jdbi.useExtension(
        StartsDao.class,
        dao -> dao.reschedule(runId.toString(), attempts, PENDING, error, delayMillis));
  }

  @Override
  public void needsAttention(UUID runId, int attempts, String error) {
    jdbi.useExtension(
        StartsDao.class, dao -> dao.reschedule(runId.toString(), attempts, ATTENTION, error, 0));
  }

  private static PendingStart pending(StartsDao.PendingRow row) {
    StoredStart stored = JsonUtils.readValue(row.start(), StoredStart.class);
    return new PendingStart(
        new WorkflowStart(
            UUID.fromString(row.runId()),
            row.workflowKey(),
            stored.triggerProcessKey(),
            stored.signal(),
            UUID.fromString(row.entityId()),
            stored.variables() == null ? Map.of() : stored.variables(),
            Map.of()),
        row.eventOffset(),
        row.attempts(),
        row.status(),
        row.lastError());
  }
}
