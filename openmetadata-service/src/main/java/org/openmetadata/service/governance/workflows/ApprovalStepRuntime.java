package org.openmetadata.service.governance.workflows;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.service.governance.workflows.Workflow.GLOBAL_NAMESPACE;
import static org.openmetadata.service.governance.workflows.Workflow.UPDATED_BY_VARIABLE;
import static org.openmetadata.service.governance.workflows.WorkflowVariableHandler.getNamespacedVariableName;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.flowable.bpmn.model.BpmnModel;
import org.flowable.bpmn.model.FieldExtension;
import org.flowable.bpmn.model.FlowElement;
import org.flowable.bpmn.model.ServiceTask;
import org.flowable.bpmn.model.SubProcess;
import org.flowable.engine.TaskService;
import org.flowable.identitylink.api.IdentityLink;
import org.flowable.identitylink.api.IdentityLinkType;
import org.flowable.task.api.Task;
import org.openmetadata.schema.governance.workflows.AutomaticApprovalReason;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.governance.approval.ChangeRequestRun;
import org.openmetadata.service.governance.workflows.elements.nodes.userTask.impl.ApprovalAssigneeRules;
import org.openmetadata.service.governance.workflows.elements.nodes.userTask.impl.AssigneeRule;
import org.openmetadata.service.governance.workflows.elements.nodes.userTask.impl.SetApprovalAssigneesImpl;
import org.openmetadata.service.tasks.TaskWorkflowLifecycleResolver.WorkflowStartVariables;
import org.openmetadata.service.util.FullyQualifiedName;

/**
 * The runtime state of the approval step that holds an open OM task: the assignee rule its node was
 * deployed with, the run's inputs to that rule and the list the rule published, read from the
 * workflow engine so a refresh resolves assignees exactly as the step did when it opened the task.
 * Only a step whose rule chose its list is read; one that copied the task's own assignees is not.
 */
@Slf4j
public final class ApprovalStepRuntime {
  private static final String ASSIGNEE_RULE_FIELD = "assigneesExpr";
  private static final String ASSIGNEES_VARIABLE_FIELD = "assigneesVarNameExpr";
  private static final String TASK_REVIEWERS_VARIABLE = "taskReviewers";
  private static final String APPROVAL_THRESHOLD_VARIABLE = "approvalThreshold";
  private static final String REJECTION_THRESHOLD_VARIABLE = "rejectionThreshold";
  private static final String APPROVERS_VARIABLE = "approversList";
  private static final String REJECTERS_VARIABLE = "rejectersList";
  public static final String AUTOMATIC_REASON_VARIABLE = "automaticApprovalReason";
  private static final List<String> VOTE_VARIABLES =
      List.of("votedUsers", APPROVERS_VARIABLE, REJECTERS_VARIABLE);

  private ApprovalStepRuntime() {}

  /** The step's inputs to its assignee rule and the list it published, as the run holds them. */
  public record ApprovalStep(
      String runtimeTaskId,
      AssigneeRule rule,
      String assigneesVariable,
      Set<String> publishedEntityLinks,
      Set<String> requesterEntityLinks,
      boolean ownersAssignable,
      List<String> taskReviewers,
      Set<String> voterEntityLinks,
      Votes votes,
      ChangeRequestRun changeRequest) {

    /** Whether the step reviews a change request, whose own policy then follows the thresholds. */
    public boolean reviewsChangeRequest() {
      return changeRequest != null;
    }
  }

  /** The thresholds the step closes at and the votes it has counted so far. */
  public record Votes(
      Integer approvalThreshold, Integer rejectionThreshold, int approvals, int rejections) {}

  /**
   * The step holding the task when its rule chose the list it published, or empty when no runtime
   * task waits on it, it has no assignee rule, or it copied the task's own assignees.
   */
  public static Optional<ApprovalStep> read(final UUID taskId) {
    return readStep(taskId, true);
  }

  /** The step holding the task, whether its rule chose its list or it copied the task's own. */
  public static Optional<ApprovalStep> readHolding(final UUID taskId) {
    return readStep(taskId, false);
  }

  private static Optional<ApprovalStep> readStep(
      final UUID taskId, final boolean chosenByRuleOnly) {
    final WorkflowHandler handler = WorkflowHandler.getInstance();
    final Task runtimeTask = handler.flowableTaskOf(taskId);
    Optional<ApprovalStep> step = Optional.empty();
    if (runtimeTask != null) {
      final String node = handler.getParentActivityId(runtimeTask.getExecutionId());
      step =
          deployedNode(runtimeTask.getProcessDefinitionId(), node)
              .flatMap(deployed -> stepOf(runtimeTask, deployed, chosenByRuleOnly));
    }
    return step;
  }

