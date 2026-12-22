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

import static org.openmetadata.service.governance.workflows.WorkflowEventConsumer.GOVERNANCE_BOT;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import org.flowable.engine.ManagementService;
import org.flowable.engine.RuntimeService;
import org.flowable.engine.runtime.ProcessInstance;
import org.openmetadata.schema.governance.workflows.WorkflowInstance;
import org.openmetadata.schema.governance.workflows.WorkflowInstance.WorkflowStatus;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.TaskRepository;
import org.openmetadata.service.jdbi3.WorkflowInstanceRepository;
import org.openmetadata.service.jdbi3.WorkflowInstanceStateRepository;

/**
 * The one place a run is ended by deleting its processes, for an administrator's termination, a
 * user's close of the task it waits on, and a newer run or a lifecycle move that supersedes it.
 *
 * <p>The run's open tasks are locked, each after the entity it is about, and listed again once
 * held, so a reviewer resolving one finishes first and its decision stands. Then, in one unit, the
 * end is recorded, the processes are deleted, and the tasks still open are closed. A failed delete
 * fails the unit, so nothing is recorded and no task is closed. The tasks are listed before the
 * delete because the delete removes what links them to the processes.
 *
 * <p>A run ended because of a write elsewhere is ended by a follow-up written in that write's
 * transaction ({@link FollowUps#endRun}), so the end is never lost after the write commits and
 * never happens after it rolls back.
 */
public final class RunEnding {
  static final String FOLLOW_UP = "endRun";

  private final RuntimeService runtimeService;
  private final ManagementService managementService;
  private final WorkflowTaskCloser taskCloser;
  private final Records records;
  private final WorkflowUnit workflowUnit;

  /**
   * One run to end. {@code processIds} are deleted with every call-activity child; {@code
   * endsTheRun} is false when they are one entity's process inside a periodic batch, whose status
   * is the trigger's to record. {@code closedTask} is the task whose close ends the run, which is
   * not closed again; null otherwise.
   */
  public record Ending(
      UUID runId,
      List<String> processIds,
      RunEnd end,
      boolean endsTheRun,
      String endedBy,
      String reason,
      UUID closedTask) {}

  /** A run a follow-up ends: its main workflow's process, found by the run id. */
  record Later(UUID runId, String mainWorkflowName, RunEnd end) {}

  /** Where a run's end is recorded: on its instance and its stage states. */
  public record Records(
      WorkflowInstanceRepository instances, WorkflowInstanceStateRepository states) {
    static Records om() {
      return new Records(
          (WorkflowInstanceRepository)
              Entity.getEntityTimeSeriesRepository(Entity.WORKFLOW_INSTANCE),
          (WorkflowInstanceStateRepository)
              Entity.getEntityTimeSeriesRepository(Entity.WORKFLOW_INSTANCE_STATE));
    }

    /**
     * Records a still-running instance as ended from outside its run, with the reason, on the
     * instance and its stage states; a run that has already ended keeps the status it ended with.
     */
    public void endFromOutside(UUID runId, WorkflowStatus status, String reason) {
      if (instances.endRunningInstance(runId, status, reason)) {
        states.markInstanceStatesAs(runId, status, reason);
      }
    }

    void terminated(UUID runId, String reason) {
      states.markRunningStatesAsFailed(runId, reason);
      // FINISHED, FAILURE or SUPERSEDED, recorded by a process that ended on its own between the
      // lookup and the delete, is kept. EXCEPTION is also what a failed job attempt records while
      // Flowable retries the job, so it gives way to the administrator's reason.
      WorkflowStatus current = instances.getByIdOrNotFound(runId).getStatus();
      if (current == WorkflowStatus.RUNNING || current == WorkflowStatus.EXCEPTION) {
        instances.markInstanceAsFailed(runId, reason);
      }
    }
  }

  RunEnding(
      RuntimeService runtimeService,
      ManagementService managementService,
      WorkflowTaskCloser taskCloser,
      Records records,
      WorkflowUnit workflowUnit) {
    this.runtimeService = runtimeService;
    this.managementService = managementService;
    this.taskCloser = taskCloser;
    this.records = records;
    this.workflowUnit = workflowUnit;
  }

