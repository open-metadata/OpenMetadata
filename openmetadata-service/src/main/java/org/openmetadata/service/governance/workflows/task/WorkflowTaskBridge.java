package org.openmetadata.service.governance.workflows.task;

import static org.openmetadata.service.governance.workflows.Workflow.CHANGE_REQUEST_ID_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.EXCEPTION_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.FAILURE_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.GLOBAL_NAMESPACE;
import static org.openmetadata.service.governance.workflows.Workflow.TRIGGERING_VERSION_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.WORKFLOW_INSTANCE_EXECUTION_ID_VARIABLE;
import static org.openmetadata.service.governance.workflows.WorkflowVariableHandler.getNamespacedVariableName;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import org.flowable.common.engine.api.FlowableObjectNotFoundException;
import org.flowable.engine.RuntimeService;
import org.flowable.engine.TaskService;
import org.flowable.engine.history.HistoricProcessInstance;
import org.flowable.engine.runtime.Execution;
import org.flowable.engine.runtime.ProcessInstance;
import org.flowable.task.api.Task;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.TaskReviewVote;
import org.openmetadata.schema.type.TaskReviewVoteDecision;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.workflows.OntologyWorkflowDecision;
import org.openmetadata.service.governance.workflows.TriggeringChange;
import org.openmetadata.service.governance.workflows.WorkflowHandler;
import org.openmetadata.service.governance.workflows.WorkflowHandler.ApprovalTaskContext;
import org.openmetadata.service.governance.workflows.WorkflowHandler.TaskResolutionOutcome;
import org.openmetadata.service.governance.workflows.bpmn.DeployedBpmnInspector;
import org.openmetadata.service.governance.workflows.engine.ProcessEngineAccess;
import org.openmetadata.service.governance.workflows.flowable.MainWorkflow;
import org.openmetadata.service.governance.workflows.util.ApprovalCycle;
import org.openmetadata.service.governance.workflows.util.ApprovalCycle.PriorStart;
import org.openmetadata.service.governance.workflows.util.ApprovalCycle.ReviewedRange;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.DeadlockRetry;
import org.openmetadata.service.jdbi3.TaskRepository;
import org.openmetadata.service.tasks.TaskReviewVotes;
import org.openmetadata.service.util.FreshReadScope;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Bridges OpenMetadata tasks and their Flowable user tasks: variables, resolution, multi-approval
 * votes and the outcome a resolution left the process in.
 */
public class WorkflowTaskBridge {
  // Logs under WorkflowHandler's category, so log routing and DEBUG toggles set for it still apply.
  private static final Logger LOG = LoggerFactory.getLogger(WorkflowHandler.class);

  // Admission control for synchronous task resolutions. Flowable runs its own bounded connection
  // pool; an unbounded approval burst calling taskService.complete() concurrently stampedes that
  // pool — excess threads block in MyBatis popConnection past the client timeout and strand tasks
  // in
  // review. A fair semaphore sized BELOW the Flowable pool lets excess approvals queue efficiently
  // (in-JVM, FIFO) and drain in order, so the pool is never exhausted and other workflows keep
  // their
  // connections. This bounds the failure mode from catastrophic pool-stampede to graceful queueing;
  // it does not add capacity (a finite pool always has a ceiling) — it makes the existing capacity
  // usable without the popConnection pathology.
  private static final int MAX_CONCURRENT_TASK_RESOLUTIONS = 8;
  private final Semaphore taskResolutionPermits =
      new Semaphore(MAX_CONCURRENT_TASK_RESOLUTIONS, true);

  private final ProcessEngineAccess engine;
  private final FlowableTaskLookup taskLookup;
  private final DeployedBpmnInspector bpmnInspector;

  public WorkflowTaskBridge(
      ProcessEngineAccess engine,
      FlowableTaskLookup taskLookup,
      DeployedBpmnInspector bpmnInspector) {
    this.engine = engine;
    this.taskLookup = taskLookup;
    this.bpmnInspector = bpmnInspector;
  }

  public void setCustomTaskId(String taskId, UUID customTaskId) {
    TaskService taskService = engine.current().getTaskService();
    taskService.setVariable(taskId, "customTaskId", customTaskId.toString());
  }

