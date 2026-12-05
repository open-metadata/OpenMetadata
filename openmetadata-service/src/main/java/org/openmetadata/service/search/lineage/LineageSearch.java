package org.openmetadata.service.search.lineage;

import static org.openmetadata.service.search.SearchUtils.isConnectedVia;

import java.io.IOException;
import org.openmetadata.schema.api.lineage.EntityCountLineageRequest;
import org.openmetadata.schema.api.lineage.LineagePaginationInfo;
import org.openmetadata.schema.api.lineage.SearchLineageRequest;
import org.openmetadata.schema.api.lineage.SearchLineageResult;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

public interface LineageSearch {
  SearchLineageResult searchLineage(SearchLineageRequest lineageRequest) throws IOException;

  SearchLineageResult searchLineageWithDirection(SearchLineageRequest lineageRequest)
      throws IOException;

  SearchLineageResult searchLineageByEntityCount(EntityCountLineageRequest request)
      throws IOException;

  LineagePaginationInfo getLineagePaginationInfo(
      String fqn,
      int upstreamDepth,
      int downstreamDepth,
      String queryFilter,
      boolean includeDeleted,
      String entityType,
      Long startTime,
      Long endTime)
      throws IOException;

  default SearchLineageResult searchLineage(SearchLineageRequest request, SubjectContext subject)
      throws IOException {
    return LineageDomainFilter.prune(searchLineage(request), subject, request.getFqn());
  }

  default SearchLineageResult searchLineageWithDirection(
      SearchLineageRequest request, SubjectContext subject) throws IOException {
    return LineageDomainFilter.prune(
        searchLineageWithDirection(request), subject, request.getFqn());
  }

  default SearchLineageResult searchLineageByEntityCount(
      EntityCountLineageRequest request, SubjectContext subject) throws IOException {
    return LineageDomainFilter.prune(
        searchLineageByEntityCount(request), subject, request.getFqn());
  }

  default SearchLineageResult searchLineageForExport(
      String fqn,
      int upstreamDepth,
      int downstreamDepth,
      String queryFilter,
      boolean deleted,
      String entityType,
      SubjectContext subjectContext)
      throws IOException {
    return searchLineage(
        new SearchLineageRequest()
            .withFqn(fqn)
            .withEntityType(entityType)
            .withUpstreamDepth(upstreamDepth)
            .withDownstreamDepth(downstreamDepth)
            .withQueryFilter(queryFilter)
            .withIncludeDeleted(deleted)
            .withIsConnectedVia(isConnectedVia(entityType)),
        subjectContext);
  }
}
