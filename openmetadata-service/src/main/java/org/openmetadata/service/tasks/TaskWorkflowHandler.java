/*
 *  Copyright 2024 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.openmetadata.service.tasks;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.service.governance.workflows.Workflow.GLOBAL_NAMESPACE;
import static org.openmetadata.service.governance.workflows.Workflow.REJECTED_BY_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.REJECTION_COMMENT_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.RESULT_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.UPDATED_BY_VARIABLE;
import static org.openmetadata.service.governance.workflows.WorkflowVariableHandler.getNamespacedVariableName;
import static org.openmetadata.service.tasks.TaskFieldTarget.FIELD_PATH;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.json.JsonPatch;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.jsoup.Jsoup;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.schema.governance.workflows.elements.EdgeDefinition;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.tests.TestSuite;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.TableConstraint;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.TaskAvailableTransition;
import org.openmetadata.schema.type.TaskComment;
import org.openmetadata.schema.type.TaskEntityStatus;
import org.openmetadata.schema.type.TaskEntityType;
import org.openmetadata.schema.type.TaskResolution;
import org.openmetadata.schema.type.TaskResolutionType;
import org.openmetadata.schema.type.TaskReviewVote;
import org.openmetadata.schema.type.TaskReviewVoteDecision;
import org.openmetadata.schema.type.TestCaseProposal;
import org.openmetadata.schema.type.change.ChangeSource;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.context.review.MemoryConflictResolution;
import org.openmetadata.service.events.ChangeEventHandler;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.exception.TaskStateConflictException;
import org.openmetadata.service.governance.approval.ApprovalDecisionService;
import org.openmetadata.service.governance.approval.ApprovalDecisionService.ReviewOutcome;
import org.openmetadata.service.governance.approval.ChangeRequestReview;
import org.openmetadata.service.governance.approval.ChangeRequestTasks;
import org.openmetadata.service.governance.workflows.AIAssetApprovalWorkflow;
import org.openmetadata.service.governance.workflows.LifecycleRestart;
import org.openmetadata.service.governance.workflows.OntologyApprovalWorkflow;
import org.openmetadata.service.governance.workflows.OntologyReviewReconciler;
import org.openmetadata.service.governance.workflows.OntologyWorkflowDecision;
import org.openmetadata.service.governance.workflows.StatusUpdateTasks;
import org.openmetadata.service.governance.workflows.WorkflowEventConsumer;
import org.openmetadata.service.governance.workflows.WorkflowHandler;
import org.openmetadata.service.governance.workflows.WorkflowHandler.TaskResolutionOutcome;
import org.openmetadata.service.governance.workflows.WorkflowUnit;
import org.openmetadata.service.governance.workflows.metadata.MetadataCollectionService;
import org.openmetadata.service.jdbi3.DataContractRepository;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.GeneratedTestScope;
import org.openmetadata.service.jdbi3.TaskRepository;
import org.openmetadata.service.jdbi3.TestCaseRepository;
import org.openmetadata.service.jdbi3.WorkflowInstanceRepository;
import org.openmetadata.service.resources.tags.TagLabelUtil;
import org.openmetadata.service.tasks.TaskFormExecutionResolver.TaskExecutionAction;
import org.openmetadata.service.tasks.TaskFormExecutionResolver.TaskExecutionBinding;
import org.openmetadata.service.tasks.TaskFormExecutionResolver.TaskExecutionPlan;
import org.openmetadata.service.tasks.TaskWorkflowLifecycleResolver.WorkflowStartVariables;
import org.openmetadata.service.util.EntityFieldPath;
import org.openmetadata.service.util.EntityFieldUtils;
import org.openmetadata.service.util.FieldPathUtils;
import org.openmetadata.service.util.FieldProperty;
import org.openmetadata.service.util.RestUtil.PatchResponse;

/**
 * Handles workflow integration for Task entities.
 *
 * <p>This handler works directly with Task V2 entities and their workflow lifecycle.
 * Task entity. It integrates with the Flowable-based Governance Workflow system while keeping all
 * task logic in the new system.
 *
 * <p>Key responsibilities:
 * - Coordinate task resolution with WorkflowHandler
 * - Handle multi-approval thresholds
 * - Apply entity changes when task is resolved
 * - Update task status based on workflow outcome
 */
@Slf4j
public class TaskWorkflowHandler {

  static final int DEFAULT_RUNTIME_TASK_READINESS_ATTEMPTS = 6;
  static final long DEFAULT_RUNTIME_TASK_READINESS_DELAY_MILLIS = 50L;
  static final long DEFAULT_RUNTIME_TASK_READINESS_WAIT_MILLIS =
      (DEFAULT_RUNTIME_TASK_READINESS_ATTEMPTS - 1) * DEFAULT_RUNTIME_TASK_READINESS_DELAY_MILLIS;

  /** Suggestion payload {@code source} marking a suggestion an agent produced. */
  private static final String AGENT_SUGGESTION_SOURCE = "Agent";

  private static final ConcurrentHashMap<UUID, RefCountedLock> ONTOLOGY_REVIEW_LOCKS =
      new ConcurrentHashMap<>();

  private static final class RefCountedLock {
    private final ReentrantLock lock = new ReentrantLock();
    private final AtomicInteger users = new AtomicInteger();
  }

  /**
   * Serializes same-process votes and approve-and-publish calls on one ontology review task so
   * concurrent reviewers on the same server do not collide on the workflow runtime row.
   */
  public static <T> T serializeOntologyReview(final UUID taskId, final Supplier<T> action) {
    final RefCountedLock entry =
        ONTOLOGY_REVIEW_LOCKS.compute(
            taskId,
            (ignored, existing) -> {
              final RefCountedLock target = existing == null ? new RefCountedLock() : existing;
              target.users.incrementAndGet();
              return target;
            });
    entry.lock.lock();
    try {
      return action.get();
    } finally {
      entry.lock.unlock();
      ONTOLOGY_REVIEW_LOCKS.computeIfPresent(
          taskId, (ignored, existing) -> existing.users.decrementAndGet() == 0 ? null : existing);
    }
  }

  static boolean isBlankReviewComment(final String comment) {
    final boolean blank;
    if (nullOrEmpty(comment)) {
      blank = true;
    } else {
      final String plain = Jsoup.parse(comment).text().replace('\u00A0', ' ');
      blank = plain.isBlank();
    }
    return blank;
  }

  private static TaskWorkflowHandler instance;
  private final int runtimeTaskReadinessAttempts;
  private final long runtimeTaskReadinessDelayMillis;
  private final Function<UUID, Task> taskRefresher;

  private TaskWorkflowHandler() {
    this(DEFAULT_RUNTIME_TASK_READINESS_ATTEMPTS, DEFAULT_RUNTIME_TASK_READINESS_DELAY_MILLIS);
  }

  TaskWorkflowHandler(int runtimeTaskReadinessAttempts, long runtimeTaskReadinessDelayMillis) {
    this(
        runtimeTaskReadinessAttempts,
        runtimeTaskReadinessDelayMillis,
        TaskWorkflowHandler::defaultTaskRefresh);
  }

  TaskWorkflowHandler(
      int runtimeTaskReadinessAttempts,
      long runtimeTaskReadinessDelayMillis,
      Function<UUID, Task> taskRefresher) {
    this.runtimeTaskReadinessAttempts = Math.max(1, runtimeTaskReadinessAttempts);
    this.runtimeTaskReadinessDelayMillis = Math.max(0L, runtimeTaskReadinessDelayMillis);
    this.taskRefresher = taskRefresher;
  }

  private static Task defaultTaskRefresh(final UUID taskId) {
    final TaskRepository taskRepository = (TaskRepository) Entity.getEntityRepository(Entity.TASK);
    return taskRepository.get(null, taskId, taskRepository.getFields("*"), Include.ALL, false);
  }

  public static synchronized TaskWorkflowHandler getInstance() {
    if (instance == null) {
      instance = new TaskWorkflowHandler();
    }
    return instance;
  }

  /**
   * Resolve a task with the given resolution.
   *
   * <p>This method:
   * 1. Validates the user can resolve the task
   * 2. Notifies the Flowable workflow (if task is workflow-managed)
   * 3. Checks multi-approval thresholds
   * 4. If threshold met, applies entity changes and updates task status
   * 5. If threshold not met, task stays Open waiting for more approvals
   *
   * @param task The task to resolve
   * @param transitionId ID of the transition to follow (from availableTransitions)
   * @param requestedResolutionType The requested resolution type (Approved, Rejected, etc.)
   * @param newValue Optional new value to apply (for update tasks)
   * @param resolvedPayload Optional structured payload for the resolution
   * @param comment Optional comment from the resolver
   * @param user The user resolving the task
   * @return The updated task. Workflow-managed tasks may remain open while waiting for more
   *     approvals.
   */
  public Task resolveTask(
      Task task,
      String transitionId,
      TaskResolutionType requestedResolutionType,
      String newValue,
      Object resolvedPayload,
      String comment,
      String user) {
    return resolveTask(
        task,
        transitionId,
        requestedResolutionType,
        newValue,
        resolvedPayload,
        comment,
        user,
        null);
  }

  /**
   * Resolve a task, first recording the resolver's decision in the catalog when the task reviews a
   * change request. {@code review} names the revision the resolver reviewed and, when they decided
   * change by change, their decision on each. The entity change the resolution causes cannot cancel
   * the task (ADR:2026-12-09-resolving-a-task-is-never-cancelled-by-its-own-entity-change).
   */
  public Task resolveTask(
      Task task,
      String transitionId,
      TaskResolutionType requestedResolutionType,
      String newValue,
      Object resolvedPayload,
      String comment,
      String user,
      ChangeRequestReview review) {
    final ResolutionRequest request =
        new ResolutionRequest(
            transitionId,
            requestedResolutionType,
            newValue,
            resolvedPayload,
            comment,
            user,
            review);
    final Task resolved;
    if (OntologyApprovalWorkflow.isReview(task)) {
      resolved =
          serializeOntologyReview(
              task.getId(), () -> resolveTaskInScope(refreshOntologyReviewTask(task), request));
    } else {
      resolved = resolveTaskInScope(task, request);
    }
    return resolved;
  }

