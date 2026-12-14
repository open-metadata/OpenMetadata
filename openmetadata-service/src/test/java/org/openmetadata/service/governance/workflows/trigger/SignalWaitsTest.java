package org.openmetadata.service.governance.workflows.trigger;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.stream.Stream;
import org.flowable.bpmn.model.BpmnModel;
import org.flowable.bpmn.model.EventDefinition;
import org.flowable.bpmn.model.IntermediateCatchEvent;
import org.flowable.bpmn.model.MessageEventDefinition;
import org.flowable.bpmn.model.Process;
import org.flowable.bpmn.model.SignalEventDefinition;
import org.flowable.bpmn.model.StartEvent;
import org.flowable.bpmn.model.SubProcess;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.service.governance.workflows.Workflow;

/** A workflow may subscribe to a signal only at its start; any other signal wait is found. */
class SignalWaitsTest {

  @ParameterizedTest(name = "{0}")
  @MethodSource("seeded")
  void noSeededWorkflowWaitsOnASignalInsideARun(String name, WorkflowDefinition definition) {
    assertEquals(List.of(), SignalWaits.inRun(new Workflow(definition)), name);
  }

  static Stream<Arguments> seeded() {
    return SeededWorkflows.all().stream()
        .map(definition -> Arguments.of(definition.getName(), definition));
  }

  @Test
  void aSignalWaitInsideASubprocessIsFoundAndStartsAndMessagesAreNot() {
    Process process = new Process();
    process.setId("p");
    StartEvent start = new StartEvent();
    start.setId("start");
    start.addEventDefinition(new SignalEventDefinition());
    process.addFlowElement(start);
    process.addFlowElement(catchEvent("waitsOnMessage", new MessageEventDefinition()));
    SubProcess sub = new SubProcess();
    sub.setId("sub");
    sub.addFlowElement(catchEvent("waitsOnSignal", new SignalEventDefinition()));
    process.addFlowElement(sub);
    BpmnModel model = new BpmnModel();
    model.addProcess(process);

    assertEquals(List.of("waitsOnSignal"), SignalWaits.inModels(List.of(model)));
  }

  private static IntermediateCatchEvent catchEvent(String id, EventDefinition definition) {
    IntermediateCatchEvent event = new IntermediateCatchEvent();
    event.setId(id);
    event.addEventDefinition(definition);
    return event;
  }
}
