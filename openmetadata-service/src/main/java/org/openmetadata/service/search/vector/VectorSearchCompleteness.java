package org.openmetadata.service.search.vector;

import com.fasterxml.jackson.databind.JsonNode;

final class VectorSearchCompleteness {
  private VectorSearchCompleteness() {}

  static boolean isPartial(JsonNode response) {
    return response.path("timed_out").asBoolean()
        || response.path("_shards").path("failed").asInt() > 0;
  }
}
