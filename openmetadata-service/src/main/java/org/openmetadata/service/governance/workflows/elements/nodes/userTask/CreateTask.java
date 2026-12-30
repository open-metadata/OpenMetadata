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

package org.openmetadata.service.governance.workflows.elements.nodes.userTask;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.service.governance.workflows.Workflow.EXCEPTION_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.GLOBAL_NAMESPACE;
import static org.openmetadata.service.governance.workflows.Workflow.INHERITED_CHANGE_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.RECOGNIZER_FEEDBACK;
import static org.openmetadata.service.governance.workflows.Workflow.RELATED_ENTITY_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.STAGE_INSTANCE_STATE_ID_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.SUPERSEDED_BY_NEWER_RUN;
import static org.openmetadata.service.governance.workflows.Workflow.TRIGGERING_VERSION_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.UPDATED_BY_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.WORKFLOW_RUNTIME_EXCEPTION;
import static org.openmetadata.service.governance.workflows.Workflow.YIELDED_TO_REVIEW_DECISION;
import static org.openmetadata.service.governance.workflows.WorkflowEventConsumer.GOVERNANCE_BOT;
import static org.openmetadata.service.governance.workflows.WorkflowHandler.getProcessDefinitionKeyFromId;
import static org.openmetadata.service.governance.workflows.WorkflowVariableHandler.getNamespacedVariableName;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.github.resilience4j.core.IntervalFunction;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.flowable.common.engine.api.FlowableObjectNotFoundException;
import org.flowable.common.engine.api.delegate.Expression;
import org.flowable.common.engine.impl.cfg.TransactionContext;
import org.flowable.common.engine.impl.cfg.TransactionState;
import org.flowable.common.engine.impl.context.Context;
import org.flowable.engine.RuntimeService;
import org.flowable.engine.delegate.BpmnError;
import org.flowable.engine.delegate.DelegateExecution;
import org.flowable.engine.delegate.TaskListener;
import org.flowable.engine.runtime.Execution;
import org.flowable.identitylink.api.IdentityLink;
import org.flowable.task.service.delegate.DelegateTask;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.context.MemoryDerivation;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.governance.changeRequest.ReviewPolicy;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.schema.governance.workflows.WorkflowInstance;
import org.openmetadata.schema.governance.workflows.elements.nodes.userTask.LifecycleMove;
import org.openmetadata.schema.governance.workflows.elements.triggers.EventBasedEntityTriggerDefinition;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.DataAccessRequestPayload;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.RecognizerFeedback;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.TagLabelRecognizerMetadata;
import org.openmetadata.schema.type.TaskAvailableTransition;
import org.openmetadata.schema.type.TaskCategory;
import org.openmetadata.schema.type.TaskEntityStatus;
import org.openmetadata.schema.type.TaskEntityType;
import org.openmetadata.schema.type.TaskExternalReference;
import org.openmetadata.schema.type.TaskPriority;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.context.center.MemoryDerivations;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.governance.approval.ChangeRequestRun;
import org.openmetadata.service.governance.approval.ChangeRequestService;
import org.openmetadata.service.governance.approval.ChangeRequestTasks;
import org.openmetadata.service.governance.workflows.AIAssetApprovalWorkflow;
import org.openmetadata.service.governance.workflows.RegistryReviewNotes;
import org.openmetadata.service.governance.workflows.TriggeringChange;
import org.openmetadata.service.governance.workflows.Workflow;
import org.openmetadata.service.governance.workflows.WorkflowHandler;
import org.openmetadata.service.governance.workflows.WorkflowVariableHandler;
import org.openmetadata.service.governance.workflows.WorkflowVariableHandler.InputNamespaces;
import org.openmetadata.service.governance.workflows.elements.TriggerFactory;
import org.openmetadata.service.governance.workflows.elements.nodes.userTask.helper.WorkflowVariableResolver;
import org.openmetadata.service.governance.workflows.inheritance.InheritedChange;
import org.openmetadata.service.governance.workflows.util.ApprovalCycle;
import org.openmetadata.service.governance.workflows.util.ApprovalCycle.PriorStart;
import org.openmetadata.service.governance.workflows.util.ApprovalCycle.ReviewedRange;
import org.openmetadata.service.governance.workflows.util.ApprovalCycleHistory;
import org.openmetadata.service.governance.workflows.util.ApprovalCycleHistory.CycleChanges;
import org.openmetadata.service.governance.workflows.util.ChangePreviewUtils;
import org.openmetadata.service.governance.workflows.util.ChangePreviewUtils.CyclePreview;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.TaskRepository;
import org.openmetadata.service.jdbi3.WorkflowInstanceRepository;
import org.openmetadata.service.jdbi3.WorkflowInstanceStateRepository;
import org.openmetadata.service.resources.feeds.MessageParser;
import org.openmetadata.service.tasks.IncidentWorkflowStages;
import org.openmetadata.service.tasks.TaskResolutionScope;
import org.openmetadata.service.tasks.TaskWorkflowLifecycleResolver;
import org.openmetadata.service.tasks.TaskWorkflowLifecycleResolver.WorkflowStartVariables;
import org.openmetadata.service.util.AsyncService;
import org.openmetadata.service.util.AsyncService.DatabaseOperation;
import org.openmetadata.service.util.DurationUtil;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.FreshReadScope;
import org.openmetadata.service.util.PostCommitActionQueue;
import org.openmetadata.service.util.WebsocketNotificationHandler;

/**
 * Flowable TaskListener that creates a Task entity (new system) when a workflow reaches an
 * approval node. This replaces CreateApprovalTaskImpl for the new Task entity system.
 *
 * <p>Key differences from the legacy CreateApprovalTaskImpl:
 * - Creates Task entity instead of Thread entity
 * - Uses TaskRepository instead of FeedRepository
 * - Links task to WorkflowInstance via workflowInstanceId
 * - Cleaner separation from Feed/Thread complexity
 */
@Slf4j
public class CreateTask implements TaskListener {
  private static final String DEFAULT_SYSTEM_USER = "admin";
  private static final int WORKFLOW_MANAGED_DRAFT_LOOKUP_MAX_ATTEMPTS = 6;
  private static final long INITIAL_WORKFLOW_MANAGED_DRAFT_LOOKUP_DELAY_MILLIS = 25L;
  private static final long MAX_WORKFLOW_MANAGED_DRAFT_LOOKUP_DELAY_MILLIS = 250L;
  private static final IntervalFunction WORKFLOW_MANAGED_DRAFT_LOOKUP_INTERVAL_FUNCTION =
      attempt -> {
        long retryDelayMillis =
            INITIAL_WORKFLOW_MANAGED_DRAFT_LOOKUP_DELAY_MILLIS << Math.max(0, (int) attempt - 1);
        return Math.min(retryDelayMillis, MAX_WORKFLOW_MANAGED_DRAFT_LOOKUP_DELAY_MILLIS);
      };
  private static final RetryConfig WORKFLOW_MANAGED_DRAFT_LOOKUP_RETRY_CONFIG =
      RetryConfig.<Task>custom()
          .maxAttempts(WORKFLOW_MANAGED_DRAFT_LOOKUP_MAX_ATTEMPTS)
          .intervalFunction(WORKFLOW_MANAGED_DRAFT_LOOKUP_INTERVAL_FUNCTION)
          .retryOnResult(task -> task == null)
          .failAfterMaxAttempts(false)
          .build();
  static final String LIFECYCLE_MOVE_KEY = "lifecycleMove";
  private static final Set<TaskEntityType> PREVIEWED_APPROVAL_TYPES =
      Set.of(TaskEntityType.GlossaryApproval, TaskEntityType.RequestApproval);
  private static final Comparator<Task> OLDEST_FIRST =
      Comparator.comparing(
              Task::getCreatedAt, Comparator.nullsLast(Comparator.<Long>naturalOrder()))
          .thenComparing(task -> task.getId().toString());

  private Expression inputNamespaceMapExpr;
  private Expression assigneesVarNameExpr;
  private Expression approvalThresholdExpr;
  private Expression rejectionThresholdExpr;
  private Expression taskTypeExpr;
  private Expression taskCategoryExpr;
  private Expression stageIdExpr;
  private Expression stageDisplayNameExpr;
  private Expression lifecycleMoveExpr;
  private Expression taskStatusExpr;
  private Expression transitionMetadataExpr;
  private Expression useEntityOwnerFallbackExpr;
  private Expression partialDecisionsExpr;

  @Override
  public void notify(DelegateTask delegateTask) {
    WorkflowVariableHandler varHandler = new WorkflowVariableHandler(delegateTask);
    try {
      InputNamespaces inputNamespaces =
          InputNamespaces.read(inputNamespaceMapExpr.getValue(delegateTask));
      List<EntityReference> assignees = getAssignees(delegateTask);
      MessageParser.EntityLink entityLink =
          MessageParser.EntityLink.parse(
              (String)
                  varHandler.getNamespacedVariable(
                      inputNamespaces.namespaceFor(RELATED_ENTITY_VARIABLE),
                      RELATED_ENTITY_VARIABLE));
      EntityInterface<?> entity = Entity.getEntity(entityLink, "*", Include.ALL);

      // Get approval threshold, default to 1 if not set
      Integer approvalThreshold =
          WorkflowVariableResolver.getThresholdValue(approvalThresholdExpr, delegateTask, 1);
      Integer rejectionThreshold =
          WorkflowVariableResolver.getThresholdValue(rejectionThresholdExpr, delegateTask, 1);

      // Get task type and category
      TaskEntityType taskType = getTaskType(delegateTask);
      TaskCategory taskCategory = getTaskCategory(delegateTask);

      // Get workflow instance ID from the process
      UUID workflowInstanceId = getWorkflowInstanceId(delegateTask);

      // Build workflow-specific payload for task types that need richer context.
      Object payload =
          AutomationProposals.decidesProposal(entityLink.getEntityType(), entity)
              ? proposalPayload(entity)
              : buildWorkflowPayload(taskType, inputNamespaces, varHandler);

      // Create or update the Task entity for the current workflow stage
      Task task = null;
      if (yieldsToReviewDecision(delegateTask, varHandler, entity, workflowInstanceId)) {
        endRunWithoutTask(delegateTask, YIELDED_TO_REVIEW_DECISION);
      } else {
        task =
            createOrUpdateTask(
                delegateTask,
                entity,
                assignees,
                taskType,
                taskCategory,
                workflowInstanceId,
                approvalThreshold,
                rejectionThreshold,
                payload);
        task = taskUnlessYielded(delegateTask, varHandler, entity, workflowInstanceId, task);
      }

      if (task == null) {
        return;
      }

      // Register with WorkflowHandler for resolution
      WorkflowHandler.getInstance().setCustomTaskId(delegateTask.getId(), task.getId());
      UUID reviewTaskId = task.getId();
      if (partialDecisions(delegateTask)) {
        delegateTask.setVariable(stepTaskVariable(delegateTask), reviewTaskId.toString());
      }
      // A request can end (withdrawn, overridden, cancelled) or be revised while delivery is
      // still creating its task; that task is closed once this Flowable command commits.
      ReviewPolicy reviewPolicy =
          reviewPolicy(
              approvalThreshold,
              rejectionThreshold,
              partialDecisions(delegateTask),
              task.getAssignees());
      ChangeRequestRun.from(varHandler)
          .filter(
              run ->
                  !ChangeRequestService.attachTask(
                      run.changeRequestId(), run.revisionNumber(), reviewTaskId, reviewPolicy))
          .ifPresent(
              run ->
                  registerPostCommitPersist(
                      () -> ChangeRequestService.closeStaleTask(reviewTaskId)));

      // Set the thresholds as task variables for use in WorkflowHandler. A change request decided
      // change by change counts its reviewers' agreement in the catalog, so the workflow completes
      // the task on the first resolution that moves it.
      boolean catalogCounts =
          reviewsChangeRequest(delegateTask) && reviewPolicy.getPartialDecisions();
      int taskApprovalThreshold =
          resolveApprovalThreshold(
              WorkflowVariableResolver.stringVariable(
                  delegateTask, WorkflowStartVariables.APPROVAL_MODE),
              approvalThreshold,
              task.getAssignees());
      delegateTask.setVariable("approvalThreshold", catalogCounts ? 1 : taskApprovalThreshold);
      delegateTask.setVariable(
          "rejectionThreshold",
          catalogCounts ? 1 : capAtUsersAbleToVote(rejectionThreshold, task.getAssignees()));
      delegateTask.setVariable("approversList", new ArrayList<String>());
      delegateTask.setVariable("rejectersList", new ArrayList<String>());
      delegateTask.setVariable("taskEntityId", task.getId().toString());
      recordTaskOnStage(varHandler, task.getId());

      LOG.info(
          "[CreateTask] Created Task entity: id='{}', taskId='{}', type='{}', workflowInstanceId='{}'",
          task.getId(),
          task.getTaskId(),
          taskType,
          workflowInstanceId);

    } catch (Exception exc) {
      LOG.error(
          String.format(
              "[%s] Failure: ",
              getProcessDefinitionKeyFromId(delegateTask.getProcessDefinitionId())),
          exc);
      varHandler.setGlobalVariable(EXCEPTION_VARIABLE, ExceptionUtils.getStackTrace(exc));
      throw new BpmnError(WORKFLOW_RUNTIME_EXCEPTION, exc.getMessage());
    }
  }

