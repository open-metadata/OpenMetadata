package org.openmetadata.service.businessprocess;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.openmetadata.service.businessprocess.BpmnTestDocuments.graph;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.type.BusinessProcessElementLink;
import org.openmetadata.schema.type.BusinessProcessIssue;
import org.openmetadata.schema.type.BusinessProcessIssue.Code;
import org.openmetadata.schema.type.BusinessProcessIssue.Severity;
import org.openmetadata.schema.type.EntityReference;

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
}
