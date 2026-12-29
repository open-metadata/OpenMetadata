package org.openmetadata.service.governance.workflows;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.flowable.bpmn.model.ServiceTask;
import org.openmetadata.schema.governance.workflows.TriggerType;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.schema.governance.workflows.elements.NodeSubType;
import org.openmetadata.schema.governance.workflows.elements.WorkflowNodeDefinitionInterface;
import org.openmetadata.schema.governance.workflows.elements.nodes.automatedTask.SinkTaskDefinition;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.governance.workflows.flowable.builders.FieldExtensionBuilder;

/**
 * How the nodes of a workflow treat the entities of a batch.
 *
 * <p>A periodic-batch workflow {@link #runsOncePerBatch runs once per batch} when it holds a batch
 * sink, or when every one of its nodes handles a batch and its graph is one the batch can follow.
 * It then starts its main process once for every batch the trigger fetches, instead of once per
 * entity. The process carries the batch's entity links in {@code global_entityList}, while {@code
 * global_relatedEntity} names only the first of them. Conditions evaluate every entity of the list
 * and narrow it to the entities that take the branch the workflow continues on; actions apply to
 * every entity of the list, so a batch sink at the end writes exactly the entities that passed
 * every condition.
 *
 * <p>A workflow without a sink may also branch at a condition whose {@code true} and {@code false}
 * edges both continue: the condition splits the batch into both outcomes, each branch reads and
 * narrows its own list (see {@link #branchNamespace}), and Flowable takes every branch with
 * entities. Branches never merge. {@link #violations()} lists the nodes and edges that break batch
 * execution in a workflow with a batch sink, which has to run once per batch: such a definition is
 * rejected when written, and one already stored is deployed with every node reading {@code
 * relatedEntity} alone. A workflow without a batch sink whose graph breaks it runs once per entity.
 * See ADR:2026-11-20-periodic-workflows-run-once-per-batch-when-every-node-handles-a-batch.
 */
public final class BatchExecutionPlan {
  /** Field holding {@code true} on a node that evaluates or acts on the whole batch. */
  public static final String BATCH_EXECUTION_FIELD = "batchExecutionExpr";

  /** Field holding the outcome a batch condition continues on, when it continues on one. */
  public static final String CONTINUING_OUTCOME_FIELD = "batchContinuingOutcomeExpr";

  /** Field naming the namespace of the branch whose entity list a batch node reads and narrows. */
  public static final String BATCH_SOURCE_FIELD = "batchSourceExpr";

  /** Field holding the name a batch condition splits its batch under, when it branches. */
  public static final String BRANCHES_FIELD = "batchBranchesExpr";

  /** Variable, in a branch's namespace, telling whether the run takes the branch. */
  public static final String BRANCH_TAKEN_VARIABLE = "taken";

  public static final String TRUE_OUTCOME = "true";
  public static final String FALSE_OUTCOME = "false";

  static final Set<String> BRANCH_OUTCOMES = Set.of(TRUE_OUTCOME, FALSE_OUTCOME);

  /** The outcomes of an approval node whose edges name decisions instead of true and false. */
  static final Set<String> APPROVAL_OUTCOMES =
      Set.of(Workflow.APPROVE_CONDITION, Workflow.REJECT_CONDITION);

  private static final String BRANCH_NAMESPACE_FORMAT = "%s_%sBranch";

  private static final String VIOLATION_MESSAGE =
      """
      Workflow '%s' writes its entities with a batch sink, so it runs once per batch of entities \
      and every node has to handle the whole batch: %s. Change these nodes, or set batchMode to \
      false on the sink to run the workflow once per entity.""";

  private final String workflowName;
  private final boolean runsOncePerBatch;
  private final boolean hasBatchSink;
  private final List<String> violations;
  private final Map<String, NodeMode> nodeModes;

  private BatchExecutionPlan(
      String workflowName,
      boolean runsOncePerBatch,
      boolean hasBatchSink,
      List<String> violations,
      Map<String, NodeMode> nodeModes) {
    this.workflowName = workflowName;
    this.runsOncePerBatch = runsOncePerBatch;
    this.hasBatchSink = hasBatchSink;
    this.violations = List.copyOf(violations);
    this.nodeModes = Map.copyOf(nodeModes);
  }

  public static BatchExecutionPlan of(WorkflowDefinition workflow) {
    boolean periodic = isPeriodicBatch(workflow);
    boolean batchSink = periodic && hasBatchSink(workflow);
    BatchWorkflowGraph graph =
        periodic ? BatchWorkflowGraph.of(workflow) : BatchWorkflowGraph.EMPTY;
    List<String> graphViolations = graph.violations();
    boolean oncePerBatch = batchSink || (periodic && graphViolations.isEmpty());
    Map<String, NodeMode> nodeModes = graphViolations.isEmpty() ? graph.batchNodeModes() : Map.of();
    return new BatchExecutionPlan(
        workflow.getName(),
        oncePerBatch,
        batchSink,
        batchSink ? graphViolations : List.of(),
        nodeModes);
  }