  // Link the task to the stage record the stage listener opened for this node, so
  // workflowInstanceStates shows which task the stage is waiting on. Written inside this command,
  // like the stage record itself: the user task cannot be completed before the command commits, so
  // no stage-end write can race this one. A task re-opened inside the same stage under its own id
  // (a partial-decision review loop, a lifecycle task workflow) is recorded once. No stage record
  // exists when the workflow does not store stage status.
  private void recordTaskOnStage(WorkflowVariableHandler varHandler, UUID taskId) {
    Object stageStateId = varHandler.getNodeVariable(STAGE_INSTANCE_STATE_ID_VARIABLE);
    // Flowable returns process variables as untyped Object; WorkflowInstanceStageListener stores
    // the stage record id as a UUID.
    if (stageStateId instanceof UUID stageId) {
      try {
        ((WorkflowInstanceStateRepository)
                Entity.getEntityTimeSeriesRepository(Entity.WORKFLOW_INSTANCE_STATE))
            .updateStageWithTask(taskId, stageId);
      } catch (RuntimeException e) {
        // Stage history is diagnostic; failing to link it must not fail the approval itself.
        LOG.error(
            "[CreateTask] Failed to record task '{}' on workflow stage '{}'", taskId, stageId, e);
      }
    }
  }

  // Run the task-entity persist after the surrounding Flowable command's JDBC commit. COMMITTED
  // listeners fire synchronously on this thread inside the command's commit (before a synchronous
  // taskService.complete() returns, so a synchronous stage advance still reflects the new stage in
  // its response), and never fire on rollback — so the entity is only advanced once the runtime
  // task it advertises is durable. Never blocks or waits: the persist is reordered, not retried.
  void registerPostCommitPersist(Runnable persist) {
    TransactionContext transactionContext = Context.getTransactionContext();
    if (transactionContext != null) {
      transactionContext.addTransactionListener(
          TransactionState.COMMITTED,
          commandContext -> {
            try {
              persist.run();
            } catch (RuntimeException e) {
              LOG.error("[CreateTask] Post-commit task stage persist failed", e);
            }
          });
    } else {
      persist.run();
    }
  }

  // The task is stored on JDBI's own connection before the surrounding Flowable command commits. It
  // outlives a command that rolls back, such as the start of a run that a redeploy overtook.
  void registerOnRollback(Runnable cleanup) {
    TransactionContext transactionContext = Context.getTransactionContext();
    if (transactionContext != null) {
      transactionContext.addTransactionListener(
          TransactionState.ROLLED_BACK,
          commandContext -> {
            try {
              cleanup.run();
            } catch (RuntimeException e) {
              LOG.error("[CreateTask] Could not clean up after a rolled back command", e);
            }
          });
    }
  }

  private TaskEntityType getTaskType(DelegateTask delegateTask) {
    String variableTaskType =
        WorkflowVariableResolver.stringVariable(delegateTask, WorkflowStartVariables.TASK_TYPE);
    if (variableTaskType != null && !variableTaskType.isEmpty()) {
      return TaskEntityType.fromValue(variableTaskType);
    }
    if (taskTypeExpr != null) {
      String typeStr = (String) taskTypeExpr.getValue(delegateTask);
      if (typeStr != null && !typeStr.isEmpty()) {
        return TaskEntityType.fromValue(typeStr);
      }
    }
    TaskEntityType inferredTaskType = inferTaskTypeFromWorkflow(delegateTask);
    if (inferredTaskType != null) {
      return inferredTaskType;
    }
    return TaskEntityType.GlossaryApproval; // Backward-compat default
  }

  private TaskCategory getTaskCategory(DelegateTask delegateTask) {
    String variableTaskCategory =
        WorkflowVariableResolver.stringVariable(delegateTask, WorkflowStartVariables.TASK_CATEGORY);
    if (variableTaskCategory != null && !variableTaskCategory.isEmpty()) {
      return TaskCategory.fromValue(variableTaskCategory);
    }
    if (taskCategoryExpr != null) {
      String categoryStr = (String) taskCategoryExpr.getValue(delegateTask);
      if (categoryStr != null && !categoryStr.isEmpty()) {
        return TaskCategory.fromValue(categoryStr);
      }
    }
    TaskEntityType inferredTaskType = inferTaskTypeFromWorkflow(delegateTask);
    if (inferredTaskType != null) {
      String workflowRef =
          inferredTaskType == TaskEntityType.CustomTask
              ? "CustomTaskWorkflow"
              : inferWorkflowDefinitionRef(delegateTask);
      return TaskWorkflowLifecycleResolver.defaultTaskCategoryForWorkflowDefinitionRef(workflowRef);
    }
    return TaskCategory.Approval; // Backward-compat default
  }

  private TaskEntityType inferTaskTypeFromWorkflow(DelegateTask delegateTask) {
    String workflowDefinitionRef = inferWorkflowDefinitionRef(delegateTask);
    if (workflowDefinitionRef == null || workflowDefinitionRef.isBlank()) {
      return null;
    }
    return TaskWorkflowLifecycleResolver.defaultTaskTypeForWorkflowDefinitionRef(
        workflowDefinitionRef);
  }

  private String inferWorkflowDefinitionRef(DelegateTask delegateTask) {
    String processDefinitionKey =
        getProcessDefinitionKeyFromId(delegateTask.getProcessDefinitionId());
    if (processDefinitionKey == null || processDefinitionKey.isBlank()) {
      return null;
    }
    return processDefinitionKey.endsWith("Trigger")
        ? TriggerFactory.getMainWorkflowDefinitionNameFromTrigger(processDefinitionKey)
        : processDefinitionKey;
  }

  private UUID resolveWorkflowDefinitionId(
      DelegateTask delegateTask, String workflowDefinitionIdValue) {
    if (workflowDefinitionIdValue != null && !workflowDefinitionIdValue.isBlank()) {
      return UUID.fromString(workflowDefinitionIdValue);
    }
    String workflowDefinitionRef = inferWorkflowDefinitionRef(delegateTask);
    if (workflowDefinitionRef == null || workflowDefinitionRef.isBlank()) {
      return null;
    }
    // A run that is already open keeps its tasks after its workflow is soft-deleted
    // (ADR:2026-12-03-a-suspended-workflow-finishes-the-runs-it-already-started).
    WorkflowDefinition workflowDefinition =
        Entity.findByNameOrNull(Entity.WORKFLOW_DEFINITION, workflowDefinitionRef, Include.ALL);
    return workflowDefinition != null ? workflowDefinition.getId() : null;
  }

  private UUID getWorkflowInstanceId(DelegateTask delegateTask) {
    Object workflowInstanceIdObj = delegateTask.getVariable("workflowInstanceId");
    if (workflowInstanceIdObj != null) {
      return UUID.fromString(workflowInstanceIdObj.toString());
    }
    String businessKey =
        WorkflowHandler.getInstance().getProcessBusinessKey(delegateTask.getProcessInstanceId());
    return businessKey != null && !businessKey.isBlank() ? UUID.fromString(businessKey) : null;
  }

  private List<EntityReference> getAssignees(DelegateTask delegateTask) {
    List<EntityReference> assignees = new ArrayList<>();

    // Read assignees from the workflow variable set by SetApprovalAssigneesImpl.
    // This is more reliable than getCandidates() which may not reflect candidates
    // added by earlier task listeners in the same "create" event.
    if (assigneesVarNameExpr != null) {
      String varName = assigneesVarNameExpr.getValue(delegateTask).toString();
      Object varValue = delegateTask.getVariable(varName);
      LOG.info(
          "[CreateTask] Reading assignees: varName='{}', varValue type='{}', varValue='{}'",
          varName,
          varValue != null ? varValue.getClass().getName() : "null",
          varValue);
      if (varValue != null) {
        List<String> assigneeLinks;
        if (varValue instanceof String) {
          assigneeLinks = JsonUtils.readValue((String) varValue, List.class);
        } else {
          assigneeLinks = JsonUtils.readOrConvertValue(varValue, List.class);
        }
        if (assigneeLinks != null) {
          for (String link : assigneeLinks) {
            try {
              assignees.add(getEntityReferenceFromLinkString(link));
            } catch (Exception e) {
              LOG.warn("[CreateTask] Failed to resolve assignee '{}': {}", link, e.getMessage());
            }
          }
        }
      }
    }

    // Fallback to Flowable task candidates/assignee
    if (assignees.isEmpty()) {
      Set<IdentityLink> candidates = delegateTask.getCandidates();
      if (!candidates.isEmpty()) {
        for (IdentityLink candidate : candidates) {
          try {
            assignees.add(getEntityReferenceFromLinkString(candidate.getUserId()));
          } catch (Exception e) {
            LOG.warn(
                "[CreateTask] Failed to resolve candidate '{}': {}",
                candidate.getUserId(),
                e.getMessage());
          }
        }
      } else if (delegateTask.getAssignee() != null) {
        assignees.add(getEntityReferenceFromLinkString(delegateTask.getAssignee()));
      }
    }

    return assignees;
  }

  private EntityReference getEntityReferenceFromLinkString(String entityLinkString) {
    MessageParser.EntityLink assigneeEntityLink = MessageParser.EntityLink.parse(entityLinkString);
    return Entity.getEntityReferenceByName(
        assigneeEntityLink.getEntityType(), assigneeEntityLink.getEntityFQN(), Include.NON_DELETED);
  }

  // Removed once read, so a later stage that a timer opens is not recorded under this user.
  static String takeTransitionedBy(DelegateTask delegateTask) {
    String transitionedBy =
        WorkflowVariableResolver.stringVariable(
            delegateTask, WorkflowStartVariables.TASK_TRANSITIONED_BY);
    if (transitionedBy != null) {
      delegateTask.removeVariable(WorkflowStartVariables.TASK_TRANSITIONED_BY);
    }
    return transitionedBy;
  }

