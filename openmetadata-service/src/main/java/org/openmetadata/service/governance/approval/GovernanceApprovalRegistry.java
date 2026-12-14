/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.openmetadata.service.governance.approval;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.ws.rs.ServiceUnavailableException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.workflows.WorkflowTriggeringBots;
import org.openmetadata.service.governance.workflows.elements.triggers.EventBasedEntityTrigger;
import org.openmetadata.service.governance.workflows.elements.triggers.WorkflowTriggerFilters;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.ListFilter;
import org.openmetadata.service.util.EntityUtil.Fields;
import org.openmetadata.service.util.PostCommitActionQueue;

/**
 * Resolves the field-gating rules for an entity type from deployed governance workflows. A workflow
 * contributes a rule only when it uses an {@code eventBasedEntity} trigger in Enforce approval mode
 * and targets the entity type. Each rule mirrors the trigger's own field selection: the
 * {@code include} fields (opt-in), the {@code exclude} fields (used when {@code include} is empty),
 * and the workflow's entity {@code filter}.
 *
 * <p>Rules are held in one snapshot. A workflow change made on this server replaces it once the
 * change commits; each server also re-validates it against the workflow-definition epoch (row count and latest update)
 * at most every few seconds, so a workflow created or changed on another server gates here within
 * that interval. Resolution failures refuse the write rather than letting it publish ungated.
 */
@Slf4j
public final class GovernanceApprovalRegistry {
  private static final String EVENT_BASED_ENTITY = "eventBasedEntity";
  private static final String APPROVAL_MODE = "approvalMode";
  private static final String ENFORCE_MODE = "Enforce";
  private static final String TRIGGERING_BOTS = "triggeringBots";

  // Each server re-reads the stored workflow definitions at most this often, so an ordinary write
  // does not query them. A workflow change made on this server applies once it commits
  // (invalidate()).
  private static final long RECHECK_MILLIS = 5_000L;

  private record Snapshot(
      String epoch,
      long checkedAt,
      Map<String, List<GatingRule>> rulesByEntityType,
      List<String> enforcedEntityTypes,
      TriggeringBotUsers triggeringBotUsers,
      List<WorkflowDefinition> definitions,
      Set<String> inheritedChangeEntityTypes) {}

  /**
   * The users of the bots that workflows starting from change events list in {@code triggeringBots},
   * by workflow FQN and by target entity type. An Enforce-mode workflow's bots are on its rules.
   */
  private record TriggeringBotUsers(
      Map<String, Set<String>> byWorkflow, Map<String, Set<String>> byEntityType) {}

  private static final TriggeringBotUsers NO_TRIGGERING_BOTS =
      new TriggeringBotUsers(Map.of(), Map.of());

  /**
   * Holds the current snapshot. Every invalidation installs a new holder, and a rebuild stores its
   * snapshot only if the holder it started from is still in place (compared by identity), so rules
   * read before a workflow change can never be stored after that change dropped them.
   */
  private static final class Cache {
    private final Snapshot snapshot;

    private Cache(Snapshot snapshot) {
      this.snapshot = snapshot;
    }
  }

  private static final AtomicReference<Cache> CACHE = new AtomicReference<>(new Cache(null));

  private GovernanceApprovalRegistry() {}

  /**
   * A workflow's field-gating rule for one entity type, mirroring the {@code eventBasedEntity}
   * trigger's own field logic (see {@link WorkflowTriggerFilters}). {@code filterLogic} is the
   * entity-specific JsonLogic resolved for this entity type; when it matches, the entity is excluded.
   */
  public record GatingRule(
      UUID workflowDefinitionId,
      String workflowName,
      List<String> includedFields,
      List<String> excludedFields,
      String filterLogic,
      Set<String> triggeringBotUsers) {}

  /** Hook workflows gating this entity type, ordered by workflow name. */
  public static List<GatingRule> gatingRules(String entityType) {
    // Before the server wires its DAOs (and in DAO-less unit tests) no workflow can exist yet; a
    // failure to resolve rules once running still refuses the write below.
    if (Entity.getCollectionDAO() == null) {
      return List.of();
    }
    try {
      return currentSnapshot().rulesByEntityType().getOrDefault(entityType, List.of());
    } catch (RuntimeException e) {
      LOG.error("[ApprovalGate] Could not resolve approval rules for {}", entityType, e);
      throw new ServiceUnavailableException(
          "Approval rules are unavailable; the change was not saved. Retry shortly.");
    }
  }

