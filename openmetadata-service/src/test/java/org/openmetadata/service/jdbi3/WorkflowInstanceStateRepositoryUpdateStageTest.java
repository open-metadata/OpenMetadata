package org.openmetadata.service.jdbi3;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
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
import org.openmetadata.service.governance.workflows.Workflow;
import org.openmetadata.service.governance.workflows.WorkflowVariableHandler;

/**
 * {@link WorkflowInstanceStateRepository#updateStage} derives the persisted status only from the
 * {@code failure} and {@code global_exception} keys; the synthetic failure rows the stage and
 * failure listeners write must use them, or they are stored as FINISHED and shown as completed.
 */
class WorkflowInstanceStateRepositoryUpdateStageTest {

  private static final String STAGE_NAME = "approve";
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
    store(WorkflowStatus.RUNNING);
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
  void aStageEndWithoutAFailureVariableIsFinished() {
    repository.updateStage(stageId, 10L, variables(Map.of("result", "ok")));

    assertEquals(WorkflowStatus.FINISHED, storedState().getStatus());
  }

  @Test
  void theFailureVariableMarksTheStageAsFailure() {
    repository.updateStage(stageId, 10L, variables(Map.of(Workflow.FAILURE_VARIABLE, true)));

    assertEquals(WorkflowStatus.FAILURE, storedState().getStatus());
  }

  @Test
  void theGlobalExceptionMarksTheStageAsExceptionAndStoresTheMessage() {
    Map<String, Object> vars = new HashMap<>();
    vars.put(
        WorkflowVariableHandler.getNamespacedVariableName(
            Workflow.GLOBAL_NAMESPACE, Workflow.EXCEPTION_VARIABLE),
        "sink exploded");

    repository.updateStage(stageId, 10L, vars);

    WorkflowInstanceState state = storedState();
    assertEquals(WorkflowStatus.EXCEPTION, state.getStatus());
    assertEquals("sink exploded", state.getException());
  }

  @Test
  void aStageHistoryWriteFailurePersistsAsExceptionWithItsMessage() {
    // The map WorkflowInstanceStageListener's catch block writes for the <stage>_failed row.
    Map<String, Object> failureData = new HashMap<>();
    failureData.put(globalException(), "Deadlock found when trying to get lock");
    failureData.put("error", "Deadlock found when trying to get lock");
    failureData.put("errorClass", "UnableToExecuteStatementException");

    repository.updateStage(stageId, 10L, failureData);

    WorkflowInstanceState state = storedState();
    assertEquals(WorkflowStatus.EXCEPTION, state.getStatus());
    assertEquals("Deadlock found when trying to get lock", state.getException());
  }

  @Test
  void aWorkflowLevelFailurePersistsAsExceptionWithItsMessage() {
    // The map WorkflowFailureListener.addFailureStage writes for the workflowFailureListener row.
    Map<String, Object> stageData = new HashMap<>();
    stageData.put(globalException(), "job blew up");
    stageData.put("failureType", "JOB_EXECUTION_FAILURE");
    stageData.put("processInstanceId", "process-instance");
    stageData.put("exception", "job blew up");

    repository.updateStage(stageId, 10L, stageData);

    WorkflowInstanceState state = storedState();
    assertEquals(WorkflowStatus.EXCEPTION, state.getStatus());
    assertEquals("job blew up", state.getException());
  }

  @Test
  void aProcessVariableNamedStatusDoesNotDecideTheStageStatus() {
    // A normal stage end passes every process variable; a variable that happens to be called
    // "status" must not turn a completed stage into a failed one.
    repository.updateStage(stageId, 10L, variables(Map.of("status", "Failed")));

    assertEquals(WorkflowStatus.FINISHED, storedState().getStatus());
  }

  @Test
  void stageEndedAtAndVariablesArePersisted() {
    Map<String, Object> vars = variables(Map.of("result", "ok"));

    repository.updateStage(stageId, 99L, vars);

    WorkflowInstanceState state = storedState();
    assertEquals(99L, state.getStage().getEndedAt());
    assertEquals("ok", state.getStage().getVariables().get("result"));
  }

  @Test
  void anEmptyVariablesMapLeavesTheStageFinished() {
    repository.updateStage(stageId, 10L, new HashMap<>());

    assertEquals(WorkflowStatus.FINISHED, storedState().getStatus());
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

  @Test
  void aStageWithNoStoredRecordIsLeftAsItIs() {
    storedJson.set(null);

    repository.updateStageWithTask(UUID.randomUUID(), stageId);

    verify(timeSeriesDao, never()).update(anyString(), any(UUID.class));
  }

  private void store(WorkflowStatus status) {
    storedJson.set(
        JsonUtils.pojoToJson(
            new WorkflowInstanceState()
                .withId(stageId)
                .withStage(new Stage().withName(STAGE_NAME))
                .withStatus(status)));
  }

  private static String globalException() {
    return WorkflowVariableHandler.getNamespacedVariableName(
        Workflow.GLOBAL_NAMESPACE, Workflow.EXCEPTION_VARIABLE);
  }

  private static Map<String, Object> variables(Map<String, Object> vars) {
    return new HashMap<>(vars);
  }

  private WorkflowInstanceState storedState() {
    return JsonUtils.readValue(storedJson.get(), WorkflowInstanceState.class);
  }
}
