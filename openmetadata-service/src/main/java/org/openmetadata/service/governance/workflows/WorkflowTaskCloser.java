package org.openmetadata.service.governance.workflows;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Predicate;
import lombok.extern.slf4j.Slf4j;
import org.flowable.engine.TaskService;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.type.TaskEntityStatus;
import org.openmetadata.service.jdbi3.TaskRepository;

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

  /** The OpenMetadata task ids of the user tasks open in {@code processInstanceIds}. */
  public List<UUID> findTaskIds(List<String> processInstanceIds) {
    return processInstanceIds.stream()
        .flatMap(processInstanceId -> findTaskIds(processInstanceId).stream())
        .distinct()
        .toList();
  }

  /** Cancels each of {@code taskIds} that is not already resolved. */
  public void closeTasks(List<UUID> taskIds, String closedBy, String comment) {
    taskIds.forEach(
        taskId ->
            closeOpenTask(
                taskId, closedBy, comment, status -> !TaskRepository.isTerminalStatus(status)));
  }

  /**
   * Cancels each of {@code taskIds} that is still undecided, leaving a decided one as it is: an
   * access request Granted, Approved or awaiting a manual revoke still holds access at its source,
   * and cancelling it would hide that access.
   */
  public void closeUndecidedTasks(List<UUID> taskIds, String closedBy, String comment) {
    taskIds.forEach(
        taskId ->
            closeOpenTask(taskId, closedBy, comment, TaskRepository.OPEN_TASK_STATUSES::contains));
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

  private void closeOpenTask(
      UUID taskId, String closedBy, String comment, Predicate<TaskEntityStatus> isClosable) {
    try {
      Task task = taskRepository.findCommittedTask(taskId);
      if (task != null && isClosable.test(task.getStatus())) {
        taskRepository.closeTask(task, closedBy, comment);
      }
    } catch (RuntimeException e) {
      // Best effort by contract: one task that cannot be closed must not block the others.
      LOG.warn("[WorkflowTerminate] Could not close task {}", taskId, e);
    }
  }
}
