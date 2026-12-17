package org.openmetadata.service.search;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.stream.StreamSupport;

/** Reads a node's roles from {@code _nodes/stats}, the same on Elasticsearch and OpenSearch. */
public final class SearchNodeRoles {
  private static final String DATA_ROLE_PREFIX = "data";

  private SearchNodeRoles() {}

  /**
   * Whether the node holds shards: any {@code data*} role ({@code data}, {@code data_hot}, ...). A
   * node that reports no roles is taken to hold data, as on clusters that hide them.
   */
  public static boolean holdsData(JsonNode node) {
    final JsonNode roles = node.get("roles");
    return roles == null
        || !roles.isArray()
        || roles.isEmpty()
        || StreamSupport.stream(roles.spliterator(), false)
            .anyMatch(role -> role.asText().startsWith(DATA_ROLE_PREFIX));
  }
}
