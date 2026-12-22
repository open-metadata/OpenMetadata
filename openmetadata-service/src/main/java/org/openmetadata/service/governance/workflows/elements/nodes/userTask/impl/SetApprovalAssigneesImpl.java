package org.openmetadata.service.governance.workflows.elements.nodes.userTask.impl;

import static org.openmetadata.schema.governance.workflows.elements.nodes.userTask.Assignees__1.EmptyAssigneeStrategy.NONE;
import static org.openmetadata.service.governance.workflows.Workflow.EXCEPTION_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.GLOBAL_NAMESPACE;
import static org.openmetadata.service.governance.workflows.Workflow.RELATED_ENTITY_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.UPDATED_BY_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.WORKFLOW_RUNTIME_EXCEPTION;
import static org.openmetadata.service.governance.workflows.WorkflowHandler.getProcessDefinitionKeyFromId;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.flowable.common.engine.api.delegate.Expression;
import org.flowable.engine.delegate.BpmnError;
import org.flowable.engine.delegate.DelegateExecution;
import org.flowable.engine.delegate.JavaDelegate;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.governance.workflows.elements.nodes.userTask.Assignees__1.EmptyAssigneeStrategy;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.governance.workflows.AIAssetApprovalWorkflow;
import org.openmetadata.service.governance.workflows.WorkflowVariableHandler;
import org.openmetadata.service.governance.workflows.WorkflowVariableHandler.InputNamespaces;
import org.openmetadata.service.jdbi3.TaskRepository;
import org.openmetadata.service.resources.feeds.MessageParser;
import org.openmetadata.service.tasks.TaskWorkflowLifecycleResolver;
import org.openmetadata.service.tasks.TaskWorkflowLifecycleResolver.WorkflowStartVariables;
import org.openmetadata.service.util.FullyQualifiedName;

@Slf4j
public class SetApprovalAssigneesImpl implements JavaDelegate {
  private static final String CHOSEN_BY_RULE_SUFFIX = "ChosenByRule";
  private Expression assigneesExpr;
  private Expression assigneesVarNameExpr;
  private Expression inputNamespaceMapExpr;

