package org.openmetadata.service.governance.workflows;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import java.util.Optional;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.schema.governance.workflows.elements.triggers.Config;
import org.openmetadata.schema.governance.workflows.elements.triggers.Event;
import org.openmetadata.schema.governance.workflows.elements.triggers.EventBasedEntityTriggerDefinition;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.approval.GovernanceApprovalRegistry;
import org.openmetadata.service.governance.workflows.elements.triggers.WorkflowTriggerFilters;
import org.openmetadata.service.tasks.AssigneeSourceChange;

/**
 * Whether a change to an entity starts the workflow that holds an open task about that same entity
 * again, read the way its trigger reads the change. A run that starts again opens its own task and
 * supersedes the open one, so that task needs no refresh of its own.
 */
public final class WorkflowRerun {
  private WorkflowRerun() {}

  public static boolean rerunsFor(final Task task, final AssigneeSourceChange change) {
    return change.entityFqn().equals(task.getAbout().getFullyQualifiedName())
        && change.startsWorkflows()
        && Optional.ofNullable(task.getWorkflowDefinitionId())
            .map(
                id ->
                    Entity.<WorkflowDefinition>getEntity(
                        Entity.WORKFLOW_DEFINITION, id, "", Include.NON_DELETED))
            .filter(workflow -> startsOn(workflow, task, change))
            .isPresent();
  }

  private static boolean startsOn(
      final WorkflowDefinition workflow, final Task task, final AssigneeSourceChange change) {
    final String entityType = task.getAbout().getType();
    // Only an eventBasedEntity trigger starts from a change event; its config is typed there.
    return workflow.getTrigger() instanceof EventBasedEntityTriggerDefinition trigger
        && trigger.getConfig() != null
        && !Boolean.TRUE.equals(workflow.getSuspended())
        && !GovernanceApprovalRegistry.holdsChanges(workflow)
        && trigger.getConfig().getEvents().contains(Event.UPDATED)
        && changeTriggers(trigger.getConfig(), entityType, change)
        && startsForAuthor(workflow, change)
        && EntityStatusWorkflows.appliesTo(workflow, entityType, entityOf(task));
  }

  private static boolean changeTriggers(
      final Config config, final String entityType, final AssigneeSourceChange change) {
    return change.changedFields().stream()
        .anyMatch(
            field ->
                WorkflowTriggerFilters.fieldTriggers(
                    entityType,
                    field,
                    listOrEmpty(config.getInclude()),
                    listOrEmpty(config.getExclude())));
  }

  // A bot's change starts only the workflows that list that bot; a person's starts them all.
  private static boolean startsForAuthor(
      final WorkflowDefinition workflow, final AssigneeSourceChange change) {
    return change.triggeringBot() == null
        || GovernanceApprovalRegistry.isTriggeringBotOfWorkflow(
            workflow.getFullyQualifiedName(), change.triggeringBot());
  }

  private static EntityInterface<?> entityOf(final Task task) {
    return Entity.getEntity(task.getAbout(), "*", Include.NON_DELETED);
  }
}
