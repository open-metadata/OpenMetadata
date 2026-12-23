package org.openmetadata.service.governance.workflows.elements.triggers;

import static org.openmetadata.service.governance.workflows.Workflow.CHANGED_BY_BOT_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.CHANGE_REQUEST_ID_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.CHANGE_REQUEST_REVISION_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.CHANGE_REQUEST_WORKFLOW_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.EXCEPTION_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.GLOBAL_NAMESPACE;
import static org.openmetadata.service.governance.workflows.Workflow.INHERITED_CHANGE_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.RELATED_ENTITY_ID_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.RELATED_ENTITY_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.TRIGGERING_EVENT_TYPE_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.TRIGGERING_VERSION_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.UPDATED_BY_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.WORKFLOW_RUNTIME_EXCEPTION;
import static org.openmetadata.service.governance.workflows.Workflow.getFlowableElementId;
import static org.openmetadata.service.governance.workflows.WorkflowVariableHandler.getNamespacedVariableName;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.flowable.bpmn.model.BoundaryEvent;
import org.flowable.bpmn.model.BpmnModel;
import org.flowable.bpmn.model.CallActivity;
import org.flowable.bpmn.model.EndEvent;
import org.flowable.bpmn.model.ErrorEventDefinition;
import org.flowable.bpmn.model.FieldExtension;
import org.flowable.bpmn.model.FlowableListener;
import org.flowable.bpmn.model.IOParameter;
import org.flowable.bpmn.model.Process;
import org.flowable.bpmn.model.SequenceFlow;
import org.flowable.bpmn.model.ServiceTask;
import org.flowable.bpmn.model.Signal;
import org.flowable.bpmn.model.SignalEventDefinition;
import org.flowable.bpmn.model.StartEvent;
import org.openmetadata.schema.governance.workflows.elements.triggers.Config;
import org.openmetadata.schema.governance.workflows.elements.triggers.Event;
import org.openmetadata.schema.governance.workflows.elements.triggers.EventBasedEntityTriggerDefinition;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.governance.approval.ChangeRequestKeys;
import org.openmetadata.service.governance.approval.GovernanceApprovalRegistry;
import org.openmetadata.service.governance.workflows.LifecycleRestart;
import org.openmetadata.service.governance.workflows.SubWorkflowFailureListener;
import org.openmetadata.service.governance.workflows.elements.TriggerInterface;
import org.openmetadata.service.governance.workflows.elements.triggers.impl.FilterEntityImpl;
import org.openmetadata.service.governance.workflows.flowable.builders.CallActivityBuilder;
import org.openmetadata.service.governance.workflows.flowable.builders.EndEventBuilder;
import org.openmetadata.service.governance.workflows.flowable.builders.FieldExtensionBuilder;
import org.openmetadata.service.governance.workflows.flowable.builders.ServiceTaskBuilder;
import org.openmetadata.service.governance.workflows.flowable.builders.SignalBuilder;
import org.openmetadata.service.governance.workflows.flowable.builders.StartEventBuilder;

@Slf4j
public class EventBasedEntityTrigger implements TriggerInterface {
  private final Process process;
  @Getter private final String triggerWorkflowId;
  private final List<StartEvent> startEvents = new ArrayList<>();
  private final List<Signal> signals = new ArrayList<>();

  public static String PASSES_FILTER_VARIABLE = "passesFilter";

  private static final List<String> CHANGE_REQUEST_VARIABLES =
      List.of(
          UPDATED_BY_VARIABLE,
          CHANGE_REQUEST_ID_VARIABLE,
          CHANGE_REQUEST_REVISION_VARIABLE,
          CHANGE_REQUEST_WORKFLOW_VARIABLE);

  private final EventBasedEntityTriggerDefinition triggerDefinition;

  public EventBasedEntityTrigger(
      String mainWorkflowName,
      String triggerWorkflowId,
      EventBasedEntityTriggerDefinition triggerDefinition) {
    this(mainWorkflowName, triggerWorkflowId, triggerDefinition, Set.of());
  }

  /** {@code excludedEntityTypes} are configured entity types that get no start event. */
  public EventBasedEntityTrigger(
      String mainWorkflowName,
      String triggerWorkflowId,
      EventBasedEntityTriggerDefinition triggerDefinition,
      Set<String> excludedEntityTypes) {
    this(mainWorkflowName, triggerWorkflowId, triggerDefinition, false, excludedEntityTypes);
  }

  /**
   * {@code changeRequestHook} starts the trigger from submitted change requests instead of entity
   * change events, for a workflow that holds edits for approval.
   */
  public EventBasedEntityTrigger(
      String mainWorkflowName,
      String triggerWorkflowId,
      EventBasedEntityTriggerDefinition triggerDefinition,
      boolean changeRequestHook,
      Set<String> excludedEntityTypes) {
    this(
        mainWorkflowName,
        triggerWorkflowId,
        triggerDefinition,
        changeRequestHook,
        excludedEntityTypes,
        false);
  }

