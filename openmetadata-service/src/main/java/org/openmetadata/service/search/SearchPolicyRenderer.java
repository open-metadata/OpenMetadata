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

import jakarta.ws.rs.core.Response;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import org.openmetadata.sdk.exception.SearchException;
import org.openmetadata.service.search.queries.OMQueryBuilder;
import org.openmetadata.service.search.queries.QueryBuilderFactory;
import org.openmetadata.service.search.security.DataInsightSnapshotPolicy.Partition;
import org.openmetadata.service.search.security.DataInsightSnapshotPolicy.Rewrite;
import org.openmetadata.service.search.security.IndexFieldPresence;
import org.openmetadata.service.search.security.SearchPolicyPushdown;
import org.openmetadata.service.search.security.SearchPolicyPushdown.Target;
import org.openmetadata.service.security.listaccess.PolicyPushdown;
import org.openmetadata.service.security.listaccess.PushdownPlan;
import org.openmetadata.service.security.listaccess.RowPredicate;

/**
 * Shared engine-neutral renderer translating a {@link ReadPolicy} into an {@link OMQueryBuilder}
 * filter clause once for both Elasticsearch and OpenSearch adapters.
 */
public final class SearchPolicyRenderer {
  private static final String INDEX_FIELD = "_index";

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
    return policy.readsSnapshot()
        ? renderSnapshot(policy.snapshot(), queryBuilderFactory)
        : renderRows(
            policy.rows(), Target.ENTITY_INDEX, queryBuilderFactory, policy.fieldPresence());
  }

  private static OMQueryBuilder renderRows(
      RowPredicate rows,
      Target target,
      QueryBuilderFactory queryBuilderFactory,
      IndexFieldPresence fieldPresence) {
    OMQueryBuilder filter;
    if (rows instanceof RowPredicate.Const c && c.value()) {
      filter = null;
    } else if (rows instanceof RowPredicate.Const) {
      filter = queryBuilderFactory.matchNoneQuery();
    } else {
      SearchPolicyPushdown pushdown =
          new SearchPolicyPushdown(queryBuilderFactory, target, fieldPresence);
      PushdownPlan<OMQueryBuilder> plan = pushdown.render(rows, PolicyPushdown.Bound.LOWER_BOUND);
      filter =
          plan != null && plan.query() != null
              ? plan.query()
              : queryBuilderFactory.matchNoneQuery();
    }
    return filter;
  }

  /**
   * A row of the snapshot copy is kept when one partition keeps it and it is not in an excluded
   * index; each partition renders on its own target, guarded by the entity types it covers. The
   * snapshot copy and the live data-quality partitions it reaches are rendered with the fields
   * mapped, preserving the copy's own field-mapping knowledge and the per-type scope a partition's
   * {@code InResources} guard already carries; a directly-named live index (no {@code InResources}
   * scope) carries its field presence on {@link ReadPolicy} instead.
   */
  private static OMQueryBuilder renderSnapshot(
      Rewrite snapshot, QueryBuilderFactory queryBuilderFactory) {
    OMQueryBuilder filter = null;
    if (!snapshot.unrestricted()) {
      List<OMQueryBuilder> kept = new ArrayList<>();
      for (Partition partition : snapshot.partitions()) {
        OMQueryBuilder rendered =
            renderRows(
                partition.rows(),
                partition.target(),
                queryBuilderFactory,
                IndexFieldPresence.MAPPED);
        kept.add(rendered == null ? queryBuilderFactory.matchAllQuery() : rendered);
      }
      filter =
          outside(
              snapshot.excludedIndexes(), anyOf(kept, queryBuilderFactory), queryBuilderFactory);
    }
    return filter;
  }

  private static OMQueryBuilder outside(
      Set<String> indexes, OMQueryBuilder filter, QueryBuilderFactory queryBuilderFactory) {
    return indexes.isEmpty() || filter.isMatchNone()
        ? filter
        : queryBuilderFactory
            .boolQuery()
            .filter(List.of(filter))
            .mustNot(
                List.of(
                    queryBuilderFactory.termsQuery(
                        INDEX_FIELD, List.copyOf(new TreeSet<>(indexes)))));
  }

  private static OMQueryBuilder anyOf(
      List<OMQueryBuilder> clauses, QueryBuilderFactory queryBuilderFactory) {
    List<OMQueryBuilder> live = clauses.stream().filter(c -> !c.isMatchNone()).toList();
    OMQueryBuilder combined;
    if (live.isEmpty()) {
      combined = queryBuilderFactory.matchNoneQuery();
    } else if (live.size() == 1) {
      combined = live.getFirst();
    } else {
      combined = queryBuilderFactory.boolQuery().should(live);
    }
    return combined;
  }

  /**
   * Refuses a read filtered by a caller's policy when the engine answered from part of the data:
   * when shards failed, or the search timed out, it still returns what it collected, and a count
   * from that is short. The refusal is a 503: the cluster could not finish, so a later attempt can
   * succeed. A policy the search cannot render exactly is a 403, which no retry changes.
   */
  public static void refuseIncompleteRestrictedRead(
      int failedShards, boolean timedOut, String index) {
    if (failedShards > 0 || timedOut) {
      throw SearchException.withStatus(
          Response.Status.SERVICE_UNAVAILABLE,
          "Cannot compute exact results on index '"
              + index
              + "' under the caller's access policy because "
              + (timedOut ? "the search timed out" : failedShards + " shard(s) failed"));
    }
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
