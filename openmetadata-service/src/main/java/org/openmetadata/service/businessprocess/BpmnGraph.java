package org.openmetadata.service.businessprocess;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;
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

  /** Events, activities and gateways, each id once. Data elements, lanes and participants are not steps. */
  public int stepCount() {
    return (int) nodes.stream().map(Node::id).distinct().count();
  }

  /** Lookups over this graph, built once so that each answer costs the size of the answer. */
  public Index index() {
    return new Index(this);
  }

  /** A snapshot of one graph's ids; build it once per operation, not once per element. */
  public static final class Index {
    private static final Access[] ACCESSES = Access.values();

    private final Map<String, BpmnKind> kinds = new HashMap<>();
    private final Map<String, DataElement> data = new HashMap<>();
    private final Map<String, Integer> nodeIndex = new HashMap<>();
    private final Map<String, String> processOfParticipant = new HashMap<>();
    private final Map<String, String> parentOfLane = new HashMap<>();
    private final Map<String, List<Integer>> stepsOfData = new HashMap<>();
    private final Map<String, List<Integer>> stepsOfLane = new HashMap<>();
    private final Map<String, List<Integer>> stepsOfProcess = new HashMap<>();
    private final List<Node> nodes;

    private Index(BpmnGraph graph) {
      nodes = graph.nodes();
      graph.dataElements().forEach(d -> data.putIfAbsent(d.id(), d));
      graph.lanes().forEach(lane -> parentOfLane.putIfAbsent(lane.id(), lane.parentId()));
      indexNodes();
      sortStepsIntoDocumentOrder();
      graph.dataElements().forEach(d -> kinds.putIfAbsent(d.id(), d.kind()));
      graph.lanes().forEach(lane -> kinds.putIfAbsent(lane.id(), BpmnKind.LANE));
      for (Participant participant : graph.participants()) {
        kinds.putIfAbsent(participant.id(), BpmnKind.PARTICIPANT);
        processOfParticipant.putIfAbsent(participant.id(), participant.processId());
      }
    }

    /**
     * Lists each node's step under its lane, process and data. A node whose id an earlier node
     * holds is that node's step, so its lane, process and data list the earlier node. The reader
     * only warns on such ids for events, gateways and sub-processes.
     */
    private void indexNodes() {
      for (int i = 0; i < nodes.size(); i++) {
        Node node = nodes.get(i);
        Integer first = nodeIndex.putIfAbsent(node.id(), i);
        int at = first == null ? i : first;
        int performs = key(at, Access.PERFORMS);
        int reads = key(at, Access.READS);
        int writes = key(at, Access.WRITES);
        kinds.putIfAbsent(node.id(), node.kind());
        performedIn(node.laneId(), performs);
        keys(stepsOfProcess, node.processId()).add(performs);
        touched(node.inputs()).forEach(t -> keys(stepsOfData, t).add(reads));
        touched(node.outputs()).forEach(t -> keys(stepsOfData, t).add(writes));
      }
    }

    /** A node whose id an earlier node holds adds that step after the steps of nodes in between. */
    private void sortStepsIntoDocumentOrder() {
      Stream.of(stepsOfData, stepsOfLane, stepsOfProcess)
          .flatMap(stepsOf -> stepsOf.values().stream())
          .forEach(Collections::sort);
    }

    /**
     * A step of a lane is a step of every lane it is nested in. The reader refuses a lane without an
     * id or with a duplicate one, so the walk ends at the outermost lane.
     */
    private void performedIn(String laneId, int key) {
      for (String lane = laneId; parentOfLane.containsKey(lane); lane = parentOfLane.get(lane)) {
        keys(stepsOfLane, lane).add(key);
      }
    }

    private static List<Integer> keys(Map<String, List<Integer>> stepsOf, String id) {
      return stepsOf.computeIfAbsent(id, k -> new ArrayList<>());
    }

    /** A step as one int that sorts in document order, then in the order of {@link Access}. */
    private static int key(int nodeIndex, Access access) {
      return nodeIndex * ACCESSES.length + access.ordinal();
    }

    private Step step(int key) {
      return BpmnGraph.step(nodes.get(key / ACCESSES.length), ACCESSES[key % ACCESSES.length]);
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
      BitSet seen = new BitSet();
      List<Step> first = new ArrayList<>();
      for (String id : elementIds) {
        stepKeysOf(id).forEach(key -> keepFirst(key, seen, first));
      }
      return new Steps(List.copyOf(first), seen.cardinality());
    }

    private void keepFirst(int key, BitSet seen, List<Step> first) {
      if (!seen.get(key) && first.size() < MAX_STEPS) {
        first.add(step(key));
      }
      seen.set(key);
    }

    private List<Integer> stepKeysOf(String id) {
      Optional<DataElement> element = resolveData(id);
      if (element.isPresent()) {
        return stepsOfData.getOrDefault(element.get().id(), List.of());
      }
      Integer node = nodeIndex.get(id);
      return node != null ? List.of(key(node, runOrCall(nodes.get(node)))) : performedBy(id);
    }

    private static Access runOrCall(Node node) {
      return node.kind() == BpmnKind.CALL_ACTIVITY ? Access.CALLS : Access.RUNS;
    }

    private List<Integer> performedBy(String id) {
      String processId = processOfParticipant.get(id);
      List<Integer> ofProcess =
          processId != null ? stepsOfProcess.getOrDefault(processId, List.of()) : List.of();
      return stepsOfLane.getOrDefault(id, ofProcess);
    }
  }

  private static Step step(Node node, Access access) {
    return new Step(node.id(), node.name() != null ? node.name() : node.id(), access);
  }
}
