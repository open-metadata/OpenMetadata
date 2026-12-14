package org.openmetadata.service.governance.workflows.trigger;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.openmetadata.service.events.consumer.api.TurnTransaction;

/**
 * Starts that failed their quick retries, kept until they are made. While a workflow has one for
 * an entity, its later starts for that entity wait behind it here, so a workflow's runs of an
 * entity start in the order of its events; other workflows of the entity go on. A start is retried
 * with backoff and, after its last attempt, waits for attention and holds nothing back any more.
 */
public interface PendingStarts {
  /** A start waiting to be made, with the offset of its event. */
  record PendingStart(
      WorkflowStart start, long eventOffset, int attempts, String status, String lastError) {}

  String PENDING = "PENDING";
  String ATTENTION = "ATTENTION";

  /** A workflow whose starts for an entity wait behind an earlier one. */
  record Held(UUID entityId, String workflowKey) {}

  /** Records a start in the dispatcher's commit, with the position that passes its event. */
  void add(TurnTransaction tx, WorkflowStart start, long eventOffset, String error);

  /** The workflows of {@code entityIds} that have a pending start not waiting for attention. */
  Set<Held> held(Collection<UUID> entityIds);

  /** The oldest pending start of each workflow and entity whose next attempt is due. */
  List<PendingStart> due(int limit);

  /** How many starts wait in each status; a status no start is in is absent. */
  Map<String, Long> countsByStatus();

  void started(UUID runId);

  void retryLater(UUID runId, int attempts, long delayMillis, String error);

  void needsAttention(UUID runId, int attempts, String error);
}