  @Override
  public void execute(DelegateExecution execution) {
    WorkflowVariableHandler varHandler = new WorkflowVariableHandler(execution);
    try {
      // Returning an incident to triage must not immediately reassign its owner or candidates.
      if (Boolean.TRUE.equals(
          execution.getVariable(WorkflowStartVariables.INCIDENT_ASSIGNEES_CLEARED))) {
        String clearedVarName = assigneesVarNameExpr.getValue(execution).toString();
        execution.setVariable(clearedVarName, JsonUtils.pojoToJson(List.of()));
        execution.setVariable(chosenByRuleVariable(clearedVarName), false);
        execution.setVariable("hasAssignees", true);
        return;
      }
      InputNamespaces inputNamespaces = InputNamespaces.from(inputNamespaceMapExpr, execution);
      AssigneeRule rule = AssigneeRule.from(assigneesExpr.getValue(execution));
      MessageParser.EntityLink entityLink =
          MessageParser.EntityLink.parse(
              (String)
                  varHandler.getNamespacedVariable(
                      inputNamespaces.namespaceFor(RELATED_ENTITY_VARIABLE),
                      RELATED_ENTITY_VARIABLE));

      List<String> taskReviewers = resolveTaskProvidedAssignees(execution, "taskReviewers");
      List<String> taskAssignees = resolveTaskProvidedAssignees(execution, "taskAssignees");
      if (taskAssignees.isEmpty()) {
        taskAssignees = resolveCurrentTaskAssignees(execution);
      }
      boolean hasExplicitTaskAssignees = !taskAssignees.isEmpty();
      LOG.info(
          "[SetApprovalAssigneesImpl] process='{}' taskReviewers={} taskAssignees={}",
          execution.getProcessInstanceId(),
          taskReviewers,
          taskAssignees);
      Set<String> requesterEntityLinks = resolveRequesterEntityLinks(varHandler, execution);
      Set<String> assignees = new LinkedHashSet<>(taskReviewers);
      assignees.addAll(taskAssignees);
      if (!hasExplicitTaskAssignees) {
        assignees =
            ApprovalAssigneeRules.fromEntity(
                rule,
                entityLink,
                List.copyOf(assignees),
                requesterEntityLinks,
                isOwnerAutoAssignmentEnabled(execution));
      }

      boolean workflowManagedTask = isTaskWorkflowStep(execution);
      List<String> assigneeList = new ArrayList<>(assignees);

      // Prevent self-approval: remove the requester from the assignees. Task-managed workflows
      // (DAR, GlossaryApproval, RequestApproval) publish the requester as `taskUpdatedBy`; entity
      // workflows (glossary term / tag approval, certification changes, …) publish it as the
      // global `updatedBy`. Both are checked because each variable is authoritative for its own
      // workflow family — reading only one silently leaves the other's requester on the list. The
      // requester is never given back their own approval, even when no one else is left: the task
      // would be filed by them, and TaskAuthorPolicy denies a filer ResolveTask, so only an admin
      // could act on it. An emptied list goes to the empty-assignee strategy below instead.
      // ADR:2026-11-25-an-approval-never-goes-to-its-requester
      final EmptyAssigneeStrategy emptyAssigneeStrategy = rule.emptyStrategy();
      final boolean assignAdmins = rule.fallsBackToAdmins();
      assigneeList.removeAll(requesterEntityLinks);

      // Empty-assignee strategy: when nothing resolved (no reviewers/owners, or the only
      // assignee was the requester and was stripped above), apply the node's configured
      // fallback. ASSIGN_ADMINS, and SERVICE_AND_DOMAIN_OWNERS once the service and domain owners
      // resolved no one, route to all platform admins, excluding the requester so
      // self-approval can never happen. NONE leaves the list empty, so the approval node approves
      // automatically.
      if (assigneeList.isEmpty() && assignAdmins) {
        List<String> admins = ApprovalAssigneeRules.admins();
        admins.removeAll(requesterEntityLinks);
        assigneeList.addAll(admins);
        if (assigneeList.isEmpty()) {
          LOG.warn(
              "[Process: {}] Admin fallback resolved no assignees — the only platform admin is the requester; the task falls back to the asset's owners other than the requester",
              execution.getProcessInstanceId());
        }
      }

      // Persist the list as JSON array so TaskListener can read it.
      // Using setVariable instead of setVariableLocal to ensure visibility across subprocess.
      String assigneesVarName = assigneesVarNameExpr.getValue(execution).toString();
      execution.setVariable(assigneesVarName, JsonUtils.pojoToJson(assigneeList));
      // Only a list the rule chose follows the entity's owners and reviewers later; one copied from
      // the task's own assignees stays as it was picked.
      execution.setVariable(chosenByRuleVariable(assigneesVarName), !hasExplicitTaskAssignees);

      // An explicit admin fallback must never turn into implicit approval when no eligible
      // admin remains (for example, the requester is the sole admin). Keep an open task.
      boolean hasAssignees =
          workflowManagedTask
              || emptyAssigneeStrategy != NONE
              || !assigneeList.isEmpty()
              || AIAssetApprovalWorkflow.requiresSkillReview(execution, entityLink.getEntityType());
      execution.setVariable("hasAssignees", hasAssignees);

      LOG.debug(
          "[Process: {}] ✓ Set hasAssignees={}, assignees count: {}, flow will {}",
          execution.getProcessInstanceId(),
          hasAssignees,
          assigneeList.size(),
          hasAssignees
              ? (assigneeList.isEmpty() ? "create UNASSIGNED USER TASK" : "create USER TASK")
              : "AUTO-APPROVE");
    } catch (Exception exc) {
      LOG.error(
          "[{}] Failure: ", getProcessDefinitionKeyFromId(execution.getProcessDefinitionId()), exc);
      varHandler.setGlobalVariable(EXCEPTION_VARIABLE, ExceptionUtils.getStackTrace(exc));
      throw new BpmnError(WORKFLOW_RUNTIME_EXCEPTION, exc.getMessage());
    }
  }

  /** The variable saying whether the step's assignee rule chose the list in it. */
  public static String chosenByRuleVariable(String assigneesVarName) {
    return assigneesVarName + CHOSEN_BY_RULE_SUFFIX;
  }

  // Unset means on: only a workflow that explicitly turned owner auto-assignment off skips owners.
  private static boolean isOwnerAutoAssignmentEnabled(DelegateExecution execution) {
    return !Boolean.FALSE.equals(execution.getVariable(WorkflowStartVariables.AUTO_ASSIGN_OWNERS));
  }

  /**
   * Resolves the list of sources from the assignees config, handling all three generations of the
   * configuration format (assigneeSources → assigneeSource → addReviewers).
   */
  @SuppressWarnings("unchecked")
  private List<String> resolveSources(Map<String, Object> assigneesConfig) {
    List<String> assigneeSources = (List<String>) assigneesConfig.get("assigneeSources");
    if (assigneeSources != null) {
      return assigneeSources;
    }

    // Legacy: single-value assigneeSource
    String assigneeSource = (String) assigneesConfig.get("assigneeSource");
    if (assigneeSource != null) {
      return List.of(assigneeSource);
    }

    // Oldest legacy: addReviewers boolean
    boolean addReviewers = (boolean) assigneesConfig.getOrDefault("addReviewers", false);
    if (addReviewers) {
      return List.of("reviewers");
    }

    // No recognised source found: return empty list, which causes the task to be auto-approved.
    return List.of();
  }