  /**
   * Set a workflow variable at process instance scope with its raw (non-namespaced)
   * name, matching the convention used by {@link
   * org.openmetadata.service.tasks.TaskWorkflowLifecycleResolver#buildWorkflowStartVariables}.
   *
   * <p>Used for cross-stage inputs like {@code taskAssignees} and {@code taskReviewers}
   * that {@code SetApprovalAssigneesImpl} reads via {@code execution.getVariable(name)}.
   * Variables passed through {@link #transformToNodeVariables(UUID, Map)} are prefixed
   * with the current stage name and become invisible to that reader, so this method
   * provides a separate path for setting them during a mid-workflow transition.
   */
  public void setProcessVariable(UUID customTaskId, String name, Object value) {
    Optional<Task> oTask = Optional.ofNullable(taskLookup.getTaskFromCustomTaskId(customTaskId));
    if (oTask.isPresent()) {
      engine.current().getTaskService().setVariable(oTask.get().getId(), name, value);
      LOG.debug(
          "[WorkflowHandler] setProcessVariable: customTaskId='{}', name='{}', value='{}'",
          customTaskId,
          name,
          value);
    } else {
      LOG.warn(
          "[WorkflowHandler] setProcessVariable: no Flowable task for customTaskId='{}'",
          customTaskId);
    }
  }

  /**
   * Snapshot of every running process instance keyed by its id, with its process variables. Lets
   * callers (e.g. one-time migrations) inspect or repair instance state without exposing the
   * Flowable engine.
   */
  public Map<String, Map<String, Object>> getRunningInstanceVariables() {
    final RuntimeService runtimeService = engine.current().getRuntimeService();
    final List<ProcessInstance> instances =
        runtimeService.createProcessInstanceQuery().includeProcessVariables().list();
    final Map<String, Map<String, Object>> instanceVariables = new LinkedHashMap<>();
    for (final ProcessInstance instance : instances) {
      instanceVariables.put(instance.getId(), instance.getProcessVariables());
    }
    return instanceVariables;
  }

  public void setProcessInstanceVariable(String instanceId, String variableName, Object value) {
    engine.current().getRuntimeService().setVariable(instanceId, variableName, value);
  }

  public String getParentActivityId(String executionId) {
    RuntimeService runtimeService = engine.current().getRuntimeService();
    String activityId = null;

    Execution execution =
        runtimeService.createExecutionQuery().executionId(executionId).singleResult();

    if (execution != null && execution.getParentId() != null) {
      Execution parentExecution =
          runtimeService.createExecutionQuery().executionId(execution.getParentId()).singleResult();

      if (parentExecution != null) {
        activityId = parentExecution.getActivityId();
      }
    }

    return activityId;
  }

  /** The workflow node an OM task belongs to, or null when no runtime task waits on it. */
  public String getTaskNode(UUID customTaskId) {
    Task task = taskLookup.getTaskFromCustomTaskId(customTaskId);
    return task == null ? null : getParentActivityId(task.getExecutionId());
  }

  /**
   * The process instances whose Flowable tasks belong to an OM task. Usually one; a periodic batch
   * runs one process per entity, and its approval tasks share the run's OM task.
   */
  public List<String> findTaskProcessInstanceIds(UUID customTaskId) {
    return taskLookup.findFlowableTasks(customTaskId).stream()
        .map(Task::getProcessInstanceId)
        .distinct()
        .toList();
  }

  public Map<String, Object> transformToNodeVariables(
      UUID customTaskId, Map<String, Object> variables) {
    LOG.debug(
        "[WorkflowVariable] transformToNodeVariables: customTaskId='{}' inputVars={}",
        customTaskId,
        variables);
    Map<String, Object> namespacedVariables = null;
    Optional<Task> oTask = Optional.ofNullable(taskLookup.getTaskFromCustomTaskId(customTaskId));

    if (oTask.isPresent()) {
      Task task = oTask.get();
      String namespace = getParentActivityId(task.getExecutionId());
      LOG.debug(
          "[WorkflowVariable] Found task namespace: taskId='{}' executionId='{}' namespace='{}'",
          task.getId(),
          task.getExecutionId(),
          namespace);
      namespacedVariables = new HashMap<>();
      for (Map.Entry<String, Object> entry : variables.entrySet()) {
        String namespacedVar = getNamespacedVariableName(namespace, entry.getKey());
        namespacedVariables.put(namespacedVar, entry.getValue());
        LOG.debug(
            "[WorkflowVariable] Transformed: '{}' -> '{}' = '{}'",
            entry.getKey(),
            namespacedVar,
            entry.getValue());
      }
      LOG.debug(
          "[WorkflowVariable] transformToNodeVariables complete: outputVars={}",
          namespacedVariables);
    } else {
      LOG.warn("[WorkflowVariable] Task not found for customTaskId='{}'", customTaskId);
    }
    return namespacedVariables;
  }

