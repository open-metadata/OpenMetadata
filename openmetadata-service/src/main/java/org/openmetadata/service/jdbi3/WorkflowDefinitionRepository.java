package org.openmetadata.service.jdbi3;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.json.JsonPatch;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import lombok.extern.slf4j.Slf4j;
import org.flowable.bpmn.exceptions.XMLException;
import org.jdbi.v3.sqlobject.transaction.Transaction;
import org.openmetadata.schema.entity.app.AppSchedule;
import org.openmetadata.schema.exception.JsonParsingException;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.schema.governance.workflows.elements.EdgeDefinition;
import org.openmetadata.schema.governance.workflows.elements.WorkflowNodeDefinitionInterface;
import org.openmetadata.schema.governance.workflows.elements.nodes.userTask.ExpiryTimer;
import org.openmetadata.schema.governance.workflows.elements.nodes.userTask.UserApprovalTaskDefinition;
import org.openmetadata.schema.governance.workflows.elements.triggers.PeriodicBatchEntityTriggerDefinition;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.change.ChangeSource;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.governance.approval.ApprovalDecisionService.ReviewOutcome;
import org.openmetadata.service.governance.approval.ChangeRequestService;
import org.openmetadata.service.governance.approval.GovernanceApprovalRegistry;
import org.openmetadata.service.governance.workflows.BatchExecutionPlan;
import org.openmetadata.service.governance.workflows.EntityStatusWorkflows;
import org.openmetadata.service.governance.workflows.LifecycleTransitionRules;
import org.openmetadata.service.governance.workflows.SinkEntityTypeRule;
import org.openmetadata.service.governance.workflows.Workflow;
import org.openmetadata.service.governance.workflows.WorkflowExpressionValidator;
import org.openmetadata.service.governance.workflows.WorkflowHandler;
import org.openmetadata.service.governance.workflows.WorkflowTriggeringBots;
import org.openmetadata.service.governance.workflows.elements.triggers.PeriodicBatchEntityTrigger;
import org.openmetadata.service.governance.workflows.elements.triggers.PeriodicBatchFilters;
import org.openmetadata.service.resources.governance.WorkflowDefinitionResource;
import org.openmetadata.service.secrets.WorkflowSinkSecrets;
import org.openmetadata.service.secrets.masker.WorkflowDefinitionMasker;
import org.openmetadata.service.secrets.masker.WorkflowDefinitionSecretGuards;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.EntityUtil.RelationIncludes;
import org.openmetadata.service.util.TimezoneUtil;

@Slf4j
public class WorkflowDefinitionRepository extends EntityRepository<WorkflowDefinition> {

  private static final String USER_APPROVAL_TASK = "userApprovalTask";

  private static final String CREATE_AND_RUN_INGESTION_PIPELINE_TASK =
      "createAndRunIngestionPipelineTask";

  /**
   * Subtypes whose delegates dereference the deserialized {@code recognizerFeedback} workflow
   * variable (and so NPE without a null guard when the variable is missing). The schema for these
   * nodes declares every {@code inputNamespaceMap} key as {@code required} with a {@code "global"}
   * default — but only when the map itself is present. Deploying such a node with the
   * {@code inputNamespaceMap} absent leaves the delegate reading {@code null} feedback and failing
   * at runtime, so this shape is rejected by {@link #validateRecognizerFeedbackInputNamespaceMap}
   * on creation and on graph-changing updates; a stored definition that predates the rule can still
   * be edited for unrelated fields, with the delegate null-guard as a safety net.
   */
  private static final Set<String> RECOGNIZER_FEEDBACK_NODE_SUBTYPES =
      Set.of(
          "applyRecognizerFeedbackTask",
          "rejectRecognizerFeedbackTask",
          "createRecognizerFeedbackApprovalTask");

  public WorkflowDefinitionRepository() {
    super(
        WorkflowDefinitionResource.COLLECTION_PATH,
        Entity.WORKFLOW_DEFINITION,
        WorkflowDefinition.class,
        Entity.getCollectionDAO().workflowDefinitionDAO(),
        "",
        "");
  }

  @Override
  public List<WorkflowDefinition> getEntitiesFromSeedData() throws IOException {
    return getEntitiesFromSeedData(".*json/data/governance/workflows/.*\\.json$");
  }

  /** Runs on every start, after seed data, so the deployed workflows follow this server's code. */
  public void deployChangedWorkflows() {
    final List<String> deployed = WorkflowHandler.getInstance().deployChanged(listReadable());
    LOG.info(
        "Deployed {} workflow(s) that changed since their last deployment: {}",
        deployed.size(),
        deployed);
  }

  /**
   * The stored, non-deleted workflows this server can read. A definition it cannot read, such as
   * one with a node type from another version, is logged and left out, so it does not stop the
   * others.
   */
  public List<WorkflowDefinition> listReadable() {
    return readable(
        getDao().listAfter(new ListFilter(Include.NON_DELETED), Integer.MAX_VALUE, "", ""));
  }

  static List<WorkflowDefinition> readable(List<String> storedDefinitions) {
    final List<WorkflowDefinition> workflows = new ArrayList<>();
    for (final String json : storedDefinitions) {
      try {
        workflows.add(JsonUtils.readValue(json, WorkflowDefinition.class));
      } catch (JsonParsingException e) {
        LOG.error(
            "Skipping workflow '{}': this server cannot read its stored definition",
            JsonUtils.readTree(json).path("name").asText(),
            e);
      }
    }
    return List.copyOf(workflows);
  }

  /**
   * Every write of a definition (create, update, suspend, resume, restore, soft and hard delete)
   * moves the engine in the transaction that stores it, so the two commit together or not at all.
   */
  @Override
  protected void afterFlush(List<WorkflowDefinition> definitions) {
    definitions.forEach(this::runAsStored);
  }

  // The engine follows the stored row: removed, undeploy; soft deleted, stop new runs; otherwise
  // deploy it if it changed and suspend or resume it as its flag says.
  private void runAsStored(WorkflowDefinition definition) {
    String json = dao.findJsonByIdForUpdate(definition.getId(), Include.ALL);
    WorkflowDefinition stored =
        json == null ? null : JsonUtils.readValue(json, WorkflowDefinition.class);
    if (stored == null) {
      WorkflowHandler.getInstance().deleteWorkflowDefinition(definition);
    } else if (Boolean.TRUE.equals(stored.getDeleted())) {
      stopNewRuns(stored);
    } else {
      takeNewRunsAsStored(stored);
    }
  }

  // A soft delete with open runs suspends the engine but not the stored flag, so a restore
  // resumes it unless it was suspended before it was deleted.
  private static void takeNewRunsAsStored(WorkflowDefinition stored) {
    WorkflowHandler handler = WorkflowHandler.getInstance();
    handler.deployIfChanged(stored, !WorkflowHandler.isMigrationContext());
    boolean suspended = Boolean.TRUE.equals(stored.getSuspended());
    if (suspended != handler.isMainWorkflowSuspended(stored.getName())) {
      if (suspended) {
        handler.suspendWorkflow(stored.getName());
      } else {
        handler.resumeWorkflow(stored.getName());
      }
    }
  }

  @Override
  protected void postCreate(WorkflowDefinition entity) {
    // A new workflow may add/remove approval gating for an entity type; drop the cached rules so
    // the
    // gate reflects it on the next edit instead of after the cache TTL.
    GovernanceApprovalRegistry.invalidate();
    EntityStatusWorkflows.invalidate();
  }

  @Override
  protected void postUpdate(WorkflowDefinition original, WorkflowDefinition updated) {
    GovernanceApprovalRegistry.invalidate();
    if (GovernanceApprovalRegistry.holdsChanges(updated)) {
      ChangeRequestService.redeliverStuck(updated.getId());
    } else {
      ChangeRequestService.cancelAllForWorkflow(
          updated.getId(),
          "Approval workflow %s no longer reviews changes".formatted(updated.getName()));
    }
    EntityStatusWorkflows.invalidate();
  }