  /**
   * Resolve a task with workflow integration.
   *
   * <p>Checks the resolution against the task's form and request first, then resolves it with
   * {@link #resolveTask}.
   *
   * @param task The task to resolve
   * @param transitionId ID of the transition to follow (from availableTransitions)
   * @param resolutionType The resolution type (Approved, Rejected, etc.)
   * @param newValue Optional new value to apply (for update tasks)
   * @param resolvedPayload Optional structured payload for the resolution
   * @param comment Optional comment from the resolver
   * @param user The user resolving the task
   * @return The updated task, or null if still waiting for more approvals
   */
  public Task resolveTaskWithWorkflow(
      Task task,
      String transitionId,
      TaskResolutionType resolutionType,
      String newValue,
      Object resolvedPayload,
      String comment,
      String user) {
    return resolveTaskWithWorkflow(
        task, transitionId, resolutionType, newValue, resolvedPayload, comment, user, null);
  }

  public Task resolveTaskWithWorkflow(
      Task task,
      String transitionId,
      TaskResolutionType resolutionType,
      String newValue,
      Object resolvedPayload,
      String comment,
      String user,
      ChangeRequestReview review) {
    TaskFieldValidator.validateResolutionPayloadAgainstFormSchema(
        task, transitionId, resolvedPayload, newValue);
    StatusUpdateTasks.requireUnchangedRequest(task, resolvedPayload);
    if (resolutionType == TaskResolutionType.Approved || "approve".equals(transitionId)) {
      StatusUpdateTasks.requireStillOffered(task);
    }
    boolean clearingIncidentAssignment =
        task.getType() == TaskEntityType.TestCaseResolution
            && (IncidentWorkflowStages.NEW_TRANSITION_ID.equals(transitionId)
                || (IncidentWorkflowStages.ACK_TRANSITION_ID.equals(transitionId)
                    && IncidentWorkflowStages.ASSIGNED_STAGE_ID.equals(task.getWorkflowStageId())));
    List<EntityReference> previousAssignees = List.of();
    if (clearingIncidentAssignment) {
      Task current = currentTask(task.getId());
      TaskRepository.requireIncidentReturnTransition(current, transitionId);
      previousAssignees = listOrEmpty(current.getAssignees());
      ObjectNode payload =
          resolvedPayload == null
              ? JsonUtils.getObjectMapper().createObjectNode()
              : (ObjectNode) JsonUtils.valueToTree(resolvedPayload);
      payload.putArray("assignees");
      resolvedPayload = payload;
      task = current;
    }
    try {
      return resolveTask(
          task, transitionId, resolutionType, newValue, resolvedPayload, comment, user, review);
    } catch (RuntimeException failure) {
      // The stage callback clears assignment in the same write as the stage change. If it never
      // commits, restore only the process variables; the persisted assignment is still intact.
      if (clearingIncidentAssignment) {
        Task current = currentTask(task.getId());
        if (Objects.equals(current.getWorkflowStageId(), task.getWorkflowStageId())) {
          WorkflowHandler handler = WorkflowHandler.getInstance();
          handler.setProcessVariable(
              task.getId(),
              WorkflowStartVariables.TASK_ASSIGNEES,
              JsonUtils.pojoToJson(previousAssignees));
          handler.setProcessVariable(
              task.getId(),
              WorkflowStartVariables.INCIDENT_ASSIGNEES_CLEARED,
              previousAssignees.isEmpty());
        }
      }
      throw failure;
    }
  }

  private static Task currentTask(UUID taskId) {
    TaskRepository taskRepository = (TaskRepository) Entity.getEntityRepository(Entity.TASK);
    return taskRepository.get(null, taskId, taskRepository.getFields("*"));
  }

  private record ResolutionRequest(
      String transitionId,
      TaskResolutionType requestedResolutionType,
      String newValue,
      Object resolvedPayload,
      String comment,
      String user,
      ChangeRequestReview review) {}

  private Task refreshOntologyReviewTask(final Task task) {
    final Task current = taskRefresher.apply(task.getId());
    return current == null ? task : current;
  }

  private Task resolveTaskInScope(final Task task, final ResolutionRequest request) {
    // Taken before the row locks, as its other holders do, until they move to WorkflowUnit too.
    try (TaskResolutionScope ignored = TaskResolutionScope.open(task.getId())) {
      return WorkflowUnit.forTask(task)
          .requireUndecided(
              locked ->
                  resolveInScope(
                      locked,
                      request.transitionId(),
                      request.requestedResolutionType(),
                      request.newValue(),
                      request.resolvedPayload(),
                      request.comment(),
                      request.user(),
                      request.review()));
    }
  }

  private Task resolveInScope(
      Task task,
      String transitionId,
      TaskResolutionType requestedResolutionType,
      String newValue,
      Object resolvedPayload,
      String comment,
      String user,
      ChangeRequestReview review) {
    UUID taskId = task.getId();
    TaskAvailableTransition selectedTransition =
        TaskWorkflowLifecycleResolver.findTransition(task, transitionId);
    TaskResolutionType effectiveResolutionType =
        resolveResolutionType(task, requestedResolutionType, selectedTransition);
    LOG.info(
        "[TaskWorkflowHandler] Resolving task: id='{}', transitionId='{}', resolutionType='{}', user='{}'",
        taskId,
        transitionId,
        effectiveResolutionType,
        user);
    TaskFieldTarget.requireToApply(task, effectiveResolutionType, resolvedPayload);
    TableConstraintSuggestion.requireNoNewKeys(task, resolvedPayload, newValue);
    if (isPositiveResolution(effectiveResolutionType)) {
      TableConstraintSuggestion.requireSameSuggestionType(task, resolvedPayload);
      TableConstraintSuggestion.requireToApply(task, resolvedPayload, newValue);
      TestCaseSuggestion.requireToApply(task, resolvedPayload, newValue);
    }

    ReviewOutcome outcome =
        ApprovalDecisionService.recordForTask(task, effectiveResolutionType, review, comment, user);
    if (outcome == ReviewOutcome.WAIT) {
      LOG.info(
          "[TaskWorkflowHandler] Recorded {}'s decision on task '{}'; no change is agreed yet",
          user,
          taskId);
      return refreshTask(taskId);
    }
    // A review decided change by change routes the workflow by what the reviewers agreed on: a
    // partial outcome is settled inside the approval step without resolving the task, which stays
    // open with the changes still pending.
    String routedTransition = outcome == ReviewOutcome.NONE ? transitionId : outcome.transition();
    TaskResolutionType routedResolution = routedResolution(outcome, effectiveResolutionType);
    TaskAvailableTransition routedSelection =
        outcome == ReviewOutcome.NONE ? selectedTransition : null;

    // During migration cutover, legacy workflow tasks can be converted to Task entities before
    // workflowInstanceId is backfilled. Runtime-task presence is the source of truth in that case.
    boolean isWorkflowManaged = isWorkflowManaged(task);
    if (OntologyApprovalWorkflow.isReview(task)) {
      if (!isWorkflowManaged || resolvedPayload != null || newValue != null) {
        throw TaskStateConflictException.of(
            "Ontology review must complete its workflow task without changing the reviewed content");
      }
      OntologyApprovalWorkflow.validate(task, user);
    }

    if (isWorkflowManaged) {
      return resolveWorkflowTask(
          task,
          routedTransition,
          routedResolution,
          routedSelection,
          newValue,
          resolvedPayload,
          comment,
          user);
    } else {
      return resolveStandaloneTask(
          task,
          effectiveResolutionType,
          selectedTransition,
          newValue,
          resolvedPayload,
          comment,
          user);
    }
  }

  private static boolean isMetricApprovalTask(Task task) {
    return task != null
        && task.getType() == TaskEntityType.RequestApproval
        && task.getAbout() != null
        && Entity.METRIC.equals(task.getAbout().getType());
  }