  private Task createOrUpdateTask(
      DelegateTask delegateTask,
      EntityInterface<?> entity,
      List<EntityReference> assignees,
      TaskEntityType taskType,
      TaskCategory taskCategory,
      UUID workflowInstanceId,
      Integer approvalThreshold,
      Integer rejectionThreshold,
      Object payload) {

    TaskRepository taskRepository = (TaskRepository) Entity.getEntityRepository(Entity.TASK);
    String taskName =
        WorkflowVariableResolver.stringVariable(delegateTask, WorkflowStartVariables.TASK_NAME);
    String taskDisplayName =
        WorkflowVariableResolver.stringVariable(
            delegateTask, WorkflowStartVariables.TASK_DISPLAY_NAME);
    String taskDescription =
        WorkflowVariableResolver.stringVariable(
            delegateTask, WorkflowStartVariables.TASK_DESCRIPTION);
    String manualGrantReason = resolveManualGrantReason(delegateTask);
    TaskPriority requestedPriority = resolveTaskPriority(delegateTask);
    Object requestedPayload =
        WorkflowVariableResolver.workflowObjectVariable(
            delegateTask, WorkflowStartVariables.TASK_PAYLOAD);
    Long requestedDueDate =
        WorkflowVariableResolver.longVariable(delegateTask, WorkflowStartVariables.TASK_DUE_DATE);
    Object requestedExternalReference =
        WorkflowVariableResolver.workflowObjectVariable(
            delegateTask, WorkflowStartVariables.TASK_EXTERNAL_REFERENCE);
    Object requestedTags =
        WorkflowVariableResolver.workflowObjectVariable(
            delegateTask, WorkflowStartVariables.TASK_TAGS);
    List<EntityReference> requestedReviewers =
        WorkflowVariableResolver.entityReferencesVariable(
            delegateTask, WorkflowStartVariables.TASK_REVIEWERS);
    List<EntityReference> requestedAssignees =
        WorkflowVariableResolver.entityReferencesVariable(
            delegateTask, WorkflowStartVariables.TASK_ASSIGNEES);
    EntityReference requestedCreatedBy =
        WorkflowVariableResolver.entityReferenceVariable(
            delegateTask, WorkflowStartVariables.TASK_CREATED_BY);
    String requestedUpdatedBy =
        WorkflowVariableResolver.stringVariable(
            delegateTask, WorkflowStartVariables.TASK_UPDATED_BY);
    String transitionedBy = takeTransitionedBy(delegateTask);
    String workflowDefinitionId =
        WorkflowVariableResolver.stringVariable(
            delegateTask, WorkflowStartVariables.WORKFLOW_DEFINITION_ID);
    UUID resolvedWorkflowDefinitionId =
        resolveWorkflowDefinitionId(delegateTask, workflowDefinitionId);
    // A partial-decision step re-enters its own task. Otherwise entity approval nodes create
    // separate tasks, and only a task lifecycle reuses its draft task.
    UUID requestedTaskId =
        reenteredStepTask(delegateTask, workflowInstanceId)
            .orElseGet(
                () ->
                    TaskWorkflowLifecycleResolver.isEntityEventWorkflow(
                            resolvedWorkflowDefinitionId)
                        ? null
                        : resolveRequestedTaskId(delegateTask));
    boolean workflowManagedDraftTask =
        WorkflowVariableResolver.booleanVariable(
            delegateTask, WorkflowStartVariables.TASK_WORKFLOW_MANAGED);
    String taskFormSchemaId =
        WorkflowVariableResolver.stringVariable(
            delegateTask, WorkflowStartVariables.TASK_FORM_SCHEMA_ID);
    Double taskFormSchemaVersion =
        WorkflowVariableResolver.doubleVariable(
            delegateTask, WorkflowStartVariables.TASK_FORM_SCHEMA_VERSION);
    String workflowStageId = WorkflowVariableResolver.stringExpression(stageIdExpr, delegateTask);
    String workflowStageDisplayName =
        WorkflowVariableResolver.stringExpression(stageDisplayNameExpr, delegateTask);
    LifecycleMove lifecycleMove = withCurrentStage(readLifecycleMove(delegateTask), entity);
    TaskEntityStatus stageStatus = resolveStageStatus(delegateTask);
    List<TaskAvailableTransition> availableTransitions =
        TaskWorkflowLifecycleResolver.parseTransitions(
            transitionMetadataExpr != null ? transitionMetadataExpr.getValue(delegateTask) : null);
    if (availableTransitions.isEmpty()) {
      availableTransitions =
          TaskWorkflowLifecycleResolver.resolveTransitionsForStage(
              resolvedWorkflowDefinitionId, workflowStageId);
    }

    // Build the about reference
    EntityReference aboutRef =
        new EntityReference()
            .withId(entity.getId())
            .withType(Entity.getEntityTypeFromObject(entity))
            .withName(entity.getName())
            .withDisplayName(entity.getDisplayName())
            .withDescription(entity.getDescription())
            .withFullyQualifiedName(entity.getFullyQualifiedName());

    // Build createdBy reference
    EntityReference createdByRef =
        resolveCreatedByReference(
            requestedCreatedBy, entity, payload, taskType, triggeringUser(delegateTask));
    String updatedBy =
        requestedUpdatedBy != null && !requestedUpdatedBy.isBlank()
            ? requestedUpdatedBy
            : resolveRequester(delegateTask, entity, createdByRef);
    // The requester (updatedBy) is the editor who caused this run. For a pending-change task the
    // gate's revert leaves the entity's updatedBy on the previous editor, so createdBy resolved
    // from
    // it names the wrong user; align it with the requester when the workflow supplied no explicit
    // creator (createdBy already reflects it for every other task type).
    if (requestedCreatedBy == null && reviewsChangeRequest(delegateTask)) {
      createdByRef = resolveUserReferenceOrDefault(updatedBy, createdByRef);
    }

    Task existingTask =
        findExistingTaskWithRetry(taskRepository, requestedTaskId, workflowManagedDraftTask);
    if (shouldSkipDeletedWorkflowManagedDraftTask(
        requestedTaskId, workflowManagedDraftTask, existingTask)) {
      terminateDeletedWorkflowManagedDraftTask(delegateTask, requestedTaskId);
      return null;
    }
    List<Task> priorApprovals =
        existingTask == null && taskCategory == TaskCategory.Approval
            ? findPriorOpenApprovals(
                taskRepository,
                aboutRef,
                resolvedWorkflowDefinitionId,
                workflowInstanceId,
                reviewsChangeRequest(delegateTask) ? updatedBy : null)
            : List.of();
    Object priorApprovalPayload = oldestPayload(priorApprovals);
    if (existingTask != null) {
      LOG.info(
          "[CreateTask] Updating existing task '{}' stage='{}' workflowAssignees={} requestedAssignees={}",
          existingTask.getId(),
          existingTask.getWorkflowStageId(),
          assignees != null ? assignees.stream().map(EntityReference::getName).toList() : null,
          requestedAssignees != null
              ? requestedAssignees.stream().map(EntityReference::getName).toList()
              : null);
      Task currentTask =
          taskRepository.get(null, existingTask.getId(), taskRepository.getFields("*"));
      Task updatedTask = JsonUtils.deepCopy(currentTask, Task.class);
      UUID effectiveWorkflowDefinitionId =
          resolvedWorkflowDefinitionId != null
              ? resolvedWorkflowDefinitionId
              : currentTask.getWorkflowDefinitionId();
      if (availableTransitions.isEmpty()) {
        availableTransitions =
            TaskWorkflowLifecycleResolver.resolveTransitionsForStage(
                effectiveWorkflowDefinitionId, workflowStageId);
      }
      List<EntityReference> resolvedAssignees =
          resolveExistingTaskAssignees(currentTask, assignees, requestedAssignees, workflowStageId);
      boolean preserveTerminalWorkflowState = isTerminalTaskStatus(currentTask.getStatus());
      if (!preserveTerminalWorkflowState) {
        updatedTask.setStatus(stageStatus != null ? stageStatus : updatedTask.getStatus());
        updatedTask.setWorkflowStageId(workflowStageId);
        updatedTask.setWorkflowStageDisplayName(
            workflowStageDisplayName != null ? workflowStageDisplayName : workflowStageId);
        updatedTask.setAvailableTransitions(availableTransitions);
      }
      if (resolvedAssignees != null) {
        updatedTask.setAssignees(resolvedAssignees);
      }
      if (requestedReviewers != null) {
        updatedTask.setReviewers(requestedReviewers);
      }
      updatedTask.setWorkflowInstanceId(
          workflowInstanceId != null ? workflowInstanceId : updatedTask.getWorkflowInstanceId());
      updatedTask.setUpdatedAt(System.currentTimeMillis());
      // A change request's task keeps its requester here: its next revision finds it by that name.
      final String stageChangedBy =
          transitionedBy == null || reviewsChangeRequest(delegateTask) ? updatedBy : transitionedBy;
      updatedTask.setUpdatedBy(stageChangedBy);
      updatedTask.setPayload(
          requestedPayload != null
              ? ChangePreviewUtils.preservePreviewState(requestedPayload, updatedTask.getPayload())
              : updatedTask.getPayload());
      if (effectiveWorkflowDefinitionId != null) {
        updatedTask.setWorkflowDefinitionId(effectiveWorkflowDefinitionId);
      }
      if (taskFormSchemaId != null && !taskFormSchemaId.isBlank()) {
        updatedTask.setTaskFormSchemaId(UUID.fromString(taskFormSchemaId));
      }
      if (taskFormSchemaVersion != null) {
        updatedTask.setTaskFormSchemaVersion(taskFormSchemaVersion);
      }
      if (taskName != null && !taskName.isBlank()) {
        updatedTask.setName(taskName);
      }
      // Display name, description and priority stay as stored: the start variables are a snapshot
      // of the draft, so applying them on a stage advance would undo edits made since the start.
      // ADR:2026-11-29-a-reused-workflow-task-keeps-its-stored-name-description-and-priority
      Long effectiveDueDate =
          resolveEffectiveDueDate(stageStatus, taskType, requestedPayload, requestedDueDate);
      if (effectiveDueDate != null) {
        updatedTask.setDueDate(effectiveDueDate);
      }
      updatedTask.setPayload(
          withGrantExpirationDate(stageStatus, taskType, updatedTask.getPayload()));
      updatedTask.setPayload(mergeManualGrantReason(updatedTask.getPayload(), manualGrantReason));
      final Object ownPayload = updatedTask.getPayload();
      updatedTask.setPayload(
          approvalPayload(
              taskType,
              entity,
              ownPayload,
              lifecycleMove,
              () -> previewChanges(delegateTask, entity, List.of(), true)));
      updatedTask.setPayload(linkChangeRequest(updatedTask.getPayload(), delegateTask));
      if (requestedExternalReference != null) {
        updatedTask.setExternalReference(
            JsonUtils.convertValue(requestedExternalReference, TaskExternalReference.class));
      }
      if (requestedTags != null) {
        updatedTask.setTags(
            JsonUtils.convertValue(
                requestedTags,
                new com.fasterxml.jackson.core.type.TypeReference<List<TagLabel>>() {}));
      }

      // Persist the stage/availableTransitions change only AFTER the Flowable transaction that
      // creates the backing runtime user task commits. taskRepository.update commits on JDBI's own
      // connection mid-command, so writing here would make the entity advertise the next transition
      // (e.g. markAsGranted) milliseconds before ACT_RU_TASK + the customTaskId variable exist —
      // a client that polls availableTransitions then resolves into a not-yet-committed task and
      // gets a spurious 409. Reordering the write is non-blocking: it is the same work, deferred to
      // the post-commit listener, which runs synchronously on this thread inside the command's
      // commit (before a synchronous resolve returns), and is simply skipped if Flowable rolls
      // back.
      final Task desired = updatedTask;
      final UUID persistTaskId = updatedTask.getId();
      registerPostCommitPersist(
          () -> {
            // Re-read the committed row as the update baseline: between building `desired` and this
            // post-commit callback the stored task may have advanced, and updating against a stale
            // snapshot would lose the optimistic-version check. On a hard persist failure the
            // entity
            // stays one stage behind the (already committed) Flowable runtime and self-heals on the
            // next stage advance, which re-reads the current task.
            Task latest = taskRepository.get(null, persistTaskId, taskRepository.getFields("*"));
            taskRepository.updateWorkflowStage(latest, desired, stageChangedBy);
          });
      return updatedTask;
    }

    // Create the task
    Task task =
        new Task()
            .withId(requestedTaskId != null ? requestedTaskId : UUID.randomUUID())
            .withType(taskType)
            .withCategory(taskCategory)
            .withStatus(stageStatus != null ? stageStatus : TaskEntityStatus.Open)
            .withPriority(requestedPriority != null ? requestedPriority : TaskPriority.Medium)
            .withAbout(aboutRef)
            .withAssignees(
                requestedAssignees != null && !requestedAssignees.isEmpty()
                    ? requestedAssignees
                    : assignees)
            .withUseEntityOwnerFallback(
                !Boolean.FALSE
                    .toString()
                    .equals(
                        WorkflowVariableResolver.stringExpression(
                            useEntityOwnerFallbackExpr, delegateTask)))
            .withReviewers(requestedReviewers)
            .withCreatedBy(createdByRef)
            .withWorkflowInstanceId(workflowInstanceId)
            .withWorkflowStageId(workflowStageId)
            .withWorkflowStageDisplayName(
                workflowStageDisplayName != null ? workflowStageDisplayName : workflowStageId)
            .withAvailableTransitions(availableTransitions)
            .withDescription(
                taskDescription != null ? taskDescription : buildTaskDescription(entity, taskType))
            .withPayload(
                ChangePreviewUtils.preservePreviewState(
                    requestedPayload != null
                        ? requestedPayload
                        : (payload != null ? payload : priorApprovalPayload),
                    priorApprovalPayload))
            .withCreatedAt(System.currentTimeMillis())
            .withUpdatedAt(System.currentTimeMillis())
            .withUpdatedBy(updatedBy);

    if (taskName != null && !taskName.isBlank()) {
      task.setName(taskName);
    }
    if (taskDisplayName != null && !taskDisplayName.isBlank()) {
      task.setDisplayName(taskDisplayName);
    }
    if (resolvedWorkflowDefinitionId != null) {
      task.setWorkflowDefinitionId(resolvedWorkflowDefinitionId);
    }
    if (taskFormSchemaId != null && !taskFormSchemaId.isBlank()) {
      task.setTaskFormSchemaId(UUID.fromString(taskFormSchemaId));
    }
    if (taskFormSchemaVersion != null) {
      task.setTaskFormSchemaVersion(taskFormSchemaVersion);
    }
    Long effectiveDueDate =
        resolveEffectiveDueDate(stageStatus, taskType, requestedPayload, requestedDueDate);
    if (effectiveDueDate != null) {
      task.setDueDate(effectiveDueDate);
    }
    task.setPayload(withGrantExpirationDate(stageStatus, taskType, task.getPayload()));
    task.setPayload(mergeManualGrantReason(task.getPayload(), manualGrantReason));
    task.setPayload(
        approvalPayload(
            taskType,
            entity,
            task.getPayload(),
            lifecycleMove,
            () -> previewChanges(delegateTask, entity, priorApprovals, false)));
    task.setPayload(linkChangeRequest(task.getPayload(), delegateTask));
    if (requestedExternalReference != null) {
      task.setExternalReference(
          JsonUtils.convertValue(requestedExternalReference, TaskExternalReference.class));
    }
    if (requestedTags != null) {
      task.setTags(
          JsonUtils.convertValue(
              requestedTags,
              new com.fasterxml.jackson.core.type.TypeReference<List<TagLabel>>() {}));
    }

    final String workflow = inferWorkflowDefinitionRef(delegateTask);
    final boolean registryReview =
        AIAssetApprovalWorkflow.isRegistryTask(workflow, task)
            && !reviewsChangeRequest(delegateTask);
    if (registryReview && Entity.AI_SKILL.equals(aboutRef.getType())) {
      task.setUseEntityOwnerFallback(false);
    }
    final Supplier<Task> create =
        () -> persistNewTask(delegateTask, entity, taskRepository, task, workflow);
    Task created;
    if (registryReview) {
      created = AIAssetApprovalWorkflow.createTaskIfCurrent(task, create);
      if (created == null) {
        registerPostCommitPersist(
            () ->
                AsyncService.getInstance()
                    .execute(
                        () ->
                            WorkflowHandler.getInstance()
                                .terminateWorkflowInstance(
                                    workflowInstanceId, workflow, SUPERSEDED_BY_NEWER_RUN)));
      }
    } else {
      created = create.get();
    }
    if (created != null) {
      final UUID createdTaskId = created.getId();
      registerOnRollback(
          () ->
              AsyncService.getInstance()
                  .execute(
                      () ->
                          WorkflowHandler.getInstance()
                              .closeTaskOfRolledBackStep(createdTaskId, workflowInstanceId)));
      // A resolving reviewer can need the asset row locked by createTaskIfCurrent.
      supersedePriorApprovalTask(delegateTask, taskRepository, created, lifecycleMove);
      created = approvalStillOpen(delegateTask, taskRepository, created);
    }
    return created;
  }

