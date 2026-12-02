package org.openmetadata.service.search;

import jakarta.ws.rs.core.Response;
import java.io.IOException;
import java.util.List;
import org.openmetadata.schema.api.search.SearchSettings;
import org.openmetadata.schema.entity.context.ContextMemoryStatus;
import org.openmetadata.schema.search.SearchRequest;
import org.openmetadata.service.security.listaccess.AccessScope;

/**
 * Interface for managing search operations.
 * This interface provides methods for executing various types of searches
 * including full-text search, NLQ search, direct query search, field-based search,
 * and pagination operations.
 */
public interface SearchManagementClient {

  Response search(SearchRequest request, AccessScope scope) throws IOException;

  SearchResultListMapper searchForExport(SearchRequest request, AccessScope scope)
      throws IOException;

  /**
   * Context memories best ranked by the terms they share with {@code text}, any 30% of them
   * admitting a hit, narrowed without scoring by the query DSL {@code filterJson}. A system lookup:
   * no subject visibility applies, so the caller checks what it may reuse.
   */
  SearchResultListMapper searchSimilarContextMemories(String text, String filterJson, int size)
      throws IOException;

  Response previewSearch(SearchRequest request, AccessScope scope, SearchSettings searchSettings)
      throws IOException;

  Response searchBySourceUrl(String sourceUrl, AccessScope scope) throws IOException;

  Response searchByField(
      String fieldName,
      String fieldValue,
      String index,
      Boolean deleted,
      int from,
      int size,
      AccessScope scope)
      throws IOException;

  Response searchByFieldWithOptions(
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
      throws IOException;

  Response searchByTerms(
      String fieldName,
      List<String> fieldValues,
      String index,
      Boolean deleted,
      int from,
      int size,
      List<String> sourceIncludes,
      boolean trackTotalHits,
      AccessScope scope)
      throws IOException;

  boolean isFieldMappedInIndex(String index, String fieldPath) throws IOException;

  SearchResultListMapper listWithOffset(
      String filter,
      int limit,
      int offset,
      String index,
      SearchSortFilter searchSortFilter,
      String q,
      String queryString,
      AccessScope scope,
      List<ContextMemoryStatus> memoryStatuses)
      throws IOException;

  SearchResultListMapper listWithDeepPagination(
      String index,
      String query,
      String filter,
      String[] fields,
      SearchSortFilter searchSortFilter,
      int size,
      Object[] searchAfter,
      AccessScope scope)
      throws IOException;

  Response searchWithDirectQuery(SearchRequest request, AccessScope scope) throws IOException;

  Response searchWithNLQ(SearchRequest request, AccessScope scope) throws IOException;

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

  Response searchDataQualityLineage(
      String fqn, int upstreamDepth, String queryFilter, boolean deleted, AccessScope scope)
      throws IOException;
}