  public boolean resolveTask(UUID taskId) {
    return resolveTask(taskId, null);
  }

  public boolean resolveTask(UUID customTaskId, Map<String, Object> variables) {
    return resolveTaskOutcome(customTaskId, variables, false)
        != TaskResolutionOutcome.RESOLUTION_FAILED;
  }

  /**
   * Where a prior approval task's cycle began, from its run's runtime state: the range it recorded,
   * or, for a task opened by a server that recorded none, the version before its run's triggering
   * edit, so that edit stays in the new task's cycle. A run that carries neither (opened on 1.13)
   * leaves the start unknown. A change request run records neither by design.
   */
  public PriorStart priorApprovalStart(UUID customTaskId, EntityInterface<?> entity) {
    final Task task = taskLookup.getTaskFromCustomTaskId(customTaskId);
    PriorStart start = PriorStart.NONE;
    if (task != null) {
      TaskService taskService = engine.current().getTaskService();
      String node = getParentActivityId(task.getExecutionId());
      String variable = getNamespacedVariableName(node, ApprovalCycle.REVIEWED_RANGE_VARIABLE);
      Object recorded = variable == null ? null : taskService.getVariable(task.getId(), variable);
      Object triggeringVersion =
          taskService.getVariable(
              task.getId(),
              getNamespacedVariableName(GLOBAL_NAMESPACE, TRIGGERING_VERSION_VARIABLE));
      if (recorded != null) {
        start =
            new PriorStart(
                ApprovalCycle.rangeFor(recorded, entity.getId()).stream()
                    .mapToDouble(ReviewedRange::base)
                    .findFirst(),
                true);
      } else if (triggeringVersion != null) {
        start = new PriorStart(TriggeringChange.baseVersion(entity, triggeringVersion), true);
      } else if (taskService.getVariable(
              task.getId(), getNamespacedVariableName(GLOBAL_NAMESPACE, CHANGE_REQUEST_ID_VARIABLE))
          == null) {
        start = PriorStart.UNKNOWN;
      }
    }
    return start;
  }

  public ApprovalTaskContext approvalTaskContext(UUID customTaskId) {
    final Task task = taskLookup.getTaskFromCustomTaskId(customTaskId);
    if (task == null) {
      throw new IllegalStateException("The approval workflow task is unavailable");
    }
    final List<String> voters = new ArrayList<>();
    final TaskService taskService = engine.current().getTaskService();
    for (final String variable : List.of("approversList", "rejectersList")) {
      final Object value = taskService.getVariable(task.getId(), variable);
      if (value instanceof List<?> recordedVoters) {
        recordedVoters.forEach(voter -> voters.add((String) voter));
      } else if (value != null) {
        throw new IllegalStateException("Invalid workflow approval vote history");
      }
    }
    return new ApprovalTaskContext(
        task.getProcessInstanceId(),
        getParentActivityId(task.getExecutionId()),
        List.copyOf(voters));
  }

  public TaskResolutionOutcome resolveTaskOutcome(
      UUID customTaskId, Map<String, Object> variables) {
    return resolveTaskOutcome(customTaskId, variables, true);
  }

  private TaskResolutionOutcome resolveTaskOutcome(
      UUID customTaskId, Map<String, Object> variables, boolean inspectProcess) {
    // Completing a user task continues the workflow inline, re-running the attribute gates that
    // decide the entity's next status — same freshness requirement as triggerWithSignal.
    try (FreshReadScope.Handle ignored = FreshReadScope.enter()) {
      return resolveTaskWithFreshReads(customTaskId, variables, inspectProcess);
    }
  }