  /**
   * Entity types an Enforce-mode workflow targets, sorted. A suspended workflow counts: it holds no
   * new edit, but the requests it already holds stay open until it resumes. A workflow's entity
   * filter can still leave a given asset of the type ungated.
   */
  public static List<String> enforcedEntityTypes() {
    if (Entity.getCollectionDAO() == null) {
      return List.of();
    }
    return currentSnapshot().enforcedEntityTypes();
  }

  /**
   * Whether the most recently resolved rules gate {@code entityType}, without querying workflow
   * definitions. Used on hot write paths; admission and review always resolve rules afresh.
   */
  /**
   * False only when the cached rules show no workflow gates the entity type. Without a snapshot,
   * for example right after a workflow changed, it cannot tell, so it answers true.
   */
  public static boolean mayHaveRules(String entityType) {
    Snapshot snapshot = CACHE.get().snapshot;
    return snapshot == null || snapshot.rulesByEntityType().containsKey(entityType);
  }

  /** Whether a workflow on {@code entityType} that starts from change events lists the bot. */
  public static boolean isTriggeringBotOf(String entityType, String botUser) {
    return triggeringBotUsers().byEntityType().getOrDefault(entityType, Set.of()).contains(botUser);
  }

  /** Whether the workflow named by {@code workflowFqn}, which starts from change events, lists the bot. */
  public static boolean isTriggeringBotOfWorkflow(String workflowFqn, String botUser) {
    return triggeringBotUsers().byWorkflow().getOrDefault(workflowFqn, Set.of()).contains(botUser);
  }

  // When the workflows cannot be read, a bot's change starts none, as before workflows listed bots.
  private static TriggeringBotUsers triggeringBotUsers() {
    TriggeringBotUsers bots = NO_TRIGGERING_BOTS;
    if (Entity.getCollectionDAO() != null) {
      try {
        bots = currentSnapshot().triggeringBotUsers();
      } catch (RuntimeException e) {
        LOG.error("[ApprovalGate] Could not resolve the bots that trigger workflows", e);
      }
    }
    return bots;
  }

  /** The stored workflow definitions of a snapshot, and the epoch they were read at. */
  public record Definitions(String epoch, List<WorkflowDefinition> workflows) {}

  /** The workflow definitions of the current snapshot, re-validated against the epoch as rules are. */
  public static Definitions definitions() {
    Snapshot snapshot = currentSnapshot();
    return new Definitions(snapshot.epoch(), snapshot.definitions());
  }

  /**
   * The workflow definitions at the database's epoch now: a snapshot older than that is rebuilt at
   * once, without waiting for the periodic recheck, so a change made on another server applies to
   * the next read.
   */
  public static Definitions definitionsNow() {
    String epoch = currentEpoch();
    Cache cache = CACHE.get();
    Snapshot snapshot = cache.snapshot;
    if (snapshot == null || !snapshot.epoch().equals(epoch)) {
      snapshot = compute(epoch, System.currentTimeMillis());
      CACHE.compareAndSet(cache, new Cache(snapshot));
    }
    return new Definitions(snapshot.epoch(), snapshot.definitions());
  }

  /**
   * The workflow-definition and bot epoch, read from the database now. Every server reads the same,
   * so a change made on any of them shows here at once.
   */
  public static String epoch() {
    return currentEpoch();
  }

  /**
   * Entity types some active workflow starts on when a field they inherit changes on a parent. When
   * the workflows cannot be read, none: an inherited change then starts nothing.
   */
  public static Set<String> inheritedChangeEntityTypes() {
    Set<String> entityTypes = Set.of();
    if (Entity.getCollectionDAO() != null) {
      try {
        entityTypes = currentSnapshot().inheritedChangeEntityTypes();
      } catch (RuntimeException e) {
        LOG.error(
            "[ApprovalGate] Could not resolve the workflows that start on inherited changes", e);
      }
    }
    return entityTypes;
  }

  /**
   * Whether the workflow also starts for an entity when a field it inherits changes on a parent: an
   * active workflow that starts from change events and listens to updates, judged as its deployed
   * trigger judges it.
   */
  public static boolean startsOnInheritedChanges(WorkflowDefinition definition) {
    return startsFromChangeEvents(definition)
        && EventBasedEntityTrigger.startsOnInheritedChanges(
            eventsOf(definition), holdsChanges(definition));
  }