  /**
   * {@code lifecyclePlaybook} also starts the trigger when an approved status request moves an
   * entity, so the lifecycle carries on from the stage the request moved it to.
   */
  public EventBasedEntityTrigger(
      String mainWorkflowName,
      String triggerWorkflowId,
      EventBasedEntityTriggerDefinition triggerDefinition,
      boolean changeRequestHook,
      Set<String> excludedEntityTypes,
      boolean lifecyclePlaybook) {
    this.triggerDefinition = triggerDefinition;
    Process process = new Process();
    process.setId(triggerWorkflowId);
    process.setName(triggerWorkflowId);
    attachWorkflowInstanceListeners(process);

    setStartEvents(
        triggerWorkflowId,
        mainWorkflowName,
        triggerDefinition,
        changeRequestHook,
        excludedEntityTypes,
        lifecyclePlaybook);

    ServiceTask filterTask = getFilterTask(triggerWorkflowId, triggerDefinition);
    process.addFlowElement(filterTask);

    CallActivity workflowTrigger =
        getWorkflowTrigger(
            triggerWorkflowId, mainWorkflowName, triggerDefinition.getOutput(), changeRequestHook);
    process.addFlowElement(workflowTrigger);

    ErrorEventDefinition runtimeExceptionDefinition = new ErrorEventDefinition();
    runtimeExceptionDefinition.setErrorCode(WORKFLOW_RUNTIME_EXCEPTION);

    BoundaryEvent runtimeExceptionBoundaryEvent = new BoundaryEvent();
    runtimeExceptionBoundaryEvent.setId(
        getFlowableElementId(workflowTrigger.getId(), "runtimeExceptionBoundaryEvent"));
    runtimeExceptionBoundaryEvent.addEventDefinition(runtimeExceptionDefinition);

    runtimeExceptionBoundaryEvent.setAttachedToRef(workflowTrigger);
    for (FlowableListener listener : getWorkflowInstanceListeners(List.of("end"))) {
      runtimeExceptionBoundaryEvent.getExecutionListeners().add(listener);
    }
    process.addFlowElement(runtimeExceptionBoundaryEvent);

    EndEvent errorEndEvent =
        new EndEventBuilder().id(getFlowableElementId(triggerWorkflowId, "errorEndEvent")).build();
    process.addFlowElement(errorEndEvent);

    EndEvent endEvent =
        new EndEventBuilder().id(getFlowableElementId(triggerWorkflowId, "endEvent")).build();
    process.addFlowElement(endEvent);

    // Start Events -> FilterTask
    for (StartEvent startEvent : startEvents) {
      process.addFlowElement(startEvent);
      process.addFlowElement(new SequenceFlow(startEvent.getId(), filterTask.getId()));
    }

    SequenceFlow filterPassed = new SequenceFlow(filterTask.getId(), workflowTrigger.getId());
    filterPassed.setConditionExpression(String.format("${%s}", PASSES_FILTER_VARIABLE));

    SequenceFlow filterNotPassed = new SequenceFlow(filterTask.getId(), endEvent.getId());
    filterNotPassed.setConditionExpression(String.format("${!%s}", PASSES_FILTER_VARIABLE));

    // FilterTask -> WorkflowTrigger (if passes filter)
    process.addFlowElement(filterPassed);
    // FilterTask -> End (if not passes filter)
    process.addFlowElement(filterNotPassed);
    // WorkflowTrigger -> End
    process.addFlowElement(new SequenceFlow(workflowTrigger.getId(), endEvent.getId()));
    process.addFlowElement(
        new SequenceFlow(runtimeExceptionBoundaryEvent.getId(), errorEndEvent.getId()));

    this.process = process;
    this.triggerWorkflowId = triggerWorkflowId;
  }

  private void setStartEvents(
      String workflowTriggerId,
      String mainWorkflowName,
      EventBasedEntityTriggerDefinition triggerDefinition,
      boolean changeRequestHook,
      Set<String> excludedEntityTypes,
      boolean lifecyclePlaybook) {
    List<String> entityTypes =
        getEntityTypesFromConfig(triggerDefinition.getConfig()).stream()
            .filter(entityType -> !excludedEntityTypes.contains(entityType))
            .toList();
    for (String entityType : entityTypes) {
      for (String signalId :
          signalIdsFor(mainWorkflowName, entityType, triggerDefinition, changeRequestHook)) {
        addStartEvent(workflowTriggerId, entityType, signalId, false);
      }
      if (startsOnInheritedChanges(triggerDefinition, changeRequestHook)) {
        // Children reached by one parent change are started in pages, so each start only queues
        // the run: the engine's job executor filters and runs it, and no page waits on a run.
        addStartEvent(workflowTriggerId, entityType, getInheritedChangeSignalId(entityType), true);
      }
      if (lifecyclePlaybook && !changeRequestHook) {
        addStartEvent(
            workflowTriggerId,
            entityType,
            LifecycleRestart.signalId(mainWorkflowName, entityType),
            false);
      }
    }
  }

