package org.openmetadata.service.governance.workflows.trigger;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Stream;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.schema.governance.workflows.elements.triggers.Config;
import org.openmetadata.schema.governance.workflows.elements.triggers.EventBasedEntityTriggerDefinition;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.approval.GovernanceApprovalRegistry;
import org.openmetadata.service.governance.workflows.SinkEntityTypeRule;
import org.openmetadata.service.governance.workflows.WorkflowTriggeringBots;
import org.openmetadata.service.governance.workflows.elements.TriggerFactory;
import org.openmetadata.service.governance.workflows.elements.triggers.EventBasedEntityTrigger;
import org.openmetadata.service.governance.workflows.elements.triggers.impl.TriggerEntityFilter;

/**
 * Builds a {@link TriggerIndex} from stored workflow definitions, with the same reading of each
 * trigger that deploys it: an active event-based workflow that does not hold edits gets one entry
 * per entity type it starts on (less the types its sinks cannot sync) and event, with its include
 * and exclude fields, its {@code triggeringBots} and its JSON logic filter for that type. The I/O
 * happens here, once per snapshot: resolving listed bots to their users.
 */
public final class TriggerIndexBuilder {
  private static final String EVENT_BASED_ENTITY = "eventBasedEntity";

  private final Function<List<String>, Set<String>> botUserNames;

  /** {@code botUserNames} resolves the bots a trigger lists to the users they write as. */
  public TriggerIndexBuilder(Function<List<String>, Set<String>> botUserNames) {
    this.botUserNames = botUserNames;
  }

  /** Resolves listed bots through the stored bot entities. */
  public static TriggerIndexBuilder fromStoredBots() {
    return new TriggerIndexBuilder(WorkflowTriggeringBots::botUserNames);
  }

  /** The index of the workflow definitions at the database's epoch now. */
  public TriggerIndex current() {
    GovernanceApprovalRegistry.Definitions definitions =
        GovernanceApprovalRegistry.definitionsNow();
    return build(definitions.epoch(), definitions.workflows(), BotUsers.all());
  }

  /** {@code botUsers} are every bot's user, so a change by any of them reads as a bot's change. */
  public TriggerIndex build(
      String epoch, List<WorkflowDefinition> definitions, Set<String> botUsers) {
    Map<String, List<TriggerCandidate>> bySignal = new HashMap<>();
    Map<String, Set<String>> botsByType = new HashMap<>();
    Set<String> entityTypes = new HashSet<>();
    definitions.stream()
        .filter(TriggerIndexBuilder::startsFromChangeEvents)
        .forEach(definition -> add(definition, bySignal, botsByType, entityTypes));
    Set<String> reviewedTypes = new HashSet<>();
    definitions.stream()
        .filter(TriggerIndexBuilder::isEntityWorkflow)
        .forEach(
            definition ->
                reviewedTypes.addAll(
                    GovernanceApprovalRegistry.targetEntityTypes(
                        JsonUtils.valueToTree(definition.getTrigger()).path("config"))));
    Map<String, List<TriggerCandidate>> frozen = new HashMap<>();
    bySignal.forEach((signal, candidates) -> frozen.put(signal, List.copyOf(candidates)));
    Map<String, Set<String>> frozenBots = new HashMap<>();
    botsByType.forEach((type, users) -> frozenBots.put(type, Set.copyOf(users)));
    return new TriggerIndex(epoch, frozen, botUsers, frozenBots, entityTypes, reviewedTypes);
  }

  // A suspended workflow starts nothing, and a workflow that holds edits starts only from change
  // requests.
  private static boolean startsFromChangeEvents(WorkflowDefinition definition) {
    return !Boolean.TRUE.equals(definition.getSuspended())
        && isEntityWorkflow(definition)
        && !GovernanceApprovalRegistry.holdsChanges(definition);
  }

  // Its open tasks follow the owners and reviewers of the entity they are about, whether it starts
  // from change events or from change requests, and while it is suspended.
  private static boolean isEntityWorkflow(WorkflowDefinition definition) {
    JsonNode trigger = JsonUtils.valueToTree(definition.getTrigger());
    return trigger != null && EVENT_BASED_ENTITY.equals(trigger.path("type").asText(null));
  }

  private void add(
      WorkflowDefinition definition,
      Map<String, List<TriggerCandidate>> bySignal,
      Map<String, Set<String>> botsByType,
      Set<String> entityTypes) {
    EventBasedEntityTriggerDefinition trigger =
        JsonUtils.convertValue(definition.getTrigger(), EventBasedEntityTriggerDefinition.class);
    Config config = trigger.getConfig();
    Set<String> bots =
        botUserNames.apply(
            config.getTriggeringBots() == null
                ? List.of()
                : List.copyOf(config.getTriggeringBots()));
    Set<String> excluded = SinkEntityTypeRule.excludedTriggerEntityTypes(definition);
    for (String entityType :
        GovernanceApprovalRegistry.targetEntityTypes(JsonUtils.valueToTree(config))) {
      if (!excluded.contains(entityType)) {
        entityTypes.add(entityType);
        botsByType.computeIfAbsent(entityType, ignored -> new HashSet<>()).addAll(bots);
        TriggerFilter filter = filterOf(config, entityType, bots);
        config.getEvents().stream()
            .map(event -> EventBasedEntityTrigger.getEntitySignalId(entityType, event.toString()))
            .forEach(
                signal ->
                    bySignal
                        .computeIfAbsent(signal, ignored -> new ArrayList<>())
                        .add(
                            new TriggerCandidate(
                                definition.getName(),
                                TriggerFactory.getTriggerWorkflowId(
                                    definition.getFullyQualifiedName()),
                                signal,
                                filter)));
      }
    }
  }

  // A recognizer feedback run passes its trigger's filter: the feedback names its tag.
  private static TriggerFilter filterOf(Config config, String entityType, Set<String> bots) {
    return Entity.RECOGNIZER_FEEDBACK.equals(entityType)
        ? new AllOf(List.of())
        : new AllOf(
            Stream.concat(
                    Stream.of(new BotTriggerFilter(bots)),
                    EntityTriggerFilters.of(
                        entityType,
                        config.getInclude(),
                        config.getExclude(),
                        filterLogicOf(config, entityType))
                        .stream())
                .toList());
  }

  // As the deployed filter task holds it: the filter serialized, then resolved for the type.
  private static String filterLogicOf(Config config, String entityType) {
    return config.getFilter() == null
        ? null
        : TriggerEntityFilter.forEntityType(JsonUtils.pojoToJson(config.getFilter()), entityType);
  }
}
