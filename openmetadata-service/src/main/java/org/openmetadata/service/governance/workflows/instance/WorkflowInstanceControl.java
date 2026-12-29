package org.openmetadata.service.governance.workflows.instance;

import static org.openmetadata.service.governance.workflows.Workflow.GLOBAL_NAMESPACE;
import static org.openmetadata.service.governance.workflows.Workflow.RELATED_ENTITY_ID_VARIABLE;
import static org.openmetadata.service.governance.workflows.WorkflowHandler.POLICY_AGENT_RESULT_MESSAGE;
import static org.openmetadata.service.governance.workflows.WorkflowVariableHandler.getNamespacedVariableName;
import static org.openmetadata.service.governance.workflows.elements.TriggerFactory.getTriggerWorkflowId;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.StringJoiner;
import java.util.UUID;
import org.flowable.common.engine.api.FlowableException;
import org.flowable.common.engine.api.FlowableObjectNotFoundException;
import org.flowable.engine.HistoryService;
import org.flowable.engine.RepositoryService;
import org.flowable.engine.RuntimeService;
import org.flowable.engine.history.HistoricProcessInstance;
import org.flowable.engine.repository.ProcessDefinition;
import org.flowable.engine.runtime.Execution;
import org.flowable.engine.runtime.NativeProcessInstanceQuery;
import org.flowable.engine.runtime.ProcessInstance;
import org.flowable.task.api.Task;
import org.openmetadata.schema.governance.workflows.WorkflowInstance;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.approval.ChangeRequestService;
import org.openmetadata.service.governance.workflows.WorkflowEventConsumer;
import org.openmetadata.service.governance.workflows.WorkflowHandler;
import org.openmetadata.service.governance.workflows.WorkflowSignalDispatcher;
import org.openmetadata.service.governance.workflows.WorkflowTaskCloser;
import org.openmetadata.service.governance.workflows.elements.triggers.PeriodicBatchEntityTrigger;
import org.openmetadata.service.governance.workflows.engine.ProcessEngineAccess;
import org.openmetadata.service.governance.workflows.task.FlowableTaskLookup;
import org.openmetadata.service.jdbi3.TaskRepository;
import org.openmetadata.service.jdbi3.WorkflowInstanceRepository;
import org.openmetadata.service.jdbi3.WorkflowInstanceStateRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Ends, cancels, suspends and resumes running workflows and their process instances. */
public class WorkflowInstanceControl {
  // Logs under WorkflowHandler's category, so log routing and DEBUG toggles set for it still apply.
  private static final Logger LOG = LoggerFactory.getLogger(WorkflowHandler.class);

  // Max entity ids per native lookup when cancelling running instances during a bulk hard-delete.
  // Keeps the IN list inside driver parameter limits (Postgres caps at 32767 bind params).
  private static final int CANCEL_BATCH_SIZE = 100;

  /** Message a batch waits on at a batch approval node until its entities are decided. */
  public static final String BATCH_DECISION_MESSAGE = "batchApprovalDecided";

  private static final String STEP_ROLLED_BACK =
      "The workflow step that opened this task was rolled back";

  private final ProcessEngineAccess engine;
  private final FlowableTaskLookup taskLookup;

  public WorkflowInstanceControl(ProcessEngineAccess engine, FlowableTaskLookup taskLookup) {
    this.engine = engine;
    this.taskLookup = taskLookup;
  }

  public void terminateTaskProcessInstance(UUID customTaskId, String reason) {
    RuntimeService runtimeService = engine.current().getRuntimeService();
    try {
      List<Task> tasks = taskLookup.findFlowableTasks(customTaskId);
      for (Task task : tasks) {
        terminateTask(runtimeService, task, customTaskId);
      }
    } catch (FlowableObjectNotFoundException ex) {
      LOG.debug("Flowable Task for Task ID {} not found.", customTaskId);
    }
  }

  /**
   * Cancel every running MainWorkflow process instance whose relatedEntityId variable matches
   * the given entity id. Called from EntityRepository.hardDelete so downstream nodes do not
   * hit EntityNotFoundException on an entity that no longer exists.
   */
  public void cancelInstancesForEntity(UUID entityId, String reason) {
    if (entityId != null) {
      cancelInstancesForEntities(List.of(entityId), reason);
    }
  }

