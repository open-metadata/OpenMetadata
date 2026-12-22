package org.openmetadata.service.governance.workflows;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.core.Response.Status;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.flowable.engine.delegate.DelegateExecution;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.schema.governance.workflows.WorkflowInstance;
import org.openmetadata.schema.governance.workflows.elements.triggers.Event;
import org.openmetadata.schema.governance.workflows.elements.triggers.EventBasedEntityTriggerDefinition;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.TaskReviewVoteDecision;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.exception.TaskStateConflictException;
import org.openmetadata.service.governance.approval.ChangeRequestRun;
import org.openmetadata.service.governance.approval.ChangeRequestTasks;
import org.openmetadata.service.governance.approval.GovernanceApprovalRegistry;
import org.openmetadata.service.governance.workflows.elements.triggers.WorkflowTriggerFilters;
import org.openmetadata.service.jdbi3.AISkillRepository;
import org.openmetadata.service.jdbi3.RegistryDefinition;
import org.openmetadata.service.jdbi3.TaskRepository;
import org.openmetadata.service.jdbi3.WorkflowInstanceRepository;
import org.openmetadata.service.security.AuthorizationException;
import org.openmetadata.service.security.policyevaluator.SubjectContext;
import org.openmetadata.service.tasks.TaskReviewVotes;
import org.openmetadata.service.util.EntityUtil;

public final class AIAssetApprovalWorkflow {
  public static final Set<String> ASSET_TYPES =
      Set.of(
          Entity.AI_APPLICATION,
          Entity.LLM_MODEL,
          Entity.MCP_SERVER,
          Entity.PROMPT_TEMPLATE,
          Entity.AI_SKILL);
  static final String NAME = "AIAssetApprovalWorkflow";

  public static final String REVIEWED_SKILL = "reviewedSkill";
  private static final String SUBMITTER_CHECK =
      Workflow.getFlowableElementId("CheckAIAssetUpdatedByIsReviewer", "checkEntityAttributes");

  private static final String EVENT_STATUS = "registryEventEntityStatus";

  private static final String EVENT_TIME = "registryEventUpdatedAt";

  private static final String REVIEWED_DEFINITION = "registry.reviewedDefinition";

  private AIAssetApprovalWorkflow() {}

  public static boolean requiresSkillReview(DelegateExecution execution, String entityType) {
    return Entity.AI_SKILL.equals(entityType)
        && NAME.equals(
            WorkflowHandler.getProcessDefinitionKeyFromId(execution.getProcessDefinitionId()))
        && ChangeRequestRun.from(new WorkflowVariableHandler(execution)).isEmpty();
  }

  /** Route the deployed seed's submitter shortcut through the user task for skill packages. */
  public static boolean bypassesSkillReview(DelegateExecution execution, String entityType) {
    return SUBMITTER_CHECK.equals(execution.getCurrentActivityId())
        && requiresSkillReview(execution, entityType);
  }

  public static boolean isRegistryDecision(String workflow, String stage) {
    return NAME.equals(workflow)
        && (EntityStatus.APPROVED.value().equals(stage)
            || EntityStatus.REJECTED.value().equals(stage));
  }

  static void recordEventStatus(ChangeEvent event, Map<String, Object> variables) {
    if (ASSET_TYPES.contains(event.getEntityType())) {
      final String status =
          event.getEntity() == null
              ? null
              : JsonUtils.readOrConvertValue(event.getEntity(), JsonNode.class)
                  .path(Entity.FIELD_ENTITY_STATUS)
                  .asText(null);
      if (event.getTimestamp() != null) {
        variables.put(global(EVENT_TIME), event.getTimestamp());
      }
      variables.put(
          global(EVENT_STATUS), status == null ? EntityStatus.UNPROCESSED.value() : status);
    }
  }

  /** An older event must not open a new task that supersedes the reviewer's current task. */
  public static boolean acceptsEvent(
      String workflow, String entityType, WorkflowVariableHandler variables) {
    boolean accepts = true;
    if (NAME.equals(workflow)) {
      final Object status =
          variables.getNamespacedVariable(Workflow.GLOBAL_NAMESPACE, EVENT_STATUS);
      accepts =
          (status == null || EntityStatus.IN_REVIEW.value().equals(status))
              && (!ASSET_TYPES.contains(entityType)
                  || reviewsCurrentSubmission(entityType, variables));
    }
    return accepts;
  }

  private static boolean reviewsCurrentSubmission(String type, WorkflowVariableHandler variables) {
    final Object id =
        variables.getNamespacedVariable(
            Workflow.GLOBAL_NAMESPACE, Workflow.RELATED_ENTITY_ID_VARIABLE);
    final Object version =
        variables.getNamespacedVariable(
            Workflow.GLOBAL_NAMESPACE, Workflow.TRIGGERING_VERSION_VARIABLE);
    return id instanceof String assetId
        ? reviewsCurrentSubmission(type, UUID.fromString(assetId), version)
        : !Entity.AI_SKILL.equals(type);
  }

