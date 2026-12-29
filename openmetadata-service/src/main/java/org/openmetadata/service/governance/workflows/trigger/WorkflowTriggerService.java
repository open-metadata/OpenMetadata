package org.openmetadata.service.governance.workflows.trigger;

import static org.openmetadata.service.governance.workflows.elements.TriggerFactory.getMainWorkflowDefinitionNameFromTriggerProcess;
import static org.openmetadata.service.governance.workflows.elements.TriggerFactory.getTriggerWorkflowId;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.flowable.common.engine.api.FlowableException;
import org.flowable.common.engine.api.FlowableObjectNotFoundException;
import org.flowable.engine.RepositoryService;
import org.flowable.engine.RuntimeService;
import org.flowable.engine.repository.ProcessDefinition;
import org.flowable.engine.runtime.ProcessInstance;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.schema.governance.workflows.elements.WorkflowTriggerInterface;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.workflows.SinkEntityTypeRule;
import org.openmetadata.service.governance.workflows.WorkflowHandler;
import org.openmetadata.service.governance.workflows.WorkflowSignalDispatcher;
import org.openmetadata.service.governance.workflows.elements.triggers.PeriodicBatchEntityTrigger;
import org.openmetadata.service.governance.workflows.engine.ProcessEngineAccess;
import org.openmetadata.service.jdbi3.DeadlockRetry;
import org.openmetadata.service.jdbi3.WorkflowDefinitionRepository;
import org.openmetadata.service.util.FreshReadScope;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Starts workflows: by process key, by signal, or through their deployed trigger processes. */
public class WorkflowTriggerService {
  // Logs under WorkflowHandler's category, so log routing and DEBUG toggles set for it still apply.
  private static final Logger LOG = LoggerFactory.getLogger(WorkflowHandler.class);

  private final ProcessEngineAccess engine;

  public WorkflowTriggerService(ProcessEngineAccess engine) {
    this.engine = engine;
  }

  public ProcessInstance triggerByKey(
      String processDefinitionKey, String businessKey, Map<String, Object> variables) {
    RuntimeService runtimeService = engine.current().getRuntimeService();
    RepositoryService repositoryService = engine.current().getRepositoryService();
    LOG.debug(
        "[WorkflowTrigger] START: processKey='{}' businessKey='{}' variables={}",
        processDefinitionKey,
        businessKey,
        variables);
    try {
      // Always use the latest version of the process definition
      ProcessDefinition latestDefinition =
          repositoryService
              .createProcessDefinitionQuery()
              .processDefinitionKey(processDefinitionKey)
              .latestVersion()
              .singleResult();

      if (latestDefinition == null) {
        throw new IllegalStateException(
            String.format("No process definition found for key: %s", processDefinitionKey));
      }

      LOG.debug(
          "[WorkflowTrigger] Using latest version {} of process '{}'",
          latestDefinition.getVersion(),
          processDefinitionKey);
      // The trigger stays active while its workflow is suspended, so a manual start is refused
      // here, as Flowable refused it when the trigger itself was suspended.
      String mainWorkflow = getMainWorkflowDefinitionNameFromTriggerProcess(processDefinitionKey);
      if (!mainWorkflow.equals(processDefinitionKey) && isMainWorkflowSuspended(mainWorkflow)) {
        throw new FlowableException(
            "Cannot start process instance. Workflow %s is suspended".formatted(mainWorkflow));
      }

      // Start process instance using the specific process definition ID (ensures latest version).
      // Flowable bulk-inserts process variables into ACT_RU_VARIABLE in its own transaction; under
      // concurrent workflow starts these inserts can lose a deadlock race on InnoDB. The start is a
      // self-contained Flowable command, so DeadlockRetry safely replays it in a fresh transaction.
      // Each attempt gets a fresh copy of the variables so a retry never inherits in-memory
      // mutations from a rolled-back attempt.
      ProcessInstance instance =
          DeadlockRetry.execute(
              () ->
                  runtimeService.startProcessInstanceById(
                      latestDefinition.getId(), businessKey, new LinkedHashMap<>(variables)));
      LOG.debug(
          "[WorkflowTrigger] SUCCESS: processKey='{}' version='{}' instanceId='{}' businessKey='{}'",
          processDefinitionKey,
          latestDefinition.getVersion(),
          instance.getId(),
          businessKey);
      return instance;
    } catch (Exception e) {
      LOG.error(
          "[WorkflowTrigger] FAILED: processKey='{}' businessKey='{}' error='{}'",
          processDefinitionKey,
          businessKey,
          e.getMessage(),
          e);
      throw e;
    }
  }