  /**
   * Batch variant of {@link #cancelInstancesForEntity}. The count() gate short-circuits when the
   * engine has zero running instances, which is the common case on tenants that don't use
   * governance workflows.
   *
   * <p>One native {@code IN} lookup per chunk: Flowable's {@code or().variableValueEquals(...)}
   * emits one EXISTS per id, which Postgres plans as a hashed subplan over all of ACT_RU_VARIABLE,
   * so at ~10k running instances a 100-id chunk took 15-18s on Postgres and MySQL alike.
   */
  public void cancelInstancesForEntities(Collection<UUID> entityIds, String reason) {
    if (entityIds == null || entityIds.isEmpty()) {
      return;
    }
    RuntimeService runtimeService = engine.current().getRuntimeService();
    if (runtimeService.createProcessInstanceQuery().count() == 0) {
      return;
    }
    String namespacedVar = getNamespacedVariableName(GLOBAL_NAMESPACE, RELATED_ENTITY_ID_VARIABLE);
    List<UUID> ids = new ArrayList<>(entityIds.size());
    for (UUID id : entityIds) {
      if (id != null) {
        ids.add(id);
      }
    }
    for (int i = 0; i < ids.size(); i += CANCEL_BATCH_SIZE) {
      List<UUID> subChunk = ids.subList(i, Math.min(i + CANCEL_BATCH_SIZE, ids.size()));
      List<ProcessInstance> instances =
          findProcessInstancesByVariable(runtimeService, namespacedVar, subChunk);
      for (ProcessInstance pi : instances) {
        endWorkflowInstanceForBusinessKey(
            pi.getBusinessKey(), WorkflowInstance.WorkflowStatus.CANCELLED, reason);
        try {
          runtimeService.deleteProcessInstance(pi.getId(), reason);
        } catch (FlowableException ignored) {
          // Instance already ending or gone; deleteProcessInstance is idempotent enough here.
        }
      }
    }
  }

  private static List<ProcessInstance> findProcessInstancesByVariable(
      RuntimeService runtimeService, String variableName, List<UUID> values) {
    StringJoiner placeholders = new StringJoiner(", ");
    NativeProcessInstanceQuery query = runtimeService.createNativeProcessInstanceQuery();
    for (int i = 0; i < values.size(); i++) {
      placeholders.add("#{v" + i + "}");
      query.parameter("v" + i, values.get(i).toString());
    }
    return query
        .sql(
            "SELECT RES.* FROM ACT_RU_EXECUTION RES WHERE RES.ID_ = RES.PROC_INST_ID_"
                + " AND RES.ID_ IN (SELECT V.PROC_INST_ID_ FROM ACT_RU_VARIABLE V"
                + " WHERE V.NAME_ = #{name} AND V.TEXT_ IN ("
                + placeholders
                + "))")
        .parameter("name", variableName)
        .list();
  }

  /**
   * Deliver the Policy Agent "result ready" message to a parked DAR process instance, waking its
   * PolicyAgent node so it resolves immediately instead of waiting for the safety timer. No-op if the
   * instance is not currently waiting on that message (already resolved, not yet parked, or the timer
   * already fired) — the node re-reads the authoritative DB rows on wake, so a missed signal still
   * self-corrects at the deadline.
   *
   * <p>Queries by {@code list()} (not {@code singleResult()}): the message name is shared across all
   * PolicyAgent nodes, so a single instance could in principle hold more than one parked node — wake
   * every matching subscription. Each delivery is isolated so one consumed/raced subscription does
   * not block the others.
   */
  public void signalPolicyAgentResult(String processInstanceId) {
    RuntimeService runtimeService = engine.current().getRuntimeService();
    List<Execution> executions =
        runtimeService
            .createExecutionQuery()
            .processInstanceId(processInstanceId)
            .messageEventSubscriptionName(POLICY_AGENT_RESULT_MESSAGE)
            .list();
    for (Execution execution : executions) {
      try {
        runtimeService.messageEventReceived(POLICY_AGENT_RESULT_MESSAGE, execution.getId());
      } catch (FlowableException ex) {
        // Subscription consumed/removed between query and delivery (timer won the race, or a
        // concurrent signal): safe to ignore — the node resolves from the DB rows regardless.
        LOG.debug(
            "PolicyAgent result signal no-op for execution {}: {}",
            execution.getId(),
            ex.getMessage());
      }
    }
  }

