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

package org.openmetadata.service.migration.utils.v210;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.StreamSupport;
import lombok.extern.slf4j.Slf4j;
import org.jdbi.v3.core.Handle;
import org.openmetadata.schema.configuration.GlossaryTermRelationSettings;
import org.openmetadata.schema.entity.data.RelationshipType;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.ontology.LegacyRelationshipTypeMapper;
import org.openmetadata.service.util.FullyQualifiedName;

@Slf4j
public final class OntologyMigration {
  static final String SETTING_NAME = "glossaryTermRelationSettings";
  private static final String SYSTEM_USER = "system";
  private static final String RELATION_TYPES = "relationTypes";
  private static final String NAME = "name";
  private static final String DISPLAY_NAME = "displayName";
  private static final String DESCRIPTION = "description";
  private static final String INVERSE_RELATION = "inverseRelation";
  private static final String IS_SYSTEM_DEFINED = "isSystemDefined";
  private static final String IS_SYMMETRIC = "isSymmetric";
  private static final String CARDINALITY = "cardinality";
  private static final List<String> SHARED_FIELDS =
      List.of(
          "category",
          "isCrossGlossaryAllowed",
          "isTransitive",
          "isReflexive",
          "isIrreflexive",
          "isAsymmetric");
  private static final List<List<String>> MIRRORED_FIELDS =
      List.of(
          List.of("sourceMax", "targetMax"),
          List.of("isFunctional", "isInverseFunctional"),
          List.of("domain", "range"));
  private static final Map<String, String> MIRRORED_CARDINALITY =
      Map.of("ONE_TO_MANY", "MANY_TO_ONE", "MANY_TO_ONE", "ONE_TO_MANY");
  private static final Pattern VALID_NAME = Pattern.compile("^[a-zA-Z][a-zA-Z0-9]*$");
  private static final Pattern WORD_SEPARATOR = Pattern.compile("[^A-Za-z0-9]+");
  // entity_relationship.relationType is VARCHAR(64); this leaves room for a uniqueness suffix.
  private static final int MAX_GENERATED_NAME_LENGTH = 60;
  private static final String GENERATED_NAME_PREFIX = "inverseOf";
  private static final String GENERATED_DESCRIPTION_PREFIX = "Inverse of ";
  private static final String GLOSSARY_TERM = "glossaryTerm";
  private static final String TERM_LINKS =
      " stale.fromEntity = :entity AND stale.toEntity = :entity AND stale.relation = :relation"
          + " AND %s = :stored";
  // The inequality stops a case-insensitive collation from matching a stale row against itself.
  private static final String SAME_LINK_UNDER_RESOLVED_TYPE =
      " kept.fromId = stale.fromId AND kept.toId = stale.toId AND kept.relation = stale.relation"
          + " AND %s = :resolved AND kept.relationType <> stale.relationType";
  // MySQL compares byte for byte, so one stored name never matches another in a different case.
  private static final String MYSQL_EXACT =
      "CONVERT(%s.relationType USING utf8mb4) COLLATE utf8mb4_bin";
  private static final String POSTGRES_EXACT = "%s.relationType";

  /** A stored term-link relation type renamed to the type its inverse now resolves to. */
  record InverseRename(String storedName, String resolvedName) {}

  private OntologyMigration() {}

  /**
   * Converts the 2.0 settings once. Any change to this version's code re-runs it on a cluster
   * already at 2.1.0, where the settings are stale: types stored by then are kept as 2.1 left
   * them (ADR:2026-12-04-upgrade-turns-free-text-relation-inverses-into-relationship-types).
   */
  public static void migrateRelationshipTypes(
      final Handle handle, final ConnectionType connectionType) {
    handle.useTransaction(transaction -> convertOnce(transaction, connectionType));
  }

  private static void convertOnce(final Handle handle, final ConnectionType connectionType) {
    if (hasRelationshipTypes(handle)) {
      LOG.info("Relationship types are already stored; the 2.0 settings are not converted again");
    } else {
      convert(handle, connectionType);
    }
  }

  private static void convert(final Handle handle, final ConnectionType connectionType) {
    repairUnresolvedInverses(handle, connectionType);
    final GlossaryTermRelationSettings settings = loadSettings(handle);
    final LegacyRelationshipTypeMapper mapper = new LegacyRelationshipTypeMapper(Clock.systemUTC());
    final List<RelationshipType> relationshipTypes = mapper.map(settings, SYSTEM_USER);
    relationshipTypes.forEach(type -> insertRelationshipType(handle, connectionType, type));
    LOG.info("Migrated {} governed ontology relationship types", relationshipTypes.size());
  }

