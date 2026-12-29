package org.openmetadata.service.governance.workflows.elements.triggers;

import static org.openmetadata.service.governance.workflows.Workflow.ENTITY_LIST_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.EXCEPTION_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.GLOBAL_NAMESPACE;
import static org.openmetadata.service.governance.workflows.Workflow.RELATED_ENTITY_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.getFlowableElementId;
import static org.openmetadata.service.governance.workflows.WorkflowVariableHandler.getNamespacedVariableName;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.flowable.bpmn.model.BpmnModel;
import org.flowable.bpmn.model.CallActivity;
import org.flowable.bpmn.model.EndEvent;
import org.flowable.bpmn.model.FieldExtension;
import org.flowable.bpmn.model.FlowNode;
import org.flowable.bpmn.model.IOParameter;
import org.flowable.bpmn.model.IntermediateCatchEvent;
import org.flowable.bpmn.model.MultiInstanceLoopCharacteristics;
import org.flowable.bpmn.model.ParallelGateway;
import org.flowable.bpmn.model.Process;
import org.flowable.bpmn.model.SequenceFlow;
import org.flowable.bpmn.model.ServiceTask;
import org.flowable.bpmn.model.StartEvent;
import org.flowable.bpmn.model.TimerEventDefinition;
import org.openmetadata.schema.entity.app.AppSchedule;
import org.openmetadata.schema.entity.app.ScheduleTimeline;
import org.openmetadata.schema.governance.workflows.elements.triggers.PeriodicBatchEntityTriggerDefinition;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.apps.scheduler.AppScheduler;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.governance.workflows.SubWorkflowFailureListener;
import org.openmetadata.service.governance.workflows.elements.TriggerInterface;
import org.openmetadata.service.governance.workflows.elements.triggers.impl.FetchEntitiesImpl;
import org.openmetadata.service.governance.workflows.flowable.builders.CallActivityBuilder;
import org.openmetadata.service.governance.workflows.flowable.builders.EndEventBuilder;
import org.openmetadata.service.governance.workflows.flowable.builders.FieldExtensionBuilder;
import org.openmetadata.service.governance.workflows.flowable.builders.IntermediateCatchEventBuilder;
import org.openmetadata.service.governance.workflows.flowable.builders.MultiInstanceLoopCharacteristicsBuilder;
import org.openmetadata.service.governance.workflows.flowable.builders.ParallelGatewayBuilder;
import org.openmetadata.service.governance.workflows.flowable.builders.ServiceTaskBuilder;
import org.openmetadata.service.governance.workflows.flowable.builders.StartEventBuilder;
import org.openmetadata.service.util.TimezoneUtil;
import org.quartz.CronTrigger;

@Slf4j
public class PeriodicBatchEntityTrigger implements TriggerInterface {
  private final List<Process> processes = new ArrayList<>();

  @Getter private final String triggerWorkflowId;
  private final BatchRun batchRun;
  public static String HAS_FINISHED_VARIABLE = "hasFinished";
  public static String CARDINALITY_VARIABLE = "numberOfEntities";
  public static String COLLECTION_VARIABLE = "entityList";

  /** Whether a fetch found room for another batch; read only when batches run side by side. */
  public static final String BATCH_SLOT_FREE_VARIABLE = "batchSlotFree";

  /**
   * Batches of one run that work at the same time when they run side by side. A batch waiting on
   * a person does not count. The work inside every batch is bounded again by the permits all
   * batch nodes of the server share ({@code BatchParallelism}), so more batches in flight would
   * queue on those permits rather than go faster, and would hold more of the workflow executor's
   * threads that other workflows need.
   */
  static final int MAX_WORKING_BATCHES = 2;

  /** Element names in the trigger process, as {@code <processId>.<name>}. */
  public static final String FETCH_TASK = "fetchEntityTask";

  public static final String WAIT_FOR_SLOT = "waitForBatchSlot";

