package org.openmetadata.mcp.tools;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.openmetadata.mcp.util.McpResponseTrim;
import org.openmetadata.mcp.util.ResponseBudget;
import org.openmetadata.service.businessprocess.BpmnGraph;
import org.openmetadata.service.businessprocess.BpmnGraph.Flow;
import org.openmetadata.service.businessprocess.BpmnGraph.Lane;
import org.openmetadata.service.businessprocess.BpmnGraph.MessageFlow;
import org.openmetadata.service.businessprocess.BpmnGraph.Node;
import org.openmetadata.service.businessprocess.BpmnKind;

/**
 * What an agent reads of a published business process: its processes, lanes and steps, with the
 * catalog entities linked to them resolved. Pure: the links come in already filtered to what the
 * caller may view, so nothing here touches the database or the authorizer.
 */
final class BusinessProcessOutline {
  static final int DEFAULT_HOPS = 2;
  private static final int MAX_HOPS = 50;
  private static final String PERFORMER = "performer";
  private static final String TARGET_TIME = "targetTime";

  /** A link the caller may view: the element it sits on and the entity it points at. */
  record Link(String elementId, String type, String fullyQualifiedName, boolean deleted) {
    String ref() {
      return type + ":" + fullyQualifiedName + (deleted ? " (deleted)" : "");
    }

    boolean names(String text) {
      return fullyQualifiedName.equals(text) || (type + ":" + fullyQualifiedName).equals(text);
    }
  }

  /**
   * {@code focus} is an element id or a linked entity's FQN; with it, {@code hops} bounds the flow
   * distance of the steps kept around it.
   */
  record Options(String processId, String focus, int hops, boolean includeDocumentation) {
    Options {
      hops = Math.max(0, Math.min(hops, MAX_HOPS));
    }

    boolean narrowed() {
      return processId != null || focus != null;
    }
  }

  @JsonInclude(JsonInclude.Include.NON_EMPTY)
  record Next(String to, String label, String condition, Boolean fallback, Boolean message) {}

  @JsonInclude(JsonInclude.Include.NON_EMPTY)
  record Step(
      String id,
      String kind,
      String event,
      String name,
      String lane,
      String parent,
      String attachedTo,
      String calledElement,
      String performer,
      String targetTime,
      String documentation,
      List<String> reads,
      List<String> writes,
      List<String> runs,
      List<String> calls,
      List<Next> next) {}

  @JsonInclude(JsonInclude.Include.NON_EMPTY)
  record OutlineLane(String id, String name, String parent, List<String> performedBy) {}

  @JsonInclude(JsonInclude.Include.NON_EMPTY)
  record OutlineProcess(
      String id,
      String name,
      List<String> performedBy,
      List<OutlineLane> lanes,
      List<Step> steps) {}

  record Outline(List<OutlineProcess> processes) {}

  /** What the response says of the published document it was read from. */
  @JsonInclude(JsonInclude.Include.NON_NULL)
  record DocumentInfo(
      String sha256, Integer sizeBytes, Integer revision, String exporter, Boolean hasDiagram) {}

  private final BpmnGraph graph;
  private final BpmnGraph.Index index;
  private final Map<String, List<String>> refsByElement;
  private final Map<String, List<Next>> nextBySource;
  private final Map<String, Lane> laneById;
  private final Map<String, String> storeOf = new HashMap<>();

  private BusinessProcessOutline(BpmnGraph graph, List<Link> links) {
    this.graph = graph;
    this.index = graph.index();
    this.refsByElement =
        links.stream()
            .collect(
                Collectors.groupingBy(
                    Link::elementId,
                    LinkedHashMap::new,
                    Collectors.mapping(Link::ref, Collectors.toList())));
    this.nextBySource = nextBySource(graph);
    this.laneById =
        graph.lanes().stream()
            .collect(Collectors.toMap(Lane::id, Function.identity(), (first, second) -> first));
  }