  @Override
  protected void postDelete(WorkflowDefinition entity, boolean hardDelete) {
    super.postDelete(entity, hardDelete);
    GovernanceApprovalRegistry.invalidate();
    ChangeRequestService.cancelAllForWorkflow(
        entity.getId(), "Approval workflow %s was deleted".formatted(entity.getName()));
    EntityStatusWorkflows.invalidate();
  }

  @Override
  protected void postRestore(WorkflowDefinition entity) {
    super.postRestore(entity);
    if (entity != null) {
      GovernanceApprovalRegistry.invalidate();
      EntityStatusWorkflows.invalidate();
    }
  }

  // A soft delete keeps the deployed workflow while runs it already started are open, so they can
  // still finish; with none open it undeploys, as before, and a restore deploys it again. Only a
  // hard delete removes open runs
  // (ADR:2026-12-03-a-suspended-workflow-finishes-the-runs-it-already-started).
  private static void stopNewRuns(WorkflowDefinition entity) {
    WorkflowHandler handler = WorkflowHandler.getInstance();
    if (handler.hasOpenRuns(entity.getName())) {
      try {
        handler.suspendWorkflow(entity.getName());
      } catch (IllegalArgumentException notDeployed) {
        LOG.debug("Workflow '{}' was never deployed; nothing to suspend", entity.getName());
      }
    } else {
      handler.deleteWorkflowDefinition(entity);
    }
  }

  @Override
  protected void setFields(
      WorkflowDefinition entity, EntityUtil.Fields fields, RelationIncludes relationIncludes) {
    if (WorkflowHandler.isInitialized()) {
      entity.withDeployed(WorkflowHandler.getInstance().isDeployed(entity));
    } else {
      LOG.debug("Can't get `deploy` status since WorkflowHandler is not initialized.");
    }
  }

  @Override
  protected void clearFields(WorkflowDefinition entity, EntityUtil.Fields fields) {}

  @Override
  protected void prepare(WorkflowDefinition entity, boolean update) {
    // The batch and sink rules run only on create and on updates that change the graph or the
    // trigger (getUpdater), so a stored definition that breaks them can still be edited otherwise.
    LOG.info("Validating workflow configuration for: {}", entity.getName());
    validateWorkflowStructure(entity);
    if (entity.getTrigger() instanceof PeriodicBatchEntityTriggerDefinition periodic
        && periodic.getConfig() != null
        && periodic.getConfig().getSchedule() != null) {
      AppSchedule schedule = periodic.getConfig().getSchedule();
      schedule.setTimezone(TimezoneUtil.normalize(schedule.getTimezone()));
      PeriodicBatchEntityTrigger.requireServerTimezone(schedule);
    }
    requireDeployable(entity);
  }

  // afterFlush deploys the stored definition, so one whose BPMN cannot be built is refused here
  // instead of failing the write behind it.
  private static void requireDeployable(WorkflowDefinition workflowDefinition) {
    try {
      WorkflowHandler.toBpmn(new Workflow(workflowDefinition));
    } catch (XMLException e) {
      throw BadRequestException.of(
          "Workflow '%s' cannot be deployed: %s"
              .formatted(workflowDefinition.getName(), e.getMessage()));
    }
  }

  @Override
  public EntityRepository<WorkflowDefinition>.EntityUpdater getUpdater(
      WorkflowDefinition original,
      WorkflowDefinition updated,
      Operation operation,
      ChangeSource changeSource) {
    // Every update path (PUT, PATCH, optimistic-locking PATCH) builds its updater here, and this is
    // the one point where both the stored and incoming definitions are available before the diff,
    // the store and the redeploy.
    WorkflowDefinitionMasker.restoreMaskedSecrets(original, updated);
    if (operation != Operation.SOFT_DELETE) {
      requireNewTriggeringBotsAllowed(original, updated);
      WorkflowDefinitionSecretGuards.requireNoMaskedSecrets(updated);
      WorkflowDefinitionSecretGuards.requireStoredEncryptedSecrets(original, updated);
    }
    // Encrypted before the diff, so the change description, the stored JSON and the BPMN that
    // afterFlush deploys all carry the ciphertext.
    WorkflowSinkSecrets.encrypt(original, updated);
    if (changesWorkflowGraph(original, updated)) {
      validateBatchAndSinkRules(updated);
      validateRecognizerFeedbackInputNamespaceMap(updated);
    }
    return new WorkflowDefinitionRepository.WorkflowDefinitionUpdater(original, updated, operation);
  }

  /**
   * Only a bot an admin created can trigger a workflow. Only bots newly listed are checked, so a
   * listed bot deleted later never blocks another edit of the workflow; it simply starts nothing.
   */
  private static void requireNewTriggeringBotsAllowed(
      WorkflowDefinition original, WorkflowDefinition updated) {
    List<String> added = triggeringBotsOf(updated);
    added.removeAll(triggeringBotsOf(original));
    WorkflowTriggeringBots.requireAdminCreatedBots(updated.getName(), added);
  }

  private static List<String> triggeringBotsOf(WorkflowDefinition workflowDefinition) {
    List<String> bots = new ArrayList<>();
    if (workflowDefinition != null) {
      JsonUtils.valueToTree(workflowDefinition.getTrigger())
          .path("config")
          .path("triggeringBots")
          .forEach(bot -> bots.add(bot.asText()));
    }
    return bots;
  }

  /** PATCH is the one write that can read a stored secret, through a copy or move operation. */
  @Override
  protected void validatePatch(
      WorkflowDefinition original, WorkflowDefinition updated, JsonPatch patch) {
    WorkflowDefinitionSecretGuards.requireSecretsOnlyInSecretFields(original, updated, patch);
  }

  /**
   * Whether an update changes what the batch and sink rules read. The rules read no sink secret, so
   * the definitions are compared with their secrets masked: a secret stored as plaintext and
   * encrypted by this update, or one replaced, does not count as a change.
   */
  static boolean changesWorkflowGraph(WorkflowDefinition original, WorkflowDefinition updated) {
    WorkflowDefinition maskedOriginal = WorkflowDefinitionMasker.mask(original);
    WorkflowDefinition maskedUpdated = WorkflowDefinitionMasker.mask(updated);
    return !Objects.equals(
            listOrEmpty(maskedOriginal.getNodes()), listOrEmpty(maskedUpdated.getNodes()))
        || !Objects.equals(
            listOrEmpty(maskedOriginal.getEdges()), listOrEmpty(maskedUpdated.getEdges()))
        || !Objects.equals(maskedOriginal.getTrigger(), maskedUpdated.getTrigger());
  }

  public class WorkflowDefinitionUpdater extends EntityUpdater {
    public WorkflowDefinitionUpdater(
        WorkflowDefinition original, WorkflowDefinition updated, Operation operation) {
      super(original, updated, operation);
    }

    @Transaction
    @Override
    public void entitySpecificUpdate(boolean consolidatingChanges) {
      // Only suspend and resume change suspension, and one may have committed since this write
      // read the definition. The flag is kept as stored now, read under the row's lock, so the
      // redeploy in this transaction keeps the workflow suspended or not as the row says.
      updated.setSuspended(storedSuspended(original.getId()));
      compareAndUpdate("trigger", this::updateTrigger);
      compareAndUpdate("config", this::updateConfig);
      compareAndUpdate("nodes", this::updateNodes);
      compareAndUpdate("edges", this::updateEdges);
    }

    private void updateTrigger() {
      if (original.getTrigger() == updated.getTrigger()) {
        return;
      }
      recordChange("trigger", original.getTrigger(), updated.getTrigger());
    }

    private void updateConfig() {
      if (Objects.equals(original.getConfig(), updated.getConfig())) {
        return;
      }
      recordChange("config", original.getConfig(), updated.getConfig());
    }

    private void updateNodes() {
      List<WorkflowNodeDefinitionInterface> addedNodes = new ArrayList<>();
      List<WorkflowNodeDefinitionInterface> deletedNodes = new ArrayList<>();
      recordListChange(
          "nodes",
          original.getNodes(),
          updated.getNodes(),
          addedNodes,
          deletedNodes,
          WorkflowNodeDefinitionInterface::equals);
    }

