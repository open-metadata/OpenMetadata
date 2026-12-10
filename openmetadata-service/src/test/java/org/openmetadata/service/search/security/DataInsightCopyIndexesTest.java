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

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.openmetadata.service.search.security.DataInsightCopyIndexes.Reach;

class DataInsightCopyIndexesTest {

  @ParameterizedTest(name = "{0} with cluster alias \"{1}\" reaches {2}")
  @CsvSource(
      delimiter = '|',
      nullValues = "null",
      value = {
        "di-data-assets-*|null|COPY_ONLY",
        "di-data-assets-table|null|COPY_ONLY",
        "DI-DATA-ASSETS-TABLE|null|COPY_ONLY",
        "di-data-assets-table,di-data-assets-topic|null|COPY_ONLY",
        "di-data-assets-testcaseresult|null|COPY_ONLY",
        ".ds-di-data-assets-table-2026.12.10-000001|null|COPY_ONLY",
        "prod-di-data-assets-table|prod|COPY_ONLY",
        ".ds-prod-di-data-assets-table-2026.12.10-000001|prod|COPY_ONLY",
        "di-data-assets-*,-di-data-assets-tag|null|COPY_ONLY",
        "all|null|NONE",
        "prod-all|prod|NONE",
        "table_search_index,dataAsset|null|NONE",
        "table*|null|NONE",
        "null|null|NONE",
        "di-data-assets-*,table_search_index|null|MIXED",
        "*|null|MIXED",
        "prod-*|prod|MIXED",
        "_all|null|MIXED",
        "d*|null|MIXED",
        "*table*|null|MIXED",
        ".ds-*|null|MIXED",
        "?i-data-assets-table|null|MIXED"
      })
  void theReachOfAnIndexExpressionDecidesItsRendering(
      String index, String clusterAlias, Reach expected) {
    assertEquals(expected, DataInsightCopyIndexes.reach(index, clusterAlias));
  }
}
