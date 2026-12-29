package org.openmetadata.service.governance.workflows.batchapproval;

import java.util.List;
import java.util.UUID;
import org.openmetadata.schema.api.tasks.BatchApprovalSummary;
import org.openmetadata.schema.api.tasks.DecideBatchItems;
import org.openmetadata.schema.entity.tasks.BatchApprovalItem;
import org.openmetadata.schema.type.BatchApprovalItemStatus;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.GovernanceDAOs.BatchApprovalItemDAO;
import org.openmetadata.service.jdbi3.GovernanceDAOs.BatchApprovalItemRow;

/** The items of batch approval tasks in {@code workflow_batch_approval_item}. */
final class BatchApprovalStore {
  private final BatchApprovalItemDAO dao;

  BatchApprovalStore(BatchApprovalItemDAO dao) {
    this.dao = dao;
  }

  static BatchApprovalStore fromCollectionDao() {
    return new BatchApprovalStore(Entity.getCollectionDAO().batchApprovalItemDAO());
  }

  /** An item waiting with the batch process that waits for its decision. */
  record LockedItem(String batchProcessInstanceId, BatchApprovalItem item) {}

  void add(BatchApprovalItem item, String batchProcessInstanceId) {
    dao.insert(
        item.getId().toString(),
        item.getTaskId().toString(),
        batchProcessInstanceId,
        item.getEntity().getId().toString(),
        item.getStatus().value(),
        JsonUtils.pojoToJson(item));
  }

  List<BatchApprovalItem> page(UUID taskId, BatchApprovalItemStatus status, int offset, int limit) {
    List<String> rows =
        status == null
            ? dao.listByTask(taskId.toString(), limit, offset)
            : dao.listByTaskAndStatus(taskId.toString(), status.value(), limit, offset);
    return rows.stream().map(BatchApprovalStore::itemOf).toList();
  }

  int count(UUID taskId, BatchApprovalItemStatus status) {
    return status == null
        ? dao.countByTask(taskId.toString())
        : dao.countByTaskAndStatus(taskId.toString(), status.value());
  }

  BatchApprovalSummary summary(UUID taskId, boolean collecting) {
    return new BatchApprovalSummary()
        .withPending(count(taskId, BatchApprovalItemStatus.Pending))
        .withApproved(count(taskId, BatchApprovalItemStatus.Approved))
        .withRejected(count(taskId, BatchApprovalItemStatus.Rejected))
        .withCollecting(collecting);
  }

  /** The items a decision names, or every pending item, locked until the transaction ends. */
  List<LockedItem> lockForDecision(UUID taskId, DecideBatchItems decision) {
    List<BatchApprovalItemRow> rows =
        Boolean.TRUE.equals(decision.getRemaining())
            ? dao.lockByStatus(taskId.toString(), BatchApprovalItemStatus.Pending.value())
            : dao.lockByIds(
                taskId.toString(), decision.getItemIds().stream().map(UUID::toString).toList());
    return rows.stream()
        .map(row -> new LockedItem(row.batchProcessInstanceId(), itemOf(row.json())))
        .toList();
  }

  void save(BatchApprovalItem item) {
    dao.update(item.getId().toString(), item.getStatus().value(), JsonUtils.pojoToJson(item));
  }

  List<BatchApprovalItem> ofBatch(String batchProcessInstanceId) {
    return dao.listByBatch(batchProcessInstanceId).stream()
        .map(BatchApprovalStore::itemOf)
        .toList();
  }

  /** The batches of the task that still wait on at least one pending item. */
  List<String> waitingBatchesOf(UUID taskId) {
    return dao.listBatchesOfTaskWithStatus(
        taskId.toString(), BatchApprovalItemStatus.Pending.value());
  }

  int pendingInBatch(String batchProcessInstanceId) {
    return dao.countByBatchAndStatus(
        batchProcessInstanceId, BatchApprovalItemStatus.Pending.value());
  }

  private static BatchApprovalItem itemOf(String json) {
    return JsonUtils.readValue(json, BatchApprovalItem.class);
  }
}