  private Task persistNewTask(
      DelegateTask delegateTask,
      EntityInterface<?> entity,
      TaskRepository taskRepository,
      Task proposed,
      String workflow) {
    RegistryReviewNotes.attach(
        proposed, entity, workflow, new WorkflowVariableHandler(delegateTask));
    final Task task = taskRepository.create(null, proposed);
    // Create and publish ChangeEvent for notification system
    ChangeEvent changeEvent =
        new ChangeEvent()
            .withId(UUID.randomUUID())
            .withEventType(EventType.ENTITY_CREATED)
            .withEntityId(task.getId())
            .withEntityType(Entity.TASK)
            .withEntityFullyQualifiedName(task.getFullyQualifiedName())
            .withUserName(task.getUpdatedBy())
            .withTimestamp(task.getUpdatedAt())
            .withEntity(task);

    Entity.getCollectionDAO().changeEventDAO().insert(JsonUtils.pojoToMaskedJson(changeEvent));

    // Send WebSocket Notification
    PostCommitActionQueue.runOrDefer(
        () -> WebsocketNotificationHandler.handleTaskNotification(task));

    return task;
  }

  /**
   * The task just created, or null when it is an approval already cancelled and the run is ended:
   * superseding waits for a reviewer deciding the prior approval, and a decision that takes the
   * entity out of review cancels every open approval of it, this one included. The run would wait
   * on it forever.
   */
  private Task approvalStillOpen(
      DelegateTask delegateTask, TaskRepository taskRepository, Task task) {
    boolean closed = isCancelledApproval(taskRepository, task);
    if (closed) {
      endRunWithoutTask(delegateTask, YIELDED_TO_REVIEW_DECISION);
    }
    return closed ? null : task;
  }

  private static boolean isCancelledApproval(TaskRepository taskRepository, Task task) {
    Task committed =
        task.getCategory() == TaskCategory.Approval
            ? taskRepository.findCommittedTask(task.getId())
            : null;
    return committed != null && committed.getStatus() == TaskEntityStatus.Cancelled;
  }

  /**
   * Supersedes the approvals still open from earlier runs of the same workflow: the new task
   * continues their approval cycle.
   */
  void supersedePriorApprovalTask(
      DelegateTask delegateTask, TaskRepository taskRepository, Task current) {
    supersedePriorApprovalTask(delegateTask, taskRepository, current, null);
  }

  void supersedePriorApprovalTask(
      DelegateTask delegateTask, TaskRepository taskRepository, Task current, LifecycleMove move) {
    if (current.getCategory() == TaskCategory.Approval && !reviewsStaleRevision(delegateTask)) {
      // A change request's review keeps one live approval per (entity, workflow, requester): a
      // new held edit supersedes only the same requester's prior review, so other requesters'
      // reviews survive. Every other run keeps the entity-level supersede (requesterToMatch =
      // null).
      String requesterToMatch = reviewsChangeRequest(delegateTask) ? current.getUpdatedBy() : null;
      for (Task prior :
          findPriorOpenApprovals(
              taskRepository,
              current.getAbout(),
              current.getWorkflowDefinitionId(),
              current.getWorkflowInstanceId(),
              requesterToMatch)) {
        if (decidesSameMove(prior, move)) {
          supersedeQuietly(
              inferWorkflowDefinitionRef(delegateTask),
              taskRepository,
              prior,
              current.getUpdatedBy());
        }
      }
    }
  }

  // Best effort per prior: failing to supersede one must neither abort creating this run's task nor
  // skip the other priors.
  private static void supersedeQuietly(
      String workflow, TaskRepository taskRepository, Task prior, String updatedBy) {
    try {
      cancelAndTerminatePriorApproval(workflow, taskRepository, prior, updatedBy);
    } catch (RuntimeException e) {
      LOG.warn(
          "[CreateTask] Failed to supersede prior approval task '{}' (workflowInstance '{}'): {}",
          prior.getId(),
          prior.getWorkflowInstanceId(),
          e.getMessage());
    }
  }

  /**
   * The open approvals that earlier runs of the same workflow opened on the asset, oldest first.
   * The new task continues their approval cycle and {@link #supersedePriorApprovalTask} closes them
   * once it exists. Empty when there are none or they cannot be read.
   */
  static List<Task> findPriorOpenApprovals(
      TaskRepository taskRepository,
      EntityReference about,
      UUID currentWorkflowDefinitionId,
      UUID currentWorkflowInstanceId,
      String requesterToMatch) {
    List<Task> priors = List.of();
    if (about != null) {
      try {
        priors =
            priorOpenApprovals(
                    taskRepository,
                    about,
                    currentWorkflowDefinitionId,
                    currentWorkflowInstanceId,
                    requesterToMatch)
                .sorted(OLDEST_FIRST)
                .toList();
      } catch (Exception e) {
        LOG.warn(
            "[CreateTask] Failed to lookup prior approval tasks for entity '{}': {}",
            about.getFullyQualifiedName(),
            e.getMessage());
      }
    }
    return priors;
  }

  private static Object oldestPayload(List<Task> priors) {
    return priors.stream().map(Task::getPayload).filter(Objects::nonNull).findFirst().orElse(null);
  }

  /** Only an entity event supersedes prior reviews. A held edit belongs to its requester. */
  public static void supersedePriorEventApprovals(
      DelegateExecution execution, EntityReference about) {
    final String runId = execution.getProcessInstanceBusinessKey();
    if (runId != null && ChangeRequestRun.from(new WorkflowVariableHandler(execution)).isEmpty()) {
      try {
        supersedePriorEventApprovals(
            about,
            UUID.fromString(runId),
            getProcessDefinitionKeyFromId(execution.getProcessDefinitionId()));
      } catch (RuntimeException e) {
        LOG.warn("Could not supersede earlier reviews of {} in run {}", about.getId(), runId, e);
      }
    }
  }

