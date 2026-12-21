package org.openmetadata.service.governance.workflows;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.service.governance.workflows.Workflow.CHANGED_BY_BOT_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.GLOBAL_NAMESPACE;
import static org.openmetadata.service.governance.workflows.Workflow.RECOGNIZER_FEEDBACK;
import static org.openmetadata.service.governance.workflows.Workflow.RELATED_ENTITY_ID_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.RELATED_ENTITY_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.TRIGGERING_EVENT_TYPE_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.TRIGGERING_OBJECT_ID_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.TRIGGERING_VERSION_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.UPDATED_BY_VARIABLE;
import static org.openmetadata.service.governance.workflows.WorkflowVariableHandler.getNamespacedVariableName;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.tuple.Pair;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.entity.events.SubscriptionDestination;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.ProviderType;
import org.openmetadata.schema.type.RecognizerFeedback;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.alerting.audience.Recipient;
import org.openmetadata.service.alerting.channel.Destination;
import org.openmetadata.service.events.consumer.EventPublisherException;
import org.openmetadata.service.exception.CatalogExceptionMessage;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.governance.approval.GovernanceApprovalRegistry;
import org.openmetadata.service.governance.workflows.elements.triggers.WorkflowTriggerFilters;
import org.openmetadata.service.governance.workflows.inheritance.InheritedChangeFanOut;
import org.openmetadata.service.governance.workflows.inheritance.ParentChange;
import org.openmetadata.service.jdbi3.RecognizerFeedbackRepository;
import org.openmetadata.service.resources.feeds.MessageParser;
import org.openmetadata.service.tasks.DerivedAssigneeRefreshJob;
import org.openmetadata.service.util.Registry;

@Slf4j
public class WorkflowEventConsumer implements Destination<ChangeEvent> {
  public static final String GOVERNANCE_BOT = Entity.GOVERNANCE_BOT_NAME;
  private static final String PROVIDER_FIELD = "provider";

  private final SubscriptionDestination subscriptionDestination;
  private final EventSubscription eventSubscription;

  // TODO: Understand if we need to consider ENTITY_NO_CHANGE, ENTITY_FIELDS_CHANGED or
  // ENTITY_RESTORED.
  private static final List<EventType> validEventTypes =
      List.of(EventType.ENTITY_CREATED, EventType.ENTITY_UPDATED);
  private static final List<String> validEntityTypes =
      List.of(
          Entity.GLOSSARY_TERM,
          Entity.TABLE,
          Entity.DASHBOARD,
          Entity.PIPELINE,
          Entity.TOPIC,
          Entity.CONTAINER,
          Entity.DATABASE,
          Entity.DATABASE_SCHEMA,
          Entity.STORED_PROCEDURE,
          Entity.DASHBOARD_DATA_MODEL,
          Entity.CHART,
          Entity.MLMODEL,
          Entity.SEARCH_INDEX,
          Entity.API_ENDPOINT,
          Entity.API_COLLECTION,
          Entity.FILE,
          Entity.DIRECTORY,
          Entity.SPREADSHEET,
          Entity.WORKSHEET,
          Entity.DATABASE_SERVICE,
          Entity.DASHBOARD_SERVICE,
          Entity.MESSAGING_SERVICE,
          Entity.PIPELINE_SERVICE,
          Entity.MLMODEL_SERVICE,
          Entity.STORAGE_SERVICE,
          Entity.SEARCH_SERVICE,
          Entity.API_SERVICE,
          Entity.METADATA_SERVICE,
          Entity.DRIVE_SERVICE,
          Entity.LLM_SERVICE,
          Entity.MCP_SERVICE,
          Entity.SECURITY_SERVICE,
          Entity.DOMAIN,
          Entity.DATA_PRODUCT,
          Entity.GLOSSARY,
          Entity.CLASSIFICATION,
          Entity.TAG,
          Entity.POLICY,
          Entity.ROLE,
          Entity.TEAM,
          Entity.USER,
          Entity.BOT,
          Entity.APPLICATION,
          Entity.INGESTION_PIPELINE,
          Entity.TEST_SUITE,
          Entity.TEST_CASE,
          Entity.QUERY,
          Entity.METRIC,
          Entity.DATA_INSIGHT_CHART,
          Entity.DATA_CONTRACT,
          Entity.PAGE,
          Entity.AI_APPLICATION,
          Entity.AI_SKILL,
          Entity.LLM_MODEL,
          Entity.MCP_SERVER,
          Entity.PROMPT_TEMPLATE,
          Entity.AI_GOVERNANCE_POLICY,
          Entity.AI_GOVERNANCE_FRAMEWORK,
          Entity.AI_FRAMEWORK_CONTROL);

