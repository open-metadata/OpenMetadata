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
package org.openmetadata.service.search.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.openmetadata.service.search.security.DataInsightCopyIndexes.Reach;

class DataInsightCopyIndexesTest {
  private static final Set<String> LIVE_NAMES =
      Set.of(
          "table",
          "table_search_index",
          "dataAsset",
          "all",
          "testCaseResult",
          "di-data-assets-testcaseresult");

  @ParameterizedTest(name = "\"{0}\" with cluster alias \"{1}\" is {2}")
  @CsvSource(
      delimiter = '|',
      nullValues = "null",
      emptyValue = "",
      value = {
        // Live names the server manages, plain and cluster-prefixed
        "table_search_index|null|NONE",
        "table|null|NONE",
        "table_search_index,dataAsset|null|NONE",
        "all|null|NONE",
        "table_search_index|om|NONE",
        "om_table_search_index|om|NONE",
        "dataAsset|om|NONE",
        // The copy's own names and patterns, plain and cluster-prefixed
        "di-data-assets-*|null|COPY_ONLY",
        "di-data-assets-table|null|COPY_ONLY",
        "di-data-assets-table,di-data-assets-topic|null|COPY_ONLY",
        "di-data-assets-testcaseresult|null|COPY_ONLY",
        "di-data-assets-*,-di-data-assets-tag|null|COPY_ONLY",
        "di-data-assets-table|om|COPY_ONLY",
        "om-di-data-assets-table|om|COPY_ONLY",
        "om-di-data-assets-*|om|COPY_ONLY",
        // The copy with live indexes, or no names at all, which reaches every index
        "di-data-assets-*,table_search_index|null|MIXED",
        "*|null|MIXED",
        "**|om|MIXED",
        "_all|null|MIXED",
        ",|null|MIXED",
        ",,|null|MIXED",
        " , |om|MIXED",
        "''|null|MIXED",
        "null|null|MIXED",
        "-table_search_index|null|MIXED",
        // Date math
        "<di-data-assets-table>|null|UNRECOGNISED",
        "<di-data-assets-*>|null|UNRECOGNISED",
        "<.ds-di-data-assets-table-*>|null|UNRECOGNISED",
        "<di-data-assets-table-{now/d}>|om|UNRECOGNISED",
        "<table_search_index>|null|UNRECOGNISED",
        // Backing indexes, with a real date and generation, and OpenSearch's shape
        ".ds-di-data-assets-table-2026.12.10-000001|null|UNRECOGNISED",
        ".ds-d*-table-2026.12.10-000001|null|UNRECOGNISED",
        ".ds-*-2026.12.10-000001|null|UNRECOGNISED",
        ".ds-*-000002|null|UNRECOGNISED",
        ".ds-di-data-assets-table-000001|null|UNRECOGNISED",
        ".ds-om-di-data-assets-table-000001|om|UNRECOGNISED",
        // Cluster-qualified names
        "*:di-data-assets-table|null|UNRECOGNISED",
        "remote:table_search_index|null|UNRECOGNISED",
        "*:di-data-assets-table|om|UNRECOGNISED",
        // Wildcards outside the copy's prefix
        "d*|null|UNRECOGNISED",
        "*table*|null|UNRECOGNISED",
        "?i-data-assets-table|null|UNRECOGNISED",
        "table*|null|UNRECOGNISED",
        "*-di-data-assets-*|om|UNRECOGNISED",
        // Names the server does not manage
        "unknown_index|null|UNRECOGNISED",
        "DI-DATA-ASSETS-TABLE|null|UNRECOGNISED",
        "x-di-data-assets-table|null|UNRECOGNISED",
        "other-di-data-assets-table|om|UNRECOGNISED",
        "om_di-data-assets-testcaseresult|om|UNRECOGNISED",
        "table_search_index,<di-data-assets-table>|null|UNRECOGNISED",
        "di-data-assets-*,-<x>|null|UNRECOGNISED"
      })
  void anExpressionIsClassifiedByTheNamesTheServerManages(
      String index, String clusterAlias, Reach expected) {
    assertEquals(expected, DataInsightCopyIndexes.reach(index, clusterAlias, LIVE_NAMES));
  }

  @Test
  void anExpressionLongerThanTheBoundIsNotClassified() {
    String longList = String.join(",", Collections.nCopies(400, "table_search_index"));

    assertEquals(Reach.UNRECOGNISED, DataInsightCopyIndexes.reach(longList, null, LIVE_NAMES));
  }

  @Test
  void manyWildcardPatternsAreClassifiedQuickly() {
    int bound = DataInsightCopyIndexes.MAX_EXPRESSION_LENGTH;
    List<String> patterns =
        List.of(
            "*".repeat(bound - 2) + "zz",
            "*a".repeat((bound - 2) / 2) + "zz",
            "di-data-assets-" + "*a".repeat((bound - 20) / 2) + "zz",
            ".ds-" + "*?".repeat((bound - 6) / 2) + "zz",
            "*,".repeat(bound / 2));

    assertTimeoutPreemptively(
        Duration.ofMillis(100),
        () -> patterns.forEach(pattern -> DataInsightCopyIndexes.reach(pattern, "om", LIVE_NAMES)));
  }
}