  /**
   * Resolve a task that is managed by a Flowable workflow.
   */
  private Task resolveWorkflowTask(
      Task task,
      String transitionId,
      TaskResolutionType resolutionType,
      TaskAvailableTransition selectedTransition,
      String newValue,
      Object resolvedPayload,
      String comment,
      String user) {
    UUID taskId = task.getId();
    WorkflowHandler workflowHandler = WorkflowHandler.getInstance();
    TaskRepository taskRepository = (TaskRepository) Entity.getEntityRepository(Entity.TASK);
    List<EntityReference> payloadAssignees = extractAssigneesFromPayload(resolvedPayload);
    boolean ontologyReview = OntologyApprovalWorkflow.isReview(task);
    boolean requiresRuntimeTaskReadiness = isMetricApprovalTask(task) || ontologyReview;

    if (requiresRuntimeTaskReadiness && TaskRepository.isTerminalStatus(task.getStatus())) {
      throw new IllegalStateException(
          String.format("Task '%s' is already in status '%s'", taskId, task.getStatus()));
    }
    if (requiresRuntimeTaskReadiness && !awaitActiveRuntimeTask(workflowHandler, taskId)) {
      throw new IllegalStateException(
          String.format(
              "Flowable runtime task for workflow-managed task '%s' is unavailable; retry the resolution",
              taskId));
    }
    // Settle before anything is written to the workflow: process variables set on a runtime task
    // Flowable cannot see yet are dropped without an error, so a task still not visible after the
    // wait is refused while nothing has reached the workflow and a retry is safe.
    if (!requiresRuntimeTaskReadiness
        && isRuntimeTaskStillBeingCommitted(workflowHandler, task)
        && !awaitActiveRuntimeTask(workflowHandler, taskId)) {
      throw workflowStillPreparing(taskId);
    }
    if (ontologyReview) {
      OntologyApprovalWorkflow.validateRuntime(task);
    }

    Map<String, Object> variables = new HashMap<>();
    AIAssetApprovalWorkflow.recordSkillReview(task, user, variables);
    if (payloadAssignees != null && !payloadAssignees.isEmpty()) {
      task = persistWorkflowAssignees(taskRepository, task, payloadAssignees, user);
    }

    variables.put(RESULT_VARIABLE, resolveWorkflowResult(task, transitionId, resolutionType));
    variables.put(UPDATED_BY_VARIABLE, user);
    if (transitionId != null) {
      variables.put("transitionId", transitionId);
    }
    if (newValue != null) {
      variables.put("newValue", newValue);
    }
    if (resolvedPayload != null) {
      variables.put("payload", serializeWorkflowVariable(resolvedPayload));
    }

    // If the caller supplied explicit assignees via the resolve payload, set
    // taskAssignees at process instance scope with its raw name — matching how
    // TaskWorkflowLifecycleResolver.buildWorkflowStartVariables stores it at
    // workflow start. This is read by SetApprovalAssigneesImpl via
    // execution.getVariable("taskAssignees"). We must NOT push this through
    // transformToNodeVariables: that prefixes every key with the source stage
    // name, producing e.g. "AckStage_taskAssignees" which nobody reads.
    //
    // Known limitation: a single global variable works for the current
    // sequential incident workflow but would collide with parallel tasks.
    if (payloadAssignees != null) {
      workflowHandler.setProcessVariable(
          taskId, "taskAssignees", serializeWorkflowVariable(payloadAssignees));
      if (task.getType() == TaskEntityType.TestCaseResolution) {
        workflowHandler.setProcessVariable(
            taskId, WorkflowStartVariables.INCIDENT_ASSIGNEES_CLEARED, payloadAssignees.isEmpty());
      }
    }

    final boolean rejection = isRejection(resolutionType, selectedTransition);
    final String resolvedComment =
        rejection && nullOrEmpty(comment)
            ? latestCommentBy(
                user,
                taskRepository
                    .get(null, taskId, taskRepository.getFields("comments"))
                    .getComments())
            : comment;
    if (rejection) {
      if (ontologyReview && isBlankReviewComment(resolvedComment)) {
        throw new BadRequestException("A rejection requires a reason");
      }
      recordRejection(workflowHandler, taskId, resolvedComment, user);
    }

    // Resolve in Flowable workflow. A null namespace map means the runtime user task never
    // materialised (async advance timed out) — completing with no variables would drop the
    // transition result and mis-evaluate the outgoing gateway, so treat it as a failed resolve.
    Map<String, Object> namespacedVariables =
        workflowHandler.transformToNodeVariables(taskId, variables);
    if (ontologyReview && namespacedVariables != null) {
      TaskResolutionType decision =
          resolutionType != null
              ? resolutionType
              : TaskWorkflowLifecycleResolver.isApproveTransition(selectedTransition)
                  ? TaskResolutionType.Approved
                  : TaskResolutionType.Rejected;
      OntologyApprovalWorkflow.recordDecision(
          task,
          new OntologyWorkflowDecision(
              taskId,
              task.getOntologyReview(),
              decision,
              user,
              List.of(user),
              selectedTransition,
              resolvedComment),
          namespacedVariables);
    }
    final TaskReviewVoteDecision voteDecision =
        TaskReviewVotes.decisionForResult(variables.get(RESULT_VARIABLE));
    final String voteProcessId;
    if (namespacedVariables != null
        && voteDecision != null
        && workflowHandler.hasMultiApprovalSupport(taskId)) {
      voteProcessId = workflowHandler.approvalTaskContext(taskId).processInstanceId();
      namespacedVariables.put(
          TaskReviewVotes.variable(taskId),
          JsonUtils.pojoToJson(
              List.of(
                  TaskReviewVotes.vote(
                      task,
                      Entity.getEntityReferenceByName(Entity.USER, user, Include.NON_DELETED),
                      voteDecision,
                      resolvedComment,
                      System.currentTimeMillis()))));
    } else {
      voteProcessId = null;
    }
    TaskResolutionOutcome ontologyOutcome =
        ontologyReview && namespacedVariables != null
            ? workflowHandler.resolveTaskOutcome(taskId, namespacedVariables)
            : null;
    boolean workflowSuccess =
        ontologyReview
            ? ontologyOutcome != null
                && ontologyOutcome != TaskResolutionOutcome.RESOLUTION_FAILED
                && ontologyOutcome != TaskResolutionOutcome.PROCESS_FAILED
            : namespacedVariables != null
                && workflowHandler.resolveTask(taskId, namespacedVariables);

    if (!workflowSuccess) {
      if (!workflowHandler.hasActiveRuntimeTask(taskId)) {
        // Governed approval tasks must not bypass their approval workflow when the runtime
        // task disappears between the readiness check and resolution.
        if (requiresRuntimeTaskReadiness) {
          throw TaskStateConflictException.of(
              String.format(
                  "Flowable runtime task for workflow-managed approval task '%s' disappeared while resolving transition '%s'; the task was not finalized",
                  taskId,
                  transitionId != null ? transitionId : defaultWorkflowResult(resolutionType)));
        }
        if (resolutionType == null) {
          throw TaskStateConflictException.of(
              String.format(
                  "Non-terminal transition '%s' failed for task '%s' and no active Flowable task exists",
                  transitionId, taskId));
        }
        if (TaskRepository.isTerminalStatus(task.getStatus())) {
          throw TaskStateConflictException.of(
              String.format("Task '%s' is already in status '%s'", taskId, task.getStatus()));
        }
        // The task row commits before the workflow's own transaction, so a live instance without
        // its runtime task has not finished creating it. Closing the task directly would leave the
        // workflow waiting on a task nobody can resolve any more.
        if (isWorkflowStillRunning(task)) {
          throw workflowStillPreparing(taskId);
        }
        LOG.warn(
            "[TaskWorkflowHandler] No active Flowable runtime task found for '{}'; applying direct task resolution fallback",
            taskId);
        return applyTaskResolution(
            task,
            resolutionType,
            selectedTransition,
            newValue,
            resolvedPayload,
            resolvedComment,
            user,
            null);
      }
      // The variable lookup ran before the runtime task committed and nothing reached the
      // workflow, so the caller can retry against the task that now exists.
      if (namespacedVariables == null) {
        throw workflowStillPreparing(taskId);
      }
      throw TaskStateConflictException.of(
          String.format(
              "Workflow resolution failed for task '%s' on transition '%s'",
              taskId, transitionId != null ? transitionId : defaultWorkflowResult(resolutionType)));
    }

    final boolean waitingForVotes =
        resolutionType != null
            && (ontologyReview
                ? ontologyOutcome == TaskResolutionOutcome.WAITING_FOR_VOTES
                : workflowHandler.isAwaitingAdditionalVotes(taskId));
    if (waitingForVotes) {
      LOG.info("[TaskWorkflowHandler] Task '{}' still open, waiting for more approvals", taskId);
      persistEditedWorkflowPayload(task, resolvedPayload, newValue, user);
    }
    final List<TaskReviewVote> recordedVotes =
        voteProcessId == null ? null : workflowHandler.recordedReviewVotes(voteProcessId, taskId);
    if (recordedVotes != null
        && (waitingForVotes
            || resolutionType == null
            || ontologyOutcome == TaskResolutionOutcome.STAGE_ADVANCED)) {
      taskRepository.recordReviewVotes(taskId, recordedVotes, user);
    }

    // Non-terminal transition: the next stage's CreateTask already updated the Task
    // entity with the correct stageId, status, and availableTransitions. No resolution needed.
    if (resolutionType == null) {
      LOG.info(
          "[TaskWorkflowHandler] Non-terminal transition '{}' for task '{}' — workflow advanced, no resolution applied",
          transitionId,
          taskId);
      if (TaskWorkflowLifecycleResolver.isApproveTransition(selectedTransition)) {
        captureApprover(taskRepository, taskId, user);
      }
      return refreshTask(taskId);
    }

    if (waitingForVotes) {
      return refreshTask(taskId);
    }

    // Task threshold met, apply resolution
    if (ontologyReview) {
      new OntologyReviewReconciler(Entity.getCollectionDAO()).reconcile(taskId);
      return refreshTask(taskId);
    }
    return applyTaskResolution(
        task,
        resolutionType,
        selectedTransition,
        newValue,
        resolvedPayload,
        resolvedComment,
        user,
        recordedVotes);
  }

  private static boolean isRejection(
      final TaskResolutionType resolutionType, final TaskAvailableTransition selectedTransition) {
    return resolutionType == TaskResolutionType.Rejected
        || (selectedTransition != null
            && selectedTransition.getTargetTaskStatus() == TaskEntityStatus.Rejected);
  }

  /**
   * The user's latest comment on the task: a reviewer can explain in the task thread and then
   * reject without a comment of their own.
   */
  static String latestCommentBy(final String user, final List<TaskComment> comments) {
    return listOrEmpty(comments).stream()
        .filter(posted -> posted.getAuthor() != null && user.equals(posted.getAuthor().getName()))
        .max(
            Comparator.comparing(
                TaskComment::getCreatedAt, Comparator.nullsFirst(Comparator.naturalOrder())))
        .map(TaskComment::getMessage)
        .orElse(null);
  }

  // The steps after a rejected approval read why it was rejected and by whom, e.g. to ask the
  // asset's owners for a revision. A rejection without a reason clears an earlier one.
  private static void recordRejection(
      final WorkflowHandler workflowHandler,
      final UUID taskId,
      final String comment,
      final String user) {
    workflowHandler.setProcessVariable(
        taskId, getNamespacedVariableName(GLOBAL_NAMESPACE, REJECTION_COMMENT_VARIABLE), comment);
    workflowHandler.setProcessVariable(
        taskId, getNamespacedVariableName(GLOBAL_NAMESPACE, REJECTED_BY_VARIABLE), user);
  }

  private boolean awaitActiveRuntimeTask(WorkflowHandler workflowHandler, UUID taskId) {
    boolean isActive = workflowHandler.hasActiveRuntimeTask(taskId);
    int attempt = 1;
    while (!isActive && attempt < runtimeTaskReadinessAttempts && waitForRuntimeTaskRetry(taskId)) {
      isActive = workflowHandler.hasActiveRuntimeTask(taskId);
      attempt++;
    }
    return isActive;
  }

