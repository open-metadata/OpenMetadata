package org.openmetadata.service.businessprocess;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.function.Function;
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

  /** Events, activities and gateways. Data elements, lanes and participants are not steps. */
  public int stepCount() {
    return nodes.size();
  }

  /** A data reference resolves to the store or object it names; any other data element to itself. */
  public Optional<DataElement> resolveData(String id) {
    Map<String, DataElement> byId = dataById();
    DataElement element = byId.get(id);
    DataElement target =
        element == null || element.refId() == null ? null : byId.get(element.refId());
    return Optional.ofNullable(target != null ? target : element);
  }

  public Optional<BpmnKind> kindOf(String id) {
    return Stream.of(
            nodes.stream().filter(n -> n.id().equals(id)).map(Node::kind),
            dataElements.stream().filter(d -> d.id().equals(id)).map(DataElement::kind),
            lanes.stream().filter(l -> l.id().equals(id)).map(l -> BpmnKind.LANE),
            participants.stream().filter(p -> p.id().equals(id)).map(p -> BpmnKind.PARTICIPANT))
        .flatMap(Function.identity())
        .findFirst();
  }

  /** The steps the linked elements touch, in the order of the given ids and then of the document. */
  public Steps steps(Collection<String> elementIds) {
    Map<String, DataElement> data = dataById();
    Set<Step> steps = new LinkedHashSet<>();
    for (String id : elementIds) {
      steps.addAll(stepsOf(id, data));
    }
    return new Steps(steps.stream().limit(MAX_STEPS).toList(), steps.size());
  }

  private List<Step> stepsOf(String id, Map<String, DataElement> data) {
    Optional<DataElement> element = resolveData(id);
    if (element.isPresent()) {
      return dataSteps(element.get().id(), data);
    }
    return nodes.stream()
        .filter(n -> n.id().equals(id))
        .findFirst()
        .map(n -> List.of(step(n, n.kind() == BpmnKind.CALL_ACTIVITY ? Access.CALLS : Access.RUNS)))
        .orElseGet(() -> performedSteps(id));
  }

  private List<Step> dataSteps(String targetId, Map<String, DataElement> data) {
    return nodes.stream()
        .flatMap(
            n ->
                Stream.of(
                    touches(n.inputs(), targetId, data) ? step(n, Access.READS) : null,
                    touches(n.outputs(), targetId, data) ? step(n, Access.WRITES) : null))
        .filter(s -> s != null)
        .toList();
  }

  private boolean touches(List<String> refs, String targetId, Map<String, DataElement> data) {
    return refs.stream().anyMatch(ref -> targetId.equals(resolveIn(ref, data)));
  }

  private static String resolveIn(String id, Map<String, DataElement> data) {
    DataElement element = data.get(id);
    return element != null && data.containsKey(element.refId()) ? element.refId() : id;
  }

  private List<Step> performedSteps(String id) {
    Set<String> laneIds = laneWithDescendants(id);
    String processId =
        participants.stream()
            .filter(p -> p.id().equals(id))
            .map(Participant::processId)
            .findFirst()
            .orElse(null);
    return nodes.stream()
        .filter(
            n ->
                laneIds.contains(n.laneId())
                    || (processId != null && processId.equals(n.processId())))
        .map(n -> step(n, Access.PERFORMS))
        .toList();
  }

  private Set<String> laneWithDescendants(String laneId) {
    Set<String> ids = new LinkedHashSet<>();
    if (lanes.stream().anyMatch(l -> l.id().equals(laneId))) {
      ids.add(laneId);
    }
    boolean grew = !ids.isEmpty();
    while (grew) {
      grew =
          lanes.stream().filter(l -> ids.contains(l.parentId())).map(Lane::id).anyMatch(ids::add);
    }
    return ids;
  }

  private static Step step(Node node, Access access) {
    return new Step(node.id(), node.name() != null ? node.name() : node.id(), access);
  }

  private Map<String, DataElement> dataById() {
    return dataElements.stream()
        .collect(Collectors.toMap(DataElement::id, Function.identity(), (a, b) -> a));
  }
}
