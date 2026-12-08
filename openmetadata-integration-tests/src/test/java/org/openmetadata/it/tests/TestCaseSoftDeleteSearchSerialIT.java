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
package org.openmetadata.it.tests;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.openmetadata.it.tests.TestCaseSoftDeleteSearchIT.assertIncidentListedOnlyWithDeleted;
import static org.openmetadata.it.tests.TestCaseSoftDeleteSearchIT.assertIncidentListedOnlyWithoutDeleted;
import static org.openmetadata.it.tests.TestCaseSoftDeleteSearchIT.createTestCaseWithIncident;
import static org.openmetadata.it.tests.TestCaseSoftDeleteSearchIT.hardDeleteQuietly;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.openmetadata.it.tests.TestCaseSoftDeleteSearchIT.IncidentFixture;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestTags;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.service.Entity;
import org.openmetadata.service.search.SearchClient;
import org.openmetadata.service.search.SearchRepository;

/**
 * A table soft delete and restore reach only the staged indices whose documents carry the deletion
 * field the script writes.
 *
 * <p>Serial: it registers staged indices for {@code testCase}, {@code testCaseResolutionStatus} and
 * {@code testCaseResult} on the process-wide {@link SearchRepository}, which routes every live write
 * of those types, from any test, to the staged indices until they are unregistered and deleted. The
 * routing has no per-test scope.
 */
@Tag(TestTags.SERIAL)
public class TestCaseSoftDeleteSearchSerialIT {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  @Test
  void tableDeleteAndRestoreReachOnlyCompatibleStagedIndices() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    IncidentFixture fixture = createTestCaseWithIncident(client, "staged_soft_delete");
    SearchRepository repository = Entity.getSearchRepository();
    SearchClient search = repository.getSearchClient();
    Map<String, String> stagedIndices = new LinkedHashMap<>();
    String docId = UUID.randomUUID().toString();
    try {
      for (String entityType :
          List.of(Entity.TEST_CASE, Entity.TEST_CASE_RESOLUTION_STATUS, Entity.TEST_CASE_RESULT)) {
        var mapping = repository.getIndexMapping(entityType);
        String staged = mapping.getIndexName(repository.getClusterAlias()) + "_rebuild_" + docId;
        stagedIndices.put(entityType, staged);
        search.createIndex(staged, repository.readIndexMapping(mapping));
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("id", docId);
        doc.put("table", Map.of("id", fixture.table().getId().toString()));
        // Seed this sentinel on every type so a misrouted incident script cannot silently no-op.
        doc.put("testCase", Map.of("deleted", false));
        if (Entity.TEST_CASE.equals(entityType)) {
          doc.put("deleted", false);
        }
        search.createEntity(staged, docId, MAPPER.writeValueAsString(doc));
        repository.registerStagedIndex(entityType, staged);
      }

      client
          .tables()
          .delete(
              fixture.table().getId().toString(),
              Map.of("hardDelete", "false", "recursive", "true"));
      assertIncidentListedOnlyWithDeleted(client, fixture.testCase().getFullyQualifiedName());
      assertStagedDeletionFlags(search, stagedIndices, docId, true);

      client.tables().restore(fixture.table().getId());
      assertIncidentListedOnlyWithoutDeleted(client, fixture.testCase().getFullyQualifiedName());
      assertStagedDeletionFlags(search, stagedIndices, docId, false);
    } finally {
      stagedIndices.forEach(repository::unregisterStagedIndex);
      try {
        stagedIndices.values().forEach(search::deleteIndex);
      } finally {
        hardDeleteQuietly(client, fixture.database());
      }
    }
  }

  private void assertStagedDeletionFlags(
      SearchClient search, Map<String, String> stagedIndices, String docId, boolean deleted) {
    await("Staged documents preserve their entity-specific deletion fields")
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(
            () -> {
              for (Map.Entry<String, String> staged : stagedIndices.entrySet()) {
                try (var response = search.getDocByID(staged.getValue(), docId)) {
                  assertEquals(200, response.getStatus());
                  JsonNode doc = MAPPER.valueToTree(response.getEntity());
                  if (Entity.TEST_CASE.equals(staged.getKey())) {
                    assertEquals(deleted, doc.path("deleted").asBoolean());
                  } else {
                    assertFalse(doc.has("deleted"), staged.getKey());
                  }
                  assertEquals(
                      Entity.TEST_CASE_RESOLUTION_STATUS.equals(staged.getKey()) && deleted,
                      doc.path("testCase").path("deleted").asBoolean(),
                      staged.getKey());
                }
              }
            });
  }
}
