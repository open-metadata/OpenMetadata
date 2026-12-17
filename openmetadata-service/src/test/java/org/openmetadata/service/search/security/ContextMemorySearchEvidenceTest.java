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
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

class ContextMemorySearchEvidenceTest {
  private static final SubjectContext READER =
      new SubjectContext(new User().withName("reader"), null);

  @Test
  void projectedMemoryReferencesAreHandledInBothOrdinaryAndTopHits() {
    final Response searchPage =
        Response.ok(
                """
                {
                  "hits": {"hits": [
                    {"_index": "catalog_context_memory_search_index",
                     "_source": {"relatedEntities": [{"name": "a projected reference"}]}},
                    {"_source": {"entityType": "page",
                     "relatedEntities": [{"name": "a page reference"}]}}
                  ]},
                  "aggregations": {"recent": {"hits": {"hits": [
                    {"_source": {"entityType": "contextMemory",
                     "relatedEntities": [{"name": "another projected reference"}]}}
                  ]}}}
                }
                """)
            .build();

    final String result =
        ContextMemorySearchEvidence.redact(searchPage, READER).getEntity().toString();

    assertFalse(result.contains("projected reference"));
    assertEquals(
        "a page reference",
        JsonUtils.readTree(result).at("/hits/hits/1/_source/relatedEntities/0/name").asText());
    assertSame(searchPage, ContextMemorySearchEvidence.redact(searchPage, null));
  }

  @Test
  void vectorHitsUseTheSameProjection() {
    final Map<String, Object> memory = new LinkedHashMap<>();
    memory.put("entityType", Entity.CONTEXT_MEMORY);
    memory.put("relatedEntities", List.of(Map.of("type", Entity.QUERY, "name", "example")));

    ContextMemorySearchEvidence.redactVectorHits(List.of(memory), READER, false);

    assertEquals(List.of(Map.of("type", Entity.QUERY)), memory.get("relatedEntities"));
  }
}
