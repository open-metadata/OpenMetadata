package org.openmetadata.service.businessprocess;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.openmetadata.service.businessprocess.BpmnTestDocuments.definitions;
import static org.openmetadata.service.businessprocess.BpmnTestDocuments.graph;
import static org.openmetadata.service.businessprocess.BpmnTestDocuments.parse;

import org.junit.jupiter.api.Test;
import org.openmetadata.schema.type.BusinessProcessDocumentChanges;

class BpmnGraphDiffTest {
  private static final String FLOWS =
      "<sequenceFlow id=\"f1\" sourceRef=\"s\" targetRef=\"t\"/>"
          + "<sequenceFlow id=\"f2\" sourceRef=\"t\" targetRef=\"e\"/>";
  private static final String ORDER =
      "<startEvent id=\"s\"/><task id=\"t\" name=\"Check order\"/><endEvent id=\"e\"/>" + FLOWS;

  private static BusinessProcessDocumentChanges changes(
      int elementsAdded,
      int elementsRemoved,
      int elementsChanged,
      int flowsAdded,
      int flowsRemoved,
      int flowsChanged) {
    return new BusinessProcessDocumentChanges()
        .withElementsAdded(elementsAdded)
        .withElementsRemoved(elementsRemoved)
        .withElementsChanged(elementsChanged)
        .withFlowsAdded(flowsAdded)
        .withFlowsRemoved(flowsRemoved)
        .withFlowsChanged(flowsChanged);
  }

  private static BusinessProcessDocumentChanges diff(String before, String after) {
    return BpmnGraphDiff.changes(graph(before), graph(after));
  }

  @Test
  void theFirstDocumentAddsEverythingItHolds() {
    assertEquals(changes(3, 0, 0, 2, 0, 0), BpmnGraphDiff.changes(BpmnGraph.EMPTY, graph(ORDER)));
  }

  @Test
  void theSameDocumentChangesNothing() {
    assertEquals(changes(0, 0, 0, 0, 0, 0), diff(ORDER, ORDER));
  }

  @Test
  void aKnownEditIsCountedByKind() {
    String edited =
        "<startEvent id=\"s\"/><task id=\"t\" name=\"Check the order\"/>"
            + "<userTask id=\"approve\"/><endEvent id=\"done\"/>"
            + "<sequenceFlow id=\"f1\" sourceRef=\"s\" targetRef=\"t\"/>"
            + "<sequenceFlow id=\"f2\" sourceRef=\"t\" targetRef=\"approve\"/>"
            + "<sequenceFlow id=\"f3\" sourceRef=\"approve\" targetRef=\"done\"/>";

    assertEquals(changes(2, 1, 1, 1, 0, 1), diff(ORDER, edited));
    assertEquals(changes(1, 2, 1, 0, 1, 1), diff(edited, ORDER));
  }

  @Test
  void anElementChangesWithItsKindLaneDocumentationOrProperties() {
    String lane = "<laneSet id=\"ls\"><lane id=\"L\"><flowNodeRef>t</flowNodeRef></lane></laneSet>";

    assertEquals(
        changes(0, 0, 1, 0, 0, 0),
        diff(
            ORDER,
            ORDER.replace(
                "<task id=\"t\" name=\"Check order\"/>",
                "<userTask id=\"t\" name=\"Check order\"/>")));
    assertEquals(changes(1, 0, 1, 0, 0, 0), diff(ORDER, lane + ORDER));
    assertEquals(
        changes(0, 0, 1, 0, 0, 0),
        diff(
            ORDER,
            ORDER.replace(
                "<task id=\"t\" name=\"Check order\"/>",
                "<task id=\"t\" name=\"Check order\"><documentation>Why</documentation></task>")));
    assertEquals(
        changes(0, 0, 1, 0, 0, 0),
        diff(
            ORDER,
            ORDER.replace(
                "<task id=\"t\" name=\"Check order\"/>",
                "<task id=\"t\" name=\"Check order\"><extensionElements>"
                    + "<om:property name=\"performer\" value=\"Finance\"/></extensionElements></task>")));
  }

  @Test
  void anEventChangesWithItsTrigger() {
    assertEquals(
        changes(0, 0, 1, 0, 0, 0),
        diff(
            ORDER,
            ORDER.replace(
                "<startEvent id=\"s\"/>",
                "<startEvent id=\"s\"><timerEventDefinition/></startEvent>")));
  }