  // Flowable acquires timer jobs every few seconds, so a shorter wait would not be shorter.
  private static final String BATCH_SLOT_WAIT = "PT5S";

  /** How the trigger runs the main workflow for the entities each fetch returns. */
  public enum BatchRun {
    /** One main process per entity; the next fetch waits for all of them to end. */
    PER_ENTITY,
    /** One main process per batch; the next fetch waits for it to end. */
    ONE_BATCH_AT_A_TIME,
    /**
     * One main process per batch, started without waiting for the batches before it, so a batch
     * waiting on a person does not hold up the rest of the run.
     */
    SIDE_BY_SIDE;

    boolean oncePerBatch() {
      return this != PER_ENTITY;
    }
  }

  /**
   * Upper bound on the entities fetched per loop iteration in single execution mode. Each iteration
   * hands its whole list to one run of the main workflow, processed inside one async job; the
   * bound keeps the work of that one job bounded, and the trigger's {@code searchAfter}
   * cursor, committed between iterations, records how far the run has progressed.
   */
  static final int MAX_SINGLE_EXECUTION_BATCH_SIZE = 5000;

  public PeriodicBatchEntityTrigger(
      String mainWorkflowName,
      String triggerWorkflowId,
      PeriodicBatchEntityTriggerDefinition triggerDefinition,
      boolean singleExecutionMode) {
    this(mainWorkflowName, triggerWorkflowId, triggerDefinition, singleExecutionMode, Set.of());
  }

  public PeriodicBatchEntityTrigger(
      String mainWorkflowName,
      String triggerWorkflowId,
      PeriodicBatchEntityTriggerDefinition triggerDefinition,
      boolean singleExecutionMode,
      Set<String> excludedEntityTypes) {
    this(
        mainWorkflowName,
        triggerWorkflowId,
        triggerDefinition,
        singleExecutionMode ? BatchRun.ONE_BATCH_AT_A_TIME : BatchRun.PER_ENTITY,
        excludedEntityTypes);
  }

  /** {@code excludedEntityTypes} are configured entity types that get no trigger process. */
  public PeriodicBatchEntityTrigger(
      String mainWorkflowName,
      String triggerWorkflowId,
      PeriodicBatchEntityTriggerDefinition triggerDefinition,
      BatchRun batchRun,
      Set<String> excludedEntityTypes) {
    this.triggerWorkflowId = triggerWorkflowId;
    this.batchRun = batchRun;
    List<String> entityTypes =
        getEntityTypesFromConfig(triggerDefinition.getConfig()).stream()
            .filter(entityType -> !excludedEntityTypes.contains(entityType))
            .toList();

    if (batchRun.oncePerBatch()) {
      LOG.info(
          "Workflow {} runs once per batch of entities instead of once per entity ({})",
          mainWorkflowName,
          batchRun);
    }

    for (String entityType : entityTypes) {
      String processId = getTriggerProcessKey(triggerWorkflowId, entityType);
      Process process = new Process();
      process.setId(processId);
      process.setName(processId);
      attachWorkflowInstanceListeners(process);

      Optional<TimerEventDefinition> oTimerDefinition =
          Optional.ofNullable(getTimerEventDefinition(triggerDefinition.getConfig().getSchedule()));

      StartEvent startEvent =
          new StartEventBuilder().id(getFlowableElementId(processId, "startEvent")).build();
      startEvent.setAsynchronousLeave(true);
      oTimerDefinition.ifPresent(startEvent::addEventDefinition);
      process.addFlowElement(startEvent);

      ServiceTask fetchEntitiesTask =
          getFetchEntitiesTask(processId, entityType, triggerDefinition);
      process.addFlowElement(fetchEntitiesTask);

      if (batchRun == BatchRun.SIDE_BY_SIDE) {
        addBatchesSideBySide(process, processId, startEvent, fetchEntitiesTask, mainWorkflowName);
      } else {
        addBatchesInTurn(process, processId, startEvent, fetchEntitiesTask, mainWorkflowName);
      }
      processes.add(process);
    }
    if (processes.isEmpty()) {
      processes.add(idleProcess(triggerWorkflowId));
    }
  }

