package org.openmetadata.service.governance.workflows;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import org.flowable.engine.TaskService;
import org.flowable.task.api.TaskQuery;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.type.TaskCategory;
import org.openmetadata.schema.type.TaskEntityStatus;
import org.openmetadata.service.jdbi3.TaskRepository;
import org.openmetadata.service.jdbi3.WorkflowTransaction;

class WorkflowTaskCloserTest {

  private static final String PROCESS_ID = "main-child";
  private static final String CLOSED_BY = "admin";
  private static final String COMMENT = "Terminated by admin";

  private final TaskService taskService = mock(TaskService.class);
  private final TaskQuery taskQuery = mock(TaskQuery.class, RETURNS_SELF);
  private final TaskRepository taskRepository = mock(TaskRepository.class);
  private final WorkflowTaskCloser closer = new WorkflowTaskCloser(taskService, taskRepository);

  private MockedStatic<WorkflowTransaction> workflowTransaction;

  @BeforeEach
  void setUp() {
    when(taskService.createTaskQuery()).thenReturn(taskQuery);
    // The transaction's boundary is covered by WorkflowTransactionTest; here it runs the work only.
    workflowTransaction = mockStatic(WorkflowTransaction.class);
    workflowTransaction
        .when(() -> WorkflowTransaction.run(any()))
        .thenAnswer(invocation -> invocation.<Supplier<?>>getArgument(0).get());
  }

  @AfterEach
  void tearDown() {
    workflowTransaction.close();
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
  void aTaskAlreadyResolvedOrGoneIsLeftAlone() {
    Task completed = storedTask(TaskEntityStatus.Completed);
    UUID missingTaskId = UUID.randomUUID();
    givenUserTasks(Map.of("approve", completed.getId(), "review", missingTaskId));

    closer.closeTasks(closer.findTaskIds(List.of(PROCESS_ID)), CLOSED_BY, COMMENT);

    verify(taskRepository, never()).closeTask(any(), anyString(), anyString());
  }

  @Test
  void aTaskThatCannotBeClosedFailsTheWholeClose() {
    Task broken = storedTask(TaskEntityStatus.Open);
    givenUserTasks(Map.of("approve", broken.getId()));
    IllegalStateException failure = new IllegalStateException("user not found");
    when(taskRepository.closeTask(broken, CLOSED_BY, COMMENT)).thenThrow(failure);
    List<UUID> taskIds = closer.findTaskIds(List.of(PROCESS_ID));

    assertSame(
        failure,
        assertThrows(
            IllegalStateException.class, () -> closer.closeTasks(taskIds, CLOSED_BY, COMMENT)));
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
  void aFailedLookupFailsTheCaller() {
    when(taskQuery.list()).thenThrow(new IllegalStateException("engine is closed"));
    List<String> processIds = List.of(PROCESS_ID);

    assertThrows(IllegalStateException.class, () -> closer.findTaskIds(processIds));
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
  void aTaskAReviewerDecidedWhileTheCloseWaitedForItsLockKeepsTheDecision() {
    Task openWhenRead = storedTask(TaskEntityStatus.Open).withCategory(TaskCategory.Approval);
    Task decided =
        new Task()
            .withId(openWhenRead.getId())
            .withStatus(TaskEntityStatus.Approved)
            .withCategory(TaskCategory.Approval);
    when(taskRepository.lockForWorkflow(openWhenRead.getId())).thenReturn(decided);

    closer.closeTasks(List.of(openWhenRead.getId()), CLOSED_BY, COMMENT);

    verify(taskRepository, never()).closeTask(any(), anyString(), anyString());
  }

  private Task storedTask(TaskEntityStatus status) {
    Task task = new Task().withId(UUID.randomUUID()).withStatus(status);
    when(taskRepository.findCommittedTask(task.getId())).thenReturn(task);
    when(taskRepository.lockForWorkflow(task.getId())).thenReturn(task);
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
