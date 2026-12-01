package org.openmetadata.service.search;

import jakarta.ws.rs.core.Response;
import java.io.IOException;
import java.util.List;
import java.util.Objects;
import org.openmetadata.schema.api.search.SearchSettings;
import org.openmetadata.schema.entity.context.ContextMemoryStatus;
import org.openmetadata.schema.search.SearchRequest;
import org.openmetadata.service.search.security.ContextMemorySearchVisibility;
import org.openmetadata.service.security.listaccess.AccessScope;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

/**
 * Interface for managing search operations.
 * This interface provides methods for executing various types of searches
 * including full-text search, NLQ search, direct query search, field-based search,
 * and pagination operations.
 */
public interface SearchManagementClient {

  /**
   * Execute a search with the configured search settings.
   *
   * @param request the search request
   * @param subjectContext the subject context for RBAC evaluation
   * @return response containing search results
   * @throws IOException if search execution fails
   */
  Response search(SearchRequest request, SubjectContext subjectContext) throws IOException;

  /**
   * Execute a search returning typed results for export.
   * Uses the same query-building logic as {@link #search} but returns a {@link SearchResultListMapper}
   * instead of a serialized JAX-RS Response, avoiding double serialization/deserialization.
   *
   * @param request the search request
   * @param subjectContext the subject context for RBAC evaluation
   * @return typed search results with hits and sort values
   * @throws IOException if search execution fails
   */
  SearchResultListMapper searchForExport(SearchRequest request, SubjectContext subjectContext)
      throws IOException;

  /**
   * Context memories best ranked by the terms they share with {@code text}, any 30% of them
   * admitting a hit, narrowed without scoring by the query DSL {@code filterJson}. A system lookup:
   * no subject visibility applies, so the caller checks what it may reuse.
   */
  SearchResultListMapper searchSimilarContextMemories(String text, String filterJson, int size)
      throws IOException;

  /**
   * Execute a preview search with custom search settings.
   * This is typically used for testing search configurations before applying them.
   *
   * @param request the search request
   * @param subjectContext the subject context for RBAC evaluation
   * @param searchSettings custom search settings to use
   * @return response containing search results
   * @throws IOException if search execution fails
   */
  Response previewSearch(
      SearchRequest request, SubjectContext subjectContext, SearchSettings searchSettings)
      throws IOException;

  /**
   * Search for entities by source URL.
   *
   * @param sourceUrl the source URL to search for
   * @param subjectContext the caller; their search access policies narrow the matches
   * @return response containing matching entities
   * @throws IOException if search execution fails
   */
  Response searchBySourceUrl(String sourceUrl, SubjectContext subjectContext) throws IOException;

  /**
   * Search for entities by a specific field value.
   *
   * @param fieldName the name of the field to search
   * @param fieldValue the value to match (supports wildcards)
   * @param index the index to search in
   * @param deleted whether to include deleted entities
   * @param from starting position for pagination
   * @param size maximum number of results to return
   * @param subjectContext the caller; their search access policies narrow the matches
   * @return response containing matching entities
   * @throws IOException if search execution fails
   */
  Response searchByField(
      String fieldName,
      String fieldValue,
      String index,
      Boolean deleted,
      int from,
      int size,
      SubjectContext subjectContext)
      throws IOException;

  /**
   * Field search with projection/exists options scoped by an explicit {@link AccessScope}.
   * Implementations MUST enforce Policy AST pushdown for {@link AccessScope.User}; the default
   * fails closed for non-system scopes so custom clients cannot silently bypass RBAC.
   */
  default Response searchByFieldWithOptions(
      String fieldName,
      String fieldValue,
      String index,
      Boolean deleted,
      int from,
      int size,
      List<String> sourceIncludes,
      String requiredExistsField,
      boolean trackTotalHits,
      AccessScope scope)
      throws IOException {
    Objects.requireNonNull(scope, "scope");
    if (scope.requiresUserPolicyPushdown()) {
      throw new UnsupportedOperationException(
          getClass().getSimpleName()
              + " does not support user-scoped searchByFieldWithOptions; refuse fail-closed");
    }
    return searchByFieldWithOptions(
        fieldName,
        fieldValue,
        index,
        deleted,
        from,
        size,
        sourceIncludes,
        requiredExistsField,
        trackTotalHits);
  }

  /** @deprecated Prefer {@link #searchByFieldWithOptions(String, String, String, Boolean, int, int, List, String, boolean, AccessScope)}. */
  @Deprecated
  Response searchByFieldWithOptions(
      String fieldName,
      String fieldValue,
      String index,
      Boolean deleted,
      int from,
      int size,
      List<String> sourceIncludes,
      String requiredExistsField,
      boolean trackTotalHits)
      throws IOException;

  /**
   * Terms search scoped by an explicit {@link AccessScope}. Implementations MUST enforce Policy AST
   * pushdown for {@link AccessScope.User}; the default fails closed for non-system scopes.
   */
  default Response searchByTerms(
      String fieldName,
      List<String> fieldValues,
      String index,
      Boolean deleted,
      int from,
      int size,
      List<String> sourceIncludes,
      boolean trackTotalHits,
      AccessScope scope)
      throws IOException {
    Objects.requireNonNull(scope, "scope");
    if (scope.requiresUserPolicyPushdown()) {
      throw new UnsupportedOperationException(
          getClass().getSimpleName()
              + " does not support user-scoped searchByTerms; refuse fail-closed");
    }
    return searchByTerms(
        fieldName, fieldValues, index, deleted, from, size, sourceIncludes, trackTotalHits);
  }

