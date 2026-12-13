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
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.jdbi.v3.core.Handle;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.jdbi3.locator.ConnectionType;

/**
 * Adds the File column search fields to an installed instance's stored searchSettings.
 *
 * <p>searchSettings.json is seed data that is only merged per missing asset type, so an instance
 * upgrading with its own {@code file} entry never picks up new column fields and Explore keeps
 * missing Files by column name. Only fields absent from the stored entry are appended, so an
 * administrator's boosts and removals of other fields survive.
 */
@Slf4j
public final class FileColumnSearchSettingsMigration {
  public static final String STEP_NAME = "addFileColumnSearchFields";

  private static final String CONFIG_TYPE = "searchSettings";
  private static final String FILE = "file";
  private static final String ASSET_TYPE_CONFIGURATIONS = "assetTypeConfigurations";
  private static final String ASSET_TYPE = "assetType";
  private static final String SEARCH_FIELDS = "searchFields";
  private static final String FIELD = "field";
  private static final String BOOST = "boost";
  private static final String MATCH_TYPE = "matchType";
  private static final String ALLOWED_FIELDS = "allowedFields";
  private static final String ENTITY_TYPE = "entityType";
  private static final String FIELDS = "fields";
  private static final String NAME = "name";
  private static final String DESCRIPTION = "description";

  private static final String SELECT_SETTINGS =
      "SELECT json FROM openmetadata_settings WHERE configType = :configType";
  private static final String UPDATE_SETTINGS_MYSQL =
      "UPDATE openmetadata_settings SET json = :json WHERE configType = :configType";
  private static final String UPDATE_SETTINGS_POSTGRES =
      "UPDATE openmetadata_settings SET json = CAST(:json AS JSONB) WHERE configType = :configType";

  private record SearchField(String field, double boost, String matchType) {}

  private static final SearchField[] SEARCH_FIELD_DEFAULTS = {
    new SearchField("columns.name.keyword", 2.0, "exact"),
    new SearchField("columns.name", 2.0, "standard"),
    new SearchField("columns.displayName", 2.0, "standard"),
    new SearchField("columns.description", 1.0, "standard"),
    new SearchField("columnNamesFuzzy", 1.5, "standard")
  };

  private record AllowedField(String name, String description) {}

  private static final AllowedField[] ALLOWED_FIELD_DEFAULTS = {
    new AllowedField("columns.name.keyword", "Exact match on column names within the file."),
    new AllowedField("columns.name", "Full-text search on column names within the file."),
    new AllowedField(
        "columns.displayName", "Full-text search on column display names within the file."),
    new AllowedField(
        "columns.description", "Full-text search on column descriptions within the file."),
    new AllowedField(
        "columnNames", "Search on indexed column names for finding files with specific columns."),
    new AllowedField(
        "columnNamesFuzzy", "Fuzzy match across the names of columns contained in the asset.")
  };

  private FileColumnSearchSettingsMigration() {}

  public static void migrate(final Handle handle, final ConnectionType connectionType) {
    final Optional<String> stored =
        handle
            .createQuery(SELECT_SETTINGS)
            .bind("configType", CONFIG_TYPE)
            .mapTo(String.class)
            .findOne();
    if (stored.isPresent()
        && JsonUtils.readTree(stored.get()) instanceof ObjectNode settings
        && addFileColumnFields(settings)) {
      handle
          .createUpdate(
              connectionType == ConnectionType.MYSQL
                  ? UPDATE_SETTINGS_MYSQL
                  : UPDATE_SETTINGS_POSTGRES)
          .bind("configType", CONFIG_TYPE)
          .bind("json", settings.toString())
          .execute();
      LOG.info("Added column search fields to the stored File search settings");
    }
  }

  static boolean addFileColumnFields(final ObjectNode settings) {
    final boolean searchFieldsAdded =
        addMissingSearchFields(fileEntry(settings, ASSET_TYPE_CONFIGURATIONS, ASSET_TYPE));
    final boolean allowedFieldsAdded =
        addMissingAllowedFields(fileEntry(settings, ALLOWED_FIELDS, ENTITY_TYPE));
    return searchFieldsAdded || allowedFieldsAdded;
  }

  private static ObjectNode fileEntry(
      final ObjectNode settings, final String arrayName, final String keyName) {
    ObjectNode match = null;
    if (settings.path(arrayName) instanceof ArrayNode entries) {
      match =
          entries
              .valueStream()
              .filter(entry -> FILE.equals(entry.path(keyName).asText()))
              .filter(ObjectNode.class::isInstance)
              .map(ObjectNode.class::cast)
              .findFirst()
              .orElse(null);
    }
    return match;
  }

  private static boolean addMissingSearchFields(final ObjectNode fileConfig) {
    boolean added = false;
    if (fileConfig != null) {
      final ArrayNode fields = arrayField(fileConfig, SEARCH_FIELDS);
      final Set<String> existing = valuesOf(fields, FIELD);
      for (SearchField field : SEARCH_FIELD_DEFAULTS) {
        if (!existing.contains(field.field())) {
          fields
              .addObject()
              .put(FIELD, field.field())
              .put(BOOST, field.boost())
              .put(MATCH_TYPE, field.matchType());
          added = true;
        }
      }
    }
    return added;
  }

  private static boolean addMissingAllowedFields(final ObjectNode fileAllowed) {
    boolean added = false;
    if (fileAllowed != null) {
      final ArrayNode fields = arrayField(fileAllowed, FIELDS);
      final Set<String> existing = valuesOf(fields, NAME);
      for (AllowedField field : ALLOWED_FIELD_DEFAULTS) {
        if (!existing.contains(field.name())) {
          fields.addObject().put(NAME, field.name()).put(DESCRIPTION, field.description());
          added = true;
        }
      }
    }
    return added;
  }

  private static ArrayNode arrayField(final ObjectNode parent, final String name) {
    final ArrayNode array =
        parent.path(name) instanceof ArrayNode existing
            ? existing
            : JsonNodeFactory.instance.arrayNode();
    parent.set(name, array);
    return array;
  }

  private static Set<String> valuesOf(final ArrayNode entries, final String key) {
    return entries
        .valueStream()
        .map(entry -> entry.path(key))
        .filter(JsonNode::isTextual)
        .map(JsonNode::asText)
        .collect(Collectors.toSet());
  }
}
