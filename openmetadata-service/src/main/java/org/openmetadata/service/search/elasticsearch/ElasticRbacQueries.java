package org.openmetadata.service.search.elasticsearch;

import es.co.elastic.clients.elasticsearch._types.query_dsl.Query;
import java.util.Objects;
import org.openmetadata.service.search.ReadPolicy;
import org.openmetadata.service.search.ReadPolicyFactory;
import org.openmetadata.service.search.SearchPolicyRenderer;
import org.openmetadata.service.search.elasticsearch.queries.ElasticQueryBuilder;
import org.openmetadata.service.search.elasticsearch.queries.ElasticQueryBuilderFactory;
import org.openmetadata.service.search.queries.OMQueryBuilder;
import org.openmetadata.service.search.security.FieldVisibility;
import org.openmetadata.service.search.security.RBACConditionEvaluator;
import org.openmetadata.service.security.listaccess.AccessScope;
import org.openmetadata.service.security.listaccess.PolicyPushdownCache;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

/** Renders engine-neutral {@link ReadPolicy} filters into Elasticsearch {@link Query} clauses. */
final class ElasticRbacQueries {
  private static final ElasticQueryBuilderFactory QUERY_FACTORY = new ElasticQueryBuilderFactory();

  private ElasticRbacQueries() {}

  /** Renders {@code policy} once via {@link SearchPolicyRenderer} and ANDs it into {@code query}. */
  static Query applyPolicy(Query query, ReadPolicy policy) {
    Objects.requireNonNull(policy, "policy");
    OMQueryBuilder rendered = SearchPolicyRenderer.renderFilter(policy, QUERY_FACTORY);
    Query result;
    if (rendered == null) {
      result = query;
    } else {
      Query policyQuery = ((ElasticQueryBuilder) rendered).buildV2();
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
    String cacheScope = "elasticsearch:" + System.identityHashCode(rbacConditionEvaluator);
    return PolicyPushdownCache.get(
        cacheScope,
        subjectContext,
        () -> {
          OMQueryBuilder rbacQueryBuilder =
              rbacConditionEvaluator.evaluateConditions(subjectContext);
          return rbacQueryBuilder == null
              ? null
              : ((ElasticQueryBuilder) rbacQueryBuilder).buildV2();
        });
  }
}