  /**
   * Sends {@code signal} to the one workflow that listens for it. Flowable treats a signal nobody
   * listens for as delivered, so a missing listener (workflow not yet deployed with this signal) is
   * reported as a failure the caller can retry. So is a redeploy that deletes the workflow's version
   * during the delivery and has not deployed the new one yet.
   */
  public void triggerWithRequiredSignal(String signal, Map<String, Object> variables) {
    if (activeSignalListeners(signal) == 0) {
      throw new IllegalStateException("No active workflow listens for signal %s".formatted(signal));
    }
    try (FreshReadScope.Handle ignored = FreshReadScope.enter()) {
      signalDispatcher().dispatchRequired(signal, variables);
    }
  }

  // A suspended workflow keeps its start subscription but starts nothing from it, so only
  // subscriptions that take the signal count, and a request sent meanwhile is retried until resume.
  private long activeSignalListeners(String signal) {
    RepositoryService repositoryService = engine.current().getRepositoryService();
    return engine
        .current()
        .getRuntimeService()
        .createEventSubscriptionQuery()
        .eventType("signal")
        .eventName(signal)
        .list()
        .stream()
        .filter(
            subscription -> {
              ProcessDefinition definition =
                  repositoryService
                      .createProcessDefinitionQuery()
                      .processDefinitionId(subscription.getProcessDefinitionId())
                      .singleResult();
              return definition != null
                  && WorkflowSignalDispatcher.takesSignal(
                      repositoryService, subscription, definition);
            })
        .count();
  }

  /**
   * Signals are delivered synchronously, so the whole workflow — filters, attribute gates, status
   * transitions — runs inline on the caller's thread. Those gates decide whether an entity gets an
   * approval task at all, so they read fresh rather than trusting an in-process cache that a write on
   * another node may not have invalidated.
   */
  public void triggerWithSignal(String signal, Map<String, Object> variables) {
    try (FreshReadScope.Handle ignored = FreshReadScope.enter()) {
      signalDispatcher().dispatch(signal, variables);
    }
  }

  private WorkflowSignalDispatcher signalDispatcher() {
    return new WorkflowSignalDispatcher(
        engine.current().getRuntimeService(), engine.current().getRepositoryService());
  }

  /**
   * Starts the workflow's trigger processes, as its stored definition configures them. A failure
   * to read the definition propagates before any process is started, so no trigger process an
   * older deployment left for an entity type the trigger is now deployed without is started.
   */
  public boolean triggerWorkflow(String workflowName) {
    // The trigger stays active while its workflow is suspended, so a manual start is refused here
    // as triggerByKey refuses it.
    if (isMainWorkflowSuspended(workflowName)) {
      throw new FlowableException(
          "Cannot start process instance. Workflow %s is suspended".formatted(workflowName));
    }
    RuntimeService runtimeService = engine.current().getRuntimeService();
    String baseProcessKey = getTriggerWorkflowId(workflowName);
    WorkflowDefinition workflowDefinition = getStoredWorkflowDefinition(workflowName);

    // Prefer the current workflow definition config to avoid triggering stale process keys left
    // behind by older deployments.
    List<String> triggerKeys =
        getConfiguredPeriodicTriggerProcessKeys(workflowDefinition, baseProcessKey);
    if (triggerKeys.isEmpty()) {
      triggerKeys = getDeployedTriggerProcessKeys(workflowDefinition, baseProcessKey);
    }
    return triggerKeys.isEmpty()
        ? startTriggerProcess(runtimeService, baseProcessKey)
        : triggerProcessDefinitions(runtimeService, triggerKeys);
  }

  private boolean isMainWorkflowSuspended(String workflowName) {
    return WorkflowSignalDispatcher.isSuspended(
        engine.current().getRepositoryService(), workflowName);
  }

  private static WorkflowDefinition getStoredWorkflowDefinition(String workflowName) {
    WorkflowDefinitionRepository repository =
        (WorkflowDefinitionRepository) Entity.getEntityRepository(Entity.WORKFLOW_DEFINITION);
    return repository.getByName(
        null, workflowName, repository.getFields("trigger"), Include.NON_DELETED, true);
  }