  private static void supersedePriorEventApprovals(
      EntityReference about, UUID runId, String workflow) {
    final var runs =
        (WorkflowInstanceRepository) Entity.getEntityTimeSeriesRepository(Entity.WORKFLOW_INSTANCE);
    final WorkflowInstance current = runs.getById(runId);
    final WorkflowDefinition definition =
        Entity.findByNameOrNull(Entity.WORKFLOW_DEFINITION, workflow, Include.NON_DELETED);
    if (current != null
        && current.getStatus() == WorkflowInstance.WorkflowStatus.RUNNING
        && definition != null
        && definition.getTrigger() instanceof EventBasedEntityTriggerDefinition
        && definition.getId().equals(current.getWorkflowDefinitionId())
        && about
            .getId()
            .toString()
            .equals(eventVariable(current, Workflow.RELATED_ENTITY_ID_VARIABLE))) {
      final TaskRepository tasks = (TaskRepository) Entity.getEntityRepository(Entity.TASK);
      priorOpenApprovals(tasks, about, definition.getId(), runId, null)
          .filter(prior -> !ChangeRequestTasks.reviewsChangeRequest(prior))
          .filter(prior -> isEarlierEvent(runs.getById(prior.getWorkflowInstanceId()), current))
          .forEach(prior -> supersedeQuietly(workflow, tasks, prior, GOVERNANCE_BOT));
    }
  }

  private static Object eventVariable(WorkflowInstance run, String name) {
    return run.getVariables() == null
        ? null
        : run.getVariables().get(getNamespacedVariableName(GLOBAL_NAMESPACE, name));
  }

  private static boolean isEarlierEvent(WorkflowInstance prior, WorkflowInstance current) {
    return prior != null
        && prior.getStartedAt() != null
        && current.getStartedAt() != null
        && prior.getStartedAt() < current.getStartedAt()
        && eventVariable(current, TRIGGERING_VERSION_VARIABLE) instanceof Number currentVersion
        && (!(eventVariable(prior, TRIGGERING_VERSION_VARIABLE) instanceof Number priorVersion)
            || priorVersion.doubleValue() <= currentVersion.doubleValue());
  }

  private static Stream<Task> priorOpenApprovals(
      TaskRepository taskRepository,
      EntityReference about,
      UUID workflowDefinitionId,
      UUID workflowInstanceId,
      String requesterToMatch) {
    return taskRepository
        .listNonTerminalTasksByEntityAndCategory(
            about.getFullyQualifiedName(), TaskCategory.Approval)
        .stream()
        .filter(
            prior ->
                prior != null
                    && prior.getAbout() != null
                    && EntityUtil.entityReferenceMatch.test(about, prior.getAbout()))
        .filter(
            prior ->
                isSupersedablePriorApprovalTask(
                    prior, workflowDefinitionId, workflowInstanceId, requesterToMatch));
  }

  /**
   * A lifecycle can ask for approval of several moves on one asset at once, such as its onboarding
   * step and a transition to Deprecated, so a new approval replaces only an earlier one for a move
   * to the same stage. Comparing the target alone keeps an approval asked from an earlier stage, for
   * a transition from any stage, from staying open next to its replacement. An approval that gates
   * no lifecycle move, on either side, replaces as before.
   */
  static boolean decidesSameMove(Task prior, LifecycleMove move) {
    boolean same = true;
    if (move != null && prior.getPayload() != null) {
      // The task payload is free-form JSON shared by every task type, so it is read as a map.
      Map<String, Object> payload = JsonUtils.getMap(prior.getPayload());
      Object priorMove = payload == null ? null : payload.get(LIFECYCLE_MOVE_KEY);
      same =
          priorMove == null
              || Objects.equals(
                  JsonUtils.convertValue(priorMove, LifecycleMove.class).getTargetStage(),
                  move.getTargetStage());
    }
    return same;
  }

  static boolean isSupersedablePriorApprovalTask(
      Task prior,
      UUID currentWorkflowDefinitionId,
      UUID currentWorkflowInstanceId,
      String requesterToMatch) {
    return prior != null
        && currentWorkflowInstanceId != null
        && currentWorkflowDefinitionId != null
        && prior.getWorkflowInstanceId() != null
        && !isTerminalTaskStatus(prior.getStatus())
        && prior.getResolution() == null
        && !prior.getWorkflowInstanceId().equals(currentWorkflowInstanceId)
        && currentWorkflowDefinitionId.equals(resolvePriorWorkflowDefinitionId(prior))
        && (requesterToMatch == null || requesterToMatch.equals(prior.getUpdatedBy()));
  }

  /**
   * Resolve the prior task's workflow definition id, falling back to its workflow instance when the
   * task itself carries none. Tasks migrated from the pre-2.0 thread model were wired to a workflow
   * instance but never stamped with a workflowDefinitionId, which would otherwise make the supersede
   * comparison above fail against a null and leave duplicate approval tasks on re-edit. The lookup is
   * a single indexed read of the instance record and only runs on the null-definition fallback path.
   */
  private static UUID resolvePriorWorkflowDefinitionId(Task prior) {
    UUID definitionId = prior.getWorkflowDefinitionId();
    if (definitionId == null && prior.getWorkflowInstanceId() != null) {
      WorkflowInstanceRepository workflowInstanceRepository =
          (WorkflowInstanceRepository)
              Entity.getEntityTimeSeriesRepository(Entity.WORKFLOW_INSTANCE);
      WorkflowInstance priorInstance =
          workflowInstanceRepository.getById(prior.getWorkflowInstanceId());
      if (priorInstance != null) {
        definitionId = priorInstance.getWorkflowDefinitionId();
      }
    }
    return definitionId;
  }

  private static void cancelAndTerminatePriorApproval(
      String workflow, TaskRepository taskRepository, Task prior, String updatedBy) {
    LOG.info(
        "[CreateTask] Superseding prior approval task '{}' (workflowInstance '{}') with a newer run",
        prior.getId(),
        prior.getWorkflowInstanceId());
    boolean held =
        TaskResolutionScope.holdOrDefer(
            prior.getId(),
            () -> {
              if (taskRepository.closeIfStillOpen(
                  prior.getId(), updatedBy, SUPERSEDED_BY_NEWER_RUN)) {
                PostCommitActionQueue.runOrDefer(
                    () ->
                        dispatchPriorInstanceTermination(
                            workflow, prior.getId(), prior.getWorkflowInstanceId()));
              }
            });
    if (!held) {
      LOG.warn(
          "[CreateTask] Prior approval task '{}' is held by another server and stays open",
          prior.getId());
    }
  }

  private static void dispatchPriorInstanceTermination(
      String mainWorkflowName, UUID priorTaskId, UUID priorInstanceId) {
    // Run on the shared async executor in its own transaction so deleting the superseded Flowable
    // process can never poison the current task-creation transaction. Flowable runs as a standalone
    // engine with its own JDBC connection, so the close above already committed in a separate OM
    // transaction before this dispatch. The worker reads the prior task straight from the database
    // (not the entity cache) to observe that committed status, and only terminates the process
    // while the task is still Cancelled: a still-live approval is never orphaned, and a reviewer's
    // decision recorded over the cancel leaves the run that carries it to finish.
    AsyncService.getInstance()
        .submitDatabaseTask(
            DatabaseOperation.WORKFLOW_TASK,
            priorInstanceId.toString(),
            () -> {
              terminateSupersededInstance(mainWorkflowName, priorTaskId, priorInstanceId);
              return null;
            })
        .exceptionally(
            ex -> {
              LOG.error(
                  "[CreateTask] Failed to terminate superseded workflow instance '{}'",
                  priorInstanceId,
                  ex);
              return null;
            });
  }

  private static void terminateSupersededInstance(
      String mainWorkflowName, UUID priorTaskId, UUID priorInstanceId) {
    TaskRepository taskRepository = (TaskRepository) Entity.getEntityRepository(Entity.TASK);
    Task prior = taskRepository.findCommittedTask(priorTaskId);
    if (prior != null
        && prior.getStatus() == TaskEntityStatus.Cancelled
        && priorInstanceId.equals(prior.getWorkflowInstanceId())) {
      endSupersededRun(taskRepository, prior, mainWorkflowName);
    } else {
      LOG.debug(
          "[CreateTask] Prior approval task '{}' is not cancelled (status={}); leaving its workflow "
              + "process intact",
          priorTaskId,
          prior == null ? null : prior.getStatus());
    }
  }

  // The run's tasks still open in other branches are held across the delete, read again once held,
  // so a reviewer resolving one finishes first and its decision stands, and a task that resolution
  // opened is held too. The tasks still open are closed only once the run's process is gone: a
  // process the delete failed to remove still runs them.
  private static void endSupersededRun(
      TaskRepository taskRepository, Task prior, String mainWorkflowName) {
    Task hydratedPrior = taskRepository.hydrateStoredTask(prior);
    TaskResolutionScope.HeldTasks held =
        TaskResolutionScope.holdAllAsReadAgain(
            () ->
                taskRepository.listOtherOpenTasksOfRun(hydratedPrior).stream()
                    .map(Task::getId)
                    .toList(),
            otherOpenTaskIds ->
                endRunAndCloseItsTasks(taskRepository, prior, mainWorkflowName, otherOpenTaskIds));
    if (!held.isHeld()) {
      LOG.warn(
          "[CreateTask] Superseded run '{}' keeps running: its open tasks are still being resolved",
          prior.getWorkflowInstanceId());
    } else if (!held.isDone()) {
      LOG.warn(
          "[CreateTask] Superseded run '{}' keeps its open tasks: its process could not be deleted",
          prior.getWorkflowInstanceId());
    }
  }

  private static boolean endRunAndCloseItsTasks(
      TaskRepository taskRepository,
      Task prior,
      String mainWorkflowName,
      List<UUID> otherOpenTaskIds) {
    boolean isRunEnded =
        WorkflowHandler.getInstance()
            .terminateWorkflowInstance(
                prior.getWorkflowInstanceId(), mainWorkflowName, SUPERSEDED_BY_NEWER_RUN);
    if (isRunEnded) {
      otherOpenTaskIds.forEach(
          taskId ->
              taskRepository.closeIfStillOpen(taskId, GOVERNANCE_BOT, SUPERSEDED_BY_NEWER_RUN));
    }
    return isRunEnded;
  }

  /**
   * The approval threshold a new task starts with. Under {@link
   * WorkflowStartVariables#APPROVAL_MODE_ALL_ASSIGNEES} every assignee entry must approve, so the
   * node's threshold is raised to the entry count; a team is one entry, covered by any member.
   * Every other mode keeps the node's threshold.
   *
   * <p>The threshold never exceeds the number of users able to vote. The requester is removed from
   * the assignees to prevent self-approval, so a node requiring two approvals from an owner and a
   * reviewer would otherwise leave the task open forever when the reviewer made the change. A list
   * holding a team is not capped, since any number of its members can vote.
   * ADR:2026-11-12-approval-threshold-never-exceeds-eligible-voters
   */
  static int resolveApprovalThreshold(
      String approvalMode, int nodeThreshold, List<EntityReference> assignees) {
    return capAtUsersAbleToVote(
        modeApprovalThreshold(
            approvalMode, nodeThreshold, assignees == null ? 0 : assignees.size()),
        assignees);
  }

  /**
   * The node's approval threshold under the run's approval mode: raised to the entry count when
   * every assignee entry must approve, the node's own otherwise.
   */
  public static int modeApprovalThreshold(String approvalMode, int nodeThreshold, int entries) {
    return WorkflowStartVariables.APPROVAL_MODE_ALL_ASSIGNEES.equals(approvalMode)
        ? Math.max(nodeThreshold, entries)
        : nodeThreshold;
  }

  /**
   * The policy a change request is decided by. Both thresholds get the same cap as the task's, or
   * the only eligible reviewer's decision would read as reviewers failing to agree.
   * ADR:2026-11-12-approval-threshold-never-exceeds-eligible-voters
   */
  static ReviewPolicy reviewPolicy(
      int nodeApprovalThreshold,
      int rejectionThreshold,
      boolean partialDecisions,
      List<EntityReference> assignees) {
    return new ReviewPolicy()
        .withApprovalThreshold(capAtUsersAbleToVote(nodeApprovalThreshold, assignees))
        .withRejectionThreshold(capAtUsersAbleToVote(rejectionThreshold, assignees))
        .withPartialDecisions(partialDecisions);
  }

