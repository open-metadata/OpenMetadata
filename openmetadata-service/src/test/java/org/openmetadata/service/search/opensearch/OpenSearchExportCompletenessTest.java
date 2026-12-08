package org.openmetadata.service.search.opensearch;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.MockedStatic;
import org.openmetadata.schema.api.search.SearchSettings;
import org.openmetadata.schema.settings.SettingsType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.resources.settings.SettingsCache;
import org.openmetadata.service.search.ReadOperation.SearchForExport;
import org.openmetadata.service.search.ReadPolicy;
import org.openmetadata.service.search.SearchRepository;

/** A successful HTTP response can still be incomplete; exports must not turn it into a full estate. */
class OpenSearchExportCompletenessTest {
  private MockedStatic<Entity> entities;
  private MockedStatic<SettingsCache> settings;

  @BeforeEach
  void configureSearch() throws IOException {
    entities = mockStatic(Entity.class);
    settings = mockStatic(SettingsCache.class);
    SearchRepository repository = mock(SearchRepository.class);
    when(repository.getIndexNameWithoutAlias(anyString())).thenReturn("table_search_index");
    entities.when(Entity::getSearchRepository).thenReturn(repository);
    try (var input = getClass().getResourceAsStream("/json/data/settings/searchSettings.json")) {
      SearchSettings config =
          JsonUtils.readValue(
              new String(input.readAllBytes(), StandardCharsets.UTF_8), SearchSettings.class);
      settings
          .when(() -> SettingsCache.getSetting(SettingsType.SEARCH_SETTINGS, SearchSettings.class))
          .thenReturn(config);
    }
  }

  @AfterEach
  void closeStatics() {
    settings.close();
    entities.close();
  }

  @ParameterizedTest
  @CsvSource({"true,0", "false,1", "false,0"})
  void opensearchRetriesAndRejectsPersistentIncompleteResponses(boolean timeout, int failed)
      throws IOException {
    var client = mock(os.org.opensearch.client.opensearch.OpenSearchClient.class);
    var response = opensearchResponse(timeout, failed);
    when(client.search(
            any(os.org.opensearch.client.opensearch.core.SearchRequest.class),
            eq(os.org.opensearch.client.json.JsonData.class)))
        .thenReturn(response);
    var manager = new OpenSearchSearchManager(client, null, "", null);
    if (timeout || failed > 0) {
      IOException error =
          assertThrows(
              IOException.class,
              () ->
                  manager.executeSearchForExport(
                      new SearchForExport(request()), ReadPolicy.UNRESTRICTED));
      assertTrue(error.getMessage().contains("timedOut=" + timeout));
      assertTrue(error.getMessage().contains("failedShards=" + failed));
      verify(client, times(3))
          .search(
              any(os.org.opensearch.client.opensearch.core.SearchRequest.class),
              eq(os.org.opensearch.client.json.JsonData.class));
    } else {
      assertTrue(
          manager
              .executeSearchForExport(new SearchForExport(request()), ReadPolicy.UNRESTRICTED)
              .getResults()
              .isEmpty());
      verify(client)
          .search(
              any(os.org.opensearch.client.opensearch.core.SearchRequest.class),
              eq(os.org.opensearch.client.json.JsonData.class));
    }
  }

  @Test
  void opensearchRecoversWhenRetryReturnsACompletePage() throws IOException {
    var client = mock(os.org.opensearch.client.opensearch.OpenSearchClient.class);
    when(client.search(
            any(os.org.opensearch.client.opensearch.core.SearchRequest.class),
            eq(os.org.opensearch.client.json.JsonData.class)))
        .thenReturn(opensearchResponse(true, 0), opensearchResponse(false, 0));

    var manager = new OpenSearchSearchManager(client, null, "", null);

    assertTrue(
        manager
            .executeSearchForExport(new SearchForExport(request()), ReadPolicy.UNRESTRICTED)
            .getResults()
            .isEmpty());
    verify(client, times(2))
        .search(
            any(os.org.opensearch.client.opensearch.core.SearchRequest.class),
            eq(os.org.opensearch.client.json.JsonData.class));
  }

  private static os.org.opensearch.client.opensearch.core.SearchResponse<
          os.org.opensearch.client.json.JsonData>
      opensearchResponse(boolean timeout, int failed) {
    return new os.org.opensearch.client.opensearch.core.SearchResponse.Builder<
            os.org.opensearch.client.json.JsonData>()
        .took(1)
        .timedOut(timeout)
        .shards(shards -> shards.total(1).failed(failed).successful(1 - failed))
        .hits(hits -> hits.hits(List.of()))
        .build();
  }

  private static org.openmetadata.schema.search.SearchRequest request() {
    return new org.openmetadata.schema.search.SearchRequest()
        .withIndex("di-data-assets-*")
        .withQuery("*")
        .withIncludeAggregations(false)
        .withSortFieldParam("id.keyword");
  }
}
