package org.openmetadata.service.governance.workflows;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.flowable.engine.TaskService;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.type.TaskCategory;
import org.openmetadata.service.jdbi3.TaskRepository;
import org.openmetadata.service.tasks.TaskResolutionScope;

/**
 * Cancels the OpenMetadata tasks of the user tasks of a workflow process tree, through the same
 * {@link TaskRepository#closeTask} used when a newer run supersedes an approval task.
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

  private final TaskService taskService;
  private final TaskRepository taskRepository;

  public WorkflowTaskCloser(TaskService taskService, TaskRepository taskRepository) {
    this.taskService = taskService;
    this.taskRepository = taskRepository;
  }

  /**
   * The OpenMetadata task ids of the user tasks open in {@code processInstanceIds}, with the other
   * tasks their runs still have open: parallel branches of one process overwrite each other's
   * {@code customTaskId}, so only the run identifies the task of every branch.
   */
  public List<UUID> findTaskIds(List<String> processInstanceIds) {
    List<UUID> flowableTaskIds =
        processInstanceIds.stream()
            .flatMap(processInstanceId -> findTaskIds(processInstanceId).stream())
            .distinct()
            .toList();
    return Stream.concat(
            flowableTaskIds.stream(), flowableTaskIds.stream().flatMap(this::otherOpenTaskIds))
        .distinct()
        .toList();
  }

  private Stream<UUID> otherOpenTaskIds(UUID taskId) {
    Stream<UUID> others = Stream.empty();
    try {
      Task task = taskRepository.findCommittedTask(taskId);
      others =
          task == null
              ? Stream.empty()
              : taskRepository
                  .listOtherOpenTasksOfRun(taskRepository.hydrateStoredTask(task))
                  .stream()
                  .map(Task::getId);
    } catch (RuntimeException e) {
      // Best effort by contract: the branch tasks Flowable reports are still held and closed.
      LOG.warn("[WorkflowTerminate] Could not look up the other open tasks of task {}", taskId, e);
    }
    return others;
  }

  /** Cancels each of {@code taskIds} that is not already resolved. */
  public void closeTasks(List<UUID> taskIds, String closedBy, String comment) {
    taskIds.forEach(taskId -> closeOpenTask(taskId, closedBy, comment));
  }

  private List<UUID> findTaskIds(String processInstanceId) {
    List<UUID> taskIds = List.of();
    try {
      taskIds =
          taskService.createTaskQuery().processInstanceId(processInstanceId).list().stream()
              .map(userTask -> taskService.getVariable(userTask.getId(), CUSTOM_TASK_ID_VARIABLE))
              .filter(Objects::nonNull)
              .map(Object::toString)
              .map(UUID::fromString)
              .toList();
    } catch (RuntimeException e) {
      // Best effort by contract: any failure to look the tasks up must not block the caller.
      LOG.warn(
          "[WorkflowTerminate] Could not look up the open tasks of process instance {}",
          processInstanceId,
          e);
    }
    return taskIds;
  }

  /**
   * Holds the task against resolutions while it is re-read and closed, so a reviewer's decision
   * recorded meanwhile is kept, not overwritten
   * (ADR:2026-12-09-resolving-a-task-is-never-cancelled-by-its-own-entity-change). A task this
   * server is still resolving is closed when that resolution ends, if it leaves the task undecided.
   */
  private void closeOpenTask(UUID taskId, String closedBy, String comment) {
    try {
      Runnable close = () -> closeUnlessDecided(taskId, closedBy, comment);
      if (!TaskResolutionScope.holdOrDefer(taskId, close)) {
        LOG.warn("[WorkflowTerminate] Task {} is held by another server and stays open", taskId);
      }
    } catch (RuntimeException e) {
      // Best effort by contract: one task that cannot be closed must not block the others.
      LOG.warn("[WorkflowTerminate] Could not close task {}", taskId, e);
    }
  }

  private void closeUnlessDecided(UUID taskId, String closedBy, String comment) {
    Task task = taskRepository.findCommittedTask(taskId);
    if (task != null && isUndecided(task)) {
      taskRepository.closeTask(task, closedBy, comment);
    }
  }

  /**
   * Approved is not terminal for an access request, which still has to be fulfilled, but it is the
   * reviewer's decision on an approval task, so that one is undecided only while it is open.
   */
  private static boolean isUndecided(Task task) {
    return task.getCategory() == TaskCategory.Approval
        ? TaskRepository.OPEN_TASK_STATUSES.contains(task.getStatus())
        : !TaskRepository.isTerminalStatus(task.getStatus());
  }
}