  /**
   * Points the step at the new assignees: the list it published, the runtime task's candidates, and
   * its thresholds.
   */
  public static void apply(
      final ApprovalStep step, final List<String> assigneeLinks, final Votes thresholds) {
    // One engine command, so the list, the candidates and the thresholds change together or not at
    // all: a step left with a threshold above the users able to vote could never close.
    WorkflowHandler.getInstance()
        .getManagementService()
        .executeCommand(
            commandContext -> {
              applyInCommand(step, assigneeLinks, thresholds);
              return null;
            });
  }

  private static void applyInCommand(
      final ApprovalStep step, final List<String> assigneeLinks, final Votes thresholds) {
    final TaskService taskService = WorkflowHandler.getInstance().getTaskService();
    taskService.setVariable(
        step.runtimeTaskId(), step.assigneesVariable(), JsonUtils.pojoToJson(assigneeLinks));
    // Inside a command the engine hands back the task's own link list, which each delete changes,
    // so the users to drop are collected before any is deleted.
    final List<String> previousCandidates =
        taskService.getIdentityLinksForTask(step.runtimeTaskId()).stream()
            .filter(link -> IdentityLinkType.CANDIDATE.equals(link.getType()))
            .map(IdentityLink::getUserId)
            .filter(Objects::nonNull)
            .toList();
    previousCandidates.forEach(user -> taskService.deleteCandidateUser(step.runtimeTaskId(), user));
    assigneeLinks.forEach(link -> taskService.addCandidateUser(step.runtimeTaskId(), link));
    setThresholds(taskService, step.runtimeTaskId(), thresholds);
  }

  /**
   * Readies the step to be approved by the workflow because nobody is left to ask: one more approval
   * closes it, and the completion is recorded as automatic rather than as a vote.
   */
  public static void prepareAutomaticApproval(final ApprovalStep step) {
    WorkflowHandler.getInstance()
        .getManagementService()
        .executeCommand(
            commandContext -> {
              prepareInCommand(step);
              return null;
            });
  }

  private static void prepareInCommand(final ApprovalStep step) {
    final TaskService taskService = WorkflowHandler.getInstance().getTaskService();
    final Votes votes = step.votes();
    setThresholds(
        taskService,
        step.runtimeTaskId(),
        new Votes(
            votes.approvals() + 1,
            votes.rejectionThreshold(),
            votes.approvals(),
            votes.rejections()));
    // Task-local, so a later approval step of the same run never reads this step's reason.
    taskService.setVariableLocal(
        step.runtimeTaskId(),
        AUTOMATIC_REASON_VARIABLE,
        AutomaticApprovalReason.NO_ASSIGNEES.value());
  }

  /** Undoes {@link #prepareAutomaticApproval} when the approval it readied did not happen. */
  public static void cancelAutomaticApproval(final ApprovalStep step) {
    WorkflowHandler.getInstance()
        .getManagementService()
        .executeCommand(
            commandContext -> {
              final TaskService taskService = WorkflowHandler.getInstance().getTaskService();
              taskService.removeVariableLocal(step.runtimeTaskId(), AUTOMATIC_REASON_VARIABLE);
              setThresholds(taskService, step.runtimeTaskId(), step.votes());
              return null;
            });
  }

  private static void setThresholds(
      final TaskService taskService, final String runtimeTaskId, final Votes thresholds) {
    if (thresholds.approvalThreshold() != null) {
      taskService.setVariable(
          runtimeTaskId, APPROVAL_THRESHOLD_VARIABLE, thresholds.approvalThreshold());
    }
    if (thresholds.rejectionThreshold() != null) {
      taskService.setVariable(
          runtimeTaskId, REJECTION_THRESHOLD_VARIABLE, thresholds.rejectionThreshold());
    }
  }

  /** The assignee rule a node was deployed with and the variable it publishes its list in. */
  private record DeployedNode(AssigneeRule rule, String assigneesVariable) {}

  private static Optional<ApprovalStep> stepOf(
      final Task runtimeTask, final DeployedNode deployed, final boolean chosenByRuleOnly) {
    final Map<String, Object> variables =
        WorkflowHandler.getInstance().getTaskService().getVariables(runtimeTask.getId());
    final boolean chosenByRule =
        Boolean.TRUE.equals(
            variables.get(
                SetApprovalAssigneesImpl.chosenByRuleVariable(deployed.assigneesVariable())));
    return chosenByRule || !chosenByRuleOnly
        ? Optional.of(stepOf(runtimeTask, deployed, variables))
        : Optional.empty();
  }

