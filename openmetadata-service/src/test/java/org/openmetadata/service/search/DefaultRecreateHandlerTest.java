package org.openmetadata.service.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;
import org.openmetadata.schema.service.configuration.elasticsearch.ElasticSearchConfiguration;
import org.openmetadata.schema.system.BulkIndexOverrides;
import org.openmetadata.schema.system.EventPublisherJob;
import org.openmetadata.schema.system.IndexSettings;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.search.IndexMapping;
import org.openmetadata.service.Entity;
import org.openmetadata.service.apps.bundles.searchIndex.ReindexingMetrics;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.search.vector.VectorIndexService;

@ExtendWith(MockitoExtension.class)
@DisplayName("DefaultRecreateHandler Tests")
class DefaultRecreateHandlerTest {
  private static final String STAGED_CHUNKS = "data_asset_embeddings_chunks_g1700000000000";

  private AutoCloseable promotionRetry;

  @BeforeEach
  void retryPromotionStepsWithoutWaiting() {
    promotionRetry = DefaultRecreateHandler.usePromotionBackoffForTesting(Duration.ofMillis(1));
  }

  @AfterEach
  void restorePromotionBackoff() throws Exception {
    promotionRetry.close();
  }

  @Nested
  @DisplayName("promoteEntityIndex Tests")
  class PromoteEntityIndexTests {

    @Test
    @DisplayName("Should promote staged index with aliases from indexMapping")
    void testPromoteEntityIndexSuccess() {
      AliasState aliasState = new AliasState();
      aliasState.put(
          "table_search_index_rebuild_old", Set.of("table", "table_search_index", "all"));
      aliasState.put("table_search_index_rebuild_new", new HashSet<>());

      SearchClient client = aliasState.toMock();
      SearchRepository repo = mock(SearchRepository.class);
      when(repo.getSearchClient()).thenReturn(client);
      when(repo.getClusterAlias()).thenReturn("");

      IndexMapping indexMapping =
          IndexMapping.builder()
              .indexName("table_search_index")
              .alias("table")
              .parentAliases(List.of("all", "dataAsset"))
              .childAliases(List.of())
              .build();
      when(repo.getIndexMapping("table")).thenReturn(indexMapping);

      try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
        entityMock.when(Entity::getSearchRepository).thenReturn(repo);

        EntityReindexContext context =
            EntityReindexContext.builder()
                .entityType("table")
                .canonicalIndex("table_search_index")
                .stagedIndex("table_search_index_rebuild_new")
                .build();

        new DefaultRecreateHandler().promoteEntityIndex(context, true);
      }

      assertTrue(aliasState.deletedIndices.contains("table_search_index_rebuild_old"));
      Set<String> stagedAliases = aliasState.indexAliases.get("table_search_index_rebuild_new");
      assertTrue(stagedAliases.contains("table"));
      assertTrue(stagedAliases.contains("table_search_index"));
      assertTrue(stagedAliases.contains("all"));
      assertTrue(stagedAliases.contains("dataAsset"));
    }

    @Test
    @DisplayName("Should delete staged index on failure")
    void testPromoteEntityIndexFailure() {
      AliasState aliasState = new AliasState();
      aliasState.put("table_search_index_rebuild_new", new HashSet<>());

      SearchClient client = aliasState.toMock();
      SearchRepository repo = mock(SearchRepository.class);
      when(repo.getSearchClient()).thenReturn(client);

      try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
        entityMock.when(Entity::getSearchRepository).thenReturn(repo);

        EntityReindexContext context =
            EntityReindexContext.builder()
                .entityType("table")
                .canonicalIndex("table_search_index")
                .stagedIndex("table_search_index_rebuild_new")
                .build();

        new DefaultRecreateHandler().promoteEntityIndex(context, false);
      }