  private static boolean hasRelationshipTypes(final Handle handle) {
    return handle
            .createQuery("SELECT COUNT(*) FROM relationship_type_entity")
            .mapTo(Long.class)
            .one()
        > 0;
  }

  static GlossaryTermRelationSettings loadSettings(final Handle handle) {
    final String json = readSettingsJson(handle);
    return JsonUtils.readValue(json, GlossaryTermRelationSettings.class);
  }

  /**
   * Points each free-text 2.0 inverse at a real type and renames the links stored under its text;
   * links go first so an interrupted run repeats the repair
   * (ADR:2026-12-04-upgrade-turns-free-text-relation-inverses-into-relationship-types).
   */
  private static void repairUnresolvedInverses(
      final Handle handle, final ConnectionType connectionType) {
    final ObjectNode settings = (ObjectNode) JsonUtils.readTree(readSettingsJson(handle));
    final String stored = settings.toString();
    final List<String> duplicates = dropDuplicateNames(settings);
    if (!duplicates.isEmpty()) {
      LOG.warn("Glossary term relation types defined more than once keep one each: {}", duplicates);
    }
    final List<InverseRename> renames = resolveUnresolvedInverses(settings);
    renames.forEach(rename -> renameStoredRelationType(handle, connectionType, rename));
    if (!stored.equals(settings.toString())) {
      writeSettings(handle, connectionType, settings);
      LOG.warn("Resolved glossary term relation inverses that named no type: {}", renames);
    }
  }

  /**
   * Keeps one definition per name, as each name becomes one stored type: the system-defined one,
   * else the first. Returns the names that had more than one.
   */
  static List<String> dropDuplicateNames(final ObjectNode settings) {
    final List<String> duplicates = new ArrayList<>();
    if (settings.path(RELATION_TYPES) instanceof ArrayNode types) {
      final Map<String, ObjectNode> kept = new LinkedHashMap<>();
      for (final ObjectNode type : objectsOf(types)) {
        final String name = type.path(NAME).asText();
        final ObjectNode first = kept.putIfAbsent(name, type);
        if (first != null) {
          duplicates.add(name);
          kept.put(name, !isSystemDefined(first) && isSystemDefined(type) ? type : first);
        }
      }
      types.removeAll();
      kept.values().forEach(types::add);
    }
    return List.copyOf(duplicates);
  }

  private static boolean isSystemDefined(final ObjectNode type) {
    return type.path(IS_SYSTEM_DEFINED).asBoolean(false);
  }

  static List<InverseRename> resolveUnresolvedInverses(final ObjectNode settings) {
    final Map<String, InverseRename> renames = new LinkedHashMap<>();
    final Map<String, ObjectNode> createdByText = new HashMap<>();
    if (settings.path(RELATION_TYPES) instanceof ArrayNode types) {
      for (final ObjectNode type : objectsOf(types)) {
        resolveInverse(types, type, renames, createdByText);
      }
    }
    return List.copyOf(renames.values());
  }

  private static void resolveInverse(
      final ArrayNode types,
      final ObjectNode type,
      final Map<String, InverseRename> renames,
      final Map<String, ObjectNode> createdByText) {
    final String inverse = type.path(INVERSE_RELATION).asText(null);
    final boolean blank = inverse != null && inverse.isBlank();
    final boolean unresolved = inverse != null && !blank && findByName(types, inverse).isEmpty();
    if (blank) {
      type.remove(INVERSE_RELATION);
    }
    if (unresolved) {
      pointAtResolvedType(types, type, inverse, renames, createdByText);
    }
  }

  private static void pointAtResolvedType(
      final ArrayNode types,
      final ObjectNode type,
      final String inverse,
      final Map<String, InverseRename> renames,
      final Map<String, ObjectNode> createdByText) {
    final String text = inverse.strip();
    // A symmetric relation is its own inverse, so links stored under the text belong to it.
    // Otherwise match by name only, as 2.0 did (a display name is a label, not a key); types
    // naming the same text share the one type created for it.
    final ObjectNode target =
        type.path(IS_SYMMETRIC).asBoolean(false)
            ? type
            : findByNameIgnoringCase(types, text)
                .orElseGet(
                    () ->
                        createdByText.computeIfAbsent(
                            text.toLowerCase(Locale.ROOT), key -> addInverse(types, type, text)));
    final String resolvedName = target.path(NAME).asText();
    type.put(INVERSE_RELATION, resolvedName);
    renames.putIfAbsent(inverse, new InverseRename(inverse, resolvedName));
  }