  /** Fallback for non-periodic trigger types, which deploy one process under the base key. */
  private static boolean startTriggerProcess(RuntimeService runtimeService, String baseProcessKey) {
    boolean isStarted = true;
    try {
      // Trigger BPMN's CallActivity has inheritBusinessKey=true; passing a businessKey
      // here ensures the spawned MainWorkflow inherits a non-null WorkflowInstance UUID.
      runtimeService.startProcessInstanceByKey(baseProcessKey, UUID.randomUUID().toString());
    } catch (FlowableObjectNotFoundException ex) {
      LOG.error("No process definition found for key: {}", baseProcessKey);
      isStarted = false;
    }
    return isStarted;
  }

  private boolean triggerProcessDefinitions(
      RuntimeService runtimeService, List<String> processKeys) {
    boolean anyStarted = false;
    for (String processKey : processKeys) {
      try {
        LOG.info("Triggering process with key: {}", processKey);
        runtimeService.startProcessInstanceByKey(processKey, UUID.randomUUID().toString());
        anyStarted = true;
      } catch (Exception e) {
        LOG.error("Failed to start process: {}", processKey, e);
      }
    }
    return anyStarted;
  }

  /**
   * The deployed trigger process of each entity type a periodic trigger lists, except the types the
   * trigger is deployed without: a process an older deployment left for one is not started.
   */
  private List<String> getConfiguredPeriodicTriggerProcessKeys(
      WorkflowDefinition workflowDefinition, String baseProcessKey) {
    WorkflowTriggerInterface trigger = workflowDefinition.getTrigger();
    List<String> processKeys = List.of();
    if (trigger != null && "periodicBatchEntity".equals(trigger.getType())) {
      Set<String> excludedEntityTypes =
          SinkEntityTypeRule.excludedTriggerEntityTypes(workflowDefinition);
      processKeys =
          getConfiguredEntityTypes(trigger).stream()
              .filter(entityType -> !excludedEntityTypes.contains(entityType))
              .map(
                  entityType ->
                      PeriodicBatchEntityTrigger.getTriggerProcessKey(baseProcessKey, entityType))
              .distinct()
              .filter(this::hasProcessDefinition)
              .toList();
    }
    return processKeys;
  }

  private boolean hasProcessDefinition(String processKey) {
    return engine
            .current()
            .getRepositoryService()
            .createProcessDefinitionQuery()
            .processDefinitionKey(processKey)
            .latestVersion()
            .singleResult()
        != null;
  }

  /**
   * Every trigger process deployed under the workflow's prefix, except one an older deployment
   * left for an entity type the trigger is now deployed without, see {@link
   * SinkEntityTypeRule#excludedTriggerEntityTypes}.
   */
  private List<String> getDeployedTriggerProcessKeys(
      WorkflowDefinition workflowDefinition, String baseProcessKey) {
    Set<String> excludedKeys =
        SinkEntityTypeRule.excludedTriggerEntityTypes(workflowDefinition).stream()
            .map(
                entityType ->
                    PeriodicBatchEntityTrigger.getTriggerProcessKey(baseProcessKey, entityType))
            .collect(Collectors.toUnmodifiableSet());
    return engine
        .current()
        .getRepositoryService()
        .createProcessDefinitionQuery()
        .processDefinitionKeyLike(baseProcessKey + "-%")
        .latestVersion()
        .list()
        .stream()
        .map(ProcessDefinition::getKey)
        .filter(processKey -> !excludedKeys.contains(processKey))
        .toList();
  }

  @SuppressWarnings("unchecked")
  private List<String> getConfiguredEntityTypes(WorkflowTriggerInterface trigger) {
    Object configObject = trigger.getConfig();
    if (configObject == null) {
      return List.of();
    }
    Map<String, Object> configMap = JsonUtils.getMap(configObject);
    Object entityTypesObject = configMap.get("entityTypes");

    if (entityTypesObject instanceof List<?> entityTypes) {
      return entityTypes.stream()
          .filter(Objects::nonNull)
          .map(Object::toString)
          .filter(entityType -> !entityType.isBlank())
          .toList();
    }

    if (entityTypesObject instanceof String entityType && !entityType.isBlank()) {
      return List.of(entityType);
    }

    return List.of();
  }
}