  @Test
  void aFlowChangesWithItsConditionItsDefaultMarkerOrItsEnds() {
    String gateway =
        "<startEvent id=\"s\"/><exclusiveGateway id=\"g\"/><endEvent id=\"e\"/><endEvent id=\"x\"/>"
            + "<sequenceFlow id=\"in\" sourceRef=\"s\" targetRef=\"g\"/>"
            + "<sequenceFlow id=\"a\" sourceRef=\"g\" targetRef=\"e\"/>"
            + "<sequenceFlow id=\"b\" sourceRef=\"g\" targetRef=\"x\"/>";

    assertEquals(
        changes(0, 0, 0, 0, 0, 1),
        diff(
            gateway,
            gateway.replace(
                "<sequenceFlow id=\"a\" sourceRef=\"g\" targetRef=\"e\"/>",
                "<sequenceFlow id=\"a\" sourceRef=\"g\" targetRef=\"e\">"
                    + "<conditionExpression>ok</conditionExpression></sequenceFlow>")));
    assertEquals(
        changes(0, 0, 0, 0, 0, 1),
        diff(
            gateway,
            gateway.replace(
                "<exclusiveGateway id=\"g\"/>", "<exclusiveGateway id=\"g\" default=\"b\"/>")));
    assertEquals(
        changes(0, 0, 0, 0, 0, 1),
        diff(
            gateway,
            gateway.replace(
                "<sequenceFlow id=\"b\" sourceRef=\"g\" targetRef=\"x\"/>",
                "<sequenceFlow id=\"b\" sourceRef=\"g\" targetRef=\"e\"/>")));
  }

  @Test
  void aDataObjectDrawnThroughItsReferenceIsOneElementAndAMessageFlowIsAFlow() {
    String withData =
        ORDER
            + "<dataObject id=\"orders\"/><dataObjectReference id=\"ordersRef\" dataObjectRef=\"orders\"/>"
            + "<dataStoreReference id=\"warehouse\" name=\"Warehouse\"/>";

    assertEquals(changes(2, 0, 0, 0, 0, 0), diff(ORDER, withData));
    assertEquals(
        changes(2, 0, 0, 1, 0, 0),
        BpmnGraphDiff.changes(
            graph(ORDER),
            parse(
                    definitions(
                        "<collaboration id=\"c\"><participant id=\"buyer\" processRef=\"p\"/>"
                            + "<participant id=\"seller\"/>"
                            + "<messageFlow id=\"m\" sourceRef=\"t\" targetRef=\"seller\"/></collaboration>"
                            + "<process id=\"p\">"
                            + ORDER
                            + "</process>"))
                .graph()));
  }

  @Test
  void movingAnElementOnTheCanvasIsNotAChange() {
    String shape =
        "<bpmndi:BPMNDiagram xmlns:bpmndi=\"http://www.omg.org/spec/BPMN/20100524/DI\""
            + " xmlns:dc=\"http://www.omg.org/spec/DD/20100524/DC\" id=\"dg\">"
            + "<bpmndi:BPMNPlane id=\"pl\" bpmnElement=\"p\"><bpmndi:BPMNShape id=\"sh\" bpmnElement=\"t\">"
            + "<dc:Bounds x=\"%d\" y=\"80\" width=\"100\" height=\"80\"/></bpmndi:BPMNShape>"
            + "</bpmndi:BPMNPlane></bpmndi:BPMNDiagram>";
    String process = "<process id=\"p\">" + ORDER + "</process>";

    assertEquals(
        changes(0, 0, 0, 0, 0, 0),
        BpmnGraphDiff.changes(
            parse(definitions(process + shape.formatted(100))).graph(),
            parse(definitions(process + shape.formatted(420))).graph()));
  }

  @Test
  void theEventSubProcessAndCompensationFlagsAreChangesOfTheElement() {
    String plain = "<startEvent id=\"s\"/><subProcess id=\"x\"/><serviceTask id=\"y\"/>";
    assertEquals(
        changes(0, 0, 1, 0, 0, 0),
        diff(
            plain,
            plain.replace(
                "<subProcess id=\"x\"/>", "<subProcess id=\"x\" triggeredByEvent=\"true\"/>")));
    assertEquals(
        changes(0, 0, 1, 0, 0, 0),
        diff(
            plain,
            plain.replace(
                "<serviceTask id=\"y\"/>", "<serviceTask id=\"y\" isForCompensation=\"true\"/>")));
  }
}