  private static ObjectNode addInverse(
      final ArrayNode types, final ObjectNode base, final String inverseText) {
    final String name = uniqueName(types, inverseText, base.path(NAME).asText());
    final ObjectNode inverse = types.addObject();
    inverse.put(NAME, name);
    inverse.put(DISPLAY_NAME, inverseText);
    inverse.put(DESCRIPTION, GENERATED_DESCRIPTION_PREFIX + base.path(DISPLAY_NAME).asText(""));
    inverse.put(INVERSE_RELATION, base.path(NAME).asText());
    inverse.put(IS_SYSTEM_DEFINED, false);
    copyDirectionalConstraints(base, inverse);
    return inverse;
  }

  private static void copyDirectionalConstraints(final ObjectNode base, final ObjectNode inverse) {
    SHARED_FIELDS.forEach(field -> copyField(base, field, inverse, field));
    MIRRORED_FIELDS.forEach(
        pair -> {
          copyField(base, pair.get(0), inverse, pair.get(1));
          copyField(base, pair.get(1), inverse, pair.get(0));
        });
    final String cardinality = base.path(CARDINALITY).asText(null);
    if (cardinality != null) {
      inverse.put(CARDINALITY, MIRRORED_CARDINALITY.getOrDefault(cardinality, cardinality));
    }
  }

  private static void copyField(
      final ObjectNode from, final String fromField, final ObjectNode to, final String toField) {
    final JsonNode value = from.get(fromField);
    if (value != null && !value.isNull()) {
      to.set(toField, value.deepCopy());
    }
  }

  private static String uniqueName(
      final ArrayNode types, final String inverseText, final String baseName) {
    return uniqueName(
        inverseText,
        GENERATED_NAME_PREFIX + capitalize(baseName),
        name -> findByNameIgnoringCase(types, name).isPresent());
  }

  /**
   * A relation type name made from {@code text}, else {@code fallback}, suffixed until {@code
   * taken} accepts it.
   */
  private static String uniqueName(
      final String text, final String fallback, final Predicate<String> taken) {
    final String camelCase = camelCase(text);
    final String candidate = VALID_NAME.matcher(camelCase).matches() ? camelCase : fallback;
    final String stem =
        candidate.substring(0, Math.min(candidate.length(), MAX_GENERATED_NAME_LENGTH));
    String name = stem;
    for (int suffix = 2; taken.test(name); suffix++) {
      name = stem + suffix;
    }
    return name;
  }

  private static String camelCase(final String text) {
    final StringBuilder name = new StringBuilder();
    for (final String word : WORD_SEPARATOR.split(text.strip())) {
      name.append(name.isEmpty() ? uncapitalize(word) : capitalize(word));
    }
    return name.toString();
  }

  private static String capitalize(final String word) {
    return word.isEmpty()
        ? word
        : word.substring(0, 1).toUpperCase(Locale.ROOT) + word.substring(1);
  }

  private static String uncapitalize(final String word) {
    return word.isEmpty()
        ? word
        : word.substring(0, 1).toLowerCase(Locale.ROOT) + word.substring(1);
  }

  private static Optional<ObjectNode> findByName(final ArrayNode types, final String name) {
    return objectsOf(types).stream()
        .filter(type -> name.equals(type.path(NAME).asText(null)))
        .findFirst();
  }

  private static Optional<ObjectNode> findByNameIgnoringCase(
      final ArrayNode types, final String name) {
    return objectsOf(types).stream()
        .filter(type -> name.equalsIgnoreCase(type.path(NAME).asText(null)))
        .findFirst();
  }

  private static List<ObjectNode> objectsOf(final ArrayNode types) {
    return StreamSupport.stream(types.spliterator(), false)
        .filter(ObjectNode.class::isInstance)
        .map(ObjectNode.class::cast)
        .toList();
  }

  private static void renameStoredRelationType(
      final Handle handle, final ConnectionType connectionType, final InverseRename rename) {
    renameTermLinks(handle, connectionType, rename.storedName(), rename.resolvedName());
  }

