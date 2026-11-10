package org.openmetadata.service.businessprocess;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.openmetadata.service.businessprocess.BpmnKind.EventDefinition;

/** The semantic content of a BPMN document, without layout. Ids are the document's own. */
public record BpmnGraph(
    List<Participant> participants,
    List<Process> processes,
    List<Lane> lanes,
    List<Node> nodes,
    List<Flow> flows,
    List<MessageFlow> messageFlows,
    List<DataElement> dataElements,
    Map<String, Integer> skipped) {

  public static final int MAX_STEPS = 25;

  /** A document with nothing in it: what the first published document is compared with. */
  public static final BpmnGraph EMPTY =
      new BpmnGraph(
          List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), Map.of());

  public record Participant(String id, String name, String processId) {}

  public record Process(String id, String name) {}

  public record Lane(String id, String name, String processId, String parentId) {}

  public record Node(
      String id,
      String name,
      BpmnKind kind,
      EventDefinition eventDefinition,
      String processId,
      String laneId,
      String parentId,
      String attachedToId,
      String calledElement,
      List<String> inputs,
      List<String> outputs,
      String documentation,
      SortedMap<String, String> properties,
      boolean triggeredByEvent,
      boolean isForCompensation) {}

  public record Flow(
      String id,
      String name,
      String sourceId,
      String targetId,
      String condition,
      boolean isDefault) {}

  public record MessageFlow(String id, String name, String sourceId, String targetId) {}

  public record DataElement(
      String id, String name, BpmnKind kind, String refId, boolean isCollection) {}

  public enum Access {
    READS,
    WRITES,
    RUNS,
    CALLS,
    PERFORMS;

    public String value() {
      return name().toLowerCase(Locale.ROOT);
    }
  }

  public record Step(String id, String name, Access access) {}

  /** At most {@link #MAX_STEPS} steps; {@code total} counts every step before the cut. */
  public record Steps(List<Step> steps, int total) {}

  /** Events, activities and gateways. Data elements, lanes and participants are not steps. */
  public int stepCount() {
    return nodes.size();
  }

  /** Lookups over this graph, built once so that each answer costs the size of the answer. */
  public Index index() {
    return new Index(this);
  }

  /** A snapshot of one graph's ids; build it once per operation, not once per element. */
  public static final class Index {
    private final Map<String, BpmnKind> kinds = new HashMap<>();
    private final Map<String, DataElement> data = new HashMap<>();
    private final Map<String, Node> nodeById = new HashMap<>();
    private final Map<String, String> processOfParticipant = new HashMap<>();
    private final Set<String> laneIds = new HashSet<>();
    private final Map<String, List<String>> childLanes = new HashMap<>();
    private final Map<String, List<Integer>> nodesOfLane = new HashMap<>();
    private final Map<String, List<Integer>> nodesOfProcess = new HashMap<>();
    private final Map<String, List<Step>> stepsOfData = new HashMap<>();
    private final List<Node> nodes;

    private Index(BpmnGraph graph) {
      nodes = graph.nodes();
      graph.dataElements().forEach(d -> data.putIfAbsent(d.id(), d));
      indexNodes();
      graph.dataElements().forEach(d -> kinds.putIfAbsent(d.id(), d.kind()));
      for (Lane lane : graph.lanes()) {
        kinds.putIfAbsent(lane.id(), BpmnKind.LANE);
        laneIds.add(lane.id());
        childLanes.computeIfAbsent(lane.parentId(), k -> new ArrayList<>()).add(lane.id());
      }
      for (Participant participant : graph.participants()) {
        kinds.putIfAbsent(participant.id(), BpmnKind.PARTICIPANT);
        processOfParticipant.putIfAbsent(participant.id(), participant.processId());
      }
    }

    private void indexNodes() {
      for (int i = 0; i < nodes.size(); i++) {
        Node node = nodes.get(i);
        nodeById.putIfAbsent(node.id(), node);
        kinds.putIfAbsent(node.id(), node.kind());
        nodesOfLane.computeIfAbsent(node.laneId(), k -> new ArrayList<>()).add(i);
        nodesOfProcess.computeIfAbsent(node.processId(), k -> new ArrayList<>()).add(i);
        touched(node.inputs()).forEach(t -> stepsOfData(t).add(step(node, Access.READS)));
        touched(node.outputs()).forEach(t -> stepsOfData(t).add(step(node, Access.WRITES)));
      }
    }

    private List<Step> stepsOfData(String targetId) {
      return stepsOfData.computeIfAbsent(targetId, k -> new ArrayList<>());
    }

    private Set<String> touched(List<String> refs) {
      return refs.stream()
          .map(this::resolveRef)
          .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    private String resolveRef(String id) {
      DataElement element = data.get(id);
      return element != null && data.containsKey(element.refId()) ? element.refId() : id;
    }

    /** A data reference resolves to the store or object it names; any other data element to itself. */
    public Optional<DataElement> resolveData(String id) {
      DataElement element = data.get(id);
      DataElement target =
          element == null || element.refId() == null ? null : data.get(element.refId());
      return Optional.ofNullable(target != null ? target : element);
    }

    public Optional<BpmnKind> kindOf(String id) {
      return Optional.ofNullable(kinds.get(id));
    }

    /** The steps the linked elements touch, in the order of the given ids and then of the document. */
    public Steps steps(Collection<String> elementIds) {
      Set<Step> steps = new LinkedHashSet<>();
      for (String id : elementIds) {
        steps.addAll(stepsOf(id));
      }
      return new Steps(steps.stream().limit(MAX_STEPS).toList(), steps.size());
    }

    private List<Step> stepsOf(String id) {
      Optional<DataElement> element = resolveData(id);
      if (element.isPresent()) {
        return stepsOfData.getOrDefault(element.get().id(), List.of());
      }
      Node node = nodeById.get(id);
      return node != null
          ? List.of(step(node, node.kind() == BpmnKind.CALL_ACTIVITY ? Access.CALLS : Access.RUNS))
          : performedSteps(id);
    }

    private List<Step> performedSteps(String id) {
      SortedSet<Integer> performing = new TreeSet<>();
      lanesWithDescendants(id)
          .forEach(lane -> performing.addAll(nodesOfLane.getOrDefault(lane, List.of())));
      String processId = processOfParticipant.get(id);
      if (processId != null) {
        performing.addAll(nodesOfProcess.getOrDefault(processId, List.of()));
      }
      return performing.stream().map(i -> step(nodes.get(i), Access.PERFORMS)).toList();
    }

    private Set<String> lanesWithDescendants(String laneId) {
      Set<String> ids = new LinkedHashSet<>();
      Deque<String> pending = new ArrayDeque<>();
      if (laneIds.contains(laneId)) {
        pending.add(laneId);
      }
      while (!pending.isEmpty()) {
        String lane = pending.poll();
        if (ids.add(lane)) {
          pending.addAll(childLanes.getOrDefault(lane, List.of()));
        }
      }
      return ids;
    }
  }

  private static Step step(Node node, Access access) {
    return new Step(node.id(), node.name() != null ? node.name() : node.id(), access);
  }
}
