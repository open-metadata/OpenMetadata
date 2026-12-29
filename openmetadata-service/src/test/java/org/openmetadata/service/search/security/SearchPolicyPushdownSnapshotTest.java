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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.service.Entity;
import org.openmetadata.service.search.ReadPolicy;
import org.openmetadata.service.search.SearchPolicyRenderer;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.search.elasticsearch.queries.ElasticQueryBuilder;
import org.openmetadata.service.search.elasticsearch.queries.ElasticQueryBuilderFactory;
import org.openmetadata.service.search.opensearch.queries.OpenSearchQueryBuilder;
import org.openmetadata.service.search.opensearch.queries.OpenSearchQueryBuilderFactory;
import org.openmetadata.service.search.queries.OMQueryBuilder;
import org.openmetadata.service.search.queries.QueryBuilderFactory;
import org.openmetadata.service.search.security.SearchPolicyPushdown.Target;
import org.openmetadata.service.security.listaccess.PolicyPushdown.Bound;
import org.openmetadata.service.security.listaccess.PushdownPlan;
import org.openmetadata.service.security.listaccess.RowPredicate;
import org.openmetadata.service.security.listaccess.RowPredicate.InDomains;
import org.openmetadata.service.security.listaccess.RowPredicate.InResources;
import org.openmetadata.service.security.listaccess.RowPredicate.NoOwner;
import org.openmetadata.service.security.listaccess.RowPredicate.OwnedBy;
import org.openmetadata.service.security.listaccess.RowPredicate.TaggedAny;

/** The snapshot target renders each leaf with the field names the copy uses, on both engines. */
class SearchPolicyPushdownSnapshotTest {
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final UUID CALLER = UUID.fromString("00000000-0000-0000-0000-000000000010");
  private static final RowPredicate DENY_UNOWNED_TABLES =
      RowPredicate.not(
          RowPredicate.and(
              new InResources(Set.of(Entity.TABLE)),
              RowPredicate.not(new OwnedBy(Set.of(CALLER)))));

  private static final String OWNED_BY_CALLER =
      """
      {"nested":{"path":"owners","query":{"term":{"owners.id":\
      {"value":"00000000-0000-0000-0000-000000000010"}}},"ignore_unmapped":true}}""";

  private static final String SCHEMA_GUARD =
      """
      {"terms":{"entityType.keyword":["databaseSchema"]}}""";

  private static final String TIER_TAG =
      """
      {"term":{"tags.tagFQN":{"value":"Tier.Tier1"}}}""";

  private static final String NO_OWNER =
      """
      {"bool":{"must_not":[{"nested":{"path":"owners","query":\
      {"exists":{"field":"owners.id"}},"ignore_unmapped":true}}]}}""";

  private static final String IN_DOMAIN =
      """
      {"bool":{"should":[{"term":{"domains.fullyQualifiedName":{"value":"Finance"}}},\
      {"prefix":{"domains.fullyQualifiedName":{"value":"Finance."}}}]}}""";

  private SearchRepository previousSearchRepository;

  // Resource leaves resolve index names through the static Entity registry, so set it here rather
  // than inherit whatever an earlier test in the same JVM left there (e.g. an unstubbed mock).
  @BeforeEach
  void setUp() {
    previousSearchRepository = Entity.getSearchRepository();
    SearchRepository searchRepository = mock(SearchRepository.class);
    when(searchRepository.getIndexOrAliasName(anyString())).thenAnswer(call -> call.getArgument(0));
    Entity.setSearchRepository(searchRepository);
  }

  @AfterEach
  void tearDown() {
    Entity.setSearchRepository(previousSearchRepository);
  }

  @Test
  void anOwnerLeafMatchesNestedOwnersOnlyWithNoUserDocumentBranch() {
    assertRendersOnBothEngines(new OwnedBy(Set.of(CALLER)), OWNED_BY_CALLER);
  }

  @Test
  void aResourceGuardMatchesTheKeywordTwinOfEntityType() {
    assertRendersOnBothEngines(new InResources(Set.of(Entity.DATABASE_SCHEMA)), SCHEMA_GUARD);
  }

  @Test
  void aTierTagIsReadFromTagsAndPolicyTagsAreNotRead() {
    assertRendersOnBothEngines(new TaggedAny(Set.of("Tier.Tier1")), TIER_TAG);
  }

  @Test
  void anAbsenceOfOwnersLeavesOutTheUserDocumentBranch() {
    assertRendersOnBothEngines(new NoOwner(), NO_OWNER);
  }

  @Test
  void aDomainRuleLeavesOutTheDomainDocumentBranch() {
    assertRendersOnBothEngines(new InDomains(Set.of("Finance")), IN_DOMAIN);
  }