  /**
   * The outline of {@code graph}. A {@code focus} that no element or visible link matches gives an
   * outline with no process, so an entity the caller cannot view reads as one nothing links to.
   */
  static Outline of(BpmnGraph graph, List<Link> links, Options options) {
    return new BusinessProcessOutline(graph, links).outline(links, options);
  }

  private Outline outline(List<Link> links, Options options) {
    List<BpmnGraph.Process> processes = processesOf(options.processId());
    Set<String> kept = options.focus() == null ? null : keptSteps(links, options);
    List<OutlineProcess> outlined =
        kept != null && kept.isEmpty()
            ? List.of()
            : processes.stream()
                .map(process -> process(process, kept, options))
                .filter(process -> kept == null || !process.steps().isEmpty())
                .toList();
    return new Outline(outlined);
  }

  private List<BpmnGraph.Process> processesOf(String processId) {
    List<BpmnGraph.Process> processes =
        graph.processes().stream()
            .filter(process -> processId == null || process.id().equals(processId))
            .toList();
    if (processId != null && processes.isEmpty()) {
      throw new IllegalArgumentException(
          "Unknown processId '%s'. This document has: %s"
              .formatted(
                  processId,
                  graph.processes().stream()
                      .map(BpmnGraph.Process::id)
                      .collect(Collectors.joining(", "))));
    }
    return processes;
  }

  private OutlineProcess process(BpmnGraph.Process process, Set<String> kept, Options options) {
    List<Step> steps =
        graph.nodes().stream()
            .filter(node -> process.id().equals(node.processId()))
            .filter(node -> kept == null || kept.contains(node.id()))
            .map(node -> step(node, options))
            .toList();
    Set<String> usedLanes =
        steps.stream().flatMap(step -> laneChain(step.lane()).stream()).collect(Collectors.toSet());
    List<OutlineLane> lanes =
        graph.lanes().stream()
            .filter(lane -> process.id().equals(lane.processId()))
            .filter(lane -> kept == null || usedLanes.contains(lane.id()))
            .map(lane -> new OutlineLane(lane.id(), lane.name(), lane.parentId(), refs(lane.id())))
            .toList();
    List<BpmnGraph.Participant> participants =
        graph.participants().stream()
            .filter(participant -> process.id().equals(participant.processId()))
            .toList();
    List<String> performedBy =
        participants.stream().flatMap(participant -> refs(participant.id()).stream()).toList();
    return new OutlineProcess(
        process.id(), nameOf(process, participants), performedBy, lanes, steps);
  }

  /** Exporters often name the pool a process sits in and leave the process itself unnamed. */
  private static String nameOf(
      BpmnGraph.Process process, List<BpmnGraph.Participant> participants) {
    return process.name() != null
        ? process.name()
        : participants.stream()
            .map(BpmnGraph.Participant::name)
            .filter(Objects::nonNull)
            .findFirst()
            .orElse(null);
  }

  private Step step(Node node, Options options) {
    boolean calls = node.kind() == BpmnKind.CALL_ACTIVITY;
    List<String> own = refs(node.id());
    return new Step(
        node.id(),
        node.kind().xmlName(),
        node.eventDefinition() == null ? null : node.eventDefinition().value(),
        node.name(),
        node.laneId(),
        node.parentId(),
        node.attachedToId(),
        node.calledElement(),
        property(node, PERFORMER),
        property(node, TARGET_TIME),
        options.includeDocumentation()
            ? McpResponseTrim.truncate(node.documentation(), McpResponseTrim.TEXT_MAX_LENGTH)
            : null,
        dataRefs(node.inputs()),
        dataRefs(node.outputs()),
        calls ? List.of() : own,
        calls ? own : List.of(),
        nextBySource.getOrDefault(node.id(), List.of()));
  }

  private static String property(Node node, String name) {
    return node.properties() == null ? null : node.properties().get(name);
  }

  private List<String> refs(String elementId) {
    return refsByElement.getOrDefault(elementId, List.of());
  }

