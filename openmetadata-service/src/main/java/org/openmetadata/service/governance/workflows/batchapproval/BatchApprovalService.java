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
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.TaskComment;
import org.openmetadata.schema.type.TaskEntityStatus;
import org.openmetadata.schema.type.TaskResolution;
import org.openmetadata.schema.type.TaskResolutionType;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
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
   * The main processes of the batches still waiting on a pending item of the task. Closing the task
   * ends those, as closing any approval task ends the processes waiting on it; a batch whose items
   * are all decided has moved on, or will on its recheck, and is left alone.
   */
  public List<String> waitingBatches(UUID taskId) {
    return stores.get().waitingBatchesOf(taskId);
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
    recordComment(task, decision, user);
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
    return BatchApprovalTasks.taskRepository()
        .executeInTransaction(
            () -> {
              List<LockedItem> locked = stores.get().lockForDecision(task.getId(), decision);
              requirePending(locked);
              List<LockedItem> decidable =
                  locked.stream().filter(item -> mayDecide(item.item(), user, admin)).toList();
              if (decidable.isEmpty()) {
                throw new ForbiddenException("You may not decide any of these items");
              }
              Set<String> batches = new LinkedHashSet<>();
              for (LockedItem lockedItem : decidable) {
                stores
                    .get()
                    .save(
                        ItemVotes.vote(
                            lockedItem.item(), user, decision.getDecision(), thresholds));
                batches.add(lockedItem.batchProcessInstanceId());
              }
              return batches;
            });
  }

  // A decided item has released its batch, which may have moved on; a later vote must not change
  // the outcome the batch already acted on.
  private static void requirePending(List<LockedItem> locked) {
    List<String> decided =
        locked.stream()
            .filter(item -> item.item().getStatus() != BatchApprovalItemStatus.Pending)
            .map(item -> item.item().getId().toString())
            .toList();
    if (!decided.isEmpty()) {
      throw new ClientErrorException(
          "These items are already decided: %s".formatted(String.join(", ", decided)),
          Response.Status.CONFLICT);
    }
  }

  // An item no rule assigned to anyone is decided by an admin, as an unassigned approval task is.
  private static boolean mayDecide(BatchApprovalItem item, String user, boolean admin) {
    return admin || listOrEmpty(item.getApprovers()).contains(user);
  }

  // The decision's comment joins the task's comments, where a per-entity approval keeps its own.
  private static void recordComment(Task task, DecideBatchItems decision, String user) {
    if (!nullOrEmpty(decision.getComment()) && !decision.getComment().isBlank()) {
      BatchApprovalTasks.taskRepository()
          .addComment(
              task,
              new TaskComment()
                  .withId(UUID.randomUUID())
                  .withMessage(decision.getComment())
                  .withAuthor(
                      Entity.getEntityReferenceByName(Entity.USER, user, Include.NON_DELETED))
                  .withCreatedAt(System.currentTimeMillis()));
    }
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
