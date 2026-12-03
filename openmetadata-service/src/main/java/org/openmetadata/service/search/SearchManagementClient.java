package org.openmetadata.service.search;

import jakarta.ws.rs.core.Response;
import java.io.IOException;
import org.openmetadata.schema.api.search.SearchSettings;
import org.openmetadata.schema.search.SearchRequest;
import org.openmetadata.service.security.listaccess.AccessScope;

/**
 * Interface for search operations. Every read takes an explicit {@link AccessScope} only — no
 * subjectless overloads and no security logic in interface defaults.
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

  Response previewSearch(SearchRequest request, SearchSettings searchSettings, AccessScope scope)
      throws IOException;

  Response searchBySourceUrl(String sourceUrl, AccessScope scope) throws IOException;

  Response searchByField(ReadOperation.FieldLookup lookup, AccessScope scope) throws IOException;

  Response searchByTerms(ReadOperation.TermsLookup lookup, AccessScope scope) throws IOException;

  boolean isFieldMappedInIndex(String index, String fieldPath) throws IOException;

  SearchResultListMapper listWithOffset(ReadOperation.OffsetPage page, AccessScope scope)
      throws IOException;

  SearchResultListMapper listWithDeepPagination(ReadOperation.DeepPage page, AccessScope scope)
      throws IOException;

  Response searchWithDirectQuery(SearchRequest request, AccessScope scope) throws IOException;

  Response searchWithNLQ(SearchRequest request, AccessScope scope) throws IOException;

  Response searchEntityRelationship(
      String fqn, int upstreamDepth, int downstreamDepth, String queryFilter, boolean deleted)
      throws IOException;

  Response searchSchemaEntityRelationship(
      String fqn, int upstreamDepth, int downstreamDepth, String queryFilter, boolean deleted)
      throws IOException;

  Response searchDataQualityLineage(
      String fqn, int upstreamDepth, String queryFilter, boolean deleted, AccessScope scope)
      throws IOException;
}
