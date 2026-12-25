package org.openmetadata.service.governance.workflows;

import static org.openmetadata.service.governance.workflows.WorkflowEventConsumer.GOVERNANCE_BOT;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.flowable.engine.TaskService;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.type.TaskCategory;
import org.openmetadata.schema.type.TaskEntityStatus;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.governance.approval.ChangeRequestService;
import org.openmetadata.service.jdbi3.TaskRepository;
import org.openmetadata.service.jdbi3.UnitOfWork;
import org.openmetadata.service.util.EntityUtil;

/**
 * Cancels the OpenMetadata tasks of the user tasks of a workflow process tree, through the same
 * {@link TaskRepository#closeIfStillOpen} used when a newer run supersedes an approval task.
 *
 * <p>Each open Flowable user task carries the id of its OpenMetadata task in the {@code
 * customTaskId} variable. The ids are read with {@link #findTaskIds} while the process still exists,
 * because deleting it removes those variables, and closed with {@link #closeTasks} only once the
 * process is gone, so a process left running keeps its tasks open. Both are best effort: a lookup or
 * a task that fails is logged and left as it is, so it never stops the caller.
 */
@Slf4j
public class WorkflowTaskCloser {
  static final String CUSTOM_TASK_ID_VARIABLE = "customTaskId";
  static final String FOLLOW_UP = "closeTaskOfEndedRun";

  /** What {@link #FOLLOW_UP} is written with. */
  record EndedRunTask(UUID taskId, String reason) {}

  private final TaskService taskService;
  private final TaskRepository taskRepository;
  private final WorkflowUnit workflowUnit;

  public WorkflowTaskCloser(TaskService taskService, TaskRepository taskRepository) {
    this(taskService, taskRepository, WorkflowUnit.OM);
  }

  WorkflowTaskCloser(
      TaskService taskService, TaskRepository taskRepository, WorkflowUnit workflowUnit) {
    this.taskService = taskService;
    this.taskRepository = taskRepository;
    this.workflowUnit = workflowUnit;
  }

  /**
   * The OpenMetadata task ids of the user tasks open in {@code processInstanceIds}, with the other
   * tasks their runs still have open: parallel branches of one process overwrite each other's
   * {@code customTaskId}, so only the run identifies the task of every branch.
   */
  public List<UUID> findTaskIds(List<String> processInstanceIds) {
    List<UUID> flowableTaskIds = linkedTaskIds(processInstanceIds).toList();
    return Stream.concat(
            flowableTaskIds.stream(), flowableTaskIds.stream().flatMap(this::otherOpenTaskIds))
        .distinct()
        .toList();
  }

  boolean hasSiblingApproval(UUID closedTaskId, UUID runId, List<String> processInstanceIds) {
    final Task closed = taskWithAbout(closedTaskId);
    return isAssetApprovalInRun(closed, runId)
        && linkedTaskIds(processInstanceIds)
            .filter(id -> !closedTaskId.equals(id))
            .map(this::taskWithAbout)
            .anyMatch(
                sibling ->
                    isAssetApprovalInRun(sibling, runId)
                        && EntityUtil.entityReferenceMatch.test(
                            closed.getAbout(), sibling.getAbout()));
  }

  private static boolean isAssetApprovalInRun(Task task, UUID runId) {
    return runId.equals(task.getWorkflowInstanceId())
        && task.getCategory() == TaskCategory.Approval
        && task.getAbout() != null;
  }

  private Stream<UUID> linkedTaskIds(List<String> processInstanceIds) {
    return processInstanceIds.stream()
        .flatMap(processId -> findTaskIds(processId).stream())
        .distinct();
  }

  private Task taskWithAbout(UUID taskId) {
    return taskRepository.get(null, taskId, taskRepository.getFields("about"));
  }

  private Stream<UUID> otherOpenTaskIds(UUID taskId) {
    Stream<UUID> others = Stream.empty();
    try {
      others = UnitOfWork.contained(() -> openTasksOfRun(taskId)).stream().map(Task::getId);
    } catch (RuntimeException e) {
      // Best effort by contract: the branch tasks Flowable reports are still held and closed.
      LOG.warn("[WorkflowTerminate] Could not look up the other open tasks of task {}", taskId, e);
    }
    return others;
  }

