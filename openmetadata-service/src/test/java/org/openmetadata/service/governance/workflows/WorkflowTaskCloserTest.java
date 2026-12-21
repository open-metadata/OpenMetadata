package org.openmetadata.service.governance.workflows;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.flowable.engine.TaskService;
import org.flowable.task.api.TaskQuery;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.type.TaskCategory;
import org.openmetadata.schema.type.TaskEntityStatus;
import org.openmetadata.service.jdbi3.TaskRepository;

class WorkflowTaskCloserTest {

  private static final String PROCESS_ID = "main-child";
  private static final String CLOSED_BY = "admin";
  private static final String COMMENT = "Terminated by admin";

  private final TaskService taskService = mock(TaskService.class);
  private final TaskQuery taskQuery = mock(TaskQuery.class, RETURNS_SELF);
  private final TaskRepository taskRepository = mock(TaskRepository.class);
  private final RecordingRows rows = new RecordingRows();
  private final WorkflowUnit workflowUnit = new WorkflowUnit(new FakeUnits(), rows);
  private final WorkflowTaskCloser closer =
      new WorkflowTaskCloser(taskService, taskRepository, workflowUnit);

  @BeforeEach
  void setUp() {
    when(taskService.createTaskQuery()).thenReturn(taskQuery);
  }

  @Test
  void eachOpenTaskOfTheProcessIsClosedOnce() {
    Task open = storedTask(TaskEntityStatus.Open);
    Task inProgress = storedTask(TaskEntityStatus.InProgress);
    givenUserTasks(
        Map.of("approve-1", open.getId(), "approve-2", inProgress.getId(), "review", open.getId()));

    closer.closeTasks(closer.findTaskIds(List.of(PROCESS_ID)), CLOSED_BY, COMMENT);

    verify(taskQuery).processInstanceId(PROCESS_ID);
    verify(taskRepository, times(1)).closeTask(open, CLOSED_BY, COMMENT);
    verify(taskRepository, times(1)).closeTask(inProgress, CLOSED_BY, COMMENT);
  }

  @Test
  void theTaskOfAParallelBranchWhoseIdFlowableOverwroteIsClosedToo() {
    Task reported = storedTask(TaskEntityStatus.Open);
    Task otherBranch = storedTask(TaskEntityStatus.Open);
    givenUserTasks(Map.of("approve-1", reported.getId(), "approve-2", reported.getId()));
    when(taskRepository.hydrateStoredTask(reported)).thenReturn(reported);
    when(taskRepository.listOtherOpenTasksOfRun(reported)).thenReturn(List.of(otherBranch));

    List<UUID> found = closer.findTaskIds(List.of(PROCESS_ID));
    closer.closeTasks(found, CLOSED_BY, COMMENT);

    assertEquals(List.of(reported.getId(), otherBranch.getId()), found);
    verify(taskRepository).closeTask(otherBranch, CLOSED_BY, COMMENT);
  }

  @Test
  void anUndecidedAccessTaskIsClosedWhenItsRunIsRemoved() {
    Task open = storedTask(TaskEntityStatus.Open);

    closer.closeUndecidedTasks(List.of(open.getId()), CLOSED_BY, COMMENT);

    verify(taskRepository).closeTask(open, CLOSED_BY, COMMENT);
  }

  @ParameterizedTest(name = "an access task {0} keeps its status when its run is removed")
  @EnumSource(
      value = TaskEntityStatus.class,
      names = {"Approved", "Granted", "ManualRevoke"})
  void aDecidedAccessTaskKeepsItsStatusWhenItsRunIsRemoved(TaskEntityStatus decided) {
    Task task = storedTask(decided);

    closer.closeUndecidedTasks(List.of(task.getId()), CLOSED_BY, COMMENT);

    verify(taskRepository, never()).closeTask(any(), anyString(), anyString());
  }

  @Test
  void aTaskAlreadyResolvedOrGoneIsLeftAlone() {
    Task completed = storedTask(TaskEntityStatus.Completed);
    UUID missingTaskId = UUID.randomUUID();
    givenUserTasks(Map.of("approve", completed.getId(), "review", missingTaskId));

    closer.closeTasks(closer.findTaskIds(List.of(PROCESS_ID)), CLOSED_BY, COMMENT);

    verify(taskRepository, never()).closeTask(any(), anyString(), anyString());
  }

