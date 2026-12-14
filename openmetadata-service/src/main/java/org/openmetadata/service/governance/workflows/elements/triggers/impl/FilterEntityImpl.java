package org.openmetadata.service.governance.workflows.elements.triggers.impl;

import static org.openmetadata.service.governance.workflows.Workflow.CHANGED_BY_BOT_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.GLOBAL_NAMESPACE;
import static org.openmetadata.service.governance.workflows.Workflow.INHERITED_CHANGE_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.RELATED_ENTITY_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.TRIGGERING_EVENT_TYPE_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.TRIGGERING_OBJECT_ID_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.TRIGGERING_VERSION_VARIABLE;
import static org.openmetadata.service.governance.workflows.elements.triggers.EventBasedEntityTrigger.PASSES_FILTER_VARIABLE;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Metrics;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.flowable.common.engine.api.delegate.Expression;
import org.flowable.engine.delegate.DelegateExecution;
import org.flowable.engine.delegate.JavaDelegate;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.RecognizerFeedback;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.governance.approval.ChangeRequestRun;
import org.openmetadata.service.governance.approval.GovernanceApprovalRegistry;
import org.openmetadata.service.governance.workflows.TriggeringChange;
import org.openmetadata.service.governance.workflows.WorkflowHandler;
import org.openmetadata.service.governance.workflows.WorkflowInstanceListener;
import org.openmetadata.service.governance.workflows.WorkflowVariableHandler;
import org.openmetadata.service.governance.workflows.elements.TriggerFactory;
import org.openmetadata.service.governance.workflows.inheritance.InheritedChange;
import org.openmetadata.service.governance.workflows.read.DeclaredFields;
import org.openmetadata.service.governance.workflows.read.WorkflowReadContext;
import org.openmetadata.service.governance.workflows.read.WorkflowReadContextFactory;
import org.openmetadata.service.governance.workflows.trigger.AllOf;
import org.openmetadata.service.governance.workflows.trigger.EntityAtEvent;
import org.openmetadata.service.governance.workflows.trigger.EntityTriggerFilters;
import org.openmetadata.service.governance.workflows.trigger.TriggerFilter;
import org.openmetadata.service.jdbi3.RecognizerFeedbackRepository;
import org.openmetadata.service.resources.feeds.MessageParser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class FilterEntityImpl implements JavaDelegate {
  private static final Counter STARTED_BUT_FILTERED =
      Counter.builder("workflow.prestart.disagreements")
          .description("Runs the dispatcher started that the trigger's own filter then ended")
          .tag("direction", "started_but_filtered")
          .register(Metrics.globalRegistry);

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
    } else if (changeRequest != null) {
      // A change-request run was admitted at submission with the reviewing workflow's own
      // include/exclude/filter; only that workflow runs it and every other hook workflow on the
      // entity type ignores it.
      passesFilter = mainWorkflowName(execution).equals(changeRequest.workflowName());
    } else if (!listsBotThatMadeTheChange(varHandler, execution)) {
      passesFilter = false;
    } else {
      passesFilter =
          passesEntityFilters(
                  WorkflowReadContextFactory.related(execution, varHandler, GLOBAL_NAMESPACE),
                  varHandler,
                  excludedFilter,
                  includeFields,
                  filterLogic)
              && !leavesDecided(execution, varHandler);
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
    countDisagreement(execution, passesFilter);
    execution.setVariable(PASSES_FILTER_VARIABLE, passesFilter);
  }

  // A run a parent's change started leaves an asset whose review ended to the workflow that decided
  // it (InheritedChange#leavesDecided); any other run is judged by its change alone. The status is
  // read through the run's read context, which the filters above already filled.
  private boolean leavesDecided(DelegateExecution execution, WorkflowVariableHandler varHandler) {
    return varHandler.getNamespacedVariable(GLOBAL_NAMESPACE, INHERITED_CHANGE_VARIABLE) != null
        && InheritedChange.leavesDecided(
            Entity.getEntityByName(
                Entity.WORKFLOW_DEFINITION, mainWorkflowName(execution), "", Include.NON_DELETED),
            (EntityInterface<?>)
                WorkflowReadContextFactory.related(execution, varHandler, GLOBAL_NAMESPACE)
                    .entity(DeclaredFields.of(List.of(InheritedChange.STATUS_FIELD))));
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

  // The dispatcher judged this filter before starting the run; ending here means the two disagree.
  private static void countDisagreement(DelegateExecution execution, boolean passesFilter) {
    Object context = execution.getTransientVariable(WorkflowReadContext.VARIABLE);
    if (!passesFilter && context instanceof WorkflowReadContext read && read.seededByDispatcher()) {
      STARTED_BUT_FILTERED.increment();
    }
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

  /**
   * The same filters the dispatcher judged before it started the run, on the run's read context,
   * which the dispatcher seeds with its own read. The bot check ran before, without a read.
   */
  private static boolean passesEntityFilters(
      WorkflowReadContext context,
      WorkflowVariableHandler varHandler,
      List<String> excludedFilter,
      List<String> includeFields,
      String filterLogic) {
    String entityType = context.link().getEntityType();
    EntityInterface<?> entity =
        (EntityInterface<?>) context.entity(EntityTriggerFilters.fieldsRead(filterLogic));
    Object version =
        varHandler.getNamespacedVariable(GLOBAL_NAMESPACE, TRIGGERING_VERSION_VARIABLE);
    Object inheritedChange =
        varHandler.getNamespacedVariable(GLOBAL_NAMESPACE, INHERITED_CHANGE_VARIABLE);
    TriggerFilter filters =
        new AllOf(EntityTriggerFilters.of(entityType, includeFields, excludedFilter, filterLogic));
    return filters.passes(
        new EntityAtEvent(
            entity,
            TriggeringChange.of(entity, version, inheritedChange),
            eventTypeOf(varHandler),
            botOf(varHandler)));
  }

  // Flowable hands process variables back as Object; the dispatcher stores the event type as a
  // String. A run started before the event type was recorded carries none.
  private static String eventTypeOf(WorkflowVariableHandler varHandler) {
    return Objects.toString(
        varHandler.getNamespacedVariable(GLOBAL_NAMESPACE, TRIGGERING_EVENT_TYPE_VARIABLE), null);
  }

  private static String botOf(WorkflowVariableHandler varHandler) {
    return varHandler.getNamespacedVariable(GLOBAL_NAMESPACE, CHANGED_BY_BOT_VARIABLE)
            instanceof String bot
        ? bot
        : null;
  }
}
