package org.openmetadata.service.jdbi3;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.openmetadata.schema.governance.workflows.Stage;
import org.openmetadata.schema.governance.workflows.WorkflowInstance.WorkflowStatus;
import org.openmetadata.schema.governance.workflows.WorkflowInstanceState;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;

/** {@link WorkflowInstanceStateRepository#updateStageWithTask} links a stage to its task once. */
class WorkflowInstanceStateRepositoryUpdateStageTest {

  private final UUID stageId = UUID.randomUUID();
  private final CollectionDAO.WorkflowInstanceStateTimeSeriesDAO timeSeriesDao =
      mock(CollectionDAO.WorkflowInstanceStateTimeSeriesDAO.class);
  private final AtomicReference<String> storedJson = new AtomicReference<>();
  private MockedStatic<Entity> entity;
  private WorkflowInstanceStateRepository repository;

  @BeforeEach
  void setUp() {
    CollectionDAO collectionDAO = mock(CollectionDAO.class);
    when(collectionDAO.workflowInstanceStateTimeSeriesDAO()).thenReturn(timeSeriesDao);
    entity = mockStatic(Entity.class);
    entity.when(Entity::getCollectionDAO).thenReturn(collectionDAO);
    storedJson.set(
        JsonUtils.pojoToJson(
            new WorkflowInstanceState()
                .withId(stageId)
                .withStage(new Stage().withName("approve"))
                .withStatus(WorkflowStatus.RUNNING)));
    when(timeSeriesDao.getById(stageId)).thenAnswer(invocation -> storedJson.get());
    doAnswer(
            invocation -> {
              storedJson.set(invocation.getArgument(0));
              return null;
            })
        .when(timeSeriesDao)
        .update(anyString(), any(UUID.class));
    repository = new WorkflowInstanceStateRepository();
  }

  @AfterEach
  void tearDown() {
    entity.close();
  }

  @Test
  void theTaskAStageOpenedIsRecordedOnTheStage() {
    UUID taskId = UUID.randomUUID();

    repository.updateStageWithTask(taskId, stageId);

    assertEquals(List.of(taskId), storedState().getStage().getTasks());
  }

  @Test
  void aTaskReopenedInTheSameStageIsRecordedOnce() {
    // A partial-decision review that loops back re-opens its user task inside the same stage under
    // the same task id, so the stage is told about that task again.
    UUID taskId = UUID.randomUUID();

    repository.updateStageWithTask(taskId, stageId);
    repository.updateStageWithTask(taskId, stageId);

    assertEquals(List.of(taskId), storedState().getStage().getTasks());
  }

  private WorkflowInstanceState storedState() {
    return JsonUtils.readValue(storedJson.get(), WorkflowInstanceState.class);
  }
}
