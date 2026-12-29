package org.openmetadata.service.governance.workflows;

import static org.openmetadata.service.governance.workflows.Workflow.ENTITY_LIST_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.GLOBAL_NAMESPACE;
import static org.openmetadata.service.governance.workflows.Workflow.RELATED_ENTITY_VARIABLE;
import static org.openmetadata.service.governance.workflows.WorkflowVariableHandler.getNamespacedVariableName;

import java.util.List;
import org.flowable.bpmn.model.FlowableListener;
import org.flowable.engine.delegate.DelegateExecution;
import org.flowable.engine.delegate.JavaDelegate;
import org.flowable.engine.impl.persistence.entity.ExecutionEntity;
import org.openmetadata.service.governance.workflows.flowable.builders.FlowableListenerBuilder;

/**
 * Narrows the batch of a main process started for one entity to that entity.
 *
 * <p>A trigger that runs its main workflow once per entity starts one process per entity of the
 * fetched batch and hands each the whole batch in {@code global_entityList}. A run already in that
 * loop when its workflow is redeployed to run once per batch, as on the first start after an
 * upgrade, still starts per entity but calls the latest main process, whose nodes read that list.
 * Without this listener each of those processes would handle the whole batch. With it, each handles
 * its own {@code relatedEntity} as a batch of one, through the same nodes and edges.
 */
public class PerEntityRunListener implements JavaDelegate {

  // Set by Flowable on the multi-instance root of a call activity: how many processes it starts.
  private static final String NUMBER_OF_INSTANCES = "nrOfInstances";

  @Override
  public void execute(DelegateExecution execution) {
    if (isStartedOncePerEntity(execution)) {
      Object relatedEntity =
          execution.getVariable(
              getNamespacedVariableName(GLOBAL_NAMESPACE, RELATED_ENTITY_VARIABLE));
      execution.setVariable(
          getNamespacedVariableName(GLOBAL_NAMESPACE, ENTITY_LIST_VARIABLE),
          relatedEntity == null ? List.of() : List.of(relatedEntity));
    }
  }

  /** Start listener to attach to a main process whose nodes handle a batch. */
  public static FlowableListener startListener() {
    return new FlowableListenerBuilder()
        .event("start")
        .implementation(PerEntityRunListener.class.getName())
        .build();
  }

  static boolean isStartedOncePerEntity(DelegateExecution execution) {
    // Flowable hands delegates the DelegateExecution interface; its engine implementation is
    // ExecutionEntity, the only type that exposes the call activity's execution that started this
    // process.
    boolean oncePerEntity = false;
    if (execution instanceof ExecutionEntity entity
        && entity.getProcessInstance().getSuperExecution() != null) {
      Object instances =
          entity.getProcessInstance().getSuperExecution().getVariable(NUMBER_OF_INSTANCES);
      // Flowable stores nrOfInstances as an untyped process variable holding an Integer.
      oncePerEntity = instances instanceof Integer count && count > 1;
    }
    return oncePerEntity;
  }
}
