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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.openmetadata.service.governance.workflows.WorkflowEventConsumer.GOVERNANCE_BOT;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.flowable.common.engine.impl.interceptor.Command;
import org.flowable.common.engine.impl.interceptor.CommandContext;
import org.flowable.common.engine.impl.interceptor.EngineConfigurationConstants;
import org.flowable.engine.ManagementService;
import org.flowable.engine.RuntimeService;
import org.flowable.engine.impl.cfg.ProcessEngineConfigurationImpl;
import org.flowable.engine.impl.persistence.entity.ExecutionEntity;
import org.flowable.engine.impl.persistence.entity.ExecutionEntityManager;
import org.flowable.engine.runtime.ProcessInstance;
import org.flowable.engine.runtime.ProcessInstanceQuery;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.governance.workflows.WorkflowInstance;
import org.openmetadata.schema.governance.workflows.WorkflowInstance.WorkflowStatus;
import org.openmetadata.service.governance.workflows.RunEnding.Ending;
import org.openmetadata.service.jdbi3.WorkflowInstanceRepository;
import org.openmetadata.service.jdbi3.WorkflowInstanceStateRepository;

class RunEndingTest {
  private static final String MAIN = "main-process";
  private static final String CHILD = "main-child";
  private static final String WORKFLOW = "GlossaryTermApproval";

  private final UUID runId = UUID.randomUUID();
  private final RuntimeService runtimeService = mock(RuntimeService.class);
  private final ManagementService managementService = mock(ManagementService.class);
  private final WorkflowTaskCloser taskCloser = mock(WorkflowTaskCloser.class);
  private final WorkflowInstanceRepository instances = mock(WorkflowInstanceRepository.class);
  private final WorkflowInstanceStateRepository states =
      mock(WorkflowInstanceStateRepository.class);
  private final RecordingRows rows = new RecordingRows();
  private final FakeUnits units = new FakeUnits();
  private final List<String> running = new ArrayList<>(List.of(MAIN, CHILD));
  private final Map<String, List<String>> children = Map.of(MAIN, List.of(CHILD));
  private RunEnding runEnding;

  @BeforeEach
  void setUp() {
    runEnding =
        new RunEnding(
            runtimeService,
            managementService,
            taskCloser,
            new RunEnding.Records(instances, states),
            new WorkflowUnit(units, rows));
    when(runtimeService.createProcessInstanceQuery()).thenAnswer(invocation -> processQuery());
    when(managementService.executeCommand(any(Command.class)))
        .thenAnswer(invocation -> invocation.<Command<?>>getArgument(0).execute(commandContext()));
    doAnswer(
            invocation -> {
              String processId = invocation.getArgument(0);
              rows.statements.add("delete " + processId + ": " + invocation.getArgument(1));
              running.removeAll(runEnding.processTree(List.of(processId)));
              return null;
            })
        .when(runtimeService)
        .deleteProcessInstance(anyString(), anyString());
    when(instances.endRunningInstance(any(UUID.class), any(WorkflowStatus.class), anyString()))
        .thenAnswer(
            invocation -> {
              rows.statements.add("end " + invocation.getArgument(1));
              return true;
            });
    when(instances.getByIdOrNotFound(runId))
        .thenReturn(new WorkflowInstance().withId(runId).withStatus(WorkflowStatus.RUNNING));
    doAnswer(
            invocation -> {
              rows.statements.add("close " + invocation.getArgument(0));
              return null;
            })
        .when(taskCloser)
        .closeTasks(any(), anyString(), anyString());
  }

  @Test
  void collectProcessTreeListsRootsBeforeEveryDescendant() {
    Map<String, List<String>> tree =
        Map.of(
            "root-a", List.of("a-child-1", "a-child-2"),
            "a-child-1", List.of("a-grandchild"),
            "root-b", List.of("b-child"));

    assertEquals(
        List.of("root-a", "root-b", "a-child-1", "a-child-2", "b-child", "a-grandchild"),
        RunEnding.collectProcessTree(
            List.of("root-a", "root-b"), id -> tree.getOrDefault(id, List.of())));
  }

  @Test
  void collectProcessTreeVisitsEachInstanceOnce() {
    Map<String, List<String>> tree =
        Map.of("root", List.of("child", "child"), "child", List.of("root"));

    assertEquals(
        List.of("root", "child"),
        RunEnding.collectProcessTree(List.of("root"), id -> tree.getOrDefault(id, List.of())));
  }

