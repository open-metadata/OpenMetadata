/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.openmetadata.service.governance.workflows;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.service.governance.workflows.Workflow.GLOBAL_NAMESPACE;
import static org.openmetadata.service.governance.workflows.Workflow.RELATED_ENTITY_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.UPDATED_BY_VARIABLE;
import static org.openmetadata.service.governance.workflows.WorkflowVariableHandler.getNamespacedVariableName;
import static org.openmetadata.service.governance.workflows.elements.TriggerFactory.getTriggerWorkflowId;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import lombok.extern.slf4j.Slf4j;
import org.flowable.common.engine.impl.cfg.TransactionContext;
import org.flowable.common.engine.impl.cfg.TransactionListener;
import org.flowable.common.engine.impl.cfg.TransactionState;
import org.flowable.common.engine.impl.context.Context;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.TaskStateConflictException;
import org.openmetadata.service.governance.workflows.WorkflowInstanceTerminator.TaskCloseRequest;
import org.openmetadata.service.jdbi3.TaskRepository;
import org.openmetadata.service.jdbi3.TaskWriteHooks;
import org.openmetadata.service.jdbi3.WorkflowInstanceRepository;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.PostCommitActionQueue;

/** The task writes that reach governance workflows; {@link WorkflowHandler} registers it. */
@Slf4j
final class WorkflowTaskHooks implements TaskWriteHooks {
  static final WorkflowTaskHooks INSTANCE = new WorkflowTaskHooks();

  private WorkflowTaskHooks() {}

  @Override
  public void prepare(Task task, boolean update) {
    StatusUpdateTasks.prepare(task, update);
  }

  @Override
  public void prepareBound(Task task, boolean update) {
    OntologyApprovalWorkflow.prepare(task, update);
  }

  @Override
  public void beforeStore(Task task, boolean update) {
    if (!update && OntologyApprovalWorkflow.isReview(task)) {
      OntologyApprovalWorkflow.lockTarget(task);
    }
  }

  @Override
  public void afterStore(Task task) {
    OntologyApprovalWorkflow.start(task);
  }

  @Override
  public void beforeUpdate(Task original, Task updated) {
    OntologyApprovalWorkflow.requireUnchangedTarget(original, updated);
    OntologyApprovalWorkflow.cancel(updated);
  }

  @Override
  public void requireDeletable(Task task) {
    OntologyApprovalWorkflow.requireDeletable(task);
  }

  @Override
  public void startRun(Task task, String workflowFqn, Map<String, Object> variables) {
    Map<String, Object> start = new LinkedHashMap<>(variables);
    start.putAll(OntologyApprovalWorkflow.startVariables(task));
    if (task.getAbout() != null && !nullOrEmpty(task.getAbout().getFullyQualifiedName())) {
      start.put(
          getNamespacedVariableName(GLOBAL_NAMESPACE, RELATED_ENTITY_VARIABLE),
          EntityUtil.buildEntityLink(
              task.getAbout().getType(), task.getAbout().getFullyQualifiedName()));
    }
    start.put(
        getNamespacedVariableName(GLOBAL_NAMESPACE, UPDATED_BY_VARIABLE), task.getUpdatedBy());
    WorkflowHandler.getInstance()
        .triggerByKey(getTriggerWorkflowId(workflowFqn), task.getId().toString(), start);
  }

  /**
   * Locks and re-reads the task, so an outcome recorded since it was looked up is never
   * overwritten; see {@link WorkflowUnit.TaskUnit#ifUndecided} for a close asked during the task's
   * own resolution.
   */
  @Override
  public boolean closeIfStillOpen(UUID taskId, String user, String comment, boolean endRun) {
    return WorkflowUnit.forTask(taskId)
        .ifUndecided(
            current -> {
              Task closed = tasks().closeTask(current, user, comment);
              if (endRun && closed.getWorkflowInstanceId() != null) {
                PostCommitActionQueue.runOrDefer(() -> endRunAfterCommand(closed, user));
              }
            });
  }

  /**
   * Per ADR:2026-11-17-closing-a-workflow-task-ends-only-the-process-holding-it. Only an undecided
   * task is closed: Approved, Granted and ManualRevoke are not terminal, but a close would erase the
   * decision they carry.
   */
  @Override
  public Task closeAndCancelRun(Task task, String user, String comment) {
    AtomicReference<Task> closed = new AtomicReference<>();
    boolean undecided =
        WorkflowUnit.forTask(task.getId())
            .ifUndecided(ignored -> closed.set(closeAndEndRun(task, user, comment)));
    if (!undecided) {
      Task committed = tasks().findCommittedTask(task.getId());
      throw TaskStateConflictException.of(
          "Task '%s' is already in status '%s'"
              .formatted(task.getId(), committed == null ? null : committed.getStatus()));
    }
    return closed.get();
  }

  @Override
  public boolean inMigration() {
    return WorkflowHandler.isMigrationContext();
  }

  private Task closeAndEndRun(Task task, String user, String comment) {
    Task closed = tasks().closeTask(task, user, comment);
    if (closed.getWorkflowInstanceId() != null) {
      endRun(closed, user);
    }
    return closed;
  }

  /** The catalog cancellation has committed even if the surrounding Flowable command rolls back. */
  private void endRunAfterCommand(Task closed, String user) {
    TransactionContext transaction = Context.getTransactionContext();
    if (transaction == null) {
      endRun(closed, user);
    } else {
      TransactionListener endWaitingProcess = ignored -> endRun(closed, user);
      transaction.addTransactionListener(TransactionState.COMMITTED, endWaitingProcess);
      transaction.addTransactionListener(TransactionState.ROLLED_BACK, endWaitingProcess);
    }
  }

  /**
   * Best effort: the task is already closed, so a failure leaves its process running and is logged
   * rather than failing the close.
   */
  private void endRun(Task closed, String user) {
    try {
      boolean endedRun =
          WorkflowInstanceTerminator.forCurrentEngine(
                  (WorkflowInstanceRepository)
                      Entity.getEntityTimeSeriesRepository(Entity.WORKFLOW_INSTANCE))
              .endClosedTaskProcess(
                  new TaskCloseRequest(closed.getId(), closed.getWorkflowInstanceId(), user));
      if (endedRun) {
        closeOtherOpenTasksOfRun(closed, user);
      }
    } catch (RuntimeException e) {
      LOG.warn(
          "Closed task {} but could not end its workflow process: {}",
          closed.getId(),
          e.getMessage(),
          e);
    }
  }

  /**
   * Closes the tasks the ended run still had open about the same entity, such as an approval in a
   * parallel branch. Each is closed only while still undecided, so a reviewer's decision stands.
   */
  private void closeOtherOpenTasksOfRun(Task closed, String user) {
    String comment = "Task %s was closed by %s".formatted(closed.getId(), user);
    tasks()
        .listOtherOpenTasksOfRun(closed)
        .forEach(task -> closeIfStillOpen(task.getId(), user, comment, false));
  }

  private static TaskRepository tasks() {
    return (TaskRepository) Entity.getEntityRepository(Entity.TASK);
  }
}