  private static boolean reviewsCurrentSubmission(String type, UUID id, Object version) {
    return Entity.AI_SKILL.equals(type)
        ? version instanceof Number revision
            && ((AISkillRepository) Entity.getEntityRepository(type))
                .isCurrentPackageReview(id, revision.doubleValue())
        : RegistryReviewNotes.includesVersion(id, version);
  }

  public static boolean isRegistryTask(String workflow, Task task) {
    return NAME.equals(workflow)
        && ASSET_TYPES.contains(task.getAbout().getType())
        && task.getWorkflowInstanceId() != null
        && task.getWorkflowDefinitionId() != null;
  }

  /** Only an assigned human can release a skill package through its workflow task. */
  public static void recordSkillReview(Task task, String user, Map<String, Object> variables) {
    if (task.getAbout() != null
        && Entity.AI_SKILL.equals(task.getAbout().getType())
        && !ChangeRequestTasks.reviewsChangeRequest(task)
        && task.getWorkflowDefinitionId() != null) {
      // A run that is already open keeps resolving its tasks after its workflow is soft-deleted
      // (ADR:2026-12-03-a-suspended-workflow-finishes-the-runs-it-already-started), so the
      // registry definition must be looked up with Include.ALL the way CreateTask does.
      final WorkflowDefinition registry =
          Entity.findByNameOrNull(Entity.WORKFLOW_DEFINITION, NAME, Include.ALL);
      if (registry != null && registry.getId().equals(task.getWorkflowDefinitionId())) {
        final var subject = SubjectContext.getSubjectContext(user);
        if (subject.isBot() || !subject.isOwner(task.getAssignees())) {
          throw new AuthorizationException(
              "Only an assigned human reviewer may decide a skill package review");
        }
        variables.put(REVIEWED_SKILL, task.getAbout().getId().toString());
      }
    }
  }

  public static void requireSkillReview(
      WorkflowVariableHandler variables, String source, String stage) {
    final Object reviewed = variables.getNamespacedVariable(source, REVIEWED_SKILL);
    final Object target =
        variables.getNamespacedVariable(
            Workflow.GLOBAL_NAMESPACE, Workflow.RELATED_ENTITY_ID_VARIABLE);
    final TaskReviewVoteDecision vote =
        TaskReviewVotes.decisionForResult(
            variables.getNamespacedVariable(source, Workflow.RESULT_VARIABLE));
    if (Workflow.GLOBAL_NAMESPACE.equals(source)
        || reviewed == null
        || !reviewed.equals(target)
        || vote == null
        || !vote.value().equals(stage)) {
      throw new BadRequestException(
          "Skill publication requires a decision from an assigned reviewer");
    }
  }

  /** Serialize competing task creators with each other and with registry resubmission. */
  public static Task createTaskIfCurrent(Task task, Supplier<Task> create) {
    final var about = task.getAbout();
    final var repository = Entity.getEntityRepository(about.getType());
    return repository.executeInTransaction(
        () -> {
          final var dao = repository.getDao();
          final String json = dao.findJsonByIdForUpdate(about.getId(), Include.NON_DELETED);
          return json != null
                  && dao.jsonToEntity(json, about.getId()).getEntityStatus()
                      == EntityStatus.IN_REVIEW
                  && reviewsLatestEvent(task)
              ? withReviewedDefinition(create.get())
              : null;
        });
  }

  private static Task withReviewedDefinition(Task task) {
    if (task != null && !Entity.AI_SKILL.equals(task.getAbout().getType())) {
      Entity.getCollectionDAO()
          .entityExtensionDAO()
          .insert(
              task.getId(),
              REVIEWED_DEFINITION,
              REVIEWED_DEFINITION,
              JsonUtils.pojoToJson(currentDefinition(task)));
    }
    return task;
  }

  /**
   * An edit during a review can reach the asset before its new task replaces this one, and an edit
   * by a bot opens no task at all. Rejecting stays possible, so the asset can be submitted again.
   */
  public static void requireReviewedDefinition(Task task) {
    if (task.getAbout() != null && ASSET_TYPES.contains(task.getAbout().getType())) {
      final String reviewed =
          Entity.getCollectionDAO()
              .entityExtensionDAO()
              .getExtension(task.getId(), REVIEWED_DEFINITION);
      if (reviewed != null
          && !currentDefinition(task).equals(JsonUtils.readValue(reviewed, String.class))) {
        throw TaskStateConflictException.of(
            "This asset changed after its review was requested. Review the new version in its"
                + " latest task, or reject this one so it can be submitted again.");
      }
    }
  }

  private static String currentDefinition(Task task) {
    final var about = task.getAbout();
    final var repository = Entity.getEntityRepository(about.getType());
    return RegistryDefinition.fingerprint(
        about.getType(),
        repository.get(null, about.getId(), repository.getFields("*"), Include.ALL, false));
  }

