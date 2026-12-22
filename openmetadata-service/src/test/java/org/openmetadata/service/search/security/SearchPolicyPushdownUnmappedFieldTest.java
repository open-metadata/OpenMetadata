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

import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.service.search.elasticsearch.queries.ElasticQueryBuilder;
import org.openmetadata.service.search.elasticsearch.queries.ElasticQueryBuilderFactory;
import org.openmetadata.service.search.opensearch.queries.OpenSearchQueryBuilder;
import org.openmetadata.service.search.opensearch.queries.OpenSearchQueryBuilderFactory;
import org.openmetadata.service.search.queries.OMQueryBuilder;
import org.openmetadata.service.search.queries.QueryBuilderFactory;
import org.openmetadata.service.security.listaccess.PolicyPushdown.Bound;
import org.openmetadata.service.security.listaccess.PushdownPlan;
import org.openmetadata.service.security.listaccess.RowPredicate;
import org.openmetadata.service.security.listaccess.RowPredicate.InDomains;
import org.openmetadata.service.security.listaccess.RowPredicate.NoDomain;
import org.openmetadata.service.security.listaccess.RowPredicate.NoOwner;
import org.openmetadata.service.security.listaccess.RowPredicate.OwnedBy;
import org.openmetadata.service.security.listaccess.RowPredicate.TaggedAny;

/**
 * Owner/domain RBAC leaves fail closed ({@code match_none}) on indices whose live mapping lacks the
 * top-level {@code owners} / {@code domains} field (the time-series indices), so the pushed-down
 * filter never leaks every document of such an index — both directly and under {@code Not(...)}.
 */
class SearchPolicyPushdownUnmappedFieldTest {
  private static final UUID CALLER = UUID.fromString("00000000-0000-0000-0000-000000000010");
  private static final String FINANCE = "Finance";

  private static final IndexFieldPresence MCP_EXECUTION = IndexFieldPresence.of(false, false);
  private static final IndexFieldPresence TEST_CASE_RESULT = IndexFieldPresence.of(false, true);

  @Test
  void noOwnerAndNoDomainRenderMatchNoneOnIndexWithoutTheField() {
    for (QueryBuilderFactory factory : factories()) {
      SearchPolicyPushdown pushdown =
          new SearchPolicyPushdown(
              factory, SearchPolicyPushdown.Target.ENTITY_INDEX, MCP_EXECUTION);
      assertMatchNone(pushdown, new NoOwner(), "NoOwner on mcpExecution", factory);
      assertMatchNone(pushdown, new NoDomain(), "NoDomain on mcpExecution", factory);
    }
  }

  @Test
  void ownedByAndInDomainsRenderMatchNoneWhenTheirFieldIsUnmapped() {
    for (QueryBuilderFactory factory : factories()) {
      SearchPolicyPushdown pushdown =
          new SearchPolicyPushdown(
              factory, SearchPolicyPushdown.Target.ENTITY_INDEX, MCP_EXECUTION);
      assertMatchNone(pushdown, new OwnedBy(Set.of(CALLER)), "OwnedBy on mcpExecution", factory);
      assertMatchNone(
          pushdown, new InDomains(Set.of(FINANCE)), "InDomains on mcpExecution", factory);
    }
  }

  @Test
  void orNoDomainAndInDomainsCollapsesToMatchNoneAndIsInexactOnMcpExecution() {
    for (QueryBuilderFactory factory : factories()) {
      SearchPolicyPushdown pushdown =
          new SearchPolicyPushdown(
              factory, SearchPolicyPushdown.Target.ENTITY_INDEX, MCP_EXECUTION);
      PushdownPlan<OMQueryBuilder> plan =
          pushdown.render(
              RowPredicate.or(new NoDomain(), new InDomains(Set.of(FINANCE))), Bound.LOWER_BOUND);
      assertTrue(plan.query().isMatchNone(), json(factory, plan.query()));
      assertFalse(plan.exact(), "An unmapped owner/domain leaf must mark the plan inexact");
    }
  }

  @Test
  void notOfUnmappedOwnerDomainLeafFailsClosedToMatchNone() {
    for (QueryBuilderFactory factory : factories()) {
      SearchPolicyPushdown pushdown =
          new SearchPolicyPushdown(
              factory, SearchPolicyPushdown.Target.ENTITY_INDEX, MCP_EXECUTION);
      assertMatchNone(pushdown, RowPredicate.not(new NoOwner()), "not(NoOwner)", factory);
      assertMatchNone(pushdown, RowPredicate.not(new NoDomain()), "not(NoDomain)", factory);
      assertMatchNone(
          pushdown, RowPredicate.not(new InDomains(Set.of(FINANCE))), "not(InDomains)", factory);
      assertMatchNone(
          pushdown, RowPredicate.not(new OwnedBy(Set.of(CALLER))), "not(OwnedBy)", factory);
    }
  }

