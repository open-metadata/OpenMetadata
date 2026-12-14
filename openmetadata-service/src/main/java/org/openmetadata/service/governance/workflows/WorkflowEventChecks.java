package org.openmetadata.service.governance.workflows;

import static org.openmetadata.service.governance.workflows.Workflow.GLOBAL_NAMESPACE;
import static org.openmetadata.service.governance.workflows.Workflow.RECOGNIZER_FEEDBACK;
import static org.openmetadata.service.governance.workflows.Workflow.RELATED_ENTITY_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.TRIGGERING_OBJECT_ID_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.UPDATED_BY_VARIABLE;
import static org.openmetadata.service.governance.workflows.WorkflowVariableHandler.getNamespacedVariableName;

import java.util.HashMap;
import java.util.Map;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.RecognizerFeedback;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.RecognizerFeedbackRepository;
import org.openmetadata.service.resources.feeds.MessageParser;

/**
 * Who made a change, as governance workflows and approvals see it: workflow automation, a bot, or a
 * person; and the variables a recognizer feedback event starts its workflows with.
 */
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