  /** The assets linked to the data elements, or to the store or object they refer to. */
  private List<String> dataRefs(List<String> dataIds) {
    return dataIds.stream()
        .flatMap(id -> Stream.of(id, store(id)).distinct())
        .flatMap(id -> refs(id).stream())
        .collect(Collectors.toCollection(TreeSet::new))
        .stream()
        .toList();
  }

  private String store(String dataId) {
    return storeOf.computeIfAbsent(
        dataId, id -> index.resolveData(id).map(BpmnGraph.DataElement::id).orElse(id));
  }

  private List<String> laneChain(String laneId) {
    List<String> chain = new ArrayList<>();
    for (Lane lane = laneById.get(laneId);
        lane != null && !chain.contains(lane.id());
        lane = laneById.get(lane.parentId())) {
      chain.add(lane.id());
    }
    return chain;
  }

  private Set<String> keptSteps(List<Link> links, Options options) {
    Set<String> elements = new HashSet<>();
    if (index.kindOf(options.focus()).isPresent()) {
      elements.add(options.focus());
    } else {
      links.stream()
          .filter(link -> link.names(options.focus()))
          .forEach(link -> elements.add(link.elementId()));
    }
    new ArrayList<>(elements).forEach(id -> elements.add(store(id)));
    Set<String> seeds =
        graph.nodes().stream()
            .filter(node -> !Collections.disjoint(elements, touched(node)))
            .map(Node::id)
            .collect(Collectors.toCollection(LinkedHashSet::new));
    return within(seeds, options.hops());
  }

  /** Everything a link on one of these elements would mean for the step. */
  private Set<String> touched(Node node) {
    Set<String> ids = new HashSet<>();
    ids.add(node.id());
    Stream.concat(node.inputs().stream(), node.outputs().stream())
        .forEach(
            data -> {
              ids.add(data);
              ids.add(store(data));
            });
    ids.addAll(laneChain(node.laneId()));
    graph.participants().stream()
        .filter(participant -> participant.processId() != null)
        .filter(participant -> participant.processId().equals(node.processId()))
        .forEach(participant -> ids.add(participant.id()));
    return ids;
  }

  /** The steps within {@code hops} flows of {@code seeds}, following flows either way. */
  private Set<String> within(Set<String> seeds, int hops) {
    Map<String, Set<String>> neighbours = new HashMap<>();
    graph.flows().forEach(flow -> connect(neighbours, flow.sourceId(), flow.targetId()));
    graph.messageFlows().forEach(flow -> connect(neighbours, flow.sourceId(), flow.targetId()));
    graph.nodes().stream()
        .filter(node -> node.attachedToId() != null)
        .forEach(node -> connect(neighbours, node.id(), node.attachedToId()));
    Set<String> reached = new LinkedHashSet<>(seeds);
    Deque<String> frontier = new ArrayDeque<>(seeds);
    for (int hop = 0; hop < hops && !frontier.isEmpty(); hop++) {
      for (int size = frontier.size(); size > 0; size--) {
        for (String neighbour : neighbours.getOrDefault(frontier.poll(), Set.of())) {
          if (reached.add(neighbour)) {
            frontier.add(neighbour);
          }
        }
      }
    }
    Set<String> nodeIds = graph.nodes().stream().map(Node::id).collect(Collectors.toSet());
    reached.retainAll(nodeIds);
    return reached;
  }

  private static void connect(Map<String, Set<String>> neighbours, String from, String to) {
    neighbours.computeIfAbsent(from, id -> new LinkedHashSet<>()).add(to);
    neighbours.computeIfAbsent(to, id -> new LinkedHashSet<>()).add(from);
  }

