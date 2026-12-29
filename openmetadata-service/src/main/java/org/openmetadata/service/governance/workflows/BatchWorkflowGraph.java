package org.openmetadata.service.governance.workflows;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.schema.governance.workflows.elements.EdgeDefinition;
import org.openmetadata.schema.governance.workflows.elements.NodeSubType;
import org.openmetadata.schema.governance.workflows.elements.WorkflowNodeDefinitionInterface;
import org.openmetadata.service.governance.workflows.BatchExecutionPlan.NodeMode;

/**
 * The nodes and edges of a periodic-batch definition, read for {@link BatchExecutionPlan}: which
 * nodes break batch execution, which conditions split the batch into both outcomes, and the branch
 * each node reads its batch from.
 */
final class BatchWorkflowGraph {
  static final BatchWorkflowGraph EMPTY =
      new BatchWorkflowGraph(List.of(), Map.of(), Map.of(), Map.of(), false);

  private static final Set<NodeSubType> CONDITION_NODES =
      EnumSet.of(
          NodeSubType.CHECK_ENTITY_ATTRIBUTES_TASK,
          NodeSubType.CHECK_CHANGE_DESCRIPTION_TASK,
          NodeSubType.USER_APPROVAL_TASK);

  private static final Set<NodeSubType> BATCH_NODES =
      EnumSet.of(
          NodeSubType.CHECK_ENTITY_ATTRIBUTES_TASK,
          NodeSubType.CHECK_CHANGE_DESCRIPTION_TASK,
          NodeSubType.SET_ENTITY_ATTRIBUTE_TASK,
          NodeSubType.SET_ENTITY_CERTIFICATION_TASK,
          NodeSubType.SET_GLOSSARY_TERM_STATUS_TASK,
          NodeSubType.ROLLBACK_ENTITY_TASK,
          NodeSubType.USER_APPROVAL_TASK);

  private static final Set<NodeSubType> SUPPORTED_NODES = supportedNodes();

  private static final Map<NodeSubType, String> UNSUPPORTED_REASONS = unsupportedReasons();

  private static final String DEFAULT_UNSUPPORTED_REASON = "does not handle a batch of entities";

  private final List<WorkflowNodeDefinitionInterface> nodes;
  private final Map<String, NodeSubType> subTypes;
  private final Map<String, List<EdgeDefinition>> outgoing;
  private final Map<String, Integer> incomingCounts;
  private final Set<String> branchingConditions;

  private BatchWorkflowGraph(
      List<WorkflowNodeDefinitionInterface> nodes,
      Map<String, NodeSubType> subTypes,
      Map<String, List<EdgeDefinition>> outgoing,
      Map<String, Integer> incomingCounts,
      boolean hasSink) {
    this.nodes = nodes;
    this.subTypes = subTypes;
    this.outgoing = outgoing;
    this.incomingCounts = incomingCounts;
    this.branchingConditions = hasSink ? Set.of() : branchingConditions();
  }

  static BatchWorkflowGraph of(WorkflowDefinition workflow) {
    List<WorkflowNodeDefinitionInterface> nodes = listOrEmpty(workflow.getNodes());
    Map<String, NodeSubType> subTypes = new HashMap<>();
    nodes.forEach(node -> subTypes.put(node.getName(), NodeSubType.fromValue(node.getSubType())));
    Map<String, List<EdgeDefinition>> outgoing = new HashMap<>();
    Map<String, Integer> incomingCounts = new HashMap<>();
    for (EdgeDefinition edge : listOrEmpty(workflow.getEdges())) {
      outgoing.computeIfAbsent(edge.getFrom(), from -> new ArrayList<>()).add(edge);
      incomingCounts.merge(edge.getTo(), 1, Integer::sum);
    }
    boolean hasSink = subTypes.containsValue(NodeSubType.SINK_TASK);
    return new BatchWorkflowGraph(nodes, subTypes, outgoing, incomingCounts, hasSink);
  }

  List<String> violations() {
    List<String> violations = new ArrayList<>();
    nodes.forEach(node -> addViolations(node, violations));
    addApprovalViolations(violations);
    return violations;
  }

