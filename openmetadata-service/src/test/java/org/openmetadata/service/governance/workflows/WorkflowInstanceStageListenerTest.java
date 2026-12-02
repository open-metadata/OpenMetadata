package org.openmetadata.service.governance.workflows;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.flowable.engine.delegate.DelegateExecution;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.openmetadata.schema.governance.workflows.Stage;
import org.openmetadata.schema.governance.workflows.WorkflowInstance.WorkflowStatus;
import org.openmetadata.schema.governance.workflows.WorkflowInstanceState;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.WorkflowInstanceStateRepository;

/**
 * When writing a stage's history row fails, the listener records a {@code <stage>_failed} row. The
 * node itself already ran, so that row must not read as a completed stage (FINISHED) and must not
 * fail the run (FAILURE, which finalEndState turns into a failed run): it is stored as EXCEPTION
 * with the error.
 */
class WorkflowInstanceStageListenerTest {
  private static final String STAGE = "SetGlossaryTermStatusToApproved";
  private static final String HISTORY_WRITE_ERROR = "Deadlock found when trying to get lock";

  private final UUID workflowInstanceId = UUID.randomUUID();
  private final UUID stageStateId = UUID.randomUUID();
  private final UUID failedStageStateId = UUID.randomUUID();
  private final Map<UUID, String> storedStates = new ConcurrentHashMap<>();
  private final CollectionDAO.WorkflowInstanceStateTimeSeriesDAO stateDao =
      mock(CollectionDAO.WorkflowInstanceStateTimeSeriesDAO.class);
  private MockedStatic<Entity> entity;

  @BeforeEach
  void setUp() {
    CollectionDAO collectionDAO = mock(CollectionDAO.class);
    when(collectionDAO.workflowInstanceStateTimeSeriesDAO()).thenReturn(stateDao);
    entity = mockStatic(Entity.class);
    entity.when(Entity::getCollectionDAO).thenReturn(collectionDAO);

    storeRunning(stageStateId, STAGE);
    storeRunning(failedStageStateId, STAGE + "_failed");
    when(stateDao.getById(any(UUID.class)))
        .thenAnswer(invocation -> storedStates.get(invocation.<UUID>getArgument(0)));
    doAnswer(
            invocation -> {
              UUID id = invocation.getArgument(1);
              if (id.equals(stageStateId)) {
                throw new IllegalStateException(HISTORY_WRITE_ERROR);
              }
              storedStates.put(id, invocation.getArgument(0));
              return null;
            })
        .when(stateDao)
        .update(anyString(), any(UUID.class));

    WorkflowInstanceStateRepository stateRepository = spy(new WorkflowInstanceStateRepository());
    doReturn(failedStageStateId)
        .when(stateRepository)
        .addNewStageToInstance(
            eq(STAGE + "_failed"), any(UUID.class), eq(workflowInstanceId), anyString(), anyLong());
    entity
        .when(() -> Entity.getEntityTimeSeriesRepository(Entity.WORKFLOW_INSTANCE_STATE))
        .thenReturn(stateRepository);
  }

  @AfterEach
  void tearDown() {
    entity.close();
  }

  @Test
  void aFailedStageHistoryWriteIsRecordedAsAnExceptionNotAsCompletedOrFailed() {
    new WorkflowInstanceStageListener().execute(stageEndExecution());

    WorkflowInstanceState failedStage = stored(failedStageStateId);
    assertEquals(WorkflowStatus.EXCEPTION, failedStage.getStatus());
    assertEquals(HISTORY_WRITE_ERROR, failedStage.getException());
  }

  private DelegateExecution stageEndExecution() {
    DelegateExecution execution = mock(DelegateExecution.class);
    when(execution.getProcessDefinitionId()).thenReturn("GlossaryApprovalWorkflow:1:definition");
    when(execution.getProcessInstanceId()).thenReturn("process-instance");
    when(execution.getEventName()).thenReturn("end");
    when(execution.getCurrentActivityId()).thenReturn(STAGE);
    when(execution.getId()).thenReturn("execution");
    when(execution.getProcessInstanceBusinessKey()).thenReturn(workflowInstanceId.toString());
    when(execution.getVariables()).thenReturn(Map.of());
    when(execution.getVariable(anyString()))
        .thenAnswer(
            invocation ->
                invocation
                        .<String>getArgument(0)
                        .endsWith("_" + Workflow.STAGE_INSTANCE_STATE_ID_VARIABLE)
                    ? stageStateId
                    : null);
    return execution;
  }

  private void storeRunning(UUID id, String stageName) {
    storedStates.put(
        id,
        JsonUtils.pojoToJson(
            new WorkflowInstanceState()
                .withId(id)
                .withWorkflowInstanceId(workflowInstanceId)
                .withStage(new Stage().withName(stageName))
                .withStatus(WorkflowStatus.RUNNING)));
  }

  private WorkflowInstanceState stored(UUID id) {
    return JsonUtils.readValue(storedStates.get(id), WorkflowInstanceState.class);
  }
}
