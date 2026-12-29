package org.openmetadata.service.governance.workflows.elements;

import static org.openmetadata.service.governance.workflows.Workflow.RESULT_VARIABLE;
import static org.openmetadata.service.governance.workflows.WorkflowVariableHandler.getNamespacedVariableName;

import lombok.extern.slf4j.Slf4j;
import org.flowable.bpmn.model.BpmnModel;
import org.flowable.bpmn.model.Process;
import org.flowable.bpmn.model.SequenceFlow;
import org.openmetadata.common.utils.CommonUtil;
import org.openmetadata.service.governance.workflows.BatchExecutionPlan;
import org.openmetadata.service.governance.workflows.WorkflowExpressionValidator;

@Slf4j
public class Edge {
  private final SequenceFlow edge;

  public Edge(org.openmetadata.schema.governance.workflows.elements.EdgeDefinition edgeDefinition) {
    this(edgeDefinition, false);
  }

  /**
   * {@code branchesByOutcome} marks an edge leaving a batch condition that splits its batch into
   * both outcomes, see {@link BatchExecutionPlan}: the edge is taken when its outcome's branch
   * received entities, so both edges are taken when the batch has entities of both outcomes.
   */
  public Edge(
      org.openmetadata.schema.governance.workflows.elements.EdgeDefinition edgeDefinition,
      boolean branchesByOutcome) {
    SequenceFlow edge = new SequenceFlow(edgeDefinition.getFrom(), edgeDefinition.getTo());
    if (!CommonUtil.nullOrEmpty(edgeDefinition.getCondition())) {
      String conditionExpression =
          getFlowableCondition(
              edgeDefinition.getFrom(), edgeDefinition.getCondition(), branchesByOutcome);
      edge.setConditionExpression(conditionExpression);
      LOG.debug(
          "[WorkflowEdge] Created conditional edge from='{}' to='{}' with condition='{}' expression='{}'",
          edgeDefinition.getFrom(),
          edgeDefinition.getTo(),
          edgeDefinition.getCondition(),
          conditionExpression);
    } else {
      LOG.debug(
          "[WorkflowEdge] Created unconditional edge from='{}' to='{}'",
          edgeDefinition.getFrom(),
          edgeDefinition.getTo());
    }
    this.edge = edge;
  }

  private String getFlowableCondition(String from, String condition, boolean branchesByOutcome) {
    if (!WorkflowExpressionValidator.isSafeNodeReference(from)) {
      throw new IllegalArgumentException(
          String.format("[WorkflowEdge] Unsafe edge source node reference: '%s'", from));
    }
    if (!WorkflowExpressionValidator.isSafeCondition(condition)) {
      throw new IllegalArgumentException(
          String.format("[WorkflowEdge] Unsafe edge condition: '%s'", condition));
    }
    String expression;
    String variableName;
    if (branchesByOutcome) {
      variableName =
          getNamespacedVariableName(
              BatchExecutionPlan.branchNamespace(from, condition),
              BatchExecutionPlan.BRANCH_TAKEN_VARIABLE);
      expression = String.format("${%s}", variableName);
    } else {
      variableName = getNamespacedVariableName(from, RESULT_VARIABLE);
      expression = String.format("${%s == '%s'}", variableName, condition);
    }
    LOG.debug(
        "[WorkflowEdge] Condition expression: checking if variable '{}' equals '{}'",
        variableName,
        condition);
    return expression;
  }

  public void addToWorkflow(BpmnModel model, Process process) {
    process.addFlowElement(edge);
  }
}