  /**
   * Whether a workflow also starts for an entity when a field it inherits changes on a parent. An
   * inherited change is an update the parent made, so every workflow that starts from change events
   * and listens to updates starts on it; one holding edits for approval starts from change requests
   * alone. The deployed trigger and the fan-out that signals it both decide with this.
   */
  public static boolean startsOnInheritedChanges(
      final Collection<String> events, final boolean holdsChanges) {
    return !holdsChanges && events != null && events.contains(Event.UPDATED.toString());
  }

  private static boolean startsOnInheritedChanges(
      EventBasedEntityTriggerDefinition triggerDefinition, boolean changeRequestHook) {
    final Config config = triggerDefinition.getConfig();
    return config != null
        && config.getEvents() != null
        && startsOnInheritedChanges(
            config.getEvents().stream().map(Event::toString).toList(), changeRequestHook);
  }

  // A hook workflow reviews change requests only; it never starts from persisted change events,
  // and reactive workflows never start from a change request.
  private List<String> signalIdsFor(
      String mainWorkflowName,
      String entityType,
      EventBasedEntityTriggerDefinition triggerDefinition,
      boolean changeRequestHook) {
    return changeRequestHook
        ? List.of(ChangeRequestKeys.submittedSignalId(mainWorkflowName, entityType))
        : triggerDefinition.getConfig().getEvents().stream()
            .map(event -> getEntitySignalId(entityType, event.toString()))
            .toList();
  }

  private void addStartEvent(
      String workflowTriggerId, String entityType, String signalId, boolean queued) {
    Signal signal = new SignalBuilder().id(signalId).build();
    SignalEventDefinition signalEventDefinition = new SignalEventDefinition();
    signalEventDefinition.setSignalRef(signal.getId());
    String startEventId =
        getFlowableElementId(
            workflowTriggerId, String.format("%s-%s-%s", entityType, signalId, "start"));
    StartEvent startEvent = new StartEventBuilder().id(startEventId).build();
    startEvent.getEventDefinitions().add(signalEventDefinition);
    startEvent.setAsynchronousLeave(queued);
    this.startEvents.add(startEvent);
    this.signals.add(signal);
  }

  // Read the way the approval gate reads them, including the deprecated single entityType, so a
  // change request the gate holds for this workflow always has a start event to deliver to.
  private List<String> getEntityTypesFromConfig(Object configObj) {
    List<String> entityTypes =
        GovernanceApprovalRegistry.targetEntityTypes(JsonUtils.valueToTree(configObj));
    if (entityTypes.isEmpty()) {
      LOG.debug("No entityTypes found in workflow trigger configuration");
    }
    return entityTypes;
  }

