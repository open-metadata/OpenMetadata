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
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.utils.JsonUtils;

class QuerySearchSettingsMigrationTest {

  @Test
  void renamesQueryTextKeepingItsBoostAndDropsTheNgramFields() {
    final ObjectNode stored =
        settings(
            "{\"field\":\"name\",\"boost\":10.0},{\"field\":\"name.ngram\",\"boost\":1.0},"
                + "{\"field\":\"displayName.ngram\",\"boost\":1.0},"
                + "{\"field\":\"queryText\",\"boost\":7.0},"
                + "{\"field\":\"queryText.ngram\",\"boost\":1.0}",
            "{\"name\":\"queryText\"},{\"name\":\"queryText.ngram\"},{\"name\":\"name\"},"
                + "{\"name\":\"name.ngram\"},{\"name\":\"displayName.ngram\"}");

    assertTrue(QuerySearchSettingsMigration.pointAtSqlText(stored));

    assertEquals(List.of("name", "query"), values(searchFields(stored), "field"));
    assertEquals(7.0, searchFields(stored).get(1).path("boost").asDouble());
  }

  @Test
  void changesNothingOnASecondRun() {
    final ObjectNode stored = settings("{\"field\":\"queryText\",\"boost\":7.0}", "");
    QuerySearchSettingsMigration.pointAtSqlText(stored);
    final ObjectNode afterFirstRun = stored.deepCopy();

    assertFalse(QuerySearchSettingsMigration.pointAtSqlText(stored));
    assertEquals(afterFirstRun, stored);
  }

  @Test
  void keepsAnExistingQueryFieldAndRemovesTheStaleOne() {
    final ObjectNode stored =
        settings(
            "{\"field\":\"query\",\"boost\":3.0},{\"field\":\"queryText\",\"boost\":5.0}",
            "{\"name\":\"query\"}");

    assertTrue(QuerySearchSettingsMigration.pointAtSqlText(stored));

    assertEquals(List.of("query"), values(searchFields(stored), "field"));
    assertEquals(3.0, searchFields(stored).get(0).path("boost").asDouble());
  }

  @Test
  void leavesOtherAssetTypesAndSettingsWithoutAQueryEntryUnchanged() {
    final ObjectNode stored =
        (ObjectNode)
            JsonUtils.readTree(
                "{\"assetTypeConfigurations\":[{\"assetType\":\"table\",\"searchFields\":"
                    + "[{\"field\":\"queryText\"}]}]}");
    final ObjectNode before = stored.deepCopy();

    assertFalse(QuerySearchSettingsMigration.pointAtSqlText(stored));
    assertEquals(before, stored);
  }

  private static ObjectNode settings(final String searchFields, final String allowedFields) {
    return (ObjectNode)
        JsonUtils.readTree(
            "{\"assetTypeConfigurations\":[{\"assetType\":\"table\",\"searchFields\":[]},"
                + "{\"assetType\":\"query\",\"searchFields\":["
                + searchFields
                + "]}],\"allowedFields\":[{\"entityType\":\"query\",\"fields\":["
                + allowedFields
                + "]}]}");
  }

  private static JsonNode searchFields(final JsonNode settings) {
    return settings.path("assetTypeConfigurations").get(1).path("searchFields");
  }

  private static List<String> values(final JsonNode fields, final String key) {
    return fields.valueStream().map(field -> field.path(key).asText()).toList();
  }
}