  private boolean waitForRuntimeTaskRetry(UUID taskId) {
    boolean completed = true;
    try {
      TimeUnit.MILLISECONDS.sleep(runtimeTaskReadinessDelayMillis);
    } catch (InterruptedException exception) {
      Thread.currentThread().interrupt();
      completed = false;
      LOG.warn(
          "[TaskWorkflowHandler] Interrupted while waiting for Flowable runtime task '{}'", taskId);
    }
    return completed;
  }

  private Task persistWorkflowAssignees(
      TaskRepository taskRepository, Task task, List<EntityReference> assignees, String user) {
    try {
      Task currentTask = taskRepository.get(null, task.getId(), taskRepository.getFields("*"));
      Task updatedTask = JsonUtils.deepCopy(currentTask, Task.class);
      updatedTask.setAssignees(assignees);
      updatedTask.setUpdatedBy(user);
      updatedTask.setUpdatedAt(System.currentTimeMillis());

      return taskRepository.update(null, currentTask, updatedTask, user).getEntity();
    } catch (Exception e) {
      LOG.warn(
          "[TaskWorkflowHandler] Failed to persist assignees for workflow task '{}': {}",
          task.getId(),
          e.getMessage());
      return task;
    }
  }

  private void captureApprover(TaskRepository taskRepository, UUID taskId, String user) {
    try {
      EntityReference approver =
          Entity.getEntityReferenceByName(Entity.USER, user, Include.NON_DELETED);
      taskRepository.persistApprover(taskId, approver, user);
    } catch (Exception e) {
      // Pass the exception so SLF4J appends the full stack trace — losing it makes
      // production approver-capture failures effectively undiagnosable.
      LOG.warn("[TaskWorkflowHandler] Failed to capture approver for task '{}'", taskId, e);
    }
  }

  /**
   * Resolve a standalone task (not managed by a workflow).
   */
  private Task resolveStandaloneTask(
      Task task,
      TaskResolutionType resolutionType,
      TaskAvailableTransition selectedTransition,
      String newValue,
      Object resolvedPayload,
      String comment,
      String user) {
    return applyTaskResolution(
        task, resolutionType, selectedTransition, newValue, resolvedPayload, comment, user, null);
  }

  /**
   * Apply the task resolution: update entity and mark task as resolved.
   */
  private Task applyTaskResolution(
      Task task,
      TaskResolutionType resolutionType,
      TaskAvailableTransition selectedTransition,
      String newValue,
      Object resolvedPayload,
      String comment,
      String user,
      List<TaskReviewVote> reviewVotes) {
    UUID taskId = task.getId();
    TaskRepository taskRepository = (TaskRepository) Entity.getEntityRepository(Entity.TASK);
    boolean approved = isPositiveResolution(resolutionType);

    LOG.info(
        "[TaskWorkflowHandler] applyTaskResolution: taskId='{}', approved={}, newValue='{}', aboutPresent={}",
        taskId,
        approved,
        newValue != null
            ? (newValue.length() > 50 ? newValue.substring(0, 50) + "..." : newValue)
            : "null",
        task.getAbout() != null);

    // The text is decided on the entity as it is before the change, and posted only after the
    // change returns, so a resolution whose change throws leaves no comment on the open task.
    Optional<String> commentMessage =
        resolutionCommentOrEmpty(task, approved, resolvedPayload, newValue);

    // A memory conflict review decides on rejection too, and a refused decision must fail the
    // resolution. Other types mutate the target entity only on positive resolutions.
    if (MemoryConflictResolution.decides(task)) {
      MemoryConflictResolution.decide(task, resolutionType, comment, user, resolvedPayload);
    } else if (MetadataCollectionService.decides(task)) {
      // A metadata completion task changes no entity: resolving it re-checks the fields it asks
      // for.
      MetadataCollectionService.requireFilledIn(task);
    } else if (approved && task.getAbout() != null) {
      applyEntityChanges(task, approved, newValue, resolvedPayload, user);
    } else {
      LOG.info(
          "[TaskWorkflowHandler] Skipping entity changes: approved={}, aboutPresent={}",
          approved,
          task.getAbout() != null);
    }

    postResolutionComment(task, taskRepository, commentMessage, user);

    EntityReference resolvedByRef =
        Entity.getEntityReferenceByName(Entity.USER, user, Include.NON_DELETED);

    TaskResolution resolution =
        new TaskResolution()
            .withType(resolutionType)
            .withResolvedBy(resolvedByRef)
            .withResolvedAt(System.currentTimeMillis())
            .withNewValue(newValue)
            .withComment(comment)
            .withPayload(resolvedPayload);

    task = taskRepository.resolveTask(task, resolution, selectedTransition, user, reviewVotes);

    LOG.info(
        "[TaskWorkflowHandler] Task '{}' resolved: status={}, resolution={}",
        taskId,
        task.getStatus(),
        resolutionType);

    return refreshTask(taskId, task);
  }

  public static Object mergeResolutionPayload(Task task, Object resolvedPayload, String newValue) {
    if (task == null) {
      return resolvedPayload;
    }

    Map<String, Object> mergedPayload = new LinkedHashMap<>();
    if (task.getPayload() != null) {
      mergedPayload.putAll(
          JsonUtils.convertValue(task.getPayload(), new TypeReference<Map<String, Object>>() {}));
    }
    if (resolvedPayload != null) {
      mergedPayload.putAll(
          JsonUtils.convertValue(resolvedPayload, new TypeReference<Map<String, Object>>() {}));
    }

    TaskExecutionBinding binding = TaskFormExecutionResolver.resolve(task);
    if (newValue != null
        && binding.valueField() != null
        && !mergedPayload.containsKey(binding.valueField())) {
      mergedPayload.put(binding.valueField(), newValue);
    }

    return mergedPayload;
  }

  private void persistEditedWorkflowPayload(
      Task task, Object resolvedPayload, String newValue, String user) {
    if (resolvedPayload == null && newValue == null) {
      return;
    }

    try {
      TaskRepository taskRepository = (TaskRepository) Entity.getEntityRepository(Entity.TASK);
      task.setPayload(mergeResolutionPayload(task, resolvedPayload, newValue));
      task.setUpdatedBy(user);
      task.setUpdatedAt(System.currentTimeMillis());
      taskRepository.createOrUpdate(null, task, user);
    } catch (Exception e) {
      LOG.warn(
          "[TaskWorkflowHandler] Failed to persist edited payload for workflow task '{}': {}",
          task.getId(),
          e.getMessage());
    }
  }

  private Optional<String> resolutionCommentOrEmpty(
      Task task, boolean approved, Object resolvedPayload, String newValue) {
    try {
      return resolutionComment(task, approved, resolvedPayload, newValue);
    } catch (Exception e) {
      LOG.warn(
          "[TaskWorkflowHandler] Failed to build resolution comment for task '{}': {}",
          task.getId(),
          e.getMessage());
      return Optional.empty();
    }
  }

  /**
   * Add the resolution's comment to the task as the resolver. The comment holds the text decided
   * before the change: the constraint a table constraint approval adds, or that the table already
   * has, or the value an approval of another type carries. It is posted after the change returns
   * and before the task is resolved, so a change that throws leaves no comment. A comment that
   * cannot be written never fails a resolution that was applied.
   */
  private void postResolutionComment(
      Task task, TaskRepository taskRepository, Optional<String> commentMessage, String user) {
    try {
      if (commentMessage.isPresent()) {
        EntityReference authorRef =
            Entity.getEntityReferenceByName(Entity.USER, user, Include.NON_DELETED);

        TaskComment comment =
            new TaskComment()
                .withId(UUID.randomUUID())
                .withMessage(commentMessage.get())
                .withAuthor(authorRef)
                .withCreatedAt(System.currentTimeMillis());

        taskRepository.addComment(task, comment);
        LOG.info(
            "[TaskWorkflowHandler] Added resolution comment to task '{}' by user '{}'",
            task.getId(),
            user);
      }
    } catch (Exception e) {
      LOG.warn(
          "[TaskWorkflowHandler] Failed to add resolution comment to task '{}': {}",
          task.getId(),
          e.getMessage());
    }
  }

  /**
   * The audit comment of a resolution, when it has one. A table constraint suggestion's approval
   * names the constraint it adds, because a new value never changes that constraint. Every other
   * task has a comment only when the approver gave a value that differs from the suggestion.
   */
  static Optional<String> resolutionComment(
      Task task, boolean approved, Object resolvedPayload, String newValue) {
    Optional<String> commentMessage = Optional.empty();
    if (approved && TableConstraintSuggestion.isTableConstraint(task)) {
      commentMessage =
          Optional.of(TableConstraintSuggestion.resolutionComment(task, resolvedPayload, newValue));
    } else if (approved && TestCaseSuggestion.isTestCase(task)) {
      commentMessage =
          Optional.of(TestCaseSuggestion.resolutionComment(task, resolvedPayload, newValue));
    } else if (approved && newValue != null && !newValue.isEmpty()) {
      commentMessage =
          providesNewValue(task, newValue)
              ? Optional.of(buildResolutionCommentMessage(task.getType(), newValue))
              : Optional.empty();
    }
    return commentMessage;
  }

  private static boolean providesNewValue(Task task, String newValue) {
    String originalSuggestion = null;
    if (task.getPayload() != null) {
      originalSuggestion =
          JsonUtils.valueToTree(task.getPayload()).path("suggestedValue").asText(null);
    }
    return originalSuggestion == null
        || originalSuggestion.isEmpty()
        || !originalSuggestion.equals(newValue);
  }

  /**
   * Build a comment message based on task type and the applied value.
   */
  private static String buildResolutionCommentMessage(TaskEntityType taskType, String newValue) {
    String truncatedValue = newValue.length() > 200 ? newValue.substring(0, 200) + "..." : newValue;

    return switch (taskType) {
      case DescriptionUpdate -> String.format("Resolved with description: %s", truncatedValue);
      case TagUpdate -> String.format("Resolved with tags: %s", truncatedValue);
      default -> String.format("Resolved with value: %s", truncatedValue);
    };
  }