  private TaskResolutionOutcome resolveTaskWithFreshReads(
      UUID customTaskId, Map<String, Object> variables, boolean inspectProcess) {
    TaskService taskService = engine.current().getTaskService();
    LOG.debug("[WorkflowTask] RESOLVE: customTaskId='{}' variables={}", customTaskId, variables);
    // Admission control: bound how many resolutions touch Flowable at once so an approval burst
    // queues here (fair FIFO) instead of stampeding the Flowable connection pool. A permit is held
    // only for this resolution's Flowable work.
    try {
      taskResolutionPermits.acquire();
    } catch (InterruptedException ie) {
      Thread.currentThread().interrupt();
      LOG.error(
          "[WorkflowTask] Interrupted while awaiting resolution permit for '{}'", customTaskId);
      return TaskResolutionOutcome.RESOLUTION_FAILED;
    }
    try {
      Optional<Task> oTask = Optional.ofNullable(taskLookup.getTaskFromCustomTaskId(customTaskId));
      if (oTask.isPresent()) {
        Task task = oTask.get();
        LOG.debug(
            "[WorkflowTask] Found task: flowableTaskId='{}' processInstanceId='{}' name='{}'",
            task.getId(),
            task.getProcessInstanceId(),
            task.getName());

        // Check if this is a multi-approval task
        Integer approvalThreshold =
            parseThresholdValue(taskService.getVariable(task.getId(), "approvalThreshold"));
        Integer rejectionThreshold =
            parseThresholdValue(taskService.getVariable(task.getId(), "rejectionThreshold"));
        if ((approvalThreshold != null && approvalThreshold > 1)
            || (rejectionThreshold != null && rejectionThreshold > 1)) {
          // This is a multi-reviewer approval task
          boolean taskCompleted =
              DeadlockRetry.execute(
                  () ->
                      engine
                          .current()
                          .getManagementService()
                          .executeCommand(
                              context ->
                                  handleMultiApproval(
                                      customTaskId,
                                      task,
                                      new HashMap<>(variables),
                                      approvalThreshold,
                                      rejectionThreshold)));
          if (taskCompleted) {
            LOG.debug(
                "[WorkflowTask] SUCCESS: Multi-approval task '{}' completed with threshold met",
                customTaskId);
          } else {
            LOG.debug(
                "[WorkflowTask] SUCCESS: Multi-approval task '{}' recorded vote, waiting for more votes",
                customTaskId);
            removeTaskFromVoterFeedForTaskEntity(task, customTaskId, variables);
            return TaskResolutionOutcome.WAITING_FOR_VOTES;
          }
        } else {
          // Single approval - original behavior
          Optional.ofNullable(variables)
              .ifPresentOrElse(
                  variablesValue -> {
                    LOG.debug(
                        "[WorkflowTask] Completing with variables: taskId='{}' vars={}",
                        task.getId(),
                        variablesValue);
                    DeadlockRetry.run(() -> taskService.complete(task.getId(), variablesValue));
                  },
                  () -> {
                    LOG.debug(
                        "[WorkflowTask] Completing without variables: taskId='{}'", task.getId());
                    DeadlockRetry.run(() -> taskService.complete(task.getId()));
                  });
          LOG.debug("[WorkflowTask] SUCCESS: Task '{}' resolved", customTaskId);
        }
        return inspectProcess
            ? taskResolutionOutcome(task.getProcessInstanceId())
            : TaskResolutionOutcome.COMPLETED;
      } else {
        LOG.warn("[WorkflowTask] NOT_FOUND: No Flowable task for customTaskId='{}'", customTaskId);
        return TaskResolutionOutcome.RESOLUTION_FAILED;
      }
    } catch (FlowableObjectNotFoundException ex) {
      LOG.error(
          "[WorkflowTask] ERROR: Flowable task not found for customTaskId='{}': {}",
          customTaskId,
          ex.getMessage());
      return TaskResolutionOutcome.RESOLUTION_FAILED;
    } catch (Exception e) {
      LOG.error(
          "[WorkflowTask] ERROR: Failed to resolve task '{}': {}", customTaskId, e.getMessage(), e);
      return TaskResolutionOutcome.RESOLUTION_FAILED;
    } finally {
      taskResolutionPermits.release();
    }
  }

  public TaskResolutionOutcome taskResolutionOutcome(final String processInstanceId) {
    if (engine
            .current()
            .getRuntimeService()
            .createProcessInstanceQuery()
            .processInstanceId(processInstanceId)
            .count()
        != 0) {
      return TaskResolutionOutcome.STAGE_ADVANCED;
    }
    final HistoricProcessInstance completed =
        engine
            .current()
            .getHistoryService()
            .createHistoricProcessInstanceQuery()
            .processInstanceId(processInstanceId)
            .includeProcessVariables()
            .singleResult();
    return completed != null
            && completed.getEndTime() != null
            && completed.getDeleteReason() == null
            && !MainWorkflow.ERROR_END_EVENT_ID.equals(completed.getEndActivityId())
            && !hasWorkflowFailure(completed.getProcessVariables())
        ? TaskResolutionOutcome.COMPLETED
        : TaskResolutionOutcome.PROCESS_FAILED;
  }

