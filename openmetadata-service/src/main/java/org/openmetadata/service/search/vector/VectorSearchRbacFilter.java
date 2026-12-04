package org.openmetadata.service.search.vector;

import org.openmetadata.service.search.elasticsearch.queries.ElasticQueryDsl;
import org.openmetadata.service.search.opensearch.queries.OpenSearchQueryDsl;
import org.openmetadata.service.search.queries.OMQueryBuilder;
import org.openmetadata.service.search.queries.SearchQueryDsl;
import org.openmetadata.service.search.security.RBACConditionEvaluator;
import org.openmetadata.service.security.listaccess.PolicyPushdownCache;
import org.openmetadata.service.security.listaccess.RowPredicate;
import org.openmetadata.service.security.policyevaluator.SubjectContext;
import os.org.opensearch.client.json.jackson.JacksonJsonpMapper;

/**
 * Compiles and caches the caller's {@link RowPredicate} AST into a fail-closed ({@code
 * LOWER_BOUND}) JSON filter clause for OpenSearch and Elasticsearch {@code knn.filter} pushdown.
 */
public final class VectorSearchRbacFilter {
  static final String MATCH_NONE_JSON = "{\"match_none\":{}}";
  private static final String MATCH_ALL_SENTINEL = "";

  private static final SearchQueryDsl OPENSEARCH_DSL =
      new OpenSearchQueryDsl(new JacksonJsonpMapper());
  private static final SearchQueryDsl ELASTIC_DSL =
      new ElasticQueryDsl(new es.co.elastic.clients.json.jackson.JacksonJsonpMapper());

  private static final RBACConditionEvaluator OPENSEARCH_EVALUATOR =
      RBACConditionEvaluator.forVectorIndex(OPENSEARCH_DSL.queryBuilderFactory());
  private static final RBACConditionEvaluator ELASTIC_EVALUATOR =
      RBACConditionEvaluator.forVectorIndex(ELASTIC_DSL.queryBuilderFactory());

  private VectorSearchRbacFilter() {}

  /**
   * Returns a JSON filter clause constraining OpenSearch vector/chunk hits to entities the caller
   * may view, or {@code null} when no additional RBAC filter is needed (admin, absent subject, or
   * unconditional allow-all).
   */
  public static String forOpenSearch(VectorSearchParameters parameters) {
    return resolve(parameters, "vector:opensearch", OPENSEARCH_DSL, OPENSEARCH_EVALUATOR);
  }

  /** Elasticsearch counterpart of {@link #forOpenSearch}. */
  public static String forElastic(VectorSearchParameters parameters) {
    return resolve(parameters, "vector:elasticsearch", ELASTIC_DSL, ELASTIC_EVALUATOR);
  }

  static String resolve(
      VectorSearchParameters parameters,
      String cacheScope,
      SearchQueryDsl dsl,
      RBACConditionEvaluator evaluator) {
    String filterJson = null;
    SubjectContext subject = parameters == null ? null : parameters.subjectContext();
    if (subject != null && !subject.isAdmin()) {
      String cached =
          PolicyPushdownCache.get(cacheScope, subject, () -> compile(subject, dsl, evaluator));
      if (cached != null && !cached.isEmpty()) {
        filterJson = cached;
      }
    }
    return filterJson;
  }

  private static String compile(
      SubjectContext subject, SearchQueryDsl dsl, RBACConditionEvaluator evaluator) {
    OMQueryBuilder query = evaluator.evaluateConditions(subject);
    String compiled;
    if (query == null || query.isMatchNone()) {
      compiled = MATCH_NONE_JSON;
    } else if (query.isMatchAll()) {
      compiled = MATCH_ALL_SENTINEL;
    } else {
      compiled = dsl.toJson(query);
    }
    return compiled;
  }
}
