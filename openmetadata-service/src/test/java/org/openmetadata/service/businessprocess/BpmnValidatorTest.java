package org.openmetadata.service.businessprocess;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.openmetadata.service.businessprocess.BpmnTestDocuments.graph;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.schema.type.BusinessProcessElementLink;
import org.openmetadata.schema.type.BusinessProcessIssue;
import org.openmetadata.schema.type.BusinessProcessIssue.Code;
import org.openmetadata.schema.type.BusinessProcessIssue.Severity;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.service.businessprocess.BpmnDocumentReader.Parsed;

class BpmnValidatorTest {
  private static final String START_TO_END =
      "<startEvent id=\"s\"/><task id=\"t\"/><endEvent id=\"e\"/>"
          + "<sequenceFlow id=\"f1\" sourceRef=\"s\" targetRef=\"t\"/>"
          + "<sequenceFlow id=\"f2\" sourceRef=\"t\" targetRef=\"e\"/>";

  private static BusinessProcessIssue issue(
      Severity severity, Code code, String elementId, String message) {
    return new BusinessProcessIssue()
        .withSeverity(severity)
        .withCode(code)
        .withElementId(elementId)
        .withMessage(message);
  }

  private static List<BusinessProcessIssue> issuesOf(String processBody) {
    return BpmnValidator.issues(graph(processBody), List.of());
  }

  private static BusinessProcessElementLink link(String elementId) {
    return new BusinessProcessElementLink()
        .withElementId(elementId)
        .withEntity(new EntityReference().withId(UUID.randomUUID()).withType("table"));
  }

  @Test
  void aProcessFromStartToEndHasNoIssues() {
    assertEquals(List.of(), issuesOf(START_TO_END));
    assertEquals(List.of(), BpmnValidator.errors(issuesOf(START_TO_END)));
  }

  @Test
  void anEmptyProcessOnlyLacksItsStartEvent() {
    List<BusinessProcessIssue> issues = issuesOf("");

    assertEquals(
        List.of(issue(Severity.ERROR, Code.NO_START_EVENT, null, "The process has no start event")),
        issues);
    assertEquals(List.of("The process has no start event"), BpmnValidator.errors(issues));
  }

  @Test
  void aNodeNoFlowReachesIsAnErrorAndOneNoFlowLeavesIsAWarning() {
    assertEquals(
        List.of(
            issue(
                Severity.ERROR,
                Code.NO_INCOMING_FLOW,
                "lost",
                "Element 'lost' has no incoming sequence flow"),
            issue(
                Severity.WARNING,
                Code.NO_OUTGOING_FLOW,
                "lost",
                "Element 'lost' has no outgoing sequence flow")),
        issuesOf(START_TO_END + "<task id=\"lost\"/>"));
  }

  @Test
  void aProcessWithoutStartOrEndEventNamesBoth() {
    assertEquals(
        List.of(
            issue(Severity.ERROR, Code.NO_START_EVENT, null, "The process has no start event"),
            issue(
                Severity.ERROR,
                Code.NO_INCOMING_FLOW,
                "a",
                "Element 'a' has no incoming sequence flow"),
            issue(Severity.WARNING, Code.NO_END_EVENT, null, "The process has no end event"),
            issue(
                Severity.WARNING,
                Code.NO_OUTGOING_FLOW,
                "b",
                "Element 'b' has no outgoing sequence flow")),
        issuesOf(
            "<task id=\"a\"/><task id=\"b\"/><sequenceFlow id=\"f\" sourceRef=\"a\" targetRef=\"b\"/>"));
  }

  @Test
  void startAndBoundaryEventsNeedNoIncomingFlowAndEndEventsNoOutgoingFlow() {
    assertEquals(
        List.of(),
        issuesOf(
            START_TO_END
                + "<boundaryEvent id=\"late\" attachedToRef=\"t\"><timerEventDefinition/></boundaryEvent>"
                + "<endEvent id=\"escalated\"/>"
                + "<sequenceFlow id=\"f3\" sourceRef=\"late\" targetRef=\"escalated\"/>"));
  }

  @Test
  void aMessageFlowIsNotASequenceFlow() {
    assertEquals(
        List.of(
            issue(
                Severity.ERROR,
                Code.NO_INCOMING_FLOW,
                "t",
                "Element 't' has no incoming sequence flow"),
            issue(
                Severity.WARNING,
                Code.NO_OUTGOING_FLOW,
                "s",
                "Element 's' has no outgoing sequence flow")),
        issuesOf(
            "<startEvent id=\"s\"/><task id=\"t\"/><endEvent id=\"e\"/>"
                + "<messageFlow id=\"m\" sourceRef=\"s\" targetRef=\"t\"/>"
                + "<sequenceFlow id=\"f\" sourceRef=\"t\" targetRef=\"e\"/>"));
  }