  @Test
  void aSupersededRunIsRecordedThenDeletedThenItsOpenTasksAreClosed() {
    UUID open = UUID.randomUUID();
    when(taskCloser.findTaskIds(List.of(MAIN, CHILD))).thenReturn(List.of(open));

    runEnding.end(ending(RunEnd.SUPERSEDED, true, null));

    // Recorded first: the deleted child completes its parent's call, and the end the parent then
    // records keeps a status set from outside its run.
    assertEquals(
        List.of(
            "lock task [%s]".formatted(open),
            "end " + WorkflowStatus.SUPERSEDED,
            "delete " + MAIN + ": " + Workflow.SUPERSEDED_BY_NEWER_RUN,
            "close " + List.of(open)),
        rows.statements);
    assertTrue(running.isEmpty());
  }

  @Test
  void aClosedTasksRunIsCancelledWithoutClosingThatTaskAgain() {
    UUID closed = UUID.randomUUID();
    UUID sibling = UUID.randomUUID();
    when(taskCloser.findTaskIds(List.of(MAIN, CHILD))).thenReturn(List.of(closed, sibling));

    runEnding.end(ending(RunEnd.CANCELLED, true, closed));

    verify(instances).endRunningInstance(runId, WorkflowStatus.CANCELLED, "why");
    verify(states).markInstanceStatesAs(runId, WorkflowStatus.CANCELLED, "why");
    verify(runtimeService).deleteProcessInstance(MAIN, Workflow.TASK_CLOSED_BY_USER);
    verify(taskCloser).closeTasks(List.of(sibling), "user", "why");
  }

  @Test
  void oneProcessOfAPeriodicBatchEndsWithoutRecordingTheRun() {
    runEnding.end(ending(RunEnd.CANCELLED, false, null));

    verify(runtimeService).deleteProcessInstance(MAIN, Workflow.TASK_CLOSED_BY_USER);
    verify(instances, never()).endRunningInstance(any(UUID.class), any(), anyString());
    verify(instances, never()).markInstanceAsFailed(any(UUID.class), anyString());
  }

  @Test
  void aTerminationIsRecordedAsFailureAfterTheDelete() {
    doAnswer(
            invocation -> {
              rows.statements.add("failed");
              return null;
            })
        .when(instances)
        .markInstanceAsFailed(runId, "why");

    runEnding.end(ending(RunEnd.TERMINATED, true, null));

    assertEquals(
        List.of("delete " + MAIN + ": " + Workflow.TERMINATED_BY_ADMIN, "close []", "failed"),
        rows.statements);
    verify(states).markRunningStatesAsFailed(runId, "why");
    verify(instances, never()).endRunningInstance(any(UUID.class), any(), anyString());
  }

  @Test
  void aFailedDeleteFailsTheEndAndClosesNoTask() {
    UUID sibling = UUID.randomUUID();
    when(taskCloser.findTaskIds(List.of(MAIN, CHILD))).thenReturn(List.of(sibling));
    IllegalStateException refused = new IllegalStateException("delete refused");
    doAnswer(
            invocation -> {
              throw refused;
            })
        .when(runtimeService)
        .deleteProcessInstance(anyString(), anyString());

    assertSame(
        refused,
        assertThrows(
            IllegalStateException.class,
            () -> runEnding.end(ending(RunEnd.SUPERSEDED, true, null))));

    verify(taskCloser, never()).closeTasks(any(), anyString(), anyString());
  }

  @Test
  void aRunThatAlreadyEndedKeepsItsStatus() {
    when(instances.endRunningInstance(any(UUID.class), any(WorkflowStatus.class), anyString()))
        .thenReturn(false);

    runEnding.end(ending(RunEnd.SUPERSEDED, true, null));

    verify(states, never()).markInstanceStatesAs(any(UUID.class), any(), anyString());
  }

