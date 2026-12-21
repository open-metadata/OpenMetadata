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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;

import jakarta.ws.rs.core.Response;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.EntityHierarchy;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

class ContextMemorySearchEvidenceTest {
  private static final SubjectContext READER =
      new SubjectContext(new User().withName("reader").withEmail("reader@example.test"), null);
  private final ContextMemorySearchEvidence memoryEvidence =
      new ContextMemorySearchEvidence((context, references) -> Set.of());

  @Test
  void projectedMemoryReferencesAreHandledInBothOrdinaryAndTopHits() {
    final Response searchPage =
        Response.ok(
                """
                {
                  "hits": {"hits": [
                    {"_index": "catalog_context_memory_search_index_rebuild_1797500000000",
                     "_source": {"relatedEntities": [{"name": "a projected reference"}]}},
                    {"_source": {"entityType": "page",
                     "relatedEntities": [{"name": "a page reference"}]}}
                  ]},
                  "aggregations": {"recent": {"hits": {"hits": [
                    {"_index": "catalog_context_memory_search_index_rebuild_1797500000000", "_source": {
                     "relatedEntities": [{"name": "another projected reference"}]}}
                  ]}}}
                }
                """)
            .build();

    final String result = (String) memoryEvidence.redact(searchPage, READER).getEntity();

    assertFalse(result.contains("projected reference"));
    assertEquals(
        "a page reference",
        JsonUtils.readTree(result).at("/hits/hits/1/_source/relatedEntities/0/name").asText());
    assertSame(searchPage, memoryEvidence.redact(searchPage, null));
  }

  @Test
  void hierarchyResponsesRetainTheirTypedEntity() {
    final Response page = Response.ok(List.of(new EntityHierarchy().withName("finance"))).build();

    assertSame(page, memoryEvidence.redact(page, READER));
  }

  @Test
  void nestedEvidenceHitsKeepOnlyIdentityFields() {
    final Response page =
        Response.ok(
                """
                {"hits":{"hits":[{"inner_hits":{"evidence":{"hits":{"hits":[
                  {"_index":"catalog_context_memory_search_index",
                   "_nested":{"field":"relatedEntities"},
                   "_source":{"type":"query","name":"reference details"},
                   "fields":{"name":["reference details"]},"sort":["reference details"]}
                ]}}}}]}}
                """)
            .build();

    final var result =
        JsonUtils.readTree(memoryEvidence.redact(page, READER).getEntity().toString());
    final var hit = result.at("/hits/hits/0/inner_hits/evidence/hits/hits/0");

    assertEquals(JsonUtils.readTree("{\"type\":\"query\"}"), hit.path("_source"));
    assertFalse(hit.has("fields"));
    assertFalse(hit.has("sort"));
  }

  @Test
  void vectorHitsUseTheSameProjection() {
    final Map<String, Object> memory = new LinkedHashMap<>();
    memory.put("entityType", Entity.CONTEXT_MEMORY);
    memory.put(
        "relatedEntities",
        List.of(
            Map.of("type", Entity.QUERY, "name", "projected reference"),
            Map.of("type", Entity.QUERY, "id", "invalid-id", "name", "malformed reference")));

    memoryEvidence.redactVectorHits(List.of(memory), READER, false);

    assertEquals(
        List.of(Map.of("type", Entity.QUERY), Map.of("type", Entity.QUERY, "id", "invalid-id")),
        memory.get("relatedEntities"));
  }

  @Test
  void aVectorPageKeepsDetailsOnlyForEvidenceThePolicyAllows() {
    final UUID allowed = UUID.randomUUID();
    final String denied = UUID.randomUUID().toString();
    final var evidence = new ContextMemorySearchEvidence((context, references) -> Set.of(allowed));
    final Map<String, String> sharedReference =
        Map.of("id", allowed.toString(), "type", Entity.QUERY, "name", "shared query");
    final Map<String, Object> memory = new LinkedHashMap<>();
    memory.put("entityType", Entity.CONTEXT_MEMORY);
    memory.put(
        "relatedEntities",
        List.of(
            sharedReference,
            Map.of("id", denied, "type", Entity.QUERY, "name", "restricted query")));

    evidence.redactVectorHits(List.of(memory), READER, false);

    assertEquals(
        List.of(sharedReference, Map.of("id", denied, "type", Entity.QUERY)),
        memory.get("relatedEntities"));
  }
}
