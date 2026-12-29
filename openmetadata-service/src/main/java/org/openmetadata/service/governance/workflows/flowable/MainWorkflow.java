package org.openmetadata.service.governance.workflows.flowable;

import static org.openmetadata.service.governance.workflows.Workflow.GLOBAL_NAMESPACE;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.Set;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.flowable.bpmn.model.BoundaryEvent;
import org.flowable.bpmn.model.BpmnModel;
import org.flowable.bpmn.model.Process;
import org.flowable.bpmn.model.SequenceFlow;
import org.flowable.bpmn.model.StartEvent;
import org.flowable.bpmn.model.TerminateEventDefinition;
import org.openmetadata.schema.governance.workflows.WorkflowConfiguration;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.schema.governance.workflows.elements.EdgeDefinition;
import org.openmetadata.schema.governance.workflows.elements.WorkflowNodeDefinitionInterface;
import org.openmetadata.service.governance.approval.GovernanceApprovalRegistry;
import org.openmetadata.service.governance.workflows.BatchExecutionPlan;
import org.openmetadata.service.governance.workflows.PerEntityRunListener;
import org.openmetadata.service.governance.workflows.WorkflowVariableHandler.InputNamespaces;
import org.openmetadata.service.governance.workflows.elements.Edge;
import org.openmetadata.service.governance.workflows.elements.NodeFactory;
import org.openmetadata.service.governance.workflows.elements.NodeInterface;
import org.openmetadata.service.governance.workflows.elements.nodes.endEvent.EndEvent;

@Slf4j
@Getter
public class MainWorkflow {
  public static final String ERROR_END_EVENT_ID = "Error";
  private final BpmnModel model;
  private final String workflowName;
  private final List<BoundaryEvent> runtimeExceptionBoundaryEvents = new ArrayList<>();

  public MainWorkflow(WorkflowDefinition workflowDefinition) {
    new WorkflowGraph(workflowDefinition).validate();

    BpmnModel model = new BpmnModel();
    model.setTargetNamespace("");
    String workflowName = workflowDefinition.getFullyQualifiedName();

    Process process = new Process();
    process.setId(workflowName);
    process.setName(
        Optional.ofNullable(workflowDefinition.getDisplayName())
            .orElse(workflowDefinition.getFullyQualifiedName()));
    model.addProcess(process);

    BatchExecutionPlan batchPlan = BatchExecutionPlan.of(workflowDefinition);
    if (batchPlan.runsOncePerBatch() && !batchPlan.isActive()) {
      LOG.warn(
          "Workflow '{}' runs once per batch, but its nodes read only the first entity of each batch: {}",
          workflowName,
          batchPlan.violations());
    }

    // Add Nodes
    // Pre-1.7.1 definitions the v1.7.1 backfill skipped still have config = null; node builders
    // dereference it, so default to the same config the backfill writes (storeStageStatus=false).
    WorkflowConfiguration effectiveConfig =
        workflowDefinition.getConfig() != null
            ? workflowDefinition.getConfig()
            : new WorkflowConfiguration();
    for (WorkflowNodeDefinitionInterface nodeDefinitionObj : workflowDefinition.getNodes()) {
      NodeInterface node =
          NodeFactory.createNode(
              nodeDefinitionObj,
              effectiveConfig,
              workflowDefinition.getFullyQualifiedName(),
              workflowDefinition.getEdges(),
              batchPlan.modeFor(nodeDefinitionObj.getName()),
              GovernanceApprovalRegistry.holdsChanges(workflowDefinition));
      node.addToWorkflow(model, process);

      Optional.ofNullable(node.getRuntimeExceptionBoundaryEvent())
          .ifPresent(runtimeExceptionBoundaryEvents::add);
    }

    // Add Edges
    for (EdgeDefinition edgeDefinition : workflowDefinition.getEdges()) {
      Edge edge = new Edge(edgeDefinition, batchPlan.branchesByOutcome(edgeDefinition.getFrom()));
      edge.addToWorkflow(model, process);
    }

    // Configure Exception Flow
    configureRuntimeExceptionFlow(process);
    if (batchPlan.isActive()) {
      process.getExecutionListeners().add(PerEntityRunListener.startListener());
    }
    if (batchPlan.runsBatchesSideBySide()) {
      startsEachBatchInItsOwnJob(process);
    }

    this.model = model;
    this.workflowName = workflowName;
  }

  /**
   * A batch's main process leaves its start event asynchronously, so the trigger's call activity
   * returns at once and the batch runs in its own job, locked on its own process instance, beside
   * the other batches of the run.
   */
  private static void startsEachBatchInItsOwnJob(Process process) {
    process
        .findFlowElementsOfType(StartEvent.class)
        .forEach(start -> start.setAsynchronousLeave(true));
  }

  private void configureRuntimeExceptionFlow(Process process) {
    EndEvent errorEndEvent = new EndEvent(ERROR_END_EVENT_ID);
    // Ends the run's other branches, which would otherwise wait at a parallel join forever. Not
    // terminateAll: that would also end the trigger and the batch's other runs.
    // ADR:2026-10-22-a-workflow-run-never-ends-with-a-branch-waiting-at-a-join
    errorEndEvent.getEndEvent().addEventDefinition(new TerminateEventDefinition());
    process.addFlowElement(errorEndEvent.getEndEvent());
    for (BoundaryEvent event : runtimeExceptionBoundaryEvents) {
      process.addFlowElement(new SequenceFlow(event.getId(), errorEndEvent.getEndEvent().getId()));
    }
  }