  public List<TaskReviewVote> recordedReviewVotes(
      final String processInstanceId, final UUID taskId) {
    final var running =
        engine
            .current()
            .getRuntimeService()
            .createProcessInstanceQuery()
            .processInstanceId(processInstanceId)
            .includeProcessVariables()
            .singleResult();
    if (running != null) {
      return TaskReviewVotes.read(
          running.getProcessVariables().get(TaskReviewVotes.variable(taskId)));
    }
    final var completed =
        engine
            .current()
            .getHistoryService()
            .createHistoricProcessInstanceQuery()
            .processInstanceId(processInstanceId)
            .includeProcessVariables()
            .singleResult();
    return completed == null
        ? List.of()
        : TaskReviewVotes.read(
            completed.getProcessVariables().get(TaskReviewVotes.variable(taskId)));
  }

  public Optional<OntologyWorkflowDecision> completedOntologyDecision(
      final String processInstanceId) {
    if (taskResolutionOutcome(processInstanceId) != TaskResolutionOutcome.COMPLETED) {
      return Optional.empty();
    }
    final HistoricProcessInstance completed =
        engine
            .current()
            .getHistoryService()
            .createHistoricProcessInstanceQuery()
            .processInstanceId(processInstanceId)
            .includeProcessVariables()
            .singleResult();
    final Object receipt = completed.getProcessVariables().get(OntologyWorkflowDecision.VARIABLE);
    if (!(receipt instanceof String json)) {
      return Optional.empty();
    }
    final OntologyWorkflowDecision decision =
        JsonUtils.readValue(json, OntologyWorkflowDecision.class);
    return Optional.of(
        decision.withReviewVotes(
            TaskReviewVotes.read(
                completed.getProcessVariables().get(TaskReviewVotes.variable(decision.taskId())))));
  }

  private static boolean hasWorkflowFailure(final Map<String, Object> variables) {
    return Boolean.TRUE.equals(variables.get(FAILURE_VARIABLE))
        || Boolean.TRUE.equals(
            variables.get(getNamespacedVariableName(GLOBAL_NAMESPACE, FAILURE_VARIABLE)))
        || variables.get(EXCEPTION_VARIABLE) != null
        || variables.get(getNamespacedVariableName(GLOBAL_NAMESPACE, EXCEPTION_VARIABLE)) != null;
  }

  private String extractCurrentUser(Map<String, Object> variables) {
    if (variables == null || variables.isEmpty()) {
      return null;
    }

    // Try direct key first
    String currentUser = (String) variables.get("updatedBy");
    if (currentUser != null) {
      return currentUser;
    }

    // Try namespaced versions
    for (String key : variables.keySet()) {
      if (key.endsWith("_updatedBy")) {
        currentUser = (String) variables.get(key);
        if (currentUser != null) {
          return currentUser;
        }
      }
    }

    return null;
  }

  /**
   * Update Task entity to reflect that a user has voted (for multi-approval tasks).
   *
   * <p>This method handles the new Task entity system. It removes the voting user from the
   * assignees list so they no longer see the task in their pending tasks.
   */
  private void removeTaskFromVoterFeedForTaskEntity(
      Task flowableTask, UUID customTaskId, Map<String, Object> variables) {
    try {
      String currentUser = extractCurrentUser(variables);
      if (currentUser == null) {
        LOG.warn("[WorkflowTask] Could not determine current user to remove from task feed");
        return;
      }

      LOG.info(
          "[WorkflowTask] Removing Task entity '{}' from feed for user '{}'",
          customTaskId,
          currentUser);

      TaskRepository taskRepository = (TaskRepository) Entity.getEntityRepository(Entity.TASK);
      org.openmetadata.schema.entity.tasks.Task taskEntity =
          taskRepository.get(
              null,
              customTaskId,
              taskRepository.getFields(
                  "assignees,reviewers,watchers,about,domains,comments,createdBy,payload,resolution"));

      if (taskEntity != null && taskEntity.getAssignees() != null) {
        List<EntityReference> currentAssignees = new ArrayList<>(taskEntity.getAssignees());

        boolean removed =
            currentAssignees.removeIf(
                assignee -> {
                  if (assignee.getName() != null && assignee.getName().equals(currentUser)) {
                    return true;
                  }
                  if (Entity.USER.equals(assignee.getType())) {
                    try {
                      User user =
                          Entity.getEntity(Entity.USER, assignee.getId(), "", Include.NON_DELETED);
                      return user.getName().equals(currentUser);
                    } catch (Exception ex) {
                      LOG.debug("Could not fetch user entity for assignee: {}", ex.getMessage());
                    }
                  }
                  return false;
                });

        if (removed) {
          taskEntity.setAssignees(currentAssignees);
          taskEntity.setUpdatedBy(currentUser);
          taskEntity.setUpdatedAt(System.currentTimeMillis());

          taskRepository.createOrUpdate(null, taskEntity, currentUser);

          LOG.info(
              "[WorkflowTask] Successfully removed user '{}' from Task '{}' assignees. "
                  + "Remaining assignees: {}",
              currentUser,
              taskEntity.getId(),
              currentAssignees.size());
        } else {
          LOG.debug(
              "[WorkflowTask] User '{}' was not in the assignees list for Task '{}'",
              currentUser,
              taskEntity.getId());
        }
      }
      updateFlowableVoteTracking(flowableTask, currentUser);
    } catch (Exception e) {
      LOG.error(
          "[WorkflowTask] Failed to update task voter information for Task entity '{}': {}",
          customTaskId,
          e.getMessage(),
          e);
    }
  }