  private static final Registry<Function<ChangeEvent, Map<String, Object>>> handlerRegistry =
      new Registry<>(WorkflowEventConsumer::defaultHandler);

  static {
    handlerRegistry.register(
        Entity.RECOGNIZER_FEEDBACK, WorkflowEventConsumer::handleTagRecognizerFeedback);
  }

  public WorkflowEventConsumer(
      EventSubscription eventSubscription, SubscriptionDestination subscriptionDestination) {
    this.eventSubscription = eventSubscription;
    this.subscriptionDestination = subscriptionDestination;
  }

  public void sendMessage(ChangeEvent event, Set<Recipient> recipients)
      throws EventPublisherException {
    EventType eventType = event.getEventType();
    String entityType = event.getEntityType();

    String signal = String.format("%s-%s", entityType, eventType.toString());

    LOG.debug(
        "WorkflowEventConsumer - Received event for entityType: {}, eventType: {}, entityId: {}",
        entityType,
        eventType,
        event.getEntityId());

    if (!validEventTypes.contains(event.getEventType())) {
      return;
    }

    Author author = authorOf(event);
    handleParentChange(event, author);

    if (author == Author.OTHER_BOT) {
      LOG.debug(
          "Skipping bot change by {} for entity {} of type: {}",
          event.getUserName(),
          event.getEntityFullyQualifiedName(),
          event.getEntityType());
      return;
    }

    Function<ChangeEvent, Map<String, Object>> handler = handlerRegistry.get(event.getEntityType());

    if (handler == null) {
      LOG.debug("No handler found in registry for entity type {}", event.getEntityType());
      return;
    }

    LOG.debug("WorkflowEventConsumer - Generated Signal: {}", signal);

    Map<String, Object> variables;
    try {
      variables = withChangedByBot(handler.apply(event), author, event);

      if (variables != null && !variables.isEmpty()) {
        LOG.info("WorkflowEventConsumer - Triggering with signal: {}", signal);
        WorkflowHandler.getInstance().triggerWithSignal(signal, variables);
      }
    } catch (EntityNotFoundException e) {
      LOG.debug(
          "Skipping workflow event for {} {} - entity {} was deleted before processing",
          eventType,
          entityType,
          event.getEntityId());
    } catch (Exception exc) {
      LOG.error("WorkflowEventConsumer - Error processing event", exc);
      String message =
          CatalogExceptionMessage.eventPublisherFailedToPublish(
              subscriptionDestination.getType(), event, exc.getMessage());
      LOG.error(message);
      throw new EventPublisherException(
          CatalogExceptionMessage.eventPublisherFailedToPublish(
              subscriptionDestination.getType(), exc.getMessage()),
          Pair.of(subscriptionDestination.getId(), event));
    }
  }

  /**
   * A change the entities under this one see - owners, reviewers, inherited fields or a move - by
   * anyone, a bot included: open tasks whose assignees were derived from it are derived again, and
   * the workflows that start on inherited changes are started for the entities that inherit it.
   * A failure is logged and never holds back the workflows this event starts.
   * ADR:2026-12-09-derived-task-assignees-follow-the-entity
   */
  private static void handleParentChange(ChangeEvent event, Author author) {
    try {
      ParentChange.of(event, parentChangeAuthor(event, author))
          .ifPresent(
              change -> {
                refreshDerivedAssignees(change);
                startInheritedChangeWorkflows(change, event.getTimestamp());
              });
    } catch (RuntimeException e) {
      // Isolation boundary: reading what the children see must not fail the event, which would
      // hold back every workflow trigger behind it.
      LOG.error(
          "Could not read the change {} {} makes for the entities under it",
          event.getEntityType(),
          event.getEntityFullyQualifiedName(),
          e);
    }
  }