  @Getter
  public static class WorkflowGraph {
    private final Map<String, WorkflowNodeDefinitionInterface> nodeMap;
    private final Map<String, List<String>> incomingEdgesMap;
    private final Set<String> globalVariables;
    private final String workflowTriggerType;

    public WorkflowGraph(WorkflowDefinition workflowDefinition) {
      Map<String, WorkflowNodeDefinitionInterface> nodeMap = new HashMap<>();
      Map<String, List<String>> incomingEdgesMap = new HashMap<>();

      for (WorkflowNodeDefinitionInterface nodeDefinitionObj : workflowDefinition.getNodes()) {
        nodeMap.put(nodeDefinitionObj.getName(), nodeDefinitionObj);
      }

      for (EdgeDefinition edgeDefinition : workflowDefinition.getEdges()) {
        incomingEdgesMap
            .computeIfAbsent(edgeDefinition.getTo(), k -> new ArrayList<>())
            .add(edgeDefinition.getFrom());
      }

      this.nodeMap = nodeMap;
      this.incomingEdgesMap = incomingEdgesMap;
      this.globalVariables = workflowDefinition.getTrigger().getOutput();
      this.workflowTriggerType = workflowDefinition.getTrigger().getType();
    }

    private void validateNode(WorkflowNodeDefinitionInterface nodeDefinition) {
      InputNamespaces inputNamespaces = InputNamespaces.read(nodeDefinition.getInputNamespaceMap());

      for (Map.Entry<String, String> entry : inputNamespaces.namespaces().entrySet()) {
        String variable = entry.getKey();
        String namespace = entry.getValue();

        if (GLOBAL_NAMESPACE.equals(namespace)) {
          if (!(validateGlobalContainsVariable(variable) || triggerIsNoOp())) {
            throw new RuntimeException(
                String.format(
                    "Invalid Workflow: [%s] is expecting '%s' to be a global variable, but it is not present.",
                    nodeDefinition.getName(), variable));
          }
        } else {
          if (!validateNodeOutputsVariable(namespace, variable)) {
            throw new RuntimeException(
                String.format(
                    "Invalid Workflow: [%s] is expecting '%s' to be an output from [%s], which it is not.",
                    nodeDefinition.getName(), variable, namespace));
          }
          // Enhanced validation: Check for reachability instead of direct connection
          if (!validateNodeIsReachable(nodeDefinition.getName(), namespace)) {
            throw new RuntimeException(
                String.format(
                    "Invalid Workflow: [%s] is expecting [%s] to be reachable, but no path exists in the workflow graph.",
                    nodeDefinition.getName(), namespace));
          }
        }
      }
    }

    private boolean validateGlobalContainsVariable(String variable) {
      return globalVariables.contains(variable);
    }

    private boolean triggerIsNoOp() {
      return workflowTriggerType.equals("noOp");
    }

    private boolean validateNodeOutputsVariable(String nodeName, String variable) {
      WorkflowNodeDefinitionInterface nodeDefinition = nodeMap.get(nodeName);

      if (nodeDefinition == null) {
        return false;
      }

      List<String> nodeOutput = nodeDefinition.getOutput();

      if (nodeOutput == null) {
        return false;
      }

      return nodeOutput.contains(variable);
    }

    private boolean validateNodeHasInput(String nodeName, String inputNodeName) {
      List<String> directInputs = incomingEdgesMap.get(nodeName);
      return directInputs != null && directInputs.contains(inputNodeName);
    }

    /**
     * Enhanced validation: Check if sourceNode can reach targetNode through the workflow graph.
     * This allows for transitive dependencies, not just direct edges.
     * For example: A -> B -> C, where C can use outputs from A even without a direct edge.
     */
    private boolean validateNodeIsReachable(String targetNode, String sourceNode) {
      // First check for direct connection (fast path)
      if (validateNodeHasInput(targetNode, sourceNode)) {
        return true;
      }

      // If no direct connection, check for transitive path through the graph
      return canReachThroughGraph(sourceNode, targetNode);
    }

    /**
     * BFS to check if sourceNode can reach targetNode through the workflow graph.
     * This handles cases where variables are passed through intermediate nodes.
     */
    private boolean canReachThroughGraph(String sourceNode, String targetNode) {
      Set<String> visited = new HashSet<>();
      Queue<String> queue = new LinkedList<>();
      queue.offer(sourceNode);

      while (!queue.isEmpty()) {
        String current = queue.poll();

        if (current.equals(targetNode)) {
          return true;
        }

        if (visited.contains(current)) {
          continue;
        }
        visited.add(current);

        // Find all nodes that current node connects to
        for (Map.Entry<String, List<String>> entry : incomingEdgesMap.entrySet()) {
          if (entry.getValue().contains(current)) {
            String nextNode = entry.getKey();
            if (!visited.contains(nextNode)) {
              queue.offer(nextNode);
            }
          }
        }
      }

      return false;
    }

    public void validate() {
      for (WorkflowNodeDefinitionInterface nodeDefinition : nodeMap.values()) {
        validateNode(nodeDefinition);
      }
    }
  }
}
