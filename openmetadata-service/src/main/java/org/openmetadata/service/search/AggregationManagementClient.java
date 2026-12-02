package org.openmetadata.service.search;

import jakarta.json.JsonObject;
import jakarta.ws.rs.core.Response;
import java.io.IOException;
import org.openmetadata.schema.search.AggregationRequest;
import org.openmetadata.schema.search.SearchRequest;
import org.openmetadata.schema.tests.DataQualityReport;
import org.openmetadata.service.security.listaccess.AccessScope;

/**
 * Interface for search aggregation operations.
 * Provides methods for executing aggregation queries against search indices.
 */
public interface AggregationManagementClient {

  Response aggregate(AggregationRequest request, AccessScope scope) throws IOException;

  DataQualityReport genericAggregation(
      String query, String index, SearchAggregation aggregationMetadata, AccessScope scope)
      throws IOException;

  JsonObject aggregate(
      String query,
      String index,
      SearchAggregation searchAggregation,
      String filter,
      AccessScope scope)
      throws IOException;

  Response getEntityTypeCounts(SearchRequest request, String index, AccessScope scope)
      throws IOException;
}
