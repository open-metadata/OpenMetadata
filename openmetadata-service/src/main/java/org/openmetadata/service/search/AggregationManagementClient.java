package org.openmetadata.service.search;

import jakarta.json.JsonObject;
import jakarta.ws.rs.ServiceUnavailableException;
import jakarta.ws.rs.core.Response;
import java.io.IOException;
import java.util.Objects;
import org.openmetadata.schema.search.AggregationRequest;
import org.openmetadata.schema.search.SearchRequest;
import org.openmetadata.schema.tests.DataQualityReport;
import org.openmetadata.service.security.listaccess.AccessScope;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

/**
 * Interface for search aggregation operations.
 * Provides methods for executing aggregation queries against search indices.
 */
public interface AggregationManagementClient {

  /**
   * @deprecated Prefer {@link SearchClient#forScope} so caller access scope is always explicit.
   */
  @Deprecated
  Response aggregate(AggregationRequest request) throws IOException;

  /**
   * Same as {@link #aggregate(AggregationRequest)} but evaluates the caller's policies against the
   * aggregation query, so an aggregation cannot surface documents the caller may not read. Defaults
   * to failing closed with HTTP 503 unless {@code subjectContext} is a verified admin so neither a
   * non-admin nor an accidental null variable can slip through unfiltered on a custom backend.
   */
  default Response aggregate(AggregationRequest request, SubjectContext subjectContext)
      throws IOException {
    if (subjectContext == null || !subjectContext.isAdmin()) {
      throw new ServiceUnavailableException(
          getClass().getSimpleName()
              + " does not support scoped aggregate(AggregationRequest, SubjectContext);"
              + " refuse fail-closed");
    }
    return aggregate(request);
  }

  /**
   * Scope-bearing aggregation entry point requiring a non-null {@link AccessScope}. Fails closed
   * with HTTP 503 when a custom backend does not override {@link #aggregate(AggregationRequest,
   * SubjectContext)} for non-admin user scopes; permits verified admins and explicit {@link
   * AccessScope.System} scopes.
   */
  default Response aggregateScoped(AggregationRequest request, AccessScope scope)
      throws IOException {
    Objects.requireNonNull(scope, "scope");
    return scope.isSystem() ? aggregate(request) : aggregate(request, scope.subjectOrNull());
  }

  /** @deprecated Prefer {@link SearchClient#forScope}. */
  @Deprecated
  DataQualityReport genericAggregation(
      String query, String index, SearchAggregation aggregationMetadata) throws IOException;

  /**
   * Execute a generic aggregation for data quality reporting with RBAC enforcement.
   *
   * @param query the search query
   * @param index the index to search
   * @param aggregationMetadata the aggregation metadata
   * @param subjectContext the subject context for RBAC enforcement
   * @return the data quality report
   * @throws IOException if the aggregation operation fails
   */
  DataQualityReport genericAggregation(
      String query,
      String index,
      SearchAggregation aggregationMetadata,
      SubjectContext subjectContext)
      throws IOException;

  /** @deprecated Prefer {@link SearchClient#forScope}. */
  @Deprecated
  JsonObject aggregate(
      String query, String index, SearchAggregation searchAggregation, String filter)
      throws IOException;

  /**
   * Same as {@link #aggregate(String, String, SearchAggregation, String)} but evaluates the caller's
   * policies against the aggregation query. Defaults to failing closed with HTTP 503 unless {@code
   * subjectContext} is a verified admin.
   */
  default JsonObject aggregate(
      String query,
      String index,
      SearchAggregation searchAggregation,
      String filter,
      SubjectContext subjectContext)
      throws IOException {
    if (subjectContext == null || !subjectContext.isAdmin()) {
      throw new ServiceUnavailableException(
          getClass().getSimpleName()
              + " does not support scoped aggregate(query, index, agg, filter, SubjectContext);"
              + " refuse fail-closed");
    }
    return aggregate(query, index, searchAggregation, filter);
  }

  /** Scope-bearing overload of {@link #aggregate(String, String, SearchAggregation, String)}. */
  default JsonObject aggregateScoped(
      String query,
      String index,
      SearchAggregation searchAggregation,
      String filter,
      AccessScope scope)
      throws IOException {
    Objects.requireNonNull(scope, "scope");
    return scope.isSystem()
        ? aggregate(query, index, searchAggregation, filter)
        : aggregate(query, index, searchAggregation, filter, scope.subjectOrNull());
  }

  /** @deprecated Prefer {@link SearchClient#forScope}. */
  @Deprecated
  Response getEntityTypeCounts(SearchRequest request, String index) throws IOException;

  /**
   * Same as {@link #getEntityTypeCounts(SearchRequest, String)} but resolves per-subject
   * visibility. Defaults to failing closed with HTTP 503 unless {@code subjectContext} is a
   * verified admin.
   */
  default Response getEntityTypeCounts(
      SearchRequest request, String index, SubjectContext subjectContext) throws IOException {
    if (subjectContext == null || !subjectContext.isAdmin()) {
      throw new ServiceUnavailableException(
          getClass().getSimpleName()
              + " does not support scoped getEntityTypeCounts(SearchRequest, String,"
              + " SubjectContext); refuse fail-closed");
    }
    return getEntityTypeCounts(request, index);
  }

  /** Scope-bearing overload of {@link #getEntityTypeCounts(SearchRequest, String)}. */
  default Response getEntityTypeCountsScoped(SearchRequest request, String index, AccessScope scope)
      throws IOException {
    Objects.requireNonNull(scope, "scope");
    return scope.isSystem()
        ? getEntityTypeCounts(request, index)
        : getEntityTypeCounts(request, index, scope.subjectOrNull());
  }
}