  /** @deprecated Prefer {@link #searchByTerms(String, List, String, Boolean, int, int, List, boolean, AccessScope)}. */
  @Deprecated
  Response searchByTerms(
      String fieldName,
      List<String> fieldValues,
      String index,
      Boolean deleted,
      int from,
      int size,
      List<String> sourceIncludes,
      boolean trackTotalHits)
      throws IOException;

  boolean isFieldMappedInIndex(String index, String fieldPath) throws IOException;

  /**
   * List entities with pagination support.
   *
   * @param filter JSON filter to apply to the search
   * @param limit maximum number of results to return
   * @param offset starting position for results
   * @param index the index to search in
   * @param searchSortFilter sorting configuration
   * @param q search query string
   * @param queryString raw query DSL string
   * @return response containing paginated search results
   * @throws IOException if search execution fails
   */
  SearchResultListMapper listWithOffset(
      String filter,
      int limit,
      int offset,
      String index,
      SearchSortFilter searchSortFilter,
      String q,
      String queryString)
      throws IOException;

  /**
   * List entities with pagination support and RBAC enforcement.
   *
   * @param filter JSON filter to apply to the search
   * @param limit maximum number of results to return
   * @param offset starting position for results
   * @param index the index to search in
   * @param searchSortFilter sorting configuration
   * @param q search query string
   * @param queryString raw query DSL string
   * @param subjectContext the subject context for RBAC evaluation
   * @return response containing paginated search results
   * @throws IOException if search execution fails
   */
  default SearchResultListMapper listWithOffset(
      String filter,
      int limit,
      int offset,
      String index,
      SearchSortFilter searchSortFilter,
      String q,
      String queryString,
      SubjectContext subjectContext)
      throws IOException {
    return listWithOffset(
        filter,
        limit,
        offset,
        index,
        searchSortFilter,
        q,
        queryString,
        subjectContext,
        ContextMemorySearchVisibility.SEARCHABLE_STATUSES);
  }

  /** As above, admitting context memories in any of {@code memoryStatuses}. */
  SearchResultListMapper listWithOffset(
      String filter,
      int limit,
      int offset,
      String index,
      SearchSortFilter searchSortFilter,
      String q,
      String queryString,
      SubjectContext subjectContext,
      List<ContextMemoryStatus> memoryStatuses)
      throws IOException;

  /**
   * List entities with deep pagination using search_after.
   * This method uses the search_after parameter for efficient deep pagination.
   *
   * @param index the index to search in
   * @param query search query string
   * @param filter JSON filter to apply to the search
   * @param fields specific fields to include in results (or null for all fields)
   * @param searchSortFilter sorting configuration
   * @param size maximum number of results to return
   * @param searchAfter sort values from the last hit of the previous page (or null for first page)
   * @return response containing paginated search results with sort values for next page
   * @throws IOException if search execution fails
   */
  SearchResultListMapper listWithDeepPagination(
      String index,
      String query,
      String filter,
      String[] fields,
      SearchSortFilter searchSortFilter,
      int size,
      Object[] searchAfter)
      throws IOException;

  /**
   * Execute a direct query search with RBAC constraints.
   *
   * @param request the search request containing the direct query filter
   * @param subjectContext the subject context for RBAC evaluation
   * @return response containing search results
   * @throws IOException if search execution fails
   */
  Response searchWithDirectQuery(SearchRequest request, SubjectContext subjectContext)
      throws IOException;

  /**
   * Execute a search using Natural Language Query processing.
   *
   * @param request the search request
   * @param subjectContext the subject context for RBAC evaluation
   * @return response containing search results
   * @throws IOException if search execution fails
   */
  Response searchWithNLQ(SearchRequest request, SubjectContext subjectContext) throws IOException;

  /**
   * Search for entity relationships.
   * This method searches for entities connected through relationships,
   * traversing both upstream and downstream relationships up to specified depths.
   *
   * @param fqn the fully qualified name of the entity to search relationships for
   * @param upstreamDepth the depth to traverse for upstream relationships
   * @param downstreamDepth the depth to traverse for downstream relationships
   * @param queryFilter JSON filter to apply to the relationship search
   * @param deleted whether to include deleted entities
   * @return response containing entity relationship graph data
   * @throws IOException if search execution fails
   */
  Response searchEntityRelationship(
      String fqn, int upstreamDepth, int downstreamDepth, String queryFilter, boolean deleted)
      throws IOException;

  /**
   * Search for schema entity relationships.
   * This method searches for relationships of all tables within a database schema,
   * providing a comprehensive view of the schema's entity relationships.
   *
   * @param fqn the fully qualified name of the database schema
   * @param upstreamDepth the depth to traverse for upstream relationships
   * @param downstreamDepth the depth to traverse for downstream relationships
   * @param queryFilter JSON filter to apply to the relationship search
   * @param deleted whether to include deleted entities
   * @return response containing schema entity relationship graph data
   * @throws IOException if search execution fails
   */
  Response searchSchemaEntityRelationship(
      String fqn, int upstreamDepth, int downstreamDepth, String queryFilter, boolean deleted)
      throws IOException;

  /**
   * Search for data quality lineage.
   * This method traverses upstream lineage relationships and identifies entities with test case failures,
   * providing insights into data quality issues and their propagation through the data pipeline.
   *
   * @param fqn the fully qualified name of the entity to search data quality lineage for
   * @param upstreamDepth the depth to traverse for upstream lineage relationships
   * @param queryFilter JSON filter to apply to the lineage search
   * @param deleted whether to include deleted entities
   * @return response containing data quality lineage graph with nodes and edges
   * @throws IOException if search execution fails
   */
  Response searchDataQualityLineage(
      String fqn,
      int upstreamDepth,
      String queryFilter,
      boolean deleted,
      SubjectContext subjectContext)
      throws IOException;
}
