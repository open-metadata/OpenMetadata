package org.openmetadata.service.governance.workflows.task;

import static org.openmetadata.service.governance.workflows.Workflow.CHANGE_REQUEST_ID_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.GLOBAL_NAMESPACE;
import static org.openmetadata.service.governance.workflows.Workflow.RELATED_ENTITY_ID_VARIABLE;
import static org.openmetadata.service.governance.workflows.WorkflowVariableHandler.getNamespacedVariableName;

import java.util.List;
import java.util.UUID;
import org.flowable.task.api.Task;
import org.flowable.task.api.TaskQuery;
import org.jdbi.v3.core.JdbiException;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.workflows.WorkflowHandler;
import org.openmetadata.service.governance.workflows.engine.ProcessEngineAccess;
import org.openmetadata.service.jdbi3.TaskRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Finds the Flowable runtime tasks that belong to an OpenMetadata task. */
public class FlowableTaskLookup {
  // Logs under WorkflowHandler's category, so log routing and DEBUG toggles set for it still apply.
  private static final Logger LOG = LoggerFactory.getLogger(WorkflowHandler.class);

  private final ProcessEngineAccess engine;

  public FlowableTaskLookup(ProcessEngineAccess engine) {
    this.engine = engine;
  }

  /**
   * The Flowable tasks of an OpenMetadata task, matched by its customTaskId process variable.
   * ACT_RU_VARIABLE has no index on NAME_ or TEXT_, so that match alone scans the whole table on
   * every lookup. The OpenMetadata task's run is the business key of the process holding its
   * Flowable task, and narrowing by it uses ACT_IDX_EXEC_BUSKEY. A task without a recorded run,
   * one whose process carries no business key, or one whose run cannot be read is found by the
   * variable match alone.
   */
  public List<Task> findFlowableTasks(UUID customTaskId) {
    UUID workflowInstanceId = findRunOfTask(customTaskId);
    List<Task> tasks = List.of();
    if (workflowInstanceId != null) {
      tasks =
          customTaskIdQuery(customTaskId)
              .processInstanceBusinessKey(workflowInstanceId.toString())
              .list();
    }
    if (tasks.isEmpty()) {
      tasks = customTaskIdQuery(customTaskId).list();
    }
    return tasks;
  }

  // The run only narrows the lookup, so a run that cannot be read (no task store, or a failed
  // read) costs the index, never the lookup.
  private static UUID findRunOfTask(UUID customTaskId) {
    UUID workflowInstanceId = null;
    if (Entity.hasEntityRepository(Entity.TASK)) {
      try {
        workflowInstanceId =
            ((TaskRepository) Entity.getEntityRepository(Entity.TASK))
                .findWorkflowInstanceId(customTaskId);
      } catch (JdbiException e) {
        LOG.debug(
            "Run of task {} unreadable; lookup not narrowed: {}", customTaskId, e.getMessage());
      }
    }
    return workflowInstanceId;
  }

  private TaskQuery customTaskIdQuery(UUID customTaskId) {
    return engine
        .current()
        .getTaskService()
        .createTaskQuery()
        .processVariableValueEquals("customTaskId", customTaskId.toString());
  }

  /** Whether a live run of {@code workflowKey} holds this task as the review of {@code assetId}. */
  public boolean isActiveReviewOf(String workflowKey, UUID taskId, UUID runId, UUID assetId) {
    return customTaskIdQuery(taskId)
            .active()
            .processDefinitionKey(workflowKey)
            .processInstanceBusinessKey(runId.toString())
            .processVariableValueEquals(
                getNamespacedVariableName(GLOBAL_NAMESPACE, RELATED_ENTITY_ID_VARIABLE),
                assetId.toString())
            .processVariableNotExists(
                getNamespacedVariableName(GLOBAL_NAMESPACE, CHANGE_REQUEST_ID_VARIABLE))
            .count()
        > 0;
  }

  public Task getTaskFromCustomTaskId(UUID customTaskId) {
    List<Task> tasks = findFlowableTasks(customTaskId);

    if (tasks.isEmpty()) {
      return null;
    }

    if (tasks.size() == 1) {
      return tasks.get(0);
    }

    // Multiple tasks found with same customTaskId - this shouldn't happen but provide fallback
    LOG.warn(
        "[WorkflowTask] Found {} tasks with customTaskId '{}'. This indicates duplicate workflow instances. Returning most recent active task.",
        tasks.size(),
        customTaskId);

    // Sort by create time descending and return the most recent active task
    return tasks.stream()
        .filter(task -> !task.isSuspended())
        .sorted(
            (t1, t2) -> {
              // Sort by creation time in descending order (most recent first)
              if (t2.getCreateTime() != null && t1.getCreateTime() != null) {
                return t2.getCreateTime().compareTo(t1.getCreateTime());
              }
              return 0;
            })
        .findFirst()
        .orElse(tasks.get(0)); // Fallback to first task if all are suspended
  }
}
