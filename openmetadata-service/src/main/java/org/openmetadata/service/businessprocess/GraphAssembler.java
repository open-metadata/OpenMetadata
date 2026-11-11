package org.openmetadata.service.businessprocess;

import static org.openmetadata.common.utils.CommonUtil.truncateAtCodePoint;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import org.openmetadata.service.businessprocess.BpmnDocumentReader.Facts;
import org.openmetadata.service.businessprocess.BpmnDocumentReader.Parsed;
import org.openmetadata.service.businessprocess.BpmnGraph.DataElement;
import org.openmetadata.service.businessprocess.BpmnGraph.Flow;
import org.openmetadata.service.businessprocess.BpmnGraph.Lane;
import org.openmetadata.service.businessprocess.BpmnGraph.MessageFlow;
import org.openmetadata.service.businessprocess.BpmnGraph.Node;
import org.openmetadata.service.businessprocess.BpmnGraph.Participant;
import org.openmetadata.service.businessprocess.BpmnGraph.Process;
import org.openmetadata.service.businessprocess.BpmnKind.EventDefinition;

/**
 * Collects the elements the streaming reader meets and resolves their references into a {@link
 * BpmnGraph}. A reference to an element that is not in the document is dropped with a warning.
 */
final class GraphAssembler {
  static final int MAX_WARNINGS = 20;

  static final class NodeBuilder {
    BpmnKind kind;
    String id;
    String name;
    String processId;
    String parentId;
    String attachedTo;
    String calledElement;
    String documentation;
    boolean triggeredByEvent;
    boolean isForCompensation;
    EventDefinition eventDefinition;
    final List<String> inputs = new ArrayList<>();
    final List<String> outputs = new ArrayList<>();
    final SortedMap<String, String> properties = new TreeMap<>();

    void addDocumentation(String value) {
      if (documentation == null && !value.isEmpty()) {
        documentation = truncateAtCodePoint(value, BpmnDocumentReader.MAX_DOCUMENTATION_CHARS);
      }
    }

    void addEventDefinition(EventDefinition definition) {
      eventDefinition = eventDefinition == null ? definition : EventDefinition.MULTIPLE;
    }
  }

  static final class LaneBuilder {
    String id;
    String name;
    String processId;
    String parentId;
    int depth;
    final List<String> nodeRefs = new ArrayList<>();
  }

  static final class FlowBuilder {
    boolean message;
    String id;
    String name;
    String source;
    String target;
    String condition;
  }

  static final class DataBuilder {
    BpmnKind kind;
    String id;
    String name;
    String refId;
    boolean isCollection;
  }

  final List<Participant> participants = new ArrayList<>();
  final List<Process> processes = new ArrayList<>();
  final List<LaneBuilder> lanes = new ArrayList<>();
  final List<NodeBuilder> nodes = new ArrayList<>();
  final List<FlowBuilder> flows = new ArrayList<>();
  final List<DataBuilder> data = new ArrayList<>();
  final Map<String, Integer> skipped = new TreeMap<>();
  final Set<String> defaultFlowIds = new HashSet<>();
  final List<String> diagramRefs = new ArrayList<>();

  private final List<String> warnings = new ArrayList<>();
  private final Set<String> nodeIds = new HashSet<>();
  private final Set<String> dataIds = new HashSet<>();
  private final Set<String> processIds = new HashSet<>();
  private final Set<String> endpointIds = new HashSet<>();
  private int warningCount;

  void warn(String message) {
    warningCount++;
    if (warnings.size() < MAX_WARNINGS) {
      warnings.add(BusinessProcessDocuments.cut(message));
    }
  }

  Parsed build(Facts facts, Set<String> documentIds) {
    indexIds();
    List<DataElement> dataElements = resolveData();
    List<Node> resolvedNodes = resolveNodes(resolveLanes());
    BpmnGraph graph =
        new BpmnGraph(
            resolveParticipants(),
            List.copyOf(processes),
            lanes.stream().map(l -> new Lane(l.id, l.name, l.processId, l.parentId)).toList(),
            resolvedNodes,
            resolveFlows(),
            resolveMessageFlows(),
            dataElements,
            Collections.unmodifiableMap(new TreeMap<>(skipped)));
    warnAboutMissingDiagramTargets(documentIds);
    return new Parsed(graph, facts, List.copyOf(warnings), warningCount);
  }