  private static boolean reviewsLatestEvent(Task task) {
    final var runs =
        (WorkflowInstanceRepository) Entity.getEntityTimeSeriesRepository(Entity.WORKFLOW_INSTANCE);
    final WorkflowInstance current = runs.getById(task.getWorkflowInstanceId());
    final var about = task.getAbout();
    final Object version = variable(current, Workflow.TRIGGERING_VERSION_VARIABLE);
    final var tasks = (TaskRepository) Entity.getEntityRepository(Entity.TASK);
    return reviewsCurrentSubmission(about.getType(), about.getId(), version)
        && tasks
            .listNonTerminalTasksByEntityAndCategory(
                about.getFullyQualifiedName(), task.getCategory())
            .stream()
            .filter(
                other ->
                    other.getAbout() != null
                        && EntityUtil.entityReferenceMatch.test(about, other.getAbout()))
            .map(Task::getWorkflowInstanceId)
            .filter(Objects::nonNull)
            .filter(id -> !id.equals(task.getWorkflowInstanceId()))
            .map(runs::getById)
            .filter(Objects::nonNull)
            .filter(run -> task.getWorkflowDefinitionId().equals(run.getWorkflowDefinitionId()))
            .noneMatch(prior -> alreadyReviews(prior, current));
  }

  private static boolean alreadyReviews(WorkflowInstance prior, WorkflowInstance current) {
    final Object priorVersion = variable(prior, Workflow.TRIGGERING_VERSION_VARIABLE);
    final Object currentVersion = variable(current, Workflow.TRIGGERING_VERSION_VARIABLE);
    boolean covered = false;
    if (priorVersion instanceof Number previous && currentVersion instanceof Number incoming) {
      final int order = Double.compare(previous.doubleValue(), incoming.doubleValue());
      final Object priorTime = variable(prior, EVENT_TIME);
      final Object currentTime = variable(current, EVENT_TIME);
      // Same-author edits may consolidate into one version. Each edit keeps its own event time.
      covered =
          order > 0
              || (order == 0
                  && priorTime instanceof Number time
                  && (!(currentTime instanceof Number timestamp)
                      || time.longValue() >= timestamp.longValue()));
    }
    return covered;
  }

  private static Object variable(WorkflowInstance run, String name) {
    return run == null || run.getVariables() == null ? null : run.getVariables().get(global(name));
  }

  private static String global(String variable) {
    return WorkflowVariableHandler.getNamespacedVariableName(Workflow.GLOBAL_NAMESPACE, variable);
  }

  public static void validateSubmission(
      String entityType, EntityInterface<?> asset, StageOwnership ownership) {
    if (nullOrEmpty(asset.getReviewers())) {
      throw new BadRequestException(
          "Assign at least one reviewer before submitting this asset for review");
    }
    ownership.requireAvailableStage(entityType, asset, NAME);
  }

  public static void requireReviewRoute(
      String type, EntityInterface<?> proposed, Set<String> fields) {
    boolean routed =
        EntityStatusWorkflows.activeStageWorkflow(NAME)
            .filter(workflow -> acceptsUpdate(workflow, type, proposed, fields))
            .isPresent();
    if (!routed) {
      throw new ClientErrorException(
          "Enable "
              + NAME
              + " in Default approval mode with an approval task and an Updated trigger that includes this asset before submitting it for review.",
          Status.CONFLICT);
    }
  }

  static boolean acceptsUpdate(
      WorkflowDefinition workflow, String type, EntityInterface<?> proposed, Set<String> fields) {
    return !GovernanceApprovalRegistry.holdsChanges(workflow)
        && EntityStatusWorkflows.appliesTo(workflow, type, proposed)
        && workflow.getTrigger() instanceof EventBasedEntityTriggerDefinition trigger
        && trigger.getConfig().getEvents().contains(Event.UPDATED)
        && acceptsAuthor(proposed, trigger)
        && workflow.getNodes().stream()
            .anyMatch(node -> "userApprovalTask".equals(node.getSubType()))
        && (fields.isEmpty()
            || fields.stream()
                .anyMatch(
                    field ->
                        WorkflowTriggerFilters.fieldTriggers(
                            type,
                            field,
                            trigger.getConfig().getInclude(),
                            trigger.getConfig().getExclude())));
  }

  private static boolean acceptsAuthor(
      EntityInterface<?> proposed, EventBasedEntityTriggerDefinition trigger) {
    String user = proposed.getUpdatedBy();
    String impersonator = proposed.getImpersonatedBy();
    return !WorkflowEventConsumer.isWorkflowAutomation(user, impersonator)
        && (!WorkflowEventConsumer.isBotChange(user, impersonator)
            || trigger.getConfig().getTriggeringBots().contains(user));
  }

  /** Requesting review starts this workflow; all its subsequent stage moves belong to the workflow. */
  public static String permittedStageOwner(String entityType, EntityInterface<?> proposed) {
    return ASSET_TYPES.contains(entityType)
            && proposed.getEntityStatus() == EntityStatus.IN_REVIEW
            && !nullOrEmpty(proposed.getReviewers())
        ? NAME
        : null;
  }
}