  // fetch -> main workflow -> fetch: the next fetch waits for the batch to end. Elements are added
  // in the order deployed models already hold, so building an unchanged workflow gives the same
  // BPMN and the deploy on start leaves it alone.
  private void addBatchesInTurn(
      Process process,
      String processId,
      StartEvent startEvent,
      ServiceTask fetchEntitiesTask,
      String mainWorkflowName) {
    CallActivity workflowTrigger = getWorkflowTriggerCallActivity(processId, mainWorkflowName);
    process.addFlowElement(workflowTrigger);

    EndEvent endEvent =
        new EndEventBuilder().id(getFlowableElementId(processId, "endEvent")).build();
    process.addFlowElement(endEvent);

    SequenceFlow finished = new SequenceFlow(fetchEntitiesTask.getId(), endEvent.getId());
    finished.setConditionExpression(String.format("${%s}", HAS_FINISHED_VARIABLE));

    SequenceFlow notFinished = new SequenceFlow(fetchEntitiesTask.getId(), workflowTrigger.getId());
    notFinished.setConditionExpression(String.format("${!%s}", HAS_FINISHED_VARIABLE));

    // Start -> Fetch Entities
    process.addFlowElement(new SequenceFlow(startEvent.getId(), fetchEntitiesTask.getId()));
    // Fetch Entities -> End
    process.addFlowElement(finished);
    // Fetch Entities -> WorkflowTrigger
    process.addFlowElement(notFinished);
    // WorkflowTrigger -> Fetch Entities (Loop Back to get next batch)
    process.addFlowElement(new SequenceFlow(workflowTrigger.getId(), fetchEntitiesTask.getId()));
  }

  /**
   * fetch -> fork -> (batch's main workflow -> its own end) and (the next fetch). The fetch waits
   * only for a free slot, and the run ends once the last batch has.
   *
   * <p>The fork takes the batch's flow first: Flowable's agenda runs operations in the order they
   * are planned and the fork plans its flows in the order they were added, so the call activity
   * copies this batch's entities into its main process before the next fetch replaces them. Every
   * step of the trigger process is an exclusive job, the call activity leaves asynchronously and
   * keeps its outputs local, so batches that end at the same time never update the trigger process
   * at once.
   */
  private void addBatchesSideBySide(
      Process process,
      String processId,
      StartEvent startEvent,
      ServiceTask fetchEntitiesTask,
      String mainWorkflowName) {
    CallActivity batch = getBatchCallActivity(processId, mainWorkflowName);
    EndEvent batchEnd =
        new EndEventBuilder().id(getFlowableElementId(processId, "batchEndEvent")).build();
    EndEvent endEvent =
        new EndEventBuilder().id(getFlowableElementId(processId, "endEvent")).build();
    ParallelGateway fork =
        new ParallelGatewayBuilder().id(getFlowableElementId(processId, "batchFork")).build();
    IntermediateCatchEvent waitForSlot =
        new IntermediateCatchEventBuilder()
            .id(getFlowableElementId(processId, WAIT_FOR_SLOT))
            .timerDuration(BATCH_SLOT_WAIT)
            .build();
    List.of(batch, batchEnd, endEvent, fork, waitForSlot).forEach(process::addFlowElement);

    process.addFlowElement(new SequenceFlow(startEvent.getId(), fetchEntitiesTask.getId()));
    process.addFlowElement(
        conditionalFlow(fetchEntitiesTask, endEvent, "${%s}".formatted(HAS_FINISHED_VARIABLE)));
    process.addFlowElement(
        conditionalFlow(
            fetchEntitiesTask,
            waitForSlot,
            "${!%s && !%s}".formatted(HAS_FINISHED_VARIABLE, BATCH_SLOT_FREE_VARIABLE)));
    process.addFlowElement(
        conditionalFlow(
            fetchEntitiesTask,
            fork,
            "${!%s && %s}".formatted(HAS_FINISHED_VARIABLE, BATCH_SLOT_FREE_VARIABLE)));
    process.addFlowElement(new SequenceFlow(waitForSlot.getId(), fetchEntitiesTask.getId()));
    process.addFlowElement(new SequenceFlow(fork.getId(), batch.getId()));
    process.addFlowElement(new SequenceFlow(fork.getId(), fetchEntitiesTask.getId()));
    process.addFlowElement(new SequenceFlow(batch.getId(), batchEnd.getId()));
  }