    private void updateEdges() {
      List<EdgeDefinition> addedEdges = new ArrayList<>();
      List<EdgeDefinition> deletedEdges = new ArrayList<>();
      recordListChange(
          "nodes",
          original.getEdges(),
          updated.getEdges(),
          addedEdges,
          deletedEdges,
          EdgeDefinition::equals);
    }
  }

  @Override
  protected void storeEntity(WorkflowDefinition entity, boolean update) {
    if (!update) {
      // The one point every single creation passes; a PUT that creates runs prepare() as an
      // update. An update was already checked and encrypted in getUpdater.
      prepareForCreate(entity);
    }
    store(entity, update);
  }

  @Override
  protected void storeEntities(List<WorkflowDefinition> entities) {
    entities.forEach(WorkflowDefinitionRepository::prepareForCreate);
    super.storeEntities(entities);
  }

  private static void prepareForCreate(WorkflowDefinition entity) {
    requireNewTriggeringBotsAllowed(null, entity);
    validateBatchAndSinkRules(entity);
    validateRecognizerFeedbackInputNamespaceMap(entity);
    WorkflowDefinitionSecretGuards.requireNoMaskedSecrets(entity);
    WorkflowDefinitionSecretGuards.requireNoEncryptedSecrets(entity);
    WorkflowSinkSecrets.encrypt(entity);
  }

  @Override
  protected void storeRelationships(WorkflowDefinition entity) {}

  public UUID getIdFromName(String workflowDefinitionName) {
    EntityReference workflowDefinitionReference =
        getByName(
                null,
                workflowDefinitionName,
                new EntityUtil.Fields(Set.of("*")),
                Include.ALL,
                false)
            .getEntityReference();
    return workflowDefinitionReference.getId();
  }

  /**
   * Efficiently retrieves WorkflowDefinition with minimal fields for stage processing.
   * This returns the full object so callers can extract both ID and stage displayName without additional DB calls.
   */
  public WorkflowDefinition getByNameForStageProcessing(String workflowDefinitionName) {
    // A soft-deleted workflow keeps running the runs it already started, so their stages are
    // still recorded (ADR:2026-12-03-a-suspended-workflow-finishes-the-runs-it-already-started).
    return getByName(
        null, workflowDefinitionName, EntityUtil.Fields.EMPTY_FIELDS, Include.ALL, false);
  }

  /**
   * Main validation entry point - executes all validations in order.
   * This follows the command pattern where each validation is executed sequentially.
   * Any validation failure will throw BadRequestException and stop further validations.
   *
   * @param workflowDefinition The workflow to validate
   * @throws BadRequestException if any validation fails
   */
  public void validateWorkflow(WorkflowDefinition workflowDefinition) {
    validateWorkflowStructure(workflowDefinition);
    validateBatchAndSinkRules(workflowDefinition);
    validateRecognizerFeedbackInputNamespaceMap(workflowDefinition);
  }

  private void validateWorkflowStructure(WorkflowDefinition workflowDefinition) {
    // Execute validations in order of importance
    // 1. Basic structural validations
    validateNodeIds(workflowDefinition);
    // 2. Comprehensive graph structure validations (cycles, connectivity, edges, start/end nodes)
    validateWorkflowGraphStructure(workflowDefinition);
    // 3. Namespace configuration validations
    validateUpdatedByNamespace(workflowDefinition);
    // 4. Node input/output validations
    validateNodeInputOutputMapping(workflowDefinition);
    // 5. Conditional task validations
    validateConditionalTasks(workflowDefinition);
    // 6. Workflows that hold edits decide them in exactly one approval step per path
    validateEnforceMode(workflowDefinition);
    // 7. Restrict the values interpolated into conditional-edge JUEL expressions
    validateEdgeConditions(workflowDefinition);
    // 8. Restrict every other value the BPMN builders interpolate into JUEL expressions
    validateExpressionInterpolation(workflowDefinition);
    // 9. Trigger filter entries are JSON Logic strings
    validateTriggerFilterEntries(workflowDefinition);
    // 10. A lifecycle's transitions follow the rules its editor enforces
    validateLifecycleTransitions(workflowDefinition);
  }

  private static void validateLifecycleTransitions(WorkflowDefinition workflowDefinition) {
    if (workflowDefinition.getConfig() != null
        && workflowDefinition.getConfig().getLifecycle() != null) {
      List<String> problems =
          LifecycleTransitionRules.problems(
              workflowDefinition.getConfig().getLifecycle().getTransitions());
      if (!problems.isEmpty()) {
        throw BadRequestException.of(
            "Workflow '%s' has an invalid lifecycle: %s"
                .formatted(workflowDefinition.getName(), String.join("; ", problems)));
      }
    }
  }

  private static void validateTriggerFilterEntries(WorkflowDefinition workflowDefinition) {
    JsonNode filter =
        JsonUtils.valueToTree(workflowDefinition.getTrigger()).path("config").path("filter");
    List<String> invalid = new ArrayList<>();
    filter
        .fields()
        .forEachRemaining(
            entry -> {
              if (!entry.getValue().isTextual() && !entry.getValue().isNull()) {
                invalid.add(entry.getKey());
              }
            });
    if (!invalid.isEmpty()) {
      throw BadRequestException.of(
          "Workflow '%s': trigger filter entries must be JSON Logic strings: %s"
              .formatted(workflowDefinition.getName(), String.join(", ", invalid)));
    }
  }

  /**
   * A workflow in Enforce approval mode holds edits until an approval step decides them: it starts
   * from edits, filters with JSON Logic, and has exactly one approval step on every path, since each
   * one publishes or drops the edit it decides.
   */
  private void validateEnforceMode(WorkflowDefinition workflowDefinition) {
    if (GovernanceApprovalRegistry.holdsChanges(workflowDefinition)) {
      validateHookTrigger(workflowDefinition);
      validateJsonLogicFilter(workflowDefinition);
      Set<String> approvals = new HashSet<>();
      listOrEmpty(workflowDefinition.getNodes()).stream()
          .filter(node -> USER_APPROVAL_TASK.equals(node.getSubType()))
          .forEach(
              node -> {
                requireApproveAndRejectOnly(workflowDefinition, node);
                approvals.add(node.getName());
              });
      if (approvals.isEmpty()) {
        throw BadRequestException.of(
            "Workflow '%s' holds edits for approval but has no user approval task to decide them"
                .formatted(workflowDefinition.getName()));
      }
      Map<String, List<String>> outgoing = outgoingNodes(workflowDefinition);
      requireOneApprovalPerPath(workflowDefinition, approvals, outgoing);
      requireApprovalOnEveryPath(workflowDefinition, approvals, outgoing);
    }
  }

  private static final Set<String> HELD_EDIT_TRANSITIONS =
      Set.of(Workflow.APPROVE_CONDITION, Workflow.REJECT_CONDITION);

  // An approval step of a workflow that holds edits publishes the edit on approve and drops it on
  // reject, so it offers no other transition.
  private void requireApproveAndRejectOnly(
      WorkflowDefinition workflowDefinition, WorkflowNodeDefinitionInterface node) {
    getConfiguredUserApprovalTransitions(node).stream()
        .filter(transition -> !HELD_EDIT_TRANSITIONS.contains(transition))
        .findFirst()
        .ifPresent(
            transition -> {
              throw BadRequestException.of(
                  String.format(
                      "Workflow '%s': User approval task '%s' has a '%s' transition; in a workflow "
                          + "that holds edits an approval task only approves or rejects",
                      workflowDefinition.getName(), node.getNodeDisplayName(), transition));
            });
  }

  // An approval step publishes or drops the edit it decides, so no approval step may follow
  // another.
  private static void requireOneApprovalPerPath(
      WorkflowDefinition workflowDefinition,
      Set<String> approvals,
      Map<String, List<String>> outgoing) {
    for (String approval : approvals) {
      Deque<String> pending = new ArrayDeque<>(listOrEmpty(outgoing.get(approval)));
      Set<String> visited = new HashSet<>();
      while (!pending.isEmpty()) {
        String node = pending.pop();
        if (approvals.contains(node)) {
          throw BadRequestException.of(
              String.format(
                  "Workflow '%s': user approval tasks '%s' and '%s' are on the same path. In a "
                      + "workflow that holds edits each path has one approval task, which "
                      + "publishes or discards the edit.",
                  workflowDefinition.getName(), approval, node));
        }
        if (visited.add(node)) {
          pending.addAll(listOrEmpty(outgoing.get(node)));
        }
      }
    }
  }

