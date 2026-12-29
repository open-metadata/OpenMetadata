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

package org.openmetadata.service.search.lineage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.api.lineage.EsLineageData;
import org.openmetadata.schema.type.EntityReference;

class UpstreamLineageEntriesTest {
  private static final UUID VISIBLE_TABLE = UUID.randomUUID();
  private static final UUID HIDDEN_TABLE = UUID.randomUUID();
  private static final UUID PIPELINE = UUID.randomUUID();

  @Test
  void anEntryFromAnAssetTheCallerCannotViewGoesWithItsColumnsAndSql() {
    List<Map<String, Object>> entries =
        entriesOf(entry(VISIBLE_TABLE, null), entry(HIDDEN_TABLE, null));

    UpstreamLineageEntries.retainViewable(entries, Set.of(VISIBLE_TABLE));

    assertEquals(1, entries.size());
    assertEquals(VISIBLE_TABLE.toString(), fromId(entries.getFirst()));
    assertEquals("select 1", entries.getFirst().get("sqlQuery"));
  }

  @Test
  void aPipelineTheCallerCannotViewGoesWithItsTypeAndTheEdgeIdThatNamesIt() {
    List<Map<String, Object>> entries = entriesOf(entry(VISIBLE_TABLE, PIPELINE));

    UpstreamLineageEntries.retainViewable(entries, Set.of(VISIBLE_TABLE));

    Map<String, Object> kept = entries.getFirst();
    assertFalse(kept.containsKey("pipeline"));
    assertFalse(kept.containsKey("pipelineEntityType"));
    assertFalse(kept.containsKey("docId"));
    assertEquals("select 1", kept.get("sqlQuery"));
    assertTrue(kept.containsKey("columns"));
  }

  @Test
  void aPipelineTheCallerCanViewStays() {
    List<Map<String, Object>> entries = entriesOf(entry(VISIBLE_TABLE, PIPELINE));

    UpstreamLineageEntries.retainViewable(entries, Set.of(VISIBLE_TABLE, PIPELINE));

    assertTrue(entries.getFirst().containsKey("pipeline"));
    assertTrue(entries.getFirst().containsKey("docId"));
  }

  @Test
  void theStoredPipelineIsIdentifiedByTheTypeKeptBesideIt() {
    Map<UUID, EntityReference> references = new LinkedHashMap<>();

    UpstreamLineageEntries.addReferences(entriesOf(entry(VISIBLE_TABLE, PIPELINE)), references);

    assertEquals(Set.of(VISIBLE_TABLE, PIPELINE), references.keySet());
    assertEquals("pipeline", references.get(PIPELINE).getType());
    assertEquals("table", references.get(VISIBLE_TABLE).getType());
  }

  @Test
  void anEntryWhoseUpstreamAssetCannotBeIdentifiedGoes() {
    Map<String, Object> noUpstream = entry(VISIBLE_TABLE, null);
    noUpstream.remove("fromEntity");
    Map<String, Object> noType = entry(VISIBLE_TABLE, null);
    noType.put("fromEntity", new HashMap<>(Map.of("id", VISIBLE_TABLE.toString())));
    List<Map<String, Object>> entries = entriesOf(noUpstream, noType);
    Map<UUID, EntityReference> references = new LinkedHashMap<>();

    UpstreamLineageEntries.addReferences(entries, references);
    UpstreamLineageEntries.retainViewable(entries, Set.of(VISIBLE_TABLE));

    assertTrue(references.isEmpty());
    assertTrue(entries.isEmpty());
  }

  @Test
  void theDocumentKeepsOnlyTheSqlItsKeptEntriesName() {
    Map<String, Object> visible = entry(VISIBLE_TABLE, null);
    visible.put("sqlQueryKey", "1");
    Map<String, Object> hidden = entry(HIDDEN_TABLE, null);
    hidden.put("sqlQueryKey", "2");
    Map<String, Object> document = new HashMap<>();
    document.put("upstreamLineage", new ArrayList<>(List.of(visible, hidden)));
    document.put(
        "lineageSqlQueries", new HashMap<>(Map.of("1", "select visible", "2", "select hidden")));

    UpstreamLineageEntries.retainViewable(document, Set.of(VISIBLE_TABLE));

    assertEquals(1, ((List<?>) document.get("upstreamLineage")).size());
    assertEquals(Map.of("1", "select visible"), document.get("lineageSqlQueries"));
  }