  private void terminateTask(RuntimeService runtimeService, Task task, UUID customTaskId) {
    try {
      String taskDefinitionKey = task.getTaskDefinitionKey();
      int lastDot = taskDefinitionKey.lastIndexOf('.');
      if (lastDot < 0) {
        LOG.warn(
            "Task definition key '{}' has no '.' separator; cannot derive termination message",
            taskDefinitionKey);
        return;
      }
      String messageName = taskDefinitionKey.substring(0, lastDot) + ".terminateProcess";
      Execution execution =
          runtimeService
              .createExecutionQuery()
              .processInstanceId(task.getProcessInstanceId())
              .messageEventSubscriptionName(messageName)
              .singleResult();
      if (execution != null) {
        runtimeService.messageEventReceived(messageName, execution.getId());
        LOG.debug("Terminated task {} using message '{}'", customTaskId, messageName);
      } else {
        LOG.warn(
            "No termination message subscription '{}' found for task {} (definition key '{}')",
            messageName,
            task.getId(),
            taskDefinitionKey);
      }
    } catch (Exception e) {
      LOG.error("Error terminating task {}", task.getId(), e);
    }
  }

  public void updateBusinessKey(String processInstanceId, UUID workflowInstanceBusinessKey) {
    RuntimeService runtimeService = engine.current().getRuntimeService();
    runtimeService.updateBusinessKey(processInstanceId, workflowInstanceBusinessKey.toString());
  }

  /** The business key of a running process instance, which an OM workflow run uses as its id. */
  public String getProcessBusinessKey(String processInstanceId) {
    String businessKey = null;
    if (processInstanceId != null && !processInstanceId.isBlank()) {
      ProcessInstance processInstance =
          engine
              .current()
              .getRuntimeService()
              .createProcessInstanceQuery()
              .processInstanceId(processInstanceId)
              .singleResult();
      businessKey = processInstance != null ? processInstance.getBusinessKey() : null;
    }
    return businessKey;
  }

  public boolean hasProcessInstanceFinished(String processInstanceId) {
    HistoryService historyService = engine.current().getHistoryService();
    boolean hasFinished = false;

    HistoricProcessInstance historicProcessInstance =
        historyService
            .createHistoricProcessInstanceQuery()
            .processInstanceId(processInstanceId)
            .singleResult();

    if (historicProcessInstance != null && historicProcessInstance.getEndTime() != null) {
      hasFinished = true;
    }

    return hasFinished;
  }

  public boolean isActivityWithVariableExecuting(
      String activityName, String variableName, Object expectedValue) {
    RuntimeService runtimeService = engine.current().getRuntimeService();
    List<Execution> executions =
        runtimeService.createExecutionQuery().activityId(activityName).list();

    for (Execution execution : executions) {
      Object variableValue = runtimeService.getVariable(execution.getId(), variableName);
      if (expectedValue.equals(variableValue)) {
        return true;
      }
    }
    return false;
  }

  public boolean isWorkflowSuspended(String workflowName) {
    List<ProcessDefinition> triggers = triggerDefinitions(workflowName);
    if (triggers.isEmpty()) {
      throw new IllegalArgumentException(
          "Process Definition not found for workflow: " + workflowName);
    }
    // Earlier servers suspended the trigger definitions instead of the main one.
    return isMainWorkflowSuspended(workflowName)
        || triggers.stream().allMatch(ProcessDefinition::isSuspended);
  }

  /** Whether new runs of the workflow are stopped: its latest main definition is suspended. */
  public boolean isMainWorkflowSuspended(String workflowName) {
    return WorkflowSignalDispatcher.isSuspended(
        engine.current().getRepositoryService(), workflowName);
  }

  /**
   * Stops new runs and lets the open ones finish. An approval run is a call activity of its trigger
   * run, and Flowable refuses to end a call activity whose parent run or parent definition is
   * suspended, so the trigger stays active and the main definition is suspended instead; the
   * trigger's filter starts nothing while it is
   * (ADR:2026-12-03-a-suspended-workflow-finishes-the-runs-it-already-started).
   */
  public void suspendWorkflow(String workflowName) {
    RepositoryService repositoryService = engine.current().getRepositoryService();
    List<ProcessDefinition> triggers = triggerDefinitions(workflowName);
    if (triggers.isEmpty()) {
      throw new IllegalArgumentException(
          "Process Definition not found for workflow: " + workflowName);
    }
    for (ProcessDefinition main : mainDefinitions(workflowName)) {
      if (!main.isSuspended()) {
        repositoryService.suspendProcessDefinitionById(main.getId(), false, null);
        LOG.debug(
            "Suspended process definition: {} (version {})", main.getKey(), main.getVersion());
      }
    }
    activateTriggers(triggers);
    activateSuspendedRuns(workflowName);
    LOG.info("Successfully suspended workflow '{}'", workflowName);
  }