  /**
   * Apply changes to the entity based on task type and payload.
   */
  private void applyEntityChanges(
      Task task, boolean approved, String newValue, Object resolvedPayload, String user) {
    TaskEntityType taskType = task.getType();
    EntityReference aboutRef = task.getAbout();
    TaskExecutionBinding binding = TaskFormExecutionResolver.resolve(task);
    TaskExecutionPlan executionPlan = TaskFormExecutionResolver.resolveExecutionPlan(task);
    Object effectivePayload = mergeResolutionPayload(task, resolvedPayload, newValue);

    LOG.info(
        "[TaskWorkflowHandler] applyEntityChanges called: taskId='{}', taskType={}, newValue='{}', aboutRef={}",
        task.getId(),
        taskType,
        newValue != null
            ? (newValue.length() > 50 ? newValue.substring(0, 50) + "..." : newValue)
            : "null",
        aboutRef != null ? aboutRef.getFullyQualifiedName() : "null");

    if (aboutRef == null) {
      LOG.warn("[TaskWorkflowHandler] aboutRef is null, skipping entity changes");
      return;
    }

    // A change request's task publishes through its workflow's commit step, which applies exactly
    // the reviewed change, so the task form's own entity actions do not run.
    if (ChangeRequestTasks.reviewsChangeRequest(task)) {
      LOG.debug(
          "[TaskWorkflowHandler] Task '{}' reviews a change request, skipping entity changes",
          task.getId());
      return;
    }

    try {
      EntityInterface<?> entity = Entity.getEntity(aboutRef, "*", Include.ALL);
      EntityRepository<?> repository = Entity.getEntityRepository(aboutRef.getType());

      // No task form changes what approving a table constraint does: it adds the constraint and
      // nothing else, and rejecting it writes nothing, whatever handler and actions the form names.
      if (TableConstraintSuggestion.isKeyRestricted(task)) {
        if (approved) {
          applySuggestion(task, effectivePayload, entity, repository, user);
        }
        return;
      }

      List<TaskExecutionAction> actions =
          approved ? executionPlan.approveActions() : executionPlan.rejectActions();
      if (actions == null || actions.isEmpty()) {
        if (approved && binding.handlerType() == TaskFormExecutionResolver.HandlerType.SUGGESTION) {
          applySuggestion(task, effectivePayload, entity, repository, user);
        } else {
          LOG.debug("No entity changes configured for task type: {}", taskType);
        }

        return;
      }

      executeConfiguredActions(actions, task, entity, repository, user, effectivePayload, newValue);
      if (approved && taskType == TaskEntityType.StatusUpdate) {
        LifecycleRestart.afterApprovedRequest(
            aboutRef, StatusUpdateTasks.requestedStage(task), user);
      }
    } catch (Exception e) {
      LOG.error(
          "[TaskWorkflowHandler] Failed to apply entity changes for task '{}'", task.getId(), e);
      if (TableConstraintSuggestion.isKeyRestricted(task)
          || StatusUpdateTasks.isMoveStillPending(task)) {
        // The task stays open: approving it must not report a change that was not applied.
        throw e;
      }
    }
  }

  private void executeConfiguredActions(
      List<TaskExecutionAction> actions,
      Task task,
      EntityInterface<?> entity,
      EntityRepository<?> repository,
      String user,
      Object payload,
      String newValue) {
    for (TaskExecutionAction action : actions) {
      switch (action.actionType()) {
        case SET_DESCRIPTION -> applyDescriptionAction(
            task, entity, repository, user, newValue, payload, action);
        case MERGE_TAGS -> applyMergeTagsAction(
            task, entity, repository, user, newValue, payload, action);
        case REPLACE_OWNERS -> applyReplaceOwnersAction(
            task, entity, repository, user, payload, action);
        case APPLY_TIER -> applyApplyTierAction(task, entity, repository, user, payload, action);
        case REPLACE_DOMAINS -> applyReplaceDomainsAction(
            task, entity, repository, user, payload, action);
        case PATCH_ENTITY_FIELD -> applyPatchEntityFieldAction(task, entity, user, payload, action);
        case APPLY_SUGGESTION -> applySuggestion(task, payload, entity, repository, user);
        default -> LOG.debug("Unsupported task execution action '{}'", action.actionType());
      }
    }
  }

  private void applyDescriptionAction(
      Task task,
      EntityInterface<?> entity,
      EntityRepository<?> repository,
      String user,
      String newValue,
      Object payload,
      TaskExecutionAction action) {

    LOG.info(
        "[TaskWorkflowHandler] applyDescriptionUpdate: taskId='{}', entity='{}'",
        task.getId(),
        entity.getName());

    try {
      // Extract description and field path from payload/newValue
      String newDescription = newValue;
      String fieldPath = null;

      if (payload != null) {
        JsonNode payloadNode = JsonUtils.valueToTree(payload);
        fieldPath = readPayloadString(payloadNode, action.fieldPathField(), FIELD_PATH);
        if (newDescription == null || newDescription.isEmpty()) {
          newDescription = readPayloadString(payloadNode, action.valueField(), "suggestedValue");
        }
      }

      if (newDescription == null || newDescription.isEmpty()) {
        LOG.warn("[TaskWorkflowHandler] No description value to apply for task '{}'", task.getId());
        return;
      }

      LOG.info(
          "[TaskWorkflowHandler] Applying description update: fieldPath='{}', description='{}'",
          fieldPath,
          newDescription.length() > 50 ? newDescription.substring(0, 50) + "..." : newDescription);

      EntityFieldPath path = fieldPathOf(task, fieldPath, FieldProperty.DESCRIPTION);
      String before = JsonUtils.pojoToJson(entity);
      if (FieldPathUtils.setDescription(entity, path, newDescription)) {
        saveChange(entity, repository, user, before, null);
        LOG.info(
            "[TaskWorkflowHandler] Successfully applied description update for task '{}'",
            task.getId());
      } else {
        LOG.warn(
            "[TaskWorkflowHandler] Failed to apply description update for task '{}'", task.getId());
      }
    } catch (Exception e) {
      LOG.error("[TaskWorkflowHandler] Failed to apply DescriptionUpdate: {}", e.getMessage(), e);
    }
  }

  private void applyMergeTagsAction(
      Task task,
      EntityInterface<?> entity,
      EntityRepository<?> repository,
      String user,
      String newValue,
      Object payload,
      TaskExecutionAction action) {
    try {
      String fieldPath = null;
      List<TagLabel> tagsToAdd = null;
      List<TagLabel> tagsToRemove = null;
      List<TagLabel> snapshot = null;

      if (payload != null) {
        JsonNode payloadNode = JsonUtils.valueToTree(payload);
        fieldPath = readPayloadString(payloadNode, action.fieldPathField(), FIELD_PATH);
        tagsToAdd =
            readTagLabels(payloadNode, action.addTagsField(), "tagsToAdd", "suggestedValue");
        tagsToRemove = readTagLabels(payloadNode, action.removeTagsField(), "tagsToRemove", null);
        snapshot = readTagLabels(payloadNode, action.currentTagsField(), "currentTags", null);
      }

      EntityFieldPath path = fieldPathOf(task, fieldPath, FieldProperty.TAGS);
      List<TagLabel> resolvedTags = readResolvedTags(newValue);
      if (!resolvedTags.isEmpty()) {
        tagsToRemove =
            tagsReplacedBy(resolvedTags, snapshot, tagsToRemove, targetTags(entity, path));
        tagsToAdd = resolvedTags;
      }

      if (path.isEntityLevel()) {
        // Entity-level: patch the entity so the versioned path runs: tag_usage is synced,
        // version is bumped, change event fires. Same code path as PATCH /v1/tables/{id} tags.
        patchEntityTags(entity, repository, user, tagsToAdd, tagsToRemove);
      } else {
        patchFieldTags(entity, repository, user, path, tagsToAdd, tagsToRemove);
      }
    } catch (Exception e) {
      LOG.error("[TaskWorkflowHandler] Failed to apply TagUpdate", e);
    }
  }

  private static List<TagLabel> readResolvedTags(String newValue) {
    return nullOrEmpty(newValue)
        ? List.of()
        : listOrEmpty(JsonUtils.readValue(newValue, new TypeReference<List<TagLabel>>() {}));
  }

  /**
   * A resolver's newValue is the final tag list the reviewer approved, built from the task's
   * currentTags snapshot (the UI previews snapshot - tagsToRemove + tagsToAdd). It replaces what the
   * task saw, the snapshot plus tagsToRemove; a task without a snapshot only removes its
   * tagsToRemove. A tag added to the target since stays, unless a newValue tag of the same mutually
   * exclusive classification displaces it, as a direct tag edit would.
   */
  private static List<TagLabel> tagsReplacedBy(
      List<TagLabel> resolvedTags,
      List<TagLabel> snapshot,
      List<TagLabel> tagsToRemove,
      List<TagLabel> targetTags) {
    Set<String> approved = tagFqns(resolvedTags);
    Set<String> survivors =
        tagFqns(TagLabelUtil.mergeTagsWithIncomingPrecedence(targetTags, resolvedTags));
    List<TagLabel> replaced = new ArrayList<>(listOrEmpty(snapshot));
    replaced.addAll(listOrEmpty(tagsToRemove));
    replaced.removeIf(tag -> approved.contains(tag.getTagFQN()));
    targetTags.stream().filter(tag -> !survivors.contains(tag.getTagFQN())).forEach(replaced::add);
    return replaced;
  }

  private static Set<String> tagFqns(List<TagLabel> tags) {
    return tags.stream().map(TagLabel::getTagFQN).collect(Collectors.toSet());
  }

  private static List<TagLabel> targetTags(EntityInterface<?> entity, EntityFieldPath path) {
    return path.isEntityLevel()
        ? listOrEmpty(entity.getTags())
        : FieldPathUtils.locate(entity, path).map(TaskWorkflowHandler::fieldTags).orElse(List.of());
  }

