package org.openmetadata.service.governance.workflows.trigger;

import java.util.Map;
import java.util.UUID;

/**
 * One start: the run it makes, the workflow, the trigger process and signal its start subscription
 * belongs to, the related entity, the variables the run starts with, and the transient variables it
 * carries without storing them, such as the dispatcher's read of the entity.
 */
public record WorkflowStart(
    UUID runId,
    String workflowKey,
    String triggerProcessKey,
    String signal,
    UUID entityId,
    Map<String, Object> variables,
    Map<String, Object> transientVariables) {
  public WorkflowStart {
    variables = Map.copyOf(variables);
    transientVariables = Map.copyOf(transientVariables);
  }
}