  private List<Task> openTasksOfRun(UUID taskId) {
    Task task = taskRepository.findCommittedTask(taskId);
    return task == null
        ? List.of()
        : taskRepository.listOtherOpenTasksOfRun(taskRepository.hydrateStoredTask(task));
  }

  /** Cancels each of {@code taskIds} that is not already resolved. */
  public void closeTasks(List<UUID> taskIds, String closedBy, String comment) {
    taskIds.forEach(
        taskId ->
            closeOpenTask(
                taskId, closedBy, comment, status -> !TaskRepository.isTerminalStatus(status)));
  }

  /**
   * Closes the task of a run a redeploy or a delete ended, once the open unit commits. One
   * follow-up per task, so a task that cannot be closed yet is tried again alone.
   */
  static void closeOnceCommitted(UUID taskId, String reason) {
    FollowUps.write(FOLLOW_UP, JsonUtils.pojoToJson(new EndedRunTask(taskId, reason)));
  }

  /** The change request the task reviewed goes back to its workflow, which a new run can review. */
  static void closeLater(String configuration) {
    EndedRunTask ended = JsonUtils.readValue(configuration, EndedRunTask.class);
    WorkflowHandler.getInstance()
        .workflowTaskCloser()
        .closeUndecidedTask(ended.taskId(), GOVERNANCE_BOT, ended.reason());
    ChangeRequestService.redeliverReviewEnded(ended.taskId());
  }

  /**
   * Cancels the task if it is still undecided, leaving a decided one as it is: an access request
   * Granted, Approved or awaiting a manual revoke still holds access at its source, and cancelling
   * it would hide that access.
   */
  void closeUndecidedTask(UUID taskId, String closedBy, String comment) {
    closeLocked(taskId, closedBy, comment, TaskRepository.OPEN_TASK_STATUSES::contains);
  }

  private List<UUID> findTaskIds(String processInstanceId) {
    List<UUID> taskIds = List.of();
    try {
      taskIds = UnitOfWork.contained(() -> customTaskIds(processInstanceId));
    } catch (RuntimeException e) {
      // Best effort by contract: any failure to look the tasks up must not block the caller.
      LOG.warn(
          "[WorkflowTerminate] Could not look up the open tasks of process instance {}",
          processInstanceId,
          e);
    }
    return taskIds;
  }

  private List<UUID> customTaskIds(String processInstanceId) {
    return taskService.createTaskQuery().processInstanceId(processInstanceId).list().stream()
        .map(userTask -> taskService.getVariable(userTask.getId(), CUSTOM_TASK_ID_VARIABLE))
        .filter(Objects::nonNull)
        .map(Object::toString)
        .map(UUID::fromString)
        .toList();
  }

  /**
   * Locks the task while it is re-read and closed, so a reviewer's decision recorded meanwhile is
   * kept, not overwritten
   * (ADR:2026-12-09-resolving-a-task-is-never-cancelled-by-its-own-entity-change). A task this
   * thread is still resolving is closed when that resolution ends, if it leaves the task undecided.
   */
  private void closeOpenTask(
      UUID taskId, String closedBy, String comment, Predicate<TaskEntityStatus> isClosable) {
    try {
      UnitOfWork.isolated(() -> closeLocked(taskId, closedBy, comment, isClosable));
    } catch (RuntimeException e) {
      // Best effort by contract: one task that cannot be closed must not block the others.
      LOG.warn("[WorkflowTerminate] Could not close task {}", taskId, e);
    }
  }

  private void closeLocked(
      UUID taskId, String closedBy, String comment, Predicate<TaskEntityStatus> isClosable) {
    workflowUnit
        .task(taskId, null)
        .locked(task -> closeUnlessDecided(task, closedBy, comment, isClosable));
  }

  private void closeUnlessDecided(
      Task task, String closedBy, String comment, Predicate<TaskEntityStatus> isClosable) {
    if (task != null) {
      if (task.getCategory() == TaskCategory.Approval) {
        taskRepository.closeIfStillOpen(task.getId(), closedBy, comment);
      } else if (isClosable.test(task.getStatus())) {
        // A terminated run closes access granted in it, which waits on no one else; a redeploy
        // keeps it, because the access is still live at the source.
        taskRepository.closeTask(task, closedBy, comment);
      }
    }
  }
}
