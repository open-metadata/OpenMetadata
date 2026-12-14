package org.openmetadata.service.governance.workflows.trigger;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.ProviderType;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.workflows.WorkflowEventChecks;
import org.openmetadata.service.governance.workflows.elements.triggers.WorkflowTriggerFilters;

/**
 * An immutable snapshot of the event-based workflows that can start from change events: for each
 * start signal (entity type and event type), the workflows listening, with their filters. It
 * answers {@link #candidates} from the event alone, with no read, applying today's rules on who
 * made the change and which changes start nothing; each candidate's filter then decides on one read
 * of the entity.
 */
public final class TriggerIndex {
  private static final Set<String> STARTING_EVENTS =
      Set.of(EventType.ENTITY_CREATED.value(), EventType.ENTITY_UPDATED.value());

  private final String epoch;
  private final Map<String, List<TriggerCandidate>> bySignal;
  private final Set<String> botUsers;
  private final Map<String, Set<String>> triggeringBotsByType;
  private final Set<String> entityTypes;
  private final Set<String> reviewedTypes;

  /** Who made a change, as far as deciding which workflows it reaches. */
  public enum Author {
    PERSON,
    AUTOMATION_PROPOSAL,
    TRIGGERING_BOT,
    OTHER_BOT
  }

  TriggerIndex(
      String epoch,
      Map<String, List<TriggerCandidate>> bySignal,
      Set<String> botUsers,
      Map<String, Set<String>> triggeringBotsByType,
      Set<String> entityTypes,
      Set<String> reviewedTypes) {
    this.epoch = epoch;
    this.bySignal = Map.copyOf(bySignal);
    this.botUsers = Set.copyOf(botUsers);
    this.triggeringBotsByType = Map.copyOf(triggeringBotsByType);
    this.entityTypes = Set.copyOf(entityTypes);
    this.reviewedTypes = Set.copyOf(reviewedTypes);
  }

  /** The workflow-definition epoch the snapshot was built at. */
  public String epoch() {
    return epoch;
  }

  /** The entity types whose events can start a workflow. */
  public Set<String> entityTypes() {
    return entityTypes;
  }

  /**
   * The entity types some entity workflow's tasks can be about, including workflows that hold edits
   * for review or are suspended: a change to their owners or reviewers, or a parent's, moves those
   * tasks.
   */
  public Set<String> reviewedTypes() {
    return reviewedTypes;
  }

  /** The workflows the event could start, before their filters; empty for most events. */
  public List<TriggerCandidate> candidates(TriggerEvent event) {
    return startsAnything(event) ? bySignal.getOrDefault(signalOf(event), List.of()) : List.of();
  }

  /** The bot that made the change, when a workflow on its entity type lists it. */
  public Optional<String> changedByBot(TriggerEvent event) {
    return authorOf(event) == Author.TRIGGERING_BOT
        ? Optional.of(event.userName())
        : Optional.empty();
  }

  public Author authorOf(TriggerEvent event) {
    Author author = Author.PERSON;
    boolean automation =
        WorkflowEventChecks.isWorkflowAutomation(event.userName(), event.impersonatedBy());
    if (automation || botUsers.contains(event.userName())) {
      author = botAuthorOf(event, automation);
    }
    return author;
  }

  /** The start signal of the event: {@code <entityType>-<eventType>}, as the trigger subscribes. */
  public static String signalOf(TriggerEvent event) {
    return event.entityType() + "-" + event.eventType();
  }

  private Author botAuthorOf(TriggerEvent event, boolean automation) {
    Author author = Author.OTHER_BOT;
    if (!automation && isAutomationProposal(event)) {
      author = Author.AUTOMATION_PROPOSAL;
    } else if (!automation
        && triggeringBotsByType
            .getOrDefault(event.entityType(), Set.of())
            .contains(event.userName())) {
      author = Author.TRIGGERING_BOT;
    }
    return author;
  }

  private static boolean isAutomationProposal(TriggerEvent event) {
    return EventType.ENTITY_CREATED.value().equals(event.eventType())
        && ProviderType.AUTOMATION.value().equals(event.provider());
  }

  private boolean startsAnything(TriggerEvent event) {
    return STARTING_EVENTS.contains(event.eventType())
        && authorOf(event) != Author.OTHER_BOT
        && hasHandler(event);
  }

  // A recognizer feedback starts its workflows through its tag; any other type needs a change that
  // names a trigger field, or no field at all.
  private static boolean hasHandler(TriggerEvent event) {
    return Entity.RECOGNIZER_FEEDBACK.equals(event.entityType())
        || (TriggerableEntityTypes.contains(event.entityType()) && !changesNoTriggerField(event));
  }

  private static boolean changesNoTriggerField(TriggerEvent event) {
    return EventType.ENTITY_UPDATED.value().equals(event.eventType())
        && !event.changedFields().isEmpty()
        && event.changedFields().stream()
            .noneMatch(field -> WorkflowTriggerFilters.isTriggerField(event.entityType(), field));
  }
}