  /**
   * Who made a change for the entities under the changed one. Whether a bot starts workflows there
   * depends on the types below, not the changed entity's: a bot no workflow on the changed type
   * lists may still be listed by a workflow on a type that inherits from it, and each type's
   * workflows check their own list. Workflow automation starts none.
   */
  static ParentChange.Author parentChangeAuthor(ChangeEvent event, Author author) {
    final boolean automation = isWorkflowAutomation(event.getUserName(), event.getImpersonatedBy());
    final boolean bot = author == Author.TRIGGERING_BOT || author == Author.OTHER_BOT;
    return new ParentChange.Author(
        !(bot && automation), bot && !automation ? event.getUserName() : null);
  }

  // Each listener is isolated from the other and from the event: a failed refresh still starts the
  // children's workflows, and neither fails the event. Both run as background jobs, so a parent
  // with
  // many open tasks under it never holds up the workflows of later events.
  private static void refreshDerivedAssignees(ParentChange change) {
    if (change.changesAssigneeSources()) {
      try {
        DerivedAssigneeRefreshJob.enqueue(change);
      } catch (RuntimeException e) {
        LOG.error(
            "Could not refresh the task assignees derived from {} {}",
            change.entityType(),
            change.entityFqn(),
            e);
      }
    }
  }

  private static void startInheritedChangeWorkflows(ParentChange change, Long changedAt) {
    try {
      InheritedChangeFanOut.startFor(change, changedAt);
    } catch (RuntimeException e) {
      LOG.error(
          "Could not start the workflows of the entities under {} {}",
          change.entityType(),
          change.entityFqn(),
          e);
    }
  }

  /** Who made a change, as far as deciding which workflows it reaches. */
  enum Author {
    PERSON,
    // A bot's create of an entity an automation provides; its workflows review it as a person's.
    AUTOMATION_PROPOSAL,
    // A bot some workflow on the entity type lists in triggeringBots; only those workflows run.
    TRIGGERING_BOT,
    // Any other bot, and workflow automation itself; no workflow runs.
    OTHER_BOT
  }

  static Author authorOf(ChangeEvent event) {
    Author author = Author.PERSON;
    if (isBotChange(event.getUserName(), event.getImpersonatedBy())) {
      author = botAuthorOf(event);
    }
    return author;
  }

  private static Author botAuthorOf(ChangeEvent event) {
    Author author = Author.OTHER_BOT;
    if (isAutomationProposal(event)) {
      author = Author.AUTOMATION_PROPOSAL;
    } else if (!isWorkflowAutomation(event.getUserName(), event.getImpersonatedBy())
        && GovernanceApprovalRegistry.isTriggeringBotOf(
            event.getEntityType(), event.getUserName())) {
      author = Author.TRIGGERING_BOT;
    }
    return author;
  }

  /** A write made by a workflow itself: governance-bot, or a user impersonated by it. */
  public static boolean isWorkflowAutomation(String userName, String impersonatedBy) {
    return GOVERNANCE_BOT.equals(userName) || GOVERNANCE_BOT.equals(impersonatedBy);
  }

  // Tells each workflow's trigger filter which bot made the change, so a workflow whose
  // triggeringBots list does not contain it skips the run.
  private static Map<String, Object> withChangedByBot(
      Map<String, Object> variables, Author author, ChangeEvent event) {
    Map<String, Object> result = variables;
    if (author == Author.TRIGGERING_BOT && variables != null && !variables.isEmpty()) {
      result = new HashMap<>(variables);
      result.put(
          getNamespacedVariableName(GLOBAL_NAMESPACE, CHANGED_BY_BOT_VARIABLE),
          event.getUserName());
    }
    return result;
  }

