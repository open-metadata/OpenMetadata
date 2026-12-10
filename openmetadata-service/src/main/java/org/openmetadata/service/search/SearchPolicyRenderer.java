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
package org.openmetadata.service.search;

import java.util.List;
import java.util.Objects;
import org.openmetadata.service.search.queries.OMQueryBuilder;
import org.openmetadata.service.search.queries.QueryBuilderFactory;
import org.openmetadata.service.search.security.SearchPolicyPushdown;
import org.openmetadata.service.security.listaccess.PolicyPushdown;
import org.openmetadata.service.security.listaccess.PushdownPlan;
import org.openmetadata.service.security.listaccess.RowPredicate;

/**
 * Shared engine-neutral renderer translating a {@link ReadPolicy} into an {@link OMQueryBuilder}
 * filter clause once for both Elasticsearch and OpenSearch adapters.
 */
public final class SearchPolicyRenderer {
  private SearchPolicyRenderer() {}

  /**
   * Renders {@code policy.rows()} into an {@link OMQueryBuilder} filter clause, or {@code null}
   * when {@code policy.rows()} is unconditionally {@link RowPredicate#TRUE}. Fails closed to {@code
   * match_none} when rendering unexpectedly produces null.
   */
  public static OMQueryBuilder renderFilter(
      ReadPolicy policy, QueryBuilderFactory queryBuilderFactory) {
    Objects.requireNonNull(policy, "policy");
    Objects.requireNonNull(queryBuilderFactory, "queryBuilderFactory");
    RowPredicate rows = policy.rows();
    OMQueryBuilder filter;
    if (rows instanceof RowPredicate.Const c && c.value()) {
      filter = null;
    } else if (rows instanceof RowPredicate.Const) {
      filter = queryBuilderFactory.matchNoneQuery();
    } else {
      SearchPolicyPushdown pushdown = new SearchPolicyPushdown(queryBuilderFactory);
      PushdownPlan<OMQueryBuilder> plan = pushdown.render(rows, PolicyPushdown.Bound.LOWER_BOUND);
      filter =
          plan != null && plan.query() != null
              ? plan.query()
              : queryBuilderFactory.matchNoneQuery();
    }
    return filter;
  }

  /** Combines {@code baseQuery} with the rendered {@code policy} filter clause. */
  public static OMQueryBuilder applyPolicy(
      OMQueryBuilder baseQuery, ReadPolicy policy, QueryBuilderFactory queryBuilderFactory) {
    OMQueryBuilder policyFilter = renderFilter(policy, queryBuilderFactory);
    OMQueryBuilder combined;
    if (policyFilter == null) {
      combined = baseQuery;
    } else if (baseQuery == null) {
      combined = policyFilter;
    } else {
      combined =
          queryBuilderFactory.boolQuery().must(List.of(baseQuery)).filter(List.of(policyFilter));
    }
    return combined;
  }
}
