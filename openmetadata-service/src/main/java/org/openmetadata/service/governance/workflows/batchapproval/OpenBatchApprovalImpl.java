package org.openmetadata.service.governance.workflows.batchapproval;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.flowable.common.engine.api.delegate.Expression;
import org.flowable.engine.delegate.DelegateExecution;
import org.flowable.engine.delegate.JavaDelegate;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.tasks.BatchApprovalItem;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.schema.type.BatchApprovalItemStatus;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.workflows.WorkflowDelegateFailure;
import org.openmetadata.service.governance.workflows.WorkflowHandler;
import org.openmetadata.service.governance.workflows.WorkflowVariableHandler;
import org.openmetadata.service.governance.workflows.WorkflowVariableHandler.InputNamespaces;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.impl.BatchEntities;
import org.openmetadata.service.governance.workflows.elements.nodes.userTask.impl.AssigneeRule;
import org.openmetadata.service.resources.feeds.MessageParser;
import org.openmetadata.service.tasks.TaskWorkflowLifecycleResolver.WorkflowStartVariables;

/**
 * Adds the entities of this batch to the run's batch approval task, each with the users who may
 * decide it, so the batch can wait for them. Items are keyed by task and entity, so the step run
 * again after a failure adds nothing twice.
 */
@Slf4j
public class OpenBatchApprovalImpl implements JavaDelegate {
  private Expression inputNamespaceMapExpr;
  private Expression batchExecutionExpr;
  private Expression batchSourceExpr;
  private Expression assigneesExpr;
  private Expression approvalThresholdExpr;
  private Expression rejectionThresholdExpr;
  private Expression nodeDisplayNameExpr;

  @Override
  public void execute(DelegateExecution execution) {
    WorkflowVariableHandler varHandler = new WorkflowVariableHandler(execution);
    try {
      BatchEntities.NodeExecution node = nodeOf(execution, varHandler);
      List<String> entityLinks = BatchEntities.read(node).orElse(List.of());
      if (!entityLinks.isEmpty()) {
        open(execution, varHandler.getNodeNamespace(), entityLinks);
      }
    } catch (Exception exc) {
      throw WorkflowDelegateFailure.raise(LOG, execution, varHandler, exc);
    }
  }

  private BatchEntities.NodeExecution nodeOf(
      DelegateExecution execution, WorkflowVariableHandler varHandler) {
    return new BatchEntities.NodeExecution(
        new BatchEntities.BatchFields(batchExecutionExpr, null, batchSourceExpr, null),
        execution,
        varHandler,
        InputNamespaces.from(inputNamespaceMapExpr, execution));
  }

  private void open(DelegateExecution execution, String nodeName, List<String> entityLinks) {
    AssigneeRule rule = AssigneeRule.from(assigneesExpr.getValue(execution));
    boolean ownersAssignable = isOwnerAutoAssignmentEnabled(execution);
    String mainWorkflow =
        WorkflowHandler.getProcessDefinitionKeyFromId(execution.getProcessDefinitionId());
    BatchApprovalTasks.Payload payload = payloadOf(execution, nodeName, mainWorkflow);
    UUID taskId = BatchApprovalIds.taskId(payload.runId(), nodeName);
    List<BatchApprovalItem> items = new ArrayList<>();
    Set<String> approvers = new LinkedHashSet<>();
    for (String entityLink : entityLinks) {
      BatchApprovalItem item = itemOf(taskId, entityLink, rule, ownersAssignable);
      approvers.addAll(item.getApprovers());
      items.add(item);
    }
    // Items approved at once need no one, so a batch made only of them opens no task.
    if (items.stream().anyMatch(item -> item.getStatus() == BatchApprovalItemStatus.Pending)) {
      BatchApprovalTasks.open(payload, List.copyOf(approvers));
    }
    BatchApprovalStore store = BatchApprovalStore.fromCollectionDao();
    items.forEach(item -> store.add(item, execution.getProcessInstanceId()));
    LOG.info(
        "[BatchApproval] Batch {} of run {} added {} entities to task {}",
        execution.getProcessInstanceId(),
        payload.runId(),
        items.size(),
        taskId);
  }

  private BatchApprovalTasks.Payload payloadOf(
      DelegateExecution execution, String nodeName, String mainWorkflow) {
    WorkflowDefinition workflow = BatchApprovalTasks.workflowDefinition(mainWorkflow);
    return new BatchApprovalTasks.Payload(
        workflow.getEntityReference(),
        execution.getProcessInstanceBusinessKey(),
        nodeName,
        (String) nodeDisplayNameExpr.getValue(execution),
        mainWorkflow,
        Integer.parseInt((String) approvalThresholdExpr.getValue(execution)),
        Integer.parseInt((String) rejectionThresholdExpr.getValue(execution)));
  }

  // Unset means on, as for the per-entity approval: only a workflow that turned owner
  // auto-assignment off skips owners.
  private static boolean isOwnerAutoAssignmentEnabled(DelegateExecution execution) {
    return !Boolean.FALSE.equals(execution.getVariable(WorkflowStartVariables.AUTO_ASSIGN_OWNERS));
  }

  private static BatchApprovalItem itemOf(
      UUID taskId, String entityLink, AssigneeRule rule, boolean ownersAssignable) {
    MessageParser.EntityLink link = MessageParser.EntityLink.parse(entityLink);
    EntityInterface<?> entity = Entity.getEntity(link, "", Include.NON_DELETED);
    ItemApprovers.Resolution resolution = ItemApprovers.of(link, rule, ownersAssignable);
    return new BatchApprovalItem()
        .withId(BatchApprovalIds.itemId(taskId, entity.getId()))
        .withTaskId(taskId)
        .withEntity(entity.getEntityReference())
        .withStatus(
            resolution.approvedAtOnce()
                ? BatchApprovalItemStatus.Approved
                : BatchApprovalItemStatus.Pending)
        .withApprovers(resolution.approvers())
        .withApprovals(List.of())
        .withRejections(List.of());
  }
}
