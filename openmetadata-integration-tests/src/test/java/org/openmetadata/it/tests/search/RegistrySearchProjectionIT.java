package org.openmetadata.it.tests.search;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.openmetadata.it.util.OssTestServer;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.SharedResourceLocks;
import org.openmetadata.schema.search.AggregationRequest;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;

@Execution(ExecutionMode.CONCURRENT)
@ResourceLock(value = SharedResourceLocks.SEARCH_SETTINGS, mode = ResourceAccessMode.READ)
class RegistrySearchProjectionIT {
  @ParameterizedTest
  @CsvSource({
    "llmModel,usedByAgents",
    "promptTemplate,usedByAgents",
    "mcpServer,usedByApplications"
  })
  void projectsLegacyConsumerReferences(final String entityType, final String restrictedField)
      throws IOException {
    assumeFalse(OssTestServer.isExternalMode(), "Seeds a legacy document in the embedded index");
    final var repository = Entity.getSearchRepository();
    final var search = repository.getSearchClient();
    final String index = repository.getWriteIndexName(repository.getIndexMapping(entityType));
    final String id = UUID.randomUUID().toString();
    final String consumer = UUID.randomUUID().toString();
    final var document =
        Map.of(
            "id",
            id,
            "name",
            id,
            "entityType",
            entityType,
            "deleted",
            false,
            restrictedField,
            List.of(Map.of("id", consumer, "type", Entity.AI_APPLICATION)));
    // Current indexers omit the reference. Upgraded indexes can still contain it.
    search.createEntity(index, id, JsonUtils.pojoToJson(document));
    try {
      search.refreshIndex(index);
      assertEquals(
          consumer,
          querySource(SdkClients.adminClient(), entityType, id, List.of(restrictedField))
              .path(restrictedField)
              .path(0)
              .path("id")
              .asText());
      assertReaderProjections(entityType, id, restrictedField);
    } finally {
      search.deleteEntity(index, id);
    }
  }

  private static void assertReaderProjections(
      final String index, final String id, final String restrictedField) {
    final var reader = SdkClients.user2Client();
    final var mixed = List.of("name", restrictedField);
    final var hidden = List.of(restrictedField);
    final var wildcards = List.of("nam*", "usedBy*");
    final var allowed = JsonUtils.getObjectNode().put("name", id);
    final var empty = JsonUtils.getObjectNode();
    assertAll(
        () -> assertEquals(allowed, querySource(reader, index, id, mixed)),
        () -> assertEquals(empty, querySource(reader, index, id, hidden)),
        () -> assertEquals(allowed, querySource(reader, index, id, wildcards)),
        () -> assertEquals(allowed, aggregateSource(reader, index, id, mixed)),
        () -> assertEquals(empty, aggregateSource(reader, index, id, hidden)),
        () -> assertEquals(allowed, aggregateSource(reader, index, id, wildcards)));
  }

  private static JsonNode querySource(
      final OpenMetadataClient client,
      final String index,
      final String id,
      final List<String> fields) {
    final String path =
        "/v1/search/query?index="
            + index
            + "&q=id:"
            + id
            + "&include_source_fields="
            + String.join("&include_source_fields=", fields);
    final String response = client.getHttpClient().executeForString(HttpMethod.GET, path, null);
    return sourceOfHit(response, id);
  }

  private static JsonNode aggregateSource(
      final OpenMetadataClient client,
      final String index,
      final String id,
      final List<String> fields) {
    final var request =
        new AggregationRequest()
            .withIndex(index)
            .withFieldName("name.keyword")
            .withFieldValue(id)
            .withSourceFields(fields);
    final String response =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST, "/v1/search/aggregate", JsonUtils.pojoToJson(request));
    return sourceOfHit(response, id);
  }

  private static JsonNode sourceOfHit(final String response, final String id) {
    final var hits = JsonUtils.readTree(response).findParents("_id");
    assertEquals(1, hits.size(), response);
    assertEquals(id, hits.getFirst().path("_id").asText(), response);
    return hits.getFirst().path("_source");
  }
}
