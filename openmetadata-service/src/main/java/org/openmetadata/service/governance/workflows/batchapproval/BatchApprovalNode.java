package org.openmetadata.service.governance.workflows.batchapproval;

import static org.openmetadata.service.governance.workflows.Workflow.getFlowableElementId;
import static org.openmetadata.service.governance.workflows.WorkflowVariableHandler.getNamespacedVariableName;

import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import org.flowable.bpmn.model.BoundaryEvent;
import org.flowable.bpmn.model.BpmnModel;
import org.flowable.bpmn.model.EndEvent;
import org.flowable.bpmn.model.EventGateway;
import org.flowable.bpmn.model.ExclusiveGateway;
import org.flowable.bpmn.model.FieldExtension;
import org.flowable.bpmn.model.FlowElement;
import org.flowable.bpmn.model.IntermediateCatchEvent;
import org.flowable.bpmn.model.Process;
import org.flowable.bpmn.model.SequenceFlow;
import org.flowable.bpmn.model.ServiceTask;
import org.flowable.bpmn.model.StartEvent;
import org.flowable.bpmn.model.SubProcess;
import org.openmetadata.schema.governance.workflows.WorkflowConfiguration;
import org.openmetadata.schema.governance.workflows.elements.EdgeDefinition;
import org.openmetadata.schema.governance.workflows.elements.nodes.userTask.Config__1;
import org.openmetadata.schema.governance.workflows.elements.nodes.userTask.UserApprovalTaskDefinition;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.governance.workflows.BatchExecutionPlan.NodeMode;
import org.openmetadata.service.governance.workflows.Workflow;
import org.openmetadata.service.governance.workflows.elements.NodeInterface;
import org.openmetadata.service.governance.workflows.elements.nodes.userTask.UserApprovalTask;
import org.openmetadata.service.governance.workflows.flowable.builders.EndEventBuilder;
import org.openmetadata.service.governance.workflows.flowable.builders.ExclusiveGatewayBuilder;
import org.openmetadata.service.governance.workflows.flowable.builders.FieldExtensionBuilder;
import org.openmetadata.service.governance.workflows.flowable.builders.IntermediateCatchEventBuilder;
import org.openmetadata.service.governance.workflows.flowable.builders.ServiceTaskBuilder;
import org.openmetadata.service.governance.workflows.flowable.builders.StartEventBuilder;
import org.openmetadata.service.governance.workflows.flowable.builders.SubProcessBuilder;
import org.openmetadata.service.governance.workflows.instance.WorkflowInstanceControl;

/**
 * An approval node of a periodic workflow that runs once per batch. The batch adds its entities to
 * the run's one batch approval task and waits, holding no job or thread, until every one of them is
 * decided; then the approved and rejected entities leave on the node's edges as a check's do.
 *
 * <pre>
 * start -> open -> collect (async) -> decided? -> end
 *                     ^                  | no
 *                     +--- message ---- event gateway
 *                     +--- recheck ----+
 * </pre>
 *
 * The message is sent when the last item of the batch is decided; the recheck timer resumes a batch
 * whose message was lost.
 */
public class BatchApprovalNode implements NodeInterface {
  // How long a batch waits for its message before it reads its items again.
  static final String RECHECK_INTERVAL = "PT15M";

  private final SubProcess subProcess;
  private final BoundaryEvent runtimeExceptionBoundaryEvent;

  public BatchApprovalNode(
      UserApprovalTaskDefinition node,
      WorkflowConfiguration config,
      NodeMode batchMode,
      List<EdgeDefinition> edges) {
    String name = node.getName();
    SubProcess wrapper = new SubProcessBuilder().id(name).build();
    ServiceTask open = openTask(node, batchMode);
    ServiceTask collect = collectTask(node, batchMode, edges);
    addFlow(wrapper, open, collect);
    if (config.getStoreStageStatus()) {
      attachWorkflowInstanceStageListeners(wrapper);
    }
    this.runtimeExceptionBoundaryEvent =
        getRuntimeExceptionBoundaryEvent(wrapper, config.getStoreStageStatus());
    this.subProcess = wrapper;
  }

