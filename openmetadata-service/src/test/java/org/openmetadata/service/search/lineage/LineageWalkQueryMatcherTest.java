/*
 *  Copyright 2026 Collate.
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

import com.fasterxml.jackson.databind.JsonNode;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.api.lineage.SearchLineageResult;
import org.openmetadata.schema.type.lineage.NodeInformation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.util.FullyQualifiedName;

class LineageWalkQueryMatcherTest {

  private static SearchLineageResult lineageWith(Map<String, String> fqnToDisplayName) {
    Map<String, NodeInformation> nodes = new LinkedHashMap<>();
    fqnToDisplayName.forEach(
        (fqn, displayName) -> {
          Map<String, Object> entity = new LinkedHashMap<>();
          entity.put("fullyQualifiedName", fqn);
          if (displayName != null) {
            entity.put("displayName", displayName);
          }
          nodes.put(fqn, new NodeInformation().withEntity(entity));
        });
    return new SearchLineageResult().withNodes(nodes);
  }

  @Test
  void extractsDirectAndBoolFqnTermFilters() {
    Optional<LineageWalkQueryMatcher.FqnTermFilter> direct =
        LineageWalkQueryMatcher.extractRequiredFqnTerm(
            "{\"query\":{\"term\":{\"fullyQualifiedName\":\"svc.db.orders\"}}}");
    Optional<LineageWalkQueryMatcher.FqnTermFilter> soleInBool =
        LineageWalkQueryMatcher.extractRequiredFqnTerm(
            "{\"query\":{\"bool\":{\"must\":[{\"term\":{\"fullyQualifiedName\":\"svc.db.orders\"}}]}}}");
    Optional<LineageWalkQueryMatcher.FqnTermFilter> combinedInBool =
        LineageWalkQueryMatcher.extractRequiredFqnTerm(
            "{\"query\":{\"bool\":{\"must\":[{\"term\":{\"serviceType\":\"looker\"}},"
                + "{\"term\":{\"fullyQualifiedName\":\"svc.db.orders\"}}]}}}");

    assertEquals(
        Optional.of(new LineageWalkQueryMatcher.FqnTermFilter("svc.db.orders", true)), direct);
    assertEquals(
        Optional.of(new LineageWalkQueryMatcher.FqnTermFilter("svc.db.orders", true)), soleInBool);
    assertEquals(
        Optional.of(new LineageWalkQueryMatcher.FqnTermFilter("svc.db.orders", false)),
        combinedInBool);
  }

  @Test
  void ignoresNonFqnOrInvalidQueryFilters() {
    assertTrue(
        LineageWalkQueryMatcher.extractRequiredFqnTerm(
                "{\"query\":{\"term\":{\"serviceType\":\"looker\"}}}")
            .isEmpty());
    assertTrue(LineageWalkQueryMatcher.extractRequiredFqnTerm("not-json").isEmpty());
    assertTrue(LineageWalkQueryMatcher.extractRequiredFqnTerm(null).isEmpty());
  }

  @Test
  void matchingWalkFqnsMatchesCaseInsensitivelyAndSkipsRoot() {
    SearchLineageResult walk =
        lineageWith(
            Map.of(
                "Svc.Db.Root", "Root",
                "Svc.Db.View_Dim_Countries", "View_Dim_Countries",
                "Svc.Db.Other", "Other"));

    assertEquals(
        Set.of("Svc.Db.View_Dim_Countries"),
        LineageWalkQueryMatcher.matchingWalkFqns(walk, "Svc.Db.Root", "svc.db.view_dim_countries"));
    assertEquals(
        Set.of(), LineageWalkQueryMatcher.matchingWalkFqns(walk, "Svc.Db.Root", "Svc.Db.Root"));
  }

  @Test
  void narrowsNameWildcardSearchInMemoryAndStripsWildcardFromEngineQuery() {
    SearchLineageResult lineage =
        lineageWith(
            new LinkedHashMap<>() {
              {
                put("Prod.DW.View_Dim_Countries", "View_Dim_Countries");
                put("Looker.model.finance_view_dim_countries", "view_dim_countries_entities");
                put("Prod.DW.Orders", "Orders");
              }
            });
    JsonNode inner =
        JsonUtils.readTree(
            """
            {
              "bool": {
                "must": [
                  {
                    "bool": {
                      "should": [
                        {"wildcard": {"fullyQualifiedName": {"value": "*countries_ent*", "case_insensitive": true}}},
                        {"wildcard": {"displayName.keyword": {"value": "*countries_ent*", "case_insensitive": true}}}
                      ],
                      "minimum_should_match": 1
                    }
                  }
                ]
              }
            }
            """);

    LineageWalkQueryMatcher.ScopedQuery scoped =
        LineageWalkQueryMatcher.narrowAggregationToWalk(inner, lineage);

    assertEquals(
        List.of(FullyQualifiedName.buildHash("Looker.model.finance_view_dim_countries")),
        scoped.fqnHashes());
    assertNull(scoped.remainingQuery());
  }

  @Test
  void keepsGraphFilterWhenStrippingNameWildcardClause() {
    SearchLineageResult lineage =
        lineageWith(
            new LinkedHashMap<>() {
              {
                put("Prod.DW.View_Dim_Countries", "View_Dim_Countries");
                put("Prod.DW.Orders", "Orders");
              }
            });
    JsonNode inner =
        JsonUtils.readTree(
            """
            {
              "bool": {
                "must": [
                  {
                    "bool": {
                      "should": [
                        {"wildcard": {"fullyQualifiedName": {"value": "*countries*", "case_insensitive": true}}},
                        {"wildcard": {"displayName.keyword": {"value": "*countries*", "case_insensitive": true}}}
                      ],
                      "minimum_should_match": 1
                    }
                  },
                  {"term": {"serviceType": "BigQuery"}}
                ]
              }
            }
            """);

    LineageWalkQueryMatcher.ScopedQuery scoped =
        LineageWalkQueryMatcher.narrowAggregationToWalk(inner, lineage);

    assertEquals(
        List.of(FullyQualifiedName.buildHash("Prod.DW.View_Dim_Countries")), scoped.fqnHashes());
    assertNotNull(scoped.remainingQuery());
    assertEquals("BigQuery", scoped.remainingQuery().path("term").path("serviceType").asText());
  }

  @Test
  void leavesNonWildcardFilterAggregationsUntouched() {
    SearchLineageResult lineage =
        lineageWith(
            new LinkedHashMap<>() {
              {
                put("Prod.DW.A", "A");
                put("Prod.DW.B", "B");
              }
            });
    JsonNode inner = JsonUtils.readTree("{\"term\":{\"serviceType\":\"Snowflake\"}}");

    LineageWalkQueryMatcher.ScopedQuery scoped =
        LineageWalkQueryMatcher.narrowAggregationToWalk(inner, lineage);

    assertEquals(
        List.of(
            FullyQualifiedName.buildHash("Prod.DW.A"), FullyQualifiedName.buildHash("Prod.DW.B")),
        scoped.fqnHashes());
    assertEquals(inner, scoped.remainingQuery());
  }

  @Test
  void preservesOptionalShouldSemanticsWhenAllMustClausesAreStripped() {
    SearchLineageResult lineage =
        lineageWith(
            new LinkedHashMap<>() {
              {
                put("Prod.DW.Orders", "Orders");
                put("Prod.DW.Customers", "Customers");
              }
            });
    JsonNode inner =
        JsonUtils.readTree(
            """
            {
              "bool": {
                "must": [
                  {"wildcard": {"fullyQualifiedName": {"value": "*orders*", "case_insensitive": true}}}
                ],
                "should": [
                  {"term": {"tier.tagFQN": "Tier.Tier1"}}
                ]
              }
            }
            """);

    LineageWalkQueryMatcher.ScopedQuery scoped =
        LineageWalkQueryMatcher.narrowAggregationToWalk(inner, lineage);

    assertEquals(List.of(FullyQualifiedName.buildHash("Prod.DW.Orders")), scoped.fqnHashes());
    assertNotNull(scoped.remainingQuery());
    assertEquals(0, scoped.remainingQuery().path("bool").path("minimum_should_match").asInt(-1));
  }

  @Test
  void preservesOptionalShouldSemanticsWhenFilterArrayIsEmpty() {
    SearchLineageResult lineage =
        lineageWith(
            new LinkedHashMap<>() {
              {
                put("Prod.DW.Orders", "Orders");
              }
            });
    JsonNode inner =
        JsonUtils.readTree(
            """
            {
              "bool": {
                "must": [
                  {"wildcard": {"fullyQualifiedName": {"value": "*orders*", "case_insensitive": true}}}
                ],
                "filter": [],
                "should": [
                  {"term": {"tier.tagFQN": "Tier.Tier1"}}
                ]
              }
            }
            """);

    LineageWalkQueryMatcher.ScopedQuery scoped =
        LineageWalkQueryMatcher.narrowAggregationToWalk(inner, lineage);

    assertEquals(List.of(FullyQualifiedName.buildHash("Prod.DW.Orders")), scoped.fqnHashes());
    assertNotNull(scoped.remainingQuery());
    assertEquals(0, scoped.remainingQuery().path("bool").path("minimum_should_match").asInt(-1));
  }

  @Test
  void wildcardMatcherHandlesEscapedMetacharactersAndSingleCharWildcards() {
    assertTrue(LineageWalkQueryMatcher.matchesWildcard("View*Dim?Table", "*view\\*dim\\?*", true));
    assertFalse(LineageWalkQueryMatcher.matchesWildcard("ViewXDimYTable", "*view\\*dim\\?*", true));
    assertTrue(LineageWalkQueryMatcher.matchesWildcard("orders_2026", "orders_????", true));
    assertFalse(LineageWalkQueryMatcher.matchesWildcard("orders_26", "orders_????", true));
  }
}