  /**
   * A run's batch approval task is decided once the run adds no more batches. A second approval
   * node, or a sink, keeps batches working after the first decision, so a later batch could reach
   * an approval whose task nobody can decide any more; such a workflow runs once per entity.
   */
  private void addApprovalViolations(List<String> violations) {
    long approvals = countNodes(NodeSubType.USER_APPROVAL_TASK);
    if (approvals > 1) {
      violations.add(
          "it has %d approval nodes, while a batch approval waits for a run's last batch"
              .formatted(approvals));
    }
    if (approvals > 0 && countNodes(NodeSubType.SINK_TASK) > 0) {
      violations.add(
          "it has both an approval node and a sink, while a batch approval waits for a run's last"
              + " batch");
    }
  }

  private long countNodes(NodeSubType subType) {
    return subTypes.values().stream().filter(subType::equals).count();
  }

  Map<String, NodeMode> batchNodeModes() {
    Map<String, String> sources = branchSources();
    Map<String, NodeMode> modes = new HashMap<>();
    for (WorkflowNodeDefinitionInterface node : nodes) {
      String name = node.getName();
      if (BATCH_NODES.contains(subTypes.get(name))) {
        String branchPrefix = branchingConditions.contains(name) ? name : null;
        modes.put(
            name, new NodeMode(true, continuingOutcome(name), sources.get(name), branchPrefix));
      }
    }
    return modes;
  }

  /**
   * The conditions that split their batch into both outcomes: they continue on both their {@code
   * true} and their {@code false} edge. Only a workflow without a sink branches, since a sink writes
   * the one list every node narrows.
   */
  private Set<String> branchingConditions() {
    Set<String> branching = new HashSet<>();
    for (WorkflowNodeDefinitionInterface node : nodes) {
      String name = node.getName();
      if (CONDITION_NODES.contains(subTypes.get(name)) && continuesOnBothOutcomes(name)) {
        branching.add(name);
      }
    }
    return branching;
  }

  /**
   * Whether both outcomes of the condition continue: {@code true} and {@code false}, or, for an
   * approval node, {@code approve} and {@code reject}.
   */
  private boolean continuesOnBothOutcomes(String nodeName) {
    Set<String> outcomes =
        continuingEdges(nodeName).stream()
            .map(edge -> nullOrEmpty(edge.getCondition()) ? "" : edge.getCondition().trim())
            .collect(Collectors.toSet());
    boolean approval = subTypes.get(nodeName) == NodeSubType.USER_APPROVAL_TASK;
    return continuingEdges(nodeName).size() == BatchExecutionPlan.BRANCH_OUTCOMES.size()
        && (outcomes.equals(BatchExecutionPlan.BRANCH_OUTCOMES)
            || (approval && outcomes.equals(BatchExecutionPlan.APPROVAL_OUTCOMES)));
  }

  /**
   * The branch namespace each node reads its batch from, null on the trunk. Without merges every
   * node has one incoming edge, so a walk from the nodes nothing reaches assigns each node once.
   */
  private Map<String, String> branchSources() {
    Map<String, String> sources = new HashMap<>();
    Deque<String> pending = new ArrayDeque<>(rootNodes());
    pending.forEach(root -> sources.put(root, null));
    while (!pending.isEmpty()) {
      String from = pending.poll();
      for (EdgeDefinition edge : outgoing.getOrDefault(from, List.of())) {
        if (!sources.containsKey(edge.getTo())) {
          sources.put(edge.getTo(), sourceAfter(from, edge, sources));
          pending.add(edge.getTo());
        }
      }
    }
    return sources;
  }

  private List<String> rootNodes() {
    return nodes.stream()
        .map(WorkflowNodeDefinitionInterface::getName)
        .filter(name -> !incomingCounts.containsKey(name))
        .toList();
  }

  /** A node after a branching condition reads that outcome's list; any other, its parent's. */
  private String sourceAfter(String from, EdgeDefinition edge, Map<String, String> sources) {
    return branchingConditions.contains(from)
        ? BatchExecutionPlan.branchNamespace(from, edge.getCondition())
        : sources.get(from);
  }

