package org.openmetadata.service.governance.workflows;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.schema.governance.workflows.elements.triggers.Config;
import org.openmetadata.schema.governance.workflows.elements.triggers.Event;
import org.openmetadata.schema.governance.workflows.elements.triggers.EventBasedEntityTriggerDefinition;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.approval.GovernanceApprovalRegistry;
import org.openmetadata.service.governance.workflows.elements.triggers.WorkflowTriggerFilters;
import org.openmetadata.service.governance.workflows.inheritance.InheritedChange;
import org.openmetadata.service.governance.workflows.inheritance.InheritedFields;
import org.openmetadata.service.governance.workflows.inheritance.ParentChange;

/**
 * Whether a change starts again the workflow that holds an open task, read the way its trigger
 * reads the change: the entity's own stored change for a task about the changed entity, and the
 * inherited change, as that entity sees it, for a task about an entity under it. A run that starts
 * again opens its own task and supersedes the open one, so that task needs no refresh of its own.
 */
public final class WorkflowRerun {
  private WorkflowRerun() {}

  public static boolean rerunsFor(final Task task, final ParentChange change) {
    return change.author().startsWorkflows()
        && Optional.ofNullable(task.getWorkflowDefinitionId())
            .map(
                id ->
                    Entity.<WorkflowDefinition>getEntity(
                        Entity.WORKFLOW_DEFINITION, id, "", Include.NON_DELETED))
            .filter(workflow -> startsOn(workflow, task, change))
            .isPresent();
  }

  private static boolean startsOn(
      final WorkflowDefinition workflow, final Task task, final ParentChange change) {
    final String entityType = task.getAbout().getType();
    final EntityInterface<?> entity = entityOf(task);
    // Only an eventBasedEntity trigger starts from a change event; its config is typed there.
    return workflow.getTrigger() instanceof EventBasedEntityTriggerDefinition trigger
        && trigger.getConfig() != null
        && (change.entityFqn().equals(task.getAbout().getFullyQualifiedName())
            ? startsOnOwnChange(workflow, trigger.getConfig(), entity, change)
            : startsOnInheritedChange(workflow, trigger.getConfig(), entity, change))
        && startsForAuthor(workflow, change)
        && EntityStatusWorkflows.appliesTo(workflow, entityType, entity);
  }

  private static boolean startsOnOwnChange(
      final WorkflowDefinition workflow,
      final Config config,
      final EntityInterface<?> entity,
      final ParentChange change) {
    return !Boolean.TRUE.equals(workflow.getSuspended())
        && !GovernanceApprovalRegistry.holdsChanges(workflow)
        && config.getEvents().contains(Event.UPDATED)
        && changeTriggers(config, typeOf(entity), TriggeringChange.of(entity, change.version()));
  }

  // The inherited change a parent's edit starts this entity's runs with, judged as its trigger
  // will.
  private static boolean startsOnInheritedChange(
      final WorkflowDefinition workflow,
      final Config config,
      final EntityInterface<?> entity,
      final ParentChange change) {
    final List<String> fields =
        InheritedFields.reachableFrom(change.entityType(), change.inheritedFields())
            .getOrDefault(typeOf(entity), Set.of())
            .stream()
            .sorted()
            .toList();
    return GovernanceApprovalRegistry.startsOnInheritedChanges(workflow)
        && !fields.isEmpty()
        && !InheritedChange.leavesDecided(workflow, entity)
        && changeTriggers(
            config,
            typeOf(entity),
            new InheritedChange(change.entityType(), change.entityId(), fields).changeFor(entity));
  }

  private static String typeOf(final EntityInterface<?> entity) {
    return entity.getEntityReference().getType();
  }

  /**
   * Whether the trigger's field check passes, judged on the stored change at the event's version (a
   * user's edits within one session merged), as {@code FilterEntityImpl} judges it: an update with
   * no stored change starts nothing, one whose change names no field passes, and otherwise a changed
   * field must pass include/exclude.
   */
  private static boolean changeTriggers(
      final Config config, final String entityType, final ChangeDescription stored) {
    final List<String> fields =
        stored == null
            ? List.of()
            : Stream.of(
                    stored.getFieldsAdded(), stored.getFieldsUpdated(), stored.getFieldsDeleted())
                .flatMap(changes -> listOrEmpty(changes).stream())
                .map(FieldChange::getName)
                .toList();
    return stored != null
        && (fields.isEmpty()
            || fields.stream()
                .anyMatch(
                    field ->
                        WorkflowTriggerFilters.fieldTriggers(
                            entityType,
                            field,
                            listOrEmpty(config.getInclude()),
                            listOrEmpty(config.getExclude()))));
  }

  // A bot's change starts only the workflows that list that bot; a person's starts them all.
  private static boolean startsForAuthor(
      final WorkflowDefinition workflow, final ParentChange change) {
    final String bot = change.author().triggeringBot();
    return bot == null
        || GovernanceApprovalRegistry.isTriggeringBotOfWorkflow(
            workflow.getFullyQualifiedName(), bot);
  }

  private static EntityInterface<?> entityOf(final Task task) {
    return Entity.getEntity(task.getAbout(), "*", Include.NON_DELETED);
  }
}
