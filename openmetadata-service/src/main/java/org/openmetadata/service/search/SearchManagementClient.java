package org.openmetadata.service.search;

import jakarta.ws.rs.core.Response;
import java.io.IOException;
import java.util.UUID;
import org.openmetadata.schema.search.SearchRequest;
import org.openmetadata.service.security.listaccess.AccessScope;

/**
 * Interface for search operations. Every read takes an explicit {@link AccessScope} only — no
 * subjectless overloads and no security logic in interface defaults.
 */
public interface SearchManagementClient {

  /**
   * Context memories best ranked by the terms they share with {@code text}, any 30% of them
   * admitting a hit, narrowed without scoring by the query DSL {@code filterJson}. A system lookup:
   * no subject visibility applies, so the caller checks what it may reuse.
   */
  SearchResultListMapper searchSimilarContextMemories(String text, String filterJson, int size)
      throws IOException;

  boolean isFieldMappedInIndex(String index, String fieldPath) throws IOException;

  Response searchWithDirectQuery(SearchRequest request, AccessScope scope) throws IOException;

  Response searchWithNLQ(SearchRequest request, AccessScope scope) throws IOException;

  Response searchEntityRelationship(
      String fqn, int upstreamDepth, int downstreamDepth, String queryFilter, boolean deleted)
      throws IOException;

  Response searchSchemaEntityRelationship(
      String fqn, int upstreamDepth, int downstreamDepth, String queryFilter, boolean deleted)
      throws IOException;

  /** {@code rootId} is the root the caller resolved; null finds it by FQN. */
  Response searchDataQualityLineage(
      String fqn,
      UUID rootId,
      int upstreamDepth,
      String queryFilter,
      boolean deleted,
      AccessScope scope)
      throws IOException;
}