  private static void addFlow(SubProcess wrapper, ServiceTask open, ServiceTask collect) {
    String name = wrapper.getId();
    StartEvent start = new StartEventBuilder().id(getFlowableElementId(name, "startEvent")).build();
    EndEvent end = new EndEventBuilder().id(getFlowableElementId(name, "endEvent")).build();
    ExclusiveGateway decided =
        new ExclusiveGatewayBuilder().id(getFlowableElementId(name, "decided")).build();
    EventGateway waitForDecisions = new EventGateway();
    waitForDecisions.setId(getFlowableElementId(name, "waitForDecisions"));
    IntermediateCatchEvent message =
        new IntermediateCatchEventBuilder()
            .id(getFlowableElementId(name, "decisionsMessage"))
            .messageExpression(WorkflowInstanceControl.BATCH_DECISION_MESSAGE)
            .build();
    IntermediateCatchEvent recheck =
        new IntermediateCatchEventBuilder()
            .id(getFlowableElementId(name, "recheck"))
            .timerDuration(RECHECK_INTERVAL)
            .build();
    List<FlowElement> elements =
        List.of(start, open, collect, decided, waitForDecisions, message, recheck, end);
    elements.forEach(wrapper::addFlowElement);

    wrapper.addFlowElement(new SequenceFlow(start.getId(), open.getId()));
    wrapper.addFlowElement(new SequenceFlow(open.getId(), collect.getId()));
    wrapper.addFlowElement(new SequenceFlow(collect.getId(), decided.getId()));
    SequenceFlow done = new SequenceFlow(decided.getId(), end.getId());
    done.setConditionExpression(
        "${%s}"
            .formatted(
                getNamespacedVariableName(name, CollectBatchDecisionsImpl.DECIDED_VARIABLE)));
    SequenceFlow wait = new SequenceFlow(decided.getId(), waitForDecisions.getId());
    wait.setId(getFlowableElementId(name, "keepWaiting"));
    decided.setDefaultFlow(wait.getId());
    wrapper.addFlowElement(done);
    wrapper.addFlowElement(wait);
    wrapper.addFlowElement(new SequenceFlow(waitForDecisions.getId(), message.getId()));
    wrapper.addFlowElement(new SequenceFlow(waitForDecisions.getId(), recheck.getId()));
    wrapper.addFlowElement(new SequenceFlow(message.getId(), collect.getId()));
    wrapper.addFlowElement(new SequenceFlow(recheck.getId(), collect.getId()));
  }

  private static ServiceTask openTask(UserApprovalTaskDefinition node, NodeMode batchMode) {
    Config__1 config = node.getConfig();
    ServiceTask open =
        new ServiceTaskBuilder()
            .id(getFlowableElementId(node.getName(), "openBatchApproval"))
            .implementation(OpenBatchApprovalImpl.class.getName())
            .addFieldExtension(field("inputNamespaceMapExpr", inputNamespaceMap(node)))
            .addFieldExtension(
                field(
                    "assigneesExpr",
                    JsonUtils.pojoToJson(
                        UserApprovalTask.transformAssigneesForFlowable(config.getAssignees()))))
            .addFieldExtension(
                field("approvalThresholdExpr", thresholdOf(config.getApprovalThreshold())))
            .addFieldExtension(
                field("rejectionThresholdExpr", thresholdOf(config.getRejectionThreshold())))
            .addFieldExtension(
                field(
                    "nodeDisplayNameExpr",
                    Optional.ofNullable(node.getDisplayName()).orElse(node.getName())))
            .build();
    new NodeMode(batchMode.batch(), null, batchMode.batchSource(), null).addTo(open);
    return open;
  }

  // Asynchronous, so a message or a timer only plans the read of the decisions; the read and the
  // work after the node run in the batch's own job.
  private static ServiceTask collectTask(
      UserApprovalTaskDefinition node, NodeMode batchMode, List<EdgeDefinition> edges) {
    Outcomes outcomes = Outcomes.of(node.getName(), edges);
    ServiceTask collect =
        new ServiceTaskBuilder()
            .id(getFlowableElementId(node.getName(), "collectBatchDecisions"))
            .implementation(CollectBatchDecisionsImpl.class.getName())
            .addFieldExtension(field("inputNamespaceMapExpr", inputNamespaceMap(node)))
            .addFieldExtension(field("approveOutcomeExpr", outcomes.approve()))
            .addFieldExtension(field("rejectOutcomeExpr", outcomes.reject()))
            .setAsync(true)
            .exclusive(true)
            .build();
    batchMode.addTo(collect);
    return collect;
  }

  /** The names the node's edges give the two decisions: approve and reject, or true and false. */
  record Outcomes(String approve, String reject) {
    static Outcomes of(String nodeName, List<EdgeDefinition> edges) {
      boolean named =
          edges.stream()
              .filter(edge -> nodeName.equals(edge.getFrom()))
              .map(EdgeDefinition::getCondition)
              .anyMatch(
                  condition ->
                      Workflow.APPROVE_CONDITION.equals(condition)
                          || Workflow.REJECT_CONDITION.equals(condition));
      return named
          ? new Outcomes(Workflow.APPROVE_CONDITION, Workflow.REJECT_CONDITION)
          : new Outcomes(Workflow.LEGACY_APPROVE_CONDITION, Workflow.LEGACY_REJECT_CONDITION);
    }
  }

  private static String inputNamespaceMap(UserApprovalTaskDefinition node) {
    return JsonUtils.pojoToJson(
        node.getInputNamespaceMap() != null ? node.getInputNamespaceMap() : new HashMap<>());
  }

  private static String thresholdOf(Integer threshold) {
    return String.valueOf(threshold == null ? 1 : Math.max(1, threshold));
  }

  private static FieldExtension field(String name, String value) {
    return new FieldExtensionBuilder().fieldName(name).fieldValue(value).build();
  }

  @Override
  public BoundaryEvent getRuntimeExceptionBoundaryEvent() {
    return runtimeExceptionBoundaryEvent;
  }

  @Override
  public void addToWorkflow(BpmnModel model, Process process) {
    process.addFlowElement(subProcess);
    process.addFlowElement(runtimeExceptionBoundaryEvent);
  }
}