  @Test
  void compoundDenyWithAnUnmappedOwnerLeafFailsClosedToMatchNone() {
    // An allow-all policy with a deny of `noOwner() || matchAnyTag('PII')` compiles to
    // Not(Or(NoOwner, TaggedAny)). On an index whose owners field is unmapped, the NoOwner leaf
    // cannot be evaluated, so the negation must fail closed (match_none): rendering only the tag
    // branch and negating it would let an unowned, untagged row through the explicit deny.
    for (QueryBuilderFactory factory : factories()) {
      SearchPolicyPushdown pushdown =
          new SearchPolicyPushdown(
              factory, SearchPolicyPushdown.Target.ENTITY_INDEX, MCP_EXECUTION);
      RowPredicate deny = RowPredicate.or(new NoOwner(), new TaggedAny(Set.of("PII.Sensitive")));
      assertMatchNone(pushdown, RowPredicate.not(deny), "not(or(NoOwner, TaggedAny))", factory);
      assertFalse(
          pushdown.render(RowPredicate.not(deny), Bound.LOWER_BOUND).exact(),
          "A compound deny that reaches an unmapped leaf must mark the plan inexact");
    }
  }

  @Test
  void notOfExactFalseStillMatchesAllEvenWhenUnmapped() {
    for (QueryBuilderFactory factory : factories()) {
      SearchPolicyPushdown pushdown =
          new SearchPolicyPushdown(
              factory, SearchPolicyPushdown.Target.ENTITY_INDEX, MCP_EXECUTION);
      OMQueryBuilder query =
          pushdown.render(RowPredicate.not(RowPredicate.FALSE), Bound.LOWER_BOUND).query();
      assertTrue(
          query.isMatchAll(),
          "not(false) must stay match-all even on an unmapped index: " + json(factory, query));
    }
  }

  @Test
  void testCaseResultFailsClosedForOwnerLeavesButStillRendersNoDomain() {
    for (QueryBuilderFactory factory : factories()) {
      SearchPolicyPushdown pushdown =
          new SearchPolicyPushdown(
              factory, SearchPolicyPushdown.Target.ENTITY_INDEX, TEST_CASE_RESULT);
      assertMatchNone(pushdown, new NoOwner(), "NoOwner on testCaseResult", factory);
      assertMatchNone(pushdown, new OwnedBy(Set.of(CALLER)), "OwnedBy on testCaseResult", factory);
      // domains is mapped (dynamically) on the test-case-result index, so NoDomain renders
      // normally.
      OMQueryBuilder noDomain = pushdown.render(new NoDomain(), Bound.LOWER_BOUND).query();
      assertFalse(
          noDomain.isMatchNone(),
          "NoDomain on testCaseResult must not collapse: " + json(factory, noDomain));
      assertFalse(
          noDomain.isMatchAll(),
          "NoDomain on testCaseResult must not fail open: " + json(factory, noDomain));
    }
  }

  @Test
  void mappedTargetRendersTheExistingShapesUnchanged() {
    for (QueryBuilderFactory factory : factories()) {
      SearchPolicyPushdown pushdown =
          new SearchPolicyPushdown(
              factory, SearchPolicyPushdown.Target.ENTITY_INDEX, IndexFieldPresence.MAPPED);
      String noOwnerJson = json(factory, pushdown.render(new NoOwner(), Bound.LOWER_BOUND).query());
      assertTrue(noOwnerJson.contains("must_not"), noOwnerJson);
      assertTrue(noOwnerJson.contains("owners.id"), noOwnerJson);
      String noDomainJson =
          json(factory, pushdown.render(new NoDomain(), Bound.LOWER_BOUND).query());
      assertTrue(noDomainJson.contains("must_not"), noDomainJson);
      assertTrue(noDomainJson.contains("domains.id"), noDomainJson);
    }
  }

  private static QueryBuilderFactory[] factories() {
    return new QueryBuilderFactory[] {
      new OpenSearchQueryBuilderFactory(), new ElasticQueryBuilderFactory()
    };
  }

  private static void assertMatchNone(
      SearchPolicyPushdown pushdown,
      RowPredicate predicate,
      String label,
      QueryBuilderFactory factory) {
    OMQueryBuilder query = pushdown.render(predicate, Bound.LOWER_BOUND).query();
    assertTrue(query.isMatchNone(), label + " must render match_none: " + json(factory, query));
  }

  private static String json(QueryBuilderFactory factory, OMQueryBuilder query) {
    return query instanceof OpenSearchQueryBuilder os
        ? os.build().toJsonString()
        : ((ElasticQueryBuilder) query).build().toString();
  }
}