  /**
   * A bot change: any change whose updatedBy user is a bot, and workflow automation, which writes as
   * the acting user with governance-bot as impersonator. It starts only the workflows that list the
   * bot in {@code triggeringBots}, and workflow automation starts none. A bot impersonating a user
   * records that user as updatedBy, so the change is the user's.
   */
  public static boolean isBotChange(String userName, String impersonatedBy) {
    return isBotChange(userName, impersonatedBy, Include.NON_DELETED);
  }

  public static boolean isHistoricalBotChange(String userName, String impersonatedBy) {
    return isBotChange(userName, impersonatedBy, Include.ALL);
  }

  private static boolean isBotChange(String userName, String impersonatedBy, Include include) {
    boolean botChange = isWorkflowAutomation(userName, impersonatedBy);
    if (!botChange && userName != null) {
      User actor = Entity.findByNameOrNull(Entity.USER, userName, include);
      botChange = actor != null && Boolean.TRUE.equals(actor.getIsBot());
    }
    return botChange;
  }

  /**
   * A bot that creates an entity an automation provides, such as a glossary term an AI agent
   * derived from a memory, proposes it: the entity's workflows review it as they review a person's
   * change. A workflow's own writes never count, so a workflow cannot start itself.
   */
  static boolean isAutomationProposal(ChangeEvent event) {
    return EventType.ENTITY_CREATED.equals(event.getEventType())
        && !GOVERNANCE_BOT.equals(event.getUserName())
        && !GOVERNANCE_BOT.equals(event.getImpersonatedBy())
        && ProviderType.AUTOMATION.value().equals(providerOf(event));
  }

  // The event carries the created entity: as stored JSON text from a request, or as an object.
  private static String providerOf(ChangeEvent event) {
    return event.getEntity() == null
        ? null
        : JsonUtils.readOrConvertValue(event.getEntity(), JsonNode.class)
            .path(PROVIDER_FIELD)
            .asText(null);
  }

  /**
   * The variables a run of an entity's workflow starts with when no change event starts it, such as
   * the lifecycle carrying on after an approved status request moved the entity.
   */
  public static Map<String, Object> runVariables(
      String entityType, EntityInterface<?> entity, String updatedBy) {
    Map<String, Object> variables = new HashMap<>();
    variables.put(
        getNamespacedVariableName(GLOBAL_NAMESPACE, RELATED_ENTITY_VARIABLE),
        new MessageParser.EntityLink(entityType, entity.getFullyQualifiedName()).getLinkString());
    variables.put(
        getNamespacedVariableName(GLOBAL_NAMESPACE, RELATED_ENTITY_ID_VARIABLE),
        entity.getId().toString());
    variables.put(getNamespacedVariableName(GLOBAL_NAMESPACE, UPDATED_BY_VARIABLE), updatedBy);
    variables.put(
        getNamespacedVariableName(GLOBAL_NAMESPACE, TRIGGERING_VERSION_VARIABLE),
        entity.getVersion());
    variables.put(
        getNamespacedVariableName(GLOBAL_NAMESPACE, TRIGGERING_EVENT_TYPE_VARIABLE),
        EventType.ENTITY_UPDATED.value());
    return variables;
  }

  public static Map<String, Object> defaultHandler(ChangeEvent event) {
    // NOTE: We are only consuming ENTITY related events.
    EventType eventType = event.getEventType();
    String entityType = event.getEntityType();

    Map<String, Object> variables = new HashMap<>();

    if (validEventTypes.contains(eventType)
        && validEntityTypes.contains(entityType)
        && !changesNoTriggerField(event)) {
      EntityReference entityReference;
      try {
        entityReference =
            Entity.getEntityReferenceById(entityType, event.getEntityId(), Include.ALL);
      } catch (EntityNotFoundException e) {
        // Entity was deleted between event creation and processing - skip workflow trigger
        LOG.debug(
            "Skipping workflow trigger for event {} on {} - entity {} no longer exists",
            eventType,
            entityType,
            event.getEntityFullyQualifiedName());
        return variables;
      }

      MessageParser.EntityLink entityLink =
          new MessageParser.EntityLink(entityType, entityReference.getFullyQualifiedName());

      variables.put(
          getNamespacedVariableName(GLOBAL_NAMESPACE, RELATED_ENTITY_VARIABLE),
          entityLink.getLinkString());

      // Record the immutable entity id alongside the FQN link so workflow nodes can resolve the
      // entity by id (move/rename-proof) instead of the mutable FQN.
      variables.put(
          getNamespacedVariableName(GLOBAL_NAMESPACE, RELATED_ENTITY_ID_VARIABLE),
          entityReference.getId().toString());

      // Set the updatedBy variable from the change event userName
      if (event.getUserName() != null) {
        variables.put(
            getNamespacedVariableName(GLOBAL_NAMESPACE, UPDATED_BY_VARIABLE), event.getUserName());
      }

      AIAssetApprovalWorkflow.recordEventStatus(event, variables);
      if (event.getCurrentVersion() != null) {
        variables.put(
            getNamespacedVariableName(GLOBAL_NAMESPACE, TRIGGERING_VERSION_VARIABLE),
            event.getCurrentVersion());
      }

      variables.put(
          getNamespacedVariableName(GLOBAL_NAMESPACE, TRIGGERING_EVENT_TYPE_VARIABLE),
          eventType.value());
    }
    return variables;
  }