  private CallActivity getWorkflowTrigger(
      String triggerWorkflowId,
      String mainWorkflowName,
      Set<String> triggerOutputs,
      boolean changeRequestHook) {
    CallActivity workflowTrigger =
        new CallActivityBuilder()
            .id(getFlowableElementId(triggerWorkflowId, "workflowTrigger"))
            .calledElement(mainWorkflowName)
            .inheritBusinessKey(true)
            .build();

    List<IOParameter> inputParameters = new ArrayList<>();

    // ALWAYS pass relatedEntity for backward compatibility
    IOParameter relatedEntityParam = new IOParameter();
    relatedEntityParam.setSource(
        getNamespacedVariableName(GLOBAL_NAMESPACE, RELATED_ENTITY_VARIABLE));
    relatedEntityParam.setTarget(
        getNamespacedVariableName(GLOBAL_NAMESPACE, RELATED_ENTITY_VARIABLE));
    inputParameters.add(relatedEntityParam);

    // ALWAYS pass relatedEntityId so nodes can resolve the entity by its immutable id, keeping
    // approval correct after the entity is moved or renamed (the FQN changes, the id does not).
    IOParameter relatedEntityIdParam = new IOParameter();
    relatedEntityIdParam.setSource(
        getNamespacedVariableName(GLOBAL_NAMESPACE, RELATED_ENTITY_ID_VARIABLE));
    relatedEntityIdParam.setTarget(
        getNamespacedVariableName(GLOBAL_NAMESPACE, RELATED_ENTITY_ID_VARIABLE));
    inputParameters.add(relatedEntityIdParam);

    // The main workflow's nodes judge the change of the version the event produced.
    if (!triggerOutputs.contains(TRIGGERING_VERSION_VARIABLE)) {
      inputParameters.add(passThrough(TRIGGERING_VERSION_VARIABLE));
    }
    if (!triggerOutputs.contains(TRIGGERING_EVENT_TYPE_VARIABLE)) {
      inputParameters.add(passThrough(TRIGGERING_EVENT_TYPE_VARIABLE));
    }
    if (!triggerOutputs.contains(CHANGED_BY_BOT_VARIABLE)) {
      inputParameters.add(passThrough(CHANGED_BY_BOT_VARIABLE));
    }
    if (startsOnInheritedChanges(triggerDefinition, changeRequestHook)) {
      inputParameters.add(passThrough(INHERITED_CHANGE_VARIABLE));
    }

    // Dynamically add any additional outputs declared in trigger - Eg updatedBy in
    // GlossaryTermApprovalWorkflow
    for (String triggerOutput : triggerOutputs) {
      if (!RELATED_ENTITY_VARIABLE.equals(
          triggerOutput)) { // Skip relatedEntity (already added above)
        IOParameter inputParameter = new IOParameter();
        inputParameter.setSource(getNamespacedVariableName(GLOBAL_NAMESPACE, triggerOutput));
        inputParameter.setTarget(getNamespacedVariableName(GLOBAL_NAMESPACE, triggerOutput));
        inputParameters.add(inputParameter);
      }
    }

    // A hook workflow's nodes need the change request the run reviews, whatever the trigger lists.
    if (changeRequestHook) {
      for (String variable : CHANGE_REQUEST_VARIABLES) {
        if (!triggerOutputs.contains(variable)) {
          inputParameters.add(passThrough(variable));
        }
      }
    }

    IOParameter outputParameter = new IOParameter();
    outputParameter.setSource(getNamespacedVariableName(GLOBAL_NAMESPACE, EXCEPTION_VARIABLE));
    outputParameter.setTarget(getNamespacedVariableName(GLOBAL_NAMESPACE, EXCEPTION_VARIABLE));

    workflowTrigger.setInParameters(inputParameters);
    workflowTrigger.setOutParameters(
        List.of(outputParameter, SubWorkflowFailureListener.outParameter()));
    workflowTrigger.getExecutionListeners().add(SubWorkflowFailureListener.endListener());

    return workflowTrigger;
  }

  private ServiceTask getFilterTask(
      String workflowTriggerId, EventBasedEntityTriggerDefinition triggerDefinition) {

    ServiceTask serviceTask =
        new ServiceTaskBuilder()
            .id(getFlowableElementId(workflowTriggerId, "filterTask"))
            .implementation(FilterEntityImpl.class.getName())
            .build();

    Config triggerConfig = triggerDefinition.getConfig();

    if (triggerConfig != null) {
      if (triggerConfig.getExclude() != null && !triggerConfig.getExclude().isEmpty()) {
        FieldExtension excludedFilterExpr =
            new FieldExtensionBuilder()
                .fieldName("excludedFieldsExpr")
                .fieldValue(JsonUtils.pojoToJson(triggerDefinition.getConfig().getExclude()))
                .build();
        serviceTask.getFieldExtensions().add(excludedFilterExpr);
      }
      if (triggerConfig.getInclude() != null) {
        FieldExtension includeFieldsExtension =
            new FieldExtensionBuilder()
                .fieldName("includeFieldsExpr")
                .fieldValue(JsonUtils.pojoToJson(triggerConfig.getInclude()))
                .build();
        serviceTask.getFieldExtensions().add(includeFieldsExtension);
      }
      if (triggerConfig.getFilter() != null) {
        // Filter is now a map of entity-specific filters
        FieldExtension filterExpr =
            new FieldExtensionBuilder()
                .fieldName("filterExpr")
                .fieldValue(JsonUtils.pojoToJson(triggerConfig.getFilter()))
                .build();
        serviceTask.getFieldExtensions().add(filterExpr);
      }
    }

    return serviceTask;
  }

  private static IOParameter passThrough(String variable) {
    IOParameter parameter = new IOParameter();
    parameter.setSource(getNamespacedVariableName(GLOBAL_NAMESPACE, variable));
    parameter.setTarget(getNamespacedVariableName(GLOBAL_NAMESPACE, variable));
    return parameter;
  }

  /**
   * Id of the signal that starts the trigger for an entity of {@code entityType} when a field it
   * inherits changed on a parent; every trigger that starts on inherited changes listens.
   */
  public static String getInheritedChangeSignalId(String entityType) {
    return getEntitySignalId(entityType, "InheritedUpdated");
  }

  /** Id of the signal a change event of {@code entityType} sends to start the trigger. */
  public static String getEntitySignalId(String entityType, String event) {
    return String.format("%s-entity%s", entityType, event);
  }

  @Override
  public void addToWorkflow(BpmnModel model) {
    model.addProcess(process);
    for (Signal signal : signals) {
      model.addSignal(signal);
    }
  }
}
