package org.openmetadata.service.governance.workflows;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.List;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamException;
import org.flowable.bpmn.converter.BpmnXMLConverter;
import org.flowable.bpmn.model.FlowElement;
import org.flowable.bpmn.model.FlowElementsContainer;
import org.flowable.bpmn.model.SequenceFlow;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.governance.workflows.WorkflowHandler.WorkflowBpmn;

/**
 * Flowable records a sequence flow without an id under {@code _flow_<source>__<target>} in a 255
 * character column. A long workflow name must not push that past the column.
 */
class WorkflowSequenceFlowIdTest {
  private static final String WORKFLOW =
      """
      {"name":"%1$s","fullyQualifiedName":"%1$s",
       "trigger":{"type":"eventBasedEntity",
                  "config":{"entityTypes":["domain"],"events":["Created"],"filter":{"domain":"{}"}},
                  "output":["relatedEntity","updatedBy"]},
       "nodes":[{"type":"startEvent","subType":"startEvent","name":"start"},
                {"type":"automatedTask","subType":"setEntityAttributeTask","name":"setDraft",
                 "config":{"fieldName":"status","fieldValue":"Draft"},
                 "inputNamespaceMap":{"relatedEntity":"global","updatedBy":"global"}},
                {"type":"endEvent","subType":"endEvent","name":"end"}],
       "edges":[{"from":"start","to":"setDraft"},{"from":"setDraft","to":"end"}],
       "config":{"storeStageStatus":false}}
      """;

  @Test
  void aLongWorkflowNameRecordsEveryFlowWithinTheColumn() throws XMLStreamException {
    final List<SequenceFlow> flows = deployedFlows("w".repeat(140));

    flows.forEach(flow -> assertTrue(recordedId(flow).length() <= 255, recordedId(flow)));
    assertTrue(flows.stream().anyMatch(flow -> flow.getId() != null));
    assertEquals(
        flows.size(),
        flows.stream().map(WorkflowSequenceFlowIdTest::recordedId).distinct().count());
  }

  @Test
  void aWorkflowWhoseFlowsFitBuildsItsFlowsWithoutIds() throws XMLStreamException {
    final List<SequenceFlow> flows = deployedFlows("shortName");

    assertFalse(flows.isEmpty());
    flows.forEach(flow -> assertNull(flow.getId()));
  }

  private static List<SequenceFlow> deployedFlows(String name) throws XMLStreamException {
    final WorkflowBpmn bpmn =
        WorkflowHandler.toBpmn(
            new Workflow(JsonUtils.readValue(WORKFLOW.formatted(name), WorkflowDefinition.class)));
    final List<SequenceFlow> flows = new ArrayList<>();
    for (final byte[] document : List.of(bpmn.main(), bpmn.trigger())) {
      new BpmnXMLConverter()
          .convertToBpmnModel(
              XMLInputFactory.newInstance()
                  .createXMLStreamReader(new ByteArrayInputStream(document)))
          .getProcesses()
          .forEach(process -> collectFlows(process, flows));
    }
    return flows;
  }

  private static void collectFlows(FlowElementsContainer container, List<SequenceFlow> flows) {
    for (final FlowElement element : container.getFlowElements()) {
      if (element instanceof SequenceFlow flow) {
        flows.add(flow);
      }
      if (element instanceof FlowElementsContainer nested) {
        collectFlows(nested, flows);
      }
    }
  }

  /** The activity id Flowable records for the flow. */
  private static String recordedId(SequenceFlow flow) {
    return flow.getId() != null
        ? flow.getId()
        : "_flow_%s__%s".formatted(flow.getSourceRef(), flow.getTargetRef());
  }
}
