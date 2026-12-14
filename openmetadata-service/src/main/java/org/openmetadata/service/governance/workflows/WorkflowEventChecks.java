package org.openmetadata.service.governance.workflows;

import static org.openmetadata.service.governance.workflows.Workflow.GLOBAL_NAMESPACE;
import static org.openmetadata.service.governance.workflows.Workflow.RECOGNIZER_FEEDBACK;
import static org.openmetadata.service.governance.workflows.Workflow.RELATED_ENTITY_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.TRIGGERING_OBJECT_ID_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.UPDATED_BY_VARIABLE;
import static org.openmetadata.service.governance.workflows.WorkflowVariableHandler.getNamespacedVariableName;

import java.util.HashMap;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.RecognizerFeedback;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.workflows.inheritance.InheritedChangeFanOut;
import org.openmetadata.service.governance.workflows.inheritance.ParentChange;
import org.openmetadata.service.jdbi3.RecognizerFeedbackRepository;
import org.openmetadata.service.resources.feeds.MessageParser;
import org.openmetadata.service.tasks.DerivedAssigneeRefreshJob;

/**
 * Who made a change, as governance workflows and approvals see it: workflow automation, a bot, or a
 * person; the variables a recognizer feedback event starts its workflows with; and what a change
 * starts for the entities under the changed one.
 */
@Slf4j
public final class WorkflowEventChecks {
  public static final String GOVERNANCE_BOT = "governance-bot";

  private WorkflowEventChecks() {}

  /** A write made by a workflow itself: governance-bot, or a user impersonated by it. */
  public static boolean isWorkflowAutomation(String userName, String impersonatedBy) {
    return GOVERNANCE_BOT.equals(userName) || GOVERNANCE_BOT.equals(impersonatedBy);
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
   * A change the entities under this one see - owners, reviewers, inherited fields or a move - by
   * anyone, a bot included: open tasks whose assignees were derived from it are derived again, and
   * the workflows that start on inherited changes are started for the entities that inherit it. A
   * failure is logged and never holds back the workflows this event starts.
   * ADR:2026-12-09-derived-task-assignees-follow-the-entity
   */
  public static void handleParentChange(ChangeEvent event) {
    try {
      // The author is looked up only for a change the entities under it see: most events have none.
      ParentChange.of(event, ParentChange.Author.PERSON)
          .map(change -> withAuthor(change, event))
          .ifPresent(
              change -> {
                refreshDerivedAssignees(change);
                startInheritedChangeWorkflows(change);
              });
    } catch (RuntimeException e) {
      // Isolation boundary: reading what the children see must not fail the event, which would
      // hold back every workflow start behind it.
      LOG.error(
          "Could not read the change {} {} makes for the entities under it",
          event.getEntityType(),
          event.getEntityFullyQualifiedName(),
          e);
    }
  }

  private static ParentChange withAuthor(ParentChange change, ChangeEvent event) {
    return new ParentChange(
        change.entityType(),
        change.entityId(),
        change.entityFqn(),
        change.version(),
        change.fields(),
        change.updatedBy(),
        parentChangeAuthor(event, isBotChange(event.getUserName(), event.getImpersonatedBy())));
  }

  /**
   * Who made a change for the entities under the changed one. Whether a bot starts workflows there
   * depends on the types below, not the changed entity's: a bot no workflow on the changed type
   * lists may still be listed by a workflow on a type that inherits from it, and each type's
   * workflows check their own list. Workflow automation starts none.
   */
  static ParentChange.Author parentChangeAuthor(ChangeEvent event, boolean bot) {
    boolean automation = isWorkflowAutomation(event.getUserName(), event.getImpersonatedBy());
    return new ParentChange.Author(
        !(bot && automation), bot && !automation ? event.getUserName() : null);
  }

  // Each listener is isolated from the other and from the event: a failed refresh still starts the
  // children's workflows, and neither fails the event. Both run as background jobs, so a parent
  // with many open tasks under it never holds up the workflows of later events.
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

  private static void startInheritedChangeWorkflows(ParentChange change) {
    try {
      InheritedChangeFanOut.startFor(change);
    } catch (RuntimeException e) {
      LOG.error(
          "Could not start the workflows of the entities under {} {}",
          change.entityType(),
          change.entityFqn(),
          e);
    }
  }

  /** The variables a recognizer feedback event starts its workflows with: its tag, and itself. */
  public static Map<String, Object> handleTagRecognizerFeedback(ChangeEvent event) {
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
}
