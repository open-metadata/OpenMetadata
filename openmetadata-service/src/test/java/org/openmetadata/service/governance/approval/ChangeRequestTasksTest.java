package org.openmetadata.service.governance.approval;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.openmetadata.service.governance.workflows.WorkflowEventConsumer.GOVERNANCE_BOT;

import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.governance.workflows.WorkflowInstance.WorkflowStatus;
import org.openmetadata.schema.type.TaskEntityStatus;
import org.openmetadata.schema.type.TaskResolution;
import org.openmetadata.schema.type.TaskResolutionType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.workflows.FakeWorkflowUnit;
import org.openmetadata.service.governance.workflows.WorkflowHandler;
import org.openmetadata.service.governance.workflows.WorkflowUnit;
import org.openmetadata.service.jdbi3.TaskRepository;

class ChangeRequestTasksTest {
  private static final String REASON = "Superseded by a newer revision";

  private final TaskRepository tasks = mock(TaskRepository.class);
  private final WorkflowHandler workflowHandler = mock(WorkflowHandler.class);
  private MockedStatic<Entity> entity;
  private MockedStatic<WorkflowHandler> workflowHandlerInstance;
  private MockedStatic<WorkflowUnit> workflowUnit;

  @BeforeEach
  void setUp() {
    entity = mockStatic(Entity.class);
    entity.when(() -> Entity.getEntityRepository(Entity.TASK)).thenReturn(tasks);
    workflowHandlerInstance = mockStatic(WorkflowHandler.class);
    workflowHandlerInstance.when(WorkflowHandler::getInstance).thenReturn(workflowHandler);
    FakeWorkflowUnit fake = new FakeWorkflowUnit(tasks::findCommittedTask);
    workflowUnit = mockStatic(WorkflowUnit.class);
    workflowUnit
        .when(() -> WorkflowUnit.forTask(any(UUID.class)))
        .thenAnswer(call -> fake.forTask(call.<UUID>getArgument(0)));
  }

  @AfterEach
  void tearDown() {
    workflowUnit.close();
    workflowHandlerInstance.close();
    entity.close();
  }

  @Test
  void aReviewTaskItsReviewerApprovedKeepsTheDecisionAndItsRun() {
    Task approved =
        storedTask(TaskEntityStatus.Approved)
            .withResolution(new TaskResolution().withType(TaskResolutionType.Approved));

    ChangeRequestTasks.closeLater(supersededClose(approved));

    verify(tasks, never()).closeTask(any(Task.class), anyString(), anyString());
    verify(workflowHandler, never()).endWorkflowInstance(any(), any(), anyString());
    verify(workflowHandler, never()).terminateTaskProcessInstance(any(), anyString());
  }

  @Test
  void anOpenReviewTaskIsClosedAndItsRunEnded() {
    Task open = storedTask(TaskEntityStatus.Open);

    ChangeRequestTasks.closeLater(supersededClose(open));

    verify(tasks).closeTask(open, GOVERNANCE_BOT, REASON);
    verify(workflowHandler)
        .endWorkflowInstance(open.getWorkflowInstanceId(), WorkflowStatus.SUPERSEDED, REASON);
    verify(workflowHandler).terminateTaskProcessInstance(open.getId(), REASON);
  }

  private static String supersededClose(Task task) {
    return JsonUtils.pojoToJson(
        new ChangeRequestTasks.ReviewClose(
            task.getId(), REASON, WorkflowStatus.SUPERSEDED, null, null));
  }

  private Task storedTask(TaskEntityStatus status) {
    Task task =
        new Task()
            .withId(UUID.randomUUID())
            .withWorkflowInstanceId(UUID.randomUUID())
            .withStatus(status);
    when(tasks.findCommittedTask(task.getId())).thenReturn(task);
    return task;
  }
}