  private void updateFlowableVoteTracking(Task flowableTask, String currentUser) {
    if (flowableTask == null || currentUser == null) {
      return;
    }

    TaskService taskService = engine.current().getTaskService();
    @SuppressWarnings("unchecked")
    List<String> votedUsers =
        (List<String>) taskService.getVariable(flowableTask.getId(), "votedUsers");
    if (votedUsers == null) {
      votedUsers = new ArrayList<>();
    }

    if (!votedUsers.contains(currentUser)) {
      votedUsers.add(currentUser);
      taskService.setVariable(flowableTask.getId(), "votedUsers", votedUsers);
      LOG.debug(
          "[WorkflowTask] Added user '{}' to voted users list for Flowable task", currentUser);
    }

    try {
      String currentAssignee = flowableTask.getAssignee();
      if (currentUser.equals(currentAssignee)) {
        taskService.unclaim(flowableTask.getId());
      }
      taskService.deleteCandidateUser(flowableTask.getId(), currentUser);
    } catch (Exception e) {
      LOG.debug("[WorkflowTask] Could not update Flowable task assignees: {}", e.getMessage());
    }
  }

  private boolean handleMultiApproval(
      UUID customTaskId,
      Task task,
      Map<String, Object> variables,
      Integer approvalThreshold,
      Integer rejectionThreshold) {
    TaskService taskService = engine.current().getTaskService();

    // Default thresholds to 1 if not set
    if (approvalThreshold == null) {
      approvalThreshold = 1;
    }
    if (rejectionThreshold == null) {
      rejectionThreshold = 1;
    }

    @SuppressWarnings("unchecked")
    List<String> approversList =
        (List<String>) taskService.getVariable(task.getId(), "approversList");
    if (approversList == null) {
      approversList = new ArrayList<>();
    }

    @SuppressWarnings("unchecked")
    List<String> rejectersList =
        (List<String>) taskService.getVariable(task.getId(), "rejectersList");
    if (rejectersList == null) {
      rejectersList = new ArrayList<>();
    }

    // Get the current user and approval decision
    String nodeName = getParentActivityId(task.getExecutionId());
    String updatedByVariable = getNamespacedVariableName(nodeName, "updatedBy");
    String resultVariable = getNamespacedVariableName(nodeName, "result");
    String currentUser = (String) variables.get(updatedByVariable);
    Boolean approved = parseApprovalDecision(variables.get(resultVariable));

    if (currentUser == null || approved == null) {
      LOG.warn(
          "[MultiApproval] Cannot process approval - missing required variables. "
              + "updatedBy: {}, result: {}. Task remains open.",
          currentUser,
          approved);
      // DON'T complete the task, DON'T increment counts
      return false;
    }

    if (approversList.contains(currentUser) || rejectersList.contains(currentUser)) {
      LOG.warn("[MultiApproval] User '{}' has already voted on this task", currentUser);
      return false;
    }

    if (approved) {
      approversList.add(currentUser);
    } else {
      rejectersList.add(currentUser);
    }

    // Commit vote details with the count so a delayed task-row write cannot lose a comment.
    final String voteVariable = TaskReviewVotes.variable(customTaskId);
    if (variables.containsKey(voteVariable)) {
      final String votes =
          JsonUtils.pojoToJson(
              TaskReviewVotes.merge(
                  TaskReviewVotes.read(taskService.getVariable(task.getId(), voteVariable)),
                  TaskReviewVotes.read(variables.get(voteVariable))));
      taskService.setVariable(task.getId(), voteVariable, votes);
      variables.put(voteVariable, votes);
    }
    taskService.setVariable(task.getId(), "approversList", approversList);
    taskService.setVariable(task.getId(), "rejectersList", rejectersList);
    if (variables.get(OntologyWorkflowDecision.VARIABLE) instanceof String json) {
      OntologyWorkflowDecision decision = JsonUtils.readValue(json, OntologyWorkflowDecision.class);
      List<String> voters = new ArrayList<>(decision.voters());
      voters.addAll(approversList);
      voters.addAll(rejectersList);
      variables.put(
          OntologyWorkflowDecision.VARIABLE,
          JsonUtils.pojoToJson(
              new OntologyWorkflowDecision(
                  decision.taskId(),
                  decision.target(),
                  decision.resolution(),
                  decision.user(),
                  voters.stream().distinct().toList(),
                  decision.transition(),
                  decision.comment())));
    }

    int approvalCount = approversList.size();
    int rejectionCount = rejectersList.size();

    LOG.debug(
        "[MultiApproval] Task '{}' - Approvals: {}/{}, Rejections: {}/{}",
        task.getId(),
        approvalCount,
        approvalThreshold,
        rejectionCount,
        rejectionThreshold);

    // Check if rejection threshold is met (rejection takes precedence)
    if (rejectionCount >= rejectionThreshold) {
      LOG.debug(
          "[MultiApproval] Rejection threshold met ({}/{}), rejecting task",
          rejectionCount,
          rejectionThreshold);
      // Write the condition value the deployed BPMN's outbound flow expects, falling back to the
      // legacy boolean when the process definition cannot be inspected.
      Object rejectValue =
          resolveMultiApprovalResult(task.getProcessDefinitionId(), nodeName, false, Boolean.FALSE);
      variables.put(resultVariable, rejectValue);
      taskService.complete(task.getId(), variables);
      return true;
    }

    // Check if approval threshold is met
    if (approvalCount >= approvalThreshold) {
      LOG.debug(
          "[MultiApproval] Approval threshold met ({}/{}), approving task",
          approvalCount,
          approvalThreshold);
      Object approveValue =
          resolveMultiApprovalResult(task.getProcessDefinitionId(), nodeName, true, Boolean.TRUE);
      variables.put(resultVariable, approveValue);
      taskService.complete(task.getId(), variables);
      return true;
    }

    // Task remains open for more votes
    LOG.debug(
        "[MultiApproval] Task '{}' remains open. Need {} more approvals or {} more rejections",
        task.getId(),
        approvalThreshold - approvalCount,
        rejectionThreshold - rejectionCount);
    return false;
  }

