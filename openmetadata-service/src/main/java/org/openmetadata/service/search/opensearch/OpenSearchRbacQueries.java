package org.openmetadata.service.search.opensearch;

import java.util.Objects;
import org.openmetadata.service.search.SearchUtils;
import org.openmetadata.service.search.opensearch.queries.OpenSearchQueryBuilder;
import org.openmetadata.service.search.opensearch.queries.OpenSearchQueryBuilderFactory;
import org.openmetadata.service.search.queries.OMQueryBuilder;
import org.openmetadata.service.search.security.AuditReportSearchVisibility;
import org.openmetadata.service.search.security.RBACConditionEvaluator;
import org.openmetadata.service.security.listaccess.AccessScope;
import org.openmetadata.service.security.listaccess.PolicyPushdownCache;
import org.openmetadata.service.security.policyevaluator.SubjectContext;
import os.org.opensearch.client.opensearch._types.query_dsl.Query;

/** Narrows an OpenSearch query to the documents a caller's search access policies allow. */
final class OpenSearchRbacQueries {
  private static final AuditReportSearchVisibility REPORT_VISIBILITY =
      new AuditReportSearchVisibility(new OpenSearchQueryBuilderFactory());

  private OpenSearchRbacQueries() {}

  /** Enforces {@link AccessScope} at the OpenSearch query boundary (fails closed on null). */
  static Query withAccessPolicies(
      Query query, AccessScope scope, RBACConditionEvaluator rbacConditionEvaluator) {
    Objects.requireNonNull(scope, "scope");
    return scope instanceof AccessScope.System
        ? query
        : withAccessPolicies(query, scope.subjectOrNull(), rbacConditionEvaluator);
  }

  /**
   * ANDs the caller's policy conditions into {@code query}. Queries built outside the request
   * builder skip its policy injection, so without this a caller can read documents they are denied
   * on the corresponding listing. Audit report visibility is mandatory even with access control
   * disabled; an unresolved subject cannot read reports. Bots are policy-evaluated like any other caller.
   */
  static Query withAccessPolicies(
      Query query, SubjectContext subjectContext, RBACConditionEvaluator rbacConditionEvaluator) {
    final Query reportFilter =
        ((OpenSearchQueryBuilder) REPORT_VISIBILITY.buildVisibilityFilter(subjectContext))
            .buildV2();
    final Query scoped =
        query == null
            ? reportFilter
            : Query.of(q -> q.bool(b -> b.must(query).filter(reportFilter)));
    Query result;
    if (subjectContext == null
        || !SearchUtils.shouldApplyRbacConditions(subjectContext, rbacConditionEvaluator)) {
      result = scoped;
    } else {
      Query rbacQuery = cachedRbacQuery(subjectContext, rbacConditionEvaluator);
      if (rbacQuery == null) {
        // Fail closed: policies had to be applied for this caller (access control on, not admin)
        // but produced no query. Returning the unfiltered query would leak; match nothing instead.
        result = Query.of(qb -> qb.matchNone(m -> m));
      } else {
        result = Query.of(qb -> qb.bool(b -> b.must(scoped).filter(rbacQuery)));
      }
    }
    return result;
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
