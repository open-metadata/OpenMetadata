package org.openmetadata.service.businessprocess;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import org.openmetadata.schema.type.BusinessProcessDocumentChanges;
import org.openmetadata.service.businessprocess.BpmnGraph.DataElement;
import org.openmetadata.service.businessprocess.BpmnKind.EventDefinition;

/**
 * What a publish changed, counted by element id. Layout is not in the graph, so moving an element
 * changes nothing. No database access.
 */
public final class BpmnGraphDiff {
  private BpmnGraphDiff() {}

  /** An event's trigger is part of its kind: a timer start is not a message start. */
  private record Element(
      BpmnKind kind,
      EventDefinition eventDefinition,
      String name,
      String laneId,
      String documentation,
      Map<String, String> properties,
      boolean triggeredByEvent,
      boolean isForCompensation) {
    static Element unowned(BpmnKind kind, String name, String laneId) {
      return new Element(kind, null, name, laneId, null, Map.of(), false, false);
    }
  }

  /** The default marker is the "otherwise" condition, so it is compared with the condition. */
  private record Connection(
      boolean isMessage,
      String name,
      String sourceId,
      String targetId,
      String condition,
      boolean isDefault) {}

  private record Counts(int added, int removed, int changed) {
    static <V> Counts of(Map<String, V> before, Map<String, V> after) {
      int kept = (int) after.keySet().stream().filter(before::containsKey).count();
      int changed =
          (int)
              after.entrySet().stream()
                  .filter(entry -> before.containsKey(entry.getKey()))
                  .filter(entry -> !entry.getValue().equals(before.get(entry.getKey())))
                  .count();
      return new Counts(after.size() - kept, before.size() - kept, changed);
    }
  }

  public static BusinessProcessDocumentChanges changes(BpmnGraph previous, BpmnGraph current) {
    Counts elements = Counts.of(elements(previous), elements(current));
    Counts flows = Counts.of(flows(previous), flows(current));
    return new BusinessProcessDocumentChanges()
        .withElementsAdded(elements.added())
        .withElementsRemoved(elements.removed())
        .withElementsChanged(elements.changed())
        .withFlowsAdded(flows.added())
        .withFlowsRemoved(flows.removed())
        .withFlowsChanged(flows.changed());
  }

  private static Map<String, Element> elements(BpmnGraph graph) {
    Map<String, Element> byId = new HashMap<>();
    graph
        .nodes()
        .forEach(
            node ->
                byId.putIfAbsent(
                    node.id(),
                    new Element(
                        node.kind(),
                        node.eventDefinition(),
                        node.name(),
                        node.laneId(),
                        node.documentation(),
                        node.properties(),
                        node.triggeredByEvent(),
                        node.isForCompensation())));
    graph
        .lanes()
        .forEach(
            lane ->
                byId.putIfAbsent(
                    lane.id(), Element.unowned(BpmnKind.LANE, lane.name(), lane.parentId())));
    graph
        .participants()
        .forEach(
            participant ->
                byId.putIfAbsent(
                    participant.id(),
                    Element.unowned(BpmnKind.PARTICIPANT, participant.name(), null)));
    drawnData(graph)
        .forEach(
            data -> byId.putIfAbsent(data.id(), Element.unowned(data.kind(), data.name(), null)));
    return byId;
  }

  /**
   * A data object or store that a reference names is drawn through that reference, so only the
   * reference counts: adding one data object to the diagram is one element, not two.
   */
  private static Iterable<DataElement> drawnData(BpmnGraph graph) {
    Set<String> referenced =
        graph.dataElements().stream()
            .map(DataElement::refId)
            .filter(Objects::nonNull)
            .collect(Collectors.toSet());
    return graph.dataElements().stream().filter(data -> !referenced.contains(data.id())).toList();
  }

  private static Map<String, Connection> flows(BpmnGraph graph) {
    Map<String, Connection> byId = new HashMap<>();
    graph
        .flows()
        .forEach(
            flow ->
                byId.putIfAbsent(
                    flow.id(),
                    new Connection(
                        false,
                        flow.name(),
                        flow.sourceId(),
                        flow.targetId(),
                        flow.condition(),
                        flow.isDefault())));
    graph
        .messageFlows()
        .forEach(
            flow ->
                byId.putIfAbsent(
                    flow.id(),
                    new Connection(
                        true, flow.name(), flow.sourceId(), flow.targetId(), null, false)));
    return byId;
  }
}
