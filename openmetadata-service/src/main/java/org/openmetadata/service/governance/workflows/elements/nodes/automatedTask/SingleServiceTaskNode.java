package org.openmetadata.service.governance.workflows.elements.nodes.automatedTask;

import static org.openmetadata.service.governance.workflows.Workflow.getFlowableElementId;

import org.flowable.bpmn.model.BoundaryEvent;
import org.flowable.bpmn.model.BpmnModel;
import org.flowable.bpmn.model.EndEvent;
import org.flowable.bpmn.model.Process;
import org.flowable.bpmn.model.SequenceFlow;
import org.flowable.bpmn.model.ServiceTask;
import org.flowable.bpmn.model.StartEvent;
import org.flowable.bpmn.model.SubProcess;
import org.openmetadata.service.governance.workflows.elements.NodeInterface;
import org.openmetadata.service.governance.workflows.flowable.builders.EndEventBuilder;
import org.openmetadata.service.governance.workflows.flowable.builders.StartEventBuilder;
import org.openmetadata.service.governance.workflows.flowable.builders.SubProcessBuilder;

// The stage-listener flags are separate because RollbackEntityTask attaches stage listeners to its
// SubProcess but never to its boundary event, and that shape is already in deployed BPMN.
public abstract class SingleServiceTaskNode implements NodeInterface {
  private final SubProcess subProcess;
  private final BoundaryEvent runtimeExceptionBoundaryEvent;

  protected SingleServiceTaskNode(
      String subProcessId,
      ServiceTask serviceTask,
      boolean storeStageStatus,
      boolean boundaryStoresStage) {
    SubProcess wrapper = wrap(subProcessId, serviceTask);
    if (storeStageStatus) {
      attachWorkflowInstanceStageListeners(wrapper);
    }
    this.runtimeExceptionBoundaryEvent =
        getRuntimeExceptionBoundaryEvent(wrapper, boundaryStoresStage);
    this.subProcess = wrapper;
  }

  private static SubProcess wrap(String subProcessId, ServiceTask serviceTask) {
    SubProcess wrapper = new SubProcessBuilder().id(subProcessId).build();
    StartEvent startEvent =
        new StartEventBuilder().id(getFlowableElementId(subProcessId, "startEvent")).build();
    EndEvent endEvent =
        new EndEventBuilder().id(getFlowableElementId(subProcessId, "endEvent")).build();

    wrapper.addFlowElement(startEvent);
    wrapper.addFlowElement(serviceTask);
    wrapper.addFlowElement(endEvent);
    wrapper.addFlowElement(new SequenceFlow(startEvent.getId(), serviceTask.getId()));
    wrapper.addFlowElement(new SequenceFlow(serviceTask.getId(), endEvent.getId()));
    return wrapper;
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