  @Test
  void anExclusiveGatewayCountsItsBranchesWithoutACondition() {
    String gateway =
        "<startEvent id=\"s\"/><exclusiveGateway id=\"g\" default=\"otherwise\"/>"
            + "<endEvent id=\"e\"/>"
            + "<sequenceFlow id=\"in\" sourceRef=\"s\" targetRef=\"g\"/>"
            + "<sequenceFlow id=\"otherwise\" sourceRef=\"g\" targetRef=\"e\"/>"
            + "<sequenceFlow id=\"yes\" sourceRef=\"g\" targetRef=\"e\">"
            + "<conditionExpression>amount &gt; 10</conditionExpression></sequenceFlow>";

    assertEquals(List.of(), issuesOf(gateway));
    assertEquals(
        List.of(
            issue(
                Severity.WARNING,
                Code.MISSING_CONDITION,
                "g",
                "Exclusive gateway 'g' has 2 outgoing flows without a condition")),
        issuesOf(
            gateway
                + "<sequenceFlow id=\"no\" sourceRef=\"g\" targetRef=\"e\"/>"
                + "<sequenceFlow id=\"blank\" sourceRef=\"g\" targetRef=\"e\">"
                + "<conditionExpression> </conditionExpression></sequenceFlow>"));
  }

  @Test
  void aGatewayWithOneBranchOrOfAnotherKindNeedsNoCondition() {
    assertEquals(
        List.of(),
        issuesOf(
            "<startEvent id=\"s\"/><exclusiveGateway id=\"merge\"/><parallelGateway id=\"fork\"/>"
                + "<endEvent id=\"e\"/>"
                + "<sequenceFlow id=\"f1\" sourceRef=\"s\" targetRef=\"merge\"/>"
                + "<sequenceFlow id=\"f2\" sourceRef=\"merge\" targetRef=\"fork\"/>"
                + "<sequenceFlow id=\"f3\" sourceRef=\"fork\" targetRef=\"e\"/>"
                + "<sequenceFlow id=\"f4\" sourceRef=\"fork\" targetRef=\"e\"/>"));
  }

  @Test
  void aLinkToADeletedAssetAndALinkToAMissingElementAreWarningsOncePerElement() {
    List<BusinessProcessIssue> issues =
        BpmnValidator.issues(
            graph(START_TO_END),
            List.of(
                link("t"),
                link("t").withDeleted(true),
                link("t").withDeleted(true),
                link("gone").withDangling(true),
                link("both").withDangling(true).withDeleted(true)));

    assertEquals(
        List.of(
            issue(
                Severity.WARNING, Code.DELETED_ASSET, "t", "Element 't' links to a deleted asset"),
            issue(
                Severity.WARNING,
                Code.DANGLING_LINK,
                "gone",
                "A link names element 'gone', which is not in the draft"),
            issue(
                Severity.WARNING,
                Code.DELETED_ASSET,
                "both",
                "Element 'both' links to a deleted asset"),
            issue(
                Severity.WARNING,
                Code.DANGLING_LINK,
                "both",
                "A link names element 'both', which is not in the draft")),
        issues);
    assertEquals(List.of(), BpmnValidator.errors(issues));
  }

  @Test
  void errorsComeBeforeEveryWarning() {
    List<Severity> severities =
        BpmnValidator.issues(
                graph("<task id=\"a\"/><task id=\"b\"/>"), List.of(link("a").withDeleted(true)))
            .stream()
            .map(BusinessProcessIssue::getSeverity)
            .toList();

    assertEquals(
        List.of(
            Severity.ERROR,
            Severity.ERROR,
            Severity.ERROR,
            Severity.WARNING,
            Severity.WARNING,
            Severity.WARNING,
            Severity.WARNING),
        severities);
  }

  private static String incomingError(String id) {
    return "Element '%s' has no incoming sequence flow".formatted(id);
  }

  private static String outgoingWarning(String id) {
    return "Element '%s' has no outgoing sequence flow".formatted(id);
  }

  private static BusinessProcessIssue noIncoming(String id) {
    return issue(Severity.ERROR, Code.NO_INCOMING_FLOW, id, incomingError(id));
  }

  private static BusinessProcessIssue noOutgoing(String id) {
    return issue(Severity.WARNING, Code.NO_OUTGOING_FLOW, id, outgoingWarning(id));
  }

