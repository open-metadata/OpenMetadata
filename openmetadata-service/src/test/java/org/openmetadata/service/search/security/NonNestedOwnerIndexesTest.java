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

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.utils.JsonUtils;

/** Which indexes a read leaves out, from the engines' field capabilities for {@code owners}. */
class NonNestedOwnerIndexesTest {
  private static final String CURRENT = ".ds-di-data-assets-table-2026.12.01-000002";
  private static final String OLDER = ".ds-di-data-assets-table-2026.06.01-000001";
  private static final String LIVE_ALIAS = "test_case_result_search_index";

  @Test
  void anIndexWhoseOwnersIsAnObjectIsLeftOut() {
    Set<String> excluded =
        NonNestedOwnerIndexes.of(
            List.of(CURRENT, OLDER, LIVE_ALIAS),
            Map.of(
                "nested", List.of(CURRENT),
                "object", List.of(OLDER),
                "unmapped", List.of(LIVE_ALIAS)));

    assertEquals(Set.of(OLDER), excluded);
  }

  @Test
  void whenEveryIndexHasTheSameTypeTheEngineListsNoneAndAllAreMeant() {
    assertEquals(
        Set.of(CURRENT, OLDER),
        NonNestedOwnerIndexes.of(List.of(CURRENT, OLDER), Map.of("object", List.of())));
    assertEquals(
        Set.of(), NonNestedOwnerIndexes.of(List.of(CURRENT, OLDER), Map.of("nested", List.of())));
  }

  @Test
  void nestedOrUnmappedOwnersLeaveNothingOut() {
    assertEquals(
        Set.of(),
        NonNestedOwnerIndexes.of(
            List.of(CURRENT, LIVE_ALIAS),
            Map.of("nested", List.of(CURRENT), "unmapped", List.of(LIVE_ALIAS))));
    assertEquals(Set.of(), NonNestedOwnerIndexes.of(List.of(), Map.of()));
  }

  @Test
  void anExpressionIsSplitIntoItsNamesAndPatterns() {
    assertEquals(
        List.of("di-data-assets-*", "-di-data-assets-table"),
        NonNestedOwnerIndexes.expressionParts(" di-data-assets-* , ,-di-data-assets-table"));
  }

  @Test
  void aFieldCapabilitiesResponseIsReadPerType() {
    String response =
        """
        {"indices": ["%s", "%s", "%s"],
         "fields": {"owners": {
           "nested": {"type": "nested", "indices": ["%s"]},
           "object": {"type": "object", "indices": ["%s"]},
           "unmapped": {"type": "unmapped", "indices": ["%s"]}}}}
        """
            .formatted(CURRENT, OLDER, LIVE_ALIAS, CURRENT, OLDER, LIVE_ALIAS);

    assertEquals(Set.of(OLDER), NonNestedOwnerIndexes.fromFieldCaps(JsonUtils.readTree(response)));
    assertEquals(
        Set.of(CURRENT),
        NonNestedOwnerIndexes.fromFieldCaps(
            JsonUtils.readTree(
                """
                {"indices": ["%s"], "fields": {"owners": {"object": {"type": "object"}}}}
                """
                    .formatted(CURRENT))));
  }
}
