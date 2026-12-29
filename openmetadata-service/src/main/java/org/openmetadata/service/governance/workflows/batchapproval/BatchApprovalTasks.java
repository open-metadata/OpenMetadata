package org.openmetadata.service.governance.workflows.batchapproval;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.service.governance.workflows.WorkflowEventConsumer.GOVERNANCE_BOT;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.type.TaskCategory;
import org.openmetadata.schema.type.TaskEntityStatus;
import org.openmetadata.schema.type.TaskEntityType;
import org.openmetadata.schema.type.TaskPriority;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.TaskRepository;

/**
 * The one batch approval task of an approval node in one run. Every batch of the run that reaches
 * the node adds its entities to it; the first batch creates it, and each adds the users who may
 * decide its entities to its assignees. Assignees are relationship rows, so batches arriving
 * together each add theirs without overwriting the others'.
 */
@Slf4j
final class BatchApprovalTasks {
  private BatchApprovalTasks() {}

  /** What a batch approval task carries besides its items. */
  record Payload(
      EntityReference workflowDefinition,
      String runId,
      String node,
      String nodeDisplayName,
      String mainWorkflow,
      int approvalThreshold,
      int rejectionThreshold) {

    static Payload of(Task task) {
      return JsonUtils.convertValue(task.getPayload(), Payload.class);
    }

    ItemVotes.Thresholds thresholds() {
      return new ItemVotes.Thresholds(approvalThreshold, rejectionThreshold);
    }
  }

  static Task open(Payload payload, List<String> approvers) {
    UUID taskId = BatchApprovalIds.taskId(payload.runId(), payload.node());
    TaskRepository repository = taskRepository();
    if (existing(taskId) == null) {
      createQuietly(repository, newTask(taskId, payload));
    }
    Task task = repository.get(null, taskId, repository.getFields("assignees"));
    requireOpen(task);
    addAssignees(repository, task, approvers);
    return task;
  }

  /**
   * Refuses to add a batch to a task that was closed while the run was still adding batches: nobody
   * can decide its items any more, so the batch would wait for ever.
   */
  static void requireOpen(Task task) {
    if (task == null || task.getStatus() != TaskEntityStatus.Open) {
      throw new IllegalStateException(
          "The batch approval task of this run is %s, so it takes no more entities"
              .formatted(task == null ? "deleted" : task.getStatus().value()));
    }
  }

  private static Task existing(UUID taskId) {
    return Entity.getEntityOrNull(Entity.TASK, taskId, "", Include.ALL);
  }

  private static Task newTask(UUID taskId, Payload payload) {
    long now = System.currentTimeMillis();
    String node = payload.nodeDisplayName() != null ? payload.nodeDisplayName() : payload.node();
    return new Task()
        .withId(taskId)
        .withType(TaskEntityType.BatchApproval)
        .withCategory(TaskCategory.Approval)
        .withStatus(TaskEntityStatus.Open)
        .withPriority(TaskPriority.Medium)
        .withDisplayName(
            "Batch approval · %s · %s".formatted(workflowLabel(payload.workflowDefinition()), node))
        .withAbout(payload.workflowDefinition())
        .withAssignees(new ArrayList<>())
        .withWorkflowInstanceId(UUID.fromString(payload.runId()))
        .withWorkflowDefinitionId(payload.workflowDefinition().getId())
        .withDescription(
            "Decide the entities the run of %s brought to %s"
                .formatted(payload.workflowDefinition().getName(), node))
        .withPayload(payload)
        .withCreatedAt(now)
        .withUpdatedAt(now)
        .withUpdatedBy(GOVERNANCE_BOT);
  }

  private static String workflowLabel(EntityReference workflow) {
    return workflow.getDisplayName() != null ? workflow.getDisplayName() : workflow.getName();
  }

  // Two batches can reach the node at once; the one that loses the insert uses the other's task.
  private static void createQuietly(TaskRepository repository, Task task) {
    try {
      repository.create(null, task);
    } catch (RuntimeException e) {
      if (existing(task.getId()) == null) {
        throw e;
      }
      LOG.debug("Batch approval task {} was created by another batch", task.getId());
    }
  }

  private static void addAssignees(TaskRepository repository, Task task, List<String> users) {
    Set<String> present = new LinkedHashSet<>();
    listOrEmpty(task.getAssignees()).forEach(assignee -> present.add(assignee.getName()));
    boolean added = false;
    for (String user : users) {
      if (present.add(user)) {
        EntityReference assignee =
            Entity.getEntityReferenceByName(Entity.USER, user, Include.NON_DELETED);
        repository.addRelationship(
            assignee.getId(), task.getId(), Entity.USER, Entity.TASK, Relationship.ASSIGNED_TO);
        added = true;
      }
    }
    if (added) {
      Entity.getSearchRepository()
          .updateEntityIndex(repository.get(null, task.getId(), repository.getFields("*")));
    }
  }

  static WorkflowDefinition workflowDefinition(String name) {
    return Entity.getEntityByName(Entity.WORKFLOW_DEFINITION, name, "", Include.NON_DELETED);
  }

  /** The batch approval task with its assignees, which decide who may answer an item. */
  static Task find(UUID taskId) {
    Task task = Entity.getEntityOrNull(Entity.TASK, taskId, "assignees", Include.NON_DELETED);
    if (task == null || task.getType() != TaskEntityType.BatchApproval) {
      throw EntityNotFoundException.byMessage("No batch approval task %s".formatted(taskId));
    }
    return task;
  }

  static TaskRepository taskRepository() {
    return (TaskRepository) Entity.getEntityRepository(Entity.TASK);
  }
}
