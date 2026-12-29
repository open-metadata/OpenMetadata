package org.openmetadata.service.governance.workflows.elements.nodes.userTask.impl;

import static org.openmetadata.service.governance.workflows.Workflow.RELATED_ENTITY_VARIABLE;

import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.flowable.common.engine.api.delegate.Expression;
import org.flowable.engine.delegate.DelegateExecution;
import org.flowable.engine.delegate.JavaDelegate;
import org.openmetadata.schema.governance.workflows.AutomaticApprovalReason;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.governance.approval.ApprovalDecisionService;
import org.openmetadata.service.governance.approval.ChangeRequestRun;
import org.openmetadata.service.governance.workflows.AIAssetApprovalWorkflow;
import org.openmetadata.service.governance.workflows.Workflow;
import org.openmetadata.service.governance.workflows.WorkflowHandler;
import org.openmetadata.service.governance.workflows.WorkflowVariableHandler;
import org.openmetadata.service.governance.workflows.WorkflowVariableHandler.InputNamespaces;
import org.openmetadata.service.governance.workflows.elements.nodes.userTask.CreateTask;
import org.openmetadata.service.resources.feeds.MessageParser;

@Slf4j
public class AutoApproveServiceTaskImpl implements JavaDelegate {
  private Expression inputNamespaceMapExpr;

  @Override
  public void execute(DelegateExecution execution) {
    WorkflowVariableHandler varHandler = new WorkflowVariableHandler(execution);

    Boolean submitterIsReviewer = (Boolean) execution.getVariable("submitterIsReviewer");
    String autoApprovalReason;

    if (Boolean.TRUE.equals(submitterIsReviewer)) {
      autoApprovalReason = "Submitter is a reviewer";
      LOG.info(
          "Auto-approving task in process instance {} because submitter is a reviewer.",
          execution.getProcessInstanceId());
    } else {
      autoApprovalReason = "No reviewers configured";
      LOG.info(
          "Auto-approving task in process instance {} due to no assignees/reviewers configured.",
          execution.getProcessInstanceId());
    }

    Optional<ChangeRequestRun> changeRequest = ChangeRequestRun.from(varHandler);
    // A change request that no one but its requester can review is approved by the workflow; the
    // decision is recorded so Commit publishes it. Its run never created a task to close, and
    // closing by entity would close other requesters' review tasks on the same asset.
    if (changeRequest.isPresent() && !Boolean.TRUE.equals(submitterIsReviewer)) {
      ApprovalDecisionService.recordAutomaticApproval(
          changeRequest.get().changeRequestId(), changeRequest.get().revisionNumber());
    }

    if (inputNamespaceMapExpr != null && changeRequest.isEmpty()) {
      try {
        InputNamespaces inputNamespaces = InputNamespaces.from(inputNamespaceMapExpr, execution);
        String entityInfo =
            (String)
                varHandler.getNamespacedVariable(
                    inputNamespaces.namespaceFor(RELATED_ENTITY_VARIABLE), RELATED_ENTITY_VARIABLE);

        if (entityInfo != null) {
          final var link = MessageParser.EntityLink.parse(entityInfo);
          CreateTask.supersedePriorEventApprovals(
              execution,
              varHandler.getRelatedEntity(link, "", Include.NON_DELETED).getEntityReference());
        }

        LOG.info("Auto-approved entity: {}", entityInfo);
      } catch (Exception e) {
        LOG.debug("Could not process entity for auto-approval: {}", e.getMessage());
      }
    }

    if (varHandler.getNodeVariable(AIAssetApprovalWorkflow.REVIEWED_SKILL) != null) {
      varHandler.setNodeVariable(AIAssetApprovalWorkflow.REVIEWED_SKILL, null);
    }
    varHandler.setNodeVariable("result", resolvePositiveResult(execution));
    varHandler.setNodeVariable("autoApprovalReason", autoApprovalReason);
    ApprovalOutcomeRecorder.recordAutomatic(
        execution.getProcessInstanceBusinessKey(),
        varHandler.getNodeNamespace(),
        Boolean.TRUE.equals(submitterIsReviewer)
            ? AutomaticApprovalReason.SUBMITTER_IS_REVIEWER
            : AutomaticApprovalReason.NO_ASSIGNEES);
  }

  /**
   * Pick the condition string that matches the outbound flow the enclosing user-approval
   * subprocess uses for a positive outcome. Post-Task-V2 seeds use {@code "approve"}; legacy
   * Flowable process definitions still in flight use {@code "true"}. Default to {@code "approve"}
   * when BPMN inspection fails so freshly deployed workflows continue to auto-approve.
   */
  private Object resolvePositiveResult(DelegateExecution execution) {
    Object result = Workflow.APPROVE_CONDITION;
    String subProcessId = extractSubProcessId(execution.getCurrentActivityId());
    if (subProcessId != null) {
      String scheme =
          WorkflowHandler.getInstance()
              .getExpectedResultForSubprocess(
                  execution.getProcessDefinitionId(), subProcessId, true);
      if (scheme != null) {
        result = scheme;
      }
    }
    return result;
  }

  private String extractSubProcessId(String activityId) {
    String subProcessId = null;
    if (activityId != null) {
      int dot = activityId.indexOf('.');
      subProcessId = dot > 0 ? activityId.substring(0, dot) : activityId;
    }
    return subProcessId;
  }
}