  @Test
  void aFollowUpLocksTheRunsEntityFirstThenEndsItsMainProcessAsTheGovernanceBot() {
    UUID term = UUID.randomUUID();
    UUID open = UUID.randomUUID();
    when(instances.getById(runId))
        .thenReturn(
            new WorkflowInstance()
                .withId(runId)
                .withVariables(
                    Map.of(
                        RunSubjects.LINK,
                        "<#E::glossaryTerm::glossary.term>",
                        RunSubjects.ID,
                        term.toString())));
    when(taskCloser.findTaskIds(List.of(MAIN, CHILD))).thenReturn(List.of(open));

    endInTheFollowUpsUnit();

    assertEquals(
        List.of(
            "lock glossaryTerm [%s]".formatted(term),
            "lock task [%s]".formatted(open),
            "end " + WorkflowStatus.SUPERSEDED,
            "delete " + MAIN + ": " + Workflow.SUPERSEDED_BY_NEWER_RUN,
            "close " + List.of(open)),
        rows.statements);
    verify(taskCloser).closeTasks(List.of(open), GOVERNANCE_BOT, Workflow.SUPERSEDED_BY_NEWER_RUN);
  }

  @Test
  void aFollowUpForARunWhoseProcessIsGoneStillRecordsTheEnd() {
    running.clear();

    endInTheFollowUpsUnit();

    verify(instances)
        .endRunningInstance(runId, WorkflowStatus.SUPERSEDED, Workflow.SUPERSEDED_BY_NEWER_RUN);
    verify(runtimeService, never()).deleteProcessInstance(anyString(), anyString());
  }

  @Test
  void onlyRunsOfThePlaybookAreEndedByAnExit() {
    UUID playbook = UUID.randomUUID();
    Task playbookRun = new Task().withWorkflowDefinitionId(playbook).withWorkflowInstanceId(runId);

    assertTrue(LifecycleTransitionRuns.isRunOf(playbookRun, playbook));
    assertFalse(LifecycleTransitionRuns.isRunOf(playbookRun, UUID.randomUUID()));
    assertFalse(
        LifecycleTransitionRuns.isRunOf(new Task().withWorkflowDefinitionId(playbook), playbook));
  }

  // The follow-up's job runs in a unit of its own, as WorkflowFollowUp runs it.
  private void endInTheFollowUpsUnit() {
    units.run(
        () -> {
          runEnding.endLater(new RunEnding.Later(runId, WORKFLOW, RunEnd.SUPERSEDED));
          return null;
        });
  }

  private Ending ending(RunEnd end, boolean endsTheRun, UUID closedTask) {
    return new Ending(runId, List.of(MAIN), end, endsTheRun, "user", "why", closedTask);
  }

  private ProcessInstanceQuery processQuery() {
    AtomicReference<String> superId = new AtomicReference<>();
    AtomicReference<String> definitionKey = new AtomicReference<>();
    ProcessInstanceQuery query = mock(ProcessInstanceQuery.class, RETURNS_SELF);
    when(query.superProcessInstanceId(anyString()))
        .thenAnswer(
            invocation -> {
              superId.set(invocation.getArgument(0));
              return query;
            });
    when(query.processDefinitionKey(anyString()))
        .thenAnswer(
            invocation -> {
              definitionKey.set(invocation.getArgument(0));
              return query;
            });
    when(query.list())
        .thenAnswer(
            invocation ->
                running.stream()
                    .filter(
                        id ->
                            superId.get() == null
                                ? MAIN.equals(id) && WORKFLOW.equals(definitionKey.get())
                                : children.getOrDefault(superId.get(), List.of()).contains(id))
                    .map(RunEndingTest::processInstance)
                    .toList());
    return query;
  }

  private static ProcessInstance processInstance(String id) {
    ProcessInstance processInstance = mock(ProcessInstance.class);
    when(processInstance.getId()).thenReturn(id);
    return processInstance;
  }

  private CommandContext commandContext() {
    ExecutionEntityManager executions = mock(ExecutionEntityManager.class);
    when(executions.findById(anyString()))
        .thenAnswer(
            invocation ->
                running.contains(invocation.<String>getArgument(0))
                    ? mock(ExecutionEntity.class)
                    : null);
    ProcessEngineConfigurationImpl engine = mock(ProcessEngineConfigurationImpl.class);
    when(engine.getExecutionEntityManager()).thenReturn(executions);
    CommandContext context = mock(CommandContext.class);
    when(context.getEngineConfigurations())
        .thenReturn(Map.of(EngineConfigurationConstants.KEY_PROCESS_ENGINE_CONFIG, engine));
    return context;
  }
}
