package org.openmetadata.mcp.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.openmetadata.mcp.tools.BusinessProcessOutline.DocumentInfo;
import org.openmetadata.mcp.tools.BusinessProcessOutline.Link;
import org.openmetadata.mcp.tools.BusinessProcessOutline.Next;
import org.openmetadata.mcp.tools.BusinessProcessOutline.Options;
import org.openmetadata.mcp.tools.BusinessProcessOutline.Outline;
import org.openmetadata.mcp.tools.BusinessProcessOutline.OutlineLane;
import org.openmetadata.mcp.tools.BusinessProcessOutline.OutlineProcess;
import org.openmetadata.mcp.tools.BusinessProcessOutline.Step;
import org.openmetadata.mcp.util.McpResponseTrim;
import org.openmetadata.service.businessprocess.BpmnDocumentReader;
import org.openmetadata.service.businessprocess.BpmnDocumentReader.Parsed;
import org.openmetadata.service.businessprocess.BpmnGraph;

class BusinessProcessOutlineTest {
  private static final String FQN = "order_to_cash";
  private static final DocumentInfo DOCUMENT = new DocumentInfo("9f2c41d0", 100, 1, "Tool", true);
  private static final long DEFAULT_CAP = 100_000;
  private static final long MINIMUM_CAP = 25_000;
  private static final Options ALL = new Options(null, null, 2, true);

  /** Two pools, two lanes, one data store read and written, a call, and a message flow. */
  private static final String ORDER_TO_CASH =
      """
      <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"
          xmlns:om="https://open-metadata.org/schema/bpmn" targetNamespace="http://example.com"
          id="defs">
        <collaboration id="collab">
          <participant id="shop" name="Shop" processRef="p"/>
          <participant id="bank" name="Bank" processRef="q"/>
          <messageFlow id="m1" name="Ask bank" sourceRef="credit" targetRef="authorize"/>
        </collaboration>
        <dataStore id="ordersStore" name="Orders"/>
        <process id="p" name="Order to cash">
          <laneSet id="lanes">
            <lane id="sales" name="Sales">
              <flowNodeRef>create</flowNodeRef>
              <flowNodeRef>credit</flowNodeRef>
            </lane>
            <lane id="ops" name="Operations">
              <flowNodeRef>ship</flowNodeRef>
              <flowNodeRef>bill</flowNodeRef>
            </lane>
          </laneSet>
          <startEvent id="start"/>
          <userTask id="create" name="Create order">
            <documentation>Take the order.</documentation>
            <extensionElements>
              <om:property name="performer" value="Sales rep"/>
              <om:property name="targetTime" value="PT4H"/>
            </extensionElements>
            <dataOutputAssociation><targetRef>ordersRef</targetRef></dataOutputAssociation>
          </userTask>
          <exclusiveGateway id="credit" name="Credit OK?" default="toShip"/>
          <serviceTask id="ship" name="Ship">
            <dataInputAssociation><sourceRef>ordersRef</sourceRef></dataInputAssociation>
          </serviceTask>
          <callActivity id="bill" name="Bill customer" calledElement="billing"/>
          <endEvent id="end"/>
          <dataStoreReference id="ordersRef" name="Orders" dataStoreRef="ordersStore"/>
          <sequenceFlow id="f1" sourceRef="start" targetRef="create"/>
          <sequenceFlow id="f2" sourceRef="create" targetRef="credit"/>
          <sequenceFlow id="toShip" name="Yes" sourceRef="credit" targetRef="ship"/>
          <sequenceFlow id="toEnd" sourceRef="credit" targetRef="end">
            <conditionExpression>rejected</conditionExpression>
          </sequenceFlow>
          <sequenceFlow id="f5" sourceRef="ship" targetRef="bill"/>
          <sequenceFlow id="f6" sourceRef="bill" targetRef="end"/>
        </process>
        <process id="q" name="Bank">
          <startEvent id="qs"/>
          <task id="authorize" name="Authorize"/>
          <endEvent id="qe"/>
          <sequenceFlow id="g1" sourceRef="qs" targetRef="authorize"/>
          <sequenceFlow id="g2" sourceRef="authorize" targetRef="qe"/>
        </process>
      </definitions>
      """;

