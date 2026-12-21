package org.openmetadata.mcp;

import static io.modelcontextprotocol.server.McpServer.sync;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;

import com.fasterxml.jackson.databind.JsonNode;
import io.modelcontextprotocol.server.McpStatelessSyncServer;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpStatelessServerTransport;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.rdf.RdfRepository;

class RelationshipTypeToolDiscoveryTest {
  private static final String SEARCH_METADATA = "search_metadata";
  private static final String GET_ENTITY_DETAILS = "get_entity_details";

  @Test
  void existingReadToolsExplainCatalogDiscoveryWithoutRdf() {
    try (final MockedStatic<RdfRepository> repositories = mockStatic(RdfRepository.class)) {
      repositories.when(RdfRepository::getInstanceOrNull).thenReturn(null);
      final List<McpSchema.Tool> tools = new McpServer().getTools();
      assertThat(tools)
          .extracting(McpSchema.Tool::name)
          .contains(SEARCH_METADATA, GET_ENTITY_DETAILS)
          .doesNotContain("list_relationship_types");
      assertCatalogGuidance(registeredSearch(tools));
    }
  }

  private static McpSchema.Tool registeredSearch(final List<McpSchema.Tool> tools) {
    final McpStatelessSyncServer registered =
        sync(mock(McpStatelessServerTransport.class))
            .serverInfo("relationship-type-discovery-test", "1")
            .capabilities(McpSchema.ServerCapabilities.builder().tools(false).build())
            .build();
    new McpServer().addToolsToServer(registered, tools);
    return registered.listTools().stream()
        .filter(tool -> SEARCH_METADATA.equals(tool.name()))
        .findFirst()
        .orElseThrow();
  }

  private static void assertCatalogGuidance(final McpSchema.Tool search) {
    assertThat(search.annotations().readOnlyHint()).isTrue();
    assertThat(search.description())
        .contains(
            "relationshipType",
            GET_ENTITY_DETAILS,
            "RDF",
            "nextCursor",
            "query='owns'",
            "only to list all types");
    final JsonNode properties = JsonUtils.valueToTree(search).at("/inputSchema/properties");
    assertThat(properties.at("/entityType/description").asText()).contains("relationshipType");
    assertThat(properties.at("/fields/description").asText())
        .contains("rdfPredicate", "inverse", "domain", "range", "cardinality", "replacedBy");
  }
}
