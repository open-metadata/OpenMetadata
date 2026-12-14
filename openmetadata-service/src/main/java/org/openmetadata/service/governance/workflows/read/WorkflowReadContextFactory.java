package org.openmetadata.service.governance.workflows.read;

import static org.openmetadata.service.governance.workflows.Workflow.GLOBAL_NAMESPACE;
import static org.openmetadata.service.governance.workflows.Workflow.RELATED_ENTITY_ID_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.RELATED_ENTITY_VARIABLE;

import java.util.UUID;
import org.flowable.variable.api.delegate.VariableScope;
import org.openmetadata.service.governance.workflows.WorkflowVariableHandler;
import org.openmetadata.service.resources.feeds.MessageParser;

/**
 * Finds the run's read context in its transient variables, or starts one for the run's related
 * entity. A context for another entity, as a step with its own input namespace may have, is not
 * reused.
 */
public final class WorkflowReadContextFactory {
  private WorkflowReadContextFactory() {}

  /** The context of the related entity named in {@code namespace}. */
  public static WorkflowReadContext related(
      VariableScope scope, WorkflowVariableHandler variables, String namespace) {
    return related(
        scope,
        variables,
        MessageParser.EntityLink.parse(
            (String) variables.getNamespacedVariable(namespace, RELATED_ENTITY_VARIABLE)));
  }

  /** The context of the related entity at {@code link}. */
  public static WorkflowReadContext related(
      VariableScope scope, WorkflowVariableHandler variables, MessageParser.EntityLink link) {
    Object existing = scope.getTransientVariable(WorkflowReadContext.VARIABLE);
    WorkflowReadContext context;
    if (existing instanceof WorkflowReadContext shared && shared.isFor(link)) {
      context = shared;
    } else {
      context = new WorkflowReadContext(link, relatedEntityId(variables));
      scope.setTransientVariable(WorkflowReadContext.VARIABLE, context);
    }
    return context;
  }

  /** A step that writes the related entity drops the run's copy, so later steps read the write. */
  public static void forget(VariableScope scope) {
    scope.removeTransientVariable(WorkflowReadContext.VARIABLE);
  }

  /** A context of its own for an entity outside the run, such as one of a batch. */
  public static WorkflowReadContext of(MessageParser.EntityLink link) {
    return new WorkflowReadContext(link, null);
  }

  // The id the trigger recorded: a step reads its related entity by that id when there is one, as
  // the steps always did.
  private static UUID relatedEntityId(WorkflowVariableHandler variables) {
    Object id = variables.getNamespacedVariable(GLOBAL_NAMESPACE, RELATED_ENTITY_ID_VARIABLE);
    return id != null && !id.toString().isEmpty() ? UUID.fromString(id.toString()) : null;
  }
}
