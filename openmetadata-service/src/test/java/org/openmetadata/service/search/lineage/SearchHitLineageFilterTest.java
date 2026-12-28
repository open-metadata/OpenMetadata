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
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.search.SearchAccessDecision;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.ViewPermissionFilter;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

class SearchHitLineageFilterTest {
  private static final UUID VISIBLE_TABLE = UUID.randomUUID();
  private static final UUID HIDDEN_TABLE = UUID.randomUUID();
  private static final UUID HIDDEN_PIPELINE = UUID.randomUUID();
  private static final UUID INNER_HIDDEN_TABLE = UUID.randomUUID();
  private static final UUID AGGREGATED_HIDDEN_TABLE = UUID.randomUUID();

  @Test
  void onlyACallerWhoseSearchReadsAreFilteredHasItsLineageFiltered() {
    assertTrue(SearchHitLineageFilter.isFiltered(subject(false, false), enforced()));
    assertTrue(SearchHitLineageFilter.isFiltered(subject(false, true), enforced()));
    assertFalse(SearchHitLineageFilter.isFiltered(subject(true, false), enforced()));
    assertFalse(
        SearchHitLineageFilter.isFiltered(
            subject(false, false), SearchAccessDecision.NOT_ENFORCED));
    assertFalse(SearchHitLineageFilter.isFiltered(null, enforced()));
  }

  @Test
  void anAdminsResponseIsReturnedAsItIs() {
    Response response = Response.ok(page()).build();

    Response result =
        SearchHitLineageFilter.filter(
            response,
            mock(Authorizer.class),
            mock(SecurityContext.class),
            subject(true, false),
            enforced());

    assertSame(response, result);
  }

  @Test
  void aFilteredCallerGetsOnlyTheEntriesAndPipelinesItCanViewDecidedInOneBatch() {
    List<List<EntityReference>> batches = new ArrayList<>();

    Response result =
        filterWith(Set.of(VISIBLE_TABLE), batches).filter(Response.ok(page()).build(), null);

    JsonNode root = JsonUtils.readTree((String) result.getEntity());
    JsonNode entries = root.at("/hits/hits/0/_source/upstreamLineage");
    assertEquals(1, entries.size());
    assertEquals(VISIBLE_TABLE.toString(), entries.at("/0/fromEntity/id").asText());
    assertFalse(entries.get(0).has("pipeline"));
    assertFalse(entries.get(0).has("pipelineEntityType"));
    assertEquals("select 1", entries.at("/0/sqlQuery").asText());
    assertEquals(
        "{\"1\":\"select visible\"}", root.at("/hits/hits/0/_source/lineageSqlQueries").toString());
    assertEquals(
        0, root.at("/hits/hits/0/inner_hits/columns/hits/hits/0/_source/upstreamLineage").size());
    assertEquals(0, root.at("/aggregations/top/hits/hits/0/_source/upstreamLineage").size());
    assertFalse(root.toString().contains(HIDDEN_TABLE.toString()));
    assertFalse(root.toString().contains(HIDDEN_PIPELINE.toString()));
    assertEquals(1, batches.size());
    assertEquals(
        Set.of(
            VISIBLE_TABLE,
            HIDDEN_TABLE,
            HIDDEN_PIPELINE,
            INNER_HIDDEN_TABLE,
            AGGREGATED_HIDDEN_TABLE),
        batches.getFirst().stream().map(EntityReference::getId).collect(Collectors.toSet()));
  }

  /** An aggregate response returns documents only as bucket top hits, which follow the rule. */
  @Test
  void anAggregationsBucketTopHitsKeepOnlyTheEntriesAndSqlTheCallerCanView() {
    Map<String, Object> kept = UpstreamLineageEntriesTest.entry(VISIBLE_TABLE, null);
    kept.put("sqlQueryKey", "1");
    Map<String, Object> dropped = UpstreamLineageEntriesTest.entry(HIDDEN_TABLE, null);
    dropped.put("sqlQueryKey", "2");
    Map<String, Object> topHits =
        Map.of(
            "hits",
            Map.of(
                "hits",
                List.of(
                    Map.of(
                        "_source",
                        Map.of(
                            "upstreamLineage",
                            List.of(kept, dropped),
                            "lineageSqlQueries",
                            Map.of("1", "select visible", "2", "select hidden"))))));
    String body =
        JsonUtils.pojoToJson(
            Map.of(
                "aggregations",
                Map.of(
                    "sterms#fullyQualifiedName",
                    Map.of(
                        "buckets",
                        List.of(
                            Map.of("key", "target", "doc_count", 1, "top_hits#top", topHits))))));

    Response result =
        filterWith(Set.of(VISIBLE_TABLE), new ArrayList<>())
            .filter(Response.ok(body).build(), null);

    JsonNode source =
        JsonUtils.readTree((String) result.getEntity())
            .at(
                "/aggregations/sterms#fullyQualifiedName/buckets/0/top_hits#top/hits/hits/0/_source");
    assertEquals(1, source.path("upstreamLineage").size());
    assertEquals(VISIBLE_TABLE.toString(), source.at("/upstreamLineage/0/fromEntity/id").asText());
    assertEquals("{\"1\":\"select visible\"}", source.path("lineageSqlQueries").toString());
  }

