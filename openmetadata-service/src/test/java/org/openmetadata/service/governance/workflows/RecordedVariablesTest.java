package org.openmetadata.service.governance.workflows;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Map;
import org.flowable.engine.delegate.DelegateExecution;
import org.junit.jupiter.api.Test;
import org.openmetadata.service.governance.workflows.read.WorkflowReadContext;
import org.openmetadata.service.resources.feeds.MessageParser.EntityLink;

/** A run's records keep its stored variables and never the transient read context. */
class RecordedVariablesTest {

  @Test
  void theReadContextIsLeftOutOfARunsRecords() {
    DelegateExecution execution = mock(DelegateExecution.class);
    WorkflowReadContext context = new WorkflowReadContext(new EntityLink("table", "a"), null);
    when(execution.getVariables())
        .thenReturn(Map.of("global_relatedEntity", "<#E::table::a>", "readContext", context));
    when(execution.getTransientVariables()).thenReturn(Map.of("readContext", context));

    assertEquals(Map.of("global_relatedEntity", "<#E::table::a>"), RecordedVariables.of(execution));
  }
}
