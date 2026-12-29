package org.openmetadata.service.governance.workflows;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.flowable.engine.impl.persistence.entity.ExecutionEntity;
import org.junit.jupiter.api.Test;

/** The batch a main process handles, by how its trigger started it. */
class PerEntityRunListenerTest {

  private static final String ENTITY_LIST = "global_entityList";
  private static final String RELATED_ENTITY = "global_relatedEntity";
  private static final List<String> BATCH =
      List.of("<#E::table::a>", "<#E::table::b>", "<#E::table::c>");

  private final Map<String, Object> variables = new HashMap<>();

  /** A trigger still looping once per entity hands every process the whole batch. */
  @Test
  void aProcessStartedOncePerEntityHandlesOnlyItsOwnEntity() {
    ExecutionEntity execution = mainProcess(BATCH.get(1), callActivityStarting(3));

    new PerEntityRunListener().execute(execution);

    assertEquals(List.of(BATCH.get(1)), variables.get(ENTITY_LIST));
  }

  @Test
  void aProcessStartedOncePerBatchHandlesTheWholeBatch() {
    ExecutionEntity execution = mainProcess(BATCH.getFirst(), callActivityStarting(1));

    new PerEntityRunListener().execute(execution);

    assertEquals(BATCH, variables.get(ENTITY_LIST));
  }

  /** A batch called without a multi-instance, as batches running side by side are. */
  @Test
  void aProcessStartedWithoutAMultiInstanceHandlesTheWholeBatch() {
    ExecutionEntity execution = mainProcess(BATCH.getFirst(), callActivityStarting(null));

    new PerEntityRunListener().execute(execution);

    assertEquals(BATCH, variables.get(ENTITY_LIST));
  }

  @Test
  void aProcessNoTriggerCalledHandlesTheWholeBatch() {
    ExecutionEntity execution = mainProcess(BATCH.getFirst(), null);

    new PerEntityRunListener().execute(execution);

    assertEquals(BATCH, variables.get(ENTITY_LIST));
  }

  private ExecutionEntity mainProcess(String relatedEntity, ExecutionEntity superExecution) {
    variables.put(ENTITY_LIST, BATCH);
    variables.put(RELATED_ENTITY, relatedEntity);
    ExecutionEntity processInstance = mock(ExecutionEntity.class);
    when(processInstance.getSuperExecution()).thenReturn(superExecution);
    ExecutionEntity execution = mock(ExecutionEntity.class);
    when(execution.getProcessInstance()).thenReturn(processInstance);
    when(execution.getVariable(anyString()))
        .thenAnswer(invocation -> variables.get(invocation.<String>getArgument(0)));
    doAnswer(invocation -> variables.put(invocation.getArgument(0), invocation.getArgument(1)))
        .when(execution)
        .setVariable(anyString(), any());
    return execution;
  }

  private static ExecutionEntity callActivityStarting(Integer instances) {
    ExecutionEntity callActivity = mock(ExecutionEntity.class);
    when(callActivity.getVariable("nrOfInstances")).thenReturn(instances);
    return callActivity;
  }
}