  static RunEnding forCurrentEngine() {
    WorkflowHandler workflowHandler = WorkflowHandler.getInstance();
    return new RunEnding(
        workflowHandler.getRuntimeService(),
        workflowHandler.getManagementService(),
        new WorkflowTaskCloser(
            workflowHandler.getProcessEngineConfiguration().getTaskService(),
            (TaskRepository) Entity.getEntityRepository(Entity.TASK)),
        Records.om(),
        WorkflowUnit.OM);
  }

  public void end(Ending ending) {
    workflowUnit.run(() -> openTasks(ending)).run(openTasks -> endHolding(ending, openTasks));
  }

  /**
   * Takes the run's workflow lock before anything else, as each of the run's steps takes it before
   * its own writes, so the two never hold rows the other waits for
   * (ADR:2026-12-21-workflow-steps-lock-a-guard-row-per-entity-first).
   */
  void lockSubjectOf(WorkflowInstance run) {
    Map<String, Object> variables = run.getVariables() == null ? Map.of() : run.getVariables();
    RunSubjects.of(variables::get)
        .ifPresent(subject -> workflowUnit.lockSubjects(List.of(subject)));
  }

  /** The follow-up's work, in its own unit: ends the run's main workflow process. */
  void endLater(Later later) {
    WorkflowInstance run = records.instances().getById(later.runId());
    if (run != null) {
      lockSubjectOf(run);
    }
    List<String> mainProcessIds =
        runtimeService
            .createProcessInstanceQuery()
            .processInstanceBusinessKey(later.runId().toString())
            .processDefinitionKey(later.mainWorkflowName())
            .list()
            .stream()
            .map(ProcessInstance::getId)
            .toList();
    end(
        new Ending(
            later.runId(),
            mainProcessIds,
            later.end(),
            true,
            GOVERNANCE_BOT,
            later.end().deleteReason(),
            null));
  }

  private List<UUID> openTasks(Ending ending) {
    return taskCloser.findTaskIds(processTree(ending.processIds())).stream()
        .filter(taskId -> !taskId.equals(ending.closedTask()))
        .toList();
  }

  private void endHolding(Ending ending, List<UUID> openTasks) {
    RunEnd end = ending.end();
    boolean isRecordedFirst = ending.endsTheRun() && end.isRecordedBeforeTheDelete();
    boolean isRecordedLast = ending.endsTheRun() && !end.isRecordedBeforeTheDelete();
    if (isRecordedFirst) {
      records.endFromOutside(ending.runId(), end.status(), ending.reason());
    }
    ending
        .processIds()
        .forEach(
            processId ->
                WorkflowHandler.deleteIfRunning(
                    managementService, runtimeService, processId, end.deleteReason()));
    taskCloser.closeTasks(openTasks, ending.endedBy(), ending.reason());
    if (isRecordedLast) {
      records.terminated(ending.runId(), ending.reason());
    }
  }

  /** The processes and every call-activity child beneath them, roots first. */
  List<String> processTree(List<String> rootIds) {
    return collectProcessTree(rootIds, this::childProcessIds);
  }

  /** Breadth-first walk from the roots through call-activity children; roots come first. */
  static List<String> collectProcessTree(
      List<String> rootIds, Function<String, List<String>> childIdsOf) {
    Set<String> collected = new LinkedHashSet<>();
    Deque<String> pending = new ArrayDeque<>(rootIds);
    while (!pending.isEmpty()) {
      String processInstanceId = pending.removeFirst();
      if (collected.add(processInstanceId)) {
        pending.addAll(childIdsOf.apply(processInstanceId));
      }
    }
    return List.copyOf(collected);
  }

  private List<String> childProcessIds(String processInstanceId) {
    return runtimeService
        .createProcessInstanceQuery()
        .superProcessInstanceId(processInstanceId)
        .list()
        .stream()
        .map(ProcessInstance::getId)
        .toList();
  }
}