  // An edit is held until an approval task publishes or discards it, so a run that ends without
  // passing one would leave the edit pending.
  private static void requireApprovalOnEveryPath(
      WorkflowDefinition workflowDefinition,
      Set<String> approvals,
      Map<String, List<String>> outgoing) {
    Deque<String> pending = new ArrayDeque<>(nodeNamesOfSubType(workflowDefinition, "startEvent"));
    Set<String> ends = new HashSet<>(nodeNamesOfSubType(workflowDefinition, "endEvent"));
    Set<String> visited = new HashSet<>();
    String unsettledEnd = null;
    while (!pending.isEmpty() && unsettledEnd == null) {
      String node = pending.pop();
      if (ends.contains(node)) {
        unsettledEnd = node;
      } else if (!approvals.contains(node) && visited.add(node)) {
        pending.addAll(listOrEmpty(outgoing.get(node)));
      }
    }
    if (unsettledEnd != null) {
      throw BadRequestException.of(
          String.format(
              "Workflow '%s' holds edits for approval, but a path reaches '%s' without a user "
                  + "approval task. Every path needs one to publish or discard the held edit.",
              workflowDefinition.getName(), unsettledEnd));
    }
  }

  private static Map<String, List<String>> outgoingNodes(WorkflowDefinition workflowDefinition) {
    Map<String, List<String>> outgoing = new HashMap<>();
    for (EdgeDefinition edge : listOrEmpty(workflowDefinition.getEdges())) {
      outgoing.computeIfAbsent(edge.getFrom(), key -> new ArrayList<>()).add(edge.getTo());
    }
    return outgoing;
  }

  private static List<String> nodeNamesOfSubType(
      WorkflowDefinition workflowDefinition, String subType) {
    return listOrEmpty(workflowDefinition.getNodes()).stream()
        .filter(node -> subType.equals(node.getSubType()))
        .map(WorkflowNodeDefinitionInterface::getName)
        .toList();
  }

  // Change requests are submitted by edits, and hook workflows start only from them.
  private void validateHookTrigger(WorkflowDefinition workflowDefinition) {
    JsonNode trigger = JsonUtils.valueToTree(workflowDefinition.getTrigger());
    boolean updated = false;
    for (JsonNode event : trigger.path("config").path("events")) {
      updated = updated || "Updated".equals(event.asText());
    }
    if (!"eventBasedEntity".equals(trigger.path("type").asText(null)) || !updated) {
      throw BadRequestException.of(
          "Workflow '%s' reviews change requests, so it must use an eventBasedEntity trigger on the Updated event"
              .formatted(workflowDefinition.getName()));
    }
  }

  // Hook workflows are evaluated by the RuleEngine at admission; an Elasticsearch query filter
  // would
  // be silently ignored there, so it is rejected instead.
  private void validateJsonLogicFilter(WorkflowDefinition workflowDefinition) {
    JsonNode filter =
        JsonUtils.valueToTree(workflowDefinition.getTrigger()).path("config").path("filter");
    List<String> logics = new ArrayList<>();
    filter.fields().forEachRemaining(entry -> logics.add(entry.getValue().asText()));
    if (filter.isTextual()) {
      logics.add(filter.asText());
    }
    for (String logic : logics) {
      if (isElasticsearchQuery(logic)) {
        throw BadRequestException.of(
            "Workflow '%s': approval workflow filters must be JSON Logic; Elasticsearch query filters are not supported"
                .formatted(workflowDefinition.getName()));
      }
    }
  }

  private static boolean isElasticsearchQuery(String logic) {
    boolean query = false;
    if (logic != null && logic.trim().startsWith("{")) {
      JsonNode parsed = JsonUtils.readTree(logic);
      query = parsed.has("query") || parsed.has("bool");
    }
    return query;
  }

  /**
   * Rules a stored definition may break and still be deployed and run, so they are checked when a
   * definition is created and when an update changes its nodes, edges or trigger.
   */
  private static void validateBatchAndSinkRules(WorkflowDefinition workflowDefinition) {
    // A workflow that runs once per batch handles every entity of the batch in each node
    validateBatchExecution(workflowDefinition);
    // Provider capabilities determine the entity types a sink can sync
    validateSinkEntityTypes(workflowDefinition);
    // A periodic batch filter that is not a search query fails, or matches every entity, on each
    // run
    validatePeriodicBatchFilters(workflowDefinition);
  }

  /**
   * Checked on write only, like the batch and sink rules: a stored filter that fails it still
   * deploys, and its run reports the search error.
   * ADR:2026-12-18-a-periodic-batch-filter-is-a-search-query-checked-on-save
   */
  private static void validatePeriodicBatchFilters(WorkflowDefinition workflowDefinition) {
    if (workflowDefinition.getTrigger() instanceof PeriodicBatchEntityTriggerDefinition periodic
        && periodic.getConfig() != null) {
      List<String> invalid = PeriodicBatchFilters.invalidFilters(periodic.getConfig().getFilters());
      if (!invalid.isEmpty()) {
        throw BadRequestException.of(
            "Workflow '%s': trigger %s must be a search query, a JSON object with a top-level \"query\", or empty"
                .formatted(workflowDefinition.getName(), String.join(", ", invalid)));
      }
    }
  }

  /**
   * Rejects a recognizer-feedback node deployed without an {@code inputNamespaceMap}: its delegate
   * dereferences the deserialized {@code recognizerFeedback} variable and NPEs when the map is
   * absent. Gated to creation and graph-changing updates (see {@link #changesWorkflowGraph}) so a
   * stored definition that predates this rule can still be edited for unrelated fields; the
   * runtime null-guard in the delegates remains as a safety net for those older definitions.
   */
  private static void validateRecognizerFeedbackInputNamespaceMap(
      WorkflowDefinition workflowDefinition) {
    if (workflowDefinition.getNodes() == null || workflowDefinition.getNodes().isEmpty()) {
      return;
    }
    for (WorkflowNodeDefinitionInterface node : workflowDefinition.getNodes()) {
      if (!RECOGNIZER_FEEDBACK_NODE_SUBTYPES.contains(node.getSubType())) {
        continue;
      }
      Map<String, String> inputNamespaceMap =
          JsonUtils.readOrConvertValue(node.getInputNamespaceMap(), Map.class);
      if (inputNamespaceMap == null) {
        throw BadRequestException.of(
            String.format(
                "Invalid Workflow: Node '%s' of subType '%s' requires an inputNamespaceMap that "
                    + "maps recognizerFeedback (and the related inputs) to a namespace, but the "
                    + "inputNamespaceMap was omitted; provide an inputNamespaceMap with at least "
                    + "{\"relatedEntity\":\"global\", \"updatedBy\":\"global\", "
                    + "\"triggeringObjectId\":\"global\", \"recognizerFeedback\":\"global\"}",
                node.getName(), node.getSubType()));
      }
    }
  }

  /** Checked on write only: a stored definition that fails it is still deployed and run. */
  private static void validateSinkEntityTypes(WorkflowDefinition workflowDefinition) {
    Set<String> unsupported = SinkEntityTypeRule.unsupportedTriggerEntityTypes(workflowDefinition);
    if (!unsupported.isEmpty()) {
      throw BadRequestException.of(SinkEntityTypeRule.rejectionMessage(unsupported));
    }
  }

  /**
   * Checked on write only: a stored definition that fails it is still deployed, with its nodes
   * reading only the first entity of each batch, as they did before batch execution existed.
   */
  private static void validateBatchExecution(WorkflowDefinition workflowDefinition) {
    BatchExecutionPlan plan = BatchExecutionPlan.of(workflowDefinition);
    if (!plan.violations().isEmpty()) {
      throw BadRequestException.of(plan.violationMessage());
    }
  }

  private void validateEdgeConditions(WorkflowDefinition workflowDefinition) {
    if (workflowDefinition.getEdges() == null) {
      return;
    }
    String workflowName = workflowDefinition.getName();
    for (EdgeDefinition edge : workflowDefinition.getEdges()) {
      checkEdgeExpressionSafety(workflowName, edge);
    }
  }