  private Object resolveMultiApprovalResult(
      String processDefinitionId, String sourceElementId, boolean positive, Object legacyFallback) {
    String scheme =
        bpmnInspector.getExpectedResultForSubprocess(
            processDefinitionId, sourceElementId, positive);
    return scheme != null ? scheme : legacyFallback;
  }

  private Boolean parseApprovalDecision(Object value) {
    final TaskReviewVoteDecision decision = TaskReviewVotes.decisionForResult(value);
    return decision == null ? null : decision == TaskReviewVoteDecision.Approved;
  }

  public boolean isTaskStillOpen(UUID customTaskId) {
    try {
      Task task = taskLookup.getTaskFromCustomTaskId(customTaskId);
      return task != null && !task.isSuspended();
    } catch (Exception e) {
      LOG.debug("Task {} not found or already completed", customTaskId);
      return false;
    }
  }

  /**
   * Returns true when there is an active Flowable runtime task for the given custom task ID.
   * This is used during migration cutover where legacy tasks might be converted to Task entities
   * before `workflowInstanceId` is backfilled.
   */
  public boolean hasActiveRuntimeTask(UUID customTaskId) {
    return isTaskStillOpen(customTaskId);
  }

  public boolean isAwaitingAdditionalVotes(UUID customTaskId) {
    try {
      Task task = taskLookup.getTaskFromCustomTaskId(customTaskId);
      if (task == null || task.isSuspended()) {
        return false;
      }

      TaskService taskService = engine.current().getTaskService();
      Integer approvalThreshold =
          parseThresholdValue(taskService.getVariable(task.getId(), "approvalThreshold"));
      Integer rejectionThreshold =
          parseThresholdValue(taskService.getVariable(task.getId(), "rejectionThreshold"));

      int effectiveApprovalThreshold = approvalThreshold != null ? approvalThreshold : 1;
      int effectiveRejectionThreshold = rejectionThreshold != null ? rejectionThreshold : 1;
      if (effectiveApprovalThreshold <= 1 && effectiveRejectionThreshold <= 1) {
        return false;
      }

      @SuppressWarnings("unchecked")
      List<String> approversList =
          (List<String>) taskService.getVariable(task.getId(), "approversList");
      @SuppressWarnings("unchecked")
      List<String> rejectersList =
          (List<String>) taskService.getVariable(task.getId(), "rejectersList");

      int approvalCount = approversList != null ? approversList.size() : 0;
      int rejectionCount = rejectersList != null ? rejectersList.size() : 0;
      return approvalCount < effectiveApprovalThreshold
          && rejectionCount < effectiveRejectionThreshold;
    } catch (Exception e) {
      LOG.warn("Could not determine multi-approval vote state for task {}", customTaskId, e);
      return false;
    }
  }

