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
package org.openmetadata.service.governance.workflows.elements.triggers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.schema.utils.JsonUtils;

class PeriodicBatchFiltersTest {
  private static final String QUERY =
      "{\"query\":{\"bool\":{\"must\":[{\"term\":{\"deleted\":false}}]}}}";

  @Test
  void aQueryStoredAsAStringIsSentToSearchAsItIs() {
    assertEquals(QUERY, PeriodicBatchFilters.filterFor(QUERY, "tag"));
    assertTrue(PeriodicBatchFilters.invalidFilters(QUERY).isEmpty());
  }

  @ParameterizedTest(name = "[{0}] means no filter")
  @NullSource
  @ValueSource(strings = {"", "{}", "\"\"", "  "})
  void blankAndEmptyObjectFiltersMeanNoFilter(String blank) {
    assertNull(PeriodicBatchFilters.filterFor(blank, "tag"), "the filter sent to search");
    assertEquals(List.of(), PeriodicBatchFilters.invalidFilters(blank), "the invalid filters");
  }

  @Test
  void anEntityTypeMapUsesTheTypesQueryThenTheDefault() {
    Map<String, String> filters =
        Map.of("table", QUERY, "default", "{\"query\":{\"match_all\":{}}}");

    assertEquals(QUERY, PeriodicBatchFilters.filterFor(filters, "table"));
    assertEquals("{\"query\":{\"match_all\":{}}}", PeriodicBatchFilters.filterFor(filters, "tag"));
    assertNull(PeriodicBatchFilters.filterFor(Map.of("table", "{}"), "table"));
  }

  @Test
  void anEntityTypeSetToAnEmptyObjectRunsUnfilteredDespiteTheDefault() {
    assertNull(
        PeriodicBatchFilters.filterFor(Map.of("table", "{}", "default", QUERY), "table"),
        "\"{}\" for the type means no filter, not the default");
    assertEquals(
        QUERY,
        PeriodicBatchFilters.filterFor(Map.of("table", "", "default", QUERY), "table"),
        "an empty value for the type falls back to the default");
  }

  @Test
  void anEntityTypeMapStoredAsAStringIsReadAsTheMapNotSentAsAQuery() {
    String stored = "{\"table\":\"%s\"}".formatted(QUERY.replace("\"", "\\\""));

    assertEquals(QUERY, PeriodicBatchFilters.filterFor(stored, "table"));
    assertNull(PeriodicBatchFilters.filterFor(stored, "dashboard"));
    assertTrue(PeriodicBatchFilters.invalidFilters(stored).isEmpty());
  }

  @Test
  void aFilterThatIsNotASearchQueryIsReported() {
    assertEquals(List.of("filters"), PeriodicBatchFilters.invalidFilters("not json"));
    assertEquals(
        List.of("filters.table"),
        PeriodicBatchFilters.invalidFilters(Map.of("table", "fullyQualifiedName:a.b")));
    assertEquals(
        List.of("filters.table"),
        PeriodicBatchFilters.invalidFilters(
            Map.of("table", "{\"and\":[{\"!!\":{\"var\":\"description\"}}]}")));
    assertEquals(
        List.of("filters.default"),
        PeriodicBatchFilters.invalidFilters("{\"default\":\"not json\"}"));
  }

  @Test
  void aFilterThatIsNeitherTextNorAnObjectIsReportedAndRunsUnfiltered() {
    List<String> filters = List.of("tag");
    assertEquals(List.of("filters"), PeriodicBatchFilters.invalidFilters(filters));
    assertNull(PeriodicBatchFilters.filterFor(filters, "tag"));
  }

  @Test
  void aStringifiedMapForTheQueryEntityTypeIsReadAsTheMap() {
    String matchAll = "{\"query\":{\"match_all\":{}}}";
    String stored = JsonUtils.pojoToJson(Map.of("query", matchAll));
    assertEquals(matchAll, PeriodicBatchFilters.filterFor(stored, "query"));
    assertTrue(PeriodicBatchFilters.invalidFilters(stored).isEmpty());
    assertEquals(
        List.of("filters.query"), PeriodicBatchFilters.invalidFilters("{\"query\":\"text\"}"));
  }
}