  private void addViolations(WorkflowNodeDefinitionInterface node, List<String> violations) {
    String name = node.getName();
    NodeSubType subType = subTypes.get(name);
    if (!SUPPORTED_NODES.contains(subType)) {
      violations.add(
          "node '%s' (%s) %s"
              .formatted(
                  name,
                  subType.value(),
                  UNSUPPORTED_REASONS.getOrDefault(subType, DEFAULT_UNSUPPORTED_REASON)));
    }
    if (subType == NodeSubType.USER_APPROVAL_TASK) {
      BatchApprovalFit.unsupportedFeature(node)
          .ifPresent(
              feature ->
                  violations.add(
                      "approval node '%s' %s, which a batch approval does not support"
                          .formatted(name, feature)));
    }
    if (subType == NodeSubType.SINK_TASK && !BatchExecutionPlan.isBatchSink(node)) {
      violations.add(
          "sink '%s' has batchMode set to false and would write only the first entity of each batch"
              .formatted(name));
    }
    addGraphViolations(name, subType, violations);
  }

  private void addGraphViolations(String name, NodeSubType subType, List<String> violations) {
    int incoming = incomingCounts.getOrDefault(name, 0);
    if (subType != NodeSubType.END_EVENT && incoming > 1) {
      violations.add(
          "node '%s' is reached by %d edges, while the branches of a batch cannot merge"
              .formatted(name, incoming));
    }
    List<String> continuingTargets =
        continuingEdges(name).stream().map(EdgeDefinition::getTo).toList();
    if (continuingTargets.size() > 1 && !branchingConditions.contains(name)) {
      violations.add(
          """
          node '%s' continues to %s, while a batch continues on one branch and every other \
          branch has to go straight to an end event"""
              .formatted(name, continuingTargets));
    }
  }

  private List<EdgeDefinition> continuingEdges(String nodeName) {
    return outgoing.getOrDefault(nodeName, List.of()).stream()
        .filter(edge -> subTypes.get(edge.getTo()) != NodeSubType.END_EVENT)
        .toList();
  }

  private String continuingOutcome(String nodeName) {
    List<EdgeDefinition> continuing = continuingEdges(nodeName);
    String outcome = null;
    if (continuing.size() == 1 && !nullOrEmpty(continuing.getFirst().getCondition())) {
      outcome = continuing.getFirst().getCondition().trim();
    }
    return outcome;
  }

  private static Set<NodeSubType> supportedNodes() {
    Set<NodeSubType> supported = EnumSet.copyOf(BATCH_NODES);
    supported.addAll(
        EnumSet.of(
            NodeSubType.START_EVENT,
            NodeSubType.END_EVENT,
            NodeSubType.PARALLEL_GATEWAY,
            NodeSubType.SINK_TASK));
    return supported;
  }

  private static Map<NodeSubType, String> unsupportedReasons() {
    Map<NodeSubType, String> reasons = new EnumMap<>(NodeSubType.class);
    reasons.put(
        NodeSubType.CREATE_RECOGNIZER_FEEDBACK_APPROVAL_TASK,
        "waits for a person to review one recognizer feedback");
    reasons.put(
        NodeSubType.APPLY_RECOGNIZER_FEEDBACK_TASK,
        "acts on a recognizer feedback, which a batch of entities does not carry");
    reasons.put(
        NodeSubType.REJECT_RECOGNIZER_FEEDBACK_TASK,
        "acts on a recognizer feedback, which a batch of entities does not carry");
    reasons.put(NodeSubType.RUN_APP_TASK, "starts and waits for an app run for one entity");
    reasons.put(
        NodeSubType.CREATE_AND_RUN_INGESTION_PIPELINE_TASK,
        "creates and waits for an ingestion pipeline run for one entity");
    reasons.put(
        NodeSubType.CREATE_AND_RUN_AI_AUTOMATION_TASK,
        "creates and waits for an AI automation run for one entity");
    reasons.put(NodeSubType.POLICY_AGENT_TASK, "waits for a policy agent decision on one entity");
    reasons.put(
        NodeSubType.DATA_COMPLETENESS_TASK,
        "routes each entity to one of several quality bands, while a batch continues on one branch");
    return reasons;
  }
}
