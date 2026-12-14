package org.openmetadata.service.governance.workflows.trigger;

import java.util.List;
import java.util.stream.Stream;
import org.flowable.bpmn.model.BpmnModel;
import org.flowable.bpmn.model.Event;
import org.flowable.bpmn.model.SignalEventDefinition;
import org.flowable.bpmn.model.StartEvent;
import org.openmetadata.service.governance.workflows.Workflow;

/**
 * Workflows start from change events through their trigger's start subscriptions only, which the
 * trigger index knows. A run that waited on a signal would be reached by no one, so a workflow
 * whose processes wait on a signal anywhere but at a start event is refused. A message or a timer
 * wait is not a signal wait.
 */
public final class SignalWaits {
  private SignalWaits() {}

  /** The ids of the events of the workflow that wait on a signal inside a run. */
  public static List<String> inRun(Workflow workflow) {
    return inModels(
        List.of(workflow.getMainWorkflow().getModel(), workflow.getTriggerWorkflow().getModel()));
  }

  static List<String> inModels(List<BpmnModel> models) {
    return models.stream().flatMap(SignalWaits::signalWaits).toList();
  }

  private static Stream<String> signalWaits(BpmnModel model) {
    return model.getProcesses().stream()
        .flatMap(process -> process.findFlowElementsOfType(Event.class, true).stream())
        .filter(event -> !(event instanceof StartEvent))
        .filter(
            event ->
                event.getEventDefinitions().stream()
                    .anyMatch(SignalEventDefinition.class::isInstance))
        .map(Event::getId);
  }
}