  /**
   * A conditional edge builds the Flowable expression {@code ${from_result == 'condition'}}, so both
   * the condition value and the source node ('from') are interpolated into it. Restrict them to a
   * well-formed character set. Unconditional edges (null/empty condition) are left untouched, so node
   * names keep the broader entityName contract.
   */
  static void checkEdgeExpressionSafety(String workflowName, EdgeDefinition edge) {
    String condition = edge.getCondition();
    if (nullOrEmpty(condition)) {
      return;
    }
    if (!WorkflowExpressionValidator.isSafeCondition(condition)) {
      throw BadRequestException.of(
          String.format(
              "Workflow '%s' edge '%s' -> '%s' has an invalid condition '%s'; it must contain at "
                  + "least one letter or digit and only letters, digits, space, '.', '_', '-'",
              workflowName, edge.getFrom(), edge.getTo(), condition));
    }
    if (!WorkflowExpressionValidator.isSafeNodeReference(edge.getFrom())) {
      throw BadRequestException.of(
          String.format(
              "Workflow '%s' conditional edge '%s' -> '%s' has an invalid source node reference; "
                  + "allowed characters: letters, digits, '_'",
              workflowName, edge.getFrom(), edge.getTo()));
    }
  }

  // These nodes' names land in JUEL code position through their namespaced process variables
  // (e.g. ${<node>_result == ...}) on flows that exist regardless of edge conditionality, so their
  // names must read as variable references even when their edges are unconditional.
  private static final Set<String> NODE_NAMES_INTERPOLATED_INTO_EXPRESSIONS =
      Set.of(USER_APPROVAL_TASK, CREATE_AND_RUN_INGESTION_PIPELINE_TASK);

  /**
   * Beyond conditional-edge values ({@link #validateEdgeConditions}), the BPMN builders interpolate
   * node names (namespaced process-variable prefixes) and expiry-timer process-variable names into
   * JUEL expressions. Validate every expression-bearing field so a definition is rejected with a
   * 400 at write time instead of failing (or worse, deploying) at build time.
   */
  static void validateExpressionInterpolation(WorkflowDefinition workflowDefinition) {
    if (workflowDefinition.getNodes() == null) {
      return;
    }
    String workflowName = workflowDefinition.getName();
    for (WorkflowNodeDefinitionInterface node : workflowDefinition.getNodes()) {
      if (NODE_NAMES_INTERPOLATED_INTO_EXPRESSIONS.contains(node.getSubType())
          && !WorkflowExpressionValidator.isSafeNodeReference(node.getName())) {
        throw BadRequestException.of(
            String.format(
                "Workflow '%s' node '%s' of type '%s' is referenced inside generated expressions; "
                    + "its name must only contain letters, digits and '_'",
                workflowName, node.getName(), node.getSubType()));
      }
      if (USER_APPROVAL_TASK.equals(node.getSubType())
          && node instanceof UserApprovalTaskDefinition userTask
          && userTask.getConfig() != null) {
        checkExpressionVariables(
            workflowName, node.getName(), userTask.getConfig().getExpiryTimer());
      }
    }
  }

  private static void checkExpressionVariables(
      String workflowName, String nodeName, ExpiryTimer expiryTimer) {
    if (expiryTimer == null) {
      return;
    }
    for (TimerField field : TimerField.values()) {
      String variableName = field.get(expiryTimer);
      if (!nullOrEmpty(variableName)
          && !WorkflowExpressionValidator.isSafeExpressionVariable(variableName)) {
        throw BadRequestException.of(
            String.format(
                "Workflow '%s' node '%s' has an expiryTimer.%s that is not a bare "
                    + "process-variable name (letters, digits, '_', starting with a letter or "
                    + "underscore, not a reserved word): '%s'",
                workflowName, nodeName, field.label, variableName));
      }
    }
  }

  private enum TimerField {
    DATE_VARIABLE("dateVariable", ExpiryTimer::getDateVariable),
    DURATION_VARIABLE("durationVariable", ExpiryTimer::getDurationVariable);

    private final String label;
    private final Function<ExpiryTimer, String> getter;

    TimerField(String label, Function<ExpiryTimer, String> getter) {
      this.label = label;
      this.getter = getter;
    }

    String get(ExpiryTimer expiryTimer) {
      return getter.apply(expiryTimer);
    }
  }

  /**
   * Comprehensive workflow graph structure validation.
   * Performs all graph validations in a single traversal for efficiency:
   * 1. Exactly one start node (if nodes exist)
   * 2. No infinite (automated-only) cycles
   * 3. No orphaned nodes (all nodes are reachable from start)
   * 4. All edges reference valid nodes
   * 5. Non-end nodes must have outgoing edges
   * 6. End nodes must not have outgoing edges
   *
   * <p>A cycle is permitted only when it passes through a human-gated node (a userApprovalTask):
   * workflow state machines legitimately loop back (e.g. the incident-resolution New-&gt;Ack-&gt;New
   * transition, or an Assigned self-reassign). A cycle of only automated tasks is an infinite loop
   * and is rejected.
   */
  private void validateWorkflowGraphStructure(WorkflowDefinition workflowDefinition) {
    // Skip validation if no nodes are present - allow empty workflows
    if (workflowDefinition.getNodes() == null || workflowDefinition.getNodes().isEmpty()) {
      return;
    }

    if (workflowDefinition.getEdges() == null) {
      workflowDefinition.setEdges(new ArrayList<>());
    }

    String workflowName = workflowDefinition.getName();

    // Build node sets and maps for validation
    Set<String> allNodeIds = new java.util.HashSet<>();
    Set<String> startNodes = new java.util.HashSet<>();
    Set<String> endNodes = new java.util.HashSet<>();
    Map<String, WorkflowNodeDefinitionInterface> nodeMap = new java.util.HashMap<>();

    // Collect all nodes and identify start/end nodes
    for (WorkflowNodeDefinitionInterface node : workflowDefinition.getNodes()) {
      String nodeId = node.getName();
      allNodeIds.add(nodeId);
      nodeMap.put(nodeId, node);

      if ("startEvent".equals(node.getSubType())) {
        startNodes.add(nodeId);
      }
      if ("endEvent".equals(node.getSubType())) {
        endNodes.add(nodeId);
      }
    }

    // Validation 1: Exactly one start node
    if (startNodes.isEmpty()) {
      throw BadRequestException.of(
          String.format("Workflow '%s' must have exactly one start event node", workflowName));
    }
    if (startNodes.size() > 1) {
      throw BadRequestException.of(
          String.format(
              "Workflow '%s' must have exactly one start event node, found %d: %s",
              workflowName, startNodes.size(), startNodes));
    }

    // Build adjacency lists
    Map<String, List<String>> outgoingEdges = new java.util.HashMap<>();
    Map<String, List<String>> incomingEdges = new java.util.HashMap<>();

    // Initialize empty lists for all nodes
    for (String nodeId : allNodeIds) {
      outgoingEdges.put(nodeId, new ArrayList<>());
      incomingEdges.put(nodeId, new ArrayList<>());
    }

    // Validation 4: All edges must reference valid nodes
    for (EdgeDefinition edge : workflowDefinition.getEdges()) {
      String from = edge.getFrom();
      String to = edge.getTo();

      if (!allNodeIds.contains(from)) {
        throw BadRequestException.of(
            String.format(
                "Workflow '%s' has edge from non-existent node: '%s'", workflowName, from));
      }
      if (!allNodeIds.contains(to)) {
        throw BadRequestException.of(
            String.format("Workflow '%s' has edge to non-existent node: '%s'", workflowName, to));
      }

      outgoingEdges.get(from).add(to);
      incomingEdges.get(to).add(from);
    }

    // Validation 5 & 6: End nodes validation and non-end nodes must have outgoing edges
    for (String nodeId : allNodeIds) {
      WorkflowNodeDefinitionInterface node = nodeMap.get(nodeId);
      boolean hasOutgoing = !outgoingEdges.get(nodeId).isEmpty();
      boolean isEndNode = "endEvent".equals(node.getSubType());

      if (isEndNode && hasOutgoing) {
        throw BadRequestException.of(
            String.format(
                "Workflow '%s': End node '%s' cannot have outgoing edges",
                workflowName, node.getNodeDisplayName()));
      }

      // Non-end nodes must have outgoing edges
      if (!isEndNode && !hasOutgoing) {
        throw BadRequestException.of(
            String.format(
                "Workflow '%s': Node '%s' requires outgoing edges",
                workflowName, node.getNodeDisplayName()));
      }
    }

    // Reject infinite automated cycles and orphaned nodes. A cycle is ALLOWED when it passes
    // through
    // a human-gated node (a userApprovalTask): such a loop cannot run unbounded without external
    // input (e.g. the incident New<->Ack transitions, or an Assigned self-reassign). A cycle of
    // only
    // automated tasks would loop forever and is rejected.
    String startNode = startNodes.iterator().next();
    Set<String> visited = new java.util.HashSet<>();
    if (hasAutomatedOnlyCycle(startNode, outgoingEdges, nodeMap, visited, new ArrayList<>())) {
      throw BadRequestException.of(
          String.format("Workflow '%s' contains a cycle in its execution path", workflowName));
    }

    Set<String> orphanedNodes = new java.util.HashSet<>(allNodeIds);
    orphanedNodes.removeAll(visited);

    if (!orphanedNodes.isEmpty()) {
      throw BadRequestException.of(
          String.format(
              "Workflow '%s' has orphaned nodes not reachable from start: %s",
              workflowName, orphanedNodes));
    }
  }

