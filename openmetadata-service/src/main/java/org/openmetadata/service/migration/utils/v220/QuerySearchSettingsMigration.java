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
import java.util.Iterator;
import java.util.Optional;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.jdbi.v3.core.Handle;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.jdbi3.locator.ConnectionType;

/**
 * Points the stored Query search settings at the field that holds the SQL text.
 *
 * <p>The Query entry searched {@code queryText} and {@code queryText.ngram}, which no query search
 * document or mapping has: the SQL is indexed as {@code query}. The engine skips a clause on a
 * missing field, so searching by SQL text through those settings matched nothing. Each stored
 * {@code queryText} becomes {@code query} with its boost kept.
 *
 * <p>{@code queryText.ngram}, {@code name.ngram} and {@code displayName.ngram} are removed: the
 * query mapping has none of them, and ingested queries are named with hashes, so partial matching
 * on names would only match fragments of random hex.
 */
@Slf4j
public final class QuerySearchSettingsMigration {
  public static final String STEP_NAME = "pointQuerySearchSettingsAtSqlText";

  private static final String CONFIG_TYPE = "searchSettings";
  private static final String QUERY = "query";
  private static final String OLD_FIELD = "queryText";
  private static final Set<String> UNMAPPED_FIELDS =
      Set.of("queryText.ngram", "name.ngram", "displayName.ngram");
  private static final String ASSET_TYPE_CONFIGURATIONS = "assetTypeConfigurations";
  private static final String ASSET_TYPE = "assetType";
  private static final String SEARCH_FIELDS = "searchFields";
  private static final String FIELD = "field";
  private static final String ALLOWED_FIELDS = "allowedFields";
  private static final String ENTITY_TYPE = "entityType";
  private static final String FIELDS = "fields";
  private static final String NAME = "name";

  private static final String SELECT_SETTINGS =
      "SELECT json FROM openmetadata_settings WHERE configType = :configType";
  private static final String UPDATE_SETTINGS_MYSQL =
      "UPDATE openmetadata_settings SET json = :json WHERE configType = :configType";
  private static final String UPDATE_SETTINGS_POSTGRES =
      "UPDATE openmetadata_settings SET json = CAST(:json AS JSONB) WHERE configType = :configType";

  private QuerySearchSettingsMigration() {}

  public static void migrate(final Handle handle, final ConnectionType connectionType) {
    final Optional<String> stored =
        handle
            .createQuery(SELECT_SETTINGS)
            .bind("configType", CONFIG_TYPE)
            .mapTo(String.class)
            .findOne();
    if (stored.isPresent()
        && JsonUtils.readTree(stored.get()) instanceof ObjectNode settings
        && pointAtSqlText(settings)) {
      handle
          .createUpdate(
              connectionType == ConnectionType.MYSQL
                  ? UPDATE_SETTINGS_MYSQL
                  : UPDATE_SETTINGS_POSTGRES)
          .bind("configType", CONFIG_TYPE)
          .bind("json", settings.toString())
          .execute();
      LOG.info("Pointed the stored Query search settings at the SQL text field");
    }
  }

  static boolean pointAtSqlText(final ObjectNode settings) {
    final boolean searchFieldsChanged =
        replaceFields(
            queryEntry(settings, ASSET_TYPE_CONFIGURATIONS, ASSET_TYPE, SEARCH_FIELDS), FIELD);
    final boolean allowedFieldsChanged =
        replaceFields(queryEntry(settings, ALLOWED_FIELDS, ENTITY_TYPE, FIELDS), NAME);
    return searchFieldsChanged || allowedFieldsChanged;
  }

  private static JsonNode queryEntry(
      final ObjectNode settings,
      final String arrayName,
      final String keyName,
      final String fieldsName) {
    return settings
        .path(arrayName)
        .valueStream()
        .filter(entry -> QUERY.equals(entry.path(keyName).asText()))
        .findFirst()
        .map(entry -> entry.path(fieldsName))
        .orElse(null);
  }

  /** Renames {@code queryText} to {@code query} unless already present; drops unmapped fields. */
  private static boolean replaceFields(final JsonNode fields, final String key) {
    boolean changed = false;
    if (fields instanceof ArrayNode array) {
      final boolean hasQuery =
          array.valueStream().anyMatch(field -> QUERY.equals(field.path(key).asText()));
      final Iterator<JsonNode> it = array.iterator();
      while (it.hasNext()) {
        final JsonNode field = it.next();
        final String name = field.path(key).asText();
        if (UNMAPPED_FIELDS.contains(name) || OLD_FIELD.equals(name) && hasQuery) {
          it.remove();
          changed = true;
        } else if (OLD_FIELD.equals(name) && field instanceof ObjectNode object) {
          object.put(key, QUERY);
          changed = true;
        }
      }
    }
    return changed;
  }
}
