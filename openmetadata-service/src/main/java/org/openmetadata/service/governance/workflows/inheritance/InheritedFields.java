/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.openmetadata.service.governance.workflows.inheritance;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.openmetadata.service.Entity;

/**
 * Which fields an entity inherits from the entity its FQN sits under, as the repositories'
 * {@code setInheritedFields} compute them on read. Repositories apply inheritance in code rather
 * than declaring it, so it is declared here once and guarded by an integration test against real
 * reads. Only inheritance along the FQN is listed: a parent change reaches its children by FQN.
 */
public final class InheritedFields {
  private static final String RETENTION_PERIOD = "retentionPeriod";
  private static final String DISABLED = "disabled";
  private static final Set<String> SERVICE_DEFAULTS =
      Set.of(Entity.FIELD_DOMAINS, Entity.FIELD_TAGS);

  // A child takes these only while it has none of its own; reviewers and tags merge instead.
  private static final Set<String> FILLED_WHEN_EMPTY =
      Set.of(
          Entity.FIELD_OWNERS,
          Entity.FIELD_DOMAINS,
          Entity.FIELD_EXPERTS,
          Entity.FIELD_DATA_PRODUCTS);
  private static final Set<String> MERGED = Set.of(Entity.FIELD_REVIEWERS, Entity.FIELD_TAGS);

  // child entity type -> parent entity type -> fields the child inherits from that parent
  private static final Map<String, Map<String, Set<String>>> INHERITS = declare();
  private static final Set<String> INHERITABLE = collectInheritable();

  private InheritedFields() {}

  private static Map<String, Map<String, Set<String>>> declare() {
    final Map<String, Map<String, Set<String>>> inherits = new LinkedHashMap<>();
    final Set<String> ownedAndTagged =
        Set.of(Entity.FIELD_OWNERS, Entity.FIELD_DOMAINS, Entity.FIELD_TAGS);
    final Set<String> stewarded =
        Set.of(Entity.FIELD_OWNERS, Entity.FIELD_DOMAINS, Entity.FIELD_REVIEWERS);
    final Set<String> retained =
        Set.of(Entity.FIELD_OWNERS, Entity.FIELD_DOMAINS, Entity.FIELD_TAGS, RETENTION_PERIOD);
    inherits.put(Entity.DATABASE, Map.of(Entity.DATABASE_SERVICE, SERVICE_DEFAULTS));
    inherits.put(Entity.DATABASE_SCHEMA, Map.of(Entity.DATABASE, retained));
    inherits.put(Entity.TABLE, Map.of(Entity.DATABASE_SCHEMA, retained));
    inherits.put(Entity.STORED_PROCEDURE, Map.of(Entity.DATABASE_SCHEMA, ownedAndTagged));
    inherits.put(Entity.API_COLLECTION, Map.of(Entity.API_SERVICE, SERVICE_DEFAULTS));
    inherits.put(Entity.API_ENDPOINT, Map.of(Entity.API_COLLECTION, ownedAndTagged));
    inherits.put(Entity.TOPIC, Map.of(Entity.MESSAGING_SERVICE, SERVICE_DEFAULTS));
    inherits.put(Entity.DASHBOARD, Map.of(Entity.DASHBOARD_SERVICE, SERVICE_DEFAULTS));
    inherits.put(Entity.CHART, Map.of(Entity.DASHBOARD_SERVICE, SERVICE_DEFAULTS));
    inherits.put(Entity.DASHBOARD_DATA_MODEL, Map.of(Entity.DASHBOARD_SERVICE, SERVICE_DEFAULTS));
    inherits.put(Entity.PIPELINE, Map.of(Entity.PIPELINE_SERVICE, SERVICE_DEFAULTS));
    inherits.put(Entity.MLMODEL, Map.of(Entity.MLMODEL_SERVICE, SERVICE_DEFAULTS));
    inherits.put(Entity.CONTAINER, Map.of(Entity.STORAGE_SERVICE, SERVICE_DEFAULTS));
    inherits.put(Entity.SEARCH_INDEX, Map.of(Entity.SEARCH_SERVICE, SERVICE_DEFAULTS));
    inherits.put(Entity.LLM_MODEL, Map.of(Entity.LLM_SERVICE, SERVICE_DEFAULTS));
    inherits.put(Entity.MCP_SERVER, Map.of(Entity.MCP_SERVICE, SERVICE_DEFAULTS));
    inherits.put(
        Entity.GLOSSARY_TERM, Map.of(Entity.GLOSSARY, stewarded, Entity.GLOSSARY_TERM, stewarded));
    inherits.put(
        Entity.TAG,
        Map.of(
            Entity.CLASSIFICATION,
            Set.of(Entity.FIELD_OWNERS, Entity.FIELD_DOMAINS, Entity.FIELD_REVIEWERS, DISABLED)));
    inherits.put(
        Entity.DOMAIN, Map.of(Entity.DOMAIN, Set.of(Entity.FIELD_OWNERS, Entity.FIELD_EXPERTS)));
    final Set<String> domainsOnly = Set.of(Entity.FIELD_DOMAINS);
    final Map<String, Set<String>> driveParents =
        Map.of(Entity.DRIVE_SERVICE, domainsOnly, Entity.DIRECTORY, domainsOnly);
    inherits.put(Entity.DIRECTORY, driveParents);
    inherits.put(Entity.FILE, driveParents);
    inherits.put(Entity.SPREADSHEET, driveParents);
    inherits.put(
        Entity.WORKSHEET,
        Map.of(Entity.SPREADSHEET, Set.of(Entity.FIELD_OWNERS, Entity.FIELD_DOMAINS)));
    return Map.copyOf(inherits);
  }

