package org.openmetadata.service.search.opensearch;

import java.util.Objects;
import org.openmetadata.service.search.ReadPolicy;
import org.openmetadata.service.search.ReadPolicyFactory;
import org.openmetadata.service.search.SearchPolicyRenderer;
import org.openmetadata.service.search.opensearch.queries.OpenSearchQueryBuilder;
import org.openmetadata.service.search.opensearch.queries.OpenSearchQueryBuilderFactory;
import org.openmetadata.service.search.queries.OMQueryBuilder;
import org.openmetadata.service.search.security.FieldVisibility;
import org.openmetadata.service.search.security.RBACConditionEvaluator;
import org.openmetadata.service.security.listaccess.AccessScope;
import org.openmetadata.service.security.listaccess.PolicyPushdownCache;
import org.openmetadata.service.security.policyevaluator.SubjectContext;
import os.org.opensearch.client.opensearch._types.query_dsl.Query;

/** Renders engine-neutral {@link ReadPolicy} filters into OpenSearch {@link Query} clauses. */
final class OpenSearchRbacQueries {
  private static final OpenSearchQueryBuilderFactory QUERY_FACTORY =
      new OpenSearchQueryBuilderFactory();

  private OpenSearchRbacQueries() {}

  /** Renders {@code policy} once via {@link SearchPolicyRenderer} and ANDs it into {@code query}. */
  static Query applyPolicy(Query query, ReadPolicy policy) {
    Objects.requireNonNull(policy, "policy");
    OMQueryBuilder rendered = SearchPolicyRenderer.renderFilter(policy, QUERY_FACTORY);
    Query result;
    if (rendered == null) {
      result = query;
    } else {
      Query policyQuery = ((OpenSearchQueryBuilder) rendered).buildV2();
      result =
          query == null
              ? policyQuery
              : Query.of(q -> q.bool(b -> b.must(query).filter(policyQuery)));
    }
    return result;
  }

  /** Renders policies for legacy sub-paths (lineage/column helpers) via {@link ReadPolicyFactory}. */
  static Query withAccessPolicies(
      Query query, SubjectContext subjectContext, RBACConditionEvaluator rbacConditionEvaluator) {
    ReadPolicy policy =
        subjectContext == null
            ? ReadPolicy.UNRESTRICTED
            : new ReadPolicyFactory(rbacConditionEvaluator, FieldVisibility.defaults())
                .forRead(AccessScope.forUser(subjectContext), "");
    return applyPolicy(query, policy);
  }

  static Query cachedRbacQuery(
      SubjectContext subjectContext, RBACConditionEvaluator rbacConditionEvaluator) {
    String cacheScope = "opensearch:" + System.identityHashCode(rbacConditionEvaluator);
    return PolicyPushdownCache.get(
        cacheScope,
        subjectContext,
        () -> {
          OMQueryBuilder rbacQueryBuilder =
              rbacConditionEvaluator.evaluateConditions(subjectContext);
          return rbacQueryBuilder == null
              ? null
              : ((OpenSearchQueryBuilder) rbacQueryBuilder).buildV2();
        });
  }
}