  // FieldPathUtils.locate returns the tagged field untyped (a Column, Field, ...); each of them has
  // getTags, so it is read reflectively, as patchFieldTags writes it.
  @SuppressWarnings("unchecked")
  private static List<TagLabel> fieldTags(Object field) {
    List<TagLabel> tags = List.of();
    try {
      tags = listOrEmpty((List<TagLabel>) field.getClass().getMethod("getTags").invoke(field));
    } catch (ReflectiveOperationException e) {
      LOG.warn("[TaskWorkflowHandler] Field {} has no readable tags", field.getClass(), e);
    }
    return tags;
  }

  private void patchEntityTags(
      EntityInterface<?> entity,
      EntityRepository<?> repository,
      String user,
      List<TagLabel> tagsToAdd,
      List<TagLabel> tagsToRemove) {
    patchEntityTags(entity, repository, user, mergeTags(entity.getTags(), tagsToAdd, tagsToRemove));
  }

  private void patchEntityTags(
      EntityInterface<?> entity,
      EntityRepository<?> repository,
      String user,
      List<TagLabel> updatedTags) {
    String before = JsonUtils.pojoToJson(entity);
    entity.setTags(updatedTags);
    saveChange(entity, repository, user, before, null);
  }

  // Approval refuses a field path that names no tagged field (TaskFieldTarget), so a field that is
  // missing here has gone since; nothing is written for it.
  private void patchFieldTags(
      EntityInterface<?> entity,
      EntityRepository<?> repository,
      String user,
      EntityFieldPath fieldPath,
      List<TagLabel> tagsToAdd,
      List<TagLabel> tagsToRemove) {
    Optional<Object> target = FieldPathUtils.locate(entity, fieldPath);
    if (target.isEmpty()) {
      LOG.warn(
          "[TaskWorkflowHandler] Could not locate tagged field '{}'; no tags applied", fieldPath);
      return;
    }
    try {
      String before = JsonUtils.pojoToJson(entity);
      Object field = target.get();
      Method setTags = field.getClass().getMethod("setTags", List.class);
      setTags.invoke(field, mergeTags(fieldTags(field), tagsToAdd, tagsToRemove));
      saveChange(entity, repository, user, before, null);
    } catch (NoSuchMethodException e) {
      LOG.warn(
          "[TaskWorkflowHandler] Field at '{}' has no tags setter; no tags applied", fieldPath);
    } catch (Exception e) {
      LOG.warn(
          "[TaskWorkflowHandler] patchFieldTags failed at '{}': {}", fieldPath, e.getMessage(), e);
    }
  }

  /**
   * Saves what an approved task changed on its entity and records it as the entity's own change
   * event, as a direct edit would. The write runs inside the task's request, so no response filter
   * records it. The description, tag, tier, owner, domain and suggestion writes all save through
   * here (ADR:2026-10-30-an-approved-tasks-change-is-the-entitys-own-change-event).
   */
  private void saveChange(
      EntityInterface<?> entity,
      EntityRepository<?> repository,
      String user,
      String before,
      ChangeSource changeSource) {
    JsonPatch patch = JsonUtils.getJsonPatch(before, JsonUtils.pojoToJson(entity));
    if (patch != null && !patch.toJsonArray().isEmpty()) {
      recordChangeEvent(repository.patch(null, entity.getId(), user, patch, changeSource), user);
    }
  }

  private void recordChangeEvent(PatchResponse<?> response, String user) {
    if (response == null) {
      return;
    }
    EventType changeType = response.changeType();
    if (changeType == null || changeType == EventType.ENTITY_NO_CHANGE) {
      return;
    }
    Object patchedEntity = response.entity();
    if (!(patchedEntity instanceof EntityInterface<?> entityInterface)) {
      return;
    }
    try {
      ChangeEvent changeEvent =
          ChangeEventHandler.entityChangeEvent(user, changeType, entityInterface);
      Entity.getCollectionDAO().changeEventDAO().insert(JsonUtils.pojoToJson(changeEvent));
    } catch (Exception e) {
      LOG.warn(
          "[TaskWorkflowHandler] Failed to persist change event for entity '{}': {}",
          entityInterface.getFullyQualifiedName(),
          e.getMessage(),
          e);
    }
  }

  private List<TagLabel> mergeTags(
      List<TagLabel> current, List<TagLabel> toAdd, List<TagLabel> toRemove) {
    List<TagLabel> merged = new ArrayList<>(current == null ? List.of() : current);
    if (toRemove != null && !toRemove.isEmpty()) {
      Set<String> removeFqns =
          toRemove.stream().map(TagLabel::getTagFQN).collect(Collectors.toSet());
      merged.removeIf(t -> removeFqns.contains(t.getTagFQN()));
    }
    if (toAdd != null && !toAdd.isEmpty()) {
      Set<String> existing = merged.stream().map(TagLabel::getTagFQN).collect(Collectors.toSet());
      for (TagLabel t : toAdd) {
        if (existing.add(t.getTagFQN())) {
          merged.add(t);
        }
      }
    }
    return merged;
  }

  private String readPayloadString(
      JsonNode payloadNode, String preferredField, String fallbackField) {
    if (preferredField != null) {
      String preferredValue = payloadNode.path(preferredField).asText(null);
      if (preferredValue != null && !preferredValue.isEmpty()) {
        return preferredValue;
      }
    }

    if (fallbackField == null) {
      return null;
    }

    String fallbackValue = payloadNode.path(fallbackField).asText(null);
    return fallbackValue == null || fallbackValue.isEmpty() ? null : fallbackValue;
  }

  private List<TagLabel> readTagLabels(
      JsonNode payloadNode,
      String preferredField,
      String fallbackField,
      String jsonEncodedFallbackField) {
    JsonNode node = preferredField != null ? payloadNode.get(preferredField) : null;
    if (node == null && fallbackField != null) {
      node = payloadNode.get(fallbackField);
    }

    if (node != null && !node.isNull()) {
      return JsonUtils.convertValue(node, new TypeReference<List<TagLabel>>() {});
    }

    if (jsonEncodedFallbackField != null) {
      String jsonValue = payloadNode.path(jsonEncodedFallbackField).asText(null);
      if (jsonValue != null && !jsonValue.isEmpty()) {
        return JsonUtils.readValue(jsonValue, new TypeReference<List<TagLabel>>() {});
      }
    }

    return null;
  }

  private void applyReplaceOwnersAction(
      Task task,
      EntityInterface<?> entity,
      EntityRepository<?> repository,
      String user,
      Object payload,
      TaskExecutionAction action) {
    if (payload == null) {
      LOG.warn("[TaskWorkflowHandler] No payload for OwnershipUpdate task '{}'", task.getId());
      return;
    }

    try {
      List<EntityReference> newOwners =
          readEntityReferences(payload, action.payloadField(), "newOwners");
      if (newOwners == null || newOwners.isEmpty()) {
        LOG.warn("[TaskWorkflowHandler] No new owners specified in OwnershipUpdate payload");
        return;
      }

      String before = JsonUtils.pojoToJson(entity);
      entity.setOwners(newOwners);
      saveChange(entity, repository, user, before, null);
      LOG.info(
          "[TaskWorkflowHandler] Applied OwnershipUpdate for entity '{}': {} owners",
          entity.getName(),
          newOwners.size());
    } catch (Exception e) {
      LOG.error("[TaskWorkflowHandler] Failed to apply OwnershipUpdate: {}", e.getMessage(), e);
    }
  }

  private void applyApplyTierAction(
      Task task,
      EntityInterface<?> entity,
      EntityRepository<?> repository,
      String user,
      Object payload,
      TaskExecutionAction action) {
    if (payload == null) {
      LOG.warn("[TaskWorkflowHandler] No payload for TierUpdate task '{}'", task.getId());
      return;
    }

    try {
      TagLabel newTier = readTagLabel(payload, action.payloadField(), "newTier");
      if (newTier == null) {
        LOG.warn("[TaskWorkflowHandler] No new tier specified in TierUpdate payload");
        return;
      }

      List<TagLabel> updatedTags =
          TagLabelUtil.mergeTagsWithIncomingPrecedence(entity.getTags(), List.of(newTier));
      patchEntityTags(entity, repository, user, updatedTags);
      LOG.info(
          "[TaskWorkflowHandler] Applied TierUpdate for entity '{}': tier={}",
          entity.getName(),
          newTier.getTagFQN());
    } catch (Exception e) {
      LOG.error("[TaskWorkflowHandler] Failed to apply TierUpdate: {}", e.getMessage(), e);
    }
  }

  private void applyReplaceDomainsAction(
      Task task,
      EntityInterface<?> entity,
      EntityRepository<?> repository,
      String user,
      Object payload,
      TaskExecutionAction action) {
    if (payload == null) {
      LOG.warn("[TaskWorkflowHandler] No payload for DomainUpdate task '{}'", task.getId());
      return;
    }

    try {
      List<EntityReference> newDomains =
          readEntityReferences(payload, action.payloadField(), "newDomain");
      if (newDomains == null || newDomains.isEmpty()) {
        LOG.warn("[TaskWorkflowHandler] No new domain specified in DomainUpdate payload");
        return;
      }

      String before = JsonUtils.pojoToJson(entity);
      entity.setDomains(newDomains);
      saveChange(entity, repository, user, before, null);
      LOG.info(
          "[TaskWorkflowHandler] Applied DomainUpdate for entity '{}': domain={}",
          entity.getName(),
          newDomains.get(0).getFullyQualifiedName());
    } catch (Exception e) {
      LOG.error("[TaskWorkflowHandler] Failed to apply DomainUpdate: {}", e.getMessage(), e);
    }
  }

  private void applyPatchEntityFieldAction(
      Task task,
      EntityInterface<?> entity,
      String user,
      Object payload,
      TaskExecutionAction action) {
    if (action.entityField() == null) {
      LOG.warn(
          "[TaskWorkflowHandler] Missing entity field binding for patchEntityField action on task '{}'",
          task.getId());
      return;
    }

    try {
      Object value =
          action.payloadField() != null
              ? readPayloadObject(payload, action.payloadField(), null)
              : action.staticValue();
      EntityFieldUtils.setEntityField(
          entity,
          entity.getEntityReference().getType(),
          user,
          action.entityField(),
          value == null || value instanceof String ? (String) value : JsonUtils.pojoToJson(value),
          true,
          WorkflowEventConsumer.GOVERNANCE_BOT);
    } catch (Exception e) {
      LOG.error(
          "[TaskWorkflowHandler] Failed to apply patchEntityField action for task '{}': {}",
          task.getId(),
          e.getMessage(),
          e);
      if (StatusUpdateTasks.isMoveStillPending(task)) {
        // The stage move is the entire resolution: approving it must not report a move that
        // was not applied.
        throw e;
      }
    }
  }