  /**
   * Depth-first traversal that detects an infinite automated cycle while collecting every reachable
   * node into {@code visited} (which drives the orphaned-node check). A back edge to a node on the
   * current path forms a cycle; that cycle is allowed when it contains a human-gated node (a {@code
   * userApprovalTask}), because such a loop cannot advance without external input (e.g. the incident
   * New&lt;-&gt;Ack transitions). A cycle of only automated tasks would loop forever and is reported.
   *
   * @param node Current node being visited
   * @param adjacencyList Graph representation
   * @param nodeMap Node id to definition, used to classify human-gated nodes
   * @param visited Accumulates every node reachable from the start node
   * @param path Nodes on the current DFS path, used to extract a detected cycle
   */
  private boolean hasAutomatedOnlyCycle(
      String node,
      Map<String, List<String>> adjacencyList,
      Map<String, WorkflowNodeDefinitionInterface> nodeMap,
      Set<String> visited,
      List<String> path) {
    boolean automatedOnlyCycle = false;
    int cycleStart = path.indexOf(node);
    if (cycleStart >= 0) {
      automatedOnlyCycle =
          path.subList(cycleStart, path.size()).stream()
              .noneMatch(nodeId -> isHumanGatedNode(nodeMap.get(nodeId)));
    } else if (visited.add(node)) {
      path.add(node);
      List<String> neighbors = adjacencyList.get(node);
      if (neighbors != null) {
        for (String neighbor : neighbors) {
          if (hasAutomatedOnlyCycle(neighbor, adjacencyList, nodeMap, visited, path)) {
            automatedOnlyCycle = true;
            break;
          }
        }
      }
      path.removeLast();
    }
    return automatedOnlyCycle;
  }

  private boolean isHumanGatedNode(WorkflowNodeDefinitionInterface node) {
    return node != null && "userApprovalTask".equals(node.getSubType());
  }

  /** Stops new runs of the workflow; runs already open keep going so their tasks can be decided. */
  public void suspendWorkflow(WorkflowDefinition workflow) {
    setSuspended(workflow, true);
    LOG.info("Suspended workflow '{}'", workflow.getName());
  }

  public void resumeWorkflow(WorkflowDefinition workflow) {
    setSuspended(workflow, false);
    ChangeRequestService.redeliverStuck(workflow.getId());
    LOG.info("Resumed workflow '{}'", workflow.getName());
  }

  // Writes the flag on the row as stored, and afterFlush suspends or resumes the engine in the same
  // transaction, so a crash or a concurrent redeploy never splits the two.
  private void setSuspended(WorkflowDefinition workflow, boolean suspended) {
    requireDeployed(workflow, suspended ? "suspend" : "resume");
    flushInOneTransaction(
        List.of(workflow),
        () -> {
          WorkflowDefinition stored =
              JsonUtils.readValue(
                  dao.findJsonByIdForUpdate(workflow.getId(), Include.ALL),
                  WorkflowDefinition.class);
          // updatedAt moves the definition epoch, so every server drops its cached approval rules.
          dao.update(stored.withSuspended(suspended).withUpdatedAt(System.currentTimeMillis()));
        });
    EntityRepository.invalidateCacheForEntity(
        entityType, workflow.getId(), workflow.getFullyQualifiedName());
    GovernanceApprovalRegistry.invalidate();
    EntityStatusWorkflows.invalidate();
  }

  // Without this check the write would deploy a workflow the engine never had.
  private static void requireDeployed(WorkflowDefinition workflow, String action) {
    if (!WorkflowHandler.getInstance().isDeployed(workflow)) {
      throw BadRequestException.of(
          "Workflow '%s' is not deployed to the workflow engine. Please ensure the workflow has been triggered at least once before attempting to %s it."
              .formatted(workflow.getName(), action));
    }
  }

  /** The definition as stored now, its row locked until the unit ends. */
  public WorkflowDefinition lockStored(UUID id) {
    return dao.jsonToEntity(dao.findJsonByIdForUpdate(id, Include.NON_DELETED), id);
  }

  private boolean storedSuspended(UUID id) {
    String json = dao.findJsonByIdForUpdate(id, Include.ALL);
    return json != null
        && Boolean.TRUE.equals(JsonUtils.readValue(json, WorkflowDefinition.class).getSuspended());
  }

  /**
   * Validates that node IDs are unique and don't clash with workflow name.
   */
  private void validateNodeIds(WorkflowDefinition workflowDefinition) {
    if (workflowDefinition.getNodes() == null) {
      return;
    }

    Set<String> nodeIds = new java.util.HashSet<>();
    String workflowName = workflowDefinition.getName();

    for (WorkflowNodeDefinitionInterface node : workflowDefinition.getNodes()) {
      String nodeId = node.getName();

      // Check for duplicate node IDs
      if (!nodeIds.add(nodeId)) {
        throw BadRequestException.of(
            String.format("Workflow '%s' has duplicate node ID: '%s'", workflowName, nodeId));
      }

      // Check if node ID clashes with workflow name
      if (nodeId.equals(workflowName)) {
        throw BadRequestException.of(
            String.format(
                "Workflow '%s' has a node with ID '%s' that clashes with the workflow name",
                workflowName, nodeId));
      }
    }

    // Validate that all edges reference existing nodes
    if (workflowDefinition.getEdges() != null) {
      for (EdgeDefinition edge : workflowDefinition.getEdges()) {
        if (!nodeIds.contains(edge.getFrom())) {
          throw BadRequestException.of(
              String.format(
                  "Workflow '%s' has an edge from non-existent node: '%s'",
                  workflowName, edge.getFrom()));
        }
        if (!nodeIds.contains(edge.getTo())) {
          throw BadRequestException.of(
              String.format(
                  "Workflow '%s' has an edge to non-existent node: '%s'",
                  workflowName, edge.getTo()));
        }
      }
    }
  }

