package org.openmetadata.service.governance.workflows;

import java.util.HashMap;
import java.util.Map;
import org.flowable.variable.api.delegate.VariableScope;

/**
 * The variables a run's records keep: its stored variables, without the transient ones it carries
 * only while it executes, such as its read context, which have no JSON form.
 */
public final class RecordedVariables {
  private RecordedVariables() {}

  public static Map<String, Object> of(VariableScope execution) {
    Map<String, Object> recorded = new HashMap<>(execution.getVariables());
    recorded.keySet().removeAll(execution.getTransientVariables().keySet());
    return recorded;
  }
}