  /**
   * Collects every possible requester entity-link surfaced by this execution. Task-managed
   * workflows (DataAccessRequest, GlossaryApproval, RequestApproval) publish the requester as
   * {@code taskUpdatedBy} via {@link
   * org.openmetadata.service.tasks.TaskWorkflowLifecycleResolver.WorkflowStartVariables}; entity
   * workflows (glossary-term / tag approval, certification changes, …) publish it as the global
   * {@code updatedBy} variable set by the workflow trigger. Both are read every time — no
   * fallback — so a workflow family that populates only one variable does not silently leak the
   * requester onto its own approval task's assignees list.
   */
  private Set<String> resolveRequesterEntityLinks(
      final WorkflowVariableHandler varHandler, final DelegateExecution execution) {
    Set<String> requesterEntityLinks = new LinkedHashSet<>();
    try {
      // Flowable stores process variables as untyped Object; instanceof pattern-matches on String
      // instead of a blind cast so a non-string / null variable does not throw and reintroduce the
      // self-approval leak via the catch-all below (Copilot review, 2026-08-04).
      Object taskUpdatedBy = execution.getVariable(WorkflowStartVariables.TASK_UPDATED_BY);
      if (taskUpdatedBy instanceof String taskUpdatedByStr) {
        addRequesterEntityLink(requesterEntityLinks, taskUpdatedByStr);
      }
      Object globalUpdatedBy =
          varHandler.getNamespacedVariable(GLOBAL_NAMESPACE, UPDATED_BY_VARIABLE);
      if (globalUpdatedBy instanceof String globalUpdatedByStr) {
        addRequesterEntityLink(requesterEntityLinks, globalUpdatedByStr);
      }
    } catch (Exception exc) {
      LOG.warn(
          "Failed to retrieve updatedBy variables for self-approval prevention: {}",
          exc.getMessage());
    }
    return requesterEntityLinks;
  }

  private void addRequesterEntityLink(
      final Set<String> requesterEntityLinks, final String updatedBy) {
    if (updatedBy != null && !updatedBy.trim().isEmpty()) {
      requesterEntityLinks.add(
          new MessageParser.EntityLink("user", FullyQualifiedName.quoteName(updatedBy))
              .getLinkString());
    }
  }

  private List<String> resolveTaskProvidedAssignees(
      DelegateExecution execution, String variableName) {
    Object rawValue = execution.getVariable(variableName);
    if (rawValue == null) {
      return List.of();
    }

    try {
      List<EntityReference> references =
          rawValue instanceof String
              ? JsonUtils.readValue(
                  (String) rawValue,
                  new com.fasterxml.jackson.core.type.TypeReference<List<EntityReference>>() {})
              : JsonUtils.convertValue(
                  rawValue,
                  new com.fasterxml.jackson.core.type.TypeReference<List<EntityReference>>() {});

      if (references == null || references.isEmpty()) {
        return List.of();
      }

      return ApprovalAssigneeRules.expandTeams(references);
    } catch (Exception exc) {
      LOG.warn(
          "Failed to resolve workflow-provided assignees from '{}': {}",
          variableName,
          exc.getMessage());
      return List.of();
    }
  }

  /**
   * A task workflow's start sets taskWorkflowManaged and taskEntityId. In an entity workflow an
   * earlier approval step's CreateTask also leaves taskEntityId at process scope, so a task id whose
   * task belongs to an entity-event workflow does not make this step a task workflow's: without
   * this, a later step with nobody to ask opened a task instead of approving.
   */
  private static boolean isTaskWorkflowStep(DelegateExecution execution) {
    final Object taskEntityId = execution.getVariable("taskEntityId");
    return Boolean.TRUE.equals(execution.getVariable("taskWorkflowManaged"))
        || (taskEntityId != null && !belongsToEntityEventWorkflow(taskEntityId.toString()));
  }

  private static boolean belongsToEntityEventWorkflow(String taskEntityId) {
    boolean entityEventTask = false;
    try {
      final TaskRepository taskRepository =
          (TaskRepository) Entity.getEntityRepository(Entity.TASK);
      final Task task =
          taskRepository.get(null, UUID.fromString(taskEntityId), taskRepository.getFields(""));
      entityEventTask =
          TaskWorkflowLifecycleResolver.isEntityEventWorkflow(task.getWorkflowDefinitionId());
    } catch (EntityNotFoundException | IllegalArgumentException exc) {
      LOG.debug("Task '{}' not found; treating the step as a task workflow's", taskEntityId);
    }
    return entityEventTask;
  }

  private List<String> resolveCurrentTaskAssignees(DelegateExecution execution) {
    Object taskEntityId = execution.getVariable("taskEntityId");
    if (taskEntityId == null) {
      return List.of();
    }

    try {
      TaskRepository taskRepository = (TaskRepository) Entity.getEntityRepository(Entity.TASK);
      Task task =
          taskRepository.get(
              null,
              UUID.fromString(taskEntityId.toString()),
              taskRepository.getFields(TaskRepository.FIELD_ASSIGNEES));
      if (TaskWorkflowLifecycleResolver.isEntityEventWorkflow(task.getWorkflowDefinitionId())
          || task.getAssignees() == null
          || task.getAssignees().isEmpty()) {
        return List.of();
      }
      return ApprovalAssigneeRules.expandTeams(task.getAssignees());
    } catch (Exception exc) {
      LOG.warn("Failed to resolve current task assignees from taskEntityId: {}", exc.getMessage());
      return List.of();
    }
  }
}