  /**
   * Validates updatedBy namespace configuration.
   */
  private void validateUpdatedByNamespace(WorkflowDefinition workflowDefinition) {
    if (workflowDefinition.getNodes() == null || workflowDefinition.getEdges() == null) {
      return;
    }

    // Build node map
    Map<String, WorkflowNodeDefinitionInterface> nodeMap = new java.util.HashMap<>();
    for (WorkflowNodeDefinitionInterface node : workflowDefinition.getNodes()) {
      nodeMap.put(node.getName(), node);
    }

    // Build adjacency list for reverse traversal
    Map<String, List<String>> reverseAdjacency = new java.util.HashMap<>();
    for (EdgeDefinition edge : workflowDefinition.getEdges()) {
      reverseAdjacency.computeIfAbsent(edge.getTo(), k -> new ArrayList<>()).add(edge.getFrom());
    }

    // Check each node that uses updatedBy
    for (WorkflowNodeDefinitionInterface node : workflowDefinition.getNodes()) {
      Object inputNamespaceMapObj = node.getInputNamespaceMap();
      if (inputNamespaceMapObj != null && inputNamespaceMapObj instanceof Map) {
        @SuppressWarnings("unchecked")
        Map<String, String> inputNamespaceMap = (Map<String, String>) inputNamespaceMapObj;

        if (inputNamespaceMap.containsKey("updatedBy")) {
          String namespace = inputNamespaceMap.get("updatedBy");
          boolean hasUserTaskBefore = hasUserTaskInPath(node.getName(), reverseAdjacency, nodeMap);

          if (!hasUserTaskBefore && !"global".equals(namespace)) {
            throw BadRequestException.of(
                String.format(
                    "Workflow '%s' node '%s' uses updatedBy with namespace '%s' but has no user task in its path. Should use 'global' namespace.",
                    workflowDefinition.getName(), node.getName(), namespace));
          }

          if (hasUserTaskBefore && "global".equals(namespace)) {
            LOG.warn(
                "Workflow '{}' node '{}' has user task before it but uses 'global' namespace for updatedBy",
                workflowDefinition.getName(),
                node.getName());
          }
        }
      }
    }
  }

  /**
   * Performs BFS traversal backwards from a node to check if there's any user task in its execution path.
   * This is used to validate the updatedBy namespace - if a user task exists before a node,
   * the updatedBy should come from that task, not from global namespace.
   *
   * @param nodeId The node to start backward traversal from
   * @param reverseAdjacency Reverse adjacency list (edges pointing backwards)
   * @param nodeMap Map of node names to node definitions
   * @return true if there's a user task in the path leading to this node
   */
  private boolean hasUserTaskInPath(
      String nodeId,
      Map<String, List<String>> reverseAdjacency,
      Map<String, WorkflowNodeDefinitionInterface> nodeMap) {
    Set<String> visited = new java.util.HashSet<>();
    Queue<String> queue = new java.util.LinkedList<>();
    queue.add(nodeId);

    List<String> userTaskTypes = List.of(USER_APPROVAL_TASK);

    // BFS traversal backwards through the workflow
    while (!queue.isEmpty()) {
      String current = queue.poll();
      if (visited.contains(current)) {
        continue;
      }
      visited.add(current);

      // Check all predecessors of current node
      List<String> predecessors = reverseAdjacency.get(current);
      if (predecessors != null) {
        for (String pred : predecessors) {
          WorkflowNodeDefinitionInterface predNode = nodeMap.get(pred);
          // If predecessor is a user task, we found one in the path
          if (predNode != null && userTaskTypes.contains(predNode.getSubType())) {
            return true;
          }
          queue.add(pred);
        }
      }
    }
    return false;
  }

  /**
   * Validates node input/output mappings.
   * Ensures that nodes properly reference variables from global scope or from reachable upstream nodes.
   */
  private void validateNodeInputOutputMapping(WorkflowDefinition workflowDefinition) {
    if (workflowDefinition.getNodes() == null || workflowDefinition.getNodes().isEmpty()) {
      return;
    }

    // Build node map and reachability information
    Map<String, WorkflowNodeDefinitionInterface> nodeMap = new java.util.HashMap<>();
    Map<String, List<String>> adjacencyList = new java.util.HashMap<>();

    for (WorkflowNodeDefinitionInterface node : workflowDefinition.getNodes()) {
      nodeMap.put(node.getName(), node);
    }

    if (workflowDefinition.getEdges() != null) {
      for (EdgeDefinition edge : workflowDefinition.getEdges()) {
        adjacencyList.computeIfAbsent(edge.getFrom(), k -> new ArrayList<>()).add(edge.getTo());
      }
    }

    Set<String> globalVariables = workflowDefinition.getTrigger().getOutput();
    boolean isNoOpTrigger = "noOp".equals(workflowDefinition.getTrigger().getType());

    // Validate each node's input namespace mapping
    for (WorkflowNodeDefinitionInterface node : workflowDefinition.getNodes()) {
      Map<String, String> inputNamespaceMap =
          JsonUtils.readOrConvertValue(node.getInputNamespaceMap(), Map.class);

      if (inputNamespaceMap == null) {
        continue;
      }

      for (Map.Entry<String, String> entry : inputNamespaceMap.entrySet()) {
        String variable = entry.getKey();
        String namespace = entry.getValue();

        if (Workflow.GLOBAL_NAMESPACE.equals(namespace)) {
          // Validate global variable exists (unless noOp trigger)
          if (!isNoOpTrigger && !globalVariables.contains(variable)) {
            throw BadRequestException.of(
                String.format(
                    "Invalid Workflow: Node '%s' expects '%s' to be a global variable, but it is not present in trigger outputs",
                    node.getName(), variable));
          }
        } else {
          // Validate the referenced node exists and is reachable
          WorkflowNodeDefinitionInterface sourceNode = nodeMap.get(namespace);
          if (sourceNode == null) {
            throw BadRequestException.of(
                String.format(
                    "Invalid Workflow: Node '%s' references non-existent node '%s'",
                    node.getName(), namespace));
          }

          // Check if the source node outputs the expected variable
          if (sourceNode.getOutput() != null && !sourceNode.getOutput().contains(variable)) {
            throw BadRequestException.of(
                String.format(
                    "Invalid Workflow: Node '%s' expects '%s' from node '%s', but it does not output this variable",
                    node.getName(), variable, namespace));
          }

          // Validate node is reachable
          if (!isNodeReachable(namespace, node.getName(), adjacencyList)) {
            throw BadRequestException.of(
                String.format(
                    "Invalid Workflow: Node '%s' expects input from '%s', but no path exists between them",
                    node.getName(), namespace));
          }
        }
      }
    }
  }

  /**
   * Checks if targetNode is reachable from sourceNode in the workflow graph.
   */
  private boolean isNodeReachable(
      String sourceNode, String targetNode, Map<String, List<String>> adjacencyList) {
    if (sourceNode.equals(targetNode)) {
      return false; // Self-reference is not allowed
    }

    Set<String> visited = new java.util.HashSet<>();
    Queue<String> queue = new java.util.LinkedList<>();
    queue.add(sourceNode);

    while (!queue.isEmpty()) {
      String current = queue.poll();
      if (visited.contains(current)) {
        continue;
      }
      visited.add(current);

      List<String> neighbors = adjacencyList.get(current);
      if (neighbors != null) {
        for (String neighbor : neighbors) {
          if (neighbor.equals(targetNode)) {
            return true;
          }
          queue.add(neighbor);
        }
      }
    }
    return false;
  }

  private void validateConditionalTasks(WorkflowDefinition workflowDefinition) {
    if (workflowDefinition.getNodes() == null || workflowDefinition.getEdges() == null) {
      return;
    }

    String workflowName = workflowDefinition.getName();

    // Build outgoing edges map for each node
    Map<String, List<EdgeDefinition>> outgoingEdgesMap = new java.util.HashMap<>();
    for (EdgeDefinition edge : workflowDefinition.getEdges()) {
      outgoingEdgesMap.computeIfAbsent(edge.getFrom(), k -> new ArrayList<>()).add(edge);
    }

    // Check each conditional task node
    for (WorkflowNodeDefinitionInterface node : workflowDefinition.getNodes()) {
      if (isConditionalTask(node)) {
        List<EdgeDefinition> outgoingEdges = outgoingEdgesMap.get(node.getName());

        if (outgoingEdges == null || outgoingEdges.isEmpty()) {
          throw BadRequestException.of(
              String.format(
                  "Workflow '%s': Conditional task '%s' must have outgoing sequence flows for both TRUE and FALSE conditions",
                  workflowName, node.getNodeDisplayName()));
        }

        if (USER_APPROVAL_TASK.equals(node.getSubType())) {
          validatePartialDecisions(workflowDefinition, node, outgoingEdges);
          List<EdgeDefinition> decisionEdges = outgoingEdges;
          List<String> configuredTransitions = getConfiguredUserApprovalTransitions(node);
          if (!configuredTransitions.isEmpty()) {
            validateUserApprovalTransitions(
                workflowName, node.getNodeDisplayName(), configuredTransitions, decisionEdges);
            continue;
          }
          validateApprovalConditions(workflowName, node.getNodeDisplayName(), decisionEdges);
          continue;
        }

        // Check if we have both TRUE and FALSE conditions
        boolean hasTrueCondition = false;
        boolean hasFalseCondition = false;

        for (EdgeDefinition edge : outgoingEdges) {
          String condition = edge.getCondition();
          if (condition != null) {
            if ("true".equals(condition.trim())) {
              hasTrueCondition = true;
            } else if ("false".equals(condition.trim())) {
              hasFalseCondition = true;
            }
          }
        }

        if (!hasTrueCondition || !hasFalseCondition) {
          throw BadRequestException.of(
              String.format(
                  "Workflow '%s': Conditional task '%s' must have both TRUE and FALSE outgoing sequence flows. "
                      + "Add sequence flows with conditions for both outcomes to prevent workflow execution errors.",
                  workflowName, node.getNodeDisplayName()));
        }
      }
    }
  }