  public boolean runsOncePerBatch() {
    return runsOncePerBatch;
  }

  /**
   * Whether the trigger starts each batch without waiting for the batches before it to end. A
   * batch sink keeps its batches one after another, since every batch writes to the same
   * destination (ADR:2026-12-14-periodic-batches-run-side-by-side-and-never-wait-on-each-other).
   */
  public boolean runsBatchesSideBySide() {
    return runsOncePerBatch && !hasBatchSink;
  }

  /** Whether the nodes of the workflow evaluate and act on every entity of a batch. */
  public boolean isActive() {
    return runsOncePerBatch && violations.isEmpty();
  }

  public List<String> violations() {
    return violations;
  }

  public String violationMessage() {
    return VIOLATION_MESSAGE.formatted(workflowName, String.join("; ", violations));
  }

  public NodeMode modeFor(String nodeName) {
    return nodeModes.getOrDefault(nodeName, NodeMode.PER_ENTITY);
  }

  /** Whether the node splits its batch into a {@code true} and a {@code false} branch. */
  public boolean branchesByOutcome(String nodeName) {
    return modeFor(nodeName).branchPrefix() != null;
  }

  /**
   * The namespace holding the entity list of one outcome of a branching condition, for example
   * {@code IsTier1_trueBranch}: the condition writes it, and every batch node on that branch reads
   * and narrows it.
   */
  public static String branchNamespace(String branchPrefix, String outcome) {
    return BRANCH_NAMESPACE_FORMAT.formatted(branchPrefix, outcome.trim());
  }

  /** Whether the workflow is started by a periodic-batch trigger. */
  public static boolean isPeriodicBatch(WorkflowDefinition workflow) {
    return workflow.getTrigger() != null
        && TriggerType.fromValue(workflow.getTrigger().getType())
            == TriggerType.PERIODIC_BATCH_ENTITY;
  }

  /**
   * Whether the workflow contains a sink with batchMode enabled. Such a workflow has to run once
   * per batch: batchMode defaults to true, so a Git sink writes one batch per run, which keeps
   * parallel commits from racing each other.
   */
  public static boolean hasBatchSink(WorkflowDefinition workflow) {
    return workflow.getNodes() != null
        && workflow.getNodes().stream().anyMatch(BatchExecutionPlan::isBatchSink);
  }

  /** Whether a node is a sink with batchMode enabled; batchMode defaults to true when unset. */
  public static boolean isBatchSink(WorkflowNodeDefinitionInterface node) {
    return node.getNodeSubType() == NodeSubType.SINK_TASK
        && node.getConfig() != null
        && !Boolean.FALSE.equals(batchModeOf(node));
  }

  private static Boolean batchModeOf(WorkflowNodeDefinitionInterface node) {
    // A sink node is usually the typed SinkTaskDefinition, but a definition built from a raw map
    // carries an untyped config.
    return node instanceof SinkTaskDefinition sinkTask
        ? sinkTask.getConfig().getBatchMode()
        : (Boolean) JsonUtils.getMap(node.getConfig()).get("batchMode");
  }

  /**
   * How one node runs. {@code continuingOutcome} is the result value of the one edge that leaves a
   * batch condition for a node other than an end event; it is null when that edge is unconditional
   * or when every edge of the node ends. {@code batchSource} is the namespace of the branch the node
   * is on, null on the trunk, where the node reads its input namespace. {@code branchPrefix} is set
   * on a condition that splits the batch into both outcomes.
   */
  public record NodeMode(
      boolean batch, String continuingOutcome, String batchSource, String branchPrefix) {
    public static final NodeMode PER_ENTITY = new NodeMode(false, null);

    public NodeMode(boolean batch, String continuingOutcome) {
      this(batch, continuingOutcome, null, null);
    }

    /** Adds the batch fields to the node's service task; a per-entity node is left as it was. */
    public void addTo(ServiceTask serviceTask) {
      if (batch) {
        addField(serviceTask, BATCH_EXECUTION_FIELD, String.valueOf(true));
        addField(serviceTask, CONTINUING_OUTCOME_FIELD, continuingOutcome);
        addField(serviceTask, BATCH_SOURCE_FIELD, batchSource);
        addField(serviceTask, BRANCHES_FIELD, branchPrefix);
      }
    }

    private static void addField(ServiceTask serviceTask, String name, String value) {
      if (value != null) {
        serviceTask
            .getFieldExtensions()
            .add(new FieldExtensionBuilder().fieldName(name).fieldValue(value).build());
      }
    }
  }
}
