package org.openmetadata.service.resources.tasks;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import jakarta.ws.rs.core.SecurityContext;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.type.TaskEntityStatus;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.workflows.AIAssetApprovalWorkflow;
import org.openmetadata.service.governance.workflows.WorkflowHandler;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.TaskRepository;
import org.openmetadata.service.security.AuthorizationException;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.DefaultAuthorizer;
import org.openmetadata.service.security.ViewPermissionFilter;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.ResourceContext;
import org.openmetadata.service.security.policyevaluator.ResourceContextInterface;
import org.openmetadata.service.security.policyevaluator.RowDecisionGate;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

/**
 * A task discloses the entity it is about, so reading it also needs ViewBasic on that entity
 * (ADR:2026-11-03-read-handlers-authorize-like-the-entity-reads-they-mirror). Reads by id check
 * their one task; a listing checks its page in one batch. A reviewer assigned an active registry
 * approval can also read its restricted task context
 * (ADR:2026-12-10-assigned-registry-reviewers-can-read-their-active-task).
 */
public final class TaskAboutVisibility {
  private static final List<MetadataOperation> VIEW_BASIC = List.of(MetadataOperation.VIEW_BASIC);

  interface VisibilityAccess {
    TaskRepository taskRepository();

    SubjectContext subjectContext(SecurityContext context);

    boolean isActiveRegistryReview(UUID taskId, UUID runId, UUID assetId);

    Map<UUID, List<EntityReference>> aboutEntities(List<Task> tasks);

    ResourceContextInterface aboutContext(EntityReference about);

    boolean rowMayDiffer(SubjectContext subject, String resourceType);
  }

  private static final VisibilityAccess PRODUCTION_ACCESS =
      new VisibilityAccess() {
        @Override
        public TaskRepository taskRepository() {
          return (TaskRepository) Entity.getEntityRepository(Entity.TASK);
        }

        @Override
        public SubjectContext subjectContext(SecurityContext context) {
          return DefaultAuthorizer.getSubjectContext(context);
        }

        @Override
        public boolean isActiveRegistryReview(UUID taskId, UUID runId, UUID assetId) {
          return WorkflowHandler.getInstance().isActiveRegistryReview(taskId, runId, assetId);
        }

        @Override
        public Map<UUID, List<EntityReference>> aboutEntities(List<Task> tasks) {
          return loadAboutEntities(tasks);
        }

        @Override
        public ResourceContextInterface aboutContext(EntityReference about) {
          return new ResourceContext<>(about.getType(), about.getId(), null, Include.ALL);
        }

        @Override
        public boolean rowMayDiffer(SubjectContext subject, String resourceType) {
          return RowDecisionGate.mayDiffer(subject, resourceType, VIEW_BASIC);
        }
      };

  private final Authorizer authorizer;
  private final ViewPermissionFilter viewPermissionFilter;
  private final VisibilityAccess access;

  public TaskAboutVisibility(Authorizer authorizer) {
    this(authorizer, PRODUCTION_ACCESS);
  }

  TaskAboutVisibility(Authorizer authorizer, VisibilityAccess access) {
    this.authorizer = authorizer;
    this.viewPermissionFilter = new ViewPermissionFilter(authorizer);
    this.access = access;
  }

  /**
   * The page without the tasks about an entity the caller may not view. It is not refilled, so it
   * can come back short; a task about no entity keeps the decision made on the task itself.
   */
  public ResultList<Task> retainViewable(SecurityContext securityContext, ResultList<Task> page) {
    List<Task> tasks = listOrEmpty(page.getData());
    Map<UUID, List<EntityReference>> aboutByTask = access.aboutEntities(tasks);
    Set<UUID> hidden = hiddenEntities(securityContext, aboutByTask.values());
    if (!hidden.isEmpty()) {
      List<Task> visible = new ArrayList<>();
      for (Task task : tasks) {
        List<EntityReference> about = aboutByTask.get(task.getId());
        if (!isAboutAnyOf(about, hidden)) {
          visible.add(task);
        } else if (about.size() == 1
            && mayReadAssignedReview(securityContext, task, about.getFirst())) {
          visible.add(reviewSummary(task));
        }
      }
      page.setData(visible);
    }
    return page;
  }

  public Task readableTask(SecurityContext context, Task task, EntityReference about) {
    Task readable = task;
    if (about != null && about.getType() != null && about.getId() != null) {
      try {
        authorizer.authorize(
            context,
            new OperationContext(about.getType(), MetadataOperation.VIEW_BASIC),
            access.aboutContext(about));
      } catch (AuthorizationException refused) {
        if (!mayReadAssignedReview(context, task, about)) {
          throw refused;
        }
        readable = reviewSummary(task);
      }
    }
    return readable;
  }

