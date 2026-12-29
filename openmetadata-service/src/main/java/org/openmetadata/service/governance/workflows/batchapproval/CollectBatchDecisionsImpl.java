package org.openmetadata.service.governance.workflows.batchapproval;

import static org.openmetadata.service.governance.workflows.Workflow.ENTITY_LIST_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.RESULT_VARIABLE;

import java.util.ArrayList;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.flowable.common.engine.api.delegate.Expression;
import org.flowable.engine.delegate.DelegateExecution;
import org.flowable.engine.delegate.JavaDelegate;
import org.openmetadata.schema.entity.tasks.BatchApprovalItem;
import org.openmetadata.schema.type.BatchApprovalItemStatus;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.workflows.BatchExecutionPlan;
import org.openmetadata.service.governance.workflows.WorkflowDelegateFailure;
import org.openmetadata.service.governance.workflows.WorkflowVariableHandler;
import org.openmetadata.service.governance.workflows.WorkflowVariableHandler.InputNamespaces;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.impl.BatchEntities;
import org.openmetadata.service.resources.feeds.MessageParser;

/**
 * Reads the decisions on this batch's entities. While any is pending the batch keeps waiting;
 * once all are decided the approved and rejected entities leave on their own edges, as a check's
 * {@code true} and {@code false} entities do: both branches when the node splits the batch, or the
 * continuing outcome's entities when only one edge continues.
 */
@Slf4j
public class CollectBatchDecisionsImpl implements JavaDelegate {
  /** Node variable that is true once every entity of the batch is decided. */
  public static final String DECIDED_VARIABLE = "batchDecided";

  private Expression inputNamespaceMapExpr;
  private Expression batchExecutionExpr;
  private Expression batchSourceExpr;
  private Expression batchBranchesExpr;
  private Expression batchContinuingOutcomeExpr;
  private Expression approveOutcomeExpr;
  private Expression rejectOutcomeExpr;

  @Override
  public void execute(DelegateExecution execution) {
    WorkflowVariableHandler varHandler = new WorkflowVariableHandler(execution);
    try {
      BatchApprovalStore store = BatchApprovalStore.fromCollectionDao();
      String batch = execution.getProcessInstanceId();
      List<BatchApprovalItem> items = store.ofBatch(batch);
      boolean decided = store.pendingInBatch(batch) == 0;
      if (decided) {
        route(nodeOf(execution, varHandler), varHandler, items, execution);
      } else {
        requireTaskOpen(items);
      }
      varHandler.setNodeVariable(DECIDED_VARIABLE, decided);
    } catch (Exception exc) {
      throw WorkflowDelegateFailure.raise(LOG, execution, varHandler, exc);
    }
  }

  // A batch that added its items just as the task was closed is not among the batches the close
  // ended; it ends here, on its recheck, instead of waiting on a task nobody can decide.
  private static void requireTaskOpen(List<BatchApprovalItem> items) {
    if (!items.isEmpty()) {
      BatchApprovalTasks.requireOpen(
          Entity.getEntityOrNull(
              Entity.TASK, items.getFirst().getTaskId(), "", Include.NON_DELETED));
    }
  }

  private BatchEntities.NodeExecution nodeOf(
      DelegateExecution execution, WorkflowVariableHandler varHandler) {
    return new BatchEntities.NodeExecution(
        new BatchEntities.BatchFields(
            batchExecutionExpr, batchContinuingOutcomeExpr, batchSourceExpr, batchBranchesExpr),
        execution,
        varHandler,
        InputNamespaces.from(inputNamespaceMapExpr, execution));
  }

  private void route(
      BatchEntities.NodeExecution node,
      WorkflowVariableHandler varHandler,
      List<BatchApprovalItem> items,
      DelegateExecution execution) {
    List<String> approved = linksWith(items, BatchApprovalItemStatus.Approved);
    List<String> rejected = linksWith(items, BatchApprovalItemStatus.Rejected);
    String approve = (String) approveOutcomeExpr.getValue(execution);
    String reject = (String) rejectOutcomeExpr.getValue(execution);
    String branchPrefix = node.branchPrefix();
    if (StringUtils.isBlank(branchPrefix)) {
      narrow(node, varHandler, approve, reject, approved, rejected);
    } else {
      writeBranch(varHandler, branchPrefix, approve, approved, !approved.isEmpty());
      writeBranch(
          varHandler, branchPrefix, reject, rejected, !rejected.isEmpty() || approved.isEmpty());
    }
  }

  // One edge continues: the batch narrows to its outcome's entities, and the result names the
  // outcome taken, which is the continuing one when it has entities.
  private static void narrow(
      BatchEntities.NodeExecution node,
      WorkflowVariableHandler varHandler,
      String approve,
      String reject,
      List<String> approved,
      List<String> rejected) {
    boolean continuesOnReject = reject.equals(node.continuingOutcome());
    List<String> continuing = continuesOnReject ? rejected : approved;
    String taken = continuing.isEmpty() == continuesOnReject ? approve : reject;
    varHandler.setNamespacedVariable(
        node.batchNamespace(), ENTITY_LIST_VARIABLE, new ArrayList<>(continuing));
    varHandler.setNodeVariable(RESULT_VARIABLE, taken);
  }

  private static void writeBranch(
      WorkflowVariableHandler varHandler,
      String branchPrefix,
      String outcome,
      List<String> entityLinks,
      boolean taken) {
    String namespace = BatchExecutionPlan.branchNamespace(branchPrefix, outcome);
    varHandler.setNamespacedVariable(namespace, ENTITY_LIST_VARIABLE, new ArrayList<>(entityLinks));
    varHandler.setNamespacedVariable(namespace, BatchExecutionPlan.BRANCH_TAKEN_VARIABLE, taken);
  }

  private static List<String> linksWith(
      List<BatchApprovalItem> items, BatchApprovalItemStatus status) {
    return items.stream()
        .filter(item -> item.getStatus() == status)
        .map(
            item ->
                new MessageParser.EntityLink(
                        item.getEntity().getType(), item.getEntity().getFullyQualifiedName())
                    .getLinkString())
        .toList();
  }
}