  private static final List<Link> ORDER_LINKS =
      List.of(
          new Link("ordersStore", "table", "shop.public.orders", false),
          new Link("sales", "team", "Sales", false),
          new Link("bank", "team", "BankOps", false),
          new Link("authorize", "pipeline", "bank.authorize", false),
          new Link("bill", "businessProcess", "billing", false));

  private static BpmnGraph graph(String xml) {
    return switch (BpmnDocumentReader.read(xml.getBytes(StandardCharsets.UTF_8))) {
      case Parsed parsed -> parsed.graph();
      case BpmnDocumentReader.Rejected rejected -> throw new AssertionError(
          String.join("; ", rejected.errors()));
    };
  }

  private static byte[] fixture(String name) throws IOException {
    try (var stream = BusinessProcessOutlineTest.class.getResourceAsStream("/bpmn/miwg/" + name)) {
      return stream.readAllBytes();
    }
  }

  private static BpmnGraph miwg(String name) throws IOException {
    return switch (BpmnDocumentReader.read(fixture(name))) {
      case Parsed parsed -> parsed.graph();
      case BpmnDocumentReader.Rejected rejected -> throw new AssertionError(
          String.join("; ", rejected.errors()));
    };
  }

  private static List<String> names(Outline outline) {
    return outline.processes().stream()
        .flatMap(process -> process.steps().stream())
        .map(Step::name)
        .filter(name -> name != null)
        .toList();
  }

  private static Step step(Outline outline, String id) {
    return outline.processes().stream()
        .flatMap(process -> process.steps().stream())
        .filter(step -> step.id().equals(id))
        .findFirst()
        .orElseThrow();
  }

  @Test
  void outlineCarriesLanesStepsLinksAndFlows() {
    Outline outline = BusinessProcessOutline.of(graph(ORDER_TO_CASH), ORDER_LINKS, ALL);

    OutlineProcess shop = outline.processes().get(0);
    assertEquals("p", shop.id());
    assertEquals("Order to cash", shop.name());
    assertEquals(List.of("team:BankOps"), outline.processes().get(1).performedBy());
    assertEquals(
        List.of(
            new OutlineLane("sales", "Sales", null, List.of("team:Sales")),
            new OutlineLane("ops", "Operations", null, List.of())),
        shop.lanes());
    assertEquals(
        List.of(
            new Step(
                "create",
                "userTask",
                null,
                "Create order",
                "sales",
                null,
                null,
                null,
                "Sales rep",
                "PT4H",
                "Take the order.",
                List.of(),
                List.of("table:shop.public.orders"),
                List.of(),
                List.of(),
                List.of(new Next("credit", null, null, null, null))),
            new Step(
                "credit",
                "exclusiveGateway",
                null,
                "Credit OK?",
                "sales",
                null,
                null,
                null,
                null,
                null,
                null,
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(
                    new Next("ship", "Yes", null, true, null),
                    new Next("end", null, "rejected", null, null),
                    new Next("authorize", "Ask bank", null, null, true))),
            new Step(
                "ship",
                "serviceTask",
                null,
                "Ship",
                "ops",
                null,
                null,
                null,
                null,
                null,
                null,
                List.of("table:shop.public.orders"),
                List.of(),
                List.of(),
                List.of(),
                List.of(new Next("bill", null, null, null, null))),
            new Step(
                "bill",
                "callActivity",
                null,
                "Bill customer",
                "ops",
                null,
                null,
                "billing",
                null,
                null,
                null,
                List.of(),
                List.of(),
                List.of(),
                List.of("businessProcess:billing"),
                List.of(new Next("end", null, null, null, null)))),
        shop.steps().stream()
            .filter(step -> !List.of("start", "end").contains(step.id()))
            .toList());
    assertEquals(List.of("pipeline:bank.authorize"), step(outline, "authorize").runs());
  }

