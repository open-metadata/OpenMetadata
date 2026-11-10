package org.openmetadata.service.businessprocess;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.openmetadata.schema.type.BusinessProcessElementLink;
import org.openmetadata.schema.type.BusinessProcessIssue;
import org.openmetadata.schema.type.BusinessProcessIssue.Code;
import org.openmetadata.schema.type.BusinessProcessIssue.Severity;
import org.openmetadata.service.businessprocess.BpmnGraph.Flow;
import org.openmetadata.service.businessprocess.BpmnGraph.Node;
import org.openmetadata.service.businessprocess.BpmnKind.EventDefinition;

/**
 * What stands between a draft and its publication. An error blocks publishing; a warning does not.
 * Incoming and outgoing flows are sequence flows, the way the designer counts them. No database
 * access.
 */
public final class BpmnValidator {
  private BpmnValidator() {}

  /** The issues of {@code graph} and of the draft's {@code links}, errors first. */
  public static List<BusinessProcessIssue> issues(
      BpmnGraph graph, Collection<BusinessProcessElementLink> links) {
    Set<String> flowTargets =
        graph.flows().stream().map(Flow::targetId).collect(Collectors.toSet());
    Map<String, BpmnKind> kinds =
        graph.nodes().stream().collect(Collectors.toMap(Node::id, Node::kind, (a, b) -> a));
    Map<String, List<Flow>> outgoing =
        graph.flows().stream().collect(Collectors.groupingBy(Flow::sourceId));
    return Stream.of(
            startIssues(graph, flowTargets, kinds),
            endIssues(graph, outgoing, kinds),
            gatewayIssues(graph, outgoing),
            linkIssues(links))
        .flatMap(Function.identity())
        .sorted(Comparator.comparing(BusinessProcessIssue::getSeverity))
        .toList();
  }

  /** The messages of the issues that block publishing. */
  public static List<String> errors(Collection<BusinessProcessIssue> issues) {
    return issues.stream()
        .filter(issue -> issue.getSeverity() == Severity.ERROR)
        .map(BusinessProcessIssue::getMessage)
        .toList();
  }

  private static Stream<BusinessProcessIssue> startIssues(
      BpmnGraph graph, Set<String> flowTargets, Map<String, BpmnKind> kinds) {
    Stream<BusinessProcessIssue> missingStart =
        hasNodeOf(graph, BpmnKind.START_EVENT)
            ? Stream.empty()
            : Stream.of(
                issue(Severity.ERROR, Code.NO_START_EVENT, null, "The process has no start event"));
    Stream<BusinessProcessIssue> unreachable =
        graph.nodes().stream()
            .filter(node -> needsIncomingFlow(node, kinds) && !flowTargets.contains(node.id()))
            .map(
                node ->
                    issue(
                        Severity.ERROR,
                        Code.NO_INCOMING_FLOW,
                        node.id(),
                        "Element '%s' has no incoming sequence flow".formatted(node.id())));
    return Stream.concat(missingStart, unreachable);
  }

  /**
   * BPMN lets these start without a sequence flow: a start event begins a flow, a boundary event is
   * triggered by its activity, a link catch event by its throw event, an event sub-process by its
   * event, a compensation activity by the compensation it undoes, and the children of an ad-hoc
   * sub-process by the performer.
   */
  private static boolean needsIncomingFlow(Node node, Map<String, BpmnKind> kinds) {
    boolean startsOnItsOwn =
        node.kind() == BpmnKind.START_EVENT
            || node.kind() == BpmnKind.BOUNDARY_EVENT
            || isLinkEvent(node, BpmnKind.INTERMEDIATE_CATCH_EVENT);
    return !startsOnItsOwn
        && !node.triggeredByEvent()
        && !node.isForCompensation()
        && !inAdHoc(node, kinds);
  }