  private boolean mayReadAssignedReview(SecurityContext context, Task task, EntityReference about) {
    boolean permitted = false;
    if (task.getStatus() == TaskEntityStatus.Open
        && !Boolean.TRUE.equals(task.getDeleted())
        && task.getWorkflowInstanceId() != null
        && AIAssetApprovalWorkflow.ASSET_TYPES.contains(about.getType())) {
      final TaskRepository repository = access.taskRepository();
      final Task current =
          repository.get(
              null,
              task.getId(),
              repository.getFields("about,assignees,createdBy,reviewers,domains,payload"),
              Include.NON_DELETED,
              false);
      final var subject = access.subjectContext(context);
      if (!subject.isBot()
          && subject.isOwner(current.getAssignees())
          && current.getAbout() != null
          && about.getId().equals(current.getAbout().getId())
          && access.isActiveRegistryReview(
              task.getId(), task.getWorkflowInstanceId(), about.getId())) {
        try {
          repository.checkPolicyForResolveTask(
              authorizer, current, false, context, TaskRepository.TaskResolutionInput.NONE);
          permitted = true;
        } catch (AuthorizationException denied) {
          permitted = false;
        }
      }
    }
    return permitted;
  }

  /** Approval payloads and task history can carry asset field values. Project only task context. */
  static Task reviewSummary(Task task) {
    final EntityReference ref = task.getAbout();
    final EntityReference about =
        ref == null
            ? null
            : new EntityReference()
                .withId(ref.getId())
                .withType(ref.getType())
                .withName(ref.getName())
                .withDisplayName(ref.getDisplayName())
                .withFullyQualifiedName(ref.getFullyQualifiedName());
    return new Task()
        .withId(task.getId())
        .withName(task.getName())
        .withTaskId(task.getTaskId())
        .withDisplayName(task.getDisplayName())
        .withFullyQualifiedName(task.getFullyQualifiedName())
        .withAbout(about)
        .withType(task.getType())
        .withCategory(task.getCategory())
        .withStatus(task.getStatus())
        .withAssignees(task.getAssignees())
        .withCreatedBy(task.getCreatedBy())
        .withComments(task.getComments())
        .withCreatedAt(task.getCreatedAt())
        .withUpdatedAt(task.getUpdatedAt())
        .withUpdatedBy(task.getUpdatedBy())
        .withVersion(task.getVersion())
        .withAvailableTransitions(task.getAvailableTransitions())
        .withWorkflowDefinitionId(task.getWorkflowDefinitionId())
        .withWorkflowInstanceId(task.getWorkflowInstanceId())
        .withWorkflowStageId(task.getWorkflowStageId())
        .withWorkflowStageDisplayName(task.getWorkflowStageDisplayName())
        .withTaskFormSchemaId(task.getTaskFormSchemaId())
        .withTaskFormSchemaVersion(task.getTaskFormSchemaVersion());
  }

  /** The entities each task is about, read for the whole page in one query. */
  private static Map<UUID, List<EntityReference>> loadAboutEntities(List<Task> tasks) {
    Map<UUID, List<EntityReference>> aboutByTask = new HashMap<>();
    if (!tasks.isEmpty()) {
      List<String> taskIds = tasks.stream().map(task -> task.getId().toString()).toList();
      for (CollectionDAO.EntityRelationshipObject about :
          Entity.getCollectionDAO()
              .relationshipDAO()
              .findFromBatch(taskIds, Entity.TASK, Relationship.MENTIONED_IN.ordinal())) {
        aboutByTask
            .computeIfAbsent(UUID.fromString(about.getToId()), taskId -> new ArrayList<>())
            .add(
                new EntityReference()
                    .withId(UUID.fromString(about.getFromId()))
                    .withType(about.getFromEntity()));
      }
    }
    return aboutByTask;
  }

  /**
   * The ids among {@code entities} the caller may not view. A type whose every entity the caller
   * may view, as for an admin, is not checked; a check that fails hides the entity.
   */
  private Set<UUID> hiddenEntities(
      SecurityContext securityContext, Collection<List<EntityReference>> entities) {
    SubjectContext subject = access.subjectContext(securityContext);
    Map<String, Boolean> typeMayDiffer = new HashMap<>();
    List<EntityReference> toCheck =
        entities.stream()
            .flatMap(List::stream)
            .filter(
                entity ->
                    typeMayDiffer.computeIfAbsent(
                        entity.getType(), type -> access.rowMayDiffer(subject, type)))
            .toList();
    Set<UUID> viewable =
        toCheck.isEmpty() ? Set.of() : viewPermissionFilter.viewableIds(securityContext, toCheck);
    return toCheck.stream()
        .map(EntityReference::getId)
        .filter(id -> !viewable.contains(id))
        .collect(Collectors.toSet());
  }

  private static boolean isAboutAnyOf(List<EntityReference> about, Set<UUID> entityIds) {
    return listOrEmpty(about).stream().anyMatch(entity -> entityIds.contains(entity.getId()));
  }
}
