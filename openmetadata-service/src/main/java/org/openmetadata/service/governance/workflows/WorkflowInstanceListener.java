package org.openmetadata.service.governance.workflows;

import static org.openmetadata.service.governance.workflows.WorkflowHandler.getProcessDefinitionKeyFromId;

import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.flowable.engine.delegate.DelegateExecution;
import org.flowable.engine.delegate.ExecutionListener;
import org.openmetadata.schema.governance.workflows.WorkflowInstance;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.workflows.elements.TriggerFactory;
import org.openmetadata.service.jdbi3.UnitOfWork;
import org.openmetadata.service.jdbi3.WorkflowInstanceRepository;

@Slf4j
public class WorkflowInstanceListener implements ExecutionListener {

  private static final String STATUS_VARIABLE_KEY = "status";

  /** Set on a trigger run that started while its workflow was suspended; such a run starts nothing. */
  public static final String SUSPENDED_START_VARIABLE = "startedWhileSuspended";

  @Override
  public void notify(DelegateExecution execution) {
    String workflowName = getProcessDefinitionKeyFromId(execution.getProcessDefinitionId());
    String processInstanceId = execution.getProcessInstanceId();
    String eventName = execution.getEventName();

    WorkflowInstanceRepository workflowInstanceRepository = null;
    try {
      final WorkflowInstanceRepository instances =
          (WorkflowInstanceRepository)
              Entity.getEntityTimeSeriesRepository(Entity.WORKFLOW_INSTANCE);
      workflowInstanceRepository = instances;

      switch (eventName) {
        case "start" -> {
          LOG.debug(
              "[WORKFLOW_INSTANCE_START] Workflow: {}, ProcessInstance: {} - Creating workflow instance record",
              workflowName,
              processInstanceId);
          if (startsNoRun(workflowName)) {
            execution.setVariable(SUSPENDED_START_VARIABLE, true);
          } else {
            UnitOfWork.isolated(() -> addWorkflowInstance(execution, instances));
          }
        }
        case "end" -> {
          LOG.debug(
              "[WORKFLOW_INSTANCE_END] Workflow: {}, ProcessInstance: {} - Updating workflow instance status",
              workflowName,
              processInstanceId);
          if (!Boolean.TRUE.equals(execution.getVariable(SUSPENDED_START_VARIABLE))) {
            UnitOfWork.isolated(() -> updateWorkflowInstance(execution, instances));
          }
        }
        default -> LOG.debug(
            "[WORKFLOW_INSTANCE_EVENT] Workflow: {}, ProcessInstance: {} - Unsupported event: {}",
            workflowName,
            processInstanceId,
            eventName);
      }
    } catch (Exception exc) {
      LOG.warn(
          "[WORKFLOW_INSTANCE_ERROR] Workflow: {}, ProcessInstance: {}, Event: {}: {}",
          workflowName,
          processInstanceId,
          eventName,
          exc.getMessage());

      final WorkflowInstanceRepository instances = workflowInstanceRepository;
      if ("end".equals(eventName) && instances != null) {
        try {
          String businessKey = execution.getProcessInstanceBusinessKey();
          if (businessKey != null && !businessKey.isEmpty()) {
            UUID workflowInstanceId = UUID.fromString(businessKey);
            java.util.Map<String, Object> errorVariables = new java.util.HashMap<>();
            errorVariables.put(
                STATUS_VARIABLE_KEY, WorkflowInstance.WorkflowStatus.FAILURE.value());
            errorVariables.put("error", exc.getMessage());
            errorVariables.put("errorClass", exc.getClass().getSimpleName());
            UnitOfWork.isolated(
                () ->
                    instances.recordProcessEnd(
                        workflowInstanceId, System.currentTimeMillis(), errorVariables));
            LOG.debug(
                "[WORKFLOW_INSTANCE_FAILED] Workflow: {}, InstanceId: {}",
                workflowName,
                workflowInstanceId);
          } else {
            LOG.warn(
                "[WORKFLOW_INSTANCE_NO_KEY] Workflow: {}, ProcessInstance: {}",
                workflowName,
                processInstanceId);
          }
        } catch (Exception updateExc) {
          LOG.warn(
              "[WORKFLOW_INSTANCE_DB_ERROR] Workflow: {}, ProcessInstance: {}: {}",
              workflowName,
              processInstanceId,
              updateExc.getMessage());
        }
      }
    }
  }

  // The trigger stays active while its workflow is suspended, so an event or a timer still starts a
  // trigger run; the run starts nothing and is not recorded as a run of the workflow
  // (ADR:2026-12-03-a-suspended-workflow-finishes-the-runs-it-already-started).
  private static boolean startsNoRun(String triggerProcessKey) {
    String mainWorkflow =
        TriggerFactory.getMainWorkflowDefinitionNameFromTriggerProcess(triggerProcessKey);
    return !mainWorkflow.equals(triggerProcessKey) && WorkflowHandler.stopsNewRuns(mainWorkflow);
  }