  /** Moves the term links stored under {@code storedName} onto {@code resolvedName}. */
  private static void renameTermLinks(
      final Handle handle,
      final ConnectionType connectionType,
      final String storedName,
      final String resolvedName) {
    final InverseRename rename = new InverseRename(storedName, resolvedName);
    executeOnTermLinks(handle, deleteDuplicateLinksSql(connectionType), rename);
    executeOnTermLinks(handle, renameLinksSql(connectionType), rename);
  }

  private static String deleteDuplicateLinksSql(final ConnectionType connectionType) {
    return switch (connectionType) {
      case MYSQL -> "DELETE stale FROM entity_relationship stale JOIN entity_relationship kept"
          + " ON"
          + sameLinkUnderResolvedType(connectionType)
          + " WHERE"
          + termLinks(connectionType);
      case POSTGRES -> "DELETE FROM entity_relationship stale USING entity_relationship kept"
          + " WHERE"
          + sameLinkUnderResolvedType(connectionType)
          + " AND"
          + termLinks(connectionType);
    };
  }

  private static String renameLinksSql(final ConnectionType connectionType) {
    return switch (connectionType) {
      case MYSQL -> "UPDATE entity_relationship stale SET stale.relationType = :resolved,"
          + " stale.json = JSON_SET(COALESCE(stale.json, JSON_OBJECT()), '$.relationType',"
          + " :resolved) WHERE"
          + termLinks(connectionType);
      case POSTGRES -> "UPDATE entity_relationship stale SET relationType = :resolved,"
          + " json = jsonb_set(COALESCE(stale.json, '{}'::jsonb), '{relationType}',"
          + " to_jsonb(CAST(:resolved AS text))) WHERE"
          + termLinks(connectionType);
    };
  }

  private static String termLinks(final ConnectionType connectionType) {
    return TERM_LINKS.formatted(exactRelationType(connectionType, "stale"));
  }

  private static String sameLinkUnderResolvedType(final ConnectionType connectionType) {
    return SAME_LINK_UNDER_RESOLVED_TYPE.formatted(exactRelationType(connectionType, "kept"));
  }

  private static String exactRelationType(final ConnectionType connectionType, final String alias) {
    return switch (connectionType) {
      case MYSQL -> MYSQL_EXACT.formatted(alias);
      case POSTGRES -> POSTGRES_EXACT.formatted(alias);
    };
  }

  private static void executeOnTermLinks(
      final Handle handle, final String sql, final InverseRename rename) {
    handle
        .createUpdate(sql)
        .bind("entity", GLOSSARY_TERM)
        .bind("relation", Relationship.RELATED_TO.ordinal())
        .bind("stored", rename.storedName())
        .bind("resolved", rename.resolvedName())
        .execute();
  }

  private static void writeSettings(
      final Handle handle, final ConnectionType connectionType, final ObjectNode settings) {
    final String sql =
        switch (connectionType) {
          case MYSQL -> "UPDATE openmetadata_settings SET json = :json"
              + " WHERE configType = :configType";
          case POSTGRES -> "UPDATE openmetadata_settings SET json = CAST(:json AS jsonb)"
              + " WHERE configType = :configType";
        };
    handle
        .createUpdate(sql)
        .bind("json", settings.toString())
        .bind("configType", SETTING_NAME)
        .execute();
  }

  private static String readSettingsJson(final Handle handle) {
    return handle
        .createQuery("SELECT json FROM openmetadata_settings WHERE configType = :configType")
        .bind("configType", SETTING_NAME)
        .map((result, context) -> result.getString("json"))
        .findOne()
        .orElse("{}");
  }

  /** Stores a type under the FQN hash the repository looks it up by. */
  private static void insertRelationshipType(
      final Handle handle,
      final ConnectionType connectionType,
      final RelationshipType relationshipType) {
    final String sql =
        switch (connectionType) {
          case MYSQL -> "INSERT INTO relationship_type_entity (fqnHash, json)"
              + " VALUES (:fqnHash, :json)";
          case POSTGRES -> "INSERT INTO relationship_type_entity (fqnHash, json)"
              + " VALUES (:fqnHash, CAST(:json AS jsonb))";
        };
    handle
        .createUpdate(sql)
        .bind("fqnHash", FullyQualifiedName.buildHash(relationshipType.getFullyQualifiedName()))
        .bind("json", JsonUtils.pojoToJson(relationshipType))
        .execute();
  }
}