  public void resumeWorkflow(String workflowName) {
    RepositoryService repositoryService = engine.current().getRepositoryService();
    List<ProcessDefinition> triggers = triggerDefinitions(workflowName);
    if (triggers.isEmpty()) {
      throw new IllegalArgumentException(
          "Process Definition not found for workflow: " + workflowName);
    }
    for (ProcessDefinition main : mainDefinitions(workflowName)) {
      if (main.isSuspended()) {
        repositoryService.activateProcessDefinitionById(main.getId(), false, null);
        LOG.debug(
            "Activated process definition: {} (version {})", main.getKey(), main.getVersion());
      }
    }
    activateTriggers(triggers);
    activateSuspendedRuns(workflowName);
    LOG.info("Successfully resumed workflow '{}'", workflowName);
  }

  /**
   * Batches of a run whose main process is working, that is not waiting for a batch approval
   * decision: main processes started by the run, less those parked on the decision message.
   */
  public long countWorkingBatches(String runId, String mainWorkflowName) {
    RuntimeService runtimeService = engine.current().getRuntimeService();
    long started =
        runtimeService
            .createProcessInstanceQuery()
            .processDefinitionKey(mainWorkflowName)
            .processInstanceBusinessKey(runId)
            .count();
    return started - countWaitingBatches(runId, mainWorkflowName);
  }

  // The waiting execution is a child of the batch's process, and only the process row carries the
  // run's business key, so the subscription is matched to its process row.
  private long countWaitingBatches(String runId, String mainWorkflowName) {
    return engine
        .current()
        .getRuntimeService()
        .createNativeExecutionQuery()
        .sql(
            "SELECT COUNT(DISTINCT S.PROC_INST_ID_) FROM ACT_RU_EVENT_SUBSCR S"
                + " INNER JOIN ACT_RU_EXECUTION P ON S.PROC_INST_ID_ = P.ID_"
                + " WHERE P.BUSINESS_KEY_ = #{runId} AND P.PROC_DEF_ID_ LIKE #{definition}"
                + " AND S.EVENT_NAME_ = #{message}")
        .parameter("runId", runId)
        .parameter("definition", mainWorkflowName + ":%")
        .parameter("message", BATCH_DECISION_MESSAGE)
        .count();
  }

  /**
   * Whether the run can still start or move batches toward their approval nodes: a batch is
   * working, or the trigger still fetches or waits for a batch slot.
   */
  public boolean isRunAddingBatches(String runId, String mainWorkflowName) {
    return countWorkingBatches(runId, mainWorkflowName) > 0 || isFetching(runId);
  }

  private boolean isFetching(String runId) {
    return engine
            .current()
            .getRuntimeService()
            .createNativeExecutionQuery()
            .sql(
                "SELECT COUNT(*) FROM ACT_RU_EXECUTION E INNER JOIN ACT_RU_EXECUTION P"
                    + " ON E.PROC_INST_ID_ = P.ID_ WHERE P.BUSINESS_KEY_ = #{runId}"
                    + " AND (E.ACT_ID_ LIKE #{fetch} OR E.ACT_ID_ LIKE #{waitForSlot})")
            .parameter("runId", runId)
            .parameter("fetch", "%." + PeriodicBatchEntityTrigger.FETCH_TASK)
            .parameter("waitForSlot", "%." + PeriodicBatchEntityTrigger.WAIT_FOR_SLOT)
            .count()
        > 0;
  }

  /**
   * Resumes a batch waiting at a batch approval node, when it still waits; a batch that has moved
   * on, or has been ended, is left alone.
   */
  public void deliverBatchDecision(String batchProcessInstanceId) {
    RuntimeService runtimeService = engine.current().getRuntimeService();
    runtimeService
        .createExecutionQuery()
        .processInstanceId(batchProcessInstanceId)
        .messageEventSubscriptionName(BATCH_DECISION_MESSAGE)
        .list()
        .forEach(
            waiting ->
                runtimeService.messageEventReceived(BATCH_DECISION_MESSAGE, waiting.getId()));
  }