  /**
   * Caps an approval or rejection threshold at the users able to vote, so neither is out of reach
   * once the requester is removed. ADR:2026-11-12-approval-threshold-never-exceeds-eligible-voters
   */
  static int capAtUsersAbleToVote(int threshold, List<EntityReference> assignees) {
    boolean onlyUsers =
        assignees != null
            && !assignees.isEmpty()
            && assignees.stream().allMatch(assignee -> Entity.USER.equals(assignee.getType()));
    return onlyUsers ? capAtUsersAbleToVote(threshold, assignees.size()) : threshold;
  }

  /** Caps a threshold at a known number of users able to vote. */
  public static int capAtUsersAbleToVote(int threshold, int usersAbleToVote) {
    return Math.min(threshold, usersAbleToVote);
  }

  static List<EntityReference> resolveExistingTaskAssignees(
      Task existingTask,
      List<EntityReference> workflowAssignees,
      List<EntityReference> requestedAssignees,
      String targetStageId) {
    if (existingTask.getType() == TaskEntityType.TestCaseResolution
        && requestedAssignees != null
        && requestedAssignees.isEmpty()
        && isIncidentReturnToTriage(existingTask.getWorkflowStageId(), targetStageId)) {
      return List.of();
    }
    List<EntityReference> existingAssignees = existingTask.getAssignees();
    boolean hasExistingAssignees = existingAssignees != null && !existingAssignees.isEmpty();
    boolean hasRequestedAssignees = requestedAssignees != null && !requestedAssignees.isEmpty();
    boolean hasWorkflowAssignees = workflowAssignees != null && !workflowAssignees.isEmpty();
    // API-created workflow-managed tasks seed taskAssignees into workflow start variables. The
    // persisted task row is the source of truth once assignees are set — subsequent workflow
    // callbacks must not overwrite it with BPMN candidates or the original snapshot.
    if (hasRequestedAssignees && hasExistingAssignees) {
      return null;
    }
    if (hasWorkflowAssignees) {
      return workflowAssignees;
    }
    if (hasRequestedAssignees) {
      return requestedAssignees;
    }
    return existingAssignees;
  }

  private static boolean isIncidentReturnToTriage(String currentStageId, String targetStageId) {
    return (IncidentWorkflowStages.NEW_STAGE_ID.equals(targetStageId)
            && !Objects.equals(currentStageId, targetStageId))
        || (IncidentWorkflowStages.ACK_STAGE_ID.equals(targetStageId)
            && IncidentWorkflowStages.ASSIGNED_STAGE_ID.equals(currentStageId));
  }

  // Delegates to TaskRepository.isTerminalStatus so the two predicates can't drift when a new
  // TaskEntityStatus value is added — the canonical NON_TERMINAL_TASK_STATUSES list on
  // TaskRepository is the single source of truth. Kept as a static wrapper here for call-site
  // readability at the workflow-lifecycle guards below.
  static boolean isTerminalTaskStatus(TaskEntityStatus status) {
    return TaskRepository.isTerminalStatus(status);
  }

  static boolean shouldSkipDeletedWorkflowManagedDraftTask(
      UUID requestedTaskId, boolean workflowManagedDraftTask, Task existingTask) {
    return workflowManagedDraftTask && requestedTaskId != null && existingTask == null;
  }

  static Task findExistingTaskWithRetry(
      TaskRepository taskRepository, UUID requestedTaskId, boolean workflowManagedDraftTask) {
    if (requestedTaskId == null) {
      return null;
    }

    Supplier<Task> lookupTask =
        () -> {
          try {
            return taskRepository.find(requestedTaskId, Include.ALL);
          } catch (EntityNotFoundException ignored) {
            LOG.debug(
                "[CreateTask] Task '{}' not visible yet during workflow callback", requestedTaskId);
            return null;
          }
        };

    if (!workflowManagedDraftTask) {
      return lookupTask.get();
    }

    Task existingTask =
        Retry.decorateSupplier(
                Retry.of(
                    "workflowManagedDraftTaskLookup", WORKFLOW_MANAGED_DRAFT_LOOKUP_RETRY_CONFIG),
                lookupTask)
            .get();

    if (existingTask == null) {
      LOG.info(
          "[CreateTask] Workflow-managed draft task '{}' remained unavailable after {} lookup attempts",
          requestedTaskId,
          WORKFLOW_MANAGED_DRAFT_LOOKUP_MAX_ATTEMPTS);
    }

    return existingTask;
  }

  private boolean partialDecisions(DelegateTask delegateTask) {
    return partialDecisionsExpr != null
        && Boolean.parseBoolean(String.valueOf(partialDecisionsExpr.getValue(delegateTask)));
  }

  // The review task an approval step that allows partial decisions opened in this run, recorded per
  // step so another approval step of the same run never takes it over.
  private static String stepTaskVariable(DelegateTask delegateTask) {
    return "%s_changeRequestTaskId".formatted(delegateTask.getTaskDefinitionKey());
  }

  // A change request decided change by change comes back to the same approval step with the changes
  // still pending; that step keeps the review task it opened, while it is still the request's open
  // task in this run.
  private Optional<UUID> reenteredStepTask(DelegateTask delegateTask, UUID workflowInstanceId) {
    Object stepTask =
        partialDecisions(delegateTask)
            ? delegateTask.getVariable(stepTaskVariable(delegateTask))
            : null;
    return ChangeRequestRun.from(new WorkflowVariableHandler(delegateTask))
        .map(run -> ChangeRequestService.openTaskOf(run.changeRequestId(), workflowInstanceId))
        .filter(open -> open.toString().equals(stepTask));
  }

  private UUID resolveRequestedTaskId(DelegateTask delegateTask) {
    String taskId =
        WorkflowVariableResolver.stringVariable(
            delegateTask, WorkflowStartVariables.TASK_ENTITY_ID);
    if (taskId != null && !taskId.isBlank()) {
      return UUID.fromString(taskId);
    }
    String businessKey =
        WorkflowHandler.getInstance().getProcessBusinessKey(delegateTask.getProcessInstanceId());
    if (businessKey == null || businessKey.isBlank()) {
      return null;
    }
    LOG.debug(
        "[CreateTask] Falling back to process business key '{}' as requested task id", businessKey);
    return UUID.fromString(businessKey);
  }

  private TaskEntityStatus resolveStageStatus(DelegateTask delegateTask) {
    String stageStatus = WorkflowVariableResolver.stringExpression(taskStatusExpr, delegateTask);
    if (stageStatus == null || stageStatus.isBlank()) {
      return TaskEntityStatus.Open;
    }
    return TaskEntityStatus.fromValue(stageStatus);
  }

  static Long resolveEffectiveDueDate(
      TaskEntityStatus stageStatus,
      TaskEntityType taskType,
      Object payload,
      Long requestedDueDate) {
    if (!isGrantedDataAccessRequest(stageStatus, taskType, payload)) {
      return requestedDueDate;
    }
    String duration = readDataAccessRequestPayload(payload).getDuration();
    if (duration == null || duration.isBlank()) {
      return requestedDueDate;
    }
    return parseMillisFromIso8601Duration(duration, requestedDueDate);
  }

  /**
   * Compute {@code payload.expirationDate} when the workflow enters the Granted stage. Anchoring
   * on stage entry (instead of on the user-invoked transition) covers both the manual path
   * (Approved → markAsGranted → Granted) and the PolicyAgent path (Review → approve →
   * PolicyAgent[granted] → Granted). Returns null when the stage isn't Granted or the payload
   * doesn't carry a parseable duration. Preserves an already-set {@code expirationDate} so a
   * re-entry into Granted doesn't silently extend access.
   */
  static Long resolveEffectiveExpirationDate(
      TaskEntityStatus stageStatus, TaskEntityType taskType, Object payload) {
    if (!isGrantedDataAccessRequest(stageStatus, taskType, payload)) {
      return null;
    }
    DataAccessRequestPayload darPayload = readDataAccessRequestPayload(payload);
    if (darPayload.getExpirationDate() != null) {
      return darPayload.getExpirationDate();
    }
    String duration = darPayload.getDuration();
    if (duration == null || duration.isBlank()) {
      return null;
    }
    return parseMillisFromIso8601Duration(duration, null);
  }

  /**
   * Returns the payload with {@code expirationDate} merged in when the task enters Granted.
   * Returns the original reference unchanged when there's nothing to add, so non-DAR workflows
   * that target Granted aren't penalised and the input map is never mutated.
   */
  static Object withGrantExpirationDate(
      TaskEntityStatus stageStatus, TaskEntityType taskType, Object payload) {
    Long expiration = resolveEffectiveExpirationDate(stageStatus, taskType, payload);
    if (expiration == null) {
      return payload;
    }
    DataAccessRequestPayload darPayload = readDataAccessRequestPayload(payload);
    if (darPayload.getExpirationDate() != null) {
      return payload;
    }
    return darPayload.withExpirationDate(expiration);
  }

  private static boolean isGrantedDataAccessRequest(
      TaskEntityStatus stageStatus, TaskEntityType taskType, Object payload) {
    return stageStatus == TaskEntityStatus.Granted
        && taskType == TaskEntityType.DataAccessRequest
        && payload != null;
  }

  private static DataAccessRequestPayload readDataAccessRequestPayload(Object payload) {
    // Task.payload is Object in the schema because the shape varies per taskType. The value
    // reaches this method as a raw JSON String (Flowable variable serialization) or as a
    // deserialized Map/POJO (repository read); handle both here rather than at every caller.
    try {
      DataAccessRequestPayload dar =
          payload instanceof String json
              ? JsonUtils.readValue(json, DataAccessRequestPayload.class)
              : JsonUtils.convertValueLenient(payload, DataAccessRequestPayload.class);
      // Deserializing a literal JSON null yields a null POJO; hand back an empty payload so
      // callers can null-check getters instead of guarding every readDataAccessRequestPayload(...).
      return dar != null ? dar : new DataAccessRequestPayload();
    } catch (RuntimeException invalidPayload) {
      LOG.trace("[CreateTask] Payload is not a DataAccessRequestPayload", invalidPayload);
      throw new IllegalArgumentException("Invalid DataAccessRequest task payload", invalidPayload);
    }
  }

  /**
   * A lifecycle approval gates a stage move, so its task names the move instead of listing the
   * entity's latest changes, which in a lifecycle are usually the workflow's own move into the
   * stage.
   */
  static Object approvalPayload(
      TaskEntityType taskType,
      EntityInterface<?> entity,
      Object payload,
      LifecycleMove move,
      Supplier<PreviewChanges> changes) {
    return move == null
        ? applyProposedChangesIfApproval(taskType, entity, payload, changes)
        : withLifecycleMove(payload, move);
  }

  static Object withLifecycleMove(Object payload, LifecycleMove move) {
    // The task payload is free-form JSON shared by every task type, so it is edited as a map.
    final Map<String, Object> updated =
        payload == null ? new LinkedHashMap<>() : new LinkedHashMap<>(JsonUtils.getMap(payload));
    updated.remove(ChangePreviewUtils.PROPOSED_CHANGES_KEY);
    updated.remove(ChangePreviewUtils.PROPOSED_CHANGES_BASE_VERSION_KEY);
    updated.remove(ChangePreviewUtils.PROPOSED_CHANGES_INCOMPLETE_KEY);
    updated.put(LIFECYCLE_MOVE_KEY, move);
    return updated;
  }

  /** A move made from any stage names the stage the asset is in when its approval is asked. */
  static LifecycleMove withCurrentStage(LifecycleMove move, EntityInterface<?> entity) {
    LifecycleMove resolved = move;
    // The generated status enums print their value.
    Object current = entity == null ? null : entity.getEntityStatus();
    if (move != null && move.getStage() == null && current != null) {
      resolved =
          new LifecycleMove()
              .withStage(EntityStatus.fromValue(current.toString()))
              .withTargetStage(move.getTargetStage());
    }
    return resolved;
  }