  /** Every field some entity inherits from a parent; a change naming none of them reaches no child. */
  public static Set<String> inheritable() {
    return INHERITABLE;
  }

  private static Set<String> collectInheritable() {
    final Set<String> fields = new HashSet<>();
    INHERITS.values().forEach(parents -> parents.values().forEach(fields::addAll));
    return Set.copyOf(fields);
  }

  /** Every field some entity type inherits from an entity of {@code parentType}. */
  public static Set<String> inheritableFrom(final String parentType) {
    final Set<String> fields = new HashSet<>();
    INHERITS.values().forEach(parents -> fields.addAll(parents.getOrDefault(parentType, Set.of())));
    return Set.copyOf(fields);
  }

  /** The fields {@code childType} inherits from {@code parentType}, none when it inherits nothing. */
  public static Set<String> inheritedFrom(final String childType, final String parentType) {
    return INHERITS.getOrDefault(childType, Map.of()).getOrDefault(parentType, Set.of());
  }

  /**
   * The entity types under an entity of {@code parentType} that inherit some of {@code fields} from
   * it, directly or through the entities between them, and the fields each one can inherit.
   */
  public static Map<String, Set<String>> reachableFrom(
      final String parentType, final Set<String> fields) {
    final Map<String, Set<String>> reached = new LinkedHashMap<>();
    final Deque<Map.Entry<String, Set<String>>> pending = new ArrayDeque<>();
    pending.add(Map.entry(parentType, fields));
    while (!pending.isEmpty()) {
      final Map.Entry<String, Set<String>> from = pending.poll();
      INHERITS.forEach(
          (childType, parents) -> {
            final Set<String> passed = new LinkedHashSet<>(from.getValue());
            passed.retainAll(parents.getOrDefault(from.getKey(), Set.of()));
            final Set<String> known = reached.computeIfAbsent(childType, type -> new HashSet<>());
            if (!passed.isEmpty() && known.addAll(passed)) {
              pending.add(Map.entry(childType, Set.copyOf(passed)));
            }
          });
    }
    reached.values().removeIf(Set::isEmpty);
    return reached;
  }

  /**
   * Whether a child's value of {@code field} is the parent's, read as both entities are read with
   * inheritance applied: a field filled while empty must hold the parent's references, all marked
   * inherited (both empty when the parent cleared it); a merged field always carries the parent's
   * part; any other field must equal the parent's.
   */
  public static boolean follows(
      final String field, final JsonNode childValue, final JsonNode parentValue) {
    final boolean follows;
    if (MERGED.contains(field)) {
      follows = true;
    } else if (FILLED_WHEN_EMPTY.contains(field)) {
      follows = allInherited(childValue) && ids(childValue).equals(ids(parentValue));
    } else {
      follows = Objects.equals(present(childValue), present(parentValue));
    }
    return follows;
  }

  /**
   * Whether two parents pass down the same value of {@code field}: the same references for an
   * owner-like field or reviewers, whatever marks them inherited; an equal value for any other
   * field, tag labels included, so a difference only in how they are marked counts as a change.
   */
  public static boolean sameValue(final String field, final JsonNode left, final JsonNode right) {
    return FILLED_WHEN_EMPTY.contains(field) || Entity.FIELD_REVIEWERS.equals(field)
        ? ids(left).equals(ids(right))
        : Objects.equals(present(left), present(right));
  }

  private static boolean allInherited(final JsonNode references) {
    boolean inherited = true;
    if (references != null && references.isArray()) {
      for (final JsonNode reference : references) {
        inherited &= reference.path("inherited").asBoolean(false);
      }
    }
    return inherited;
  }

  private static Set<String> ids(final JsonNode references) {
    final Set<String> ids = new HashSet<>();
    if (references != null && references.isArray()) {
      references.forEach(reference -> ids.add(reference.path("id").asText()));
    }
    return ids;
  }

  private static JsonNode present(final JsonNode value) {
    return value == null || value.isNull() || value.isMissingNode() ? null : value;
  }
}
