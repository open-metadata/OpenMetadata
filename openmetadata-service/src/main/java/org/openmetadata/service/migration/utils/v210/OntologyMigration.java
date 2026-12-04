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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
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
import org.openmetadata.service.util.EntityUtil;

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
  private static final String CARDINALITY = "cardinality";
  private static final List<String> SHARED_FIELDS =
      List.of(
          "category",
          "isCrossGlossaryAllowed",
          "isSymmetric",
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
          + " AND stale.relationType = :stored";
  // The inequality stops a case-insensitive collation from matching a stale row against itself.
  private static final String SAME_LINK_UNDER_RESOLVED_TYPE =
      " kept.fromId = stale.fromId AND kept.toId = stale.toId AND kept.relation = stale.relation"
          + " AND kept.relationType = :resolved AND kept.relationType <> stale.relationType";

  /** A stored term-link relation type renamed to the type its inverse now resolves to. */
  record InverseRename(String storedName, String resolvedName) {}

  private OntologyMigration() {}

  public static void migrateRelationshipTypes(
      final Handle handle, final ConnectionType connectionType) {
    repairUnresolvedInverses(handle, connectionType);
    final GlossaryTermRelationSettings settings = loadSettings(handle);
    final LegacyRelationshipTypeMapper mapper = new LegacyRelationshipTypeMapper(Clock.systemUTC());
    final List<RelationshipType> relationshipTypes = mapper.map(settings, SYSTEM_USER);
    relationshipTypes.forEach(type -> upsert(handle, connectionType, type));
    LOG.info("Migrated {} governed ontology relationship types", relationshipTypes.size());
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
    final List<InverseRename> renames = resolveUnresolvedInverses(settings);
    renames.forEach(rename -> renameStoredRelationType(handle, connectionType, rename));
    if (!stored.equals(settings.toString())) {
      writeSettings(handle, connectionType, settings);
      LOG.warn("Resolved glossary term relation inverses that named no type: {}", renames);
    }
  }

  static List<InverseRename> resolveUnresolvedInverses(final ObjectNode settings) {
    final Map<String, InverseRename> renames = new LinkedHashMap<>();
    if (settings.path(RELATION_TYPES) instanceof ArrayNode types) {
      for (final ObjectNode type : objectsOf(types)) {
        resolveInverse(types, type, renames);
      }
    }
    return List.copyOf(renames.values());
  }

  private static void resolveInverse(
      final ArrayNode types, final ObjectNode type, final Map<String, InverseRename> renames) {
    final String inverse = type.path(INVERSE_RELATION).asText(null);
    final boolean blank = inverse != null && inverse.isBlank();
    final boolean unresolved = inverse != null && !blank && findByName(types, inverse).isEmpty();
    if (blank) {
      type.remove(INVERSE_RELATION);
    }
    if (unresolved) {
      pointAtResolvedType(types, type, inverse, renames);
    }
  }

  private static void pointAtResolvedType(
      final ArrayNode types,
      final ObjectNode type,
      final String inverse,
      final Map<String, InverseRename> renames) {
    final String text = inverse.strip();
    final ObjectNode target =
        findByNameOrDisplayName(types, text).orElseGet(() -> addInverse(types, type, text));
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
    final String camelCase = camelCase(inverseText);
    final String candidate =
        VALID_NAME.matcher(camelCase).matches()
            ? camelCase
            : GENERATED_NAME_PREFIX + capitalize(baseName);
    final String stem =
        candidate.substring(0, Math.min(candidate.length(), MAX_GENERATED_NAME_LENGTH));
    String name = stem;
    for (int suffix = 2; findByNameIgnoringCase(types, name).isPresent(); suffix++) {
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

  private static Optional<ObjectNode> findByNameOrDisplayName(
      final ArrayNode types, final String text) {
    return findByNameIgnoringCase(types, text)
        .or(
            () ->
                objectsOf(types).stream()
                    .filter(type -> text.equalsIgnoreCase(type.path(DISPLAY_NAME).asText(null)))
                    .findFirst());
  }

  private static List<ObjectNode> objectsOf(final ArrayNode types) {
    return StreamSupport.stream(types.spliterator(), false)
        .filter(ObjectNode.class::isInstance)
        .map(ObjectNode.class::cast)
        .toList();
  }

  private static void renameStoredRelationType(
      final Handle handle, final ConnectionType connectionType, final InverseRename rename) {
    executeOnTermLinks(handle, deleteDuplicateLinksSql(connectionType), rename);
    executeOnTermLinks(handle, renameLinksSql(connectionType), rename);
  }

  private static String deleteDuplicateLinksSql(final ConnectionType connectionType) {
    return switch (connectionType) {
      case MYSQL -> "DELETE stale FROM entity_relationship stale JOIN entity_relationship kept"
          + " ON"
          + SAME_LINK_UNDER_RESOLVED_TYPE
          + " WHERE"
          + TERM_LINKS;
      case POSTGRES -> "DELETE FROM entity_relationship stale USING entity_relationship kept"
          + " WHERE"
          + SAME_LINK_UNDER_RESOLVED_TYPE
          + " AND"
          + TERM_LINKS;
    };
  }

  private static String renameLinksSql(final ConnectionType connectionType) {
    return switch (connectionType) {
      case MYSQL -> "UPDATE entity_relationship stale SET stale.relationType = :resolved,"
          + " stale.json = JSON_SET(COALESCE(stale.json, JSON_OBJECT()), '$.relationType',"
          + " :resolved) WHERE"
          + TERM_LINKS;
      case POSTGRES -> "UPDATE entity_relationship stale SET relationType = :resolved,"
          + " json = jsonb_set(COALESCE(stale.json, '{}'::jsonb), '{relationType}',"
          + " to_jsonb(CAST(:resolved AS text))) WHERE"
          + TERM_LINKS;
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

  private static void upsert(
      final Handle handle,
      final ConnectionType connectionType,
      final RelationshipType relationshipType) {
    final String sql = upsertSql(connectionType);
    handle
        .createUpdate(sql)
        .bind("fqnHash", EntityUtil.hash(relationshipType.getFullyQualifiedName()))
        .bind("json", JsonUtils.pojoToJson(relationshipType))
        .execute();
  }

  private static String upsertSql(final ConnectionType connectionType) {
    return switch (connectionType) {
      case MYSQL -> "INSERT INTO relationship_type_entity (fqnHash, json) VALUES (:fqnHash, :json) "
          + "ON DUPLICATE KEY UPDATE json = VALUES(json)";
      case POSTGRES -> "INSERT INTO relationship_type_entity (fqnHash, json) "
          + "VALUES (:fqnHash, CAST(:json AS jsonb)) "
          + "ON CONFLICT (fqnHash) DO UPDATE SET json = EXCLUDED.json";
    };
  }
}