  private LifecycleMove readLifecycleMove(DelegateTask delegateTask) {
    final String json = WorkflowVariableResolver.stringExpression(lifecycleMoveExpr, delegateTask);
    return nullOrEmpty(json) ? null : JsonUtils.readValue(json, LifecycleMove.class);
  }

  /**
   * For approval task types (GlossaryApproval, RequestApproval), the task payload lists the changes
   * under review in {@code proposedChanges}. The changes are read only for those types; any other
   * task keeps its payload.
   */
  static Object applyProposedChangesIfApproval(
      TaskEntityType taskType,
      EntityInterface<?> entity,
      Object payload,
      Supplier<PreviewChanges> changes) {
    Object updated = payload;
    if (PREVIEWED_APPROVAL_TYPES.contains(taskType)) {
      updated = changes.get().applyTo(entity, payload);
    }
    return updated;
  }

  /**
   * The changes an approval task previews: the pending revision a change-request run reviews, or,
   * for any other run, the governed changes the entity's history holds since the approval cycle
   * began. It is read again at every task write. A failed read preserves any carried preview and
   * marks it incomplete, so the task can still open.
   * ADR:2026-11-27-approval-rejection-restores-the-reviewed-edit
   */
  record PreviewChanges(ChangeDescription pending, Supplier<CyclePreview> cycle) {
    static final PreviewChanges NONE = new PreviewChanges(null, null);

    Object applyTo(EntityInterface<?> entity, Object payload) {
      return cycle != null
          ? ChangePreviewUtils.withCyclePreview(entity, payload, cycle)
          : ChangePreviewUtils.buildProposedChangesPayload(entity, payload, pending);
    }
  }

  private static PreviewChanges previewChanges(
      DelegateTask delegateTask, EntityInterface<?> entity, List<Task> priors, boolean reentering) {
    return reviewsChangeRequest(delegateTask)
        ? new PreviewChanges(pendingChange(delegateTask), null)
        : new PreviewChanges(
            null,
            () ->
                cyclePreview(
                    new WorkflowVariableHandler(delegateTask),
                    getProcessDefinitionKeyFromId(delegateTask.getProcessDefinitionId()),
                    entity,
                    priors,
                    reentering));
  }

  // The history is read fresh, so a cache another node filled before the cycle's latest edit
  // cannot leave that edit out of the preview.
  static CyclePreview cyclePreview(
      WorkflowVariableHandler variables,
      String workflowFqn,
      EntityInterface<?> entity,
      List<Task> priors,
      boolean reentering) {
    String entityType = Entity.getEntityTypeFromObject(entity);
    Optional<ReviewedRange> ownRange =
        reentering ? ownApprovalRange(variables, entity.getId()) : Optional.empty();
    ApprovalCycle.clearReviewedRange(variables);
    CyclePreview preview;
    try (FreshReadScope.Handle ignored = FreshReadScope.enter()) {
      ApprovalCycleHistory history =
          ApprovalCycleHistory.forWorkflow(entityType, workflowFqn, variables);
      EntityInterface<?> current =
          ApprovalCycleHistory.currentVersion(
              Entity.getEntityRepository(entityType), entity.getId());
      Object triggeringVersion =
          variables.getNamespacedVariable(GLOBAL_NAMESPACE, TRIGGERING_VERSION_VARIABLE);
      List<PriorStart> priorStarts =
          priors.stream()
              .map(
                  prior -> WorkflowHandler.getInstance().priorApprovalStart(prior.getId(), current))
              .toList();
      double base =
          ApprovalCycle.baseVersion(
              TriggeringChange.baseVersion(
                  current,
                  triggeringVersion,
                  variables.getNamespacedVariable(GLOBAL_NAMESPACE, INHERITED_CHANGE_VARIABLE)),
              carriedApprovalBases(ownRange, priorStarts),
              () -> ApprovalCycleHistory.previousVersion(current));
      CycleChanges changes = history.changesSince(current, base);
      ApprovalCycle.recordReviewedRange(
          variables,
          new ReviewedRange(current.getId(), base, current.getVersion(), current.getUpdatedAt()));
      // A prior whose start is unknown may hold an edit this cycle cannot see, so the preview
      // warns.
      boolean priorStartsKnown = priorStarts.stream().allMatch(PriorStart::known);
      preview = new CyclePreview(base, changes.changes(), changes.complete() && priorStartsKnown);
    }
    return preview;
  }

  private static Optional<ReviewedRange> ownApprovalRange(
      WorkflowVariableHandler variables, UUID entityId) {
    Object range =
        variables.getNamespacedVariable(
            variables.getNodeNamespace(), ApprovalCycle.REVIEWED_RANGE_VARIABLE);
    return ApprovalCycle.rangeFor(range, entityId);
  }

  // Only runtime state may widen the rollback interval. Task payloads can be edited through REST.
  private static List<Double> carriedApprovalBases(
      Optional<ReviewedRange> ownRange, List<PriorStart> priorStarts) {
    return Stream.concat(
            ownRange.stream().map(ReviewedRange::base),
            priorStarts.stream()
                .map(PriorStart::base)
                .filter(OptionalDouble::isPresent)
                .map(OptionalDouble::getAsDouble))
        .toList();
  }

  private static Object linkChangeRequest(Object payload, DelegateTask delegateTask) {
    return ChangeRequestRun.from(new WorkflowVariableHandler(delegateTask))
        .map(
            run ->
                ChangePreviewUtils.withChangeRequestLink(
                    payload, run.changeRequestId(), run.revisionNumber()))
        .orElse(payload);
  }

  // Whether this run reviews a change request: such a run carries the request in its variables.
  // A change request's runs can finish out of order. The run of a revision the request has since
  // replaced must leave the newer revision's live review alone; attachTask then closes its own
  // task.
  static boolean reviewsStaleRevision(DelegateTask delegateTask) {
    return ChangeRequestRun.from(new WorkflowVariableHandler(delegateTask))
        .filter(
            run ->
                !ChangeRequestService.isActiveRevision(run.changeRequestId(), run.revisionNumber()))
        .isPresent();
  }

  private static boolean reviewsChangeRequest(DelegateTask delegateTask) {
    return ChangeRequestRun.from(new WorkflowVariableHandler(delegateTask)).isPresent();
  }

  /** The pending revision a change-request run reviews, or null for any other run. */
  private static ChangeDescription pendingChange(DelegateTask delegateTask) {
    return ChangeRequestRun.from(new WorkflowVariableHandler(delegateTask))
        .map(run -> ChangeRequestService.proposedChangeDescription(run.changeRequestId()))
        .orElse(null);
  }

  static Long parseMillisFromIso8601Duration(String duration, Long fallback) {
    Long millis = fallback;
    try {
      millis =
          ZonedDateTime.now(ZoneOffset.UTC)
              .plus(DurationUtil.parseIso8601(duration))
              .toInstant()
              .toEpochMilli();
    } catch (DateTimeParseException invalid) {
      LOG.warn(
          "[CreateTask] Could not parse ISO-8601 duration '{}'; falling back to caller default",
          duration);
    }
    return millis;
  }

  private TaskPriority resolveTaskPriority(DelegateTask delegateTask) {
    String priority =
        WorkflowVariableResolver.stringVariable(delegateTask, WorkflowStartVariables.TASK_PRIORITY);
    if (priority == null || priority.isBlank()) {
      return null;
    }
    return TaskPriority.fromValue(priority);
  }

  private String buildTaskDescription(EntityInterface<?> entity, TaskEntityType taskType) {
    return String.format("Approval required for %s", entity.getName());
  }

  /**
   * Optional, workflow-supplied reason (only the Policy Agent DAR path sets it). Wrapped so a
   * problem reading or typing it can never break task creation for the generic approval workflows
   * (Glossary, etc.) that never set it — for those it returns null and {@link #mergeManualGrantReason}
   * is a no-op.
   */
  private static String resolveManualGrantReason(DelegateTask delegateTask) {
    try {
      Object reason =
          new WorkflowVariableHandler(delegateTask)
              .getNamespacedVariable(GLOBAL_NAMESPACE, "manualGrantReason");
      // Flowable process variables are untyped Object; the DAR path sets this as a String. Any
      // other
      // shape (or an unset variable → null) means "no reason", so mergeManualGrantReason no-ops.
      return reason instanceof String s ? s : null;
    } catch (Exception e) {
      // Missing variable already returns null above; only a real lookup error reaches here.
      LOG.debug("[CreateTask] Could not resolve manualGrantReason: {}", e.getMessage());
      return null;
    }
  }

  /**
   * Attach a workflow-supplied reason (only the Policy Agent DAR path sets it) to the task payload
   * as {@code manualGrantReason} — its own structured field, so the UI renders it separately from
   * the description. Returns the payload unchanged for tasks/workflows that don't set one.
   */
  static Object mergeManualGrantReason(Object payload, String reason) {
    Object result = payload;
    if (reason != null && !reason.isBlank()) {
      // manualGrantReason is only ever set on the DAR path. Reuse the tolerant reader that
      // handles raw JSON String (Flowable variable serialization) and Map/POJO (repository read)
      // payloads and never returns null; strict convertValue would throw on a String payload.
      result = readDataAccessRequestPayload(payload).withManualGrantReason(reason);
    }
    return result;
  }

  private EntityReference resolveCreatedByReference(
      EntityReference requestedCreatedBy,
      EntityInterface<?> entity,
      Object payload,
      TaskEntityType taskType,
      String triggeringUser) {
    if (requestedCreatedBy != null && requestedCreatedBy.getId() != null) {
      return requestedCreatedBy;
    }
    EntityReference payloadCreator = extractPayloadCreatedBy(payload, taskType);
    if (payloadCreator != null) {
      return payloadCreator;
    }
    String userName = triggeringUser != null ? triggeringUser : lastEditor(entity);
    if (userName == null || userName.isEmpty()) {
      userName = DEFAULT_SYSTEM_USER;
    }
    try {
      return Entity.getEntityReferenceByName(Entity.USER, userName, Include.NON_DELETED);
    } catch (Exception e) {
      return Entity.getEntityReferenceByName(Entity.USER, DEFAULT_SYSTEM_USER, Include.NON_DELETED);
    }
  }

  // The filer is the editor who started the run, as in self-approval prevention: a stage written by
  // the previous gate's approver must not make that approver the filer of the next approval task.
  private static String triggeringUser(DelegateTask delegateTask) {
    // Flowable stores process variables as untyped Object; only entity-event triggers set it.
    Object user =
        delegateTask.getVariable(getNamespacedVariableName(GLOBAL_NAMESPACE, UPDATED_BY_VARIABLE));
    return user instanceof String name && !name.isBlank() ? name : null;
  }

  private static String lastEditor(EntityInterface<?> entity) {
    return entity != null ? entity.getUpdatedBy() : null;
  }

  static EntityReference extractPayloadCreatedBy(Object payload, TaskEntityType taskType) {
    if (taskType != TaskEntityType.RecognizerFeedbackApproval
        && taskType != TaskEntityType.DataQualityReview) {
      return null;
    }
    RecognizerFeedbackTaskPayload feedbackPayload = readRecognizerFeedbackTaskPayload(payload);
    RecognizerFeedback feedback = feedbackPayload != null ? feedbackPayload.feedback() : null;
    if (feedback == null || feedback.getCreatedBy() == null) {
      return null;
    }
    return feedback.getCreatedBy();
  }