  /**
   * The mirror of {@link #needsIncomingFlow}: an end event ends a flow and a link throw event hands
   * it to its catch event. The event sub-process, compensation and ad-hoc cases end without a flow
   * for the same reasons they start without one.
   */
  private static boolean needsOutgoingFlow(Node node, Map<String, BpmnKind> kinds) {
    boolean endsOnItsOwn =
        node.kind() == BpmnKind.END_EVENT || isLinkEvent(node, BpmnKind.INTERMEDIATE_THROW_EVENT);
    return !endsOnItsOwn
        && !node.triggeredByEvent()
        && !node.isForCompensation()
        && !inAdHoc(node, kinds);
  }

  private static boolean isLinkEvent(Node node, BpmnKind kind) {
    return node.kind() == kind && node.eventDefinition() == EventDefinition.LINK;
  }

  private static boolean inAdHoc(Node node, Map<String, BpmnKind> kinds) {
    return node.parentId() != null && kinds.get(node.parentId()) == BpmnKind.AD_HOC_SUB_PROCESS;
  }

  private static Stream<BusinessProcessIssue> endIssues(
      BpmnGraph graph, Map<String, List<Flow>> outgoing, Map<String, BpmnKind> kinds) {
    Stream<BusinessProcessIssue> missingEnd =
        graph.nodes().isEmpty() || hasNodeOf(graph, BpmnKind.END_EVENT)
            ? Stream.empty()
            : Stream.of(
                issue(Severity.WARNING, Code.NO_END_EVENT, null, "The process has no end event"));
    Stream<BusinessProcessIssue> deadEnds =
        graph.nodes().stream()
            .filter(node -> needsOutgoingFlow(node, kinds) && !outgoing.containsKey(node.id()))
            .map(
                node ->
                    issue(
                        Severity.WARNING,
                        Code.NO_OUTGOING_FLOW,
                        node.id(),
                        "Element '%s' has no outgoing sequence flow".formatted(node.id())));
    return Stream.concat(missingEnd, deadEnds);
  }

  private static Stream<BusinessProcessIssue> gatewayIssues(
      BpmnGraph graph, Map<String, List<Flow>> outgoing) {
    return graph.nodes().stream()
        .filter(node -> node.kind() == BpmnKind.EXCLUSIVE_GATEWAY)
        .map(node -> missingConditions(node, outgoing.getOrDefault(node.id(), List.of())))
        .flatMap(Optional::stream);
  }

  /** A branch needs a condition to be chosen, except the default one. */
  private static Optional<BusinessProcessIssue> missingConditions(
      Node gateway, List<Flow> outgoing) {
    long unconditioned =
        outgoing.stream()
            .filter(flow -> !flow.isDefault() && nullOrEmpty(flow.condition()))
            .count();
    return outgoing.size() < 2 || unconditioned == 0
        ? Optional.empty()
        : Optional.of(
            issue(
                Severity.WARNING,
                Code.MISSING_CONDITION,
                gateway.id(),
                "Exclusive gateway '%s' has %d outgoing flows without a condition"
                    .formatted(gateway.id(), unconditioned)));
  }

  /**
   * The linked entity is never named: the caller may not be allowed to view it. So an element with
   * several such links gets the warning once.
   */
  private static Stream<BusinessProcessIssue> linkIssues(
      Collection<BusinessProcessElementLink> links) {
    return links.stream()
        .flatMap(
            link ->
                Stream.of(
                    Boolean.TRUE.equals(link.getDeleted())
                        ? issue(
                            Severity.WARNING,
                            Code.DELETED_ASSET,
                            link.getElementId(),
                            "Element '%s' links to a deleted asset".formatted(link.getElementId()))
                        : null,
                    Boolean.TRUE.equals(link.getDangling())
                        ? issue(
                            Severity.WARNING,
                            Code.DANGLING_LINK,
                            link.getElementId(),
                            "A link names element '%s', which is not in the draft"
                                .formatted(link.getElementId()))
                        : null))
        .filter(Objects::nonNull)
        .distinct();
  }

  private static boolean hasNodeOf(BpmnGraph graph, BpmnKind kind) {
    return graph.nodes().stream().anyMatch(node -> node.kind() == kind);
  }

  private static BusinessProcessIssue issue(
      Severity severity, Code code, String elementId, String message) {
    return new BusinessProcessIssue()
        .withSeverity(severity)
        .withCode(code)
        .withElementId(elementId)
        .withMessage(message);
  }
}