  @Test
  void aLinkCatchEventNeedsNoIncomingFlowButAPlainCatchEventDoes() {
    assertEquals(
        List.of(),
        issuesOf(
            START_TO_END
                + "<intermediateCatchEvent id=\"c\"><linkEventDefinition/></intermediateCatchEvent>"
                + "<sequenceFlow id=\"f3\" sourceRef=\"c\" targetRef=\"e\"/>"));
    assertEquals(
        List.of(noIncoming("c")),
        issuesOf(
            START_TO_END
                + "<intermediateCatchEvent id=\"c\"><timerEventDefinition/></intermediateCatchEvent>"
                + "<sequenceFlow id=\"f3\" sourceRef=\"c\" targetRef=\"e\"/>"));
  }

  @Test
  void aLinkThrowEventNeedsNoOutgoingFlowButAPlainThrowEventDoes() {
    String throwEvent = "<intermediateThrowEvent id=\"x\">%s</intermediateThrowEvent>";
    String into = "<sequenceFlow id=\"f3\" sourceRef=\"t\" targetRef=\"x\"/>";
    assertEquals(
        List.of(), issuesOf(START_TO_END + into + throwEvent.formatted("<linkEventDefinition/>")));
    assertEquals(
        List.of(noOutgoing("x")),
        issuesOf(START_TO_END + into + throwEvent.formatted("<messageEventDefinition/>")));
  }

  @Test
  void anEventSubProcessNeedsNoFlowButASubProcessDoes() {
    assertEquals(
        List.of(), issuesOf(START_TO_END + "<subProcess id=\"sp\" triggeredByEvent=\"true\"/>"));
    assertEquals(
        List.of(noIncoming("sp"), noOutgoing("sp")),
        issuesOf(START_TO_END + "<subProcess id=\"sp\" triggeredByEvent=\"false\"/>"));
  }

  @Test
  void aCompensationActivityNeedsNoFlowButAnotherTaskDoes() {
    assertEquals(
        List.of(),
        issuesOf(START_TO_END + "<serviceTask id=\"undo\" isForCompensation=\"true\"/>"));
    assertEquals(
        List.of(noIncoming("undo"), noOutgoing("undo")),
        issuesOf(START_TO_END + "<serviceTask id=\"undo\" isForCompensation=\"false\"/>"));
  }

  @Test
  void aChildOfAnAdHocSubProcessNeedsNoFlowButAChildOfAnotherSubProcessDoes() {
    String adHoc = "<sequenceFlow id=\"f3\" sourceRef=\"t\" targetRef=\"ah\"/>";
    assertEquals(
        List.of(),
        issuesOf(
            START_TO_END
                + adHoc
                + "<adHocSubProcess id=\"ah\"><task id=\"inner\"/></adHocSubProcess>"
                + "<sequenceFlow id=\"f4\" sourceRef=\"ah\" targetRef=\"e\"/>"));
    assertEquals(
        List.of(noIncoming("inner"), noOutgoing("inner")),
        issuesOf(
            START_TO_END
                + adHoc
                + "<subProcess id=\"ah\"><task id=\"inner\"/></subProcess>"
                + "<sequenceFlow id=\"f4\" sourceRef=\"ah\" targetRef=\"e\"/>"));
  }

  @ParameterizedTest
  @MethodSource("miwgDocumentsWithExemptElements")
  void theMiwgDocumentsWithExemptElementsHaveNoErrors(String file, List<String> warnings)
      throws IOException {
    BpmnGraph graph =
        assertInstanceOf(
                Parsed.class,
                BpmnDocumentReader.read(
                    Files.readAllBytes(Path.of("src/test/resources/bpmn/miwg", file + ".bpmn"))))
            .graph();

    List<BusinessProcessIssue> issues = BpmnValidator.issues(graph, List.of());

    assertEquals(List.of(), BpmnValidator.errors(issues));
    assertEquals(warnings, issues.stream().map(BusinessProcessIssue::getMessage).toList());
  }

  static Stream<Arguments> miwgDocumentsWithExemptElements() {
    return Stream.of(
        Arguments.of(
            "B.2.0",
            List.of(
                "Exclusive gateway '_49e94b5f-ce21-4c2b-b78d-3cde5c09c15e' has 1 outgoing flows without a condition",
                "Exclusive gateway '_84918a6a-5e98-40c6-9155-c081bb5bdee8' has 2 outgoing flows without a condition")),
        Arguments.of(
            "C.6.0",
            List.of(
                "Element '_b25ecc7c-4eff-4a70-96f2-6b2f94cf19b1' has no outgoing sequence flow",
                "Element '_fe3f9094-097b-416d-adeb-4b7e7e753f3c' has no outgoing sequence flow")),
        Arguments.of("C.9.0", List.of()));
  }
}