  private static SequenceFlow conditionalFlow(FlowNode from, FlowNode to, String condition) {
    SequenceFlow flow = new SequenceFlow(from.getId(), to.getId());
    flow.setConditionExpression(condition);
    return flow;
  }

  /**
   * The process of a trigger left with no entity type to fetch, as a Git-sink workflow listing only
   * query is: Flowable refuses a deployment without an executable process, and this one only starts
   * and ends.
   */
  private static Process idleProcess(String triggerWorkflowId) {
    Process process = new Process();
    process.setId(triggerWorkflowId);
    process.setName(triggerWorkflowId);
    StartEvent startEvent =
        new StartEventBuilder().id(getFlowableElementId(triggerWorkflowId, "startEvent")).build();
    EndEvent endEvent =
        new EndEventBuilder().id(getFlowableElementId(triggerWorkflowId, "endEvent")).build();
    process.addFlowElement(startEvent);
    process.addFlowElement(endEvent);
    process.addFlowElement(new SequenceFlow(startEvent.getId(), endEvent.getId()));
    return process;
  }

  /** Key of the trigger process that fetches the entities of {@code entityType}. */
  public static String getTriggerProcessKey(String triggerWorkflowId, String entityType) {
    return "%s-%s".formatted(triggerWorkflowId, entityType);
  }

  /**
   * Whether a deployed model is a periodic-batch trigger. Its fetch task reads the WorkflowInstance's
   * stop request before every batch, and a batch sink, which runs only beneath this trigger, before
   * every sub-batch, so a running process of this model ends on its own once asked to stop.
   */
  public static boolean isPeriodicBatchTrigger(BpmnModel model) {
    return model.getProcesses().stream()
        .flatMap(process -> process.findFlowElementsOfType(ServiceTask.class).stream())
        .anyMatch(task -> FetchEntitiesImpl.class.getName().equals(task.getImplementation()));
  }

  private TimerEventDefinition getTimerEventDefinition(AppSchedule schedule) {
    if (schedule.getScheduleTimeline().equals(ScheduleTimeline.NONE)) {
      return null;
    }

    requireServerTimezone(schedule);

    // TODO: Using the AppScheduler logic to craft a Flowable compatible Cron Expression. Eventually
    // we should probably avoid this to be dependent that code.
    CronTrigger cronTrigger = (CronTrigger) AppScheduler.getCronSchedule(schedule).build();

    TimerEventDefinition timerDefinition = new TimerEventDefinition();
    timerDefinition.setTimeCycle(cronTrigger.getCronExpression());
    return timerDefinition;
  }

  // Flowable's TimerEventDefinition carries no zone: CycleBusinessCalendar resolves the cron with
  // the engine clock's zone. Only the cron text crosses over, so a zone that differs from the
  // server's would be dropped silently. WorkflowDefinitionRepository.prepare calls this before the
  // definition is stored; this constructor only runs after the write.
  // ADR:2026-10-27-schedules-carry-an-iana-timezone
  public static void requireServerTimezone(AppSchedule schedule) {
    if (schedule == null) {
      return;
    }
    ZoneId server = ZoneId.systemDefault();
    TimezoneUtil.zoneOf(schedule.getTimezone())
        .filter(requested -> !requested.getRules().equals(server.getRules()))
        .ifPresent(
            requested -> {
              throw new BadRequestException(
                  String.format(
                      "Periodic workflow triggers run in the server timezone (%s); timezone '%s'"
                          + " is not supported for workflow schedules.",
                      server.getId(), requested.getId()));
            });
  }