  @Test
  void anUnknownLeafIsExcludedAndMarksThePlanInexact() {
    RowPredicate unknownAllow = DataInsightSnapshotPolicy.evaluateFor(tagged(), Entity.TABLE);
    RowPredicate unknownDeny =
        DataInsightSnapshotPolicy.evaluateFor(RowPredicate.not(tagged()), Entity.TABLE);
    for (QueryBuilderFactory factory : factories()) {
      PushdownPlan<OMQueryBuilder> allow = render(factory, unknownAllow);
      PushdownPlan<OMQueryBuilder> deny = render(factory, unknownDeny);
      assertTrue(allow.query().isMatchNone(), "an allow keeps no row it cannot judge");
      assertTrue(deny.query().isMatchNone(), "a deny drops every row it cannot judge");
      assertFalse(allow.exact());
      assertFalse(deny.exact());
    }
  }

  @Test
  void aSnapshotPolicyRendersEachPartitionOnItsOwnTarget() throws Exception {
    DataInsightSnapshotPolicy.Rewrite rewrite =
        DataInsightSnapshotPolicy.rewrite(DENY_UNOWNED_TABLES);
    ReadPolicy policy = new ReadPolicy(RowPredicate.TRUE, Set.of(), rewrite.exact(), rewrite);
    for (QueryBuilderFactory factory : factories()) {
      JsonNode filter =
          MAPPER.readTree(stripPrefix(json(SearchPolicyRenderer.renderFilter(policy, factory))));
      JsonNode partitions = filter.path("bool").path("should");
      assertEquals(3, partitions.size(), filter.toString());
      String text = filter.toString();
      assertTrue(text.contains("\"entityType.keyword\":[\"table\"]"), text);
      assertTrue(text.contains("owners.id"), text);
      assertTrue(text.contains("\"_index\""), "data-quality documents are guarded by index");
      assertFalse(text.contains("policyTags"), text);
    }
  }

  @Test
  void aSnapshotPolicyKeepsNoRowOfAnExcludedIndex() throws Exception {
    DataInsightSnapshotPolicy.Rewrite rewrite =
        DataInsightSnapshotPolicy.rewrite(DENY_UNOWNED_TABLES)
            .excluding(Set.of(".ds-di-data-assets-table-old", "di-data-assets-older"));
    ReadPolicy policy = new ReadPolicy(RowPredicate.TRUE, Set.of(), rewrite.exact(), rewrite);
    for (QueryBuilderFactory factory : factories()) {
      JsonNode filter =
          MAPPER.readTree(stripPrefix(json(SearchPolicyRenderer.renderFilter(policy, factory))));
      JsonNode excluded = filter.path("bool").path("must_not").path(0).path("terms");
      assertEquals(
          MAPPER.readTree("[\".ds-di-data-assets-table-old\",\"di-data-assets-older\"]"),
          excluded.path("_index"),
          filter.toString());
      assertEquals(
          3, filter.path("bool").path("filter").path(0).path("bool").path("should").size());
    }
  }

  @Test
  void anUnrestrictedSnapshotPolicyAddsNoFilter() {
    ReadPolicy policy =
        new ReadPolicy(
            RowPredicate.TRUE, Set.of(), true, DataInsightSnapshotPolicy.Rewrite.UNRESTRICTED);
    for (QueryBuilderFactory factory : factories()) {
      assertNull(SearchPolicyRenderer.renderFilter(policy, factory));
    }
  }

  @Test
  void aSnapshotPolicyWithNoRowsMatchesNothing() {
    ReadPolicy policy =
        new ReadPolicy(
            RowPredicate.TRUE, Set.of(), true, DataInsightSnapshotPolicy.Rewrite.NO_ROWS);
    for (QueryBuilderFactory factory : factories()) {
      assertTrue(SearchPolicyRenderer.renderFilter(policy, factory).isMatchNone());
    }
  }

  private static RowPredicate tagged() {
    return new TaggedAny(Set.of("PII.Sensitive"));
  }

  private static void assertRendersOnBothEngines(RowPredicate predicate, String expected) {
    for (QueryBuilderFactory factory : factories()) {
      PushdownPlan<OMQueryBuilder> plan = render(factory, predicate);
      assertTrue(plan.exact());
      assertJsonEquals(expected, json(plan.query()), factory.getClass().getSimpleName());
    }
  }

  private static PushdownPlan<OMQueryBuilder> render(
      QueryBuilderFactory factory, RowPredicate predicate) {
    return new SearchPolicyPushdown(factory, Target.DI_SNAPSHOT)
        .render(predicate, Bound.LOWER_BOUND);
  }

  private static QueryBuilderFactory[] factories() {
    return new QueryBuilderFactory[] {
      new OpenSearchQueryBuilderFactory(), new ElasticQueryBuilderFactory()
    };
  }

  private static String json(OMQueryBuilder query) {
    return query instanceof OpenSearchQueryBuilder os
        ? os.build().toJsonString()
        : ((ElasticQueryBuilder) query).build().toString();
  }

  private static void assertJsonEquals(String expected, String actual, String engine) {
    try {
      assertEquals(MAPPER.readTree(expected), MAPPER.readTree(stripPrefix(actual)), engine);
    } catch (JsonProcessingException e) {
      throw new AssertionError(engine + " rendered no JSON: " + actual, e);
    }
  }

  /** The Elasticsearch client prints {@code Query: } before the JSON. */
  private static String stripPrefix(String rendered) {
    int start = rendered.indexOf('{');
    return start < 0 ? rendered : rendered.substring(start);
  }
}