  private void validateApprovalConditions(
      String workflowName, String nodeDisplayName, List<EdgeDefinition> outgoingEdges) {
    boolean hasApprove = false;
    boolean hasReject = false;
    for (EdgeDefinition edge : outgoingEdges) {
      String condition = edge.getCondition();
      if (condition != null) {
        String trimmed = condition.trim();
        if (APPROVE_CONDITIONS.contains(trimmed)) {
          hasApprove = true;
        } else if (REJECT_CONDITIONS.contains(trimmed)) {
          hasReject = true;
        }
      }
    }

    if (!hasApprove || !hasReject) {
      throw BadRequestException.of(
          String.format(
              "Workflow '%s': User approval task '%s' must have both approve and reject outgoing sequence flows. "
                  + "Add sequence flows with conditions for both outcomes to prevent workflow execution errors.",
              workflowName, nodeDisplayName));
    }
  }

  private static final Set<String> PARTIAL_DECISION_CONDITIONS =
      Set.of(ReviewOutcome.PARTIAL_APPROVE.transition(), ReviewOutcome.PARTIAL_REJECT.transition());

  /**
   * Partial decisions publish or drop a change request's changes one by one inside the approval
   * step, so only a workflow in Enforce approval mode can allow them, and the step still leaves the
   * workflow only through its approve and reject edges.
   */
  private static void validatePartialDecisions(
      WorkflowDefinition workflowDefinition,
      WorkflowNodeDefinitionInterface node,
      List<EdgeDefinition> outgoingEdges) {
    if (allowsPartialDecisions(node)
        && !GovernanceApprovalRegistry.holdsChanges(workflowDefinition)) {
      throw BadRequestException.of(
          String.format(
              "Workflow '%s': User approval task '%s' allows partial decisions, which only a "
                  + "workflow in Enforce approval mode supports",
              workflowDefinition.getName(), node.getNodeDisplayName()));
    }
    outgoingEdges.stream()
        .map(EdgeDefinition::getCondition)
        .filter(Objects::nonNull)
        .map(String::trim)
        .filter(
            condition -> PARTIAL_DECISION_CONDITIONS.stream().anyMatch(condition::equalsIgnoreCase))
        .findFirst()
        .ifPresent(
            condition -> {
              throw BadRequestException.of(
                  String.format(
                      "Workflow '%s': User approval task '%s' has a '%s' sequence flow; partial "
                          + "decisions are handled inside the approval step, which leaves only "
                          + "through its approve and reject flows",
                      workflowDefinition.getName(), node.getNodeDisplayName(), condition));
            });
  }

  @SuppressWarnings("unchecked")
  private static boolean allowsPartialDecisions(WorkflowNodeDefinitionInterface node) {
    boolean allowed = false;
    if (node.getConfig() != null) {
      Map<String, Object> config = JsonUtils.readOrConvertValue(node.getConfig(), Map.class);
      allowed = Boolean.TRUE.equals(config.get("allowPartialDecisions"));
    }
    return allowed;
  }

  private static final Set<String> APPROVE_CONDITIONS =
      Set.of(Workflow.APPROVE_CONDITION, Workflow.LEGACY_APPROVE_CONDITION);
  private static final Set<String> REJECT_CONDITIONS =
      Set.of(Workflow.REJECT_CONDITION, Workflow.LEGACY_REJECT_CONDITION);

  /**
   * Checks if a node is a conditional task that requires TRUE/FALSE outputs.
   */
  private boolean isConditionalTask(WorkflowNodeDefinitionInterface node) {
    String nodeType = node.getSubType();
    return "checkEntityAttributesTask".equals(nodeType)
        || "userApprovalTask".equals(nodeType)
        || "checkChangeDescriptionTask".equals(nodeType);
  }

  @SuppressWarnings("unchecked")
  private List<String> getConfiguredUserApprovalTransitions(WorkflowNodeDefinitionInterface node) {
    List<String> transitionIds = new ArrayList<>();
    if (node.getConfig() != null) {
      Map<String, Object> config = JsonUtils.readOrConvertValue(node.getConfig(), Map.class);
      collectTransitionMetadataIds(config.get("transitionMetadata"), transitionIds);
      collectExpiryTimerTransitionId(config.get("expiryTimer"), transitionIds);
    }
    return transitionIds;
  }

  @SuppressWarnings("unchecked")
  private void collectTransitionMetadataIds(Object transitionMetadata, List<String> transitionIds) {
    if (transitionMetadata == null) {
      return;
    }
    List<Map<String, Object>> transitions =
        JsonUtils.readOrConvertValue(transitionMetadata, List.class);
    for (Map<String, Object> transition : transitions) {
      if (transition == null) {
        continue;
      }
      Object transitionId = transition.get("id");
      if (transitionId instanceof String id && !id.isBlank()) {
        transitionIds.add(id.trim());
      }
    }
  }

  // expiryTimer.transitionId is a legitimate outgoing edge condition on a user approval task —
  // it is emitted by the boundary timer's ExpireOnTimerImpl service task, not by a user click.
  // Without this, workflows that use expiryTimer fail validation because the outgoing edge
  // named after transitionId is not declared in transitionMetadata.
  @SuppressWarnings("unchecked")
  private void collectExpiryTimerTransitionId(Object expiryTimer, List<String> transitionIds) {
    if (expiryTimer == null) {
      return;
    }
    Map<String, Object> timerConfig = JsonUtils.readOrConvertValue(expiryTimer, Map.class);
    Object transitionId = timerConfig.get("transitionId");
    if (transitionId instanceof String id && !id.isBlank()) {
      transitionIds.add(id.trim());
    }
  }

  private void validateUserApprovalTransitions(
      String workflowName,
      String nodeDisplayName,
      List<String> configuredTransitions,
      List<EdgeDefinition> outgoingEdges) {
    Set<String> configuredTransitionSet = Set.copyOf(configuredTransitions);
    Set<String> outgoingConditions = new java.util.HashSet<>();
    for (EdgeDefinition edge : outgoingEdges) {
      if (edge.getCondition() != null && !edge.getCondition().isBlank()) {
        outgoingConditions.add(edge.getCondition().trim());
      }
    }

    List<String> missingTransitions =
        configuredTransitions.stream()
            .filter(transitionId -> !outgoingConditions.contains(transitionId))
            .toList();
    if (!missingTransitions.isEmpty()) {
      throw BadRequestException.of(
          String.format(
              "Workflow '%s': User approval task '%s' must have outgoing sequence flows for every configured transition. Missing conditions for %s",
              workflowName, nodeDisplayName, missingTransitions));
    }

    List<String> unexpectedConditions =
        outgoingConditions.stream()
            .filter(condition -> !configuredTransitionSet.contains(condition))
            .sorted()
            .toList();
    if (!unexpectedConditions.isEmpty()) {
      throw BadRequestException.of(
          String.format(
              "Workflow '%s': User approval task '%s' has outgoing sequence flows with conditions not declared in transitionMetadata: %s",
              workflowName, nodeDisplayName, unexpectedConditions));
    }
  }
}