      assertTrue(aliasState.deletedIndices.contains("table_search_index_rebuild_new"));
    }

    @Test
    @DisplayName("Should stamp mapping version after successful promotion")
    void testPromoteEntityIndexStampsMappingVersion() throws Exception {
      AliasState aliasState = new AliasState();
      aliasState.put(
          "table_search_index_rebuild_old", Set.of("table", "table_search_index", "all"));
      aliasState.put("table_search_index_rebuild_new", new HashSet<>());

      SearchClient client = aliasState.toMock();
      SearchRepository repo = mock(SearchRepository.class);
      when(repo.getSearchClient()).thenReturn(client);
      when(repo.getClusterAlias()).thenReturn("");
      when(repo.getIndexMapping("table"))
          .thenReturn(
              IndexMapping.builder()
                  .indexName("table_search_index")
                  .alias("table")
                  .parentAliases(List.of("all", "dataAsset"))
                  .childAliases(List.of())
                  .build());

      IndexMappingVersionTracker tracker = mock(IndexMappingVersionTracker.class);
      try (MockedStatic<Entity> entityMock = mockStatic(Entity.class);
          MockedStatic<IndexMappingVersionTracker> trackerMock =
              mockStatic(IndexMappingVersionTracker.class)) {
        entityMock.when(Entity::getSearchRepository).thenReturn(repo);
        entityMock.when(Entity::getCollectionDAO).thenReturn(mock(CollectionDAO.class));
        trackerMock.when(() -> IndexMappingVersionTracker.create(any())).thenReturn(tracker);

        EntityReindexContext context =
            EntityReindexContext.builder()
                .entityType("table")
                .canonicalIndex("table_search_index")
                .stagedIndex("table_search_index_rebuild_new")
                .build();

        new DefaultRecreateHandler().promoteEntityIndex(context, true);
      }

      verify(tracker).updateMappingVersion("table");
    }

    @Test
    @DisplayName("A promoted staged index tells the staged chunk generation it went live")
    void aPromotedStagedIndexTellsTheChunkGenerationItWentLive() {
      AliasState aliasState = new AliasState();
      aliasState.put("table_search_index_rebuild_old", Set.of("table", "table_search_index"));
      aliasState.put("table_search_index_rebuild_new", new HashSet<>());
      SearchClient client = aliasState.toMock();
      SearchRepository repo = mock(SearchRepository.class);
      VectorIndexService vectorService = mock(VectorIndexService.class);
      when(repo.getSearchClient()).thenReturn(client);
      when(repo.getClusterAlias()).thenReturn("");
      when(repo.getVectorIndexService()).thenReturn(vectorService);
      when(repo.getIndexMapping("table"))
          .thenReturn(
              IndexMapping.builder()
                  .indexName("table_search_index")
                  .alias("table")
                  .parentAliases(List.of("all"))
                  .childAliases(List.of())
                  .build());

      try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
        entityMock.when(Entity::getSearchRepository).thenReturn(repo);
        new RecreateWithEmbeddings().promoteEntityIndex(stagedTable(), true);
      }

      verify(vectorService).markEntityTypeReindexed("table", true, STAGED_CHUNKS);
    }

    @Test
    @DisplayName("A discarded empty staged index keeps the type's live chunks")
    void aDiscardedEmptyStagedIndexKeepsTheTypesLiveChunks() {
      AliasState aliasState = new AliasState();
      aliasState.put("table_search_index_rebuild_new", new HashSet<>());
      SearchClient client = aliasState.toMock();
      when(client.getIndexedDocumentCount("table_search_index_rebuild_new")).thenReturn(0L);
      SearchRepository repo = mock(SearchRepository.class);
      VectorIndexService vectorService = mock(VectorIndexService.class);
      when(repo.getSearchClient()).thenReturn(client);
      when(repo.getVectorIndexService()).thenReturn(vectorService);

      boolean finished;
      try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
        entityMock.when(Entity::getSearchRepository).thenReturn(repo);
        finished = new RecreateWithEmbeddings().promoteEntityIndex(stagedTable(), false);
      }

      assertTrue(finished, "discarding an empty staged index is a terminal outcome");
      verify(vectorService).markEntityTypeReindexed("table", false, STAGED_CHUNKS);
    }

    private static EntityReindexContext stagedTable() {
      return EntityReindexContext.builder()
          .entityType("table")
          .canonicalIndex("table_search_index")
          .stagedIndex("table_search_index_rebuild_new")
          .stagedChunkIndex(STAGED_CHUNKS)
          .build();
    }

    @Test
    @DisplayName("Should not stamp mapping version when promotion fails")
    void testPromoteEntityIndexDoesNotStampOnFailure() throws Exception {
      AliasState aliasState = new AliasState();
      aliasState.put("table_search_index_rebuild_new", new HashSet<>());

      SearchClient client = aliasState.toMock();
      when(client.getIndexedDocumentCount("table_search_index_rebuild_new")).thenReturn(0L);
      SearchRepository repo = mock(SearchRepository.class);
      when(repo.getSearchClient()).thenReturn(client);

      IndexMappingVersionTracker tracker = mock(IndexMappingVersionTracker.class);
      try (MockedStatic<Entity> entityMock = mockStatic(Entity.class);
          MockedStatic<IndexMappingVersionTracker> trackerMock =
              mockStatic(IndexMappingVersionTracker.class)) {
        entityMock.when(Entity::getSearchRepository).thenReturn(repo);
        trackerMock.when(() -> IndexMappingVersionTracker.create(any())).thenReturn(tracker);

        EntityReindexContext context =
            EntityReindexContext.builder()
                .entityType("table")
                .canonicalIndex("table_search_index")
                .stagedIndex("table_search_index_rebuild_new")
                .build();

        new DefaultRecreateHandler().promoteEntityIndex(context, false);
      }

      verify(tracker, never()).updateMappingVersion(anyString());
    }

    @Test
    @DisplayName(
        "Should promote partial data and record success metrics when failed reindex has documents")
    void testPromoteEntityIndexPromotesPartialData() {
      AliasState aliasState = new AliasState();
      // First-install shape: canonical is a concrete index (OS/ES forbid an alias and a concrete
      // index sharing the same name, so it carries no self-alias).
      aliasState.put("table_search_index", Set.of());
      aliasState.put("table_search_index_rebuild_old", Set.of("legacy"));
      aliasState.put("table_search_index_rebuild_new", new HashSet<>());

      SearchClient client = aliasState.toMock();
      when(client.getIndexedDocumentCount("table_search_index_rebuild_new")).thenReturn(7L);

      SearchRepository repo = mock(SearchRepository.class);
      when(repo.getSearchClient()).thenReturn(client);
      when(repo.getClusterAlias()).thenReturn("");
      when(repo.getIndexMapping("table"))
          .thenReturn(
              IndexMapping.builder()
                  .indexName("table_search_index")
                  .alias("table")
                  .parentAliases(List.of("all"))
                  .childAliases(List.of())
                  .build());

      ReindexingMetrics metrics = mock(ReindexingMetrics.class);
      try (MockedStatic<Entity> entityMock = mockStatic(Entity.class);
          MockedStatic<ReindexingMetrics> metricsMock = mockStatic(ReindexingMetrics.class)) {
        entityMock.when(Entity::getSearchRepository).thenReturn(repo);
        metricsMock.when(ReindexingMetrics::getInstance).thenReturn(metrics);

        EntityReindexContext context =
            EntityReindexContext.builder()
                .entityType("table")
                .canonicalIndex("table_search_index")
                .stagedIndex("table_search_index_rebuild_new")
                .build();

        new DefaultRecreateHandler().promoteEntityIndex(context, false);
      }

      assertTrue(aliasState.deletedIndices.contains("table_search_index"));
      assertTrue(aliasState.deletedIndices.contains("table_search_index_rebuild_old"));
      assertTrue(aliasState.indexAliases.get("table_search_index_rebuild_new").contains("table"));
      assertTrue(aliasState.indexAliases.get("table_search_index_rebuild_new").contains("all"));
      verify(metrics).recordPromotionSuccess("table");
    }

    @Test
    @DisplayName("Should promote when document count cannot be determined")
    void testPromoteEntityIndexPromotesWhenDocumentCountUnknown() {
      AliasState aliasState = new AliasState();
      aliasState.put("table_search_index_rebuild_new", new HashSet<>());

      SearchClient client = aliasState.toMock();
      when(client.getIndexedDocumentCount("table_search_index_rebuild_new")).thenReturn(-1L);

      SearchRepository repo = mock(SearchRepository.class);
      when(repo.getSearchClient()).thenReturn(client);
      when(repo.getClusterAlias()).thenReturn("");
      when(repo.getIndexMapping("table")).thenReturn(null);

      try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
        entityMock.when(Entity::getSearchRepository).thenReturn(repo);

        EntityReindexContext context =
            EntityReindexContext.builder()
                .entityType("table")
                .canonicalIndex("table_search_index")
                .stagedIndex("table_search_index_rebuild_new")
                .build();

        new DefaultRecreateHandler().promoteEntityIndex(context, false);
      }

      assertTrue(aliasState.indexAliases.get("table_search_index_rebuild_new").isEmpty());
    }

    @Test
    @DisplayName("Should not promote when canonical index is null")
    void testPromoteWithNullCanonicalIndex() {
      SearchClient client = mock(SearchClient.class);
      SearchRepository repo = mock(SearchRepository.class);
      when(repo.getSearchClient()).thenReturn(client);

      try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
        entityMock.when(Entity::getSearchRepository).thenReturn(repo);

        EntityReindexContext context =
            EntityReindexContext.builder()
                .entityType("table")
                .canonicalIndex(null)
                .stagedIndex("table_search_index_rebuild_new")
                .build();

        new DefaultRecreateHandler().promoteEntityIndex(context, true);

        verify(client, never()).addAliases(anyString(), anySet());
      }
    }

    @Test
    @DisplayName("Should not promote when staged index is null")
    void testPromoteWithNullStagedIndex() {
      SearchClient client = mock(SearchClient.class);
      SearchRepository repo = mock(SearchRepository.class);
      when(repo.getSearchClient()).thenReturn(client);

      try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
        entityMock.when(Entity::getSearchRepository).thenReturn(repo);

        EntityReindexContext context =
            EntityReindexContext.builder()
                .entityType("table")
                .canonicalIndex("table_search_index")
                .stagedIndex(null)
                .build();

        new DefaultRecreateHandler().promoteEntityIndex(context, true);

        verify(client, never()).addAliases(anyString(), anySet());
      }
    }

    @Test
    @DisplayName("Should cleanup multiple old indices during promotion")
    void testCleanupMultipleOldIndices() {
      AliasState aliasState = new AliasState();
      aliasState.put("table_search_index_rebuild_1000", Set.of("table"));
      aliasState.put("table_search_index_rebuild_2000", Set.of("table"));
      aliasState.put("table_search_index_rebuild_3000", new HashSet<>());

      SearchClient client = aliasState.toMock();
      SearchRepository repo = mock(SearchRepository.class);
      when(repo.getSearchClient()).thenReturn(client);
      when(repo.getClusterAlias()).thenReturn("");

      IndexMapping indexMapping =
          IndexMapping.builder()
              .indexName("table_search_index")
              .alias("table")
              .parentAliases(List.of("all"))
              .childAliases(List.of())
              .build();
      when(repo.getIndexMapping("table")).thenReturn(indexMapping);

      try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
        entityMock.when(Entity::getSearchRepository).thenReturn(repo);

        EntityReindexContext context =
            EntityReindexContext.builder()
                .entityType("table")
                .canonicalIndex("table_search_index")
                .stagedIndex("table_search_index_rebuild_3000")
                .build();

        new DefaultRecreateHandler().promoteEntityIndex(context, true);
      }

      assertTrue(aliasState.deletedIndices.contains("table_search_index_rebuild_1000"));
      assertTrue(aliasState.deletedIndices.contains("table_search_index_rebuild_2000"));
      assertFalse(aliasState.deletedIndices.contains("table_search_index_rebuild_3000"));
    }

    @Test
    @DisplayName("Should stop promotion when alias swap fails")
    void testPromoteEntityIndexStopsWhenAliasSwapFails() {
      AliasState aliasState = new AliasState();
      aliasState.put("table_search_index_rebuild_old", Set.of("table"));
      aliasState.put("table_search_index_rebuild_new", new HashSet<>());

      SearchClient client = aliasState.toMock();
      when(client.swapAliases(anySet(), anyString(), anySet(), anySet())).thenReturn(false);

      SearchRepository repo = mock(SearchRepository.class);
      when(repo.getSearchClient()).thenReturn(client);
      when(repo.getClusterAlias()).thenReturn("");
      when(repo.getIndexMapping("table"))
          .thenReturn(
              IndexMapping.builder()
                  .indexName("table_search_index")
                  .alias("table")
                  .parentAliases(List.of("all"))
                  .childAliases(List.of())
                  .build());

      try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
        entityMock.when(Entity::getSearchRepository).thenReturn(repo);

        EntityReindexContext context =
            EntityReindexContext.builder()
                .entityType("table")
                .canonicalIndex("table_search_index")
                .stagedIndex("table_search_index_rebuild_new")
                .build();

        new DefaultRecreateHandler().promoteEntityIndex(context, true);
      }

      assertFalse(aliasState.deletedIndices.contains("table_search_index_rebuild_old"));
      assertTrue(aliasState.indexAliases.get("table_search_index_rebuild_new").isEmpty());
    }

    @Test
    @DisplayName("Should NOT delete old serving index when no aliases resolve (orphan-alias guard)")
    void testPromoteEntityIndexDoesNotOrphanAliasWhenMappingHasNoAliases() {
      AliasState aliasState = new AliasState();
      aliasState.put(
          "table_search_index_rebuild_old",
          new HashSet<>(Set.of("table", "table_search_index", "all")));
      aliasState.put("table_search_index_rebuild_new", new HashSet<>());

      SearchClient client = aliasState.toMock();
      SearchRepository repo = mock(SearchRepository.class);
      when(repo.getSearchClient()).thenReturn(client);
      when(repo.getClusterAlias()).thenReturn("");
      when(repo.getIndexMapping("table")).thenReturn(null);

      try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
        entityMock.when(Entity::getSearchRepository).thenReturn(repo);

        EntityReindexContext context =
            EntityReindexContext.builder()
                .entityType("table")
                .canonicalIndex("table_search_index")
                .stagedIndex("table_search_index_rebuild_new")
                .build();

        new DefaultRecreateHandler().promoteEntityIndex(context, true);
      }

      assertFalse(
          aliasState.deletedIndices.contains("table_search_index_rebuild_old"),
          "Old serving index must not be deleted when no alias was attached to the staged index");
      assertTrue(
          aliasState
              .indexAliases
              .get("table_search_index_rebuild_old")
              .contains("table_search_index"),
          "Canonical alias must remain resolvable on the old index after an aborted promotion");
    }

    @Test
    @DisplayName("Should handle null indexMapping gracefully")
    void testPromoteWithNullIndexMapping() {
      AliasState aliasState = new AliasState();
      aliasState.put("table_search_index_rebuild_new", new HashSet<>());

      SearchClient client = aliasState.toMock();
      SearchRepository repo = mock(SearchRepository.class);
      when(repo.getSearchClient()).thenReturn(client);
      when(repo.getClusterAlias()).thenReturn("");
      when(repo.getIndexMapping("table")).thenReturn(null);

      try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
        entityMock.when(Entity::getSearchRepository).thenReturn(repo);

        EntityReindexContext context =
            EntityReindexContext.builder()
                .entityType("table")
                .canonicalIndex("table_search_index")
                .stagedIndex("table_search_index_rebuild_new")
                .build();

        new DefaultRecreateHandler().promoteEntityIndex(context, true);
      }

      Set<String> stagedAliases = aliasState.indexAliases.get("table_search_index_rebuild_new");
      assertTrue(stagedAliases.isEmpty());
    }

    @Test
    @DisplayName("Should include cluster alias prefix in aliases")
    void testPromoteWithClusterAlias() {
      AliasState aliasState = new AliasState();
      aliasState.put("cluster_table_search_index_rebuild_new", new HashSet<>());

      SearchClient client = aliasState.toMock();
      SearchRepository repo = mock(SearchRepository.class);
      when(repo.getSearchClient()).thenReturn(client);
      when(repo.getClusterAlias()).thenReturn("cluster");

      IndexMapping indexMapping =
          IndexMapping.builder()
              .indexName("table_search_index")
              .alias("table")
              .parentAliases(List.of("all"))
              .childAliases(List.of())
              .build();
      when(repo.getIndexMapping("table")).thenReturn(indexMapping);

      try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
        entityMock.when(Entity::getSearchRepository).thenReturn(repo);

        EntityReindexContext context =
            EntityReindexContext.builder()
                .entityType("table")
                .canonicalIndex("cluster_table_search_index")
                .stagedIndex("cluster_table_search_index_rebuild_new")
                .build();

        new DefaultRecreateHandler().promoteEntityIndex(context, true);
      }

      Set<String> stagedAliases =
          aliasState.indexAliases.get("cluster_table_search_index_rebuild_new");
      assertTrue(stagedAliases.contains("cluster_table"));
      assertTrue(stagedAliases.contains("cluster_table_search_index"));
      assertTrue(stagedAliases.contains("cluster_all"));
    }

    @Test
    @DisplayName("Should swallow staged index deletion failures after failed reindex")
    void testPromoteEntityIndexSwallowsDeleteFailure() {
      SearchClient client = mock(SearchClient.class);
      when(client.getIndexedDocumentCount("table_search_index_rebuild_new")).thenReturn(0L);
      when(client.indexExists("table_search_index_rebuild_new")).thenReturn(true);
      doThrow(new IllegalStateException("delete failed"))
          .when(client)
          .deleteIndexWithBackoff("table_search_index_rebuild_new");

      SearchRepository repo = mock(SearchRepository.class);
      when(repo.getSearchClient()).thenReturn(client);

      try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
        entityMock.when(Entity::getSearchRepository).thenReturn(repo);

        EntityReindexContext context =
            EntityReindexContext.builder()
                .entityType("table")
                .canonicalIndex("table_search_index")
                .stagedIndex("table_search_index_rebuild_new")
                .build();

        new DefaultRecreateHandler().promoteEntityIndex(context, false);
      }

      verify(client).deleteIndexWithBackoff("table_search_index_rebuild_new");
    }

    @Test
    @DisplayName("Should record promotion failure metrics when promotion throws")
    void testPromoteEntityIndexRecordsPromotionFailure() {
      SearchClient client = mock(SearchClient.class);
      when(client.listIndicesByPrefix("table_search_index"))
          .thenThrow(new IllegalStateException("boom"));

      SearchRepository repo = mock(SearchRepository.class);
      when(repo.getSearchClient()).thenReturn(client);
      when(repo.getClusterAlias()).thenReturn("");
      when(repo.getIndexMapping("table"))
          .thenReturn(
              IndexMapping.builder().indexName("table_search_index").alias("table").build());

      ReindexingMetrics metrics = mock(ReindexingMetrics.class);
      try (MockedStatic<Entity> entityMock = mockStatic(Entity.class);
          MockedStatic<ReindexingMetrics> metricsMock = mockStatic(ReindexingMetrics.class)) {
        entityMock.when(Entity::getSearchRepository).thenReturn(repo);
        metricsMock.when(ReindexingMetrics::getInstance).thenReturn(metrics);

        EntityReindexContext context =
            EntityReindexContext.builder()
                .entityType("table")
                .canonicalIndex("table_search_index")
                .stagedIndex("table_search_index_rebuild_new")
                .build();

        new DefaultRecreateHandler().promoteEntityIndex(context, true);
      }

      verify(metrics).recordPromotionFailure("table");
    }
  }

  @Nested
  @DisplayName("getAliasesFromMapping Tests")
  class GetAliasesFromMappingTests {

    @Test
    @DisplayName("Should return all aliases from indexMapping")
    void testGetAliasesFromMapping() {
      AliasState aliasState = new AliasState();
      aliasState.put("table_search_index_rebuild_new", new HashSet<>());

      SearchClient client = aliasState.toMock();
      SearchRepository repo = mock(SearchRepository.class);
      when(repo.getSearchClient()).thenReturn(client);
      when(repo.getClusterAlias()).thenReturn("");

      IndexMapping indexMapping =
          IndexMapping.builder()
              .indexName("table_search_index")
              .alias("table")
              .parentAliases(List.of("all", "dataAsset"))
              .childAliases(List.of())
              .build();
      when(repo.getIndexMapping("table")).thenReturn(indexMapping);

      try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
        entityMock.when(Entity::getSearchRepository).thenReturn(repo);

        EntityReindexContext context =
            EntityReindexContext.builder()
                .entityType("table")
                .canonicalIndex("table_search_index")
                .stagedIndex("table_search_index_rebuild_new")
                .build();

        new DefaultRecreateHandler().promoteEntityIndex(context, true);
      }

      Set<String> aliases = aliasState.indexAliases.get("table_search_index_rebuild_new");
      assertEquals(4, aliases.size());
      assertTrue(aliases.contains("table"));
      assertTrue(aliases.contains("table_search_index"));
      assertTrue(aliases.contains("all"));
      assertTrue(aliases.contains("dataAsset"));
    }

    @Test
    @DisplayName("Data Insights alias survives the reindex alias swap")
    void testDataInsightAliasSurvivesReindexSwap() {
      AliasState aliasState = new AliasState();
      aliasState.put("test_case_resolution_status_search_index_rebuild_new", new HashSet<>());

      SearchClient client = aliasState.toMock();
      SearchRepository repo = mock(SearchRepository.class);
      when(repo.getSearchClient()).thenReturn(client);
      when(repo.getClusterAlias()).thenReturn("");

      IndexMapping indexMapping =
          IndexMapping.builder()
              .indexName("test_case_resolution_status_search_index")
              .alias("testCaseResolutionStatus")
              .parentAliases(List.of())
              .childAliases(List.of())
              .dataInsightAliases(List.of("di-data-assets-testcaseresolutionstatus"))
              .build();
      when(repo.getIndexMapping("testCaseResolutionStatus")).thenReturn(indexMapping);

      try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
        entityMock.when(Entity::getSearchRepository).thenReturn(repo);

        EntityReindexContext context =
            EntityReindexContext.builder()
                .entityType("testCaseResolutionStatus")
                .canonicalIndex("test_case_resolution_status_search_index")
                .stagedIndex("test_case_resolution_status_search_index_rebuild_new")
                .build();

        new DefaultRecreateHandler().promoteEntityIndex(context, true);
      }

      Set<String> aliases =
          aliasState.indexAliases.get("test_case_resolution_status_search_index_rebuild_new");
      assertTrue(
          aliases.contains("di-data-assets-testcaseresolutionstatus"),
          "Data Insights alias must follow the staged index after the reindex swap so custom "
              + "charts keep reading the reindexed data");
      assertTrue(aliases.contains("testCaseResolutionStatus"));
    }
  }

  @Nested
  @DisplayName("reCreateIndexes Tests")
  class ReCreateIndexesTests {

    @Test
    @DisplayName("Should return empty context when no entities are provided")
    void testReCreateIndexesWithEmptyEntities() {
      SearchRepository repo = mock(SearchRepository.class);

      try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
        entityMock.when(Entity::getSearchRepository).thenReturn(repo);

        ReindexContext context = new TrackingRecreateHandler().reCreateIndexes(Set.of());
        assertTrue(context.isEmpty());
      }
    }

    @Test
    @DisplayName("Should skip missing mappings and recreate mapped entities")
    void testReCreateIndexesSkipsEntitiesWithoutMappings() {
      SearchRepository repo = mock(SearchRepository.class);
      IndexMapping tableMapping =
          IndexMapping.builder().indexName("table_search_index").alias("table").build();
      when(repo.getIndexMapping("table")).thenReturn(tableMapping);
      when(repo.getIndexMapping("missing")).thenReturn(null);

      TrackingRecreateHandler handler = new TrackingRecreateHandler();
      try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
        entityMock.when(Entity::getSearchRepository).thenReturn(repo);

        ReindexContext context = handler.reCreateIndexes(Set.of("table", "missing"));

        assertTrue(context.getEntities().contains("table"));
        assertFalse(context.getEntities().contains("missing"));
        assertEquals(Set.of("table"), handler.recreatedEntities);
      }
    }

    @Test
    @DisplayName("Should recreate the column index along with the table index")
    void recreatingTablesAlsoRecreatesTheColumnIndex() {
      SearchRepository repo = repositoryWithTableAndColumnMappings(true);

      TrackingRecreateHandler handler = new TrackingRecreateHandler();
      try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
        entityMock.when(Entity::getSearchRepository).thenReturn(repo);

        handler.reCreateIndexes(Set.of("table"));
      }

      assertEquals(Set.of("table", "tableColumn"), handler.recreatedEntities);
    }

    @Test
    @DisplayName("Should not recreate the column index while column indexing is off")
    void columnIndexIsNotRecreatedWhileColumnIndexingIsOff() {
      SearchRepository repo = repositoryWithTableAndColumnMappings(false);

      TrackingRecreateHandler handler = new TrackingRecreateHandler();
      try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
        entityMock.when(Entity::getSearchRepository).thenReturn(repo);

        handler.reCreateIndexes(Set.of("table", "tableColumn"));
      }

      assertEquals(Set.of("table"), handler.recreatedEntities);
    }

    @Test
    @DisplayName("A staged index whose primaries never allocate stops setup and drops the others")
    void aStagedIndexThatNeverGetsItsPrimariesStopsTheSetupAndDropsTheOthers() {
      SearchClient client = mock(SearchClient.class);
      lenient().when(client.indexExists(contains("_rebuild_"))).thenReturn(true);
      when(client.waitForPrimaryShards(anyString(), any()))
          .thenAnswer(
              invocation ->
                  invocation.<String>getArgument(0).startsWith("glossary_term_")
                      ? Optional.of("index health was RED after 30 s")
                      : Optional.empty());
      SearchRepository repo = mock(SearchRepository.class);
      when(repo.getClusterAlias()).thenReturn("");
      when(repo.getSearchClient()).thenReturn(client);
      when(repo.getIndexMapping("table")).thenReturn(mapping("table_search_index", "table"));
      when(repo.getIndexMapping("glossaryTerm"))
          .thenReturn(mapping("glossary_term_search_index", "glossaryTerm"));
      when(repo.readIndexMapping(any(IndexMapping.class))).thenReturn("{\"mappings\":{}}");

      IllegalStateException failure;
      try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
        entityMock.when(Entity::getSearchRepository).thenReturn(repo);
        failure =
            assertThrows(
                IllegalStateException.class,
                () ->
                    new DefaultRecreateHandler()
                        .reCreateIndexes(new LinkedHashSet<>(List.of("table", "glossaryTerm"))));
      }

      assertTrue(failure.getMessage().contains("index health was RED"), failure.getMessage());
      ArgumentCaptor<String> deleted = ArgumentCaptor.forClass(String.class);
      verify(client, times(2)).deleteIndexWithBackoff(deleted.capture());
      assertTrue(deleted.getAllValues().stream().anyMatch(i -> i.startsWith("table_search_")));
      assertTrue(deleted.getAllValues().stream().anyMatch(i -> i.startsWith("glossary_term_")));
      verify(repo).unregisterStagedIndex(eq("table"), startsWith("table_search_index_rebuild_"));
      verify(repo, never()).registerStagedIndex(eq("glossaryTerm"), anyString());
    }

    @Test
    @DisplayName("A staged index that was never created stops setup instead of being written to")
    void aStagedIndexThatWasNeverCreatedStopsTheSetup() {
      SearchClient client = mock(SearchClient.class);
      SearchRepository repo = mock(SearchRepository.class);
      when(repo.getClusterAlias()).thenReturn("");
      when(repo.getSearchClient()).thenReturn(client);
      when(repo.getIndexMapping("table")).thenReturn(mapping("table_search_index", "table"));
      when(repo.readIndexMapping(any(IndexMapping.class))).thenReturn("{\"mappings\":{}}");

      IllegalStateException failure;
      try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
        entityMock.when(Entity::getSearchRepository).thenReturn(repo);
        failure =
            assertThrows(
                IllegalStateException.class,
                () -> new DefaultRecreateHandler().reCreateIndexes(Set.of("table")));
      }

      assertTrue(failure.getMessage().contains("the index does not exist"), failure.getMessage());
      verify(client, never()).waitForPrimaryShards(anyString(), any());
      verify(repo, never()).registerStagedIndex(anyString(), anyString());
    }

    private IndexMapping mapping(String indexName, String alias) {
      return IndexMapping.builder()
          .indexName(indexName)
          .alias(alias)
          .parentAliases(List.of())
          .childAliases(List.of())
          .build();
    }

    private SearchRepository repositoryWithTableAndColumnMappings(boolean columnIndexingEnabled) {
      SearchRepository repo = mock(SearchRepository.class);
      when(repo.isColumnIndexingEnabled()).thenReturn(columnIndexingEnabled);
      when(repo.getIndexMapping("table"))
          .thenReturn(
              IndexMapping.builder().indexName("table_search_index").alias("table").build());
      // Mapped either way: the setting, not a missing mapping, decides whether it is recreated.
      lenient()
          .when(repo.getIndexMapping("tableColumn"))
          .thenReturn(
              IndexMapping.builder().indexName("column_search_index").alias("tableColumn").build());
      return repo;
    }
  }

  @Nested
  @DisplayName("finalizeReindex Tests")
  class FinalizeReindexTests {

    @Test
    @DisplayName("Should promote partial data and record success when failed reindex has documents")
    void testFinalizeReindexPromotesPartialData() {
      AliasState aliasState = new AliasState();
      // Canonical is a concrete index with no aliases (the realistic first-reindex shape; OS/ES
      // forbid an alias and a concrete sharing the same name).
      aliasState.put("table_search_index", Set.of());
      aliasState.put("table_search_index_rebuild_old", Set.of("stale"));
      aliasState.put("table_search_index_rebuild_new", new HashSet<>());

      SearchClient client = aliasState.toMock();
      when(client.getIndexedDocumentCount("table_search_index_rebuild_new")).thenReturn(12L);

      SearchRepository repo = mock(SearchRepository.class);
      when(repo.getSearchClient()).thenReturn(client);
      when(repo.getClusterAlias()).thenReturn("");
      when(repo.getIndexMapping("table"))
          .thenReturn(
              IndexMapping.builder()
                  .indexName("table_search_index")
                  .alias("table")
                  .parentAliases(List.of("all"))
                  .childAliases(List.of())
                  .build());

      ReindexingMetrics metrics = mock(ReindexingMetrics.class);
      try (MockedStatic<Entity> entityMock = mockStatic(Entity.class);
          MockedStatic<ReindexingMetrics> metricsMock = mockStatic(ReindexingMetrics.class)) {
        entityMock.when(Entity::getSearchRepository).thenReturn(repo);
        metricsMock.when(ReindexingMetrics::getInstance).thenReturn(metrics);

        EntityReindexContext context =
            EntityReindexContext.builder()
                .entityType("table")
                .canonicalIndex("table_search_index")
                .activeIndex("table_search_index")
                .stagedIndex("table_search_index_rebuild_new")
                .build();

        new DefaultRecreateHandler().finalizeReindex(context, false);
      }

      assertTrue(aliasState.deletedIndices.contains("table_search_index"));
      assertTrue(aliasState.deletedIndices.contains("table_search_index_rebuild_old"));
      Set<String> stagedAliases = aliasState.indexAliases.get("table_search_index_rebuild_new");
      assertTrue(stagedAliases.contains("table"));
      assertTrue(stagedAliases.contains("table_search_index"));
      assertTrue(stagedAliases.contains("all"));
      verify(metrics).recordPromotionSuccess("table");
    }

    @Test
    @DisplayName("Should delete staged index when failed reindex has no documents")
    void testFinalizeReindexDeletesEmptyFailedStage() {
      AliasState aliasState = new AliasState();
      aliasState.put("table_search_index_rebuild_new", new HashSet<>());

      SearchClient client = aliasState.toMock();
      when(client.getIndexedDocumentCount("table_search_index_rebuild_new")).thenReturn(0L);

      SearchRepository repo = mock(SearchRepository.class);
      when(repo.getSearchClient()).thenReturn(client);

      try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
        entityMock.when(Entity::getSearchRepository).thenReturn(repo);

        EntityReindexContext context =
            EntityReindexContext.builder()
                .entityType("table")
                .canonicalIndex("table_search_index")
                .stagedIndex("table_search_index_rebuild_new")
                .build();

        new DefaultRecreateHandler().finalizeReindex(context, false);
      }

      assertTrue(aliasState.deletedIndices.contains("table_search_index_rebuild_new"));
    }

    @Test
    @DisplayName("A run stopped by a write block keeps a live index that has documents")
    void aRunStoppedByAWriteBlockKeepsTheLiveIndexAndDropsTheStagedOne() throws IOException {
      AliasState aliasState = new AliasState();
      aliasState.put("table_search_index_rebuild_old", new HashSet<>(Set.of("table", "all")));
      aliasState.put("table_search_index_rebuild_new", new HashSet<>());

      SearchClient client = aliasState.toMock();
      // The staged index has documents, so only the write-block rule can be what discards it.
      lenient()
          .when(client.getIndexedDocumentCount("table_search_index_rebuild_new"))
          .thenReturn(12L);
      withIndexStats(
          client,
          index("table_search_index_rebuild_old", 500L, "table", "all"),
          index("table_search_index_rebuild_new", 12L));

      SearchRepository repo = mock(SearchRepository.class);
      when(repo.getSearchClient()).thenReturn(client);

      boolean finalized;
      try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
        entityMock.when(Entity::getSearchRepository).thenReturn(repo);

        EntityReindexContext context =
            EntityReindexContext.builder()
                .entityType("table")
                .canonicalIndex("table_search_index")
                .originalIndex("table_search_index_rebuild_old")
                .stagedIndex("table_search_index_rebuild_new")
                .stoppedByWriteBlock(true)
                .build();

        finalized = new DefaultRecreateHandler().finalizeReindex(context, false);
      }

      assertTrue(finalized, "keeping the live index is a decision, not a failed promotion");
      assertTrue(aliasState.deletedIndices.contains("table_search_index_rebuild_new"));
      assertFalse(aliasState.deletedIndices.contains("table_search_index_rebuild_old"));
      assertTrue(aliasState.indexAliases.get("table_search_index_rebuild_old").contains("table"));
      verify(repo).unregisterStagedIndex("table", "table_search_index_rebuild_new");
    }

    @Test
    @DisplayName("A write block keeps the live index even when the counts look successful")
    void aRunStoppedByAWriteBlockKeepsTheLiveIndexEvenWhenItsCountsLookSuccessful()
        throws IOException {
      AliasState aliasState = new AliasState();
      // The shape after a first promotion: the canonical name is an alias, and it is what the
      // reindex recorded as the entity's original index.
      aliasState.put(
          "table_search_index_rebuild_old",
          new HashSet<>(Set.of("table", "all", "table_search_index")));
      aliasState.put("table_search_index_rebuild_new", new HashSet<>());

      SearchClient client = aliasState.toMock();
      // The staged index has documents, so only the write-block rule can be what discards it.
      lenient()
          .when(client.getIndexedDocumentCount("table_search_index_rebuild_new"))
          .thenReturn(12L);
      withIndexStats(
          client,
          index("table_search_index_rebuild_old", 500L, "table", "all", "table_search_index"),
          index("table_search_index_rebuild_new", 12L));

      SearchRepository repo = mock(SearchRepository.class);
      when(repo.getSearchClient()).thenReturn(client);

      boolean finalized;
      try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
        entityMock.when(Entity::getSearchRepository).thenReturn(repo);

        EntityReindexContext context =
            EntityReindexContext.builder()
                .entityType("table")
                .canonicalIndex("table_search_index")
                .originalIndex("table_search_index")
                .stagedIndex("table_search_index_rebuild_new")
                .stoppedByWriteBlock(true)
                .build();

        finalized = new DefaultRecreateHandler().finalizeReindex(context, true);
      }

      assertTrue(finalized, "keeping the live index is a decision, not a failed promotion");
      assertTrue(aliasState.deletedIndices.contains("table_search_index_rebuild_new"));
      assertFalse(aliasState.deletedIndices.contains("table_search_index_rebuild_old"));
      assertTrue(aliasState.indexAliases.get("table_search_index_rebuild_old").contains("table"));
      verify(repo).unregisterStagedIndex("table", "table_search_index_rebuild_new");
    }

    /**
     * The ES and OS clients report an HTTP error (a 403, or a 429 from the overloaded cluster) as a
     * runtime exception. Live documents that cannot be read are unknown, not absent: the live index
     * is kept, and the staged one is still dropped and unregistered so live writes stop going to it.
     */
    @Test
    @DisplayName("A write block keeps a live index whose stats cannot be read")
    void aRunStoppedByAWriteBlockKeepsALiveIndexItCannotCount() throws IOException {
      SearchClient client = mock(SearchClient.class);
      when(client.servedDocumentCount(anySet(), anyString())).thenCallRealMethod();
      when(client.getAllIndexStats())
          .thenThrow(new IllegalStateException("429 Too Many Requests: cluster_block_exception"));
      lenient().when(client.indexExists("table_search_index_rebuild_new")).thenReturn(true);
      SearchRepository repo = mock(SearchRepository.class);
      when(repo.getSearchClient()).thenReturn(client);

      try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
        entityMock.when(Entity::getSearchRepository).thenReturn(repo);

        new DefaultRecreateHandler().finalizeReindex(writeBlockedTableContext(), false);
      }

      verify(client).deleteIndexWithBackoff("table_search_index_rebuild_new");
      verify(repo).unregisterStagedIndex("table", "table_search_index_rebuild_new");
      verify(client, never()).swapAliases(any(), anyString(), any());
      verify(client, never()).swapAliases(any(), anyString(), any(), any());
    }

    /**
     * Alias and exists lookups answer "nothing" when they fail. The live index is read from the
     * same stats that count it, so lookups failing on an overloaded cluster cannot make a populated
     * live index look absent and let the partial staged one replace it.
     */
    @Test
    @DisplayName("A write block keeps the live index even when its name lookups fail")
    void aRunStoppedByAWriteBlockKeepsTheLiveIndexWhenItsLookupsFail() throws IOException {
      AliasState aliasState = new AliasState();
      aliasState.put(
          "table_search_index_rebuild_old",
          new HashSet<>(Set.of("table", "all", "table_search_index")));
      aliasState.put("table_search_index_rebuild_new", new HashSet<>());
      SearchClient client = aliasState.toMock();
      lenient().when(client.getIndicesByAlias(anyString())).thenReturn(Set.of());
      lenient().when(client.indexExists("table_search_index")).thenReturn(false);
      lenient()
          .when(client.getIndexedDocumentCount("table_search_index_rebuild_new"))
          .thenReturn(12L);
      withIndexStats(
          client,
          index("table_search_index_rebuild_old", 500L, "table", "all", "table_search_index"),
          index("table_search_index_rebuild_new", 12L));
      SearchRepository repo = mock(SearchRepository.class);
      when(repo.getSearchClient()).thenReturn(client);

      try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
        entityMock.when(Entity::getSearchRepository).thenReturn(repo);

        new DefaultRecreateHandler().finalizeReindex(writeBlockedTableContext(), false);
      }

      assertTrue(aliasState.deletedIndices.contains("table_search_index_rebuild_new"));
      assertFalse(aliasState.deletedIndices.contains("table_search_index_rebuild_old"));
      assertTrue(
          aliasState
              .indexAliases
              .get("table_search_index_rebuild_old")
              .contains("table_search_index"));
      verify(client, never()).swapAliases(any(), anyString(), any(), any());
    }

    @Test
    @DisplayName("A run stopped by a write block still promotes when nothing was live")
    void aRunStoppedByAWriteBlockPromotesItsPartialIndexWhenTheLiveOneIsEmpty() throws IOException {
      AliasState aliasState = new AliasState();
      aliasState.put("table_search_index", Set.of());
      aliasState.put("table_search_index_rebuild_new", new HashSet<>());

      SearchClient client = aliasState.toMock();
      when(client.getIndexedDocumentCount("table_search_index_rebuild_new")).thenReturn(12L);
      withIndexStats(
          client, index("table_search_index", 0L), index("table_search_index_rebuild_new", 12L));

      SearchRepository repo = mock(SearchRepository.class);
      when(repo.getSearchClient()).thenReturn(client);
      when(repo.getClusterAlias()).thenReturn("");
      when(repo.getIndexMapping("table"))
          .thenReturn(
              IndexMapping.builder()
                  .indexName("table_search_index")
                  .alias("table")
                  .parentAliases(List.of("all"))
                  .childAliases(List.of())
                  .build());

      try (MockedStatic<Entity> entityMock = mockStatic(Entity.class);
          MockedStatic<ReindexingMetrics> metricsMock = mockStatic(ReindexingMetrics.class)) {
        entityMock.when(Entity::getSearchRepository).thenReturn(repo);
        metricsMock.when(ReindexingMetrics::getInstance).thenReturn(mock(ReindexingMetrics.class));

        EntityReindexContext context =
            EntityReindexContext.builder()
                .entityType("table")
                .canonicalIndex("table_search_index")
                .originalIndex("table_search_index")
                .activeIndex("table_search_index")
                .stagedIndex("table_search_index_rebuild_new")
                .stoppedByWriteBlock(true)
                .build();

        new DefaultRecreateHandler().finalizeReindex(context, false);
      }

      assertTrue(aliasState.indexAliases.get("table_search_index_rebuild_new").contains("table"));
      assertFalse(aliasState.deletedIndices.contains("table_search_index_rebuild_new"));
    }

    @Test
    @DisplayName("Should stop cleanup when alias swap fails")
    void testFinalizeReindexStopsWhenAliasSwapFails() {
      AliasState aliasState = new AliasState();
      aliasState.put("table_search_index_rebuild_old", Set.of("table"));
      aliasState.put("table_search_index_rebuild_new", new HashSet<>());

      SearchClient client = aliasState.toMock();
      when(client.swapAliases(anySet(), anyString(), anySet(), anySet())).thenReturn(false);

      SearchRepository repo = mock(SearchRepository.class);
      when(repo.getSearchClient()).thenReturn(client);
      when(repo.getClusterAlias()).thenReturn("");
      when(repo.getIndexMapping("table"))
          .thenReturn(
              IndexMapping.builder()
                  .indexName("table_search_index")
                  .alias("table")
                  .parentAliases(List.of("all"))
                  .childAliases(List.of())
                  .build());

      try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
        entityMock.when(Entity::getSearchRepository).thenReturn(repo);

        EntityReindexContext context =
            EntityReindexContext.builder()
                .entityType("table")
                .canonicalIndex("table_search_index")
                .stagedIndex("table_search_index_rebuild_new")
                .build();

        new DefaultRecreateHandler().finalizeReindex(context, true);
      }

      assertFalse(aliasState.deletedIndices.contains("table_search_index_rebuild_old"));
      assertTrue(aliasState.indexAliases.get("table_search_index_rebuild_new").isEmpty());
    }

    @Test
    @DisplayName("Should stamp mapping version after successful finalize promotion")
    void testFinalizeReindexStampsMappingVersionOnSuccess() throws Exception {
      AliasState aliasState = new AliasState();
      aliasState.put(
          "table_search_index_rebuild_old", Set.of("table", "table_search_index", "all"));
      aliasState.put("table_search_index_rebuild_new", new HashSet<>());

      SearchClient client = aliasState.toMock();
      SearchRepository repo = mock(SearchRepository.class);
      when(repo.getSearchClient()).thenReturn(client);
      when(repo.getClusterAlias()).thenReturn("");
      when(repo.getIndexMapping("table"))
          .thenReturn(
              IndexMapping.builder()
                  .indexName("table_search_index")
                  .alias("table")
                  .parentAliases(List.of("all"))
                  .childAliases(List.of())
                  .build());

      IndexMappingVersionTracker tracker = mock(IndexMappingVersionTracker.class);
      try (MockedStatic<Entity> entityMock = mockStatic(Entity.class);
          MockedStatic<IndexMappingVersionTracker> trackerMock =
              mockStatic(IndexMappingVersionTracker.class)) {
        entityMock.when(Entity::getSearchRepository).thenReturn(repo);
        entityMock.when(Entity::getCollectionDAO).thenReturn(mock(CollectionDAO.class));
        trackerMock.when(() -> IndexMappingVersionTracker.create(any())).thenReturn(tracker);

        EntityReindexContext context =
            EntityReindexContext.builder()
                .entityType("table")
                .canonicalIndex("table_search_index")
                .stagedIndex("table_search_index_rebuild_new")
                .build();

        new DefaultRecreateHandler().finalizeReindex(context, true);
      }

      verify(tracker).updateMappingVersion("table");
    }

    @Test
    @DisplayName("Should not stamp mapping version when finalize alias swap fails")
    void testFinalizeReindexDoesNotStampWhenSwapFails() throws Exception {
      AliasState aliasState = new AliasState();
      aliasState.put("table_search_index_rebuild_old", Set.of("table"));
      aliasState.put("table_search_index_rebuild_new", new HashSet<>());

      SearchClient client = aliasState.toMock();
      when(client.swapAliases(anySet(), anyString(), anySet(), anySet())).thenReturn(false);

      SearchRepository repo = mock(SearchRepository.class);
      when(repo.getSearchClient()).thenReturn(client);
      when(repo.getClusterAlias()).thenReturn("");
      when(repo.getIndexMapping("table"))
          .thenReturn(
              IndexMapping.builder()
                  .indexName("table_search_index")
                  .alias("table")
                  .parentAliases(List.of("all"))
                  .childAliases(List.of())
                  .build());

      IndexMappingVersionTracker tracker = mock(IndexMappingVersionTracker.class);
      try (MockedStatic<Entity> entityMock = mockStatic(Entity.class);
          MockedStatic<IndexMappingVersionTracker> trackerMock =
              mockStatic(IndexMappingVersionTracker.class)) {
        entityMock.when(Entity::getSearchRepository).thenReturn(repo);
        trackerMock.when(() -> IndexMappingVersionTracker.create(any())).thenReturn(tracker);

        EntityReindexContext context =
            EntityReindexContext.builder()
                .entityType("table")
                .canonicalIndex("table_search_index")
                .stagedIndex("table_search_index_rebuild_new")
                .build();

        new DefaultRecreateHandler().finalizeReindex(context, true);
      }

      verify(tracker, never()).updateMappingVersion(anyString());
    }

    @Test
    @DisplayName("Should NOT delete old serving index when finalize resolves no aliases")
    void testFinalizeReindexDoesNotOrphanAliasWhenNoAliasesResolved() {
      AliasState aliasState = new AliasState();
      aliasState.put(
          "table_search_index_rebuild_old",
          new HashSet<>(Set.of("table", "table_search_index", "all")));
      aliasState.put("table_search_index_rebuild_new", new HashSet<>());

      SearchClient client = aliasState.toMock();
      SearchRepository repo = mock(SearchRepository.class);
      when(repo.getSearchClient()).thenReturn(client);
      when(repo.getClusterAlias()).thenReturn("");
      when(repo.getIndexMapping("table")).thenReturn(null);

      try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
        entityMock.when(Entity::getSearchRepository).thenReturn(repo);

        EntityReindexContext context =
            EntityReindexContext.builder()
                .entityType("table")
                .canonicalIndex("table_search_index")
                .stagedIndex("table_search_index_rebuild_new")
                .build();

        new DefaultRecreateHandler().finalizeReindex(context, true);
      }

      assertFalse(
          aliasState.deletedIndices.contains("table_search_index_rebuild_old"),
          "Old serving index must not be deleted when finalize resolved no aliases");
      assertTrue(
          aliasState
              .indexAliases
              .get("table_search_index_rebuild_old")
              .contains("table_search_index"),
          "Canonical alias must remain resolvable on the old index after an aborted finalize");
    }

    @Test
    @DisplayName("First-install concrete canonical is removed atomically inside the swap")
    void testFinalizeReindexRemovesConcreteCanonicalAtomically() {
      AliasState aliasState = new AliasState();
      aliasState.put("table_search_index", new HashSet<>(Set.of("table", "all")));
      aliasState.put("table_search_index_rebuild_new", new HashSet<>());

      SearchClient client = aliasState.toMock();
      SearchRepository repo = mock(SearchRepository.class);
      when(repo.getSearchClient()).thenReturn(client);
      when(repo.getClusterAlias()).thenReturn("");
      when(repo.getIndexMapping("table"))
          .thenReturn(
              IndexMapping.builder()
                  .indexName("table_search_index")
                  .alias("table")
                  .parentAliases(List.of("all"))
                  .childAliases(List.of())
                  .build());

      try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
        entityMock.when(Entity::getSearchRepository).thenReturn(repo);

        EntityReindexContext context =
            EntityReindexContext.builder()
                .entityType("table")
                .canonicalIndex("table_search_index")
                .activeIndex("table_search_index")
                .stagedIndex("table_search_index_rebuild_new")
                .build();

        new DefaultRecreateHandler().finalizeReindex(context, true);
      }

      verify(client, never()).deleteIndexWithBackoff("table_search_index");
      assertFalse(aliasState.indexAliases.containsKey("table_search_index"));
      Set<String> stagedAliases = aliasState.indexAliases.get("table_search_index_rebuild_new");
      assertTrue(stagedAliases.contains("table_search_index"));
      assertTrue(stagedAliases.contains("table"));
      assertTrue(stagedAliases.contains("all"));
    }

    @Test
    @DisplayName("First-install: a failed atomic swap leaves the concrete index intact (no orphan)")
    void testFinalizeReindexFailedSwapDoesNotOrphanConcreteCanonical() {
      AliasState aliasState = new AliasState();
      aliasState.put("table_search_index", new HashSet<>(Set.of("table", "all")));
      aliasState.put("table_search_index_rebuild_new", new HashSet<>());

      SearchClient client = aliasState.toMock();
      when(client.swapAliases(anySet(), anyString(), anySet(), anySet())).thenReturn(false);

      SearchRepository repo = mock(SearchRepository.class);
      when(repo.getSearchClient()).thenReturn(client);
      when(repo.getClusterAlias()).thenReturn("");
      when(repo.getIndexMapping("table"))
          .thenReturn(
              IndexMapping.builder()
                  .indexName("table_search_index")
                  .alias("table")
                  .parentAliases(List.of("all"))
                  .childAliases(List.of())
                  .build());

      try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
        entityMock.when(Entity::getSearchRepository).thenReturn(repo);

        EntityReindexContext context =
            EntityReindexContext.builder()
                .entityType("table")
                .canonicalIndex("table_search_index")
                .activeIndex("table_search_index")
                .stagedIndex("table_search_index_rebuild_new")
                .build();

        new DefaultRecreateHandler().finalizeReindex(context, true);
      }

      verify(client, never()).deleteIndexWithBackoff("table_search_index");
      assertTrue(aliasState.indexAliases.containsKey("table_search_index"));
      assertTrue(aliasState.indexAliases.get("table_search_index").contains("table"));
      assertFalse(aliasState.deletedIndices.contains("table_search_index"));
    }

    @Test
    @DisplayName("Should record promotion failure when finalize promotion throws")
    void testFinalizeReindexRecordsPromotionFailureOnException() {
      SearchClient client = mock(SearchClient.class);
      when(client.listIndicesByPrefix("table_search_index"))
          .thenThrow(new IllegalStateException("boom"));

      SearchRepository repo = mock(SearchRepository.class);
      when(repo.getSearchClient()).thenReturn(client);
      when(repo.getClusterAlias()).thenReturn("");
      when(repo.getIndexMapping("table"))
          .thenReturn(
              IndexMapping.builder().indexName("table_search_index").alias("table").build());

      ReindexingMetrics metrics = mock(ReindexingMetrics.class);
      try (MockedStatic<Entity> entityMock = mockStatic(Entity.class);
          MockedStatic<ReindexingMetrics> metricsMock = mockStatic(ReindexingMetrics.class)) {
        entityMock.when(Entity::getSearchRepository).thenReturn(repo);
        metricsMock.when(ReindexingMetrics::getInstance).thenReturn(metrics);

        EntityReindexContext context =
            EntityReindexContext.builder()
                .entityType("table")
                .canonicalIndex("table_search_index")
                .stagedIndex("table_search_index_rebuild_new")
                .build();

        new DefaultRecreateHandler().finalizeReindex(context, true);
      }

      verify(metrics).recordPromotionFailure("table");
    }

    @Test
    @DisplayName(
        "Should not delete-by-alias-name when canonical is currently an alias on a previous staged")
    void testFinalizeReindexSkipsDeleteWhenCanonicalIsAlias() {
      // After the first reindex, the canonical name (table_search_index) is an alias on the
      // previous staged index, not a concrete one. OpenSearch's listIndicesByPrefix returns the
      // alias name as one of its result keys; without the guard, finalizeReindex would attempt
      // deleteIndexWithBackoff(canonicalIndex), fail with "matches an alias" and burn ~31s of
      // exponential backoff per entity. The guard must drop the alias name from oldIndicesToDelete
      // BEFORE the delete branch fires.
      AliasState aliasState = new AliasState();
      aliasState.put(
          "table_search_index_rebuild_old",
          new HashSet<>(Set.of("table_search_index", "table", "all")));
      aliasState.put("table_search_index_rebuild_new", new HashSet<>());
      // Simulate the OpenSearch behavior where listIndicesByPrefix surfaces the alias name itself
      // among its result keys (the key in our AliasState mock is what listIndicesByPrefix returns).
      aliasState.put("table_search_index", Set.of());

      SearchClient client = aliasState.toMock();
      SearchRepository repo = mock(SearchRepository.class);
      when(repo.getSearchClient()).thenReturn(client);
      when(repo.getClusterAlias()).thenReturn("");
      when(repo.getIndexMapping("table"))
          .thenReturn(
              IndexMapping.builder()
                  .indexName("table_search_index")
                  .alias("table")
                  .parentAliases(List.of("all"))
                  .childAliases(List.of())
                  .build());

      try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
        entityMock.when(Entity::getSearchRepository).thenReturn(repo);

        EntityReindexContext context =
            EntityReindexContext.builder()
                .entityType("table")
                .canonicalIndex("table_search_index")
                .activeIndex("table_search_index_rebuild_old")
                .stagedIndex("table_search_index_rebuild_new")
                .build();

        new DefaultRecreateHandler().finalizeReindex(context, true);
      }

      verify(client, never()).deleteIndexWithBackoff("table_search_index");
      assertTrue(
          aliasState.deletedIndices.contains("table_search_index_rebuild_old"),
          "Old concrete rebuild must still be cleaned up by the swap path");
      Set<String> stagedAliases = aliasState.indexAliases.get("table_search_index_rebuild_new");
      assertTrue(
          stagedAliases.contains("table_search_index"),
          () -> "Canonical alias must end up on staged after promotion; got " + stagedAliases);
      assertTrue(
          stagedAliases.contains("table"),
          () -> "Short alias must end up on staged after promotion; got " + stagedAliases);
      assertTrue(
          stagedAliases.contains("all"),
          () -> "Parent alias must end up on staged after promotion; got " + stagedAliases);
    }

    @Test
    @DisplayName(
        "Should attach parent aliases from the mapping when the context carries none "
            + "(participant-reconstructed context)")
    void testFinalizeReindexDerivesAliasesFromMappingWhenContextHasNoAliases() {
      // Regression for the distributed-reindex alias-loss bug: a participant server reconstructs
      // the
      // ReindexContext from only the job's staged-index mapping (ReindexContext
      // .fromStagedIndexMapping), so existingAliases/parentAliases are empty. finalizeReindex must
      // still attach the column index's parent aliases (all/table/dataAsset) by re-deriving them
      // from indexMapping.json — otherwise the promoted column index drops out of the
      // dataAsset/global-search alias. Before the fix, finalize trusted
      // context.getExistingAliases()
      // (empty here) and aborted promotion without attaching any alias.
      AliasState aliasState = new AliasState();
      aliasState.put(
          "column_search_index_rebuild_old",
          new HashSet<>(Set.of("tableColumn", "column_search_index", "all", "table", "dataAsset")));
      aliasState.put("column_search_index_rebuild_new", new HashSet<>());

      SearchClient client = aliasState.toMock();
      SearchRepository repo = mock(SearchRepository.class);
      when(repo.getSearchClient()).thenReturn(client);
      when(repo.getClusterAlias()).thenReturn("");
      when(repo.isColumnIndexingEnabled()).thenReturn(true);
      when(repo.getIndexMapping("tableColumn"))
          .thenReturn(
              IndexMapping.builder()
                  .indexName("column_search_index")
                  .alias("tableColumn")
                  .parentAliases(List.of("all", "table", "dataAsset"))
                  .childAliases(List.of())
                  .build());

      try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
        entityMock.when(Entity::getSearchRepository).thenReturn(repo);

        EntityReindexContext context =
            EntityReindexContext.builder()
                .entityType("tableColumn")
                .canonicalIndex("column_search_index")
                .stagedIndex("column_search_index_rebuild_new")
                .existingAliases(new HashSet<>())
                .parentAliases(new HashSet<>())
                .build();

        new DefaultRecreateHandler().finalizeReindex(context, true);
      }

      Set<String> stagedAliases = aliasState.indexAliases.get("column_search_index_rebuild_new");
      assertTrue(stagedAliases.contains("tableColumn"));
      assertTrue(stagedAliases.contains("column_search_index"));
      assertTrue(
          stagedAliases.contains("all"),
          () -> "parent alias 'all' must be derived from the mapping; got " + stagedAliases);
      assertTrue(
          stagedAliases.contains("table"),
          () -> "parent alias 'table' must be derived from the mapping; got " + stagedAliases);
      assertTrue(
          stagedAliases.contains("dataAsset"),
          () ->
              "parent alias 'dataAsset' must be derived from the mapping — this is the regression; "
                  + "got "
                  + stagedAliases);
      assertTrue(aliasState.deletedIndices.contains("column_search_index_rebuild_old"));
    }

    @Test
    @DisplayName("Should drop a staged column index when column indexing was turned off mid-run")
    void stagedColumnIndexIsDroppedWhenColumnIndexingWasTurnedOff() {
      AliasState aliasState = new AliasState();
      aliasState.put("column_search_index_rebuild_new", new HashSet<>());

      SearchClient client = aliasState.toMock();
      SearchRepository repo = mock(SearchRepository.class);
      when(repo.getSearchClient()).thenReturn(client);
      when(repo.isColumnIndexingEnabled()).thenReturn(false);
      when(repo.getIndexMapping("tableColumn"))
          .thenReturn(
              IndexMapping.builder()
                  .indexName("column_search_index")
                  .alias("tableColumn")
                  .parentAliases(List.of("all", "table", "dataAsset"))
                  .childAliases(List.of())
                  .build());

      boolean finalized;
      try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
        entityMock.when(Entity::getSearchRepository).thenReturn(repo);

        EntityReindexContext context =
            EntityReindexContext.builder()
                .entityType("tableColumn")
                .canonicalIndex("column_search_index")
                .stagedIndex("column_search_index_rebuild_new")
                .existingAliases(new HashSet<>())
                .parentAliases(new HashSet<>())
                .build();

        finalized = new DefaultRecreateHandler().finalizeReindex(context, true);
      }

      assertTrue(finalized);
      assertTrue(aliasState.deletedIndices.contains("column_search_index_rebuild_new"));
      verify(client, never()).swapAliases(anySet(), anyString(), anySet(), anySet());
      verify(repo).unregisterStagedIndex("tableColumn", "column_search_index_rebuild_new");
    }
  }

  @Nested
  @DisplayName("recreateIndexFromMapping Tests")
  class RecreateIndexFromMappingTests {

    @Test
    @DisplayName("Should derive aliases from the mapping only, never from the live index in ES")
    void testRecreateIndexFromMappingUsesAliasTargetAsActiveIndex() {
      SearchClient client = mock(SearchClient.class);
      lenient()
          .when(client.indexExists(startsWith("table_search_index_rebuild_")))
          .thenReturn(true);
      when(client.indexExists("table_search_index")).thenReturn(false);
      when(client.getIndicesByAlias("table")).thenReturn(Set.of("table_search_index_v1"));

      SearchRepository repo = mock(SearchRepository.class);
      when(repo.getClusterAlias()).thenReturn("");
      when(repo.getSearchClient()).thenReturn(client);

      IndexMapping mapping =
          IndexMapping.builder()
              .indexName("table_search_index")
              .alias("table")
              .parentAliases(List.of("all"))
              .childAliases(List.of())
              .build();
      when(repo.readIndexMapping(mapping)).thenReturn("{\"mappings\":{}}");

      ReindexContext context = new ReindexContext();
      try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
        entityMock.when(Entity::getSearchRepository).thenReturn(repo);

        new DefaultRecreateHandler().recreateIndexFromMapping(context, mapping, "table");
      }

      assertEquals("table_search_index", context.getCanonicalIndex("table").orElseThrow());
      assertEquals("table_search_index_v1", context.getOriginalIndex("table").orElseThrow());
      // Aliases come purely from the mapping (short alias + raw index name); stray aliases on the
      // live index are never read or carried forward.
      verify(client, never()).getAliases(anyString());
      assertTrue(context.getExistingAliases("table").contains("table"));
      assertTrue(context.getExistingAliases("table").contains("table_search_index"));
      assertTrue(context.getParentAliases("table").contains("all"));
      assertTrue(
          context.getStagedIndex("table").orElseThrow().startsWith("table_search_index_rebuild_"));
    }

    @Test
    @DisplayName("Should rebuild from scratch when no active index or alias exists")
    void testRecreateIndexFromMappingBuildsFromScratch() {
      SearchClient client = mock(SearchClient.class);
      lenient()
          .when(client.indexExists(startsWith("table_search_index_rebuild_")))
          .thenReturn(true);
      when(client.indexExists("table_search_index")).thenReturn(false);
      when(client.getIndicesByAlias("table")).thenReturn(Set.of());

      SearchRepository repo = mock(SearchRepository.class);
      when(repo.getClusterAlias()).thenReturn("");
      when(repo.getSearchClient()).thenReturn(client);

      IndexMapping mapping =
          IndexMapping.builder().indexName("table_search_index").alias("table").build();
      when(repo.readIndexMapping(mapping)).thenReturn("{\"mappings\":{}}");

      ReindexContext context = new ReindexContext();
      try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
        entityMock.when(Entity::getSearchRepository).thenReturn(repo);

        new DefaultRecreateHandler().recreateIndexFromMapping(context, mapping, "table");
      }

      assertTrue(context.getOriginalIndex("table").isEmpty());
      assertTrue(context.getExistingAliases("table").contains("table"));
      assertTrue(context.getExistingAliases("table").contains("table_search_index"));
    }

    @Test
    @DisplayName("Should stop when mapping content cannot be read")
    void testRecreateIndexFromMappingStopsWhenMappingContentIsMissing() {
      SearchClient client = mock(SearchClient.class);
      when(client.indexExists("table_search_index")).thenReturn(true);

      SearchRepository repo = mock(SearchRepository.class);
      when(repo.getClusterAlias()).thenReturn("");
      when(repo.getSearchClient()).thenReturn(client);

      IndexMapping mapping =
          IndexMapping.builder().indexName("table_search_index").alias("table").build();
      when(repo.readIndexMapping(mapping)).thenReturn(null);

      ReindexContext context = new ReindexContext();
      try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
        entityMock.when(Entity::getSearchRepository).thenReturn(repo);

        new DefaultRecreateHandler().recreateIndexFromMapping(context, mapping, "table");
      }

      assertTrue(context.isEmpty());
    }

    @Test
    @DisplayName("Should ignore null context and index mappings")
    void testRecreateIndexFromMappingIgnoresNullInputs() {
      DefaultRecreateHandler handler = new DefaultRecreateHandler();
      IndexMapping mapping =
          IndexMapping.builder().indexName("table_search_index").alias("table").build();

      handler.recreateIndexFromMapping(new ReindexContext(), null, "table");
      handler.recreateIndexFromMapping(null, mapping, "table");

      assertNotNull(handler);
    }
  }

  private static final class TrackingRecreateHandler extends DefaultRecreateHandler {
    private final Set<String> recreatedEntities = new HashSet<>();

    @Override
    protected void recreateIndexFromMapping(
        ReindexContext context, IndexMapping indexMapping, String entityType) {
      recreatedEntities.add(entityType);
      context.add(entityType, "canonical", "active", "staged", Set.of("alias"), "alias", List.of());
    }
  }

  /** Serves the real live-document read from these index stats. */
  private static void withIndexStats(SearchClient client, IndexManagementClient.IndexStats... stats)
      throws IOException {
    when(client.servedDocumentCount(anySet(), anyString())).thenCallRealMethod();
    when(client.getAllIndexStats()).thenReturn(List.of(stats));
  }

  private static IndexManagementClient.IndexStats index(
      String name, long documents, String... aliases) {
    return new IndexManagementClient.IndexStats(
        name, documents, documents, 1, 0, 0L, "GREEN", Set.of(aliases));
  }

  private static EntityReindexContext writeBlockedTableContext() {
    return EntityReindexContext.builder()
        .entityType("table")
        .canonicalIndex("table_search_index")
        .originalIndex("table_search_index")
        .stagedIndex("table_search_index_rebuild_new")
        .stoppedByWriteBlock(true)
        .build();
  }

  private static class AliasState {
    final Map<String, Set<String>> indexAliases = new HashMap<>();
    final Set<String> deletedIndices = new HashSet<>();

    void put(String indexName, Set<String> aliases) {
      indexAliases.put(indexName, new HashSet<>(aliases));
    }

    SearchClient toMock() {
      SearchClient client = mock(SearchClient.class);

      lenient().when(client.isClientAvailable()).thenReturn(true);
      lenient()
          .when(client.getSearchType())
          .thenReturn(ElasticSearchConfiguration.SearchType.ELASTICSEARCH);
      lenient()
          .when(client.indexExists(anyString()))
          .thenAnswer(invocation -> indexAliases.containsKey(invocation.getArgument(0)));
      lenient()
          .when(client.getAliases(anyString()))
          .thenAnswer(
              invocation ->
                  new HashSet<>(indexAliases.getOrDefault(invocation.getArgument(0), Set.of())));
      lenient()
          .when(client.getIndicesByAlias(anyString()))
          .thenAnswer(
              invocation ->
                  indexAliases.entrySet().stream()
                      .filter(e -> e.getValue().contains(invocation.getArgument(0)))
                      .map(Map.Entry::getKey)
                      .collect(Collectors.toSet()));

      lenient()
          .when(client.listIndicesByPrefix(anyString()))
          .thenAnswer(
              invocation -> {
                String prefix = invocation.getArgument(0);
                return indexAliases.keySet().stream()
                    .filter(idx -> idx.startsWith(prefix))
                    .collect(Collectors.toSet());
              });

      lenient()
          .doAnswer(
              invocation -> {
                String index = invocation.getArgument(0);
                @SuppressWarnings("unchecked")
                Set<String> aliases = new HashSet<>(invocation.getArgument(1));
                indexAliases.computeIfPresent(
                    index,
                    (k, v) -> {
                      v.removeAll(aliases);
                      return v;
                    });
                return null;
              })
          .when(client)
          .removeAliases(anyString(), anySet());

      lenient()
          .doAnswer(
              invocation -> {
                String index = invocation.getArgument(0);
                @SuppressWarnings("unchecked")
                Set<String> aliases = new HashSet<>(invocation.getArgument(1));
                indexAliases.computeIfAbsent(index, k -> new HashSet<>()).addAll(aliases);
                return null;
              })
          .when(client)
          .addAliases(anyString(), anySet());

      lenient()
          .doAnswer(
              invocation -> {
                String index = invocation.getArgument(0);
                indexAliases.remove(index);
                deletedIndices.add(index);
                return null;
              })
          .when(client)
          .deleteIndex(anyString());

      lenient()
          .doAnswer(
              invocation -> {
                String index = invocation.getArgument(0);
                indexAliases.remove(index);
                deletedIndices.add(index);
                return null;
              })
          .when(client)
          .deleteIndexWithBackoff(anyString());

      // Atomic swap: remove aliases from old indices, delete any concrete indicesToRemove
      // (remove_index) and add aliases to the new index — all or nothing.
      lenient()
          .doAnswer(
              invocation -> {
                @SuppressWarnings("unchecked")
                Set<String> oldIndices = invocation.getArgument(0);
                String newIndex = invocation.getArgument(1);
                @SuppressWarnings("unchecked")
                Set<String> aliases = new HashSet<>(invocation.getArgument(2));
                @SuppressWarnings("unchecked")
                Set<String> indicesToRemove = invocation.getArgument(3);

                for (String oldIndex : oldIndices) {
                  Set<String> oldAliases = indexAliases.get(oldIndex);
                  if (oldAliases != null) {
                    oldAliases.removeAll(aliases);
                  }
                }

                for (String indexToRemove : indicesToRemove) {
                  indexAliases.remove(indexToRemove);
                  deletedIndices.add(indexToRemove);
                }

                indexAliases.computeIfAbsent(newIndex, k -> new HashSet<>()).addAll(aliases);
                return true;
              })
          .when(client)
          .swapAliases(anySet(), anyString(), anySet(), anySet());

      return client;
    }
  }

  @Nested
  @DisplayName("buildRevertJson Tests")
  class BuildRevertJsonTests {

    @Test
    @DisplayName("Returns null when both live and bulk are unset")
    void noConfig() {
      assertEquals(null, DefaultRecreateHandler.buildRevertJson(null, null));
    }

    @Test
    @DisplayName("Returns only fields the admin set when bulk overrides were not applied")
    void liveOnlyWithoutBulk() {
      org.openmetadata.schema.system.IndexSettings live =
          new org.openmetadata.schema.system.IndexSettings()
              .withRefreshInterval("30s")
              .withNumberOfReplicas(2);
      String json = DefaultRecreateHandler.buildRevertJson(live, null);
      assertNotNull(json);
      assertTrue(json.contains("\"refresh_interval\":\"30s\""));
      assertTrue(json.contains("\"number_of_replicas\":2"));
      // No bulk → no implicit safety fields
      assertFalse(json.contains("\"translog\""));
    }

    @Test
    @DisplayName("Bulk override + missing live: revert fills safe defaults for every bulk field")
    void bulkOverrideTriggersFullRevert() {
      org.openmetadata.schema.system.BulkIndexOverrides bulk =
          new BulkIndexOverrides()
              .withRefreshInterval("-1")
              .withNumberOfReplicas(0)
              .withTranslogDurability(
                  org.openmetadata.schema.system.BulkIndexOverrides.TranslogDurability.ASYNC)
              .withTranslogSyncInterval("30s");
      String json = DefaultRecreateHandler.buildRevertJson(null, bulk);
      assertNotNull(json);
      // Every field bulk touched gets a safe live default — never the bulk value.
      assertTrue(json.contains("\"refresh_interval\":\"1s\""));
      assertTrue(json.contains("\"number_of_replicas\":1"));
      // Translog fields land in a nested object — what the OS/ES typed IndexSettings
      // model expects when its _DESERIALIZER parses the body.
      assertTrue(json.contains("\"translog\":{"));
      assertTrue(json.contains("\"durability\":\"request\""));
      assertTrue(json.contains("\"sync_interval\":\"5s\""));
    }

    @Test
    @DisplayName(
        "Partial live + full bulk: live values win, bulk-only fields fall back to defaults")
    void partialLiveOverridesBulk() {
      // Admin only set translogDurability on live; bulk disabled refresh, replicas, both translog
      // fields. Expectation: translogDurability comes from live; the rest fall back to safe
      // defaults (NOT bulk values).
      org.openmetadata.schema.system.IndexSettings live =
          new org.openmetadata.schema.system.IndexSettings()
              .withTranslogDurability(
                  org.openmetadata.schema.system.IndexSettings.TranslogDurability.REQUEST);
      org.openmetadata.schema.system.BulkIndexOverrides bulk =
          new BulkIndexOverrides()
              .withRefreshInterval("-1")
              .withNumberOfReplicas(0)
              .withTranslogDurability(
                  org.openmetadata.schema.system.BulkIndexOverrides.TranslogDurability.ASYNC)
              .withTranslogSyncInterval("30s");
      String json = DefaultRecreateHandler.buildRevertJson(live, bulk);
      assertNotNull(json);
      assertTrue(json.contains("\"refresh_interval\":\"1s\""));
      assertTrue(json.contains("\"number_of_replicas\":1"));
      // Translog fields land in a nested object — what the OS/ES typed IndexSettings
      // model expects when its _DESERIALIZER parses the body.
      assertTrue(json.contains("\"translog\":{"));
      assertTrue(json.contains("\"durability\":\"request\""));
      assertTrue(json.contains("\"sync_interval\":\"5s\""));
    }

    @Test
    @DisplayName("Live refresh_interval '-1' is never applied as a live value (guard -> 1s)")
    void liveRefreshDisabledIsOverriddenToDefault() {
      // Misconfiguration: liveIndexSettings.refreshInterval is "-1" (refresh disabled) — e.g.
      // copied from the bulk side or a stale saved config. Without the guard the revert would
      // faithfully re-apply "-1" to the promoted index, leaving it unsearchable until a manual
      // _refresh (the "reindex finishes but the page is empty" symptom). The revert must override
      // it back to the near-real-time default.
      org.openmetadata.schema.system.IndexSettings live =
          new org.openmetadata.schema.system.IndexSettings().withRefreshInterval("-1");
      org.openmetadata.schema.system.BulkIndexOverrides bulk =
          new BulkIndexOverrides().withRefreshInterval("-1");
      String json = DefaultRecreateHandler.buildRevertJson(live, bulk);
      assertNotNull(json);
      assertTrue(json.contains("\"refresh_interval\":\"1s\""));
      assertFalse(json.contains("\"refresh_interval\":\"-1\""));
    }

    @Test
    @DisplayName("Bulk JSON properly escapes admin-supplied string values")
    void bulkSettingsEscapesQuotesInValues() {
      // Hostile / unusual but legal admin input — quote, backslash, newline. Naive string
      // concatenation would produce invalid JSON; Jackson must escape these.
      org.openmetadata.schema.system.BulkIndexOverrides bulk =
          new BulkIndexOverrides()
              .withRefreshInterval("3s\"; \\rogue")
              .withTranslogSyncInterval("60s\n");
      String json = DefaultRecreateHandler.buildBulkSettingsJson(bulk);
      assertNotNull(json);
      // Must round-trip parse — the strongest evidence escaping worked.
      org.openmetadata.schema.utils.JsonUtils.readTree(json);
      assertTrue(json.contains("\\\"")); // escaped quote present
      assertTrue(json.contains("\\\\")); // escaped backslash present
    }
  }

  @Nested
  @DisplayName("Staged index shard count")
  class StagedIndexShardsTests {
    private static final String MAPPING =
        "{\"settings\":{\"index\":{\"max_ngram_diff\":17}},\"mappings\":{\"properties\":{}}}";

    @Test
    @DisplayName("Unset numberOfShards keeps the mapping as it is")
    void unsetShardsKeepsMapping() {
      assertEquals(MAPPING, DefaultRecreateHandler.withNumberOfShards(MAPPING, null));
      assertEquals(
          MAPPING, DefaultRecreateHandler.withNumberOfShards(MAPPING, new IndexSettings()));
    }

    @Test
    @DisplayName("numberOfShards is added next to the mapping's own index settings")
    void shardsAreAddedToIndexSettings() {
      JsonNode body =
          JsonUtils.readTree(
              DefaultRecreateHandler.withNumberOfShards(
                  MAPPING, new IndexSettings().withNumberOfShards(1)));

      assertEquals(1, body.at("/settings/index/number_of_shards").asInt());
      assertEquals(17, body.at("/settings/index/max_ngram_diff").asInt());
      assertTrue(body.at("/mappings/properties").isObject());
    }

    @Test
    @DisplayName("A mapping without settings still gets the shard count")
    void mappingWithoutSettingsGetsShards() {
      JsonNode body =
          JsonUtils.readTree(
              DefaultRecreateHandler.withNumberOfShards(
                  "{\"mappings\":{}}", new IndexSettings().withNumberOfShards(2)));

      assertEquals(2, body.at("/settings/index/number_of_shards").asInt());
    }

    @Test
    @DisplayName("A configured shard count replaces the mapping's own pin")
    void configuredShardsReplaceMappingPin() {
      JsonNode body =
          JsonUtils.readTree(
              DefaultRecreateHandler.withNumberOfShards(
                  "{\"settings\":{\"index\":{\"number_of_shards\":1}}}",
                  new IndexSettings().withNumberOfShards(3)));

      assertEquals(3, body.at("/settings/index/number_of_shards").asInt());
    }

    @Test
    @DisplayName("A per-entity override without shards keeps the mapping, not the global value")
    void perEntityOverrideWithoutShardsKeepsMapping() {
      EventPublisherJob job =
          new EventPublisherJob()
              .withLiveIndexSettings(new IndexSettings().withNumberOfShards(3))
              .withLiveIndexSettingsByEntity(
                  Map.of("table", new IndexSettings().withNumberOfReplicas(0)));

      assertEquals(MAPPING, createStagedIndexBody(job));
    }

    @Test
    @DisplayName("Reindex creates the staged index with the per-entity shard count")
    void stagedIndexIsCreatedWithPerEntityShards() {
      EventPublisherJob job =
          new EventPublisherJob()
              .withLiveIndexSettings(new IndexSettings().withNumberOfShards(3))
              .withLiveIndexSettingsByEntity(
                  Map.of("table", new IndexSettings().withNumberOfShards(1)));

      assertEquals(
          1,
          JsonUtils.readTree(createStagedIndexBody(job))
              .at("/settings/index/number_of_shards")
              .asInt());
    }

    @Test
    @DisplayName("Nonpositive numberOfShards fails before the staged index is created")
    void nonpositiveShardsAreRejected() {
      assertThrows(
          IllegalArgumentException.class,
          () ->
              DefaultRecreateHandler.withNumberOfShards(
                  MAPPING, new IndexSettings().withNumberOfShards(0)));
      assertThrows(
          IllegalArgumentException.class,
          () ->
              DefaultRecreateHandler.withNumberOfShards(
                  MAPPING, new IndexSettings().withNumberOfShards(-1)));
    }

    private String createStagedIndexBody(EventPublisherJob job) {
      SearchRepository repo = mock(SearchRepository.class);
      SearchClient client = mock(SearchClient.class);
      IndexMapping mapping =
          IndexMapping.builder().indexName("table_search_index").alias("table").build();
      when(repo.getSearchClient()).thenReturn(client);
      when(repo.getIndexMapping("table")).thenReturn(mapping);
      when(repo.readIndexMapping(mapping)).thenReturn(MAPPING);
      when(client.getIndicesByAlias(anyString())).thenReturn(Set.of());
      when(client.indexExists("table_search_index")).thenReturn(false);
      when(client.indexExists(startsWith("table_search_index_rebuild_"))).thenReturn(true);

      try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
        entityMock.when(Entity::getSearchRepository).thenReturn(repo);
        new DefaultRecreateHandler().withJobData(job).reCreateIndexes(Set.of("table"));
      }

      ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
      verify(client).createIndex(anyString(), body.capture());
      return body.getValue();
    }
  }

  /**
   * A reindex that finished indexing failed to promote because the search cluster was slow when
   * promotion ran: the settings revert, the index listing and the alias swap each failed once and
   * the entity kept serving its pre-reindex index. Each step is now retried, and the alias never
   * moves on the strength of a step that did not complete.
   */
  @Nested
  @DisplayName("Promotion against an unsteady search cluster")
  class PromotionRetryTests {
    private static final String STAGED = "table_search_index_rebuild_new";
    private static final String OLD = "table_search_index_rebuild_old";

    private AliasState aliasState;
    private SearchClient client;

    @BeforeEach
    void servingOldIndexWithStagedReady() {
      aliasState = new AliasState();
      aliasState.put(OLD, new HashSet<>(Set.of("table", "table_search_index", "all")));
      aliasState.put(STAGED, new HashSet<>());
      client = aliasState.toMock();
    }

    @Test
    void aListingThatFailsTwiceIsRetriedAndThePromotionGoesThrough() {
      when(client.listIndicesByPrefix("table_search_index"))
          .thenThrow(new IllegalStateException("listing timed out"))
          .thenThrow(new IllegalStateException("listing timed out"))
          .thenReturn(Set.of(OLD, STAGED));

      assertTrue(promote(new DefaultRecreateHandler()));

      verify(client, times(3)).listIndicesByPrefix("table_search_index");
      assertTrue(aliasState.deletedIndices.contains(OLD));
    }

    @Test
    void anAliasSwapTheClusterRejectsUntilItRecoversStillPromotes() {
      when(client.swapAliases(anySet(), anyString(), anySet(), anySet()))
          .thenReturn(false, false, true);

      assertTrue(promote(new DefaultRecreateHandler()));

      verify(client, times(3)).swapAliases(anySet(), eq(STAGED), anySet(), anySet());
      assertTrue(aliasState.deletedIndices.contains(OLD));
    }

    @Test
    void aListingWithoutTheStagedIndexIsNotTrustedSoNoAliasMoves() {
      when(client.listIndicesByPrefix("table_search_index")).thenReturn(Set.of());

      assertFalse(promote(new DefaultRecreateHandler()));

      verify(client, never()).swapAliases(anySet(), anyString(), anySet(), anySet());
      assertTrue(aliasState.indexAliases.get(OLD).contains("table"));
      assertFalse(aliasState.deletedIndices.contains(OLD));
    }

    @Test
    void noAliasMovesWhileLiveSettingsCannotBeRestoredOnTheStagedIndex() {
      doThrow(new IllegalStateException("cluster unavailable"))
          .when(client)
          .updateIndexSettings(eq(STAGED), anyString());
      DefaultRecreateHandler handler =
          new DefaultRecreateHandler()
              .withJobData(
                  new EventPublisherJob()
                      .withBulkIndexSettings(
                          new BulkIndexOverrides()
                              .withRefreshInterval("-1")
                              .withNumberOfReplicas(0)));

      assertFalse(promote(handler));

      verify(client, times(DefaultRecreateHandler.PROMOTION_ATTEMPTS))
          .updateIndexSettings(eq(STAGED), anyString());
      verify(client, never()).swapAliases(anySet(), anyString(), anySet(), anySet());
      assertTrue(aliasState.indexAliases.get(OLD).contains("table"));
      assertFalse(aliasState.deletedIndices.contains(STAGED));
    }

    @Test
    void finalizingAnEntityRetriesTheSameSteps() {
      when(client.listIndicesByPrefix("table_search_index"))
          .thenThrow(new IllegalStateException("listing timed out"))
          .thenReturn(Set.of(OLD, STAGED));
      SearchRepository repo = repositoryFor(client);

      boolean promoted;
      try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
        entityMock.when(Entity::getSearchRepository).thenReturn(repo);
        promoted = new DefaultRecreateHandler().finalizeReindex(context(), true);
      }

      assertTrue(promoted);
      assertTrue(aliasState.deletedIndices.contains(OLD));
    }

    private boolean promote(DefaultRecreateHandler handler) {
      SearchRepository repo = repositoryFor(client);
      try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
        entityMock.when(Entity::getSearchRepository).thenReturn(repo);
        return handler.promoteEntityIndex(context(), true);
      }
    }

    private SearchRepository repositoryFor(SearchClient searchClient) {
      SearchRepository repo = mock(SearchRepository.class);
      when(repo.getSearchClient()).thenReturn(searchClient);
      // Not reached when promotion stops at the settings revert, before aliases are worked out.
      lenient().when(repo.getClusterAlias()).thenReturn("");
      lenient()
          .when(repo.getIndexMapping("table"))
          .thenReturn(
              IndexMapping.builder()
                  .indexName("table_search_index")
                  .alias("table")
                  .parentAliases(List.of("all"))
                  .childAliases(List.of())
                  .build());
      return repo;
    }

    private EntityReindexContext context() {
      return EntityReindexContext.builder()
          .entityType("table")
          .canonicalIndex("table_search_index")
          .stagedIndex(STAGED)
          .build();
    }
  }
}
