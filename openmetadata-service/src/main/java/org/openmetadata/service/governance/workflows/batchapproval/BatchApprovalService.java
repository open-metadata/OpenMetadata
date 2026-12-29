package org.openmetadata.service.governance.workflows.batchapproval;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.ForbiddenException;
import jakarta.ws.rs.core.Response;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.openmetadata.schema.api.tasks.BatchApprovalSummary;
import org.openmetadata.schema.api.tasks.DecideBatchItems;
import org.openmetadata.schema.entity.tasks.BatchApprovalItem;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.type.BatchApprovalItemStatus;
import org.openmetadata.schema.type.TaskEntityStatus;
import org.openmetadata.schema.type.TaskResolution;
import org.openmetadata.schema.type.TaskResolutionType;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.governance.workflows.WorkflowHandler;
import org.openmetadata.service.governance.workflows.batchapproval.BatchApprovalStore.LockedItem;
import org.openmetadata.service.jdbi3.TaskRepository;

/**
 * Reviewers' decisions on the items of a batch approval task. A decision is taken once the run
 * has added every item, records each reviewer's vote under the items' row locks, wakes the batches
 * left with no pending item, and completes the task when no item is pending.
 */
public final class BatchApprovalService {
  private final Supplier<BatchApprovalStore> stores;

  /** Reads the store on use, since the resource is built before the database is reachable. */
  public BatchApprovalService() {
    this(BatchApprovalStore::fromCollectionDao);
  }

  BatchApprovalService(Supplier<BatchApprovalStore> stores) {
    this.stores = stores;
  }

  public ResultList<BatchApprovalItem> items(
      UUID taskId, BatchApprovalItemStatus status, int offset, int limit) {
    BatchApprovalTasks.find(taskId);
    return new ResultList<>(
        stores.get().page(taskId, status, offset, limit),
        offset,
        limit,
        stores.get().count(taskId, status));
  }

  /**
   * The main processes of the batches that added items to the task. Closing the task ends those
   * still waiting on it, as closing any approval task ends the processes waiting on it.
   */
  public List<String> waitingBatches(UUID taskId) {
    return stores.get().batchesOf(taskId);
  }

  public BatchApprovalSummary summary(UUID taskId) {
    Task task = BatchApprovalTasks.find(taskId);
    return stores.get().summary(taskId, isCollecting(task));
  }

  public BatchApprovalSummary decide(
      UUID taskId, DecideBatchItems decision, String user, boolean admin) {
    Task task = BatchApprovalTasks.find(taskId);
    requireDecidable(task, decision);
    Set<String> wakeable = record(task, decision, user, admin);
    BatchDecisionDelivery.wake(
        wakeable.stream().filter(b -> stores.get().pendingInBatch(b) == 0).toList());
    BatchApprovalSummary summary = stores.get().summary(taskId, false);
    if (summary.getPending() == 0) {
      complete(task, user);
    }
    return summary;
  }

  private void requireDecidable(Task task, DecideBatchItems decision) {
    boolean remaining = Boolean.TRUE.equals(decision.getRemaining());
    if (remaining == !nullOrEmpty(decision.getItemIds())) {
      throw new BadRequestException("Name the items to decide, or set remaining, but not both");
    }
    if (task.getStatus() != TaskEntityStatus.Open || isCollecting(task)) {
      throw new ClientErrorException(
          "The run is still adding entities to this task, or the task is no longer open",
          Response.Status.CONFLICT);
    }
  }

  // Returns the batches whose items this decision changed.
  private Set<String> record(Task task, DecideBatchItems decision, String user, boolean admin) {
    ItemVotes.Thresholds thresholds = BatchApprovalTasks.Payload.of(task).thresholds();
    Set<String> assignees = new LinkedHashSet<>();
    listOrEmpty(task.getAssignees()).forEach(assignee -> assignees.add(assignee.getName()));
    return BatchApprovalTasks.taskRepository()
        .executeInTransaction(
            () -> {
              List<LockedItem> decidable =
                  stores.get().lockForDecision(task.getId(), decision).stream()
                      .filter(locked -> mayDecide(locked.item(), user, admin, assignees))
                      .toList();
              if (decidable.isEmpty()) {
                throw new ForbiddenException("You may not decide any of these items");
              }
              Set<String> batches = new LinkedHashSet<>();
              for (LockedItem locked : decidable) {
                stores
                    .get()
                    .save(ItemVotes.vote(locked.item(), user, decision.getDecision(), thresholds));
                batches.add(locked.batchProcessInstanceId());
              }
              return batches;
            });
  }

  private static boolean mayDecide(
      BatchApprovalItem item, String user, boolean admin, Set<String> assignees) {
    List<String> approvers = listOrEmpty(item.getApprovers());
    return admin || approvers.contains(user) || (approvers.isEmpty() && assignees.contains(user));
  }

  private static boolean isCollecting(Task task) {
    BatchApprovalTasks.Payload payload = BatchApprovalTasks.Payload.of(task);
    return WorkflowHandler.getInstance()
        .isRunAddingBatches(payload.runId(), payload.mainWorkflow());
  }

  private static void complete(Task task, String user) {
    TaskRepository repository = BatchApprovalTasks.taskRepository();
    repository.resolveTask(
        task,
        new TaskResolution()
            .withType(TaskResolutionType.Completed)
            .withResolvedAt(System.currentTimeMillis())
            .withComment("Every entity is decided"),
        user);
  }
}