  /**
   * Returns workflow instance ID for an active task. Reads the modern task-scoped
   * {@code workflowInstanceId} variable when present. Pre-2.0 umbrella workflows never
   * set that variable — for those, fall back to the {@code workflowInstanceExecutionId}
   * process variable and resolve the OM WorkflowInstance UUID via the state DAO.
   * Returns null if the task is not active or neither variable is present.
   */
  public UUID getRuntimeWorkflowInstanceId(UUID customTaskId) {
    UUID resolvedId = null;
    try {
      Task task = taskLookup.getTaskFromCustomTaskId(customTaskId);
      if (task != null) {
        Object workflowInstanceId =
            engine.current().getTaskService().getVariable(task.getId(), "workflowInstanceId");
        if (workflowInstanceId != null) {
          resolvedId = UUID.fromString(workflowInstanceId.toString());
        } else {
          resolvedId = resolveInstanceIdViaExecutionVariable(task);
        }
      }
    } catch (Exception e) {
      LOG.debug(
          "Could not fetch runtime workflowInstanceId for customTaskId '{}': {}",
          customTaskId,
          e.getMessage());
    }
    return resolvedId;
  }

  private UUID resolveInstanceIdViaExecutionVariable(Task task) {
    UUID resolvedId = null;
    Object executionId =
        engine
            .current()
            .getRuntimeService()
            .getVariable(task.getExecutionId(), WORKFLOW_INSTANCE_EXECUTION_ID_VARIABLE);
    if (executionId != null) {
      CollectionDAO.WorkflowInstanceStateTimeSeriesDAO dao =
          Entity.getCollectionDAO().workflowInstanceStateTimeSeriesDAO();
      String instanceIdStr = dao.findWorkflowInstanceIdByExecutionId(executionId.toString());
      if (instanceIdStr != null) {
        resolvedId = UUID.fromString(instanceIdStr);
      }
    }
    return resolvedId;
  }

  /**
   * Check if a task has multi-approval support by checking for approval threshold variables.
   * Tasks deployed with the new multi-approval feature will have these variables.
   * Legacy tasks won't have them.
   */
  public boolean hasMultiApprovalSupport(UUID customTaskId) {
    try {
      Task task = taskLookup.getTaskFromCustomTaskId(customTaskId);
      if (task == null) {
        return false;
      }

      TaskService taskService = engine.current().getTaskService();
      // Check if the task has approval threshold variable
      // This variable is only present in workflows deployed with multi-approval support
      Object approvalThreshold = taskService.getVariable(task.getId(), "approvalThreshold");
      return approvalThreshold != null;
    } catch (Exception e) {
      LOG.debug(
          "Error checking multi-approval support for task {}: {}", customTaskId, e.getMessage());
      return false;
    }
  }

  public static Integer parseThresholdValue(Object value) {
    if (value == null) {
      return null;
    }
    if (value instanceof Integer integerValue) {
      return integerValue;
    }
    if (value instanceof Number numericValue) {
      return numericValue.intValue();
    }
    if (value instanceof String stringValue && !stringValue.isBlank()) {
      try {
        return Integer.parseInt(stringValue.trim());
      } catch (NumberFormatException e) {
        LOG.warn("Invalid threshold value '{}'", stringValue);
      }
    }
    return null;
  }
}
