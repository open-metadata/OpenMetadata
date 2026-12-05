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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.utils.JsonUtils;

class FileColumnSearchSettingsMigrationTest {
  private static final List<String> COLUMN_SEARCH_FIELDS =
      List.of(
          "columns.name.keyword",
          "columns.name",
          "columns.displayName",
          "columns.description",
          "columnNamesFuzzy");

  @Test
  void addsColumnFieldsToAStoredFileEntryThatLacksThem() {
    final ObjectNode stored = settings();

    assertTrue(FileColumnSearchSettingsMigration.addFileColumnFields(stored));

    assertEquals(
        List.of("name.keyword", "path", "columns.name.keyword", "columns.name"),
        fieldValues(fileSearchFields(stored), "field").subList(0, 4));
    assertTrue(fieldValues(fileSearchFields(stored), "field").containsAll(COLUMN_SEARCH_FIELDS));
    assertTrue(
        fieldValues(fileAllowedFields(stored), "name")
            .containsAll(List.of("columnNames", "columnNamesFuzzy", "columns.name.keyword")));
    assertFalse(FileColumnSearchSettingsMigration.addFileColumnFields(stored));
  }

  @Test
  void keepsAnAdministratorsBoostAndLeavesOtherAssetTypesAlone() {
    final ObjectNode stored = settings();
    ((ArrayNode) fileSearchFields(stored))
        .addObject()
        .put("field", "columnNamesFuzzy")
        .put("boost", 7.0)
        .put("matchType", "standard");
    final JsonNode tableBefore = stored.path("assetTypeConfigurations").get(0).deepCopy();

    FileColumnSearchSettingsMigration.addFileColumnFields(stored);

    final List<JsonNode> fuzzy =
        fileSearchFields(stored)
            .valueStream()
            .filter(field -> "columnNamesFuzzy".equals(field.path("field").asText()))
            .toList();
    assertEquals(1, fuzzy.size());
    assertEquals(7.0, fuzzy.getFirst().path("boost").asDouble());
    assertEquals(tableBefore, stored.path("assetTypeConfigurations").get(0));
  }

  @Test
  void leavesSettingsWithoutAFileEntryUnchanged() {
    final ObjectNode stored =
        (ObjectNode)
            JsonUtils.readTree(
                "{\"assetTypeConfigurations\":[{\"assetType\":\"table\",\"searchFields\":[]}]}");
    final ObjectNode before = stored.deepCopy();

    assertFalse(FileColumnSearchSettingsMigration.addFileColumnFields(stored));
    assertEquals(before, stored);
  }

  @Test
  void addsTheSameFieldsAsThePackagedDefaults() throws IOException {
    final JsonNode defaults;
    try (InputStream in =
        getClass().getResourceAsStream("/json/data/settings/searchSettings.json")) {
      defaults = JsonUtils.readTree(new String(in.readAllBytes()));
    }
    final ObjectNode stored = settings();
    FileColumnSearchSettingsMigration.addFileColumnFields(stored);

    final JsonNode defaultFile =
        defaults
            .path("assetTypeConfigurations")
            .valueStream()
            .filter(entry -> "file".equals(entry.path("assetType").asText()))
            .findFirst()
            .orElseThrow();
    for (String field : COLUMN_SEARCH_FIELDS) {
      assertEquals(
          searchField(defaultFile.path("searchFields"), field),
          searchField(fileSearchFields(stored), field));
    }
  }

  private static JsonNode searchField(final JsonNode fields, final String name) {
    return fields
        .valueStream()
        .filter(field -> name.equals(field.path("field").asText()))
        .findFirst()
        .orElseThrow();
  }

  private static ObjectNode settings() {
    return (ObjectNode)
        JsonUtils.readTree(
            """
            {
              "assetTypeConfigurations": [
                {"assetType": "table", "searchFields": [{"field": "name", "boost": 10.0}]},
                {"assetType": "file", "searchFields": [
                  {"field": "name.keyword", "boost": 20.0, "matchType": "exact"},
                  {"field": "path", "boost": 3.0, "matchType": "standard"}
                ]}
              ],
              "allowedFields": [
                {"entityType": "file", "fields": [{"name": "path", "description": "Path."}]}
              ]
            }
            """);
  }

  private static JsonNode fileSearchFields(final ObjectNode settings) {
    return settings.path("assetTypeConfigurations").get(1).path("searchFields");
  }

  private static JsonNode fileAllowedFields(final ObjectNode settings) {
    return settings.path("allowedFields").get(0).path("fields");
  }

  private static List<String> fieldValues(final JsonNode entries, final String key) {
    return entries.valueStream().map(entry -> entry.path(key).asText()).toList();
  }
}