  @Test
  void aDocumentWhoseEntriesAreNotReturnedKeepsNoSql() {
    Map<String, Object> document = new HashMap<>();
    document.put("lineageSqlQueries", new HashMap<>(Map.of("1", "select hidden")));

    UpstreamLineageEntries.retainViewable(document, Set.of(VISIBLE_TABLE));

    assertEquals(Map.of(), document.get("lineageSqlQueries"));
  }

  @Test
  void entriesThatAreNotObjectsAreNotReturned() {
    Map<String, Object> document = new HashMap<>();
    document.put(
        "upstreamLineage", new ArrayList<>(List.of("not an entry", entry(PIPELINE, null))));
    Map<String, Object> malformed = new HashMap<>(Map.of("upstreamLineage", "not a list"));

    assertEquals(1, UpstreamLineageEntries.of(document).size());
    assertEquals(1, ((List<?>) document.get("upstreamLineage")).size());
    assertTrue(UpstreamLineageEntries.of(malformed).isEmpty());
    assertEquals(List.of(), malformed.get("upstreamLineage"));
  }

  @Test
  void edgePipelineResolvesIndexedMapAndEntityReference() {
    EsLineageData mapEdge =
        new EsLineageData()
            .withPipeline(Map.of("id", PIPELINE.toString(), "name", "etl"))
            .withPipelineEntityType("pipeline");
    EsLineageData refEdge =
        new EsLineageData()
            .withPipeline(new EntityReference().withId(PIPELINE).withType("storedProcedure"));

    EntityReference fromMap = UpstreamLineageEntries.edgePipeline(mapEdge);
    EntityReference fromRef = UpstreamLineageEntries.edgePipeline(refEdge);

    assertTrue(UpstreamLineageEntries.isResolvable(fromMap));
    assertEquals(PIPELINE, fromMap.getId());
    assertEquals("pipeline", fromMap.getType());
    assertTrue(UpstreamLineageEntries.isResolvable(fromRef));
    assertEquals(PIPELINE, fromRef.getId());
    assertEquals("storedProcedure", fromRef.getType());
    assertNull(UpstreamLineageEntries.edgePipeline(new EsLineageData()));
  }

  @Test
  void edgePipelineFailsClosedWhenPipelineLacksIdOrType() {
    EsLineageData missingType =
        new EsLineageData().withPipeline(Map.of("id", PIPELINE.toString(), "name", "etl"));
    EsLineageData emptyMap = new EsLineageData().withPipeline(Map.of());
    EsLineageData refMissingId =
        new EsLineageData().withPipeline(new EntityReference().withType("pipeline"));

    EntityReference unresolvableMissingType = UpstreamLineageEntries.edgePipeline(missingType);
    EntityReference unresolvableEmptyMap = UpstreamLineageEntries.edgePipeline(emptyMap);
    EntityReference unresolvableRef = UpstreamLineageEntries.edgePipeline(refMissingId);

    assertNotNull(unresolvableMissingType);
    assertFalse(UpstreamLineageEntries.isResolvable(unresolvableMissingType));
    assertNotNull(unresolvableEmptyMap);
    assertFalse(UpstreamLineageEntries.isResolvable(unresolvableEmptyMap));
    assertNotNull(unresolvableRef);
    assertFalse(UpstreamLineageEntries.isResolvable(unresolvableRef));
  }

  @SafeVarargs
  private static List<Map<String, Object>> entriesOf(Map<String, Object>... entries) {
    Map<String, Object> document = new HashMap<>();
    document.put("upstreamLineage", new ArrayList<>(List.of(entries)));
    return UpstreamLineageEntries.of(document);
  }

  static Map<String, Object> entry(UUID from, UUID pipeline) {
    Map<String, Object> entry = new HashMap<>();
    entry.put(
        "fromEntity",
        new HashMap<>(
            Map.of(
                "id", from.toString(), "type", "table", "fullyQualifiedName", "svc.db.s." + from)));
    entry.put("sqlQuery", "select 1");
    entry.put("columns", new ArrayList<>(List.of(Map.of("fromColumns", List.of("svc.db.s.t.c")))));
    entry.put("docId", "svc.db.s.from--->svc.db.s.to");
    if (pipeline != null) {
      entry.put("pipeline", new HashMap<>(Map.of("id", pipeline.toString(), "name", "etl")));
      entry.put("pipelineEntityType", "pipeline");
      entry.put("docId", "svc.db.s.from--->pipeline:" + pipeline + "--->svc.db.s.to");
    }
    return entry;
  }

  private static String fromId(Map<String, Object> entry) {
    return String.valueOf(((Map<?, ?>) entry.get("fromEntity")).get("id"));
  }
}