  @Test
  void aTaskThatCannotBeClosedDoesNotStopTheOthers() {
    Task broken = storedTask(TaskEntityStatus.Open);
    Task healthy = storedTask(TaskEntityStatus.Open);
    givenUserTasks(Map.of("approve-1", broken.getId(), "approve-2", healthy.getId()));
    when(taskRepository.closeTask(broken, CLOSED_BY, COMMENT))
        .thenThrow(new IllegalStateException("user not found"));

    assertDoesNotThrow(
        () -> closer.closeTasks(closer.findTaskIds(List.of(PROCESS_ID)), CLOSED_BY, COMMENT));

    verify(taskRepository).closeTask(healthy, CLOSED_BY, COMMENT);
  }

  @Test
  void findingTheTaskIdsClosesNothing() {
    Task open = storedTask(TaskEntityStatus.Open);
    givenUserTasks(Map.of("approve", open.getId()));

    List<UUID> taskIds = closer.findTaskIds(List.of(PROCESS_ID, "other-process"));

    assertEquals(List.of(open.getId()), taskIds);
    verify(taskRepository, never()).closeTask(any(), anyString(), anyString());
  }

  @Test
  void aFailedLookupDoesNotBlockTheCaller() {
    when(taskQuery.list()).thenThrow(new IllegalStateException("engine is closed"));

    assertDoesNotThrow(
        () -> closer.closeTasks(closer.findTaskIds(List.of(PROCESS_ID)), CLOSED_BY, COMMENT));

    verify(taskRepository, never()).closeTask(any(), anyString(), anyString());
  }

  @Test
  void anApprovalTaskItsReviewerApprovedIsLeftAlone() {
    Task approved = storedTask(TaskEntityStatus.Approved).withCategory(TaskCategory.Approval);
    givenUserTasks(Map.of("approve", approved.getId()));

    closer.closeTasks(closer.findTaskIds(List.of(PROCESS_ID)), CLOSED_BY, COMMENT);

    verify(taskRepository, never()).closeTask(any(), anyString(), anyString());
  }

  @Test
  void anApprovedTaskOfAnotherCategoryIsStillClosed() {
    Task approved = storedTask(TaskEntityStatus.Approved).withCategory(TaskCategory.Incident);
    givenUserTasks(Map.of("grant", approved.getId()));

    closer.closeTasks(closer.findTaskIds(List.of(PROCESS_ID)), CLOSED_BY, COMMENT);

    verify(taskRepository).closeTask(approved, CLOSED_BY, COMMENT);
  }

  @Test
  void aTaskBeingResolvedOnThisThreadIsClosedOnlyOnceItsResolutionEnds() {
    Task task = storedTask(TaskEntityStatus.Open).withCategory(TaskCategory.Approval);

    workflowUnit
        .task(task.getId(), task)
        .requireUndecided(
            resolving -> {
              closer.closeTasks(List.of(task.getId()), CLOSED_BY, COMMENT);
              verify(taskRepository, never()).closeIfStillOpen(any(), anyString(), anyString());
              return resolving;
            });

    verify(taskRepository).closeIfStillOpen(task.getId(), CLOSED_BY, COMMENT);
  }

  @Test
  void aTaskItsResolutionDecidedKeepsTheDecision() {
    Task task = storedTask(TaskEntityStatus.Open).withCategory(TaskCategory.Incident);

    workflowUnit
        .task(task.getId(), task)
        .requireUndecided(
            resolving -> {
              closer.closeTasks(List.of(task.getId()), CLOSED_BY, COMMENT);
              task.setStatus(TaskEntityStatus.Completed);
              return resolving;
            });

    verify(taskRepository, never()).closeTask(any(), anyString(), anyString());
  }

  private Task storedTask(TaskEntityStatus status) {
    Task task = new Task().withId(UUID.randomUUID()).withStatus(status);
    when(taskRepository.findCommittedTask(task.getId())).thenReturn(task);
    rows.tasks.put(task.getId(), task);
    return task;
  }

  private void givenUserTasks(Map<String, UUID> taskIdByFlowableTaskId) {
    List<org.flowable.task.api.Task> userTasks =
        taskIdByFlowableTaskId.keySet().stream().map(this::userTask).toList();
    when(taskQuery.list()).thenReturn(userTasks);
    taskIdByFlowableTaskId.forEach(
        (flowableTaskId, taskId) ->
            when(taskService.getVariable(
                    flowableTaskId, WorkflowTaskCloser.CUSTOM_TASK_ID_VARIABLE))
                .thenReturn(taskId.toString()));
  }

  private org.flowable.task.api.Task userTask(String flowableTaskId) {
    org.flowable.task.api.Task userTask = mock(org.flowable.task.api.Task.class);
    when(userTask.getId()).thenReturn(flowableTaskId);
    return userTask;
  }
}