  private void updateBusinessKey(String processInstanceId) {
    UUID workflowInstanceBusinessKey = UUID.randomUUID();
    WorkflowHandler.getInstance().updateBusinessKey(processInstanceId, workflowInstanceBusinessKey);
  }

  static boolean isUuid(String value) {
    boolean valid = false;
    if (value != null && !value.isBlank()) {
      try {
        UUID.fromString(value);
        valid = true;
      } catch (IllegalArgumentException ignored) {
        // fall through, valid stays false
      }
    }
    return valid;
  }

  private void addWorkflowInstance(
      DelegateExecution execution, WorkflowInstanceRepository workflowInstanceRepository) {
    String processKey = getProcessDefinitionKeyFromId(execution.getProcessDefinitionId());
    String workflowDefinitionName = getMainWorkflowDefinitionNameFromTrigger(processKey);
    if (workflowDefinitionName.equals(processKey)) {
      LOG.debug(
          "[WORKFLOW_INSTANCE_SKIP] ProcessInstance: {} - process key '{}' is not an OM trigger workflow, skipping",
          execution.getProcessInstanceId(),
          processKey);
      return;
    }
    // Preserve caller-supplied businessKey when it is a valid UUID; otherwise assign a
    // fresh WorkflowInstance UUID. Guarantees the field UUID.fromString parses below.
    String existingBusinessKey = execution.getProcessInstanceBusinessKey();
    if (!isUuid(existingBusinessKey)) {
      updateBusinessKey(execution.getProcessInstanceId());
    }
    UUID workflowInstanceId = UUID.fromString(execution.getProcessInstanceBusinessKey());

    workflowInstanceRepository.addNewWorkflowInstance(
        workflowDefinitionName,
        workflowInstanceId,
        System.currentTimeMillis(),
        execution.getVariables());
    LOG.debug(
        "[WORKFLOW_INSTANCE_CREATED] Workflow: {}, InstanceId: {}, ProcessInstance: {} - Workflow instance record created successfully",
        workflowDefinitionName,
        workflowInstanceId,
        execution.getProcessInstanceId());
  }

  private void updateWorkflowInstance(
      DelegateExecution execution, WorkflowInstanceRepository workflowInstanceRepository) {
    String processKey = getProcessDefinitionKeyFromId(execution.getProcessDefinitionId());
    String workflowDefinitionName = getMainWorkflowDefinitionNameFromTrigger(processKey);
    if (workflowDefinitionName.equals(processKey)) {
      LOG.debug(
          "[WORKFLOW_INSTANCE_SKIP] ProcessInstance: {} - process key '{}' is not an OM trigger workflow, skipping",
          execution.getProcessInstanceId(),
          processKey);
      return;
    }
    UUID workflowInstanceId = UUID.fromString(execution.getProcessInstanceBusinessKey());

    // Capture all variables including any failure indicators
    java.util.Map<String, Object> variables = new java.util.HashMap<>(execution.getVariables());

    WorkflowInstance.WorkflowStatus status = computeFinalStatus(variables);
    variables.put(STATUS_VARIABLE_KEY, status.value());
    workflowInstanceRepository.recordProcessEnd(
        workflowInstanceId, System.currentTimeMillis(), variables);
    LOG.debug(
        "[WORKFLOW_INSTANCE_COMPLETED] Workflow: {}, InstanceId: {}, Status: {}",
        workflowDefinitionName,
        workflowInstanceId,
        status);
  }

  private WorkflowInstance.WorkflowStatus computeFinalStatus(
      java.util.Map<String, Object> variables) {
    WorkflowInstance.WorkflowStatus status = WorkflowInstance.WorkflowStatus.FINISHED;
    if (Boolean.TRUE.equals(variables.get(Workflow.FAILURE_VARIABLE))) {
      status = WorkflowInstance.WorkflowStatus.FAILURE;
    } else if (variables.containsKey(Workflow.EXCEPTION_VARIABLE)
        && variables.get(Workflow.EXCEPTION_VARIABLE) != null) {
      status = WorkflowInstance.WorkflowStatus.EXCEPTION;
    }
    return status;
  }

  private String getMainWorkflowDefinitionNameFromTrigger(String triggerWorkflowDefinitionName) {
    // Handle PeriodicBatchEntityTrigger format: WorkflowNameTrigger-entityType
    // Remove both the "Trigger" suffix and any entity type suffix
    String withoutTrigger = triggerWorkflowDefinitionName.replaceFirst("Trigger(-.*)?$", "");

    // If that didn't work, try just removing "Trigger" at the end
    if (withoutTrigger.equals(triggerWorkflowDefinitionName)) {
      withoutTrigger = triggerWorkflowDefinitionName.replaceFirst("Trigger$", "");
    }

    return withoutTrigger;
  }
}