  /**
   * An update whose own change names only fields no workflow triggers on, such as a follow or a
   * vote, gives a workflow nothing to judge. Its run would read the entity's stored change, which is
   * an earlier edit's, and judge that edit again.
   */
  static boolean changesNoTriggerField(ChangeEvent event) {
    ChangeDescription change = event.getChangeDescription();
    List<FieldChange> fields = new ArrayList<>();
    if (change != null) {
      fields.addAll(listOrEmpty(change.getFieldsAdded()));
      fields.addAll(listOrEmpty(change.getFieldsUpdated()));
      fields.addAll(listOrEmpty(change.getFieldsDeleted()));
    }
    return EventType.ENTITY_UPDATED.equals(event.getEventType())
        && !fields.isEmpty()
        && fields.stream()
            .noneMatch(
                field ->
                    WorkflowTriggerFilters.isTriggerField(event.getEntityType(), field.getName()));
  }

  private static Map<String, Object> handleTagRecognizerFeedback(ChangeEvent event) {
    Map<String, Object> variables = new HashMap<>();

    if (!Entity.RECOGNIZER_FEEDBACK.equals(event.getEntityType())) return variables;

    RecognizerFeedbackRepository feedbackRepository =
        new RecognizerFeedbackRepository(Entity.getCollectionDAO());

    RecognizerFeedback feedback = feedbackRepository.get(event.getEntityId());

    EntityReference entityReference =
        Entity.getEntityReferenceByName(Entity.TAG, feedback.getTagFQN(), Include.ALL);
    MessageParser.EntityLink entityLink =
        new MessageParser.EntityLink(Entity.TAG, entityReference.getFullyQualifiedName());

    variables.put(
        getNamespacedVariableName(GLOBAL_NAMESPACE, RELATED_ENTITY_VARIABLE),
        entityLink.getLinkString());

    variables.put(
        getNamespacedVariableName(GLOBAL_NAMESPACE, TRIGGERING_OBJECT_ID_VARIABLE),
        feedback.getId().toString());

    variables.put(
        getNamespacedVariableName(GLOBAL_NAMESPACE, RECOGNIZER_FEEDBACK),
        JsonUtils.pojoToJson(feedback));

    // Set the updatedBy variable from the change event userName
    if (event.getUserName() != null) {
      variables.put(
          getNamespacedVariableName(GLOBAL_NAMESPACE, UPDATED_BY_VARIABLE), event.getUserName());
    }
    return variables;
  }

  @Override
  public void sendTestMessage() {}

  @Override
  public SubscriptionDestination getSubscriptionDestination() {
    return subscriptionDestination;
  }

  @Override
  public EventSubscription getEventSubscriptionForDestination() {
    return eventSubscription;
  }

  @Override
  public void close() {
    LOG.debug("Closing WorkflowEventConsumer");
  }

  @Override
  public boolean getEnabled() {
    return subscriptionDestination.getEnabled();
  }

  @Override
  public boolean requiresRecipients() {
    return false;
  }
}
