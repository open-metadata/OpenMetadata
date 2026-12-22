package org.openmetadata.service.governance.workflows.elements.triggers.impl;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.service.governance.workflows.Workflow.CHANGED_BY_BOT_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.GLOBAL_NAMESPACE;
import static org.openmetadata.service.governance.workflows.Workflow.INHERITED_CHANGE_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.LIFECYCLE_RESTART_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.RELATED_ENTITY_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.TRIGGERING_EVENT_TYPE_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.TRIGGERING_OBJECT_ID_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.TRIGGERING_VERSION_VARIABLE;
import static org.openmetadata.service.governance.workflows.elements.triggers.EventBasedEntityTrigger.PASSES_FILTER_VARIABLE;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.flowable.common.engine.api.delegate.Expression;
import org.flowable.engine.delegate.DelegateExecution;
import org.flowable.engine.delegate.JavaDelegate;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.RecognizerFeedback;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.governance.approval.ChangeRequestRun;
import org.openmetadata.service.governance.approval.GovernanceApprovalRegistry;
import org.openmetadata.service.governance.workflows.AIAssetApprovalWorkflow;
import org.openmetadata.service.governance.workflows.TriggeringChange;
import org.openmetadata.service.governance.workflows.WorkflowHandler;
import org.openmetadata.service.governance.workflows.WorkflowInstanceListener;
import org.openmetadata.service.governance.workflows.WorkflowVariableHandler;
import org.openmetadata.service.governance.workflows.elements.TriggerFactory;
import org.openmetadata.service.governance.workflows.elements.triggers.WorkflowTriggerFilters;
import org.openmetadata.service.governance.workflows.inheritance.InheritedChange;
import org.openmetadata.service.jdbi3.GlossaryTermRepository;
import org.openmetadata.service.jdbi3.RecognizerFeedbackRepository;
import org.openmetadata.service.resources.feeds.MessageParser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class FilterEntityImpl implements JavaDelegate {
  private static final Logger log = LoggerFactory.getLogger(FilterEntityImpl.class);
  private Expression excludedFieldsExpr;
  private Expression includeFieldsExpr;
  private Expression filterExpr;

  @Override
  public void execute(DelegateExecution execution) {
    WorkflowVariableHandler varHandler = new WorkflowVariableHandler(execution);
    List<String> excludedFilter = null;
    if (excludedFieldsExpr != null && excludedFieldsExpr.getValue(execution) != null) {
      excludedFilter =
          JsonUtils.readOrConvertValue(excludedFieldsExpr.getValue(execution), List.class);
    }

    List<String> includeFields = null;
    if (includeFieldsExpr != null && includeFieldsExpr.getValue(execution) != null) {
      includeFields =
          JsonUtils.readOrConvertValue(includeFieldsExpr.getValue(execution), List.class);
    }

    String entityLinkStr =
        (String) varHandler.getNamespacedVariable(GLOBAL_NAMESPACE, RELATED_ENTITY_VARIABLE);

    // eventBasedEntity triggers get relatedEntity from the change event that started them; a
    // null value here means the trigger was invoked without one (e.g. the manual trigger REST
    // endpoint for a workflow type that expects an event context). Short-circuit with
    // passesFilter=false so the workflow does not advance, instead of NPE'ing in the parser.
    if (entityLinkStr == null || entityLinkStr.isBlank()) {
      log.debug(
          "Trigger {} - no relatedEntity in variables; skipping",
          WorkflowHandler.getProcessDefinitionKeyFromId(execution.getProcessDefinitionId()));
      execution.setVariable(PASSES_FILTER_VARIABLE, false);
      return;
    }

    // Parse entity type from entity link to determine which filter to use
    MessageParser.EntityLink entityLink = MessageParser.EntityLink.parse(entityLinkStr);
    String entityType = entityLink.getEntityType();

    // Extract entity-specific filter
    String filterLogic =
        TriggerEntityFilter.forEntityType(
            filterExpr != null ? filterExpr.getValue(execution) : null, entityType);

    ChangeRequestRun changeRequest = ChangeRequestRun.from(varHandler).orElse(null);
    boolean passesFilter;
    if (startsNoRun(execution)) {
      passesFilter = false;
    } else if (isTagFeedbackCreation(varHandler)) {
      // We skip the entity filtering for this special case
      passesFilter = true;
    } else if (Boolean.TRUE.equals(
        varHandler.getNamespacedVariable(GLOBAL_NAMESPACE, LIFECYCLE_RESTART_VARIABLE))) {
      // A lifecycle restarted after an approved status request carries on from the stage the
      // request set, a change its exclude list skips by design; only its entity filter applies.
      passesFilter =
          !TriggerEntityFilter.excludes(
              filterLogic, Entity.getEntity(entityLink, "*", Include.ALL));
    } else if (changeRequest != null) {
      // A change-request run was admitted at submission with the reviewing workflow's own
      // include/exclude/filter; only that workflow runs it and every other hook workflow on the
      // entity type ignores it.
      passesFilter = mainWorkflowName(execution).equals(changeRequest.workflowName());
    } else if (!listsBotThatMadeTheChange(varHandler, execution)
        || !AIAssetApprovalWorkflow.acceptsEvent(
            mainWorkflowName(execution), entityType, varHandler)) {
      passesFilter = false;
    } else {
      passesFilter =
          passesExcludedFilter(
                  entityLinkStr,
                  TriggeringEvent.from(varHandler),
                  excludedFilter,
                  includeFields,
                  filterLogic)
              && !leavesDecided(execution, varHandler, entityLinkStr);
    }

    // Duplicate-instance supersede is intentionally NOT done here. Deciding "the new event
    // supersedes the old" at trigger time is too early: this filter runs before the workflow
    // evaluates checkChangeDescription/checkEntityAttributes, so a no-op event that passes the
    // entity filter but creates no task would still kill a valid pending approval. The supersede
    // now happens at task-creation time in CreateTask, where the run has genuinely produced a new
    // approval task. See CreateTask#supersedePriorApprovalTask.
    String workflowKey =
        WorkflowHandler.getProcessDefinitionKeyFromId(execution.getProcessDefinitionId());
    log.debug("Trigger {} - Entity {} passes filter: {}", workflowKey, entityLinkStr, passesFilter);
    execution.setVariable(PASSES_FILTER_VARIABLE, passesFilter);
  }

  // A run a parent's change started leaves an asset whose review ended to the workflow that decided
  // it (InheritedChange#leavesDecided); any other run is judged by its change alone.
  private boolean leavesDecided(
      DelegateExecution execution, WorkflowVariableHandler varHandler, String entityLinkStr) {
    return varHandler.getNamespacedVariable(GLOBAL_NAMESPACE, INHERITED_CHANGE_VARIABLE) != null
        && InheritedChange.leavesDecided(
            Entity.getEntityByName(
                Entity.WORKFLOW_DEFINITION, mainWorkflowName(execution), "", Include.NON_DELETED),
            Entity.getEntity(MessageParser.EntityLink.parse(entityLinkStr), "*", Include.ALL));
  }

  // A suspended workflow starts no new run; the runs it already started keep going
  // (ADR:2026-12-03-a-suspended-workflow-finishes-the-runs-it-already-started). A run its start
  // listener marked as a suspended start stays stopped even if the workflow was resumed before this
  // asynchronous step. Checked before any entity is read, so a suspended workflow costs no load.
  private boolean startsNoRun(DelegateExecution execution) {
    return Boolean.TRUE.equals(
            execution.getVariable(WorkflowInstanceListener.SUSPENDED_START_VARIABLE))
        || WorkflowHandler.stopsNewRuns(mainWorkflowName(execution));
  }

  private boolean isTagFeedbackCreation(WorkflowVariableHandler varHandler) {
    // If the triggering object is a recognizer and points to the workflow's related entity
    // then this is a feedback creation workflow, and we should let it through

    String entityLinkStr =
        (String) varHandler.getNamespacedVariable(GLOBAL_NAMESPACE, RELATED_ENTITY_VARIABLE);
    // Parse entity type from entity link to determine which filter to use
    MessageParser.EntityLink entityLink = MessageParser.EntityLink.parse(entityLinkStr);

    if (!Entity.TAG.equals(entityLink.getEntityType())) return false;

    Optional<String> feedbackId =
        Optional.ofNullable(
            (String)
                varHandler.getNamespacedVariable(GLOBAL_NAMESPACE, TRIGGERING_OBJECT_ID_VARIABLE));

    if (feedbackId.isEmpty()) return false;

    RecognizerFeedbackRepository repository =
        new RecognizerFeedbackRepository(Entity.getCollectionDAO());

    RecognizerFeedback feedback;
    try {
      feedback = repository.get(UUID.fromString(feedbackId.get()));
    } catch (EntityNotFoundException ignored) {
      log.info(
          "Triggering object with id {} not found. Related entity link: {}",
          feedbackId.get(),
          entityLinkStr);
      return false;
    }

    return feedback.getTagFQN().equals(entityLink.getEntityFQN());
  }

  /**
   * A change by a bot that some workflow on the entity type lists in triggeringBots reaches every
   * workflow on that type. A change has one author, so it carries the one bot that made it; this
   * workflow runs it only if its triggeringBots list, which may name several bots, contains that bot.
   * A person's change carries no bot.
   */
  private boolean listsBotThatMadeTheChange(
      WorkflowVariableHandler varHandler, DelegateExecution execution) {
    // Flowable returns process variables as untyped Object; the consumer stores the bot user's name
    // as a String.
    Object changedByBot =
        varHandler.getNamespacedVariable(GLOBAL_NAMESPACE, CHANGED_BY_BOT_VARIABLE);
    return !(changedByBot instanceof String botUser)
        || GovernanceApprovalRegistry.isTriggeringBotOfWorkflow(
            mainWorkflowName(execution), botUser);
  }

  private String mainWorkflowName(DelegateExecution execution) {
    String key = WorkflowHandler.getProcessDefinitionKeyFromId(execution.getProcessDefinitionId());
    return key != null && key.endsWith("Trigger")
        ? TriggerFactory.getMainWorkflowDefinitionNameFromTrigger(key)
        : String.valueOf(key);
  }

  private boolean passesExcludedFilter(
      String entityLinkStr,
      TriggeringEvent triggeringEvent,
      List<String> excludedFilter,
      List<String> includeFields,
      String filterLogic) {
    MessageParser.EntityLink entityLink = MessageParser.EntityLink.parse(entityLinkStr);
    String entityType = entityLink.getEntityType();
    EntityInterface<?> entity = Entity.getEntity(entityLink, "*", Include.ALL);
    ChangeDescription change =
        TriggeringChange.of(entity, triggeringEvent.version(), triggeringEvent.inheritedChange());

    boolean fieldBasedFilter;
    if (change == null) {
      fieldBasedFilter = triggeringEvent.mayCarryNoChange();
    } else {
      List<FieldChange> changedFields = getAllChangedFields(change);
      fieldBasedFilter =
          !isPropertyRemoval(entity, change)
              && (changedFields.isEmpty()
                  || passesFieldBasedFilter(
                      entityType, changedFields, includeFields, excludedFilter));
    }

    return fieldBasedFilter && !TriggerEntityFilter.excludes(filterLogic, entity);
  }

  /**
   * The version the triggering event produced and the event's type. Only a create carries no change:
   * an update that leaves none (an edit undone within its session reverts the entity to a version
   * without one, and a follow never stores one) has nothing for include/exclude to judge. A run
   * started before the event type was recorded keeps treating a missing change as a create.
   */
  private record TriggeringEvent(Object version, Object type, Object inheritedChange) {
    static TriggeringEvent from(WorkflowVariableHandler varHandler) {
      return new TriggeringEvent(
          varHandler.getNamespacedVariable(GLOBAL_NAMESPACE, TRIGGERING_VERSION_VARIABLE),
          varHandler.getNamespacedVariable(GLOBAL_NAMESPACE, TRIGGERING_EVENT_TYPE_VARIABLE),
          varHandler.getNamespacedVariable(GLOBAL_NAMESPACE, INHERITED_CHANGE_VARIABLE));
    }

    boolean mayCarryNoChange() {
      return TriggeringChange.mayCarryNoChange(type);
    }
  }

  // A term that lost values because their definition left was not edited; the definition change
  // is what a workflow reviews, and a run here would hold or roll back a value with no property.
  private boolean isPropertyRemoval(EntityInterface<?> entity, ChangeDescription change) {
    return entity instanceof GlossaryTerm term
        && ((GlossaryTermRepository) Entity.getEntityRepository(Entity.GLOSSARY_TERM))
            .onlyLostUndeclaredValues(term, change);
  }

  private List<FieldChange> getAllChangedFields(ChangeDescription changeDescription) {
    List<FieldChange> allChanges = new ArrayList<>(listOrEmpty(changeDescription.getFieldsAdded()));
    allChanges.addAll(listOrEmpty(changeDescription.getFieldsDeleted()));
    allChanges.addAll(listOrEmpty(changeDescription.getFieldsUpdated()));
    return allChanges;
  }

  private boolean passesFieldBasedFilter(
      String entityType,
      List<FieldChange> changedFields,
      List<String> includeFields,
      List<String> excludedFilter) {
    // A change fires the workflow when it touches one of this entity type's trigger fields,
    // subject to include/exclude (see WorkflowTriggerFilters).
    return changedFields.stream()
        .anyMatch(
            field ->
                WorkflowTriggerFilters.fieldTriggers(
                    entityType, field.getName(), includeFields, excludedFilter));
  }
}