  private void indexIds() {
    nodes.forEach(n -> nodeIds.add(n.id));
    data.forEach(d -> dataIds.add(d.id));
    processes.forEach(p -> processIds.add(p.id()));
    endpointIds.addAll(nodeIds);
    participants.forEach(p -> endpointIds.add(p.id()));
  }

  private void warnAboutMissingDiagramTargets(Set<String> documentIds) {
    diagramRefs.stream()
        .filter(ref -> !documentIds.contains(ref))
        .forEach(ref -> warn("diagram shape references missing element " + ref));
  }

  private List<Participant> resolveParticipants() {
    List<Participant> resolved = new ArrayList<>();
    for (Participant participant : participants) {
      String processRef = participant.processId();
      boolean known = processRef == null || processIds.contains(processRef);
      if (!known) {
        warn("participant " + participant.id() + " references missing process " + processRef);
      }
      resolved.add(
          new Participant(participant.id(), participant.name(), known ? processRef : null));
    }
    return resolved;
  }

  /** Each node takes its deepest lane, since a tool may list a node in a lane and in its parent. */
  private Map<String, String> resolveLanes() {
    Map<String, String> laneOf = new HashMap<>();
    Map<String, Integer> depthOf = new HashMap<>();
    for (LaneBuilder lane : lanes) {
      for (String ref : lane.nodeRefs) {
        if (!nodeIds.contains(ref)) {
          warn("lane " + lane.id + " references missing flow node " + ref);
        } else if (depthOf.getOrDefault(ref, -1) < lane.depth) {
          laneOf.put(ref, lane.id);
          depthOf.put(ref, lane.depth);
        }
      }
    }
    return laneOf;
  }

  private List<Node> resolveNodes(Map<String, String> laneOf) {
    return nodes.stream().map(n -> resolveNode(n, laneOf.get(n.id))).toList();
  }

  private Node resolveNode(NodeBuilder node, String laneId) {
    return new Node(
        node.id,
        node.name,
        node.kind,
        node.eventDefinition,
        node.processId,
        laneId,
        node.parentId,
        knownAttachment(node),
        node.calledElement,
        knownData(node, node.inputs),
        knownData(node, node.outputs),
        node.documentation,
        Collections.unmodifiableSortedMap(node.properties),
        node.triggeredByEvent,
        node.isForCompensation);
  }

  private String knownAttachment(NodeBuilder node) {
    boolean known = node.attachedTo == null || nodeIds.contains(node.attachedTo);
    if (!known) {
      warn("boundary event " + node.id + " is attached to missing activity " + node.attachedTo);
    }
    return known ? node.attachedTo : null;
  }

  private List<String> knownData(NodeBuilder node, List<String> refs) {
    List<String> known = new ArrayList<>();
    for (String ref : refs) {
      if (dataIds.contains(ref)) {
        known.add(ref);
      } else {
        warn("data association of " + node.id + " references missing data element " + ref);
      }
    }
    return known;
  }

  private List<DataElement> resolveData() {
    List<DataElement> resolved = new ArrayList<>();
    for (DataBuilder element : data) {
      boolean known = element.refId == null || dataIds.contains(element.refId);
      if (!known) {
        warn("data reference " + element.id + " references missing element " + element.refId);
      }
      resolved.add(
          new DataElement(
              element.id,
              element.name,
              element.kind,
              known ? element.refId : null,
              element.isCollection));
    }
    return resolved;
  }

  private List<Flow> resolveFlows() {
    return keptFlows(false, nodeIds).stream()
        .map(
            f ->
                new Flow(
                    f.id, f.name, f.source, f.target, f.condition, defaultFlowIds.contains(f.id)))
        .toList();
  }

  private List<MessageFlow> resolveMessageFlows() {
    return keptFlows(true, endpointIds).stream()
        .map(f -> new MessageFlow(f.id, f.name, f.source, f.target))
        .toList();
  }

  private List<FlowBuilder> keptFlows(boolean message, Set<String> endpoints) {
    List<FlowBuilder> kept = new ArrayList<>();
    for (FlowBuilder flow : flows) {
      if (flow.message != message) {
        continue;
      }
      if (endpoints.contains(flow.source) && endpoints.contains(flow.target)) {
        kept.add(flow);
      } else {
        warn(flow.id + " references a missing source or target and is left out");
      }
    }
    return kept;
  }
}
