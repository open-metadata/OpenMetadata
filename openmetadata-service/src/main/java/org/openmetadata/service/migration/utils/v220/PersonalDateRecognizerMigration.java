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

package org.openmetadata.service.migration.utils.v220;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import lombok.extern.slf4j.Slf4j;
import org.jdbi.v3.core.Handle;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.util.FullyQualifiedName;

/** Replaces the shipped NonSensitive date detector while preserving its rule identity and settings. */
@Slf4j
public final class PersonalDateRecognizerMigration {
  public static final String STEP_NAME = "replaceNonSensitiveDateRecognizer";
  public static final String EMPTY_ENTITIES_STEP_NAME =
      "replaceNonSensitiveDateRecognizerWithEmptyEntities";

  private static final String TAG_FQN = "PII.NonSensitive";
  private static final String NAME = "name";
  private static final String CONFIG = "recognizerConfig";
  private static final String PREDEFINED = "predefined";
  private static final String TYPE = "type";
  private static final String DATE = "DateRecognizer";
  private static final String PERSONAL_DATE = "PersonalDateRecognizer";
  private static final String SPACY = "SpacyRecognizer";
  private static final String DISPLAY_NAME = "displayName";
  private static final String DESCRIPTION = "description";
  private static final String OLD_DISPLAY_NAME = "Date Recognizer";
  private static final String OLD_DESCRIPTION = "Recognize date using regex.";
  private static final String LANGUAGE = "supportedLanguage";
  private static final String CONTEXT = "context";
  private static final String ENTITIES = "supportedEntities";
  private static final String ENGLISH = "en";
  private static final Set<String> STOCK_RECOGNIZER_FIELDS =
      Set.of(TYPE, NAME, LANGUAGE, CONTEXT, ENTITIES);
  private static final JsonNode STOCK_SPACY_CONTEXT =
      JsonUtils.readTree(
          """
          ["city","county","region","province","state_name","stateName","state",
           "street_address","street","address","birthday","birth_date","date","datetime"]
          """);
  private static final JsonNode STOCK_SPACY_ENTITIES =
      JsonUtils.readTree("[\"DATE_TIME\",\"NRP\",\"LOCATION\"]");

  private PersonalDateRecognizerMigration() {}

  public static void migrate(final Handle handle, final ConnectionType connectionType) {
    migrate(handle, connectionType, PersonalDateRecognizerMigration::updateRecognizers);
  }

  public static void migrateEmptyEntities(
      final Handle handle, final ConnectionType connectionType) {
    migrate(
        handle,
        connectionType,
        PersonalDateRecognizerMigration::updateDateRecognizerWithEmptyEntities);
  }

  private static void migrate(
      final Handle handle,
      final ConnectionType connectionType,
      final Predicate<ObjectNode> updateTag) {
    final String hash = FullyQualifiedName.buildHash(TAG_FQN);
    final Optional<String> stored =
        handle
            .createQuery("SELECT json FROM tag WHERE fqnHash = :hash")
            .bind("hash", hash)
            .mapTo(String.class)
            .findOne();
    if (stored.isPresent()
        && JsonUtils.readTree(stored.get()) instanceof ObjectNode tag
        && updateTag.test(tag)) {
      writeTag(handle, connectionType, hash, tag);
    }
  }

  private static void writeTag(
      final Handle handle,
      final ConnectionType connectionType,
      final String hash,
      final ObjectNode tag) {
    final String jsonBind =
        connectionType == ConnectionType.MYSQL ? ":json" : "CAST(:json AS JSONB)";
    handle
        .createUpdate("UPDATE tag SET json = " + jsonBind + " WHERE fqnHash = :hash")
        .bind("hash", hash)
        .bind("json", tag.toString())
        .execute();
    LOG.info("Updated {} date recognizers; reindex tag to refresh its search document", TAG_FQN);
  }