  private static List<String> eventsOf(WorkflowDefinition definition) {
    final List<String> events = new ArrayList<>();
    JsonUtils.valueToTree(definition.getTrigger())
        .path("config")
        .path("events")
        .forEach(event -> events.add(event.asText()));
    return events;
  }

  // A restore runs the workflow hooks inside its transaction, so the cache is cleared only once
  // the change commits; a rebuild that starts afterwards reads it. Outside a transaction it clears
  // at once.
  public static void invalidate() {
    PostCommitActionQueue.runOrDefer(() -> CACHE.set(new Cache(null)));
  }

  /**
   * Whether the workflow holds edits for approval: an {@code eventBasedEntity} trigger in Enforce
   * approval mode. Any other workflow runs after the edit is published - auto-tag, notify, run
   * pipelines - and never gates it.
   */
  public static boolean holdsChanges(WorkflowDefinition definition) {
    JsonNode trigger = JsonUtils.valueToTree(definition.getTrigger());
    return trigger != null
        && EVENT_BASED_ENTITY.equals(trigger.path("type").asText(null))
        && ENFORCE_MODE.equals(trigger.path("config").path(APPROVAL_MODE).asText(null));
  }

  public static List<String> targetEntityTypes(JsonNode config) {
    List<String> types = new ArrayList<>(stringList(config.path("entityTypes")));
    String single = config.path("entityType").asText(null);
    if (single != null && !types.contains(single)) {
      types.add(single);
    }
    return types;
  }

  // A rebuild that an invalidation overtook still answers its own request, which ran alongside the
  // change, but is not stored: the next request rebuilds from the changed definitions.
  private static Snapshot currentSnapshot() {
    Cache cache = CACHE.get();
    Snapshot snapshot = cache.snapshot;
    long now = System.currentTimeMillis();
    if (snapshot == null || now - snapshot.checkedAt() >= RECHECK_MILLIS) {
      String epoch = currentEpoch();
      snapshot =
          snapshot != null && snapshot.epoch().equals(epoch)
              ? new Snapshot(
                  epoch,
                  now,
                  snapshot.rulesByEntityType(),
                  snapshot.enforcedEntityTypes(),
                  snapshot.triggeringBotUsers(),
                  snapshot.definitions(),
                  snapshot.inheritedChangeEntityTypes())
              : compute(epoch, now);
      CACHE.compareAndSet(cache, new Cache(snapshot));
    }
    return snapshot;
  }

  // The listed bots are resolved to the users they write as, so the snapshot is current only while
  // both the workflow definitions and the bots are unchanged.
  static String currentEpoch() {
    var dao = Entity.getCollectionDAO().changeRequestDAO();
    return "%s|%s".formatted(dao.workflowDefinitionEpoch(), dao.botEpoch());
  }

  private static Snapshot compute(String epoch, long now) {
    List<WorkflowDefinition> definitions = listWorkflowDefinitions();
    return new Snapshot(
        epoch,
        now,
        rulesOf(definitions),
        enforcedEntityTypesOf(definitions),
        triggeringBotUsersOf(definitions),
        List.copyOf(definitions),
        inheritedChangeEntityTypesOf(definitions));
  }

  // Entity types an active workflow that starts from change events also starts on when a field
  // they inherit changes on a parent.
  private static Set<String> inheritedChangeEntityTypesOf(List<WorkflowDefinition> definitions) {
    return definitions.stream()
        .filter(GovernanceApprovalRegistry::startsOnInheritedChanges)
        .flatMap(
            definition ->
                targetEntityTypes(JsonUtils.valueToTree(definition.getTrigger()).path("config"))
                    .stream())
        .collect(Collectors.toUnmodifiableSet());
  }

  private static TriggeringBotUsers triggeringBotUsersOf(List<WorkflowDefinition> definitions) {
    Map<String, Set<String>> byWorkflow = new HashMap<>();
    Map<String, Set<String>> byEntityType = new HashMap<>();
    definitions.stream()
        .filter(GovernanceApprovalRegistry::startsFromChangeEvents)
        .forEach(definition -> addTriggeringBotUsers(definition, byWorkflow, byEntityType));
    Map<String, Set<String>> frozenByEntityType = new HashMap<>();
    byEntityType.forEach(
        (entityType, users) -> frozenByEntityType.put(entityType, Set.copyOf(users)));
    return new TriggeringBotUsers(Map.copyOf(byWorkflow), Map.copyOf(frozenByEntityType));
  }

