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
package org.openmetadata.it.tests.search.scale;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

/** The expected strings are what the UI's own builders produce for the same input. */
class LineageUiRequestsTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  @Test
  void quickFilterIsOneMustClauseOfOrTerms() {
    assertThat(LineageUiRequests.quickFilter("serviceType", "Looker", "BigQuery"))
        .isEqualTo(
            "{\"query\":{\"bool\":{\"must\":[{\"bool\":{\"should\":[{\"term\":{\"serviceType\":\"Looker\"}},{\"term\":{\"serviceType\":\"BigQuery\"}}]}}]}}}");
  }

  @Test
  void searchQueryLowercasesAndEscapesWildcardCharacters() throws Exception {
    final JsonNode query = MAPPER.readTree(LineageUiRequests.searchQuery("Rpt*Weird?\\", null));
    final JsonNode should = query.at("/query/bool/must/0/bool/should");
    assertThat(should).hasSize(2);
    assertThat(should.at("/0/wildcard/fullyQualifiedName/value").asText())
        .isEqualTo("*rpt\\*weird\\?\\\\*");
    assertThat(should.at("/1/wildcard/displayName.keyword/case_insensitive").asBoolean()).isTrue();
    assertThat(query.at("/query/bool/must/0/bool/minimum_should_match").asInt()).isEqualTo(1);
  }

  @Test
  void searchQueryNestsTheGraphFilterAsASecondMustClause() throws Exception {
    final String looker = LineageUiRequests.quickFilter("serviceType", "Looker");
    final JsonNode query = MAPPER.readTree(LineageUiRequests.searchQuery("view", looker));
    assertThat(query.at("/query/bool/must")).hasSize(2);
    assertThat(query.at("/query/bool/must/1")).isEqualTo(MAPPER.readTree(looker).path("query"));
  }

  @Test
  void revealFilterAddsTheFqnTermAfterTheGraphFilter() throws Exception {
    final String looker = LineageUiRequests.quickFilter("serviceType", "Looker");
    final JsonNode must =
        MAPPER.readTree(LineageUiRequests.revealFilter(looker, "a.b.c")).at("/query/bool/must");
    assertThat(must).hasSize(2);
    assertThat(must.at("/1/term/fullyQualifiedName").asText()).isEqualTo("a.b.c");
    assertThat(
            MAPPER.readTree(LineageUiRequests.revealFilter(null, "a.b.c")).at("/query/bool/must"))
        .hasSize(1);
  }

  @Test
  void combineMergesMustClausesAndDomainScopeMatchesSubdomains() throws Exception {
    final String combined =
        LineageUiRequests.combine(
            LineageUiRequests.quickFilter("serviceType", "Looker"),
            LineageUiRequests.domainScope("Finance"));
    final JsonNode must = MAPPER.readTree(combined).at("/query/bool/must");
    assertThat(must).hasSize(2);
    assertThat(must.at("/1/bool/should/1/prefix/domains.fullyQualifiedName").asText())
        .isEqualTo("Finance.");
  }

  @Test
  void optionsWrapTheTypedValueAndSearchAsksForTwentyTopHits() throws Exception {
    final JsonNode options =
        MAPPER.readTree(
            LineageUiRequests.options("r", "table", 1, 1, "serviceType", "look", null).body());
    assertThat(options.at("/aggregation/fieldValue").asText()).isEqualTo(".*look.*");
    assertThat(options.at("/aggregation/size").asInt()).isEqualTo(10);
    assertThat(
            MAPPER
                .readTree(
                    LineageUiRequests.options("r", "table", 1, 1, "serviceType", null, null).body())
                .at("/aggregation/fieldValue")
                .asText())
        .isEqualTo(".*");
    final JsonNode search =
        MAPPER.readTree(LineageUiRequests.search("r", "table", 3, 3, "x", null).body());
    assertThat(search.at("/aggregation/size").asInt()).isEqualTo(20);
    assertThat(search.at("/aggregation/topHits/size").asInt()).isEqualTo(1);
    assertThat(search.at("/downstreamDepth").asInt()).isEqualTo(3);
  }

  @Test
  void loadMorePagesOneSideWithParentAndOffset() {
    final LineageUiRequests.Request request =
        LineageUiRequests.page("root", "table", 0, 1, 50, "{}", 100, "root", "Downstream");
    assertThat(request.path()).isEqualTo("/v1/lineage/getLineage/Downstream");
    assertThat(request.query())
        .containsEntry("from", "100")
        .containsEntry("parent_fqn", "root")
        .containsEntry("includeDeleted", "false")
        .containsEntry("size", "50");
    assertThat(LineageUiRequests.graph("root", "table", 1, 1, 50, null).query())
        .doesNotContainKeys("from", "parent_fqn", "query_filter");
  }
}