  @Test
  void aResponseObjectIsFilteredLikeItsJson() {
    Object body = JsonUtils.readValue(page(), Map.class);

    Response result =
        filterWith(Set.of(VISIBLE_TABLE), new ArrayList<>())
            .filter(Response.ok(body).build(), null);

    JsonNode root = JsonUtils.valueToTree(result.getEntity());
    assertEquals(1, root.at("/hits/hits/0/_source/upstreamLineage").size());
  }

  @Test
  void aHitWhoseEntriesAreNotReturnedLosesItsSql() {
    String body =
        "{\"hits\":{\"hits\":[{\"_source\":{\"lineageSqlQueries\":{\"1\":\"select hidden\"}}}]}}";

    Response result =
        filterWith(Set.of(), new ArrayList<>()).filter(Response.ok(body).build(), null);

    JsonNode root = JsonUtils.readTree((String) result.getEntity());
    assertEquals(0, root.at("/hits/hits/0/_source/lineageSqlQueries").size());
  }

  @Test
  void aResponseWithoutLineageOrNotOkIsReturnedAsItIs() {
    SearchHitLineageFilter filter = filterWith(Set.of(), new ArrayList<>());
    Response noLineage =
        Response.ok("{\"hits\":{\"hits\":[{\"_source\":{\"name\":\"t\"}}]}}").build();
    Response failed = Response.status(500).entity(page()).build();

    assertSame(noLineage, filter.filter(noLineage, null));
    assertSame(failed, filter.filter(failed, null));
  }

  private static SearchHitLineageFilter filterWith(
      Set<UUID> viewable, List<List<EntityReference>> batches) {
    ViewPermissionFilter decisions = mock(ViewPermissionFilter.class);
    when(decisions.viewableIds(any(), anyList()))
        .thenAnswer(
            call -> {
              List<EntityReference> references = call.getArgument(1);
              batches.add(List.copyOf(references));
              return viewable;
            });
    return new SearchHitLineageFilter(new SearchLineagePermissionFilter(decisions));
  }

  private static SearchAccessDecision enforced() {
    return SearchAccessDecision.ENFORCED;
  }

  private static SubjectContext subject(boolean admin, boolean bot) {
    return new SubjectContext(
        new User().withId(UUID.randomUUID()).withName("u").withIsAdmin(admin).withIsBot(bot), null);
  }

  /** One hit with a kept and a dropped edge, an inner hit and an aggregation hit. */
  private static String page() {
    Map<String, Object> kept = UpstreamLineageEntriesTest.entry(VISIBLE_TABLE, HIDDEN_PIPELINE);
    kept.put("sqlQueryKey", "1");
    Map<String, Object> dropped = UpstreamLineageEntriesTest.entry(HIDDEN_TABLE, null);
    dropped.put("sqlQueryKey", "2");
    Map<String, Object> hit =
        Map.of(
            "_source",
            Map.of(
                "name",
                "target",
                "upstreamLineage",
                List.of(kept, dropped),
                "lineageSqlQueries",
                Map.of("1", "select visible", "2", "select hidden")),
            "inner_hits",
            Map.of("columns", hitsOf(INNER_HIDDEN_TABLE)));
    return JsonUtils.pojoToJson(
        Map.of(
            "hits",
            Map.of("hits", List.of(hit)),
            "aggregations",
            Map.of("top", hitsOf(AGGREGATED_HIDDEN_TABLE))));
  }

  private static Map<String, Object> hitsOf(UUID upstream) {
    return Map.of(
        "hits",
        Map.of(
            "hits",
            List.of(
                Map.of(
                    "_source",
                    Map.of(
                        "upstreamLineage",
                        List.of(UpstreamLineageEntriesTest.entry(upstream, null)))))));
  }
}
