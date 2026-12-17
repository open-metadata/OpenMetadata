package org.openmetadata.service.governance.workflows;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Stream;
import org.flowable.engine.TaskService;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.type.TaskCategory;
import org.openmetadata.service.jdbi3.TaskRepository;
import org.openmetadata.service.jdbi3.WorkflowTransaction;

/**
 * Cancels the OpenMetadata tasks of the user tasks of a workflow process tree, through the same
 * {@link TaskRepository#closeTask} used when a newer run supersedes an approval task.
 *
 * <p>Each open Flowable user task carries the id of its OpenMetadata task in the {@code
 * customTaskId} variable. The ids are read with {@link #findTaskIds} while the process still exists,
 * because deleting it removes those variables, and closed with {@link #closeTasks} only once the
 * process is gone, so a process left running keeps its tasks open. Both run in the caller's
 * workflow transaction, so a failure fails the caller and leaves the process and its tasks as they
 * were (ADR:2026-12-16-workflow-commands-commit-in-the-om-transaction).
 */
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
    Task task = taskRepository.findCommittedTask(taskId);
    return task == null
        ? Stream.empty()
        : taskRepository.listOtherOpenTasksOfRun(taskRepository.hydrateStoredTask(task)).stream()
            .map(Task::getId);
  }

  /**
   * Cancels each of {@code taskIds} that is not already decided. The caller holds them since it
   * listed them ({@link TaskRepository#lockAllForWorkflow}), so a reviewer's decision recorded before
   * is kept, not overwritten (ADR:2026-12-09-resolving-a-task-is-never-cancelled-by-its-own-entity-change).
   */
  public void closeTasks(List<UUID> taskIds, String closedBy, String comment) {
    WorkflowTransaction.run(
        () -> {
          taskIds.forEach(taskId -> closeUnlessDecided(taskId, closedBy, comment));
          return null;
        });
  }

  private List<UUID> findTaskIds(String processInstanceId) {
    return taskService.createTaskQuery().processInstanceId(processInstanceId).list().stream()
        .map(userTask -> taskService.getVariable(userTask.getId(), CUSTOM_TASK_ID_VARIABLE))
        .filter(Objects::nonNull)
        .map(Object::toString)
        .map(UUID::fromString)
        .toList();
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