  private CallActivity getWorkflowTriggerCallActivity(
      String triggerWorkflowId, String mainWorkflowName) {
    // A workflow that runs once per batch (see BatchExecutionPlan) uses cardinality 1: one main
    // process handles the whole fetched batch. Otherwise numberOfEntities parallel instances run,
    // one per entity.
    String cardinality =
        batchRun.oncePerBatch() ? "1" : String.format("${%s}", CARDINALITY_VARIABLE);

    MultiInstanceLoopCharacteristics multiInstance =
        new MultiInstanceLoopCharacteristicsBuilder()
            .loopCardinality(cardinality)
            .inputDataItem(COLLECTION_VARIABLE)
            .elementVariable(RELATED_ENTITY_VARIABLE)
            .build();

    CallActivity workflowTrigger =
        new CallActivityBuilder()
            .id(getFlowableElementId(triggerWorkflowId, "workflowTrigger"))
            .calledElement(mainWorkflowName)
            .inheritBusinessKey(true)
            .build();

    IOParameter inputParameter = new IOParameter();
    inputParameter.setSource(RELATED_ENTITY_VARIABLE);
    inputParameter.setTarget(getNamespacedVariableName(GLOBAL_NAMESPACE, RELATED_ENTITY_VARIABLE));

    // Pass the entire entity list to the main workflow for batch sink operations
    IOParameter entityListParameter = new IOParameter();
    entityListParameter.setSource(COLLECTION_VARIABLE);
    entityListParameter.setTarget(
        getNamespacedVariableName(GLOBAL_NAMESPACE, ENTITY_LIST_VARIABLE));

    IOParameter outputParameter = new IOParameter();
    outputParameter.setSource(getNamespacedVariableName(GLOBAL_NAMESPACE, EXCEPTION_VARIABLE));
    outputParameter.setTarget(EXCEPTION_VARIABLE);

    workflowTrigger.setInParameters(List.of(inputParameter, entityListParameter));
    workflowTrigger.setOutParameters(
        List.of(outputParameter, SubWorkflowFailureListener.outParameter()));
    workflowTrigger.getExecutionListeners().add(SubWorkflowFailureListener.endListener());
    workflowTrigger.setLoopCharacteristics(multiInstance);

    return workflowTrigger;
  }

  /**
   * The call activity of one batch when batches run side by side: no multi-instance, since the
   * fetch keeps the batch's first entity in {@code relatedEntity}, which the main workflow requires
   * at its start; its outputs stay local to its own branch.
   */
  private CallActivity getBatchCallActivity(String triggerWorkflowId, String mainWorkflowName) {
    CallActivity batch =
        new CallActivityBuilder()
            .id(getFlowableElementId(triggerWorkflowId, "workflowTrigger"))
            .calledElement(mainWorkflowName)
            .inheritBusinessKey(true)
            .build();
    batch.setInParameters(List.of(relatedEntityInput(), entityListInput()));
    batch.setOutParameters(List.of(exceptionOutput(), SubWorkflowFailureListener.outParameter()));
    batch.setUseLocalScopeForOutParameters(true);
    batch.getExecutionListeners().add(SubWorkflowFailureListener.endListener());
    batch.setAsynchronousLeave(true);
    return batch;
  }

  private static IOParameter relatedEntityInput() {
    IOParameter parameter = new IOParameter();
    parameter.setSource(RELATED_ENTITY_VARIABLE);
    parameter.setTarget(getNamespacedVariableName(GLOBAL_NAMESPACE, RELATED_ENTITY_VARIABLE));
    return parameter;
  }

