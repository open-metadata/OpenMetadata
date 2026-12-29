package org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.impl;

import static org.openmetadata.service.governance.workflows.Workflow.EXCEPTION_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.RELATED_ENTITY_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.UPDATED_BY_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.WORKFLOW_RUNTIME_EXCEPTION;
import static org.openmetadata.service.governance.workflows.WorkflowHandler.getProcessDefinitionKeyFromId;

import jakarta.json.JsonPatch;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.flowable.common.engine.api.delegate.Expression;
import org.flowable.engine.delegate.BpmnError;
import org.flowable.engine.delegate.DelegateExecution;
import org.flowable.engine.delegate.JavaDelegate;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.workflows.WorkflowEventConsumer;
import org.openmetadata.service.governance.workflows.WorkflowVariableHandler;
import org.openmetadata.service.governance.workflows.WorkflowVariableHandler.InputNamespaces;
import org.openmetadata.service.governance.workflows.elements.nodes.userTask.CreateTask;
import org.openmetadata.service.jdbi3.GlossaryTermRepository;
import org.openmetadata.service.resources.feeds.MessageParser;

@Deprecated
@Slf4j
public class SetGlossaryTermStatusImpl implements JavaDelegate {
  private Expression statusExpr;
  private Expression inputNamespaceMapExpr;
  private Expression batchExecutionExpr;

  @Override
  public void execute(DelegateExecution execution) {
    WorkflowVariableHandler varHandler = new WorkflowVariableHandler(execution);
    try {
      InputNamespaces inputNamespaces = InputNamespaces.from(inputNamespaceMapExpr, execution);
      String status = (String) statusExpr.getValue(execution);
      String user =
          Optional.ofNullable(
                  (String)
                      varHandler.getNamespacedVariable(
                          inputNamespaces.namespaceFor(UPDATED_BY_VARIABLE), UPDATED_BY_VARIABLE))
              .orElse("governance-bot");
      BatchEntities.applyAction(
          new BatchEntities.NodeExecution(
              batchExecutionExpr, execution, varHandler, inputNamespaces),
          entityLink -> setStatus(execution, entityLink, user, status),
          () ->
              setStatus(
                  execution,
                  (String)
                      varHandler.getNamespacedVariable(
                          inputNamespaces.namespaceFor(RELATED_ENTITY_VARIABLE),
                          RELATED_ENTITY_VARIABLE),
                  user,
                  status));
    } catch (BpmnError batchFailure) {
      // Raised by a batch the action failed on entirely, after it recorded the per-entity summary
      // and the first cause in global_exception.
      throw batchFailure;
    } catch (Exception exc) {
      LOG.error(
          "[{}] Failure: ", getProcessDefinitionKeyFromId(execution.getProcessDefinitionId()), exc);
      varHandler.setGlobalVariable(EXCEPTION_VARIABLE, ExceptionUtils.getStackTrace(exc));
      throw new BpmnError(WORKFLOW_RUNTIME_EXCEPTION, exc.getMessage());
    }
  }

  private void setStatus(
      DelegateExecution execution, String entityLinkValue, String user, String status) {
    MessageParser.EntityLink entityLink = MessageParser.EntityLink.parse(entityLinkValue);
    GlossaryTerm glossaryTerm = Entity.getEntity(entityLink, "", Include.ALL);
    setStatus(execution, glossaryTerm, user, status);
  }

  private void setStatus(
      DelegateExecution execution, GlossaryTerm glossaryTerm, String user, String status) {
    EntityStatus newStatus = EntityStatus.fromValue(status);
    final EntityStatus previousStatus = glossaryTerm.getEntityStatus();
    if (newStatus != previousStatus) {
      String originalJson = JsonUtils.pojoToJson(glossaryTerm);

      glossaryTerm.setEntityStatus(newStatus);
      String updatedJson = JsonUtils.pojoToJson(glossaryTerm);

      JsonPatch patch = JsonUtils.getJsonPatch(originalJson, updatedJson);

      GlossaryTermRepository entityRepository =
          (GlossaryTermRepository) Entity.getEntityRepository(Entity.GLOSSARY_TERM);
      entityRepository.patch(
          null, glossaryTerm.getId(), user, patch, null, WorkflowEventConsumer.GOVERNANCE_BOT);
      if (entityRepository.endsStatusReview(previousStatus, newStatus)) {
        CreateTask.supersedePriorEventApprovals(execution, glossaryTerm.getEntityReference());
      }
    }
  }
}