  static boolean updateRecognizers(final ObjectNode tag) {
    boolean changed = false;
    if (!tag.path("deleted").asBoolean(false)
        && tag.path("recognizers") instanceof ArrayNode recognizers) {
      final boolean dateChanged =
          replaceDateRecognizer(uniqueRule(recognizers, DATE), JsonNode::isMissingNode);
      final boolean spacyChanged = removeSpaCyDateEntity(uniqueRule(recognizers, SPACY));
      changed = dateChanged || spacyChanged;
    }
    return changed;
  }

  static boolean updateDateRecognizerWithEmptyEntities(final ObjectNode tag) {
    return !tag.path("deleted").asBoolean(false)
        && tag.path("recognizers") instanceof ArrayNode recognizers
        && replaceDateRecognizer(
            uniqueRule(recognizers, DATE), entities -> entities.isArray() && entities.isEmpty());
  }

  private static ObjectNode uniqueRule(final ArrayNode recognizers, final String name) {
    final List<JsonNode> matching =
        recognizers.valueStream().filter(entry -> name.equals(entry.path(NAME).asText())).toList();
    return matching.size() == 1 && matching.getFirst() instanceof ObjectNode rule ? rule : null;
  }

  private static boolean replaceDateRecognizer(
      final ObjectNode rule, final Predicate<JsonNode> matchesEntities) {
    boolean changed = false;
    if (isOwnedPredefined(rule, DATE)
        && hasStockDateConfig((ObjectNode) rule.path(CONFIG), matchesEntities)) {
      ((ObjectNode) rule.path(CONFIG)).put(NAME, PERSONAL_DATE);
      if (OLD_DISPLAY_NAME.equals(rule.path(DISPLAY_NAME).asText())) {
        rule.put(DISPLAY_NAME, "Personal Date Recognizer");
      }
      if (OLD_DESCRIPTION.equals(rule.path(DESCRIPTION).asText())) {
        rule.put(DESCRIPTION, "Recognize actual dates with personal-date context.");
      }
      changed = true;
    }
    return changed;
  }

  private static boolean hasStockDateConfig(
      final ObjectNode config, final Predicate<JsonNode> matchesEntities) {
    final JsonNode language = config.path(LANGUAGE);
    final JsonNode context = config.path(CONTEXT);
    return config.properties().stream()
            .allMatch(field -> STOCK_RECOGNIZER_FIELDS.contains(field.getKey()))
        && (language.isMissingNode() || ENGLISH.equals(language.asText()))
        && (context.isMissingNode() || context.isArray() && context.isEmpty())
        && matchesEntities.test(config.path(ENTITIES));
  }

  private static boolean removeSpaCyDateEntity(final ObjectNode rule) {
    boolean changed = false;
    if (isOwnedPredefined(rule, SPACY) && hasStockSpaCyConfig((ObjectNode) rule.path(CONFIG))) {
      ((ArrayNode) rule.path(CONFIG).path(ENTITIES)).remove(0);
      changed = true;
    }
    return changed;
  }

  private static boolean hasStockSpaCyConfig(final ObjectNode config) {
    final JsonNode language = config.path(LANGUAGE);
    final JsonNode context = config.path(CONTEXT);
    return config.properties().stream()
            .allMatch(field -> STOCK_RECOGNIZER_FIELDS.contains(field.getKey()))
        && STOCK_SPACY_ENTITIES.equals(config.path(ENTITIES))
        && (language.isMissingNode() || ENGLISH.equals(language.asText()))
        && (context.isMissingNode()
            || context.isArray() && context.isEmpty()
            || STOCK_SPACY_CONTEXT.equals(context));
  }

  private static boolean isOwnedPredefined(final ObjectNode rule, final String name) {
    return rule != null
        && rule.path("isSystemDefault").asBoolean(false)
        && rule.path(CONFIG) instanceof ObjectNode config
        && PREDEFINED.equals(config.path(TYPE).asText())
        && name.equals(config.path(NAME).asText());
  }
}
