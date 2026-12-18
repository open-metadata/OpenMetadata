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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.InputStream;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.openmetadata.service.Entity;

/**
 * Guards the static registry in {@link IndexFieldPresence} against drift from the shipped mappings
 * under {@code openmetadata-spec/src/main/resources/elasticsearch/en/}: the live time-series
 * indices it lists really do map no top-level {@code owners} / {@code domains}, and a known index
 * that maps both stays mapped.
 */
class IndexFieldPresenceMappingGuardTest {
  private static final ObjectMapper MAPPER = new ObjectMapper();

  @Test
  void mcpExecutionMapsNeitherTopLevelOwnersNorDomains() throws Exception {
    assertFalse(mapsTopLevel("mcp_execution_index_mapping.json", "owners"), "mcp_execution owners");
    assertFalse(
        mapsTopLevel("mcp_execution_index_mapping.json", "domains"), "mcp_execution domains");
  }

  @Test
  void testCaseResultAndResolutionStatusMapNoOwnersButMapDomains() throws Exception {
    assertFalse(mapsTopLevel("test_case_result_index_mapping.json", "owners"));
    assertFalse(mapsTopLevel("test_case_resolution_status_index_mapping.json", "owners"));
    assertTrue(
        mapsTopLevel("test_case_resolution_status_index_mapping.json", "domains"),
        "test_case_resolution_status maps a top-level domains");
    // test_case_result writes domains dynamically at index time; the static mapping has none, so
    // the registry treats neither as a no-domains index (matches the live read where the dynamic
    // field appears when a test case carries domains).
  }

  @Test
  void tableMapsBothTopLevelOwnersAndDomains() throws Exception {
    assertTrue(mapsTopLevel("table_index_mapping.json", "owners"));
    assertTrue(mapsTopLevel("table_index_mapping.json", "domains"));
  }

  @Test
  void registryListsExactlyTheTypesWithNoTopLevelOwnersOrDomains() {
    // The shipped Entity constants the registry relies on.
    java.util.Set<String> expectedNoOwners =
        java.util.Set.of(
            Entity.MCP_EXECUTION, Entity.TEST_CASE_RESULT, Entity.TEST_CASE_RESOLUTION_STATUS);
    java.util.Set<String> expectedNoDomains = java.util.Set.of(Entity.MCP_EXECUTION);
    for (String type : expectedNoOwners) {
      assertFalse(
          IndexFieldPresence.forEntityTypes(java.util.Set.of(type)).ownersMapped(),
          type + " should be in the no-top-level-owners registry");
    }
    assertFalse(
        IndexFieldPresence.forEntityTypes(java.util.Set.of(Entity.MCP_EXECUTION)).domainsMapped());
    // A control: a regular entity keeps both mapped.
    assertTrue(IndexFieldPresence.forEntityTypes(java.util.Set.of(Entity.TABLE)).ownersMapped());
    assertTrue(IndexFieldPresence.forEntityTypes(java.util.Set.of(Entity.TABLE)).domainsMapped());
  }

  private static boolean mapsTopLevel(String mappingFile, String field) throws Exception {
    try (InputStream in =
        IndexFieldPresenceMappingGuardTest.class.getResourceAsStream(
            "/elasticsearch/en/" + mappingFile)) {
      assertTrue(in != null, "missing mapping resource: " + mappingFile);
      JsonNode root = MAPPER.readTree(in);
      JsonNode properties = root.path("mappings").path("properties");
      Map.Entry<String, JsonNode> found = null;
      for (var entry : properties.properties()) {
        if (entry.getKey().equals(field)) {
          found = entry;
          break;
        }
      }
      return found != null;
    }
  }
}