  private static ApprovalStep stepOf(
      final Task runtimeTask, final DeployedNode deployed, final Map<String, Object> variables) {
    return new ApprovalStep(
        runtimeTask.getId(),
        deployed.rule(),
        deployed.assigneesVariable(),
        links(variables.get(deployed.assigneesVariable())),
        requesterEntityLinks(variables),
        !Boolean.FALSE.equals(variables.get(WorkflowStartVariables.AUTO_ASSIGN_OWNERS)),
        ApprovalAssigneeRules.expandTeamsStrictly(
            references(variables.get(TASK_REVIEWERS_VARIABLE))),
        voterEntityLinks(variables),
        new Votes(
            WorkflowHandler.parseThresholdValue(variables.get(APPROVAL_THRESHOLD_VARIABLE)),
            WorkflowHandler.parseThresholdValue(variables.get(REJECTION_THRESHOLD_VARIABLE)),
            (int) userNames(variables.get(APPROVERS_VARIABLE)).count(),
            (int) userNames(variables.get(REJECTERS_VARIABLE)).count()),
        ChangeRequestRun.fromVariables(variables).orElse(null));
  }

  // The rule the running node was deployed with, which a later edit of the workflow definition
  // does not change for runs already under way.
  private static Optional<DeployedNode> deployedNode(
      final String processDefinitionId, final String node) {
    final BpmnModel model =
        WorkflowHandler.getInstance().getRepositoryService().getBpmnModel(processDefinitionId);
    final FlowElement element =
        node == null ? null : model.getMainProcess().getFlowElement(node, true);
    // The step's node is a SubProcess in every approval node the workflow builder deploys; any
    // other element type has no assignee rule to read.
    return element instanceof SubProcess subProcess
        ? subProcess.findAllSubFlowElementInFlowMapOfType(ServiceTask.class).stream()
            .filter(ApprovalStepRuntime::setsApprovalAssignees)
            .findFirst()
            .map(
                task ->
                    new DeployedNode(
                        AssigneeRule.from(field(task, ASSIGNEE_RULE_FIELD)),
                        field(task, ASSIGNEES_VARIABLE_FIELD)))
        : Optional.empty();
  }

  private static String field(final ServiceTask task, final String name) {
    return task.getFieldExtensions().stream()
        .filter(field -> name.equals(field.getFieldName()))
        .map(FieldExtension::getStringValue)
        .findFirst()
        .orElseThrow(
            () ->
                new IllegalStateException(
                    "Approval node service task %s has no %s field".formatted(task.getId(), name)));
  }

  // Flowable returns process variables as untyped Object; the node stores its list as JSON text.
  private static Set<String> links(final Object value) {
    final Set<String> links = new LinkedHashSet<>();
    if (value instanceof String json && !json.isBlank()) {
      links.addAll(JsonUtils.readObjects(json, String.class));
    }
    return links;
  }

  private static boolean setsApprovalAssignees(final ServiceTask task) {
    return SetApprovalAssigneesImpl.class.getName().equals(task.getImplementation());
  }

  private static Set<String> requesterEntityLinks(final Map<String, Object> variables) {
    final Set<String> requesters = new LinkedHashSet<>();
    Stream.of(
            variables.get(WorkflowStartVariables.TASK_UPDATED_BY),
            variables.get(getNamespacedVariableName(GLOBAL_NAMESPACE, UPDATED_BY_VARIABLE)))
        .flatMap(ApprovalStepRuntime::userName)
        .forEach(name -> requesters.add(userLink(name)));
    return requesters;
  }

  private static Set<String> voterEntityLinks(final Map<String, Object> variables) {
    final Set<String> voters = new LinkedHashSet<>();
    VOTE_VARIABLES.stream()
        .map(variables::get)
        .flatMap(ApprovalStepRuntime::userNames)
        .forEach(name -> voters.add(userLink(name)));
    return voters;
  }

  // Flowable returns process variables as untyped Object; the requester is stored as the user's
  // name, a String.
  private static Stream<String> userName(final Object value) {
    return value instanceof String name && !name.isBlank() ? Stream.of(name) : Stream.empty();
  }

  // Flowable returns process variables as untyped Object; vote lists are stored as lists of user
  // names.
  private static Stream<String> userNames(final Object value) {
    return value instanceof List<?> names
        ? names.stream().flatMap(ApprovalStepRuntime::userName)
        : Stream.empty();
  }

  private static String userLink(final String userName) {
    return ApprovalAssigneeRules.userLink(FullyQualifiedName.quoteName(userName));
  }

  private static List<EntityReference> references(final Object value) {
    List<EntityReference> references = List.of();
    if (value != null) {
      try {
        references = listOrEmpty(JsonUtils.readOrConvertValues(value, EntityReference.class));
      } catch (IllegalArgumentException e) {
        LOG.warn("Unreadable task reviewers on an approval step: {}", e.getMessage());
      }
    }
    return references;
  }
}