  /**
   * Whether the text being applied is what the agent actually proposed.
   *
   * <p>The payload here is the reviewer's resolution merged over the task's, and the merge keeps the
   * original {@code source} — so a reviewer who rewrote the text still arrives labelled
   * {@code Agent}. Comparing against the task's own suggestion separates the two.
   */
  private boolean isAgentAuthored(Task task, JsonNode payloadNode, String appliedValue) {
    boolean agentSourced =
        AGENT_SUGGESTION_SOURCE.equalsIgnoreCase(payloadNode.path("source").asText(null));
    String proposed =
        Optional.ofNullable(task)
            .map(Task::getPayload)
            .map(payload -> JsonUtils.valueToTree(payload).path("suggestedValue").asText(null))
            .orElse(null);
    return agentSourced && (proposed == null || proposed.equals(appliedValue));
  }

  private void applySuggestion(
      Task task,
      Object payload,
      EntityInterface<?> entity,
      EntityRepository<?> repository,
      String user) {
    if (payload == null) return;

    try {
      JsonNode payloadNode = JsonUtils.valueToTree(payload);
      String suggestionType = payloadNode.path("suggestionType").asText(null);
      String fieldPath = payloadNode.path(FIELD_PATH).asText(null);
      String suggestedValue = payloadNode.path("suggestedValue").asText(null);

      if (suggestedValue == null) {
        LOG.warn("[TaskWorkflowHandler] No suggested value for Suggestion task '{}'", task.getId());
        return;
      }

      if ("Description".equals(suggestionType)) {
        EntityFieldPath path = fieldPathOf(task, fieldPath, FieldProperty.DESCRIPTION);
        Optional<String> currentDescription = FieldPathUtils.getDescription(entity, path);
        if (currentDescription.isPresent() && suggestedValue.equals(currentDescription.get())) {
          if (isAgentAuthored(task, payloadNode, suggestedValue)) {
            repository.patchChangeSummary(
                entity.getId(), path.toString(), ChangeSource.SUGGESTED, user);
          }
          LOG.info(
              "[TaskWorkflowHandler] Recorded no-op description suggestion change summary: fieldPath={}",
              fieldPath);
          return;
        }
        String before = JsonUtils.pojoToJson(entity);
        if (FieldPathUtils.setDescription(entity, path, suggestedValue)) {
          saveChange(
              entity,
              repository,
              user,
              before,
              isAgentAuthored(task, payloadNode, suggestedValue) ? ChangeSource.SUGGESTED : null);
          LOG.info("[TaskWorkflowHandler] Applied description suggestion: fieldPath={}", fieldPath);
        } else {
          LOG.warn(
              "[TaskWorkflowHandler] Failed to apply description suggestion: fieldPath={}",
              fieldPath);
        }
      } else if ("Tag".equals(suggestionType)) {
        List<TagLabel> tags =
            JsonUtils.readValue(suggestedValue, new TypeReference<List<TagLabel>>() {});
        if (tags != null && !tags.isEmpty()) {
          EntityFieldPath path = fieldPathOf(task, fieldPath, FieldProperty.TAGS);
          if (path.isEntityLevel()) {
            applyEntityLevelTags(entity, repository, user, tags);
          } else {
            patchFieldTags(entity, repository, user, path, tags, null);
          }
          LOG.info(
              "[TaskWorkflowHandler] Applied tag suggestion: {} tags for entity '{}'",
              tags.size(),
              entity.getName());
        }
      } else if (TableConstraintSuggestion.isTableConstraint(task)
          && TableConstraintSuggestion.TYPE.equals(suggestionType)) {
        applyTableConstraint(payloadNode, entity, repository, user);
      } else if (TestCaseSuggestion.isTestCase(task)
          && TestCaseSuggestion.TYPE.equals(suggestionType)) {
        applyTestCase(payloadNode, (Table) entity, user);
      } else {
        LOG.debug("[TaskWorkflowHandler] Unknown suggestion type: {}", suggestionType);
      }
    } catch (Exception e) {
      LOG.error("[TaskWorkflowHandler] Failed to apply Suggestion", e);
      if (TableConstraintSuggestion.isKeyRestricted(task)) {
        throw e;
      }
    }
  }

  /**
   * Adds the suggested constraint to the table as the approver, through the table repository's own
   * validation. An equal constraint already on the table is left as it is.
   */
  private void applyTableConstraint(
      JsonNode payloadNode,
      EntityInterface<?> entity,
      EntityRepository<?> repository,
      String user) {
    Table table = (Table) entity;
    TableConstraint constraint = TableConstraintSuggestion.constraintOf(payloadNode);
    Optional<TableConstraint> toAdd = TableConstraintSuggestion.toAdd(table, constraint);
    if (toAdd.isEmpty()) {
      LOG.info(
          "[TaskWorkflowHandler] Table '{}' already has the suggested {} constraint",
          table.getFullyQualifiedName(),
          constraint.getConstraintType());
      return;
    }
    String before = JsonUtils.pojoToJson(table);
    table.setTableConstraints(TableConstraintSuggestion.withConstraint(table, toAdd.get()));
    saveChange(table, repository, user, before, null);
    LOG.info(
        "[TaskWorkflowHandler] Applied {} constraint suggestion to table '{}'",
        constraint.getConstraintType(),
        table.getFullyQualifiedName());
  }

  /**
   * Creates the proposed test case as the approver, in the basic test suite of its table. A test
   * the table has already is left as it is. The suite gets a pipeline that runs daily at midnight
   * when it has none.
   */
  private void applyTestCase(JsonNode payloadNode, Table table, String user) {
    TestCaseProposal proposal = TestCaseSuggestion.proposalOf(payloadNode);
    if (TestCaseSuggestion.exists(table, proposal.getTestCase())) {
      LOG.info(
          "[TaskWorkflowHandler] Table '{}' already has the suggested test case",
          table.getFullyQualifiedName());
      return;
    }
    TestCaseRepository tests = (TestCaseRepository) Entity.getEntityRepository(Entity.TEST_CASE);
    TestCase created;
    try (GeneratedTestScope.Handle ignored = GeneratedTestScope.enter()) {
      created = tests.create(null, TestCaseSuggestion.testCaseOf(proposal, user));
    }
    TestSuite suite = Entity.getEntity(created.getTestSuite(), "*", Include.NON_DELETED);
    DataContractRepository contracts =
        (DataContractRepository) Entity.getEntityRepository(Entity.DATA_CONTRACT);
    contracts.ensureScheduledPipeline(suite, TestCaseSuggestion.DAILY_AT_MIDNIGHT);
    LOG.info(
        "[TaskWorkflowHandler] Created test case '{}' on table '{}'",
        created.getName(),
        table.getFullyQualifiedName());
  }

  private void applyEntityLevelTags(
      EntityInterface<?> entity, EntityRepository<?> repository, String user, List<TagLabel> tags) {
    String before = JsonUtils.pojoToJson(entity);
    entity.setTags(TagLabelUtil.mergeTagsWithIncomingPrecedence(entity.getTags(), tags));
    saveChange(entity, repository, user, before, null);
  }

  // Approval has already refused a path that is not valid for the task (TaskFieldTarget).
  private static EntityFieldPath fieldPathOf(Task task, String fieldPath, FieldProperty property) {
    return TaskFieldTarget.parse(fieldPath, task.getAbout().getType(), property);
  }

  private List<EntityReference> readEntityReferences(
      Object payload, String preferredField, String fallbackField) {
    JsonNode payloadNode = JsonUtils.valueToTree(payload);
    JsonNode node = preferredField != null ? payloadNode.get(preferredField) : null;
    if (node == null && fallbackField != null) {
      node = payloadNode.get(fallbackField);
    }

    if (node == null || node.isNull()) {
      return null;
    }

    if (node.isArray()) {
      return JsonUtils.convertValue(node, new TypeReference<List<EntityReference>>() {});
    }

    EntityReference entityReference = JsonUtils.convertValue(node, EntityReference.class);
    return entityReference == null ? null : List.of(entityReference);
  }

  private TagLabel readTagLabel(Object payload, String preferredField, String fallbackField) {
    JsonNode payloadNode = JsonUtils.valueToTree(payload);
    JsonNode node = preferredField != null ? payloadNode.get(preferredField) : null;
    if (node == null && fallbackField != null) {
      node = payloadNode.get(fallbackField);
    }

    if (node == null || node.isNull()) {
      return null;
    }

    return JsonUtils.convertValue(node, TagLabel.class);
  }

  private Object readPayloadObject(Object payload, String preferredField, String fallbackField) {
    JsonNode payloadNode = JsonUtils.valueToTree(payload);
    JsonNode node = preferredField != null ? payloadNode.get(preferredField) : null;
    if (node == null && fallbackField != null) {
      node = payloadNode.get(fallbackField);
    }

    if (node == null || node.isNull()) {
      return null;
    }

    return JsonUtils.convertValue(node, Object.class);
  }

  /**
   * Close a task without applying any entity changes.
   */
  public Task closeTask(Task task, String user, String comment) {
    TaskRepository taskRepository = (TaskRepository) Entity.getEntityRepository(Entity.TASK);

    EntityReference resolvedByRef =
        Entity.getEntityReferenceByName(Entity.USER, user, Include.NON_DELETED);

    TaskResolution resolution =
        new TaskResolution()
            .withType(TaskResolutionType.Cancelled)
            .withResolvedBy(resolvedByRef)
            .withResolvedAt(System.currentTimeMillis())
            .withComment(comment);

    task = taskRepository.resolveTask(task, resolution, user);

    LOG.info("[TaskWorkflowHandler] Task '{}' closed by '{}'", task.getId(), user);
    return task;
  }