  private static IOParameter entityListInput() {
    IOParameter parameter = new IOParameter();
    parameter.setSource(COLLECTION_VARIABLE);
    parameter.setTarget(getNamespacedVariableName(GLOBAL_NAMESPACE, ENTITY_LIST_VARIABLE));
    return parameter;
  }

  private static IOParameter exceptionOutput() {
    IOParameter parameter = new IOParameter();
    parameter.setSource(getNamespacedVariableName(GLOBAL_NAMESPACE, EXCEPTION_VARIABLE));
    parameter.setTarget(EXCEPTION_VARIABLE);
    return parameter;
  }

  private ServiceTask getFetchEntitiesTask(
      String workflowTriggerId,
      String entityType,
      PeriodicBatchEntityTriggerDefinition triggerDefinition) {
    FieldExtension entityTypesExpr =
        new FieldExtensionBuilder().fieldName("entityTypesExpr").fieldValue(entityType).build();

    // Extract entity-specific filter based on the filter configuration
    String entitySpecificFilter =
        extractEntitySpecificFilter(triggerDefinition.getConfig().getFilters(), entityType);

    FieldExtension searchFilterExpr =
        new FieldExtensionBuilder(false)
            .fieldName("searchFilterExpr")
            .fieldValue(entitySpecificFilter)
            .build();

    FieldExtension batchSizeExpr =
        new FieldExtensionBuilder()
            .fieldName("batchSizeExpr")
            .fieldValue(String.valueOf(effectiveBatchSize(triggerDefinition)))
            .build();

    ServiceTaskBuilder builder =
        new ServiceTaskBuilder()
            .id(getFlowableElementId(workflowTriggerId, FETCH_TASK))
            .implementation(FetchEntitiesImpl.class.getName())
            .addFieldExtension(entityTypesExpr)
            .addFieldExtension(searchFilterExpr)
            .addFieldExtension(batchSizeExpr);
    if (batchRun == BatchRun.SIDE_BY_SIDE) {
      builder.addFieldExtension(
          new FieldExtensionBuilder()
              .fieldName(FetchEntitiesImpl.BATCH_SLOTS_FIELD)
              .fieldValue(String.valueOf(MAX_WORKING_BATCHES))
              .build());
    }
    ServiceTask serviceTask = builder.build();

    serviceTask.setAsynchronousLeave(true);

    return serviceTask;
  }

  private int effectiveBatchSize(PeriodicBatchEntityTriggerDefinition triggerDefinition) {
    int configured = triggerDefinition.getConfig().getBatchSize();
    int effective =
        batchRun.oncePerBatch()
            ? Math.min(configured, MAX_SINGLE_EXECUTION_BATCH_SIZE)
            : configured;
    if (effective != configured) {
      LOG.info(
          "Trigger {} fetches {} entities per iteration instead of the configured {} (single execution mode)",
          triggerWorkflowId,
          effective,
          configured);
    }
    return effective;
  }

  private String extractEntitySpecificFilter(Object filtersObj, String entityType) {
    return PeriodicBatchFilters.filterFor(filtersObj, entityType);
  }

  private List<String> getEntityTypesFromConfig(Object configObj) {
    Map<String, Object> configMap = JsonUtils.getMap(configObj);
    @SuppressWarnings("unchecked")
    List<String> entityTypes = (List<String>) configMap.get("entityTypes");
    if (entityTypes != null && !entityTypes.isEmpty()) {
      return entityTypes;
    }
    LOG.debug("No entityTypes found in workflow trigger configuration, returning empty list");
    return new ArrayList<>();
  }

  @Override
  public void addToWorkflow(BpmnModel model) {
    for (Process process : processes) {
      model.addProcess(process);
    }
  }
}