  /** Whether another run of this trigger process is open besides the one asking. */
  public boolean hasEarlierOpenRun(String triggerProcessKey) {
    return engine
            .current()
            .getRuntimeService()
            .createProcessInstanceQuery()
            .processDefinitionKey(triggerProcessKey)
            .count()
        > 1;
  }

  /** Whether the workflow has a run in progress, in its main process or in one of its triggers. */
  public boolean hasOpenRuns(String workflowName) {
    RuntimeService runtimeService = engine.current().getRuntimeService();
    return runtimeService.createProcessInstanceQuery().processDefinitionKey(workflowName).count()
            > 0
        || runtimeService
                .createProcessInstanceQuery()
                .processDefinitionKeyLike(getTriggerWorkflowId(workflowName) + "%")
                .count()
            > 0;
  }

  private List<ProcessDefinition> triggerDefinitions(String workflowName) {
    return engine
        .current()
        .getRepositoryService()
        .createProcessDefinitionQuery()
        .processDefinitionKeyLike(getTriggerWorkflowId(workflowName) + "%")
        .latestVersion()
        .list();
  }

  private List<ProcessDefinition> mainDefinitions(String workflowName) {
    return engine
        .current()
        .getRepositoryService()
        .createProcessDefinitionQuery()
        .processDefinitionKey(workflowName)
        .latestVersion()
        .list();
  }

  // Earlier servers suspended the trigger definitions with their runs, which left open tasks
  // unable to finish; the triggers stay active now.
  private void activateTriggers(List<ProcessDefinition> triggers) {
    RepositoryService repositoryService = engine.current().getRepositoryService();
    for (ProcessDefinition trigger : triggers) {
      if (trigger.isSuspended()) {
        repositoryService.activateProcessDefinitionById(trigger.getId(), false, null);
        LOG.info(
            "Reactivated trigger definition {} (version {})",
            trigger.getKey(),
            trigger.getVersion());
      }
    }
  }

  private void activateSuspendedRuns(String workflowName) {
    RuntimeService runtimeService = engine.current().getRuntimeService();
    List<ProcessInstance> suspended = new ArrayList<>();
    suspended.addAll(
        runtimeService
            .createProcessInstanceQuery()
            .processDefinitionKeyLike(getTriggerWorkflowId(workflowName) + "%")
            .suspended()
            .list());
    suspended.addAll(
        runtimeService
            .createProcessInstanceQuery()
            .processDefinitionKey(workflowName)
            .suspended()
            .list());
    for (ProcessInstance run : suspended) {
      runtimeService.activateProcessInstanceById(run.getId());
      LOG.info("Reactivated suspended run {} of {}", run.getId(), run.getProcessDefinitionKey());
    }
  }

  public void terminateWorkflow(String workflowName) {
    RuntimeService runtimeService = engine.current().getRuntimeService();
    String triggerWorkflowId = getTriggerWorkflowId(workflowName);
    runtimeService
        .createProcessInstanceQuery()
        .processDefinitionKeyLike(triggerWorkflowId + "%")
        .list()
        .forEach(
            instance ->
                runtimeService.deleteProcessInstance(
                    instance.getId(), "Terminating all instances due to user request."));
  }

  /**
   * Terminates a single, specific workflow instance that has been superseded by a newer run.
   *
   * <p>Invoked from {@code CreateTask} when a fresh approval run produces a new task for an entity
   * that already had an open approval task from an earlier run. Only the superseded run's main
   * process instance (matched by business key = workflow instance id and the main process
   * definition key) is deleted, and the corresponding {@link WorkflowInstance} record is marked
   * SUPERSEDED while it is still running: a run that ended on its own meanwhile, such as a run a
   * reviewer just approved, keeps the status it ended with. Failures are swallowed: this is
   * best-effort cleanup of an orphaned Flowable process and must never propagate into — or roll
   * back — the caller's transaction. Returns whether the run's process is gone: deleted now, or
   * already ended before.
   */
  public boolean terminateWorkflowInstance(
      UUID workflowInstanceId, String mainWorkflowName, String reason) {
    // Marked before the delete: the end the deleted process records keeps a status set from
    // outside its run. Reason string is whitelisted in WorkflowFailureListener so PROCESS_CANCELLED
    // stays silent.
    endWorkflowInstance(workflowInstanceId, WorkflowInstance.WorkflowStatus.SUPERSEDED, reason);
    return deleteMainProcessInstanceQuietly(workflowInstanceId, mainWorkflowName, reason);
  }