  /**
   * Check if a task supports multi-approval.
   */
  public boolean supportsMultiApproval(Task task) {
    if (!isWorkflowManaged(task)) {
      return false;
    }
    return WorkflowHandler.getInstance().hasMultiApprovalSupport(task.getId());
  }

  // CreateTask commits the task row on its own connection before the workflow command that
  // creates the runtime task commits, so a caller can list the task and resolve it in between.
  private static boolean isRuntimeTaskStillBeingCommitted(
      WorkflowHandler workflowHandler, Task task) {
    return !TaskRepository.isTerminalStatus(task.getStatus())
        && !workflowHandler.hasActiveRuntimeTask(task.getId())
        && isWorkflowStillRunning(task);
  }

  private static TaskStateConflictException workflowStillPreparing(UUID taskId) {
    return TaskStateConflictException.of(
        String.format("The workflow is still preparing task '%s'; retry the resolution", taskId));
  }

  private static boolean isWorkflowStillRunning(Task task) {
    return task.getWorkflowInstanceId() != null
        && ((WorkflowInstanceRepository)
                Entity.getEntityTimeSeriesRepository(Entity.WORKFLOW_INSTANCE))
            .isRunning(task.getWorkflowInstanceId());
  }

  private boolean isWorkflowManaged(Task task) {
    if (task.getWorkflowInstanceId() != null) {
      return true;
    }
    try {
      return WorkflowHandler.getInstance().hasActiveRuntimeTask(task.getId());
    } catch (Exception e) {
      LOG.debug(
          "[TaskWorkflowHandler] Could not determine runtime workflow state for task '{}': {}",
          task.getId(),
          e.getMessage());
      return false;
    }
  }

  private Task refreshTask(UUID taskId) {
    return refreshTask(taskId, null);
  }

  private Task refreshTask(UUID taskId, Task fallbackTask) {
    try {
      TaskRepository taskRepository = (TaskRepository) Entity.getEntityRepository(Entity.TASK);

      return taskRepository.get(
          null,
          taskId,
          taskRepository.getFields(
              "assignees,reviewers,watchers,about,domains,comments,createdBy,payload,resolution"));
    } catch (Exception e) {
      LOG.warn(
          "[TaskWorkflowHandler] Failed to refresh task '{}' after workflow update: {}",
          taskId,
          e.getMessage());

      return fallbackTask;
    }
  }

  private boolean isPositiveResolution(TaskResolutionType resolutionType) {
    return resolutionType == TaskResolutionType.Approved
        || resolutionType == TaskResolutionType.AutoApproved
        || resolutionType == TaskResolutionType.Completed;
  }

  private String defaultWorkflowResult(TaskResolutionType resolutionType) {
    if (resolutionType == null) {
      return "approve";
    }
    return switch (resolutionType) {
      case Approved, AutoApproved -> "approve";
      case Rejected, AutoRejected -> "reject";
      case Completed -> "complete";
      case Cancelled -> "cancel";
      case Revoked -> "revoke";
      case TimedOut -> "timeout";
      case Expired -> "expired";
    };
  }

  private static TaskResolutionType routedResolution(
      ReviewOutcome outcome, TaskResolutionType requested) {
    return switch (outcome) {
      case NONE -> requested;
      case APPROVE -> TaskResolutionType.Approved;
      case REJECT -> TaskResolutionType.Rejected;
      case WAIT, PARTIAL_APPROVE, PARTIAL_REJECT -> null;
    };
  }

  private String resolveWorkflowResult(
      Task task, String transitionId, TaskResolutionType resolutionType) {
    // Ask the deployed BPMN first — a running Flowable process instance evaluates outbound flows
    // against its frozen process definition, so we must write whichever condition string that
    // deployment expects (post-v210 approve/reject on fresh deploys; legacy true/false on
    // pre-v210 in-flight instances). Only fall back to the caller-supplied transitionId or the
    // WorkflowDefinition entity when BPMN inspection cannot decide (e.g. custom transitions).
    String deployedBpmnResult = resolveResultFromDeployedBpmn(task, resolutionType);
    if (deployedBpmnResult != null) {
      return deployedBpmnResult;
    }

    if (transitionId != null) {
      return transitionId;
    }

    String workflowDefinitionTransition = resolveWorkflowDefinitionTransition(task, resolutionType);
    if (workflowDefinitionTransition != null) {
      return workflowDefinitionTransition;
    }

    String defaultTransitionId =
        TaskWorkflowLifecycleResolver.defaultTransitionId(task, resolutionType);
    if (defaultTransitionId != null) {
      return defaultTransitionId;
    }

    return defaultWorkflowResult(resolutionType);
  }

  /**
   * For a task backed by a still-running Flowable process, ask the deployed BPMN what condition
   * value (e.g. "approve" vs the legacy "true") would fire the outbound flow matching the given
   * resolution. This shields running pre-2.0 workflow instances from the v210 migration that
   * rewrites WorkflowDefinition entity edges to the new approve/reject scheme without being able
   * to retroactively update Flowable's frozen process definitions.
   */
  private String resolveResultFromDeployedBpmn(Task task, TaskResolutionType resolutionType) {
    String result = null;
    if (task != null && task.getId() != null && resolutionType != null) {
      result =
          WorkflowHandler.getInstance()
              .getExpectedResultForActiveTask(task.getId(), isPositiveResolution(resolutionType));
    }
    return result;
  }

  /**
   * Map a transition to a {@link TaskResolutionType} for the resolveTask path. Cascade:
   *
   * <ol>
   *   <li>Caller-supplied {@code requestedResolutionType} (explicit override).
   *   <li>Transition-declared {@code resolutionType} from the workflow JSON — the canonical
   *       signal that a transition is terminal.
   *   <li>Fallback by {@code targetTaskStatus} — only for the unambiguously terminal statuses
   *       (Rejected, Completed, Cancelled, Revoked, Failed). {@code Approved} and
   *       {@code Granted} are intentionally NOT mapped here: Data Access Request (and any
   *       future workflow that uses Approved/Granted as a non-terminal "awaiting next step"
   *       state) would otherwise close the task prematurely on the approve transition.
   * </ol>
   *
   * <p>Convention for custom workflows: any transition that is intended to be terminal MUST
   * declare an explicit {@code resolutionType} in the workflow JSON, matching the seeded
   * GlossaryApproval / DescriptionUpdate / etc. definitions. Returning {@code null} here is
   * the explicit signal that the transition is non-terminal — callers route through the
   * workflow advancement path instead of {@code applyTaskResolution}, so the task stays
   * alive on the next user-task node.
   */
  private TaskResolutionType resolveResolutionType(
      Task task,
      TaskResolutionType requestedResolutionType,
      TaskAvailableTransition selectedTransition) {
    if (requestedResolutionType != null) {
      return requestedResolutionType;
    }

    if (selectedTransition != null && selectedTransition.getResolutionType() != null) {
      return selectedTransition.getResolutionType();
    }

    if (selectedTransition != null && selectedTransition.getTargetTaskStatus() != null) {
      return switch (selectedTransition.getTargetTaskStatus()) {
        case Rejected -> TaskResolutionType.Rejected;
        case Completed -> TaskResolutionType.Completed;
        case Cancelled -> TaskResolutionType.Cancelled;
        case Revoked -> TaskResolutionType.Revoked;
        case Failed -> TaskResolutionType.TimedOut;
        case Expired -> TaskResolutionType.Expired;
        case Open, InProgress, Pending, Approved, Granted, ManualRevoke -> null;
      };
    }

    String defaultTransitionId =
        TaskWorkflowLifecycleResolver.defaultTransitionId(task, TaskResolutionType.Approved);
    if ("reject".equals(defaultTransitionId)) {
      return TaskResolutionType.Rejected;
    }
    return TaskResolutionType.Approved;
  }

  private String resolveWorkflowDefinitionTransition(Task task, TaskResolutionType resolutionType) {
    if (task == null || task.getWorkflowDefinitionId() == null || resolutionType == null) {
      return null;
    }

    try {
      WorkflowDefinition workflowDefinition =
          Entity.getEntity(
              Entity.WORKFLOW_DEFINITION,
              task.getWorkflowDefinitionId(),
              "edges",
              Include.NON_DELETED);
      if (workflowDefinition == null || workflowDefinition.getEdges() == null) {
        return null;
      }

      Set<String> conditions = new HashSet<>();
      for (EdgeDefinition edge : workflowDefinition.getEdges()) {
        if (edge.getCondition() != null && !edge.getCondition().isBlank()) {
          conditions.add(edge.getCondition());
        }
      }

      String namedResult = defaultWorkflowResult(resolutionType);
      if (conditions.contains(namedResult)) {
        return namedResult;
      }

      String booleanResult = isPositiveResolution(resolutionType) ? "true" : "false";
      if (conditions.contains(booleanResult)) {
        return booleanResult;
      }
    } catch (Exception e) {
      LOG.debug(
          "[TaskWorkflowHandler] Unable to inspect workflow definition '{}' for task '{}': {}",
          task.getWorkflowDefinitionId(),
          task.getId(),
          e.getMessage());
    }

    return null;
  }

  private Object serializeWorkflowVariable(Object value) {
    if (value == null
        || value instanceof String
        || value instanceof Number
        || value instanceof Boolean) {
      return value;
    }
    return JsonUtils.pojoToJson(value);
  }

  @SuppressWarnings("unchecked")
  private List<EntityReference> extractAssigneesFromPayload(Object payload) {
    if (payload == null) {
      return null;
    }
    try {
      Map<String, Object> payloadMap = JsonUtils.convertValue(payload, Map.class);
      if (payloadMap == null) {
        return null;
      }
      Object assigneesObj = payloadMap.get("assignees");
      if (assigneesObj == null) {
        return null;
      }
      return JsonUtils.convertValue(assigneesObj, new TypeReference<List<EntityReference>>() {});
    } catch (Exception e) {
      LOG.warn("Failed to extract assignees from resolve payload: {}", e.getMessage());
      return null;
    }
  }
}