  @Test
  void aLinkOnTheReferenceReachesTheSameSteps() {
    List<Link> onTheReference =
        List.of(new Link("ordersRef", "table", "shop.public.orders", false));

    Outline outline = BusinessProcessOutline.of(graph(ORDER_TO_CASH), onTheReference, ALL);

    assertEquals(List.of("table:shop.public.orders"), step(outline, "create").writes());
    assertEquals(List.of("table:shop.public.orders"), step(outline, "ship").reads());
  }

  @Test
  void processIdKeepsOneProcess() {
    Outline outline =
        BusinessProcessOutline.of(
            graph(ORDER_TO_CASH), ORDER_LINKS, new Options("q", null, 2, true));

    assertEquals(List.of("q"), outline.processes().stream().map(OutlineProcess::id).toList());
    assertEquals(List.of("Authorize"), names(outline));
  }

  @Test
  void anUnknownProcessIdNamesTheOnesTheDocumentHas() {
    IllegalArgumentException refused =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                BusinessProcessOutline.of(
                    graph(ORDER_TO_CASH), ORDER_LINKS, new Options("zzz", null, 2, true)));

    assertEquals("Unknown processId 'zzz'. This document has: p, q", refused.getMessage());
  }

  @Test
  void focusOnAStepKeepsTheStepsWithinTheHops() throws IOException {
    BpmnGraph chain = miwg("A.1.0.bpmn");
    String task2 = "_820c21c0-45f3-473b-813f-06381cc637cd";

    assertEquals(
        List.of("Task 2"),
        names(BusinessProcessOutline.of(chain, List.of(), new Options(null, task2, 0, true))));
    assertEquals(
        List.of("Task 1", "Task 2", "Task 3"),
        names(BusinessProcessOutline.of(chain, List.of(), new Options(null, task2, 1, true))));
    assertEquals(
        List.of("Start Event", "Task 1", "Task 2", "Task 3", "End Event"),
        names(BusinessProcessOutline.of(chain, List.of(), new Options(null, task2, 2, true))));
  }

  @Test
  void focusOnALinkedEntityStartsFromTheStepsThatUseIt() {
    Outline atTheTable =
        BusinessProcessOutline.of(
            graph(ORDER_TO_CASH), ORDER_LINKS, new Options(null, "shop.public.orders", 0, true));
    Outline aroundTheTable =
        BusinessProcessOutline.of(
            graph(ORDER_TO_CASH),
            ORDER_LINKS,
            new Options(null, "table:shop.public.orders", 1, true));

    assertEquals(List.of("Create order", "Ship"), names(atTheTable));
    assertEquals(
        List.of("Create order", "Credit OK?", "Ship", "Bill customer"), names(aroundTheTable));
    assertEquals(
        List.of(
            new OutlineLane("sales", "Sales", null, List.of("team:Sales")),
            new OutlineLane("ops", "Operations", null, List.of())),
        aroundTheTable.processes().get(0).lanes());
  }

  @Test
  void focusOnALaneStartsFromEveryStepInIt() {
    Outline outline =
        BusinessProcessOutline.of(
            graph(ORDER_TO_CASH), ORDER_LINKS, new Options(null, "ops", 0, true));

    assertEquals(List.of("Ship", "Bill customer"), names(outline));
  }

  @Test
  void focusOnAnEntityTheCallerCannotViewAnswersAsIfNothingLinksToIt() {
    List<Link> visibleOnly =
        ORDER_LINKS.stream().filter(link -> !link.type().equals("table")).toList();
    Options options = new Options(null, "shop.public.orders", 2, true);

    Outline outline = BusinessProcessOutline.of(graph(ORDER_TO_CASH), visibleOnly, options);
    Map<String, Object> answer =
        BusinessProcessOutline.answer(FQN, DOCUMENT, outline, 1, DEFAULT_CAP, options);

    assertEquals(List.of(), answer.get("processes"));
    assertEquals(1, answer.get("hiddenLinks"));
    assertEquals(
        "Nothing in this business process matches focus 'shop.public.orders': it is neither an"
            + " element id nor an entity linked to a step.",
        answer.get("message"));
  }

  @Test
  void documentationIsCutAndCanBeLeftOut() {
    String longText = "x".repeat(900);
    BpmnGraph documented =
        graph(
            ORDER_TO_CASH.replace(
                "<documentation>Take the order.</documentation>",
                "<documentation>" + longText + "</documentation>"));

    Outline with = BusinessProcessOutline.of(documented, List.of(), ALL);
    Outline without =
        BusinessProcessOutline.of(documented, List.of(), new Options(null, null, 2, false));

    assertEquals("x".repeat(500) + "...", step(with, "create").documentation());
    assertNull(step(without, "create").documentation());
  }

  @Test
  void theLargestReferenceOutlineFitsUnderTheMinimumCap() throws IOException {
    Outline outline = BusinessProcessOutline.of(miwg("B.2.0.bpmn"), List.of(), ALL);

    Map<String, Object> answer =
        BusinessProcessOutline.answer(FQN, DOCUMENT, outline, 0, MINIMUM_CAP, ALL);

    int size = McpResponseTrim.serializedLength(answer);
    assertTrue(size < MINIMUM_CAP, "outline is " + size + " characters");
    assertFalse(answer.containsKey("truncated"));
    assertEquals(
        94, outline.processes().stream().mapToInt(process -> process.steps().size()).sum());
  }

  @Test
  void anOutlineThatCannotFitListsTheProcessesWithTheirStepCounts() throws IOException {
    Outline outline = BusinessProcessOutline.of(miwg("B.2.0.bpmn"), List.of(), ALL);

    Map<String, Object> answer =
        BusinessProcessOutline.answer(FQN, DOCUMENT, outline, 2, 3_000, ALL);

    assertEquals(Boolean.TRUE, answer.get("truncated"));
    assertEquals(2, answer.get("hiddenLinks"));
    assertEquals(
        List.of(
            Map.of("id", "Process_ba16239e-181e-4b9f-bc5b-0bb2ee973450", "stepCount", 8),
            Map.of("id", "WFP-6-1", "name", "Participant", "stepCount", 24),
            Map.of("id", "WFP-6-2", "name", "Pool", "stepCount", 59),
            Map.of("id", "WFP-0-", "stepCount", 3)),
        answer.get("processes"));
    assertEquals(
        "The outline does not fit the response limit of 3000 characters, so only each process and"
            + " its step count are listed. Call again with 'processId' to read one process, or"
            + " with 'focus' (an element id or the FQN of a linked entity) and 'hops' to read the"
            + " steps around it.",
        answer.get("message"));
  }

  @Test
  void bpmnReturnsTheDocumentWhole() throws IOException {
    byte[] bytes = fixture("A.1.0.bpmn");
    String xml = new String(bytes, StandardCharsets.ISO_8859_1);

    Map<String, Object> answer = BusinessProcessOutline.bpmn(FQN, DOCUMENT, xml, DEFAULT_CAP);

    assertEquals(xml, answer.get("xml"));
    assertEquals("bpmn", answer.get("format"));
  }

  @Test
  void bpmnAboveTheCapIsRefusedNotCut() throws IOException {
    String xml = new String(fixture("B.2.0.bpmn"), StandardCharsets.UTF_8);

    IllegalArgumentException refused =
        assertThrows(
            IllegalArgumentException.class,
            () -> BusinessProcessOutline.bpmn(FQN, DOCUMENT, xml, MINIMUM_CAP));

    assertTrue(
        refused.getMessage().contains("over the response limit of 25000"), refused.getMessage());
    assertTrue(
        refused.getMessage().contains("Use format 'outline', with 'processId', or with 'focus'"));
  }
}