  /**
   * Closes a task whose Flowable command rolled back: the user task that would wait on it was never
   * saved. When the run itself is not there, because its start rolled back or a redeploy ended it,
   * the run is recorded as CANCELLED and the change request it reviewed is handed back to the
   * workflow. A run that is there repeats the step and opens a task of its own.
   */
  public void closeTaskOfRolledBackStep(UUID taskId, UUID workflowInstanceId) {
    boolean runEnded = workflowInstanceId != null && !hasLiveProcess(workflowInstanceId.toString());
    LOG.info("Closing task {} of run {}, whose step rolled back", taskId, workflowInstanceId);
    taskCloser()
        .closeUndecidedTasks(
            List.of(taskId), WorkflowEventConsumer.GOVERNANCE_BOT, STEP_ROLLED_BACK);
    if (runEnded) {
      endWorkflowInstance(
          workflowInstanceId, WorkflowInstance.WorkflowStatus.CANCELLED, STEP_ROLLED_BACK);
      ChangeRequestService.redeliverReviewsEnded(List.of(taskId));
    }
  }

  /** Whether a process of the run (the trigger, or the main process it called) is still live. */
  public boolean hasLiveProcess(String businessKey) {
    return engine
            .current()
            .getRuntimeService()
            .createProcessInstanceQuery()
            .processInstanceBusinessKey(businessKey)
            .count()
        > 0;
  }

  public WorkflowTaskCloser taskCloser() {
    return new WorkflowTaskCloser(
        engine.current().getTaskService(),
        (TaskRepository) Entity.getEntityRepository(Entity.TASK));
  }

  private boolean deleteMainProcessInstanceQuietly(
      UUID workflowInstanceId, String mainWorkflowName, String reason) {
    boolean isGone = true;
    try {
      ProcessInstance mainInstance =
          engine
              .current()
              .getRuntimeService()
              .createProcessInstanceQuery()
              .processInstanceBusinessKey(workflowInstanceId.toString())
              .processDefinitionKey(mainWorkflowName)
              .singleResult();
      if (mainInstance != null) {
        engine.current().getRuntimeService().deleteProcessInstance(mainInstance.getId(), reason);
      }
    } catch (FlowableObjectNotFoundException e) {
      LOG.debug("Process instance for workflow {} already gone", workflowInstanceId);
    } catch (Exception e) {
      isGone = false;
      LOG.warn(
          "Failed to delete Flowable process for superseded workflow instance {}: {}",
          workflowInstanceId,
          e.getMessage());
    }
    return isGone;
  }

  /**
   * Records how a still-running workflow instance was ended from outside its run (superseded or
   * cancelled), with the reason, on the instance and its stage states. Best effort: a failure is
   * logged and never reaches the caller.
   */
  public void endWorkflowInstance(
      UUID workflowInstanceId, WorkflowInstance.WorkflowStatus status, String reason) {
    try {
      WorkflowInstanceRepository workflowInstanceRepository =
          (WorkflowInstanceRepository)
              Entity.getEntityTimeSeriesRepository(Entity.WORKFLOW_INSTANCE);
      if (workflowInstanceRepository.endRunningInstance(workflowInstanceId, status, reason)) {
        ((WorkflowInstanceStateRepository)
                Entity.getEntityTimeSeriesRepository(Entity.WORKFLOW_INSTANCE_STATE))
            .markInstanceStatesAs(workflowInstanceId, status, reason);
      }
    } catch (Exception e) {
      LOG.warn(
          "Failed to mark workflow instance {} as {}: {}",
          workflowInstanceId,
          status,
          e.getMessage());
    }
  }

  // The OM workflow instance id is the business key of every process the trigger starts.
  public void endWorkflowInstanceForBusinessKey(
      String businessKey, WorkflowInstance.WorkflowStatus status, String reason) {
    if (businessKey != null && !businessKey.isBlank()) {
      try {
        endWorkflowInstance(UUID.fromString(businessKey), status, reason);
      } catch (IllegalArgumentException e) {
        LOG.debug("Process business key {} is not a workflow instance id", businessKey);
      }
    }
  }
}