  private static RecognizerFeedbackTaskPayload readRecognizerFeedbackTaskPayload(Object payload) {
    // Task.payload is Object in the schema because the shape varies per taskType. The value
    // reaches this method as a raw JSON String (Flowable variable serialization), the concrete
    // POJO (in-process reuse), or a deserialized Map (repository read); handle all three here.
    try {
      if (payload instanceof RecognizerFeedbackTaskPayload feedbackPayload) {
        return feedbackPayload;
      }
      if (payload instanceof String json) {
        return JsonUtils.readValueLenient(json, RecognizerFeedbackTaskPayload.class);
      }
      return JsonUtils.convertValueLenient(payload, RecognizerFeedbackTaskPayload.class);
    } catch (RuntimeException invalidPayload) {
      LOG.trace("[CreateTask] Payload is not a RecognizerFeedbackTaskPayload", invalidPayload);
      throw new IllegalArgumentException(
          "Invalid recognizer feedback task payload", invalidPayload);
    }
  }

  // For pending-change (hook) workflows the requester is the editor who caused this run - the value
  // the trigger carries in the global updatedBy variable and the value the held change is keyed by
  // -
  // not the persisted entity's updatedBy, which the gate's revert resets to the previous editor.
  // Falls back to the entity-derived value, leaving every other task type on its existing behavior.
  // Resolve a user EntityReference by name, falling back to the already-resolved reference when the
  // name is blank or the user cannot be looked up - so aligning createdBy with the requester never
  // leaves the task without a creator.
  EntityReference resolveUserReferenceOrDefault(String userName, EntityReference fallback) {
    EntityReference ref = fallback;
    if (userName != null && !userName.isBlank()) {
      try {
        ref = Entity.getEntityReferenceByName(Entity.USER, userName, Include.NON_DELETED);
      } catch (Exception e) {
        LOG.debug(
            "[CreateTask] Could not resolve user reference for '{}'; keeping creator", userName);
      }
    }
    return ref;
  }

  String resolveRequester(
      DelegateTask delegateTask, EntityInterface<?> entity, EntityReference createdByRef) {
    String requester = null;
    if (reviewsChangeRequest(delegateTask)) {
      // Flowable stores process variables as untyped Object; the trigger sets the global updatedBy
      // as a String (the editor who caused this run).
      Object globalUpdatedBy =
          new WorkflowVariableHandler(delegateTask)
              .getNamespacedVariable(GLOBAL_NAMESPACE, UPDATED_BY_VARIABLE);
      if (globalUpdatedBy instanceof String editor && !editor.isBlank()) {
        requester = editor;
      }
    }
    if (requester == null) {
      requester = resolveUpdatedBy(entity, createdByRef);
    }
    return requester;
  }

  private String resolveUpdatedBy(EntityInterface<?> entity, EntityReference createdByRef) {
    if (entity != null && entity.getUpdatedBy() != null && !entity.getUpdatedBy().isEmpty()) {
      return entity.getUpdatedBy();
    }
    if (createdByRef != null
        && createdByRef.getName() != null
        && !createdByRef.getName().isEmpty()) {
      return createdByRef.getName();
    }
    return DEFAULT_SYSTEM_USER;
  }

  private Object buildWorkflowPayload(
      TaskEntityType taskType,
      InputNamespaces inputNamespaces,
      WorkflowVariableHandler varHandler) {
    if (taskType != TaskEntityType.RecognizerFeedbackApproval
        && taskType != TaskEntityType.DataQualityReview) {
      return null;
    }
    String recognizerNamespace =
        inputNamespaces.namespaceForOrDefault(RECOGNIZER_FEEDBACK, GLOBAL_NAMESPACE);
    try {
      String feedbackJson =
          (String) varHandler.getNamespacedVariable(recognizerNamespace, RECOGNIZER_FEEDBACK);
      if (feedbackJson == null || feedbackJson.isEmpty()) {
        return null;
      }
      RecognizerFeedback feedback = JsonUtils.readValue(feedbackJson, RecognizerFeedback.class);
      return new RecognizerFeedbackTaskPayload(feedback, resolveRecognizerMetadata(feedback));
    } catch (Exception e) {
      LOG.warn("Failed to build recognizer feedback payload for task: {}", e.getMessage());
      return null;
    }
  }

  // The request keeps memories by id only, so it may read the derivation of any memory. The payload
  // stays a map: the workflow merges the term's pending changes into it and drops anything else.
  private static Object proposalPayload(EntityInterface<?> term) {
    List<MemoryDerivation> derivations =
        new MemoryDerivations()
            .find(Entity.GLOSSARY_TERM, List.of(term.getId()), UnaryOperator.identity());
    return JsonUtils.getMap(AutomationProposals.payloadFor(term, derivations));
  }

  @JsonInclude(JsonInclude.Include.NON_NULL)
  private record RecognizerFeedbackTaskPayload(
      RecognizerFeedback feedback, TagLabelRecognizerMetadata recognizer) {}

  private void terminateDeletedWorkflowManagedDraftTask(
      DelegateTask delegateTask, UUID requestedTaskId) {
    // Reason string matches WorkflowFailureListener's "Workflow-managed draft task " prefix.
    endRunWithoutTask(
        delegateTask,
        String.format(
            "Workflow-managed draft task %s was deleted before workflow materialization",
            requestedTaskId));
  }

  /**
   * Ends the run waiting on this user task before it has a task: through the node's termination
   * message when it has one, which records the run's end, or else by deleting its process with
   * {@code reason}, which WorkflowFailureListener must whitelist.
   */
  private void endRunWithoutTask(DelegateTask delegateTask, String reason) {
    String processInstanceId = delegateTask.getProcessInstanceId();
    RuntimeService runtimeService = WorkflowHandler.getInstance().getRuntimeService();
    try {
      Execution execution = findTerminationSubscription(delegateTask, runtimeService);
      if (execution != null) {
        LOG.info(
            "[CreateTask] Ending workflow instance '{}' without a task via its termination message: {}",
            processInstanceId,
            reason);
        runtimeService.messageEventReceived(
            deriveTerminationMessageName(delegateTask.getTaskDefinitionKey()), execution.getId());
      } else {
        LOG.info(
            "[CreateTask] Deleting workflow instance '{}' without a task: {}",
            processInstanceId,
            reason);
        runtimeService.deleteProcessInstance(processInstanceId, reason);
      }
    } catch (FlowableObjectNotFoundException e) {
      LOG.debug(
          "[CreateTask] Workflow instance '{}' already ended before it could be ended: {}",
          processInstanceId,
          reason);
    }
  }

  private Execution findTerminationSubscription(
      DelegateTask delegateTask, RuntimeService runtimeService) {
    String terminationMessageName =
        deriveTerminationMessageName(delegateTask.getTaskDefinitionKey());
    return terminationMessageName == null
        ? null
        : runtimeService
            .createExecutionQuery()
            .processInstanceId(delegateTask.getProcessInstanceId())
            .messageEventSubscriptionName(terminationMessageName)
            .singleResult();
  }

  /**
   * Whether this run, started by a parent's change, leaves the asset to the review deciding it:
   * the asset's review already ended (the rule its trigger applied when it started, read again now)
   * or a reviewer is resolving the approval it would supersede. The reviewer's decision stands and
   * the run opens no task (ADR:2026-12-09-derived-task-assignees-follow-the-entity,
   * ADR:2026-12-09-resolving-a-task-is-never-cancelled-by-its-own-entity-change).
   */
  private boolean yieldsToReviewDecision(
      DelegateTask delegateTask,
      WorkflowVariableHandler varHandler,
      EntityInterface<?> entity,
      UUID workflowInstanceId) {
    return varHandler.getNamespacedVariable(GLOBAL_NAMESPACE, INHERITED_CHANGE_VARIABLE) != null
        && (leavesDecided(delegateTask, entity)
            || isPriorApprovalBeingResolved(delegateTask, entity, workflowInstanceId));
  }

  /**
   * The task this run opened, or null when the run yields after opening it: a reviewer decided the
   * asset's review while the run opened its task, and that decision stands over this run as well.
   */
  private Task taskUnlessYielded(
      DelegateTask delegateTask,
      WorkflowVariableHandler varHandler,
      EntityInterface<?> entity,
      UUID workflowInstanceId,
      Task task) {
    Task kept = task;
    if (task != null
        && yieldsToReviewDecision(delegateTask, varHandler, entity, workflowInstanceId)) {
      TaskRepository taskRepository = (TaskRepository) Entity.getEntityRepository(Entity.TASK);
      taskRepository.closeIfStillOpen(task.getId(), GOVERNANCE_BOT, YIELDED_TO_REVIEW_DECISION);
      endRunWithoutTask(delegateTask, YIELDED_TO_REVIEW_DECISION);
      kept = null;
    }
    return kept;
  }

  private boolean leavesDecided(DelegateTask delegateTask, EntityInterface<?> entity) {
    String workflowName = inferWorkflowDefinitionRef(delegateTask);
    WorkflowDefinition workflow =
        workflowName == null
            ? null
            : Entity.findByNameOrNull(Entity.WORKFLOW_DEFINITION, workflowName, Include.ALL);
    return workflow != null && InheritedChange.leavesDecided(workflow, currentState(entity));
  }

  // Runs on the engine's job threads, which no request clears: the review state is read as
  // committed, not from a cache filled before the reviewer decided. The status is a stored field,
  // so no relationship is loaded.
  private static EntityInterface<?> currentState(EntityInterface<?> entity) {
    try (FreshReadScope.Handle ignored = FreshReadScope.enter()) {
      return Entity.getEntity(
          entity.getEntityReference().getType(), entity.getId(), "", Include.ALL);
    }
  }

  private boolean isPriorApprovalBeingResolved(
      DelegateTask delegateTask, EntityInterface<?> entity, UUID workflowInstanceId) {
    TaskRepository taskRepository = (TaskRepository) Entity.getEntityRepository(Entity.TASK);
    UUID workflowDefinitionId =
        resolveWorkflowDefinitionId(
            delegateTask,
            WorkflowVariableResolver.stringVariable(
                delegateTask, WorkflowStartVariables.WORKFLOW_DEFINITION_ID));
    return findPriorOpenApprovals(
            taskRepository,
            entity.getEntityReference(),
            workflowDefinitionId,
            workflowInstanceId,
            null)
        .stream()
        .map(Task::getId)
        .anyMatch(TaskResolutionScope::isResolving);
  }

  private String deriveTerminationMessageName(String taskDefinitionKey) {
    if (taskDefinitionKey == null || taskDefinitionKey.isBlank()) {
      return null;
    }
    int lastDot = taskDefinitionKey.lastIndexOf('.');
    if (lastDot < 0) {
      return null;
    }
    return taskDefinitionKey.substring(0, lastDot) + ".terminateProcess";
  }

  private TagLabelRecognizerMetadata resolveRecognizerMetadata(RecognizerFeedback feedback) {
    if (feedback == null || feedback.getEntityLink() == null || feedback.getTagFQN() == null) {
      return null;
    }

    try {
      MessageParser.EntityLink entityLink =
          MessageParser.EntityLink.parse(feedback.getEntityLink());
      String targetFQN = entityLink.getFullyQualifiedFieldValue();

      CollectionDAO.TagUsageDAO tagUsageDAO = Entity.getCollectionDAO().tagUsageDAO();
      List<TagLabel> tags = tagUsageDAO.getTags(targetFQN);
      return tags.stream()
          .filter(tagLabel -> feedback.getTagFQN().equals(tagLabel.getTagFQN()))
          .findFirst()
          .filter(tagLabel -> tagLabel.getMetadata() != null)
          .map(tagLabel -> tagLabel.getMetadata().getRecognizer())
          .orElse(null);
    } catch (Exception e) {
      LOG.debug(
          "Failed to resolve recognizer metadata for feedback '{}': {}",
          feedback.getId(),
          e.getMessage());
      return null;
    }
  }
}
