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

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.service.search.ReadPolicy;
import org.openmetadata.service.search.SearchPolicyRenderer;
import org.openmetadata.service.search.elasticsearch.queries.ElasticQueryBuilderFactory;
import org.openmetadata.service.search.opensearch.queries.OpenSearchQueryBuilderFactory;
import org.openmetadata.service.search.queries.OMQueryBuilder;
import org.openmetadata.service.search.queries.QueryBuilderFactory;
import org.openmetadata.service.security.listaccess.RowPredicate;
import org.openmetadata.service.security.listaccess.RowPredicate.InDomains;
import org.openmetadata.service.security.listaccess.RowPredicate.NoDomain;

/**
 * The engine-neutral renderer fails an unmapped-target read closed: a {@link ReadPolicy} whose
 * {@link IndexFieldPresence} marks the index without top-level owners/domains renders the
 * pushed-down RBAC filter as {@code match_none}, on both adapters, so the search manager ANDs no
 * leaking clause into the request.
 */
class SearchPolicyRendererFieldPresenceTest {
  private static final UUID CALLER = UUID.fromString("00000000-0000-0000-0000-000000000010");

  @Test
  void domainOnlyAccessLeakRendersMatchNoneOnMcpExecution() {
    // Shipped DomainOnlyAccessRole compiles to or(NoDomain, InDomains(callerDomains)).
    RowPredicate rows = RowPredicate.or(new NoDomain(), new InDomains(Set.of("Finance")));
    ReadPolicy policy =
        new ReadPolicy(rows, Set.of(), false, null, IndexFieldPresence.of(false, false));
    for (QueryBuilderFactory factory : factories()) {
      OMQueryBuilder filter = SearchPolicyRenderer.renderFilter(policy, factory);
      assertTrue(filter != null && filter.isMatchNone(), "mcpExecution must render match_none");
    }
  }

  @Test
  void mappedTargetStillRendersTheExistingFilter() {
    RowPredicate rows = RowPredicate.or(new NoDomain(), new InDomains(Set.of("Finance")));
    ReadPolicy policy = new ReadPolicy(rows, Set.of(), true, null, IndexFieldPresence.MAPPED);
    for (QueryBuilderFactory factory : factories()) {
      OMQueryBuilder filter = SearchPolicyRenderer.renderFilter(policy, factory);
      assertTrue(filter != null && !filter.isMatchNone(), "mapped target must not collapse");
    }
  }

  private static QueryBuilderFactory[] factories() {
    return new QueryBuilderFactory[] {
      new OpenSearchQueryBuilderFactory(), new ElasticQueryBuilderFactory()
    };
  }
}