  private static Map<String, List<Next>> nextBySource(BpmnGraph graph) {
    Map<String, List<Next>> next = new HashMap<>();
    for (Flow flow : graph.flows()) {
      next.computeIfAbsent(flow.sourceId(), id -> new ArrayList<>())
          .add(
              new Next(
                  flow.targetId(),
                  flow.name(),
                  flow.condition(),
                  flow.isDefault() ? Boolean.TRUE : null,
                  null));
    }
    for (MessageFlow flow : graph.messageFlows()) {
      next.computeIfAbsent(flow.sourceId(), id -> new ArrayList<>())
          .add(new Next(flow.targetId(), flow.name(), null, null, Boolean.TRUE));
    }
    return next;
  }

  /**
   * The tool's answer: the outline when it fits {@code capChars}, otherwise each process with its
   * step count and the way to ask for less. A cut outline would read as a complete one.
   */
  static Map<String, Object> answer(
      String fqn,
      DocumentInfo document,
      Outline outline,
      int hiddenLinks,
      long capChars,
      Options options) {
    Map<String, Object> shell = response(fqn, document, List.of(), hiddenLinks);
    long room = capChars - McpResponseTrim.serializedLength(shell);
    ResponseBudget.Fit fit = ResponseBudget.fitWithin(outline.processes(), room);
    boolean fits = fit.count() == outline.processes().size() && fit.usedChars() <= room;
    Map<String, Object> answer;
    if (options.focus() != null && outline.processes().isEmpty()) {
      answer = response(fqn, document, List.of(), hiddenLinks);
      answer.put(
          McpResponseTrim.MESSAGE_KEY,
          "Nothing in this business process matches focus '%s': it is neither an element id nor an"
                  .formatted(options.focus())
              + " entity linked to a step.");
    } else if (fits) {
      answer = response(fqn, document, outline.processes(), hiddenLinks);
    } else {
      answer = response(fqn, document, counts(outline), hiddenLinks);
      answer.put(McpResponseTrim.TRUNCATED_KEY, Boolean.TRUE);
      answer.put(McpResponseTrim.MESSAGE_KEY, tooLarge(options, capChars));
    }
    return answer;
  }

  private static Map<String, Object> response(
      String fqn, DocumentInfo document, List<?> processes, int hiddenLinks) {
    Map<String, Object> response = new LinkedHashMap<>();
    response.put("fqn", fqn);
    response.put("document", document);
    response.put("processes", processes);
    response.put(McpResponseTrim.HIDDEN_LINKS_KEY, hiddenLinks);
    return response;
  }

  private static List<Map<String, Object>> counts(Outline outline) {
    return outline.processes().stream()
        .map(
            process -> {
              Map<String, Object> count = new LinkedHashMap<>();
              count.put("id", process.id());
              if (process.name() != null) {
                count.put("name", process.name());
              }
              count.put("stepCount", process.steps().size());
              return count;
            })
        .toList();
  }

  private static String tooLarge(Options options, long capChars) {
    String ask =
        options.narrowed()
            ? "Narrow it further with 'focus' and a smaller 'hops'."
            : "Call again with 'processId' to read one process, or with 'focus' (an element id or"
                + " the FQN of a linked entity) and 'hops' to read the steps around it.";
    return "The outline does not fit the response limit of %d characters, so only each process and"
            .formatted(capChars)
        + " its step count are listed. "
        + ask;
  }

  /** The document's XML, whole: a cut document would no longer parse. */
  static Map<String, Object> bpmn(String fqn, DocumentInfo document, String xml, long capChars) {
    Map<String, Object> answer = new LinkedHashMap<>();
    answer.put("fqn", fqn);
    answer.put("document", document);
    answer.put("format", "bpmn");
    answer.put("xml", xml);
    int size = McpResponseTrim.serializedLength(answer);
    if (size > capChars) {
      throw new IllegalArgumentException(
          "The BPMN document is %d characters as JSON, over the response limit of %d, and is never"
                  .formatted(size, capChars)
              + " cut. Use format 'outline', with 'processId', or with 'focus' and 'hops' to read"
              + " the part you need.");
    }
    return answer;
  }
}