  private static void addTriggeringBotUsers(
      WorkflowDefinition definition,
      Map<String, Set<String>> byWorkflow,
      Map<String, Set<String>> byEntityType) {
    JsonNode config = JsonUtils.valueToTree(definition.getTrigger()).path("config");
    Set<String> botUsers = triggeringBotUsersOf(config);
    if (!botUsers.isEmpty()) {
      byWorkflow.put(definition.getFullyQualifiedName(), botUsers);
      targetEntityTypes(config)
          .forEach(
              entityType ->
                  byEntityType
                      .computeIfAbsent(entityType, ignored -> new HashSet<>())
                      .addAll(botUsers));
    }
  }

  private static Set<String> triggeringBotUsersOf(JsonNode config) {
    return WorkflowTriggeringBots.botUserNames(stringList(config.path(TRIGGERING_BOTS)));
  }

  // An active eventBasedEntity workflow that holds no edit starts from persisted change events.
  private static boolean startsFromChangeEvents(WorkflowDefinition definition) {
    JsonNode trigger = JsonUtils.valueToTree(definition.getTrigger());
    return !Boolean.TRUE.equals(definition.getSuspended())
        && trigger != null
        && EVENT_BASED_ENTITY.equals(trigger.path("type").asText(null))
        && !holdsChanges(definition);
  }

  private static Map<String, List<GatingRule>> rulesOf(List<WorkflowDefinition> definitions) {
    Map<String, List<GatingRule>> rules = new HashMap<>();
    definitions.stream()
        .sorted(Comparator.comparing(WorkflowDefinition::getName))
        .forEach(definition -> addRules(definition, rules));
    Map<String, List<GatingRule>> frozen = new HashMap<>();
    rules.forEach((entityType, list) -> frozen.put(entityType, List.copyOf(list)));
    return Map.copyOf(frozen);
  }

  private static List<String> enforcedEntityTypesOf(List<WorkflowDefinition> definitions) {
    return definitions.stream()
        .filter(GovernanceApprovalRegistry::holdsChanges)
        .flatMap(
            definition ->
                targetEntityTypes(JsonUtils.valueToTree(definition.getTrigger()).path("config"))
                    .stream())
        .distinct()
        .sorted()
        .toList();
  }

  @SuppressWarnings("unchecked")
  private static List<WorkflowDefinition> listWorkflowDefinitions() {
    EntityRepository<WorkflowDefinition> repository =
        (EntityRepository<WorkflowDefinition>)
            Entity.getEntityRepository(Entity.WORKFLOW_DEFINITION);
    return repository.listAll(Fields.EMPTY_FIELDS, new ListFilter(Include.NON_DELETED));
  }

  static void addRules(WorkflowDefinition definition, Map<String, List<GatingRule>> rules) {
    JsonNode config = JsonUtils.valueToTree(definition.getTrigger()).path("config");
    // A suspended workflow reviews nothing, so it holds nothing back.
    boolean active = !Boolean.TRUE.equals(definition.getSuspended());
    if (active && holdsChanges(definition)) {
      for (String entityType : targetEntityTypes(config)) {
        rules
            .computeIfAbsent(entityType, ignored -> new ArrayList<>())
            .add(
                new GatingRule(
                    definition.getId(),
                    definition.getName(),
                    stringList(config.path("include")),
                    stringList(config.path("exclude")),
                    resolveFilter(config, entityType),
                    triggeringBotUsersOf(config)));
      }
    }
  }

  private static List<String> stringList(JsonNode array) {
    List<String> values = new ArrayList<>();
    for (JsonNode field : array) {
      values.add(field.asText());
    }
    return values;
  }

  // Resolve the entity-specific JsonLogic through the same extractor the trigger uses, so the gate
  // and the trigger agree on which entities the filter excludes.
  private static String resolveFilter(JsonNode config, String entityType) {
    JsonNode filter = config.path("filter");
    Object value =
        filter.isMissingNode() || filter.isNull()
            ? null
            : JsonUtils.treeToValue(filter, Object.class);
    return WorkflowTriggerFilters.extractEntitySpecificFilter(value, entityType);
  }
}
