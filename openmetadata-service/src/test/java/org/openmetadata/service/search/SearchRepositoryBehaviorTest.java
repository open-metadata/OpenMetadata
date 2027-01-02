package org.openmetadata.service.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.google.auth.oauth2.GoogleCredentials;
import es.co.elastic.clients.elasticsearch.ElasticsearchClient;
import jakarta.ws.rs.core.Response;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.URI;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.IntStream;
import org.apache.commons.lang3.tuple.ImmutablePair;
import org.apache.commons.lang3.tuple.Pair;
import org.jdbi.v3.core.ConnectionException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.EntityTimeSeriesInterface;
import org.openmetadata.schema.api.entityRelationship.SearchEntityRelationshipRequest;
import org.openmetadata.schema.api.entityRelationship.SearchEntityRelationshipResult;
import org.openmetadata.schema.api.lineage.EntityCountLineageRequest;
import org.openmetadata.schema.api.lineage.EsLineageData;
import org.openmetadata.schema.api.lineage.LineageAggregationRequest;
import org.openmetadata.schema.api.lineage.LineageDirection;
import org.openmetadata.schema.api.lineage.LineagePaginationInfo;
import org.openmetadata.schema.api.lineage.RelationshipRef;
import org.openmetadata.schema.api.lineage.SearchLineageRequest;
import org.openmetadata.schema.api.lineage.SearchLineageResult;
import org.openmetadata.schema.api.search.GlobalSettings;
import org.openmetadata.schema.api.search.SearchSettings;
import org.openmetadata.schema.configuration.LLMConfiguration;
import org.openmetadata.schema.configuration.LLMEmbeddingsConfig;
import org.openmetadata.schema.configuration.LLMEmbeddingsConfig.Provider;
import org.openmetadata.schema.configuration.LLMGoogleConfig;
import org.openmetadata.schema.configuration.LLMGoogleEmbeddingConfig;
import org.openmetadata.schema.dataInsight.DataInsightChartResult;
import org.openmetadata.schema.entity.classification.Tag;
import org.openmetadata.schema.entity.context.ContextMemory;
import org.openmetadata.schema.entity.context.ContextMemoryStatus;
import org.openmetadata.schema.entity.data.APIEndpoint;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.data.Pipeline;
import org.openmetadata.schema.entity.data.PipelineStatus;
import org.openmetadata.schema.entity.data.QueryCostSearchResult;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.search.AggregationRequest;
import org.openmetadata.schema.search.SearchRequest;
import org.openmetadata.schema.service.configuration.elasticsearch.ElasticSearchConfiguration;
import org.openmetadata.schema.service.configuration.elasticsearch.NaturalLanguageSearchConfiguration;
import org.openmetadata.schema.settings.SettingsType;
import org.openmetadata.schema.system.StepStats;
import org.openmetadata.schema.tests.DataQualityReport;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.tests.TestSuite;
import org.openmetadata.schema.type.AssetCertification;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.UsageDetails;
import org.openmetadata.schema.type.lineage.NodeInformation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.search.IndexMapping;
import org.openmetadata.search.IndexMappingLoader;
import org.openmetadata.service.Entity;
import org.openmetadata.service.apps.bundles.searchIndex.BulkConnectionBudget;
import org.openmetadata.service.apps.bundles.searchIndex.BulkSink;
import org.openmetadata.service.apps.bundles.searchIndex.ElasticSearchBulkSink;
import org.openmetadata.service.apps.bundles.searchIndex.IndexingFailureRecorder;
import org.openmetadata.service.apps.bundles.searchIndex.OpenSearchBulkSink;
import org.openmetadata.service.events.lifecycle.EntityLifecycleEventDispatcher;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.EntityDAO;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.QueryRepository;
import org.openmetadata.service.jdbi3.SearchReindexDAOs.SearchIndexRetryQueueDAO;
import org.openmetadata.service.jdbi3.SearchReindexDAOs.SearchIndexRetryQueueDAO.SearchIndexRetryRecord;
import org.openmetadata.service.jobs.JobDAO;
import org.openmetadata.service.resources.settings.SettingsCache;
import org.openmetadata.service.search.elasticsearch.ElasticSearchClient;
import org.openmetadata.service.search.elasticsearch.EsUtils;
import org.openmetadata.service.search.indexes.ContextMemoryIndex;
import org.openmetadata.service.search.indexes.DocBuildContext;
import org.openmetadata.service.search.indexes.PipelineExecutionIndex;
import org.openmetadata.service.search.indexes.SearchIndex;
import org.openmetadata.service.search.lineage.AbstractLineageGraphBuilder;
import org.openmetadata.service.search.lineage.LineageCacheKey;
import org.openmetadata.service.search.lineage.LineageVisibility;
import org.openmetadata.service.search.nlq.NLQService;
import org.openmetadata.service.search.nlq.NLQServiceFactory;
import org.openmetadata.service.search.opensearch.OpenSearchClient;
import org.openmetadata.service.search.scripts.SoftDeleteScript;
import org.openmetadata.service.search.security.NonNestedOwnerIndexes;
import org.openmetadata.service.search.vector.ChildChunkAccessRefresh;
import org.openmetadata.service.search.vector.ContextMemoryBodyTextContributor;
import org.openmetadata.service.search.vector.ElasticSearchVectorService;
import org.openmetadata.service.search.vector.InlineChildChunkAccessRefresh;
import org.openmetadata.service.search.vector.OpenSearchVectorService;
import org.openmetadata.service.search.vector.VectorDocBuilder;
import org.openmetadata.service.search.vector.VectorEmbeddingHandler;
import org.openmetadata.service.search.vector.VectorIndexService;
import org.openmetadata.service.search.vector.VectorSearchQueryBuilder;
import org.openmetadata.service.search.vector.client.EmbeddingClient;
import org.openmetadata.service.search.vector.client.GoogleEmbeddingClient;
import org.openmetadata.service.search.vector.client.VertexAIEmbeddingClient;
import org.openmetadata.service.security.listaccess.AccessScope;
import org.openmetadata.service.security.listaccess.AccessScope.SystemReason;
import org.openmetadata.service.security.policyevaluator.SubjectContext;
import org.openmetadata.service.util.FullyQualifiedName;
import org.slf4j.LoggerFactory;
import os.org.opensearch.client.opensearch._types.ErrorResponse;
import os.org.opensearch.client.opensearch._types.OpenSearchException;

class SearchRepositoryBehaviorTest {
  private static final String VERSION_CONFLICT = "version_conflict_engine_exception";
  private static final String ID_FIELD = "_id";
  private static final String UPDATE_CHILDREN = "updateChildren";
  private static final String UPDATE_CHILDREN_IN_BACKGROUND = "updateChildrenInBackground";
  private static final String TEST_CASE_INDEX = "cluster_test_case_search_index";
  private static final String CLUSTER = "cluster";
  private static final String TABLE_INDEX = "cluster_table_search_index";
  private static final int MOVED_TABLES_OF_THREE_PAGES = 300;
  private static final String TABLE_ID_FIELD = "table.id";
  private static final String UPDATED_AT = "updatedAt";
  private static final String DATABASE_FQN = "svc.db";
  // When the column documents were indexed, the database page read the table, and the table's
  // own owner change committed.
  private static final long COLUMNS_INDEXED = 1_000L;
  private static final long TABLE_READ_BY_THE_PAGE = 2_000L;
  private static final long TABLE_CHANGED = 3_000L;
  private static final long TABLE_CHANGED_AGAIN = 4_000L;

  private static final String GLOBAL_ALIAS = "cluster_" + SearchClient.GLOBAL_SEARCH_ALIAS;
  private static final String DATA_ASSET_ALIAS = "cluster_" + SearchClient.DATA_ASSET_SEARCH_ALIAS;
  private static final IndexMapping TABLE_MAPPING =
      IndexMapping.builder()
          .indexName("table_search_index")
          .alias("table")
          .childAliases(List.of(Entity.TABLE_COLUMN))
          .indexMappingFile("/elasticsearch/%s/table_index_mapping.json")
          .build();

  private static final IndexMapping DOMAIN_MAPPING =
      IndexMapping.builder()
          .indexName("domain_search_index")
          .alias("domain")
          .childAliases(List.of("domain_search_index"))
          .indexMappingFile("/elasticsearch/%s/domain_index_mapping.json")
          .build();

  private static final IndexMapping DATA_PRODUCT_MAPPING =
      IndexMapping.builder()
          .indexName("data_product_search_index")
          .alias("dataProduct")
          .childAliases(List.of("data_product_search_index"))
          .indexMappingFile("/elasticsearch/%s/data_product_index_mapping.json")
          .build();

  private static final IndexMapping DATABASE_SERVICE_MAPPING =
      IndexMapping.builder()
          .indexName("database_service_search_index")
          .alias("databaseService")
          .childAliases(List.of(Entity.DATABASE))
          .indexMappingFile("/elasticsearch/%s/database_service_index_mapping.json")
          .build();

  private static final IndexMapping MLMODEL_SERVICE_MAPPING =
      IndexMapping.builder()
          .indexName("mlmodel_service_search_index")
          .alias("mlModelService")
          .childAliases(List.of("mlmodel"))
          .indexMappingFile("/elasticsearch/%s/mlmodel_service_index_mapping.json")
          .build();

  private static final IndexMapping DATABASE_MAPPING =
      IndexMapping.builder()
          .indexName("database_search_index")
          .alias("database")
          .childAliases(List.of(Entity.TABLE))
          .indexMappingFile("/elasticsearch/%s/database_index_mapping.json")
          .build();

  private static final IndexMapping DATABASE_SCHEMA_MAPPING =
      IndexMapping.builder()
          .indexName("database_schema_search_index")
          .alias("databaseSchema")
          .childAliases(List.of())
          .indexMappingFile("/elasticsearch/%s/database_schema_index_mapping.json")
          .build();

  private static final IndexMapping COLUMN_MAPPING =
      IndexMapping.builder()
          .indexName("column_search_index")
          .alias("tableColumn")
          .childAliases(List.of())
          .indexMappingFile("/elasticsearch/%s/column_index_mapping.json")
          .build();

  private static final IndexMapping PAGE_MAPPING =
      IndexMapping.builder()
          .indexName("page_search_index")
          .alias("page")
          .childAliases(List.of("page_search_index"))
          .indexMappingFile("/elasticsearch/%s/page_index_mapping.json")
          .build();

  private static final IndexMapping TEST_SUITE_MAPPING =
      IndexMapping.builder()
          .indexName("test_suite_search_index")
          .alias("testSuite")
          .childAliases(List.of("test_case_search_index"))
          .indexMappingFile("/elasticsearch/%s/test_suite_index_mapping.json")
          .build();

  private static final IndexMapping TEST_CASE_MAPPING =
      IndexMapping.builder()
          .indexName("test_case_search_index")
          .alias("testCase")
          .childAliases(
              List.of(
                  Entity.TEST_CASE_RESOLUTION_STATUS, Entity.TEST_CASE_RESULT, Entity.TABLE_COLUMN))
          .indexMappingFile("/elasticsearch/%s/test_case_index_mapping.json")
          .build();

  private static final IndexMapping API_SERVICE_MAPPING =
      IndexMapping.builder()
          .indexName("api_service_search_index")
          .alias("apiService")
          .childAliases(List.of(Entity.API_COLLECTION, Entity.API_ENDPOINT))
          .indexMappingFile("/elasticsearch/%s/api_service_index_mapping.json")
          .build();

  private static final IndexMapping API_COLLECTION_MAPPING =
      IndexMapping.builder()
          .indexName("api_collection_search_index")
          .alias("apiCollection")
          .childAliases(List.of(Entity.API_ENDPOINT))
          .indexMappingFile("/elasticsearch/%s/api_collection_index_mapping.json")
          .build();

  private static final IndexMapping API_ENDPOINT_MAPPING =
      IndexMapping.builder()
          .indexName("api_endpoint_search_index")
          .alias("apiEndpoint")
          .childAliases(List.of())
          .indexMappingFile("/elasticsearch/%s/api_endpoint_index_mapping.json")
          .build();

  private static final List<String> MOCK_TIME_SERIES_ENTITY_TYPES =
      List.of(Entity.TEST_CASE_RESOLUTION_STATUS, Entity.TEST_CASE_RESULT);

  private static final List<String> MOCK_ENTITY_TYPES =
      List.of(
          Entity.TABLE,
          Entity.TABLE_COLUMN,
          Entity.GLOSSARY_TERM,
          Entity.TAG,
          Entity.PAGE,
          Entity.DOMAIN,
          Entity.DATABASE_SERVICE,
          Entity.DATABASE,
          Entity.DATABASE_SCHEMA,
          Entity.TEST_SUITE,
          Entity.TEST_CASE,
          Entity.GLOSSARY,
          Entity.CLASSIFICATION,
          Entity.API_SERVICE,
          Entity.API_COLLECTION,
          Entity.API_ENDPOINT,
          Entity.QUERY);

  private SearchClient searchClient;
  private RecordingEngine engine;
  private SearchIndexFactory searchIndexFactory;
  private SearchRepository repository;

  @BeforeEach
  void setUp() {
    searchClient = mock(SearchClient.class);
    when(searchClient.isClientAvailable()).thenReturn(true);
    engine = new RecordingEngine();
    when(searchClient.searchEngine()).thenReturn(engine);
    searchIndexFactory = mock(SearchIndexFactory.class);
    repository =
        newRepository(
            Map.ofEntries(
                Map.entry(Entity.TABLE, TABLE_MAPPING),
                Map.entry(Entity.DOMAIN, DOMAIN_MAPPING),
                Map.entry(Entity.DATA_PRODUCT, DATA_PRODUCT_MAPPING),
                Map.entry(Entity.DATABASE_SERVICE, DATABASE_SERVICE_MAPPING),
                Map.entry(Entity.MLMODEL_SERVICE, MLMODEL_SERVICE_MAPPING),
                Map.entry(Entity.TAG, TABLE_MAPPING),
                Map.entry(Entity.GLOSSARY_TERM, TABLE_MAPPING),
                Map.entry(Entity.GLOSSARY, TABLE_MAPPING),
                Map.entry(Entity.CLASSIFICATION, TABLE_MAPPING),
                Map.entry(Entity.PAGE, PAGE_MAPPING),
                Map.entry(Entity.TEST_SUITE, TEST_SUITE_MAPPING),
                Map.entry(Entity.TEST_CASE, TEST_CASE_MAPPING),
                Map.entry(Entity.QUERY, TABLE_MAPPING)),
            "cluster");
    Entity.setSearchRepository(repository);
    Entity.setJobDAO(mock(JobDAO.class));
    registerMockEntityRepositories();
    registerMockTimeSeriesRepositories();
  }

  @AfterEach
  void tearDown() {
    Entity.setSearchRepository(null);
    Entity.setJobDAO(null);
    clearMockEntityRepositories();
    clearMockTimeSeriesRepositories();
  }

  @SuppressWarnings("unchecked")
  private void registerMockEntityRepositories() {
    try {
      Field repoMapField = Entity.class.getDeclaredField("ENTITY_REPOSITORY_MAP");
      repoMapField.setAccessible(true);
      Map<String, Object> repoMap = (Map<String, Object>) repoMapField.get(null);

      for (String entityType : MOCK_ENTITY_TYPES) {
        List<PropagationDescriptor> descriptors = buildDescriptorsFor(entityType);
        EntityRepository<?> mockRepo =
            Entity.QUERY.equals(entityType)
                ? mock(QueryRepository.class)
                : mock(EntityRepository.class);
        doReturn(descriptors).when(mockRepo).getSearchPropagationDescriptors();
        doReturn(mock(EntityDAO.class)).when(mockRepo).getDao();
        doReturn(true).when(mockRepo).isSearchIndexable(any());
        repoMap.put(entityType, mockRepo);
        org.openmetadata.service.search.capability.EntityIndexCapabilityRegistry.register(
            org.openmetadata.service.search.capability.EntityIndexCapability.forEntity(entityType));
      }
    } catch (Exception e) {
      throw new RuntimeException("Failed to register mock entity repositories", e);
    }
  }

  @SuppressWarnings("unchecked")
  private void clearMockEntityRepositories() {
    try {
      Field repoMapField = Entity.class.getDeclaredField("ENTITY_REPOSITORY_MAP");
      repoMapField.setAccessible(true);
      Map<String, Object> repoMap = (Map<String, Object>) repoMapField.get(null);
      MOCK_ENTITY_TYPES.forEach(repoMap::remove);
      org.openmetadata.service.search.capability.EntityIndexCapabilityRegistry.clear();
    } catch (Exception e) {
      throw new RuntimeException("Failed to clear mock entity repositories", e);
    }
  }

  @SuppressWarnings({"unchecked", "rawtypes"})
  private void registerMockTimeSeriesRepositories() {
    try {
      Field tsMap = Entity.class.getDeclaredField("ENTITY_TS_REPOSITORY_MAP");
      tsMap.setAccessible(true);
      Map<String, Object> map = (Map<String, Object>) tsMap.get(null);
      for (String entityType : MOCK_TIME_SERIES_ENTITY_TYPES) {
        map.put(entityType, mock(org.openmetadata.service.jdbi3.EntityTimeSeriesRepository.class));
        org.openmetadata.service.search.capability.EntityIndexCapabilityRegistry.register(
            org.openmetadata.service.search.capability.EntityIndexCapability.forTimeSeries(
                entityType,
                Entity.TEST_CASE_RESOLUTION_STATUS.equals(entityType) ? "testCase.deleted" : null));
      }
    } catch (Exception e) {
      throw new RuntimeException("Failed to register mock time-series repositories", e);
    }
  }

  @SuppressWarnings("unchecked")
  private void clearMockTimeSeriesRepositories() {
    try {
      Field tsMap = Entity.class.getDeclaredField("ENTITY_TS_REPOSITORY_MAP");
      tsMap.setAccessible(true);
      Map<String, Object> map = (Map<String, Object>) tsMap.get(null);
      MOCK_TIME_SERIES_ENTITY_TYPES.forEach(map::remove);
    } catch (Exception e) {
      throw new RuntimeException("Failed to clear mock time-series repositories", e);
    }
  }

  private List<PropagationDescriptor> buildDescriptorsFor(String entityType) {
    String displayNameNestPath =
        Entity.DATABASE_SERVICE.equals(entityType)
            ? "service.displayName"
            : entityType + ".displayName";

    List<PropagationDescriptor> descriptors =
        new java.util.ArrayList<>(
            List.of(
                new PropagationDescriptor(
                    "owners", PropagationDescriptor.PropagationType.ENTITY_REFERENCE_LIST, null),
                new PropagationDescriptor(
                    "domains", PropagationDescriptor.PropagationType.ENTITY_REFERENCE_LIST, null),
                new PropagationDescriptor(
                    "followers", PropagationDescriptor.PropagationType.ENTITY_REFERENCE_LIST, null),
                new PropagationDescriptor(
                    Entity.FIELD_DISABLED,
                    PropagationDescriptor.PropagationType.SIMPLE_VALUE,
                    null),
                new PropagationDescriptor(
                    Entity.FIELD_TEST_SUITES,
                    PropagationDescriptor.PropagationType.RAW_REPLACE,
                    null),
                new PropagationDescriptor(
                    Entity.FIELD_DISPLAY_NAME,
                    PropagationDescriptor.PropagationType.NESTED_FIELD,
                    displayNameNestPath)));

    if (Entity.TABLE.equals(entityType)) {
      descriptors.add(
          new PropagationDescriptor(
                  "tags", PropagationDescriptor.PropagationType.TAG_LABEL_LIST, null)
              .inheritedTermsOnlyFor(Entity.TABLE_COLUMN));
      descriptors.add(
          new PropagationDescriptor(
                  Entity.FIELD_DATA_PRODUCTS,
                  PropagationDescriptor.PropagationType.ENTITY_REFERENCE_LIST,
                  null)
              .skipping(Entity.TABLE_COLUMN));
      descriptors.add(
          new PropagationDescriptor(
              "certification", PropagationDescriptor.PropagationType.EXTERNAL_HANDLER, null));
    } else if (Entity.GLOSSARY_TERM.equals(entityType)) {
      descriptors.add(
          new PropagationDescriptor(
              "reviewers", PropagationDescriptor.PropagationType.ENTITY_REFERENCE_LIST, null));
      descriptors.add(
          new PropagationDescriptor(
              "tags", PropagationDescriptor.PropagationType.TAG_LABEL_LIST, null));
    } else if (Entity.TAG.equals(entityType)) {
      descriptors.add(
          new PropagationDescriptor(
              "name", PropagationDescriptor.PropagationType.SIMPLE_VALUE, null));
      descriptors.add(
          new PropagationDescriptor(
              "certification", PropagationDescriptor.PropagationType.SIMPLE_VALUE, null));
    }

    return descriptors;
  }

  @Test
  void indexNameHelpersRespectClusterAlias() {
    assertEquals(
        "cluster_table_search_index,cluster_domain_search_index",
        repository.getIndexOrAliasName("table_search_index, domain_search_index"));
    assertEquals(
        "table_search_index", repository.getIndexNameWithoutAlias("cluster_table_search_index"));
  }

  /**
   * Bug regression for issue #27761: passing the entity-specific alias {@code "table"} used to
   * leak into ES alias expansion and surface tableColumn docs (because column_search_index is
   * registered with {@code "table"} as one of its aliases). Resolving the alias to its canonical
   * index name here bypasses ES's alias resolution, so the search hits exactly the table index.
   */
  @Test
  void getIndexOrAliasNameResolvesEntitySpecificAliasToCanonicalIndex() {
    assertEquals("cluster_table_search_index", repository.getIndexOrAliasName("table"));
    assertEquals("cluster_domain_search_index", repository.getIndexOrAliasName("domain"));
  }

  /**
   * When an entity's {@code entityIndexMap} key differs from its {@code alias} (the mlModel service
   * key is {@code mlmodelService} but its alias is {@code mlModelService}), a query for the alias
   * must still resolve to the single canonical index. Without alias resolution the token misses the
   * by-key lookup, passes through as a raw ES alias, and fans out to every index that carries it —
   * for {@code mlModelService} that includes {@code mlmodel_search_index}, so the response leaks
   * mlModel assets alongside the services.
   */
  @Test
  void getIndexOrAliasNameResolvesEntityAliasWhenKeyCasingDiffers() {
    assertEquals(
        "cluster_mlmodel_service_search_index", repository.getIndexOrAliasName("mlModelService"));
  }

  /**
   * Compound aliases like {@code "all"} and {@code "dataAsset"} have no entry in
   * {@code entityIndexMap} (they're meta-aliases registered against many entities at index
   * creation time). The resolver passes them through with the cluster prefix so ES expands them
   * natively — searching {@code dataAsset} should still surface every data-asset entity.
   */
  @Test
  void getIndexOrAliasNamePassesCompoundAliasesThroughForNativeESExpansion() {
    assertEquals("cluster_dataAsset", repository.getIndexOrAliasName("dataAsset"));
    assertEquals("cluster_all", repository.getIndexOrAliasName("all"));
  }

  /**
   * Defense-in-depth: a token that already carries the cluster prefix must not get prefixed
   * again. Otherwise multi-tenant deployments would 404 on
   * {@code cluster_cluster_table_search_index} if any internal code accidentally hands a
   * resolved value back to this method.
   */
  @Test
  void getIndexOrAliasNameIsIdempotentForAlreadyPrefixedTokens() {
    assertEquals(
        "cluster_table_search_index", repository.getIndexOrAliasName("cluster_table_search_index"));
  }

  @Test
  void getIndexOrAliasNameUsesDataInsightsDataStreamPrefix() {
    for (String index : List.of("di-data-assets*", "di-data-assets-*", "di-data-assets-table")) {
      assertEquals("cluster-" + index, repository.getIndexOrAliasName(index));
      assertEquals("cluster-" + index, repository.getIndexOrAliasName("cluster-" + index));
    }
  }

  @Test
  void getIndexOrAliasNamePreservesClusterAliasesStartingWithDataInsightsPrefix() {
    SearchRepository diCluster = newRepository(Map.of(), "di-data-assets-prod");
    for (String index :
        List.of("di-data-assets-prod_table_search_index", "di-data-assets-prod-di-data-assets-*")) {
      assertEquals(index, diCluster.getIndexOrAliasName(index));
    }
  }

  @Test
  void theOwnersMappingIsLookedUpOnTheIndexesAReadReaches() throws IOException {
    SearchRepository prod = newRepository(Map.of(), "prod");
    NonNestedOwnerIndexes.Found legacy =
        new NonNestedOwnerIndexes.Found(Set.of("prod-di-data-assets-legacy-000001"), true);
    when(searchClient.nonNestedOwnerIndexes("prod-di-data-assets-legacy")).thenReturn(legacy);

    assertEquals(legacy, prod.getNonNestedOwnerIndexes("di-data-assets-legacy"));
  }

  @Test
  void getIndexOrAliasNamePreservesDataInsightsWithoutClusterAlias() {
    assertEquals(
        "di-data-assets-*", newRepository(Map.of(), null).getIndexOrAliasName("di-data-assets-*"));
    assertEquals(
        "di-data-assets-table",
        newRepository(Map.of(), "").getIndexOrAliasName("di-data-assets-table"));
  }

  @Test
  void getIndexOrAliasNameResolvesMixedDataInsightsAndEntityIndexes() {
    assertEquals(
        "cluster_table_search_index,cluster-di-data-assets-*,cluster_dataAsset",
        repository.getIndexOrAliasName("table, di-data-assets-*, dataAsset"));
  }

  /**
   * Mixed input: each comma-separated token is resolved independently. Entity-specific aliases
   * resolve to canonical names; compound aliases pass through.
   */
  @Test
  void getIndexOrAliasNameResolvesEachCommaSeparatedTokenIndependently() {
    assertEquals(
        "cluster_table_search_index,cluster_dataAsset",
        repository.getIndexOrAliasName("table,dataAsset"));
  }

  /**
   * Stray-comma / empty-token input must not produce bare cluster prefixes such as
   * {@code "cluster_"}. Empty tokens are dropped; if every token is empty the original string
   * is returned unchanged so downstream ES surfaces a normal "unknown index" error instead of
   * a confusing empty-target failure.
   */
  @Test
  void getIndexOrAliasNameDropsEmptyTokensAndPreservesAllEmptyInput() {
    assertEquals("cluster_table_search_index", repository.getIndexOrAliasName("table,"));
    assertEquals(
        "cluster_table_search_index,cluster_domain_search_index",
        repository.getIndexOrAliasName("table, ,domain"));
    assertEquals(", ,", repository.getIndexOrAliasName(", ,"));
  }

  @Test
  void getEntityTypesForIndexUsesRegisteredMappings() {
    SearchRepository resolver =
        newRepository(
            Map.of(
                Entity.TABLE, TABLE_MAPPING,
                Entity.TABLE_COLUMN, COLUMN_MAPPING,
                Entity.DOMAIN, DOMAIN_MAPPING,
                Entity.MLMODEL_SERVICE, MLMODEL_SERVICE_MAPPING),
            "cluster");
    assertEquals(
        List.of("domain", "table"),
        resolver.getEntityTypesForIndex("table,domain,table_search_index"));
    assertEquals(List.of("mlmodelService"), resolver.getEntityTypesForIndex("mlModelService"));
    assertEquals(List.of(), resolver.getEntityTypesForIndex("unknown"));
  }

  @Test
  void indexExistsFallsBackToAliasLookup() {
    when(searchClient.indexExists("cluster_table_search_index")).thenReturn(false);
    when(searchClient.getIndicesByAlias("cluster_table_search_index"))
        .thenReturn(Set.of("table_v1"));

    assertTrue(repository.indexExists(TABLE_MAPPING));
  }

  @Test
  void createIndexRemovesLateAppearingAliasTargetsBeforeCreatingIndex() {
    when(searchClient.indexExists("cluster_table_search_index")).thenReturn(false);
    when(searchClient.getIndicesByAlias("cluster_table_search_index"))
        .thenReturn(Set.of(), Set.of("legacy_table_index"));

    repository.createIndex(TABLE_MAPPING);

    verify(searchClient).removeAliases("legacy_table_index", Set.of("cluster_table_search_index"));
    verify(searchClient).deleteIndex("legacy_table_index");
    verify(searchClient).createIndex(eq(TABLE_MAPPING), any(String.class));
    verify(searchClient).createAliases(TABLE_MAPPING);
  }

  @Test
  void createIndexSkipsExistingIndices() {
    when(searchClient.indexExists("cluster_table_search_index")).thenReturn(true);

    repository.createIndex(TABLE_MAPPING);

    verify(searchClient, never()).createIndex(eq(TABLE_MAPPING), any(String.class));
    verify(searchClient, never()).createAliases(TABLE_MAPPING);
  }

  @Test
  void updateIndexCreatesMissingIndexAndAliasesIt() {
    when(searchClient.indexExists("cluster_table_search_index")).thenReturn(false);
    when(searchClient.getIndicesByAlias("cluster_table_search_index")).thenReturn(Set.of());

    repository.updateIndex(TABLE_MAPPING);

    verify(searchClient).createIndex(eq(TABLE_MAPPING), any(String.class));
    verify(searchClient).createAliases(TABLE_MAPPING);
  }

  @Test
  void updateIndexUpdatesExistingIndicesInPlace() {
    when(searchClient.indexExists("cluster_table_search_index")).thenReturn(true);

    repository.updateIndex(TABLE_MAPPING);

    verify(searchClient).updateIndex(eq(TABLE_MAPPING), any(String.class));
    verify(searchClient).createAliases(TABLE_MAPPING);
  }

  @Test
  void deleteIndexRemovesAliasTargetsWhenConcreteIndexIsAbsent() {
    when(searchClient.indexExists("cluster_table_search_index")).thenReturn(false);
    when(searchClient.getIndicesByAlias("cluster_table_search_index"))
        .thenReturn(Set.of("table_v1", "table_v2"));

    repository.deleteIndex(TABLE_MAPPING);

    verify(searchClient).removeAliases("table_v1", Set.of("cluster_table_search_index"));
    verify(searchClient).removeAliases("table_v2", Set.of("cluster_table_search_index"));
    verify(searchClient).deleteIndex("table_v1");
    verify(searchClient).deleteIndex("table_v2");
  }

  @Test
  void deleteIndexDeletesConcreteIndexWhenItExists() {
    when(searchClient.indexExists("cluster_table_search_index")).thenReturn(true);

    repository.deleteIndex(TABLE_MAPPING);

    verify(searchClient).deleteIndex(TABLE_MAPPING);
  }

  @Test
  void createEntityIndexBuildsAndWritesSearchDocument() throws IOException {
    UUID entityId = UUID.randomUUID();
    EntityInterface<?> entity = mockEntity(Entity.TABLE, entityId, "orders");
    when(searchIndexFactory.buildIndex(Entity.TABLE, entity))
        .thenReturn(new MapBackedSearchIndex(entity, Map.of("name", "orders")));

    repository.createEntityIndex(entity);

    ArgumentCaptor<String> docCaptor = ArgumentCaptor.forClass(String.class);
    verify(searchClient)
        .createEntity(
            eq("cluster_table_search_index"), eq(entityId.toString()), docCaptor.capture());
    assertTrue(docCaptor.getValue().contains("\"name\":\"orders\""));
  }

  @Test
  void createEntityIndexSkipsUnsupportedTypes() throws IOException {
    repository.createEntityIndex(mockEntity("unsupported", UUID.randomUUID(), "skip-me"));

    verify(searchClient, never())
        .createEntity(any(String.class), any(String.class), any(String.class));
  }

  @Test
  void createEntityIndexDeletesStaleDocumentForNonIndexableEntity() throws IOException {
    UUID entityId = UUID.randomUUID();
    Table entity = mock(Table.class);
    when(entity.getEntityReference())
        .thenReturn(
            new EntityReference()
                .withId(entityId)
                .withType(Entity.TABLE)
                .withName("private-memory"));
    when(entity.getId()).thenReturn(entityId);
    when(entity.getFullyQualifiedName()).thenReturn("svc.db.schema.private-memory");
    EntityRepository<?> tableRepository = Entity.getEntityRepository(Entity.TABLE);
    doReturn(false).when(tableRepository).isSearchIndexable(entity);

    repository.createEntityIndex(entity);

    verify(searchClient).deleteEntity("cluster_table_search_index", entityId.toString());
    verify(searchClient, never())
        .createEntity(any(String.class), any(String.class), any(String.class));
  }

  @Test
  void createEntityIndexPreservesEntityTypeWhenSearchIsUnavailable() throws IOException {
    UUID entityId = UUID.randomUUID();
    EntityInterface<?> entity = mockEntity(Entity.TABLE, entityId, "orders");
    when(searchClient.isClientAvailable()).thenReturn(false);

    try (MockedStatic<SearchIndexRetryQueue> retryQueue = mockStatic(SearchIndexRetryQueue.class)) {
      repository.createEntityIndex(entity);

      retryQueue.verify(
          () ->
              SearchIndexRetryQueue.enqueue(
                  entityId.toString(),
                  entity.getFullyQualifiedName(),
                  Entity.TABLE,
                  "createEntityIndex: Search client unavailable"));
      verify(searchClient, never())
          .createEntity(any(String.class), any(String.class), any(String.class));
    }
  }

  @Test
  void createEntitiesIndexBulkWritesDocumentsOfTheSameType() throws IOException {
    EntityInterface<?> first = mockEntity(Entity.TABLE, UUID.randomUUID(), "orders");
    EntityInterface<?> second = mockEntity(Entity.TABLE, UUID.randomUUID(), "customers");
    when(searchIndexFactory.buildIndex(Entity.TABLE, first))
        .thenReturn(new MapBackedSearchIndex(first, Map.of("name", "orders")));
    when(searchIndexFactory.buildIndex(Entity.TABLE, second))
        .thenReturn(new MapBackedSearchIndex(second, Map.of("name", "customers")));

    repository.createEntitiesIndex(List.of(first, second));

    @SuppressWarnings("unchecked")
    ArgumentCaptor<List<Map<String, String>>> docsCaptor = ArgumentCaptor.forClass(List.class);
    verify(searchClient).createEntities(eq("cluster_table_search_index"), docsCaptor.capture());
    assertEquals(2, docsCaptor.getValue().size());
  }

  @Test
  void createEntitiesIndexDoesNotRetryNonIndexableEntitiesWhenSearchIsUnavailable()
      throws IOException {
    EntityInterface<?> hidden = mockEntity(Entity.TABLE, UUID.randomUUID(), "private-memory");
    EntityInterface<?> visible = mockEntity(Entity.TABLE, UUID.randomUUID(), "orders");
    EntityRepository<?> tableRepository = Entity.getEntityRepository(Entity.TABLE);
    doReturn(false).when(tableRepository).isSearchIndexable(hidden);
    when(searchClient.isClientAvailable()).thenReturn(false);

    try (MockedStatic<SearchIndexRetryQueue> retryQueue = mockStatic(SearchIndexRetryQueue.class)) {
      repository.createEntitiesIndex(List.of(hidden, visible));

      retryQueue.verify(
          () ->
              SearchIndexRetryQueue.enqueue(
                  visible.getId().toString(),
                  visible.getFullyQualifiedName(),
                  Entity.TABLE,
                  "createEntitiesIndex: Search client unavailable"));
      retryQueue.verify(
          () ->
              SearchIndexRetryQueue.enqueue(
                  hidden.getId().toString(),
                  hidden.getFullyQualifiedName(),
                  Entity.TABLE,
                  "createEntitiesIndex: Search client unavailable"),
          never());
    }
  }

  @Test
  void createEntitiesIndexSkipsFailedDocumentsAndContinuesBulkCreate() throws IOException {
    EntityInterface<?> broken = mockEntity(Entity.TABLE, UUID.randomUUID(), "broken");
    EntityInterface<?> valid = mockEntity(Entity.TABLE, UUID.randomUUID(), "customers");
    when(searchIndexFactory.buildIndex(Entity.TABLE, broken))
        .thenThrow(new IllegalStateException("cannot index broken entity"));
    when(searchIndexFactory.buildIndex(Entity.TABLE, valid))
        .thenReturn(new MapBackedSearchIndex(valid, Map.of("name", "customers")));

    repository.createEntitiesIndex(List.of(broken, valid));

    @SuppressWarnings("unchecked")
    ArgumentCaptor<List<Map<String, String>>> docsCaptor = ArgumentCaptor.forClass(List.class);
    verify(searchClient).createEntities(eq("cluster_table_search_index"), docsCaptor.capture());
    assertEquals(1, docsCaptor.getValue().size());
    assertEquals(
        valid.getId().toString(), docsCaptor.getValue().getFirst().keySet().iterator().next());
  }

  @Test
  void createEntitiesIndexSkipsEntityWhenIndexabilityCheckFails() throws IOException {
    EntityInterface<?> broken = mockEntity(Entity.TABLE, UUID.randomUUID(), "broken");
    EntityInterface<?> valid = mockEntity(Entity.TABLE, UUID.randomUUID(), "customers");
    when(broken.getEntityReference())
        .thenThrow(new IllegalStateException("cannot resolve entity reference"));
    when(searchIndexFactory.buildIndex(Entity.TABLE, valid))
        .thenReturn(new MapBackedSearchIndex(valid, Map.of("name", "customers")));

    repository.createEntitiesIndex(List.of(broken, valid));

    @SuppressWarnings("unchecked")
    ArgumentCaptor<List<Map<String, String>>> docsCaptor = ArgumentCaptor.forClass(List.class);
    verify(searchClient).createEntities(eq("cluster_table_search_index"), docsCaptor.capture());
    assertEquals(1, docsCaptor.getValue().size());
    assertEquals(
        valid.getId().toString(), docsCaptor.getValue().getFirst().keySet().iterator().next());
  }

  @Test
  void createEntitiesIndexSkipsBulkCreateWhenNoDocumentCanBeBuilt() throws IOException {
    EntityInterface<?> first = mockEntity(Entity.TABLE, UUID.randomUUID(), "broken_1");
    EntityInterface<?> second = mockEntity(Entity.TABLE, UUID.randomUUID(), "broken_2");
    when(searchIndexFactory.buildIndex(Entity.TABLE, first))
        .thenThrow(new IllegalStateException("cannot index first"));
    when(searchIndexFactory.buildIndex(Entity.TABLE, second))
        .thenThrow(new IllegalStateException("cannot index second"));

    repository.createEntitiesIndex(List.of(first, second));

    verify(searchClient, never()).createEntities(any(String.class), any(List.class));
  }

  @Test
  void createEntitiesIndexSkipsEmptyEntityLists() throws IOException {
    repository.createEntitiesIndex(List.of());

    verify(searchClient, never()).createEntities(any(String.class), any(List.class));
  }

  @Test
  void createTimeSeriesEntityWritesGenericTimeSeriesDocuments() throws IOException {
    EntityTimeSeriesInterface entity =
        mockTimeSeriesEntity(Entity.TABLE, UUID.randomUUID(), "orders_ts");
    when(searchIndexFactory.buildIndex(Entity.TABLE, entity))
        .thenReturn(new MapBackedSearchIndex(entity, Map.of("timestamp", 42)));

    repository.createTimeSeriesEntity(entity);

    verify(searchClient)
        .createTimeSeriesEntity(
            "cluster_table_search_index",
            entity.getId().toString(),
            JsonUtils.pojoToJson(Map.of("timestamp", 42)));
  }

  @Test
  void updateTimeSeriesEntityUsesDefaultUpdateScript() {
    EntityTimeSeriesInterface entity =
        mockTimeSeriesEntity(Entity.TABLE, UUID.randomUUID(), "orders_ts");
    when(searchIndexFactory.buildIndex(Entity.TABLE, entity))
        .thenReturn(new MapBackedSearchIndex(entity, Map.of("timestamp", 42)));

    repository.updateTimeSeriesEntity(entity);

    verify(searchClient)
        .updateEntity(
            "cluster_table_search_index",
            entity.getId().toString(),
            Map.of("timestamp", 42),
            SearchClient.DEFAULT_UPDATE_SCRIPT);
  }

  @Test
  void updateEntityIndexPropagatesWhenTagRenameAffectsChildren() throws Exception {
    SearchRepository spyRepository = spy(repository);
    Tag tag = mock(Tag.class);
    EntityReference entityReference =
        new EntityReference().withId(UUID.randomUUID()).withType(Entity.TAG);
    ChangeDescription changeDescription =
        changeDescription(
                List.of(),
                List.of(
                    new FieldChange()
                        .withName(Entity.FIELD_NAME)
                        .withOldValue("oldTag")
                        .withNewValue("newTag")),
                List.of())
            .withPreviousVersion(1.0);
    when(tag.getEntityReference()).thenReturn(entityReference);
    when(tag.getId()).thenReturn(entityReference.getId());
    when(tag.getVersion()).thenReturn(2.0);
    when(tag.getChangeDescription()).thenReturn(changeDescription);
    when(tag.getIncrementalChangeDescription()).thenReturn(null);
    when(tag.getFullyQualifiedName()).thenReturn("Classification.oldTag");
    when(searchIndexFactory.buildIndex(Entity.TAG, tag))
        .thenReturn(new MapBackedSearchIndex(tag, Map.of("name", "newTag")));
    doNothing()
        .when(spyRepository)
        .propagateInheritedFieldsToChildren(any(), any(), any(), any(), any());
    doNothing().when(spyRepository).propagateGlossaryTags(any(), any(), any());
    doNothing().when(spyRepository).propagateCertificationTags(any(), any(), any());
    doNothing().when(spyRepository).propagateToRelatedEntities(any(), any(), any(), any());

    spyRepository.updateEntityIndex(tag);

    verify(searchClient)
        .updateEntity(
            eq("cluster_table_search_index"),
            eq(entityReference.getId().toString()),
            any(Map.class),
            any(String.class));
    verify(spyRepository)
        .propagateInheritedFieldsToChildren(
            eq(Entity.TAG),
            eq(entityReference.getId().toString()),
            eq(changeDescription),
            eq(TABLE_MAPPING),
            eq(tag));
    verify(spyRepository)
        .propagateGlossaryTags(eq(Entity.TAG), eq("Classification.oldTag"), eq(changeDescription));
    verify(spyRepository)
        .propagateCertificationTags(eq(Entity.TAG), eq(tag), eq(changeDescription));
    verify(spyRepository)
        .propagateToRelatedEntities(
            eq(Entity.TAG), eq(changeDescription), eq(TABLE_MAPPING), eq(tag));
  }

  @Test
  void updateEntityIndexFencesLogicalSuiteFallbackWithItsRevision() {
    UUID testCaseId = UUID.randomUUID();
    TestCase testCase = mock(TestCase.class);
    EntityReference entityReference =
        new EntityReference().withId(testCaseId).withType(Entity.TEST_CASE);
    when(testCase.getEntityReference()).thenReturn(entityReference);
    when(testCase.getId()).thenReturn(testCaseId);
    when(testCase.getFullyQualifiedName()).thenReturn("service.testCase");
    SearchIndex searchIndex = mock(SearchIndex.class);
    when(searchIndex.buildSearchIndexDoc(any(DocBuildContext.class)))
        .thenReturn(
            Map.of(
                "name",
                "testCase",
                Entity.FIELD_TEST_SUITES,
                List.of(Map.of("id", UUID.randomUUID().toString()))));
    when(searchIndexFactory.buildIndex(Entity.TEST_CASE, testCase)).thenReturn(searchIndex);

    repository.updateEntityIndex(testCase, 17L);

    ArgumentCaptor<DocBuildContext> buildContext = ArgumentCaptor.forClass(DocBuildContext.class);
    verify(searchIndex).buildSearchIndexDoc(buildContext.capture());
    assertEquals(17L, buildContext.getValue().relationshipRevision());
    @SuppressWarnings("unchecked")
    ArgumentCaptor<Map<String, Object>> document = ArgumentCaptor.forClass(Map.class);
    ArgumentCaptor<String> script = ArgumentCaptor.forClass(String.class);
    verify(searchClient)
        .updateEntity(
            eq("cluster_test_case_search_index"),
            eq(testCaseId.toString()),
            document.capture(),
            script.capture());
    assertEquals(17L, document.getValue().get("testSuitesRevision"));
    assertEquals("testCase", document.getValue().get("name"));
    assertTrue(script.getValue().contains("params.testSuitesRevision >="));
  }

  @Test
  void updateEntityIndexFencesLogicalTestSuiteFallbackWithItsRevision() {
    UUID testSuiteId = UUID.randomUUID();
    TestSuite testSuite = mock(TestSuite.class);
    EntityReference entityReference =
        new EntityReference().withId(testSuiteId).withType(Entity.TEST_SUITE);
    when(testSuite.getEntityReference()).thenReturn(entityReference);
    when(testSuite.getId()).thenReturn(testSuiteId);
    when(testSuite.getFullyQualifiedName()).thenReturn("logicalSuite");
    when(testSuite.getBasic()).thenReturn(false);
    SearchIndex searchIndex = mock(SearchIndex.class);
    when(searchIndex.buildSearchIndexDoc(any(DocBuildContext.class)))
        .thenReturn(
            Map.of(
                "name",
                "logicalSuite",
                "tests",
                List.of(Map.of("id", UUID.randomUUID().toString()))));
    when(searchIndexFactory.buildIndex(Entity.TEST_SUITE, testSuite)).thenReturn(searchIndex);

    repository.updateEntityIndex(testSuite, 21L);

    ArgumentCaptor<DocBuildContext> buildContext = ArgumentCaptor.forClass(DocBuildContext.class);
    verify(searchIndex).buildSearchIndexDoc(buildContext.capture());
    assertEquals(21L, buildContext.getValue().relationshipRevision());
    @SuppressWarnings("unchecked")
    ArgumentCaptor<Map<String, Object>> document = ArgumentCaptor.forClass(Map.class);
    ArgumentCaptor<String> script = ArgumentCaptor.forClass(String.class);
    verify(searchClient)
        .updateEntity(
            eq("cluster_test_suite_search_index"),
            eq(testSuiteId.toString()),
            document.capture(),
            script.capture());
    assertEquals(21L, document.getValue().get("testsRevision"));
    assertEquals("logicalSuite", document.getValue().get("name"));
    assertTrue(script.getValue().contains("params.testsRevision >="));
  }

  @Test
  void deleteByScriptUsesTheMappedEntityIndex() throws IOException {
    repository.deleteByScript(
        Entity.TABLE, "ctx._source.remove('deleted')", Map.of("field", "deleted"));

    verify(searchClient)
        .deleteByScript(
            "cluster_table_search_index",
            "ctx._source.remove('deleted')",
            Map.of("field", "deleted"));
  }

  @Test
  void propagateInheritedFieldsToChildrenUsesServiceParentFieldForServiceDisplayNameChanges()
      throws IOException {
    EntityInterface<?> serviceEntity =
        mockEntity(Entity.DATABASE_SERVICE, UUID.randomUUID(), "svc");
    ChangeDescription changeDescription =
        changeDescription(
            List.of(),
            List.of(
                new FieldChange()
                    .withName(Entity.FIELD_DISPLAY_NAME)
                    .withOldValue("Old Service")
                    .withNewValue("New Service")),
            List.of());

    repository.propagateInheritedFieldsToChildren(
        Entity.DATABASE_SERVICE,
        "service-id",
        changeDescription,
        DATABASE_SERVICE_MAPPING,
        serviceEntity);

    @SuppressWarnings("unchecked")
    ArgumentCaptor<Pair<String, String>> fieldCaptor = ArgumentCaptor.forClass(Pair.class);
    @SuppressWarnings("unchecked")
    ArgumentCaptor<Pair<String, Map<String, Object>>> updateCaptor =
        ArgumentCaptor.forClass(Pair.class);
    verify(searchClient)
        .updateChildrenInBackground(
            eq(List.of("cluster_database")), fieldCaptor.capture(), updateCaptor.capture());
    assertEquals("service.id", fieldCaptor.getValue().getLeft());
    assertEquals("service-id", fieldCaptor.getValue().getRight());
    assertEquals("New Service", updateCaptor.getValue().getRight().get(Entity.FIELD_DISPLAY_NAME));
  }

  @Test
  void propagateInheritedFieldsToChildrenSubmitsNothingWhenTheChangeBuildsNoStatement()
      throws IOException {
    doReturn(
            List.of(
                new PropagationDescriptor(
                    "parent", PropagationDescriptor.PropagationType.ENTITY_REFERENCE, null)))
        .when(Entity.getEntityRepository(Entity.DATABASE_SERVICE))
        .getSearchPropagationDescriptors();
    EntityInterface<?> serviceEntity =
        mockEntity(Entity.DATABASE_SERVICE, UUID.randomUUID(), "svc");
    ChangeDescription changeDescription =
        changeDescription(List.of(), List.of(), List.of(new FieldChange().withName("parent")));

    repository.propagateInheritedFieldsToChildren(
        Entity.DATABASE_SERVICE,
        "service-id",
        changeDescription,
        DATABASE_SERVICE_MAPPING,
        serviceEntity);

    verify(searchClient, never())
        .updateChildrenInBackground(anyList(), any(Pair.class), any(Pair.class));
  }

  @Test
  void propagateInheritedFieldsToChildrenUpdatesDomainChildrenAndDataProductsSeparately()
      throws IOException {
    EntityInterface<?> domainEntity = mockEntity(Entity.DOMAIN, UUID.randomUUID(), "finance");
    EntityReference owner = new EntityReference().withId(UUID.randomUUID()).withType(Entity.USER);
    doReturn(List.of(owner)).when(domainEntity).getOwners();
    ChangeDescription changeDescription =
        changeDescription(
            List.of(new FieldChange().withName(Entity.FIELD_OWNERS).withNewValue(List.of(owner))),
            List.of(),
            List.of());

    repository.propagateInheritedFieldsToChildren(
        Entity.DOMAIN, "domain-id", changeDescription, DOMAIN_MAPPING, domainEntity);

    // The reconciled, synchronous variant: the relabel pass that follows rewrites the same data
    // products, and two concurrent passes over a document drop one of the writes.
    verify(searchClient)
        .updateChildren(
            eq(List.of("cluster_domain_search_index")),
            eq("parent.id"),
            eq(List.of("domain-id")),
            any(Pair.class));
    verify(searchClient)
        .updateChildren(
            eq(List.of("cluster_data_product_search_index")),
            eq("domains.id"),
            eq(List.of("domain-id")),
            any(Pair.class));
  }

  /**
   * A parent's owner change lists its embedded children from their entity indices by the same
   * parent match the update-by-query uses, so their chunks can be rewritten.
   */
  @Test
  void anOwnerChangeListsTheChildrenWhoseChunksFollowIt() throws Exception {
    VectorIndexService vector = vectorSearchOn(repository);
    EntityInterface<?> service = mockEntity(Entity.DATABASE_SERVICE, UUID.randomUUID(), "svc");

    repository.propagateInheritedFieldsToChildren(
        Entity.DATABASE_SERVICE, "service-id", ownersAdded(), DATABASE_SERVICE_MAPPING, service);

    assertEquals(
        List.of("/cluster_database/_search?scroll=15m&ignore_unavailable=true service.id"),
        awaitChildListings(vector, 1));
  }

  /**
   * A domain's owner change lists its data products from their index, and its sub-domains at every
   * level from the database, once the refresh runs.
   */
  @Test
  void aDomainOwnerChangeListsItsDataProductsAndItsSubDomainsFromTheDatabase() throws Exception {
    final VectorIndexService vector = vectorSearchOn(repository);
    final SearchRepository spied = withoutSubDomains(repository);
    final EntityInterface<?> domain = mockEntity(Entity.DOMAIN, UUID.randomUUID(), "finance");

    spied.propagateInheritedFieldsToChildren(
        Entity.DOMAIN, "domain-id", ownersAdded(), DOMAIN_MAPPING, domain);

    assertEquals(
        List.of(
            "/cluster_data_product_search_index/_search?scroll=15m&ignore_unavailable=true"
                + " domains.id"),
        awaitChildListings(vector, 1));
    verify(spied, timeout(10_000)).descendantDomainIds("domain-id", "", 500);
  }

  @Test
  void aChangeChunksDoNotFilterOnListsNoChildren() throws Exception {
    VectorIndexService vector = vectorSearchOn(repository);
    SearchRepository spied = withoutSubDomains(repository);
    EntityInterface<?> domain = mockEntity(Entity.DOMAIN, UUID.randomUUID(), "finance");
    ChangeDescription described =
        changeDescription(
            List.of(),
            List.of(new FieldChange().withName(Entity.FIELD_DESCRIPTION).withNewValue("new")),
            List.of());

    spied.propagateInheritedFieldsToChildren(
        Entity.DOMAIN, "domain-id", described, DOMAIN_MAPPING, domain);
    spied.propagateInheritedFieldsToChildren(
        Entity.DOMAIN, "domain-id", ownersAdded(), DOMAIN_MAPPING, domain);

    assertEquals(1, awaitChildListings(vector, 1).size(), "only the owner change lists them");
  }

  /**
   * Moving a data product to another domain re-homes its assets, so the chunks of the moved assets
   * and of the children that inherit their domain follow, as they do for a parent's own change.
   */
  @Test
  void aDataProductDomainMoveRefreshesTheMovedAssetsAndTheirChildren() throws Exception {
    ChildChunkAccessRefresh chunkAccess = mock(ChildChunkAccessRefresh.class);
    setPrivateField(repository, "childChunkAccess", chunkAccess);
    EntityReference service =
        new EntityReference().withId(UUID.randomUUID()).withType(Entity.DATABASE_SERVICE);
    EntityReference table = new EntityReference().withId(UUID.randomUUID()).withType(Entity.TABLE);
    EntityReference sales =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType(Entity.DOMAIN)
            .withFullyQualifiedName("Sales");

    repository.propagateInheritedDomainsToChildren(List.of(service, table), List.of(sales));

    ArgumentCaptor<ChildChunkAccessRefresh.Refresh> scheduled =
        ArgumentCaptor.forClass(ChildChunkAccessRefresh.Refresh.class);
    verify(chunkAccess).schedule(scheduled.capture());
    assertEquals(List.of(service, table), scheduled.getValue().entities());
    assertEquals(
        List.of(
            new ChildChunkAccessRefresh.Children(
                List.of("cluster_database"),
                List.of(Entity.DATABASE),
                "service.id",
                service.getId().toString())),
        scheduled.getValue().children());
  }

  /**
   * A sub-domain inherits its parent's owners at every level, and a data product its domain's: each
   * listed sub-domain is followed by its own data products.
   */
  @Test
  void aDomainOwnerChangeListsTheDataProductsOfEachSubDomainItLists() throws Exception {
    final ChildChunkAccessRefresh chunkAccess = mock(ChildChunkAccessRefresh.class);
    setPrivateField(repository, "childChunkAccess", chunkAccess);
    vectorSearchOn(repository);
    final EntityInterface<?> domain = mockEntity(Entity.DOMAIN, UUID.randomUUID(), "finance");
    final UUID subDomain = UUID.randomUUID();

    repository.propagateInheritedFieldsToChildren(
        Entity.DOMAIN, "domain-id", ownersAdded(), DOMAIN_MAPPING, domain);

    final ArgumentCaptor<ChildChunkAccessRefresh.Refresh> scheduled =
        ArgumentCaptor.forClass(ChildChunkAccessRefresh.Refresh.class);
    verify(chunkAccess).schedule(scheduled.capture());
    assertEquals(List.of(dataProductsOf("domain-id")), scheduled.getValue().children());
    final ChildChunkAccessRefresh.Listing subDomains = scheduled.getValue().listings().getFirst();
    assertEquals(
        List.of(dataProductsOf(subDomain.toString())),
        subDomains.below().apply(new EntityReference().withId(subDomain).withType(Entity.DOMAIN)));
  }

  private static ChildChunkAccessRefresh.Children dataProductsOf(String domainId) {
    return new ChildChunkAccessRefresh.Children(
        List.of("cluster_data_product_search_index"),
        List.of(Entity.DATA_PRODUCT),
        "domains.id",
        domainId);
  }

  private static SearchRepository withoutSubDomains(SearchRepository target) {
    final SearchRepository spied = spy(target);
    doReturn(List.of()).when(spied).descendantDomainIds(anyString(), anyString(), anyInt());
    return spied;
  }

  /** A test case on a column inherits the column's tags, which no update-by-query carries. */
  @Test
  void aColumnTagChangeRefreshesTheChunksOfTheTablesTestCases() throws Exception {
    ChildChunkAccessRefresh chunkAccess = mock(ChildChunkAccessRefresh.class);
    setPrivateField(repository, "childChunkAccess", chunkAccess);
    vectorSearchOn(repository);
    UUID tableId = UUID.randomUUID();
    EntityInterface<?> table = mockEntity(Entity.TABLE, tableId, "orders");
    SearchRepository spied = spy(repository);
    doReturn(true).when(spied).tableHasTestCases(tableId);

    spied.refreshDependentChunkAccess(
        Entity.TABLE,
        table,
        changeDescription(
            List.of(new FieldChange().withName("columns.id.tags")),
            List.of(new FieldChange().withName(Entity.FIELD_DESCRIPTION)),
            List.of()));
    spied.refreshDependentChunkAccess(
        Entity.TABLE, table, changeDescription(List.of(), List.of(), List.of()));

    ArgumentCaptor<ChildChunkAccessRefresh.Refresh> scheduled =
        ArgumentCaptor.forClass(ChildChunkAccessRefresh.Refresh.class);
    verify(chunkAccess).schedule(scheduled.capture());
    assertEquals(
        List.of(
            new ChildChunkAccessRefresh.Children(
                List.of("cluster_testCase"),
                List.of(Entity.TEST_CASE),
                "table.id",
                tableId.toString())),
        scheduled.getValue().children());
  }

  /**
   * A column whose type changes is recorded as deleted and added again, and a dropped column as
   * deleted, with no tags change of their own; the tags the column's test cases inherit change all
   * the same.
   */
  @ParameterizedTest
  @ValueSource(strings = {"columns", "columns.address"})
  void aReplacedOrDroppedColumnRefreshesTheChunksOfTheTablesTestCases(String field)
      throws Exception {
    final ChildChunkAccessRefresh chunkAccess = mock(ChildChunkAccessRefresh.class);
    setPrivateField(repository, "childChunkAccess", chunkAccess);
    vectorSearchOn(repository);
    final UUID tableId = UUID.randomUUID();
    final EntityInterface<?> table = mockEntity(Entity.TABLE, tableId, "orders");
    final SearchRepository spied = spy(repository);
    doReturn(true).when(spied).tableHasTestCases(tableId);

    spied.refreshDependentChunkAccess(
        Entity.TABLE,
        table,
        changeDescription(
            List.of(new FieldChange().withName(field)),
            List.of(),
            List.of(new FieldChange().withName(field))));
    spied.refreshDependentChunkAccess(
        Entity.TABLE,
        table,
        changeDescription(List.of(), List.of(), List.of(new FieldChange().withName(field))));

    verify(chunkAccess, times(2)).schedule(any());
  }

  /**
   * The change a refresh that cannot run is queued with keeps each field in its list: an added or
   * deleted column survives next to an updated column tag, and nothing else does.
   */
  @Test
  void theQueuedColumnChangeKeepsEachColumnFieldInItsOwnList() {
    final ChangeDescription kept =
        SearchRepository.onlyFields(
            changeDescription(
                List.of(
                    new FieldChange().withName("columns"),
                    new FieldChange().withName(Entity.FIELD_DESCRIPTION)),
                List.of(
                    new FieldChange().withName("columns.id.tags"),
                    new FieldChange().withName("columns.id.description")),
                List.of(new FieldChange().withName("columns.address"))),
            ChildChunkAccessRefresh::changesColumnTags);

    assertEquals(List.of("columns"), names(kept.getFieldsAdded()));
    assertEquals(List.of("columns.id.tags"), names(kept.getFieldsUpdated()));
    assertEquals(List.of("columns.address"), names(kept.getFieldsDeleted()));
  }

  private static List<String> names(List<FieldChange> fields) {
    return fields.stream().map(FieldChange::getName).toList();
  }

  /**
   * A database error while checking one table of a bulk flush for test cases must not drop the
   * tables after it: they are still refreshed, and the failed one is queued for a retry.
   */
  @Test
  void aFailedTestCaseCheckInABulkFlushLeavesTheRestOfTheBatchRefreshed() throws Exception {
    final ChildChunkAccessRefresh chunkAccess = mock(ChildChunkAccessRefresh.class);
    setPrivateField(repository, "childChunkAccess", chunkAccess);
    vectorSearchOn(repository);
    final UUID failingId = UUID.randomUUID();
    final UUID otherId = UUID.randomUUID();
    final EntityInterface<?> failing = mockEntity(Entity.TABLE, failingId, "orders");
    final EntityInterface<?> other = mockEntity(Entity.TABLE, otherId, "payments");
    final ChangeDescription columnTags =
        changeDescription(
            List.of(), List.of(new FieldChange().withName("columns.id.tags")), List.of());
    when(failing.getChangeDescription()).thenReturn(columnTags);
    when(other.getChangeDescription()).thenReturn(columnTags);
    final SearchRepository spied = spy(repository);
    doThrow(new IllegalStateException("connection lost")).when(spied).tableHasTestCases(failingId);
    doReturn(true).when(spied).tableHasTestCases(otherId);
    doNothing().when(spied).queueDependentChunkAccessRetry(any(), any());

    spied.propagateEntitiesAfterBulkFlush(List.of(failing, other));

    final ArgumentCaptor<ChildChunkAccessRefresh.Refresh> scheduled =
        ArgumentCaptor.forClass(ChildChunkAccessRefresh.Refresh.class);
    verify(chunkAccess).schedule(scheduled.capture());
    assertEquals(otherId.toString(), scheduled.getValue().children().getFirst().parentId());
    verify(spied).queueDependentChunkAccessRetry(eq(failing), any(IllegalStateException.class));
    verify(spied, never()).queueDependentChunkAccessRetry(eq(other), any());
  }

  /** A table without test cases has no test-case chunks to refresh, so none are listed. */
  @Test
  void aColumnTagChangeOfATableWithoutTestCasesSchedulesNothing() throws Exception {
    final ChildChunkAccessRefresh chunkAccess = mock(ChildChunkAccessRefresh.class);
    setPrivateField(repository, "childChunkAccess", chunkAccess);
    vectorSearchOn(repository);
    final UUID tableId = UUID.randomUUID();
    final SearchRepository spied = spy(repository);
    doReturn(false).when(spied).tableHasTestCases(tableId);

    spied.refreshDependentChunkAccess(
        Entity.TABLE,
        mockEntity(Entity.TABLE, tableId, "orders"),
        changeDescription(
            List.of(new FieldChange().withName("columns.id.tags")), List.of(), List.of()));

    verify(chunkAccess, never()).schedule(any());
  }

  /**
   * A test case inherits its test suites' reviewers. The suite's test cases are read from its
   * relationship rows a page at a time when the refresh runs, not while the change is in flight.
   */
  @Test
  void aTestSuiteReviewerChangeListsItsTestCasesAPageAtATimeWhenTheRefreshRuns() throws Exception {
    final ChildChunkAccessRefresh chunkAccess = mock(ChildChunkAccessRefresh.class);
    setPrivateField(repository, "childChunkAccess", chunkAccess);
    vectorSearchOn(repository);
    final UUID suiteId = UUID.randomUUID();
    final UUID testCaseId = UUID.randomUUID();
    final EntityInterface<?> suite = mockEntity(Entity.TEST_SUITE, suiteId, "orders.testSuite");
    final SearchRepository spied = spy(repository);
    doReturn(List.of(testCaseId.toString())).when(spied).suiteTestCaseIds(suiteId, "", 500);

    spied.refreshDependentChunkAccess(
        Entity.TEST_SUITE,
        suite,
        changeDescription(
            List.of(), List.of(), List.of(new FieldChange().withName(Entity.FIELD_REVIEWERS))));

    final ArgumentCaptor<ChildChunkAccessRefresh.Refresh> scheduled =
        ArgumentCaptor.forClass(ChildChunkAccessRefresh.Refresh.class);
    verify(chunkAccess).schedule(scheduled.capture());
    verify(spied, never()).suiteTestCaseIds(any(), anyString(), anyInt());
    assertTrue(scheduled.getValue().entities().isEmpty());
    final List<EntityReference> listed = new ArrayList<>();
    scheduled.getValue().listings().getFirst().pages().forEachPage(500, listed::addAll);
    assertEquals(
        List.of(new EntityReference().withId(testCaseId).withType(Entity.TEST_CASE)), listed);
  }

  @ParameterizedTest
  @ValueSource(strings = {Entity.GLOSSARY, Entity.GLOSSARY_TERM})
  void aGlossaryOrTermReviewerChangeListsTheTermsBelowItWhenTheRefreshRuns(String entityType)
      throws Exception {
    final ChildChunkAccessRefresh chunkAccess = mock(ChildChunkAccessRefresh.class);
    setPrivateField(repository, "childChunkAccess", chunkAccess);
    vectorSearchOn(repository);
    final UUID parentId = UUID.randomUUID();
    final UUID termId = UUID.randomUUID();
    final EntityInterface<?> parent = mockEntity(entityType, parentId, "Finance");
    final SearchRepository spied = spy(repository);
    doReturn(List.of(termId.toString()))
        .when(spied)
        .glossaryTermIdsBelow(parentId, entityType, "", 500);

    spied.refreshDependentChunkAccess(
        entityType,
        parent,
        changeDescription(
            List.of(), List.of(new FieldChange().withName(Entity.FIELD_REVIEWERS)), List.of()));

    final ArgumentCaptor<ChildChunkAccessRefresh.Refresh> scheduled =
        ArgumentCaptor.forClass(ChildChunkAccessRefresh.Refresh.class);
    verify(chunkAccess).schedule(scheduled.capture());
    final List<EntityReference> listed = new ArrayList<>();
    scheduled.getValue().listings().getFirst().pages().forEachPage(500, listed::addAll);
    assertEquals(
        List.of(new EntityReference().withId(termId).withType(Entity.GLOSSARY_TERM)), listed);
  }

  @ParameterizedTest
  @ValueSource(strings = {Entity.GLOSSARY, Entity.GLOSSARY_TERM})
  void aHardDeletedGlossaryOrTermHasNoTermsBelowItToList(String entityType) {
    final UUID parentId = UUID.randomUUID();
    try (MockedStatic<Entity> entities = mockStatic(Entity.class, Mockito.CALLS_REAL_METHODS)) {
      entities
          .when(() -> Entity.getEntityReferenceById(entityType, parentId, Include.ALL))
          .thenThrow(EntityNotFoundException.byMessage("gone"));

      assertEquals(List.of(), repository.glossaryTermIdsBelow(parentId, entityType, "", 500));
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {Entity.GLOSSARY, Entity.GLOSSARY_TERM})
  void aGlossaryOrTermChangeOtherThanReviewersSchedulesNoDependentRefresh(String entityType)
      throws Exception {
    final ChildChunkAccessRefresh chunkAccess = mock(ChildChunkAccessRefresh.class);
    setPrivateField(repository, "childChunkAccess", chunkAccess);
    vectorSearchOn(repository);

    repository.refreshDependentChunkAccess(
        entityType,
        mockEntity(entityType, UUID.randomUUID(), "Finance"),
        changeDescription(
            List.of(),
            List.of(
                new FieldChange().withName(Entity.FIELD_OWNERS),
                new FieldChange().withName(Entity.FIELD_DESCRIPTION)),
            List.of()));

    verify(chunkAccess, never()).schedule(any());
  }

  @ParameterizedTest
  @ValueSource(strings = {Entity.TABLE, Entity.DOMAIN, Entity.DATA_PRODUCT})
  void aReviewerChangeOfAnEntityWhoseChildrenDoNotInheritReviewersSchedulesNothing(
      String entityType) throws Exception {
    final ChildChunkAccessRefresh chunkAccess = mock(ChildChunkAccessRefresh.class);
    setPrivateField(repository, "childChunkAccess", chunkAccess);
    vectorSearchOn(repository);

    repository.refreshDependentChunkAccess(
        entityType,
        mockEntity(entityType, UUID.randomUUID(), "orders"),
        changeDescription(
            List.of(), List.of(new FieldChange().withName(Entity.FIELD_REVIEWERS)), List.of()));

    verify(chunkAccess, never()).schedule(any());
  }

  /**
   * A replayed reviewer change hands the refresh of its dependents' chunks to the retry row the
   * replay holds, which counts an attempt for a refresh that failed and none for one that was not
   * run, instead of queueing the change again under that row with its attempts reset.
   */
  @ParameterizedTest
  @ValueSource(strings = {Entity.TEST_SUITE, Entity.GLOSSARY, Entity.GLOSSARY_TERM})
  void aReplayedReviewerChangeReportsItsDependentChunkRefreshToTheHeldRow(String entityType)
      throws Exception {
    final ChildChunkAccessRefresh chunkAccess = mock(ChildChunkAccessRefresh.class);
    setPrivateField(repository, "childChunkAccess", chunkAccess);
    vectorSearchOn(repository);
    final EntityInterface<?> parent = mockEntity(entityType, UUID.randomUUID(), "parent");
    final List<String> reports = new ArrayList<>();
    final InheritedReferenceReconciler.ReplayClaim claim =
        new InheritedReferenceReconciler.ReplayClaim() {
          @Override
          public void finished() {
            reports.add("finished");
          }

          @Override
          public void missed(String reason) {
            reports.add("missed");
          }

          @Override
          public InheritedReferenceReconciler.ChunkRefreshReport chunkRefresh() {
            return new InheritedReferenceReconciler.ChunkRefreshReport(
                () -> reports.add("completed"),
                () -> reports.add("failed"),
                () -> reports.add("released"));
          }
        };

    try (MockedStatic<SearchIndexRetryQueue> retryQueue = mockStatic(SearchIndexRetryQueue.class)) {
      repository.propagateEntityAfterRetry(
          parent,
          changeDescription(
              List.of(), List.of(), List.of(new FieldChange().withName(Entity.FIELD_REVIEWERS))),
          claim);
      final ArgumentCaptor<ChildChunkAccessRefresh.Refresh> scheduled =
          ArgumentCaptor.forClass(ChildChunkAccessRefresh.Refresh.class);
      verify(chunkAccess, atLeastOnce()).schedule(scheduled.capture());
      final ChildChunkAccessRefresh.Refresh dependents =
          scheduled.getAllValues().stream()
              .filter(refresh -> !refresh.listings().isEmpty())
              .findFirst()
              .orElseThrow();
      dependents.requeue().run();
      dependents.released().run();
      retryQueue.verifyNoInteractions();
    }

    assertEquals(List.of("failed", "released"), reports);
  }

  @Test
  void nothingIsScheduledForDependentsWhileVectorSearchIsOff() throws Exception {
    ChildChunkAccessRefresh chunkAccess = mock(ChildChunkAccessRefresh.class);
    setPrivateField(repository, "childChunkAccess", chunkAccess);
    EntityInterface<?> table = mockEntity(Entity.TABLE, UUID.randomUUID(), "orders");

    repository.refreshDependentChunkAccess(
        Entity.TABLE,
        table,
        changeDescription(
            List.of(new FieldChange().withName("columns.id.tags")), List.of(), List.of()));
    repository.refreshChunkAccessAfterRename(Entity.TAG, UUID.randomUUID(), "Cls.old", "Cls.new");
    repository.refreshChunkAccessAfterDelete(mockEntity(Entity.DOMAIN, UUID.randomUUID(), "d"));

    verify(chunkAccess, never()).schedule(any());
  }

  /**
   * After a rename only the chunks still hold the old name. The refresh of their entities reads the
   * database, so it is scheduled once the rename commits, not while it is in flight.
   */
  @Test
  void aRenameRefreshesTheChunksThatHoldTheOldNameOnceItCommits() throws Exception {
    ChildChunkAccessRefresh chunkAccess = mock(ChildChunkAccessRefresh.class);
    setPrivateField(repository, "childChunkAccess", chunkAccess);
    vectorSearchOn(repository);

    SearchRepository.beginSearchWriteDeferral();
    try {
      repository.refreshChunkAccessAfterRename(Entity.DOMAIN, SALES_ID, "Sales", "Revenue");
      repository.refreshChunkAccessAfterRename(
          Entity.GLOSSARY_TERM, UUID.randomUUID(), "G.term", "G.word");
      repository.refreshChunkAccessAfterRename(
          Entity.TAG, UUID.randomUUID(), "Cls.same", "Cls.same");
      repository.refreshChunkAccessAfterRename(
          Entity.TABLE, UUID.randomUUID(), "s.d.sc.a", "s.d.sc.b");
      verify(chunkAccess, never()).schedule(any());
      SearchRepository.drainSearchWriteDeferred()
          .forEach(SearchRepository.DeferredSearchWrite::run);
    } finally {
      SearchRepository.clearSearchWriteDeferred();
    }

    ArgumentCaptor<ChildChunkAccessRefresh.Refresh> scheduled =
        ArgumentCaptor.forClass(ChildChunkAccessRefresh.Refresh.class);
    verify(chunkAccess, times(2)).schedule(scheduled.capture());
    assertEquals(
        List.of(
            List.of(
                new ChildChunkAccessRefresh.HeldName(
                    List.of("domains.fullyQualifiedName"), "Sales")),
            List.of(new ChildChunkAccessRefresh.HeldName(LABEL_NAME_FIELDS, "G.term"))),
        scheduled.getAllValues().stream().map(ChildChunkAccessRefresh.Refresh::heldNames).toList());
  }

  /**
   * A rename whose refresh cannot run is queued under the entity's id and the name it left, in a
   * row of its own: a later rename of the same entity, or another change of it, queues its own row
   * instead of replacing this one.
   */
  @Test
  void aRenameThatCannotRunIsQueuedUnderTheIdAndTheOldName() throws Exception {
    final ChildChunkAccessRefresh chunkAccess = mock(ChildChunkAccessRefresh.class);
    setPrivateField(repository, "childChunkAccess", chunkAccess);
    vectorSearchOn(repository);
    repository.refreshChunkAccessAfterRename(Entity.DOMAIN, SALES_ID, "Sales", "Revenue");
    final ArgumentCaptor<ChildChunkAccessRefresh.Refresh> scheduled =
        ArgumentCaptor.forClass(ChildChunkAccessRefresh.Refresh.class);
    verify(chunkAccess).schedule(scheduled.capture());

    try (MockedStatic<SearchIndexRetryQueue> queue =
        mockStatic(SearchIndexRetryQueue.class, Mockito.CALLS_REAL_METHODS)) {
      queue
          .when(() -> SearchIndexRetryQueue.enqueue(anyString(), anyString(), anyString(), any()))
          .thenAnswer(invocation -> null);
      scheduled.getValue().requeue().run();

      final ArgumentCaptor<String> reason = ArgumentCaptor.forClass(String.class);
      queue.verify(
          () ->
              SearchIndexRetryQueue.enqueue(
                  eq(SALES_ID.toString()),
                  eq("Sales" + SearchRepository.QUEUED_RENAME_SUFFIX),
                  eq(Entity.DOMAIN),
                  reason.capture()));
      assertEquals(
          "Revenue",
          SearchIndexRetryQueue.getPropagationContext(reason.getValue())
              .getFieldsUpdated()
              .getFirst()
              .getNewValue());
    }
  }

  /**
   * A deleted domain, tag or glossary term leaves the database but not the chunks: the chunks that
   * hold its name exactly are listed once the delete commits. A name below it belongs to a child
   * whose own delete lists it; the holders of a domain created again under the name are listed too,
   * and the database read gives them the value they hold now.
   */
  @Test
  void aDeleteRefreshesTheChunksThatHoldTheDeletedNameOnceItCommits() throws Exception {
    final ChildChunkAccessRefresh chunkAccess = mock(ChildChunkAccessRefresh.class);
    setPrivateField(repository, "childChunkAccess", chunkAccess);
    vectorSearchOn(repository);
    final EntityInterface<?> domain = mockEntity(Entity.DOMAIN, UUID.randomUUID(), "finance");
    final EntityInterface<?> term = mockEntity(Entity.GLOSSARY_TERM, UUID.randomUUID(), "term");
    final EntityInterface<?> table = mockEntity(Entity.TABLE, UUID.randomUUID(), "orders");

    SearchRepository.beginSearchWriteDeferral();
    try {
      repository.refreshChunkAccessAfterDelete(domain);
      repository.refreshChunkAccessAfterDelete(term);
      repository.refreshChunkAccessAfterDelete(table);
      verify(chunkAccess, never()).schedule(any());
      SearchRepository.drainSearchWriteDeferred()
          .forEach(SearchRepository.DeferredSearchWrite::run);
    } finally {
      SearchRepository.clearSearchWriteDeferred();
    }

    final ArgumentCaptor<ChildChunkAccessRefresh.Refresh> scheduled =
        ArgumentCaptor.forClass(ChildChunkAccessRefresh.Refresh.class);
    verify(chunkAccess, times(2)).schedule(scheduled.capture());
    assertEquals(
        List.of(
            List.of(
                ChildChunkAccessRefresh.HeldName.exactly(
                    List.of("domains.fullyQualifiedName"),
                    domain.getFullyQualifiedName(),
                    List.of())),
            List.of(
                ChildChunkAccessRefresh.HeldName.exactly(
                    LABEL_NAME_FIELDS, term.getFullyQualifiedName(), List.of()))),
        scheduled.getAllValues().stream().map(ChildChunkAccessRefresh.Refresh::heldNames).toList());
  }

  /**
   * A soft-deleted tag or glossary term has its labels removed from the assets, as a hard-deleted
   * one does; a soft-deleted classification keeps them, and a restore adds nothing back to remove.
   */
  @Test
  void aSoftDeleteRefreshesTheChunksOnlyForALabelItRemoves() throws Exception {
    final ChildChunkAccessRefresh chunkAccess = mock(ChildChunkAccessRefresh.class);
    setPrivateField(repository, "childChunkAccess", chunkAccess);
    vectorSearchOn(repository);
    final EntityInterface<?> tag = mockEntity(Entity.TAG, UUID.randomUUID(), "Cls.pii");

    repository.refreshChunkAccessAfterSoftDelete(tag, true);
    repository.refreshChunkAccessAfterSoftDelete(tag, false);
    repository.refreshChunkAccessAfterSoftDelete(
        mockEntity(Entity.CLASSIFICATION, UUID.randomUUID(), "Cls"), true);

    final ArgumentCaptor<ChildChunkAccessRefresh.Refresh> scheduled =
        ArgumentCaptor.forClass(ChildChunkAccessRefresh.Refresh.class);
    verify(chunkAccess).schedule(scheduled.capture());
    assertEquals(tag.getFullyQualifiedName(), scheduled.getValue().heldNames().getFirst().value());
  }

  /**
   * A deleted logical test suite no longer gives its reviewers to its test cases: the test-case
   * chunks that hold one of them are refreshed. A basic suite's test cases are deleted with it.
   */
  @Test
  void aLogicalSuiteDeleteRefreshesTheTestCaseChunksThatHoldItsReviewers() throws Exception {
    final ChildChunkAccessRefresh chunkAccess = mock(ChildChunkAccessRefresh.class);
    setPrivateField(repository, "childChunkAccess", chunkAccess);
    vectorSearchOn(repository);
    final UUID reviewer = UUID.randomUUID();
    final List<EntityReference> reviewers =
        List.of(new EntityReference().withId(reviewer).withType(Entity.USER));

    repository.refreshChunkAccessAfterDelete(testSuite("logical", false, reviewers));
    repository.refreshChunkAccessAfterDelete(testSuite("s.d.sc.orders.testSuite", true, reviewers));

    final ArgumentCaptor<ChildChunkAccessRefresh.Refresh> scheduled =
        ArgumentCaptor.forClass(ChildChunkAccessRefresh.Refresh.class);
    verify(chunkAccess).schedule(scheduled.capture());
    assertEquals(
        List.of(
            ChildChunkAccessRefresh.HeldName.exactly(
                List.of("reviewers.id"), reviewer.toString(), List.of(Entity.TEST_CASE))),
        scheduled.getValue().heldNames());
  }

  private static TestSuite testSuite(String fqn, boolean basic, List<EntityReference> reviewers) {
    final TestSuite suite =
        spy(
            new TestSuite()
                .withId(UUID.randomUUID())
                .withName(fqn)
                .withFullyQualifiedName(fqn)
                .withBasic(basic)
                .withReviewers(reviewers));
    doReturn(
            new EntityReference()
                .withId(suite.getId())
                .withType(Entity.TEST_SUITE)
                .withFullyQualifiedName(fqn))
        .when(suite)
        .getEntityReference();
    return suite;
  }

  /** A queued delete is replayed from the values it names, whether the entity resolves or not. */
  @Test
  void aQueuedDeleteIsReplayedAsTheSameRefresh() throws Exception {
    final ChildChunkAccessRefresh chunkAccess = mock(ChildChunkAccessRefresh.class);
    setPrivateField(repository, "childChunkAccess", chunkAccess);
    vectorSearchOn(repository);
    final UUID termId = UUID.randomUUID();
    final EntityInterface<?> term = mockEntity(Entity.GLOSSARY_TERM, termId, "term");
    final String termFqn = term.getFullyQualifiedName();
    repository.refreshChunkAccessAfterDelete(term);
    final ArgumentCaptor<ChildChunkAccessRefresh.Refresh> scheduled =
        ArgumentCaptor.forClass(ChildChunkAccessRefresh.Refresh.class);
    verify(chunkAccess).schedule(scheduled.capture());
    final ArgumentCaptor<String> reason = ArgumentCaptor.forClass(String.class);
    try (MockedStatic<SearchIndexRetryQueue> queue =
        mockStatic(SearchIndexRetryQueue.class, Mockito.CALLS_REAL_METHODS)) {
      queue
          .when(() -> SearchIndexRetryQueue.enqueue(anyString(), anyString(), anyString(), any()))
          .thenAnswer(invocation -> null);
      scheduled.getValue().requeue().run();
      queue.verify(
          () ->
              SearchIndexRetryQueue.enqueue(
                  eq(termId.toString()),
                  eq(termFqn + SearchRepository.QUEUED_DELETE_SUFFIX),
                  eq(Entity.GLOSSARY_TERM),
                  reason.capture()));
    }

    repository.replayChunkAccessAfterDelete(
        new SearchRepository.QueuedUnder(Entity.GLOSSARY_TERM, termId, termFqn),
        SearchIndexRetryQueue.getPropagationContext(reason.getValue()));

    verify(chunkAccess, times(2)).schedule(scheduled.capture());
    assertEquals(
        scheduled.getAllValues().getFirst().heldNames(),
        scheduled.getAllValues().getLast().heldNames());
  }

  private static final List<String> DOMAIN_NAME_FIELDS = List.of("domains.fullyQualifiedName");

  /**
   * A queued domain delete is replayed for the domain's fields even when another entity, here a
   * team, now carries the deleted domain's name.
   */
  @Test
  void aQueuedDomainDeleteIsReplayedForTheDomainWhenATeamHasItsName() throws Exception {
    final SearchRepository withTeams = repositoryWithTeams();
    final QueueFullChunkRefresh chunkAccess = new QueueFullChunkRefresh(withTeams);
    final UpsertedRetryRows rows = new UpsertedRetryRows();
    final EntityReference team =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType(Entity.TEAM)
            .withFullyQualifiedName("Finance");

    rows.recordWhile(
        () -> withTeams.refreshChunkAccessAfterDelete(namedEntity(Entity.DOMAIN, "Finance")));
    final List<ChildChunkAccessRefresh.Refresh> replayed =
        chunkAccess.scheduledWhile(() -> rows.processWith(withTeams, team));

    assertEquals(
        List.of(
            List.of(
                ChildChunkAccessRefresh.HeldName.exactly(
                    DOMAIN_NAME_FIELDS, "Finance", List.of()))),
        replayed.stream().map(ChildChunkAccessRefresh.Refresh::heldNames).toList());
  }

  /**
   * A delete whose search write fails as well is queued again without an entity type; the queued
   * chunk refresh still lists the deleted domain's fields.
   */
  @Test
  void aQueuedDomainDeleteKeepsItsFieldsWhenItsSearchDeleteIsQueuedWithoutAType() throws Exception {
    final QueueFullChunkRefresh chunkAccess = new QueueFullChunkRefresh(repository);
    final UpsertedRetryRows rows = new UpsertedRetryRows();
    doThrow(new IOException("search unavailable"))
        .when(searchClient)
        .deleteEntity(anyString(), anyString());

    rows.recordWhile(() -> repository.deleteEntityIndex(namedEntity(Entity.DOMAIN, "Finance")));
    final List<ChildChunkAccessRefresh.Refresh> replayed =
        chunkAccess.scheduledWhile(() -> rows.processWith(repository, null));

    assertEquals(
        List.of(
            List.of(
                ChildChunkAccessRefresh.HeldName.exactly(
                    DOMAIN_NAME_FIELDS, "Finance", List.of()))),
        replayed.stream().map(ChildChunkAccessRefresh.Refresh::heldNames).toList());
  }

  /**
   * A refresh of the same domain queued after its delete, such as that of an earlier change of it,
   * does not replace the queued delete refresh.
   */
  @Test
  void aQueuedDomainDeleteIsNotReplacedByALaterChangeOfTheDomainQueuedAfterIt() throws Exception {
    final QueueFullChunkRefresh chunkAccess = new QueueFullChunkRefresh(repository);
    final UpsertedRetryRows rows = new UpsertedRetryRows();
    final EntityInterface<?> domain = namedEntity(Entity.DOMAIN, "Finance");
    final ChangeDescription ownersChanged =
        changeDescription(
            List.of(
                new FieldChange()
                    .withName(Entity.FIELD_OWNERS)
                    .withNewValue(
                        List.of(
                            new EntityReference()
                                .withId(UUID.randomUUID())
                                .withType(Entity.USER)))),
            List.of(),
            List.of());

    rows.recordWhile(
        () -> {
          repository.refreshChunkAccessAfterDelete(domain);
          SearchIndexRetryQueue.enqueueWithPropagation(
              domain, ownersChanged, ChildChunkAccessRefresh.REQUEUE_REASON);
        });
    final List<ChildChunkAccessRefresh.Refresh> replayed =
        chunkAccess.scheduledWhile(() -> rows.processWith(repository, null));

    assertTrue(
        replayed.stream()
            .map(ChildChunkAccessRefresh.Refresh::heldNames)
            .toList()
            .contains(
                List.of(
                    ChildChunkAccessRefresh.HeldName.exactly(
                        DOMAIN_NAME_FIELDS, "Finance", List.of()))),
        "the queued delete refresh was replayed");
  }

  /** A queued rename is replayed after the renamed domain is deleted: it needs only the names. */
  @Test
  void aQueuedRenameIsReplayedAfterTheRenamedDomainIsDeleted() throws Exception {
    final QueueFullChunkRefresh chunkAccess = new QueueFullChunkRefresh(repository);
    final UpsertedRetryRows rows = new UpsertedRetryRows();

    rows.recordWhile(
        () ->
            repository.refreshChunkAccessAfterRename(
                Entity.DOMAIN, UUID.randomUUID(), "Sales", "Revenue"));
    final List<ChildChunkAccessRefresh.Refresh> replayed =
        chunkAccess.scheduledWhile(() -> rows.processWith(repository, null));

    assertEquals(
        List.of(List.of(new ChildChunkAccessRefresh.HeldName(DOMAIN_NAME_FIELDS, "Sales"))),
        replayed.stream().map(ChildChunkAccessRefresh.Refresh::heldNames).toList());
  }

  private SearchRepository repositoryWithTeams() {
    return newRepository(
        Map.of(
            Entity.TABLE,
            TABLE_MAPPING,
            Entity.DOMAIN,
            DOMAIN_MAPPING,
            Entity.TEAM,
            IndexMapping.builder()
                .indexName("team_search_index")
                .alias("team")
                .childAliases(List.of())
                .indexMappingFile("/elasticsearch/%s/team_index_mapping.json")
                .build()),
        "cluster");
  }

  private static EntityInterface<?> namedEntity(String entityType, String fqn) {
    final EntityInterface<?> entity = mock(EntityInterface.class);
    final UUID id = UUID.randomUUID();
    when(entity.getEntityReference())
        .thenReturn(
            new EntityReference()
                .withId(id)
                .withType(entityType)
                .withName(fqn)
                .withFullyQualifiedName(fqn));
    when(entity.getId()).thenReturn(id);
    when(entity.getName()).thenReturn(fqn);
    when(entity.getFullyQualifiedName()).thenReturn(fqn);
    return entity;
  }

  /**
   * A chunk refresh executor that is full: a refresh is queued for retry as it is scheduled, until
   * the retry runs, whose refreshes are recorded instead.
   */
  private final class QueueFullChunkRefresh {
    private final List<ChildChunkAccessRefresh.Refresh> scheduled = new ArrayList<>();
    private boolean full = true;

    QueueFullChunkRefresh(SearchRepository target) throws Exception {
      final ChildChunkAccessRefresh chunkAccess = mock(ChildChunkAccessRefresh.class);
      doAnswer(
              call -> {
                final ChildChunkAccessRefresh.Refresh refresh = call.getArgument(0);
                if (full) {
                  refresh.requeue().run();
                } else {
                  scheduled.add(refresh);
                }
                return null;
              })
          .when(chunkAccess)
          .schedule(any());
      setPrivateField(target, "childChunkAccess", chunkAccess);
      vectorSearchOn(target);
    }

    List<ChildChunkAccessRefresh.Refresh> scheduledWhile(ThrowingRunnable retry) throws Exception {
      full = false;
      retry.run();
      return List.copyOf(scheduled);
    }
  }

  @FunctionalInterface
  private interface ThrowingRunnable {
    void run() throws Exception;
  }

  /**
   * The retry queue as its upsert keeps it: one row per entity id and name, where a later row
   * replaces the reason and the type, and keeps the queued change unless it carries its own.
   */
  private static final class UpsertedRetryRows {
    private final Map<List<String>, SearchIndexRetryRecord> rows = new LinkedHashMap<>();

    void recordWhile(Runnable writes) {
      try (MockedStatic<SearchIndexRetryQueue> queue =
          mockStatic(SearchIndexRetryQueue.class, Mockito.CALLS_REAL_METHODS)) {
        queue
            .when(() -> SearchIndexRetryQueue.enqueue(any(), any(), any(), any()))
            .thenAnswer(
                call -> {
                  upsert(
                      call.getArgument(0),
                      call.getArgument(1),
                      call.getArgument(2),
                      call.getArgument(3));
                  return null;
                });
        writes.run();
      }
    }

    private void upsert(String id, String fqn, String type, String reason) {
      final List<String> key =
          List.of(SearchIndexRetryQueue.normalize(id), SearchIndexRetryQueue.normalize(fqn));
      final SearchIndexRetryRecord existing = rows.get(key);
      final boolean carriesChange =
          !reason.equals(SearchIndexRetryQueue.visibleFailureReason(reason));
      final String kept =
          existing == null || carriesChange
              ? reason
              : SearchIndexRetryQueue.preservePropagationContext(
                  existing.getFailureReason(), reason);
      rows.put(
          key,
          new SearchIndexRetryRecord(
              key.getFirst(),
              key.getLast(),
              kept,
              SearchIndexRetryQueue.STATUS_IN_PROGRESS,
              SearchIndexRetryQueue.normalize(type),
              0,
              null,
              "claim"));
    }

    /**
     * Processes every row with the retry worker while no deleted entity resolves; only {@code
     * resolvedByName}, when given, resolves, by its name.
     */
    void processWith(SearchRepository target, EntityReference resolvedByName) throws Exception {
      final CollectionDAO collectionDAO = mock(CollectionDAO.class);
      final SearchIndexRetryQueueDAO queueDAO = mock(SearchIndexRetryQueueDAO.class);
      when(collectionDAO.searchIndexRetryQueueDAO()).thenReturn(queueDAO);
      when(queueDAO.deleteClaimed(anyString(), anyString(), anyString())).thenReturn(1);
      final SearchIndexRetryWorker worker = spy(new SearchIndexRetryWorker(collectionDAO, target));
      final Method processRecord =
          SearchIndexRetryWorker.class.getDeclaredMethod(
              "processRecord", SearchIndexRetryRecord.class);
      processRecord.setAccessible(true);
      try (MockedStatic<Entity> entities = mockStatic(Entity.class, Mockito.CALLS_REAL_METHODS)) {
        entities
            .when(() -> Entity.getEntityReferenceById(anyString(), any(UUID.class), any()))
            .thenThrow(EntityNotFoundException.byMessage("gone"));
        entities
            .when(() -> Entity.getEntityReferenceByName(anyString(), anyString(), any()))
            .thenThrow(EntityNotFoundException.byMessage("gone"));
        if (resolvedByName != null) {
          entities.when(Entity::getEntityList).thenReturn(Set.of(resolvedByName.getType()));
          entities
              .when(() -> Entity.getEntityRepository(resolvedByName.getType()))
              .thenReturn(mock(EntityRepository.class));
          entities
              .when(
                  () ->
                      Entity.getEntityReferenceByName(
                          resolvedByName.getType(),
                          resolvedByName.getFullyQualifiedName(),
                          Include.ALL))
              .thenReturn(resolvedByName);
          final EntityInterface<?> resolved =
              namedEntity(resolvedByName.getType(), resolvedByName.getFullyQualifiedName());
          doReturn(resolved).when(worker).reindexEntityCascade(resolvedByName);
        }
        for (SearchIndexRetryRecord row : List.copyOf(rows.values())) {
          processRecord.invoke(worker, row);
        }
      }
    }
  }

  /**
   * The domains and data products below a renamed domain have new names of their own; their chunks
   * are written again on their lanes once the rename commits, from the entities as the database
   * reads them.
   */
  @Test
  void theDomainsBelowARenamedDomainHaveTheirChunksWrittenAgainOnceItCommits() throws Exception {
    final VectorEmbeddingHandler handler = mock(VectorEmbeddingHandler.class);
    setPrivateField(repository, "vectorEmbeddingHandler", handler);
    vectorSearchOn(repository);
    final EntityLifecycleEventDispatcher dispatcher = mock(EntityLifecycleEventDispatcher.class);
    final UUID subDomain = UUID.randomUUID();
    final EntityReference subDomainReference =
        new EntityReference().withId(subDomain).withType(Entity.DOMAIN);
    final EntityInterface<?> loaded = mockEntity(Entity.DOMAIN, subDomain, "finance.payroll");
    final SearchRepository spied = spy(repository);
    doReturn(List.of(loaded)).when(spied).loadForChunkRewrite(Entity.DOMAIN, List.of(subDomain));

    try (MockedStatic<EntityLifecycleEventDispatcher> dispatchers =
        mockStatic(EntityLifecycleEventDispatcher.class)) {
      dispatchers.when(EntityLifecycleEventDispatcher::getInstance).thenReturn(dispatcher);
      SearchRepository.beginSearchWriteDeferral();
      try {
        spied.rewriteChunksOfRenamed(Entity.DOMAIN, List.of(subDomain));
        verifyNoInteractions(dispatcher);
        SearchRepository.drainSearchWriteDeferred()
            .forEach(SearchRepository.DeferredSearchWrite::run);
      } finally {
        SearchRepository.clearSearchWriteDeferred();
      }
    }

    final ArgumentCaptor<Consumer<List<EntityReference>>> work =
        ArgumentCaptor.forClass(Consumer.class);
    verify(dispatcher)
        .submitInEntityOrder(
            eq(List.of(subDomainReference)), eq("rewriteChunksOfRenamed"), work.capture());
    verifyNoInteractions(handler);
    work.getValue().accept(List.of(subDomainReference));
    verify(handler).updateEmbedding(loaded);
  }

  /** A rename whose refresh could not run is queued for the renamed entity, and replayed. */
  @Test
  void aQueuedRenameIsReplayedAsTheSameRefresh() throws Exception {
    ChildChunkAccessRefresh chunkAccess = mock(ChildChunkAccessRefresh.class);
    setPrivateField(repository, "childChunkAccess", chunkAccess);
    vectorSearchOn(repository);
    EntityInterface<?> tag = mockEntity(Entity.TAG, UUID.randomUUID(), "Cls.new");

    repository.replayQueuedChunkRefresh(
        new SearchRepository.QueuedUnder(Entity.TAG, tag.getId(), "Cls.old"),
        changeDescription(
            List.of(),
            List.of(
                new FieldChange()
                    .withName(Entity.FIELD_FULLY_QUALIFIED_NAME)
                    .withOldValue("Cls.old")
                    .withNewValue("Cls.new")),
            List.of()));

    ArgumentCaptor<ChildChunkAccessRefresh.Refresh> scheduled =
        ArgumentCaptor.forClass(ChildChunkAccessRefresh.Refresh.class);
    verify(chunkAccess).schedule(scheduled.capture());
    assertEquals("Cls.old", scheduled.getValue().heldNames().getFirst().value());
  }

  /**
   * A replay for a retry row the worker holds ends the row through the callbacks it is given: the
   * scheduled refresh completes it and records a failed attempt on it, and a replay with nothing to
   * schedule completes it at once.
   */
  @Test
  void aReplayForAHeldRowEndsTheRowThroughTheRefreshItSchedules() throws Exception {
    final ChildChunkAccessRefresh chunkAccess = mock(ChildChunkAccessRefresh.class);
    setPrivateField(repository, "childChunkAccess", chunkAccess);
    final ChangeDescription renaming =
        changeDescription(
            List.of(),
            List.of(
                new FieldChange()
                    .withName(Entity.FIELD_FULLY_QUALIFIED_NAME)
                    .withOldValue("Cls.old")
                    .withNewValue("Cls.new")),
            List.of());
    final SearchRepository.QueuedUnder queued =
        new SearchRepository.QueuedUnder(Entity.TAG, UUID.randomUUID(), "Cls.old");
    final List<String> ended = new ArrayList<>();
    final SearchRepository.ReplayClaim claim =
        new SearchRepository.ReplayClaim(() -> ended.add("completed"), () -> ended.add("failed"));

    repository.replayQueuedChunkRefresh(queued, renaming, claim);
    assertEquals(
        List.of("completed"), ended, "vector search is off: nothing to schedule completes the row");
    vectorSearchOn(repository);
    ended.clear();
    repository.replayQueuedChunkRefresh(queued, renaming, claim);

    final ArgumentCaptor<ChildChunkAccessRefresh.Refresh> scheduled =
        ArgumentCaptor.forClass(ChildChunkAccessRefresh.Refresh.class);
    verify(chunkAccess).schedule(scheduled.capture());
    assertEquals(List.of(), ended, "scheduled, not ended");
    scheduled.getValue().requeue().run();
    scheduled.getValue().completed().run();
    assertEquals(List.of("failed", "completed"), ended);
  }

  /**
   * A replayed refresh that a full queue rejects did not run, so it hands its retry row back
   * through {@code released} alone: neither as ended, nor as a failed attempt.
   */
  @Test
  void aReplayedRenameThatAFullQueueRejectsIsReleasedAndNothingElse() throws Exception {
    setPrivateField(repository, "childChunkAccess", InlineChildChunkAccessRefresh.withFullQueue());
    vectorSearchOn(repository);
    final List<String> ended = new ArrayList<>();

    repository.replayQueuedChunkRefresh(
        new SearchRepository.QueuedUnder(Entity.TAG, UUID.randomUUID(), "Cls.old"),
        changeDescription(
            List.of(),
            List.of(
                new FieldChange()
                    .withName(Entity.FIELD_FULLY_QUALIFIED_NAME)
                    .withOldValue("Cls.old")
                    .withNewValue("Cls.new")),
            List.of()),
        recordingClaim(ended));

    assertEquals(List.of("released"), ended);
  }

  @Test
  void aReplayedDeleteThatAFullQueueRejectsIsReleasedAndNothingElse() throws Exception {
    setPrivateField(repository, "childChunkAccess", InlineChildChunkAccessRefresh.withFullQueue());
    vectorSearchOn(repository);
    final List<String> ended = new ArrayList<>();

    repository.replayQueuedChunkRefresh(
        new SearchRepository.QueuedUnder(Entity.TAG, UUID.randomUUID(), "Cls.gone"),
        changeDescription(
            List.of(),
            List.of(),
            List.of(
                new FieldChange()
                    .withName(SearchRepository.DELETED_CHUNK_VALUE)
                    .withOldValue("Cls.gone")
                    .withNewValue(Entity.TAG))),
        recordingClaim(ended));

    assertEquals(List.of("released"), ended);
  }

  private static SearchRepository.ReplayClaim recordingClaim(List<String> ended) {
    return new SearchRepository.ReplayClaim(
        () -> ended.add("completed"), () -> ended.add("failed"), () -> ended.add("released"));
  }

  /**
   * The move runs inside the data product's update transaction. The moved assets' chunks must be
   * rewritten from what the move committed, not from what the database answered before it did.
   */
  @Test
  void aDataProductMoveRefreshesTheMovedAssetsFromWhatTheMoveCommitted() throws Exception {
    EntityReference from = new EntityReference().withId(UUID.randomUUID()).withType(Entity.DOMAIN);
    EntityReference to = new EntityReference().withId(UUID.randomUUID()).withType(Entity.DOMAIN);
    UUID orders = UUID.randomUUID();
    Map<UUID, List<EntityReference>> committedDomains = new ConcurrentHashMap<>();
    committedDomains.put(orders, List.of(from));
    List<List<EntityReference>> rewritten = new ArrayList<>();
    setPrivateField(
        repository,
        "childChunkAccess",
        InlineChildChunkAccessRefresh.recording(
            (type, ids) ->
                ids.stream()
                    .map(id -> new Table().withId(id).withDomains(committedDomains.get(id)))
                    .toList(),
            entities -> entities.forEach(entity -> rewritten.add(entity.getDomains()))));

    SearchRepository.beginSearchWriteDeferral();
    try {
      repository.propagateInheritedDomainsToChildren(
          List.of(new EntityReference().withId(orders).withType(Entity.TABLE)), List.of(to));
      committedDomains.put(orders, List.of(to));
      SearchRepository.drainSearchWriteDeferred()
          .forEach(SearchRepository.DeferredSearchWrite::run);
    } finally {
      SearchRepository.clearSearchWriteDeferred();
    }

    assertEquals(List.of(List.of(to)), rewritten);
  }

  private static final UUID SALES_ID = UUID.randomUUID();
  private static final List<String> LABEL_NAME_FIELDS =
      List.of("tags.tagFQN", "policyTags", "tier.tagFQN", "certification.tagLabel.tagFQN");

  private VectorIndexService vectorSearchOn(SearchRepository target) throws Exception {
    VectorIndexService vector = mock(VectorIndexService.class);
    when(vector.executeGenericRequest(anyString(), anyString(), any()))
        .thenReturn("{\"hits\":{\"hits\":[]}}");
    setPrivateField(target, "vectorIndexService", vector);
    target
        .getSearchConfiguration()
        .setNaturalLanguageSearch(
            new NaturalLanguageSearchConfiguration()
                .withEnabled(true)
                .withSemanticSearchEnabled(true));
    return vector;
  }

  /** Each first child page requested, as its endpoint and the parent field it matches on. */
  private static List<String> awaitChildListings(VectorIndexService vector, int expected)
      throws Exception {
    ArgumentCaptor<String> endpoints = ArgumentCaptor.forClass(String.class);
    ArgumentCaptor<String> bodies = ArgumentCaptor.forClass(String.class);
    verify(vector, timeout(10_000).times(expected))
        .executeGenericRequest(eq("POST"), endpoints.capture(), bodies.capture());
    List<String> listings = new ArrayList<>();
    for (int i = 0; i < endpoints.getAllValues().size(); i++) {
      JsonNode term =
          JsonUtils.readTree(bodies.getAllValues().get(i))
              .at("/query/bool/filter/0/bool/should/0/term");
      listings.add(endpoints.getAllValues().get(i) + " " + term.fieldNames().next());
    }
    return listings;
  }

  private ChangeDescription ownersAdded() {
    EntityReference owner = new EntityReference().withId(UUID.randomUUID()).withType(Entity.USER);
    return changeDescription(
        List.of(new FieldChange().withName(Entity.FIELD_OWNERS).withNewValue(List.of(owner))),
        List.of(),
        List.of());
  }

  @Test
  void propagateInheritedFieldsToChildrenSkipsNonTagChangesForTimeSeriesChildren()
      throws IOException {
    IndexMapping timeSeriesOnlyMapping =
        IndexMapping.builder()
            .indexName("test_case_search_index")
            .alias("testCase")
            .childAliases(List.of(Entity.TEST_CASE_RESOLUTION_STATUS, Entity.TEST_CASE_RESULT))
            .indexMappingFile("/elasticsearch/%s/test_case_index_mapping.json")
            .build();
    EntityInterface<?> testCase = mockEntity(Entity.TEST_CASE, UUID.randomUUID(), "test_case");
    when(testCase.getOwners())
        .thenReturn(List.of(new EntityReference().withId(UUID.randomUUID()).withType(Entity.USER)));
    when(testCase.getDomains())
        .thenReturn(
            List.of(new EntityReference().withId(UUID.randomUUID()).withType(Entity.DOMAIN)));
    ChangeDescription changeDescription =
        changeDescription(
            List.of(
                new FieldChange().withName(Entity.FIELD_OWNERS),
                new FieldChange().withName(Entity.FIELD_DOMAINS)),
            List.of(
                new FieldChange()
                    .withName(Entity.FIELD_DISPLAY_NAME)
                    .withOldValue("Old Name")
                    .withNewValue("New Name")),
            List.of());

    repository.propagateInheritedFieldsToChildren(
        Entity.TEST_CASE,
        testCase.getId().toString(),
        changeDescription,
        timeSeriesOnlyMapping,
        testCase);

    verify(searchClient, never()).updateChildren(any(List.class), any(Pair.class), any(Pair.class));
  }

  @Test
  @SuppressWarnings("unchecked")
  void propagateInheritedFieldsToChildrenRoutesTagsIntoEmbeddedTimeSeriesTestCase()
      throws IOException {
    IndexMapping tableWithTimeSeriesChildren =
        IndexMapping.builder()
            .indexName("table_search_index")
            .alias("table")
            .childAliases(
                List.of(
                    Entity.TEST_CASE_RESOLUTION_STATUS,
                    Entity.TEST_CASE_RESULT,
                    Entity.TABLE_COLUMN))
            .indexMappingFile("/elasticsearch/%s/table_index_mapping.json")
            .build();
    EntityInterface<?> table = mockEntity(Entity.TABLE, UUID.randomUUID(), "orders");
    TagLabel oldTag =
        new TagLabel()
            .withTagFQN("Glossary.Old")
            .withSource(TagLabel.TagSource.GLOSSARY)
            .withLabelType(TagLabel.LabelType.MANUAL);
    TagLabel newTag =
        new TagLabel()
            .withTagFQN("Glossary.New")
            .withSource(TagLabel.TagSource.GLOSSARY)
            .withLabelType(TagLabel.LabelType.MANUAL);
    ChangeDescription changeDescription =
        changeDescription(
            List.of(
                new FieldChange()
                    .withName(Entity.FIELD_TAGS)
                    .withNewValue(JsonUtils.pojoToJson(List.of(newTag)))),
            List.of(),
            List.of(
                new FieldChange()
                    .withName(Entity.FIELD_TAGS)
                    .withOldValue(JsonUtils.pojoToJson(List.of(oldTag)))));

    repository.propagateInheritedFieldsToChildren(
        Entity.TABLE,
        table.getId().toString(),
        changeDescription,
        tableWithTimeSeriesChildren,
        table);

    verify(searchClient)
        .updateChildrenInBackground(
            eq(List.of("cluster_tableColumn")), any(Pair.class), any(Pair.class));
    ArgumentCaptor<Pair<String, String>> parentMatchCaptor = ArgumentCaptor.forClass(Pair.class);
    ArgumentCaptor<Pair<String, Map<String, Object>>> updatesCaptor =
        ArgumentCaptor.forClass(Pair.class);
    verify(searchClient)
        .updateChildren(
            eq(List.of("cluster_testCaseResolutionStatus", "cluster_testCaseResult")),
            parentMatchCaptor.capture(),
            updatesCaptor.capture());

    assertEquals("table.id", parentMatchCaptor.getValue().getKey());
    assertEquals(table.getId().toString(), parentMatchCaptor.getValue().getValue());
    String script = updatesCaptor.getValue().getKey();
    assertTrue(script.contains("ctx._source.testCase.tags"));
    assertTrue(script.contains("params.tagAdded"));
    assertTrue(script.contains("params.tagDeleted"));
    assertTrue(script.contains(TagLabel.LabelType.DERIVED.value()));
    assertFalse(
        script.contains(TagLabel.LabelType.PROPAGATED.value()),
        "a lineage-propagated label belongs to the child and must not be removed");
    assertFalse(
        script.contains("ctx._source.classificationTags"),
        "the root-tag re-separation script is invalid for time-series mappings");

    Map<String, Object> params = updatesCaptor.getValue().getValue();
    assertEquals(Set.of("tagAdded", "tagDeleted"), params.keySet());
    assertTrue(
        ((List<TagLabel>) params.get("tagAdded"))
            .stream().allMatch(tag -> tag.getLabelType() == TagLabel.LabelType.DERIVED));
    assertTrue(
        ((List<TagLabel>) params.get("tagDeleted"))
            .stream().allMatch(tag -> tag.getLabelType() == TagLabel.LabelType.DERIVED));
  }

  /**
   * A tags-only change must leave the column documents to the tag cascade alone. Running the
   * inherited-field update as well put two update-by-query operations on the same documents
   * milliseconds apart; both are submitted with {@code conflicts=proceed}, so whichever lost the
   * version race was skipped silently, and the tag write was usually the loser.
   */
  @Test
  @SuppressWarnings("unchecked")
  void tableTagOnlyChangeLeavesColumnDocsToTheTagCascade() throws Exception {
    SearchRepository repo =
        newRepository(
            Map.of(Entity.TABLE, TABLE_MAPPING, Entity.TABLE_COLUMN, COLUMN_MAPPING), "cluster");
    Table table = mock(Table.class);
    UUID tableId = UUID.randomUUID();
    EntityReference tableRef =
        new EntityReference().withId(tableId).withType(Entity.TABLE).withName("orders");
    when(table.getEntityReference()).thenReturn(tableRef);
    when(table.getId()).thenReturn(tableId);
    when(table.getName()).thenReturn("orders");
    when(table.getFullyQualifiedName()).thenReturn("svc.db.schema.orders");

    TagLabel tag =
        new TagLabel()
            .withTagFQN("Glossary.Revenue")
            .withSource(TagLabel.TagSource.GLOSSARY)
            .withLabelType(TagLabel.LabelType.MANUAL);
    ChangeDescription tagChange =
        changeDescription(
            List.of(
                new FieldChange()
                    .withName(Entity.FIELD_TAGS)
                    .withNewValue(JsonUtils.pojoToJson(List.of(tag)))),
            List.of(),
            List.of());

    try (MockedStatic<SearchUtils> search =
        mockStatic(SearchUtils.class, Mockito.CALLS_REAL_METHODS)) {
      search.when(SearchUtils::isAccessControlEnabled).thenReturn(false);
      invokePrivateMethod(
          repo,
          "syncTableColumns",
          new Class<?>[] {Table.class, ChangeDescription.class},
          table,
          tagChange);
    }
    repo.propagateInheritedFieldsToChildren(
        Entity.TABLE, tableId.toString(), tagChange, TABLE_MAPPING, table);

    verify(searchClient, never()).deleteEntityByFields(anyList(), anyList());
    verify(searchClient, never()).createEntities(anyString(), anyList());
    verify(searchClient, never())
        .updateChildren(
            eq(List.of("cluster_column_search_index")),
            eq(new ImmutablePair<>("table.id", tableId.toString())),
            argThat(update -> SearchClient.DEFAULT_UPDATE_SCRIPT.equals(update.getKey())));

    ArgumentCaptor<Pair<String, Map<String, Object>>> tagUpdateCaptor =
        ArgumentCaptor.forClass(Pair.class);
    verify(searchClient)
        .updateChildrenInBackground(
            eq(List.of("cluster_tableColumn")),
            eq(new ImmutablePair<>("table.id", tableId.toString())),
            tagUpdateCaptor.capture());
    assertTrue(tagUpdateCaptor.getValue().getKey().contains("ctx._source.tags"));
    List<TagLabel> inheritedTags =
        (List<TagLabel>) tagUpdateCaptor.getValue().getValue().get("tagAdded");
    assertEquals(1, inheritedTags.size());
    assertEquals(TagLabel.LabelType.DERIVED, inheritedTags.getFirst().getLabelType());
  }

  /**
   * Under search access control a column entry's policyTags carry its table's tags, which the tag
   * cascade does not maintain, so a tags-only change rebuilds the entries.
   */
  @Test
  void tableTagOnlyChangeRebuildsColumnDocsUnderSearchAccessControl() throws Exception {
    SearchRepository repo =
        newRepository(
            Map.of(Entity.TABLE, TABLE_MAPPING, Entity.TABLE_COLUMN, COLUMN_MAPPING), "cluster");
    UUID tableId = UUID.randomUUID();
    Table table =
        new Table()
            .withId(tableId)
            .withName("orders")
            .withFullyQualifiedName("svc.db.schema.orders")
            .withColumns(
                List.of(
                    new Column()
                        .withName("amount")
                        .withFullyQualifiedName("svc.db.schema.orders.amount")
                        .withDataType(ColumnDataType.INT)))
            .withTags(List.of(new TagLabel().withTagFQN("PII.Sensitive")));
    ChangeDescription tagChange =
        changeDescription(
            List.of(new FieldChange().withName(Entity.FIELD_TAGS).withNewValue("[]")),
            List.of(),
            List.of());

    try (MockedStatic<SearchUtils> search =
        mockStatic(SearchUtils.class, Mockito.CALLS_REAL_METHODS)) {
      search.when(SearchUtils::isAccessControlEnabled).thenReturn(true);
      invokePrivateMethod(
          repo,
          "syncTableColumns",
          new Class<?>[] {Table.class, ChangeDescription.class},
          table,
          tagChange);
    }

    @SuppressWarnings("unchecked")
    ArgumentCaptor<List<Map<String, String>>> docs = ArgumentCaptor.forClass(List.class);
    verify(searchClient).createEntities(eq("cluster_column_search_index"), docs.capture());
    JsonNode columnDoc = JsonUtils.readTree(docs.getValue().getFirst().values().iterator().next());
    assertEquals("PII.Sensitive", columnDoc.path("policyTags").path(0).asText());
  }

  /**
   * A tags change made together with another field rebuilds the column documents rather than
   * running the inherited-field update next to the tag cascade: those two would write different
   * fields of the same documents at once, and conflicts=proceed drops whichever loses. The rebuilt
   * documents carry the table's term already.
   */
  @Test
  @SuppressWarnings("unchecked")
  void tableTagChangeMixedWithAnotherFieldRebuildsTheColumnDocs() throws Exception {
    SearchRepository repo =
        newRepository(
            Map.of(Entity.TABLE, TABLE_MAPPING, Entity.TABLE_COLUMN, COLUMN_MAPPING), "cluster");
    UUID tableId = UUID.randomUUID();
    TagLabel term =
        new TagLabel()
            .withTagFQN("Glossary.Revenue")
            .withSource(TagLabel.TagSource.GLOSSARY)
            .withLabelType(TagLabel.LabelType.MANUAL);
    Table table =
        new Table()
            .withId(tableId)
            .withName("orders")
            .withFullyQualifiedName("svc.db.schema.orders")
            .withTags(List.of(term))
            .withColumns(
                List.of(
                    new Column()
                        .withName("amount")
                        .withFullyQualifiedName("svc.db.schema.orders.amount")));
    ChangeDescription tagAndDescriptionChange =
        changeDescription(
            List.of(
                new FieldChange()
                    .withName(Entity.FIELD_TAGS)
                    .withNewValue(JsonUtils.pojoToJson(List.of(term)))),
            List.of(
                new FieldChange()
                    .withName(Entity.FIELD_DESCRIPTION)
                    .withOldValue("old")
                    .withNewValue("new")),
            List.of());

    invokePrivateMethod(
        repo,
        "syncTableColumns",
        new Class<?>[] {Table.class, ChangeDescription.class},
        table,
        tagAndDescriptionChange);

    verify(searchClient)
        .deleteEntityByFields(
            eq(List.of("cluster_column_search_index")),
            eq(List.of(new ImmutablePair<>("table.id", tableId.toString()))));
    verify(searchClient, never())
        .updateChildren(
            eq(List.of("cluster_column_search_index")),
            any(Pair.class),
            argThat(update -> SearchClient.DEFAULT_UPDATE_SCRIPT.equals(update.getKey())));
    ArgumentCaptor<List<Map<String, String>>> docsCaptor = ArgumentCaptor.forClass(List.class);
    verify(searchClient).createEntities(eq("cluster_column_search_index"), docsCaptor.capture());
    JsonNode columnDoc =
        JsonUtils.readTree(docsCaptor.getValue().getFirst().values().iterator().next());
    assertEquals("Glossary.Revenue", columnDoc.path("tags").path(0).path("tagFQN").asText());
    assertEquals(
        TagLabel.LabelType.DERIVED.value(),
        columnDoc.path("tags").path(0).path("labelType").asText());
  }

  /**
   * A column cannot be followed, so a follow or unfollow of its table writes nothing to the column
   * documents. They used to copy the table's followers, which listed the columns among a user's
   * followed assets and rewrote every column document on each follow.
   */
  @Test
  void tableFollowOnlyChangeLeavesColumnDocsAlone() throws Exception {
    SearchRepository repo =
        newRepository(
            Map.of(Entity.TABLE, TABLE_MAPPING, Entity.TABLE_COLUMN, COLUMN_MAPPING), "cluster");
    EntityReference follower =
        new EntityReference().withId(UUID.randomUUID()).withType(Entity.USER);
    Table table = followedTableWithOneColumn(follower);

    invokePrivateMethod(
        repo,
        "syncTableColumns",
        new Class<?>[] {Table.class, ChangeDescription.class},
        table,
        changeDescription(
            List.of(
                new FieldChange().withName(Entity.FIELD_FOLLOWERS).withNewValue(List.of(follower))),
            List.of(),
            List.of()));

    verify(searchClient, never()).updateChildren(anyList(), any(Pair.class), any(Pair.class));
    verify(searchClient, never()).deleteEntityByFields(anyList(), anyList());
    verify(searchClient, never()).createEntities(anyString(), anyList());
  }

  /** The inherited fields a table change writes to its column documents leave out followers. */
  @Test
  @SuppressWarnings("unchecked")
  void tableColumnsInheritedFieldUpdateCarriesNoFollowers() throws Exception {
    SearchRepository repo =
        newRepository(
            Map.of(Entity.TABLE, TABLE_MAPPING, Entity.TABLE_COLUMN, COLUMN_MAPPING), "cluster");
    Table table =
        followedTableWithOneColumn(
            new EntityReference().withId(UUID.randomUUID()).withType(Entity.USER));

    invokePrivateMethod(
        repo,
        "syncTableColumns",
        new Class<?>[] {Table.class, ChangeDescription.class},
        table,
        changeDescription(
            List.of(),
            List.of(
                new FieldChange()
                    .withName(Entity.FIELD_DESCRIPTION)
                    .withOldValue("old")
                    .withNewValue("new")),
            List.of()));

    ArgumentCaptor<Pair<String, Map<String, Object>>> update = ArgumentCaptor.forClass(Pair.class);
    verify(searchClient)
        .updateChildren(
            eq(List.of("cluster_column_search_index")),
            eq(new ImmutablePair<>("table.id", table.getId().toString())),
            update.capture());
    assertTrue(update.getValue().getValue().containsKey("table"));
    assertFalse(update.getValue().getValue().containsKey(Entity.FIELD_FOLLOWERS));
  }

  private static Table followedTableWithOneColumn(EntityReference follower) {
    return new Table()
        .withId(UUID.randomUUID())
        .withName("orders")
        .withFullyQualifiedName("svc.db.schema.orders")
        .withFollowers(List.of(follower))
        .withColumns(
            List.of(
                new Column()
                    .withName("amount")
                    .withFullyQualifiedName("svc.db.schema.orders.amount")));
  }

  @Test
  void retryPropagationDropsTagDeltaThatNoLongerMatchesTheParent() throws IOException {
    EntityInterface<?> table = mockEntity(Entity.TABLE, UUID.randomUUID(), "orders");
    TagLabel removedAfterQueuedAdd =
        new TagLabel()
            .withTagFQN("Glossary.Removed")
            .withSource(TagLabel.TagSource.GLOSSARY)
            .withLabelType(TagLabel.LabelType.MANUAL);
    TagLabel readdedAfterQueuedDelete =
        new TagLabel()
            .withTagFQN("Glossary.Readded")
            .withSource(TagLabel.TagSource.GLOSSARY)
            .withLabelType(TagLabel.LabelType.MANUAL);
    when(table.getTags()).thenReturn(List.of(readdedAfterQueuedDelete));
    ChangeDescription staleDelta =
        changeDescription(
            List.of(
                new FieldChange()
                    .withName(Entity.FIELD_TAGS)
                    .withNewValue(List.of(removedAfterQueuedAdd))),
            List.of(),
            List.of(
                new FieldChange()
                    .withName(Entity.FIELD_TAGS)
                    .withOldValue(List.of(readdedAfterQueuedDelete))));

    replay(table, table, staleDelta);

    verify(searchClient, never()).updateChildren(any(List.class), any(Pair.class), any(Pair.class));
    verify(searchClient, never())
        .updateChildrenInBackground(any(List.class), any(Pair.class), any(Pair.class));
  }

  @Test
  @SuppressWarnings("unchecked")
  void aReplayCarriesTheParentsOwnersAsTheyAreWhenItIsBuilt() throws IOException {
    UUID tableId = UUID.randomUUID();
    EntityInterface<?> loadedBeforeTheCascade = mockEntity(Entity.TABLE, tableId, "orders");
    EntityReference ownerBeforeTheCascade =
        new EntityReference().withId(UUID.randomUUID()).withType(Entity.USER);
    when(loadedBeforeTheCascade.getOwners()).thenReturn(List.of(ownerBeforeTheCascade));
    EntityInterface<?> current = mockEntity(Entity.TABLE, tableId, "orders");
    EntityReference currentOwner =
        new EntityReference().withId(UUID.randomUUID()).withType(Entity.USER);
    when(current.getOwners()).thenReturn(List.of(currentOwner));

    replay(
        loadedBeforeTheCascade,
        current,
        changeDescription(
            List.of(), List.of(new FieldChange().withName(Entity.FIELD_OWNERS)), List.of()));

    ArgumentCaptor<Pair<String, Map<String, Object>>> updates = ArgumentCaptor.forClass(Pair.class);
    verify(searchClient)
        .updateChildrenInBackground(
            eq(List.of("cluster_tableColumn")), any(Pair.class), updates.capture());
    assertEquals(
        List.of(currentOwner.getId()),
        ((List<EntityReference>) updates.getValue().getValue().get("updatedOwners"))
            .stream().map(EntityReference::getId).toList());
  }

  @Test
  void aReplayOfAParentDeletedSinceItWasQueuedSendsNothing() throws IOException {
    UUID tableId = UUID.randomUUID();
    EntityInterface<?> table = mockEntity(Entity.TABLE, tableId, "orders");
    when(table.getOwners())
        .thenReturn(List.of(new EntityReference().withId(UUID.randomUUID()).withType(Entity.USER)));

    replay(
        table,
        null,
        changeDescription(
            List.of(), List.of(new FieldChange().withName(Entity.FIELD_OWNERS)), List.of()));

    verify(searchClient, never())
        .updateChildrenInBackground(any(List.class), any(Pair.class), any(Pair.class));
  }

  @Test
  void aDisplayNameTheParentChangedAgainIsNotReplayedFromTheQueuedChange() throws IOException {
    UUID tableId = UUID.randomUUID();
    EntityInterface<?> current = mockEntity(Entity.TABLE, tableId, "orders");
    when(current.getDisplayName()).thenReturn("Newer Orders");

    replay(
        current,
        current,
        changeDescription(
            List.of(),
            List.of(
                new FieldChange()
                    .withName(Entity.FIELD_DISPLAY_NAME)
                    .withOldValue("Orders")
                    .withNewValue("Queued Orders")),
            List.of()));

    verify(searchClient, never())
        .updateChildrenInBackground(any(List.class), any(Pair.class), any(Pair.class));
  }

  @Test
  @SuppressWarnings("unchecked")
  void aDisplayNameTheParentStillHasIsReplayed() throws IOException {
    UUID tableId = UUID.randomUUID();
    EntityInterface<?> current = mockEntity(Entity.TABLE, tableId, "orders");
    when(current.getDisplayName()).thenReturn("Queued Orders");

    replay(
        current,
        current,
        changeDescription(
            List.of(),
            List.of(
                new FieldChange()
                    .withName(Entity.FIELD_DISPLAY_NAME)
                    .withOldValue("Orders")
                    .withNewValue("Queued Orders")),
            List.of()));

    ArgumentCaptor<Pair<String, Map<String, Object>>> updates = ArgumentCaptor.forClass(Pair.class);
    verify(searchClient)
        .updateChildrenInBackground(
            eq(List.of("cluster_tableColumn")), any(Pair.class), updates.capture());
    assertEquals("Queued Orders", updates.getValue().getValue().get(Entity.FIELD_DISPLAY_NAME));
  }

  @Test
  void aChildIndexThatCouldNotBeRefreshedBeforeAReplayIsLoggedAsAWarning() throws IOException {
    UUID tableId = UUID.randomUUID();
    EntityInterface<?> table = mockEntity(Entity.TABLE, tableId, "orders");
    when(table.getOwners())
        .thenReturn(List.of(new EntityReference().withId(UUID.randomUUID()).withType(Entity.USER)));
    doThrow(new IOException("refresh refused"))
        .when(searchClient)
        .refreshIndex("cluster_tableColumn");
    Logger logger = (Logger) LoggerFactory.getLogger(SearchRepository.class);
    ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.start();
    logger.addAppender(appender);
    try {
      replay(
          table,
          table,
          changeDescription(
              List.of(), List.of(new FieldChange().withName(Entity.FIELD_OWNERS)), List.of()));

      assertTrue(
          appender.list.stream()
              .anyMatch(
                  event ->
                      event.getLevel() == Level.WARN
                          && event.getFormattedMessage().contains("cluster_tableColumn")),
          appender.list.toString());
    } finally {
      logger.detachAppender(appender);
    }
  }

  @Test
  void aPropagationScriptLeavesAChildItWouldNotChangeUnwritten() throws Exception {
    EntityInterface<?> table = mockEntity(Entity.TABLE, UUID.randomUUID(), "orders");
    when(table.getOwners())
        .thenReturn(List.of(new EntityReference().withId(UUID.randomUUID()).withType(Entity.USER)));

    String script =
        invokeGetInheritedFieldChanges(
                changeDescription(
                    List.of(), List.of(new FieldChange().withName(Entity.FIELD_OWNERS)), List.of()),
                table)
            .getKey();

    assertTrue(script.contains("ctx.op = 'noop'"), script);
    assertTrue(script.contains("ctx._source.get('owners')"), script);
  }

  // Replays a queued change the way the retry worker does: the worker passes the parent it loaded
  // before reindexing the children, and the parent read again from the database is current.
  private void replay(
      EntityInterface<?> passed, EntityInterface<?> current, ChangeDescription change)
      throws IOException {
    UUID id = passed.getId();
    try (MockedStatic<Entity> entities = mockStatic(Entity.class, Mockito.CALLS_REAL_METHODS)) {
      if (current == null) {
        entities
            .when(
                () ->
                    Entity.getEntity(
                        eq(Entity.TABLE), eq(id), anyString(), eq(Include.ALL), eq(false)))
            .thenThrow(EntityNotFoundException.byMessage("gone"));
      } else {
        entities
            .when(
                () ->
                    Entity.getEntity(
                        eq(Entity.TABLE), eq(id), anyString(), eq(Include.ALL), eq(false)))
            .thenReturn(current);
      }
      repository.propagateEntityAfterRetry(passed, change, new RecordedClaim());
    }
  }

  @Test
  void aReplayedPropagationRefreshesTheChildIndexItRewritesFirst() throws IOException {
    EntityInterface<?> table = mockEntity(Entity.TABLE, UUID.randomUUID(), "orders");
    TagLabel currentTag =
        new TagLabel()
            .withTagFQN("Glossary.Current")
            .withSource(TagLabel.TagSource.GLOSSARY)
            .withLabelType(TagLabel.LabelType.MANUAL);
    when(table.getTags()).thenReturn(List.of(currentTag));

    replay(
        table,
        table,
        changeDescription(
            List.of(
                new FieldChange().withName(Entity.FIELD_TAGS).withNewValue(List.of(currentTag))),
            List.of(),
            List.of()));

    InOrder replay = inOrder(searchClient);
    replay.verify(searchClient).refreshIndex("cluster_tableColumn");
    replay
        .verify(searchClient)
        .updateChildrenInBackground(
            eq(List.of("cluster_tableColumn")), any(Pair.class), any(Pair.class));
  }

  @Test
  @SuppressWarnings("unchecked")
  void retryPropagationKeepsOnlyTagDeltaConsistentWithTheParent() throws IOException {
    EntityInterface<?> table = mockEntity(Entity.TABLE, UUID.randomUUID(), "orders");
    TagLabel currentTag =
        new TagLabel()
            .withTagFQN("Glossary.Current")
            .withSource(TagLabel.TagSource.GLOSSARY)
            .withLabelType(TagLabel.LabelType.MANUAL);
    TagLabel removedTag =
        new TagLabel()
            .withTagFQN("Glossary.Removed")
            .withSource(TagLabel.TagSource.GLOSSARY)
            .withLabelType(TagLabel.LabelType.MANUAL);
    TagLabel staleAdd =
        new TagLabel()
            .withTagFQN("Glossary.StaleAdd")
            .withSource(TagLabel.TagSource.GLOSSARY)
            .withLabelType(TagLabel.LabelType.MANUAL);
    TagLabel anotherCurrentTag =
        new TagLabel().withTagFQN("Glossary.Another").withSource(TagLabel.TagSource.GLOSSARY);
    when(table.getTags()).thenReturn(List.of(currentTag, anotherCurrentTag));
    ChangeDescription queuedDelta =
        changeDescription(
            List.of(
                new FieldChange()
                    .withName(Entity.FIELD_TAGS)
                    .withNewValue(List.of(currentTag, staleAdd))),
            List.of(
                new FieldChange()
                    .withName(Entity.FIELD_TAGS)
                    .withNewValue(List.of(anotherCurrentTag))),
            List.of(
                new FieldChange()
                    .withName(Entity.FIELD_TAGS)
                    .withOldValue(List.of(removedTag, currentTag))));

    replay(table, table, queuedDelta);

    ArgumentCaptor<Pair<String, Map<String, Object>>> updatesCaptor =
        ArgumentCaptor.forClass(Pair.class);
    verify(searchClient)
        .updateChildrenInBackground(
            eq(List.of("cluster_tableColumn")), any(Pair.class), updatesCaptor.capture());
    Map<String, Object> params = updatesCaptor.getValue().getValue();
    assertEquals(
        List.of("Glossary.Current", "Glossary.Another"),
        ((List<TagLabel>) params.get("tagAdded")).stream().map(TagLabel::getTagFQN).toList());
    assertEquals(
        List.of("Glossary.Removed"),
        ((List<TagLabel>) params.get("tagDeleted")).stream().map(TagLabel::getTagFQN).toList());
  }

  @Test
  void propagateInheritedFieldsToChildrenOnlyTargetsNonTimeSeriesChildren() throws IOException {
    EntityInterface<?> testCase = mockEntity(Entity.TEST_CASE, UUID.randomUUID(), "test_case");
    when(testCase.getOwners())
        .thenReturn(List.of(new EntityReference().withId(UUID.randomUUID()).withType(Entity.USER)));
    when(testCase.getDomains())
        .thenReturn(
            List.of(new EntityReference().withId(UUID.randomUUID()).withType(Entity.DOMAIN)));
    ChangeDescription changeDescription =
        changeDescription(
            List.of(
                new FieldChange().withName(Entity.FIELD_OWNERS),
                new FieldChange().withName(Entity.FIELD_DOMAINS)),
            List.of(
                new FieldChange()
                    .withName(Entity.FIELD_DISPLAY_NAME)
                    .withOldValue("Old Name")
                    .withNewValue("New Name")),
            List.of());

    repository.propagateInheritedFieldsToChildren(
        Entity.TEST_CASE,
        testCase.getId().toString(),
        changeDescription,
        TEST_CASE_MAPPING,
        testCase);

    @SuppressWarnings("unchecked")
    ArgumentCaptor<List<String>> targetsCaptor = ArgumentCaptor.forClass(List.class);
    @SuppressWarnings("unchecked")
    ArgumentCaptor<Pair<String, Map<String, Object>>> updatesCaptor =
        ArgumentCaptor.forClass(Pair.class);
    verify(searchClient)
        .updateChildrenInBackground(
            targetsCaptor.capture(), any(Pair.class), updatesCaptor.capture());

    assertEquals(List.of("cluster_tableColumn"), targetsCaptor.getValue());
    String entityChildScript = updatesCaptor.getValue().getLeft();
    assertTrue(entityChildScript.contains(Entity.FIELD_OWNERS));
    assertTrue(entityChildScript.contains(Entity.FIELD_DOMAINS));
    assertTrue(entityChildScript.contains(Entity.FIELD_DISPLAY_NAME));
  }

  @Test
  void propagateInheritedFieldsToChildrenKeepsTableClassificationTagsOffColumnEntries()
      throws IOException {
    IndexMapping tableWithTestCases =
        IndexMapping.builder()
            .indexName("table_search_index")
            .alias("table")
            .childAliases(List.of(Entity.TEST_CASE, Entity.TABLE_COLUMN))
            .indexMappingFile("/elasticsearch/%s/table_index_mapping.json")
            .build();
    EntityInterface<?> table = mockEntity(Entity.TABLE, UUID.randomUUID(), "orders");
    when(table.getOwners())
        .thenReturn(List.of(new EntityReference().withId(UUID.randomUUID()).withType(Entity.USER)));
    TagLabel tag =
        new TagLabel()
            .withTagFQN("PII.Sensitive")
            .withSource(TagLabel.TagSource.CLASSIFICATION)
            .withLabelType(TagLabel.LabelType.MANUAL);
    ChangeDescription changeDescription =
        changeDescription(
            List.of(
                new FieldChange()
                    .withName(Entity.FIELD_TAGS)
                    .withNewValue(JsonUtils.pojoToJson(List.of(tag))),
                new FieldChange().withName(Entity.FIELD_OWNERS)),
            List.of(),
            List.of());

    repository.propagateInheritedFieldsToChildren(
        Entity.TABLE, table.getId().toString(), changeDescription, tableWithTestCases, table);

    @SuppressWarnings("unchecked")
    ArgumentCaptor<List<String>> targetsCaptor = ArgumentCaptor.forClass(List.class);
    @SuppressWarnings("unchecked")
    ArgumentCaptor<Pair<String, Map<String, Object>>> updatesCaptor =
        ArgumentCaptor.forClass(Pair.class);
    verify(searchClient, times(2))
        .updateChildrenInBackground(
            targetsCaptor.capture(), any(Pair.class), updatesCaptor.capture());
    Map<List<String>, Map<String, Object>> paramsByTargets = new HashMap<>();
    for (int i = 0; i < targetsCaptor.getAllValues().size(); i++) {
      paramsByTargets.put(
          targetsCaptor.getAllValues().get(i), updatesCaptor.getAllValues().get(i).getRight());
    }
    Map<String, Object> testCaseParams = paramsByTargets.get(List.of("cluster_testCase"));
    Map<String, Object> columnParams = paramsByTargets.get(List.of("cluster_tableColumn"));
    assertTrue(testCaseParams.containsKey("tagAdded"));
    // The test cases' owners are written by the table's reconcile, ordered behind any reconcile of
    // a level above that is reading them; the column documents take the owners at once.
    assertFalse(testCaseParams.containsKey("updatedOwners"));
    assertFalse(columnParams.containsKey("tagAdded"));
    assertTrue(columnParams.containsKey("updatedOwners"));
  }

  @Test
  @SuppressWarnings("unchecked")
  void propagateInheritedFieldsToChildrenSendsColumnEntriesOnlyTheTermsTheyInherit()
      throws IOException {
    IndexMapping tableWithTestCases =
        IndexMapping.builder()
            .indexName("table_search_index")
            .alias("table")
            .childAliases(List.of(Entity.TEST_CASE, Entity.TABLE_COLUMN))
            .indexMappingFile("/elasticsearch/%s/table_index_mapping.json")
            .build();
    EntityInterface<?> table = mockEntity(Entity.TABLE, UUID.randomUUID(), "orders");
    TagLabel classificationTag =
        new TagLabel()
            .withTagFQN("PII.Sensitive")
            .withSource(TagLabel.TagSource.CLASSIFICATION)
            .withLabelType(TagLabel.LabelType.MANUAL);
    TagLabel term =
        new TagLabel()
            .withTagFQN("Glossary.Revenue")
            .withSource(TagLabel.TagSource.GLOSSARY)
            .withLabelType(TagLabel.LabelType.MANUAL);
    ChangeDescription changeDescription =
        changeDescription(
            List.of(
                new FieldChange()
                    .withName(Entity.FIELD_TAGS)
                    .withNewValue(JsonUtils.pojoToJson(List.of(classificationTag, term)))),
            List.of(),
            List.of());

    repository.propagateInheritedFieldsToChildren(
        Entity.TABLE, table.getId().toString(), changeDescription, tableWithTestCases, table);

    ArgumentCaptor<List<String>> targetsCaptor = ArgumentCaptor.forClass(List.class);
    ArgumentCaptor<Pair<String, Map<String, Object>>> updatesCaptor =
        ArgumentCaptor.forClass(Pair.class);
    verify(searchClient, times(2))
        .updateChildrenInBackground(
            targetsCaptor.capture(), any(Pair.class), updatesCaptor.capture());
    Map<List<String>, List<TagLabel>> addedByTargets = new HashMap<>();
    for (int i = 0; i < targetsCaptor.getAllValues().size(); i++) {
      addedByTargets.put(
          targetsCaptor.getAllValues().get(i),
          (List<TagLabel>) updatesCaptor.getAllValues().get(i).getRight().get("tagAdded"));
    }
    assertEquals(
        List.of("PII.Sensitive", "Glossary.Revenue"),
        addedByTargets.get(List.of("cluster_testCase")).stream().map(TagLabel::getTagFQN).toList());
    List<TagLabel> columnTags = addedByTargets.get(List.of("cluster_tableColumn"));
    assertEquals(
        List.of("Glossary.Revenue"), columnTags.stream().map(TagLabel::getTagFQN).toList());
    assertEquals(TagLabel.LabelType.DERIVED, columnTags.getFirst().getLabelType());
  }

  @Test
  void propagateInheritedFieldsToChildrenIncludesUnregisteredChildAliases() throws IOException {
    IndexMapping mappingWithUnregisteredChild =
        IndexMapping.builder()
            .indexName("test_case_search_index")
            .alias("testCase")
            .childAliases(List.of("unregisteredChild", Entity.TABLE_COLUMN))
            .indexMappingFile("/elasticsearch/%s/test_case_index_mapping.json")
            .build();
    EntityInterface<?> testCase = mockEntity(Entity.TEST_CASE, UUID.randomUUID(), "test_case");
    ChangeDescription changeDescription =
        changeDescription(
            List.of(),
            List.of(
                new FieldChange()
                    .withName(Entity.FIELD_DISPLAY_NAME)
                    .withOldValue("Old Name")
                    .withNewValue("New Name")),
            List.of());

    repository.propagateInheritedFieldsToChildren(
        Entity.TEST_CASE,
        testCase.getId().toString(),
        changeDescription,
        mappingWithUnregisteredChild,
        testCase);

    @SuppressWarnings("unchecked")
    ArgumentCaptor<List<String>> targetsCaptor = ArgumentCaptor.forClass(List.class);
    verify(searchClient)
        .updateChildrenInBackground(targetsCaptor.capture(), any(Pair.class), any(Pair.class));

    assertEquals(
        List.of("cluster_unregisteredChild", "cluster_tableColumn"), targetsCaptor.getValue());
  }

  @Test
  void deleteEntityByFqnPrefixUsesEntityIndex() throws IOException {
    EntityInterface<?> entity = mockEntity(Entity.TABLE, UUID.randomUUID(), "orders");

    repository.deleteEntityByFQNPrefix(entity);

    verify(searchClient)
        .deleteEntityByFQNPrefix("cluster_table_search_index", "svc.db.schema.orders");
  }

  @Test
  void whileAnyServerReindexesAnEntityItsLiveWritesReachTheLiveAndTheStagedIndex()
      throws IOException {
    String staged = "cluster_table_search_index_rebuild_1797000000000";
    EntityInterface<?> entity = mockEntity(Entity.TABLE, UUID.randomUUID(), "orders");

    repository.syncClusterStagedIndices(Map.of(Entity.TABLE, staged));
    repository.deleteEntityByFQNPrefix(entity);

    assertEquals(
        List.of("cluster_table_search_index", staged),
        repository.getWriteIndexNames(TABLE_MAPPING));
    assertEquals(
        List.of("cluster_table_search_index", staged),
        repository.getWriteFanoutTargets("cluster_table_search_index"));
    verify(searchClient)
        .deleteEntityByFQNPrefix("cluster_table_search_index", "svc.db.schema.orders");
    verify(searchClient).deleteEntityByFQNPrefix(staged, "svc.db.schema.orders");

    repository.syncClusterStagedIndices(Map.of());

    assertEquals(
        List.of("cluster_table_search_index"), repository.getWriteIndexNames(TABLE_MAPPING));
  }

  /**
   * A staged index carries no alias until it is promoted, so an update-by-query rooted on the
   * global alias alone missed it, and a tag removed while the reindex ran came back on promotion.
   */
  @Test
  void anUpdateByQueryOnTheGlobalAliasAlsoReachesTheIndexesBeingRebuilt() throws IOException {
    String staged = "cluster_table_search_index_rebuild_1797000000000";
    repository.syncClusterStagedIndices(Map.of(Entity.TABLE, staged));

    repository.deleteRelationshipFromSearch(UUID.randomUUID(), UUID.randomUUID());

    verify(searchClient)
        .updateChildren(eq(List.of(GLOBAL_ALIAS, staged)), any(Pair.class), any(Pair.class));
  }

  /**
   * A child cascade reaches the child type's own staged index, never every one: a script written
   * for column documents must not run on a staged table index another server is building.
   */
  @Test
  void aChildCascadeReachesOnlyTheChildTypesOwnStagedIndex() throws IOException {
    SearchRepository repo =
        newRepository(
            Map.of(Entity.TABLE, TABLE_MAPPING, Entity.TABLE_COLUMN, COLUMN_MAPPING), "cluster");
    String stagedColumns = "cluster_column_search_index_rebuild_1797000000000";
    repo.syncClusterStagedIndices(
        Map.of(
            Entity.TABLE,
            "cluster_table_search_index_rebuild_1797000000000",
            Entity.TABLE_COLUMN,
            stagedColumns));
    Table table = mock(Table.class);
    UUID tableId = UUID.randomUUID();
    when(table.getId()).thenReturn(tableId);
    when(table.getEntityReference())
        .thenReturn(new EntityReference().withId(tableId).withType(Entity.TABLE));
    when(table.getCertification())
        .thenReturn(
            new AssetCertification()
                .withTagLabel(new TagLabel().withName("Gold").withTagFQN("Certification.Gold")));

    try (MockedStatic<SettingsCache> settingsCache = columnIndexing(true)) {
      repo.propagateCertificationTags(
          Entity.TABLE,
          table,
          changeDescription(
              List.of(),
              List.of(
                  new FieldChange()
                      .withName("certification")
                      .withOldValue("{}")
                      .withNewValue("{}")),
              List.of()));
    }

    verify(searchClient)
        .updateChildren(
            eq(List.of("cluster_tableColumn", stagedColumns)), any(Pair.class), any(Pair.class));
  }

  @Test
  void aRecordedStagedIndexThatIsNotARebuildOfTheEntitysIndexIsNeverWrittenTo() {
    repository.syncClusterStagedIndices(Map.of(Entity.TABLE, "cluster_user_search_index"));

    assertEquals(
        List.of("cluster_table_search_index"), repository.getWriteIndexNames(TABLE_MAPPING));
  }

  @Test
  void aStagedIndexThisServerRetiredIsNotWrittenToAgainBecauseTheJobStillListsIt() {
    String staged = "cluster_table_search_index_rebuild_1797000000000";
    repository.registerStagedIndex(Entity.TABLE, staged);
    repository.unregisterStagedIndex(Entity.TABLE, staged);

    repository.syncClusterStagedIndices(Map.of(Entity.TABLE, staged));

    assertEquals(
        List.of("cluster_table_search_index"), repository.getWriteIndexNames(TABLE_MAPPING));
  }

  @Test
  void stagedIndexesReadFromTheJobStopRoutingOnceTheyAreThirtySecondsOld() {
    SearchRepository.ClusterStagedIndices read =
        new SearchRepository.ClusterStagedIndices(Map.of("canonical", "staged"), 1_000);

    assertEquals(Map.of("canonical", "staged"), read.current(1_000 + 30_000));
    assertEquals(Map.of(), read.current(1_000 + 30_001));
  }

  @Test
  void deleteTimeSeriesEntityByIdUsesEntityIndex() throws IOException {
    EntityTimeSeriesInterface entity =
        mockTimeSeriesEntity(Entity.TABLE, UUID.randomUUID(), "orders_ts");

    repository.deleteTimeSeriesEntityById(entity);

    verify(searchClient).deleteEntity("cluster_table_search_index", entity.getId().toString());
  }

  @Test
  void disabledGlossaryTagPropagationDoesNotWriteToSearch() {
    ChangeDescription changes =
        changeDescription(
            List.of(new FieldChange().withName(Entity.FIELD_TAGS).withNewValue("[]")),
            List.of(),
            List.of(new FieldChange().withName(Entity.FIELD_TAGS).withOldValue("[]")));
    try (MockedStatic<SettingsCache> settings = mockStatic(SettingsCache.class)) {
      settings.when(SettingsCache::isGlossaryTagPropagationEnabled).thenReturn(false);

      repository.propagateGlossaryTags(Entity.GLOSSARY_TERM, "Glossary.Term", changes);

      verify(searchClient, never()).updateChildren(anyString(), any(Pair.class), any(Pair.class));
    }
  }

  @Test
  void propagateGlossaryTagsMarksPropagatedTagsAsDerived() throws IOException {
    TagLabel tagLabel =
        new TagLabel()
            .withTagFQN("Glossary.Term")
            .withName("Term")
            .withLabelType(TagLabel.LabelType.MANUAL);
    ChangeDescription changeDescription =
        changeDescription(
            List.of(
                new FieldChange()
                    .withName(Entity.FIELD_TAGS)
                    .withNewValue(JsonUtils.pojoToJson(List.of(tagLabel)))),
            List.of(),
            List.of());

    repository.propagateGlossaryTags(Entity.GLOSSARY_TERM, "Glossary.Term", changeDescription);

    @SuppressWarnings("unchecked")
    ArgumentCaptor<Pair<String, Map<String, Object>>> updateCaptor =
        ArgumentCaptor.forClass(Pair.class);
    verify(searchClient)
        .updateChildren(eq(List.of(GLOBAL_ALIAS)), any(Pair.class), updateCaptor.capture());
    @SuppressWarnings("unchecked")
    List<TagLabel> propagated = (List<TagLabel>) updateCaptor.getValue().getRight().get("tagAdded");
    assertEquals(TagLabel.LabelType.DERIVED, propagated.getFirst().getLabelType());
  }

  @Test
  void propagateGlossaryTagsMarksDeletedTagsAsDerived() throws IOException {
    TagLabel tagLabel =
        new TagLabel()
            .withTagFQN("Glossary.Term")
            .withName("Term")
            .withLabelType(TagLabel.LabelType.MANUAL);
    ChangeDescription changeDescription =
        changeDescription(
            List.of(),
            List.of(),
            List.of(
                new FieldChange()
                    .withName(Entity.FIELD_TAGS)
                    .withOldValue(JsonUtils.pojoToJson(List.of(tagLabel)))));

    repository.propagateGlossaryTags(Entity.GLOSSARY_TERM, "Glossary.Term", changeDescription);

    @SuppressWarnings("unchecked")
    ArgumentCaptor<Pair<String, Map<String, Object>>> updateCaptor =
        ArgumentCaptor.forClass(Pair.class);
    verify(searchClient)
        .updateChildren(eq(List.of(GLOBAL_ALIAS)), any(Pair.class), updateCaptor.capture());
    @SuppressWarnings("unchecked")
    List<TagLabel> deleted = (List<TagLabel>) updateCaptor.getValue().getRight().get("tagDeleted");
    assertEquals(TagLabel.LabelType.DERIVED, deleted.getFirst().getLabelType());
  }

  @Test
  void propagateCertificationTagsUpdatesDataAssetsForCertificationTags() throws IOException {
    Tag tag = mock(Tag.class);
    when(tag.getClassification())
        .thenReturn(new EntityReference().withFullyQualifiedName("Certification"));
    when(tag.getName()).thenReturn("Gold");
    when(tag.getDescription()).thenReturn("Certified");
    when(tag.getFullyQualifiedName()).thenReturn("Certification.Gold");
    when(tag.getStyle()).thenReturn(null);

    repository.propagateCertificationTags(
        Entity.TAG, tag, changeDescription(List.of(), List.of(), List.of()));

    verify(searchClient)
        .updateChildren(eq(List.of(DATA_ASSET_ALIAS)), any(Pair.class), any(Pair.class));
  }

  @Test
  void propagateCertificationTagsUpdatesEntityCertificationDocument() {
    Table table = mock(Table.class);
    UUID entityId = UUID.randomUUID();
    when(table.getId()).thenReturn(entityId);
    when(table.getEntityReference())
        .thenReturn(new EntityReference().withId(entityId).withType(Entity.TABLE));
    when(table.getCertification())
        .thenReturn(
            new AssetCertification()
                .withTagLabel(
                    new TagLabel()
                        .withName("Gold")
                        .withDescription("Certified")
                        .withTagFQN("Certification.Gold")));
    ChangeDescription changeDescription =
        changeDescription(
            List.of(),
            List.of(
                new FieldChange().withName("certification").withOldValue("{}").withNewValue("{}")),
            List.of());

    repository.propagateCertificationTags(Entity.TABLE, table, changeDescription);

    verify(searchClient)
        .updateEntity(
            eq("cluster_table_search_index"),
            eq(entityId.toString()),
            any(Map.class),
            eq(SearchClient.UPDATE_CERTIFICATION_SCRIPT));
  }

  @Test
  void propagateCertificationTagsClearsEntityCertificationDocumentWhenRemoved() {
    Table table = mock(Table.class);
    UUID entityId = UUID.randomUUID();
    when(table.getId()).thenReturn(entityId);
    when(table.getEntityReference())
        .thenReturn(new EntityReference().withId(entityId).withType(Entity.TABLE));
    when(table.getCertification()).thenReturn(null);
    ChangeDescription changeDescription =
        changeDescription(
            List.of(),
            List.of(),
            List.of(new FieldChange().withName("certification").withOldValue("{}")));

    repository.propagateCertificationTags(Entity.TABLE, table, changeDescription);

    @SuppressWarnings("unchecked")
    ArgumentCaptor<Map<String, Object>> paramCaptor = ArgumentCaptor.forClass(Map.class);
    verify(searchClient)
        .updateEntity(
            eq("cluster_table_search_index"),
            eq(entityId.toString()),
            paramCaptor.capture(),
            eq(SearchClient.UPDATE_CERTIFICATION_SCRIPT));
    assertNull(paramCaptor.getValue().get("name"));
    assertNull(paramCaptor.getValue().get("description"));
    assertNull(paramCaptor.getValue().get("tagFQN"));
    assertNull(paramCaptor.getValue().get("style"));
  }

  @Test
  void propagateCertificationTagsDoesNothingForNonCertificationTag() {
    Tag tag = mock(Tag.class);
    when(tag.getClassification())
        .thenReturn(new EntityReference().withFullyQualifiedName("OtherClassification"));

    repository.propagateCertificationTags(
        Entity.TAG, tag, changeDescription(List.of(), List.of(), List.of()));

    verifyNoInteractions(searchClient);
  }

  @Test
  void propagateCertificationTagsUsesOldFqnWhenTagRenamed() throws IOException {
    Tag tag = mock(Tag.class);
    when(tag.getClassification())
        .thenReturn(new EntityReference().withFullyQualifiedName("Certification"));
    when(tag.getName()).thenReturn("Platinum");
    when(tag.getDescription()).thenReturn("Top tier");
    when(tag.getFullyQualifiedName()).thenReturn("Certification.Platinum");
    when(tag.getStyle()).thenReturn(null);

    FieldChange nameChange =
        new FieldChange().withName("name").withOldValue("Gold").withNewValue("Platinum");

    repository.propagateCertificationTags(
        Entity.TAG, tag, changeDescription(List.of(), List.of(nameChange), List.of()));

    @SuppressWarnings("unchecked")
    ArgumentCaptor<Pair<String, String>> keyCaptor = ArgumentCaptor.forClass(Pair.class);
    verify(searchClient)
        .updateChildren(eq(List.of(DATA_ASSET_ALIAS)), keyCaptor.capture(), any(Pair.class));
    assertEquals("Certification.Gold", keyCaptor.getValue().getRight());
  }

  @Test
  void propagateCertificationTagsCascadesToTableChildrenOnAdd() throws IOException {
    Table table = mock(Table.class);
    UUID entityId = UUID.randomUUID();
    when(table.getId()).thenReturn(entityId);
    when(table.getEntityReference())
        .thenReturn(new EntityReference().withId(entityId).withType(Entity.TABLE));
    AssetCertification cert =
        new AssetCertification()
            .withTagLabel(
                new TagLabel()
                    .withName("Gold")
                    .withDescription("Certified")
                    .withTagFQN("Certification.Gold"));
    when(table.getCertification()).thenReturn(cert);

    ChangeDescription changeDescription =
        changeDescription(
            List.of(),
            List.of(
                new FieldChange().withName("certification").withOldValue("{}").withNewValue("{}")),
            List.of());

    repository.propagateCertificationTags(Entity.TABLE, table, changeDescription);

    @SuppressWarnings("unchecked")
    ArgumentCaptor<Pair<String, Map<String, Object>>> updatesCaptor =
        ArgumentCaptor.forClass(Pair.class);
    @SuppressWarnings("unchecked")
    ArgumentCaptor<Pair<String, String>> matchCaptor = ArgumentCaptor.forClass(Pair.class);
    verify(searchClient)
        .updateChildren(
            eq(List.of("cluster_tableColumn")), matchCaptor.capture(), updatesCaptor.capture());
    assertEquals("table.id", matchCaptor.getValue().getLeft());
    assertEquals(entityId.toString(), matchCaptor.getValue().getRight());
    assertEquals(SearchClient.CASCADE_CERTIFICATION_SCRIPT, updatesCaptor.getValue().getLeft());
    assertSame(cert, updatesCaptor.getValue().getRight().get("certification"));
  }

  @Test
  void propagateCertificationTagsCascadesNullToTableChildrenOnRemove() throws IOException {
    Table table = mock(Table.class);
    UUID entityId = UUID.randomUUID();
    when(table.getId()).thenReturn(entityId);
    when(table.getEntityReference())
        .thenReturn(new EntityReference().withId(entityId).withType(Entity.TABLE));
    when(table.getCertification()).thenReturn(null);

    ChangeDescription changeDescription =
        changeDescription(
            List.of(),
            List.of(),
            List.of(new FieldChange().withName("certification").withOldValue("{}")));

    repository.propagateCertificationTags(Entity.TABLE, table, changeDescription);

    @SuppressWarnings("unchecked")
    ArgumentCaptor<Pair<String, Map<String, Object>>> updatesCaptor =
        ArgumentCaptor.forClass(Pair.class);
    verify(searchClient)
        .updateChildren(
            eq(List.of("cluster_tableColumn")), any(Pair.class), updatesCaptor.capture());
    assertEquals(SearchClient.CASCADE_CERTIFICATION_SCRIPT, updatesCaptor.getValue().getLeft());
    assertNull(updatesCaptor.getValue().getRight().get("certification"));
  }

  @Test
  void propagateCertificationTagsDoesNotCascadeForNonTableEntities() throws IOException {
    // Pipelines carry a native certification but DQ dashboard cascade is
    // scoped to Table — children of Pipeline aren't part of the test_case
    // family. Verify we don't blast an updateByQuery against unrelated
    // child indices.
    Pipeline pipeline = mock(Pipeline.class);
    UUID entityId = UUID.randomUUID();
    when(pipeline.getId()).thenReturn(entityId);
    when(pipeline.getEntityReference())
        .thenReturn(new EntityReference().withId(entityId).withType(Entity.PIPELINE));
    when(pipeline.getCertification())
        .thenReturn(
            new AssetCertification().withTagLabel(new TagLabel().withTagFQN("Certification.Gold")));

    ChangeDescription changeDescription =
        changeDescription(
            List.of(),
            List.of(
                new FieldChange().withName("certification").withOldValue("{}").withNewValue("{}")),
            List.of());

    repository.propagateCertificationTags(Entity.PIPELINE, pipeline, changeDescription);

    verify(searchClient, never()).updateChildren(any(List.class), any(Pair.class), any(Pair.class));
  }

  @Test
  void propagateCertificationTagsUsesQuotedOldNameWhenTagHasNoParentFqn() throws IOException {
    Tag tag = mock(Tag.class);
    when(tag.getClassification())
        .thenReturn(new EntityReference().withFullyQualifiedName("Certification"));
    when(tag.getName()).thenReturn("NewName");
    when(tag.getDescription()).thenReturn("Some description");
    when(tag.getFullyQualifiedName()).thenReturn("NewName");
    when(tag.getStyle()).thenReturn(null);

    FieldChange nameChange =
        new FieldChange().withName("name").withOldValue("OldName").withNewValue("NewName");

    repository.propagateCertificationTags(
        Entity.TAG, tag, changeDescription(List.of(), List.of(nameChange), List.of()));

    @SuppressWarnings("unchecked")
    ArgumentCaptor<Pair<String, String>> keyCaptor = ArgumentCaptor.forClass(Pair.class);
    verify(searchClient)
        .updateChildren(eq(List.of(DATA_ASSET_ALIAS)), keyCaptor.capture(), any(Pair.class));
    assertEquals("OldName", keyCaptor.getValue().getRight());
  }

  @Test
  void deleteAndSoftDeleteOperationsSkipUnsupportedTypesButHandleMappedEntities()
      throws IOException {
    EntityInterface<?> entity = mockEntity(Entity.TABLE, UUID.randomUUID(), "orders");
    SearchRepository spyRepository = spy(repository);
    doNothing().when(spyRepository).deleteOrUpdateChildren(any(), any());
    doNothing().when(spyRepository).softDeleteOrRestoredChildren(any(), any(), anyBoolean());

    spyRepository.deleteEntityIndex(entity);
    spyRepository.softDeleteOrRestoreEntityIndex(entity, true);

    verify(searchClient).deleteEntity("cluster_table_search_index", entity.getId().toString());
    verify(searchClient)
        .softDeleteOrRestoreEntity(
            "cluster_table_search_index",
            entity.getId().toString(),
            new org.openmetadata.service.search.scripts.SoftDeleteScript(true).painless());
    final UUID entityId = entity.getId();
    final String entityFqn = entity.getFullyQualifiedName();
    QueryRepository queryRepository = (QueryRepository) Entity.getEntityRepository(Entity.QUERY);
    verify(queryRepository)
        .forEachQueryBatchForDomainSource(eq(Entity.TABLE), eq(entityId), eq(entityFqn), any());

    EntityInterface<?> unsupported = mockEntity("unsupported", UUID.randomUUID(), "skip-me");
    spyRepository.deleteEntityIndex(unsupported);
    verify(searchClient, never())
        .deleteEntity("cluster_unsupported_search_index", unsupported.getId().toString());
  }

  @Test
  void deleteEntityIndexRemovesTagReferencesFromChildren() throws IOException {
    EntityInterface<?> tag = mockEntity(Entity.TAG, UUID.randomUUID(), "revenue");
    when(tag.getFullyQualifiedName()).thenReturn("Glossary.Revenue");

    repository.deleteEntityIndex(tag);

    verify(searchClient)
        .updateChildren(
            List.of(GLOBAL_ALIAS),
            new org.apache.commons.lang3.tuple.ImmutablePair<>("tags.tagFQN", "Glossary.Revenue"),
            new org.apache.commons.lang3.tuple.ImmutablePair<>(
                SearchClient.REMOVE_TAGS_CHILDREN_SCRIPT, Map.of("fqn", "Glossary.Revenue")));
  }

  @Test
  void deleteEntityIndexDeletesServiceChildrenByServiceId() throws Exception {
    EntityInterface<?> service =
        mockEntity(Entity.DATABASE_SERVICE, UUID.randomUUID(), "warehouse");

    repository.deleteEntityIndex(service);

    verify(searchClient)
        .deleteEntityByFields(
            List.of("cluster_database"),
            List.of(
                new org.apache.commons.lang3.tuple.ImmutablePair<>(
                    "service.id", service.getId().toString())));
  }

  @Test
  void deleteEntityIndexDeletesGenericChildrenByEntityTypeId() throws Exception {
    EntityInterface<?> table = mockEntity(Entity.TABLE, UUID.randomUUID(), "orders");

    repository.deleteEntityIndex(table);

    verify(searchClient)
        .deleteEntityByFields(
            List.of("cluster_tableColumn"),
            List.of(
                new org.apache.commons.lang3.tuple.ImmutablePair<>(
                    "table.id", table.getId().toString())));
  }

  /**
   * Regression for the bulk-delete search gap: column docs live in a flat secondary index, and a
   * recursive service/database/schema hard delete skips the per-table search dispatch
   * ({@code descendantsCoveredByAncestorCascade}) while the ancestor's child cascade targets only
   * the service childAliases (no {@code tableColumn}). Without an explicit prune the descendant
   * column docs orphan in search. Each database-subtree ancestor must delete the column index by
   * the parent id field its column docs carry.
   */
  @Test
  void deleteEntityIndexRemovesDescendantColumnsForDatabaseSubtreeAncestors() throws Exception {
    SearchRepository repo =
        newRepository(
            Map.of(
                Entity.DATABASE_SERVICE, DATABASE_SERVICE_MAPPING,
                Entity.DATABASE, DATABASE_MAPPING,
                Entity.DATABASE_SCHEMA, DATABASE_SCHEMA_MAPPING,
                Entity.TABLE_COLUMN, COLUMN_MAPPING),
            "cluster");
    EntityInterface<?> service = mockEntity(Entity.DATABASE_SERVICE, UUID.randomUUID(), "svc");
    EntityInterface<?> database = mockEntity(Entity.DATABASE, UUID.randomUUID(), "db");
    EntityInterface<?> schema = mockEntity(Entity.DATABASE_SCHEMA, UUID.randomUUID(), "schema");

    repo.deleteEntityIndex(service);
    repo.deleteEntityIndex(database);
    repo.deleteEntityIndex(schema);

    verify(searchClient)
        .deleteEntityByFields(
            List.of("cluster_column_search_index"),
            List.of(
                new org.apache.commons.lang3.tuple.ImmutablePair<>(
                    "service.id", service.getId().toString())));
    verify(searchClient)
        .deleteEntityByFields(
            List.of("cluster_column_search_index"),
            List.of(
                new org.apache.commons.lang3.tuple.ImmutablePair<>(
                    "database.id", database.getId().toString())));
    verify(searchClient)
        .deleteEntityByFields(
            List.of("cluster_column_search_index"),
            List.of(
                new org.apache.commons.lang3.tuple.ImmutablePair<>(
                    "databaseSchema.id", schema.getId().toString())));
  }

  @Test
  void tableWritesIndexColumnsOnlyWhileColumnIndexingIsOn() throws IOException {
    SearchRepository repo =
        newRepository(
            Map.of(Entity.TABLE, TABLE_MAPPING, Entity.TABLE_COLUMN, COLUMN_MAPPING), "cluster");
    Table table = tableWithOneColumn();
    String tableId = table.getId().toString();
    when(searchIndexFactory.buildIndex(Entity.TABLE, table))
        .thenReturn(new MapBackedSearchIndex(table, Map.of("name", "orders")));

    try (MockedStatic<SettingsCache> settingsCache = columnIndexing(false)) {
      repo.createEntityIndex(table);
      repo.deleteEntityIndex(table);
    }

    verify(searchClient).createEntity(eq("cluster_table_search_index"), eq(tableId), anyString());
    verify(searchClient, never()).createEntities(eq("cluster_column_search_index"), anyList());
    verify(searchClient, never())
        .deleteEntityByFields(eq(List.of("cluster_column_search_index")), anyList());

    try (MockedStatic<SettingsCache> settingsCache = columnIndexing(true)) {
      repo.createEntityIndex(table);
    }

    verify(searchClient).createEntities(eq("cluster_column_search_index"), anyList());
  }

  @Test
  void tableChildUpdatesSkipTheColumnAliasWhileColumnIndexingIsOff() throws Exception {
    IndexMapping tableWithChildren =
        IndexMapping.builder()
            .indexName("table_search_index")
            .alias("table")
            .childAliases(List.of(Entity.TEST_CASE, Entity.TABLE_COLUMN))
            .indexMappingFile("/elasticsearch/%s/table_index_mapping.json")
            .build();
    SearchRepository repo =
        newRepository(
            Map.of(Entity.TABLE, tableWithChildren, Entity.TABLE_COLUMN, COLUMN_MAPPING),
            "cluster");
    EntityInterface<?> table = mockEntity(Entity.TABLE, UUID.randomUUID(), "orders");

    try (MockedStatic<SettingsCache> settingsCache = columnIndexing(false)) {
      repo.deleteEntityIndex(table);
    }

    verify(searchClient)
        .deleteEntityByFields(
            List.of("cluster_testCase"),
            List.of(
                new org.apache.commons.lang3.tuple.ImmutablePair<>(
                    "table.id", table.getId().toString())));
  }

  @Test
  void onlyTheColumnIndexIsDisabledAndOnlyWhileColumnIndexingIsOff() {
    try (MockedStatic<SettingsCache> settingsCache = columnIndexing(false)) {
      assertTrue(repository.isIndexDisabled(Entity.TABLE_COLUMN));
      assertFalse(repository.isIndexDisabled(Entity.TABLE));
    }
    try (MockedStatic<SettingsCache> settingsCache = columnIndexing(true)) {
      assertFalse(repository.isIndexDisabled(Entity.TABLE_COLUMN));
    }
  }

  @Test
  void indexListsLeaveOutTheColumnIndexWhileColumnIndexingIsOff() {
    SearchRepository repo =
        newRepository(
            Map.of(Entity.TABLE, TABLE_MAPPING, Entity.TABLE_COLUMN, COLUMN_MAPPING), "cluster");

    try (MockedStatic<SettingsCache> settingsCache = columnIndexing(false)) {
      assertEquals(List.of("table"), repo.getEntityTypesForIndex("table,tableColumn"));
      assertEquals(Set.of("table"), repo.getIndexedEntityTypes());
    }
    try (MockedStatic<SettingsCache> settingsCache = columnIndexing(true)) {
      assertEquals(
          List.of("table", "tableColumn"), repo.getEntityTypesForIndex("table,tableColumn"));
      assertEquals(Set.of("table", "tableColumn"), repo.getIndexedEntityTypes());
    }
  }

  @Test
  void columnOnlySearchesGetNoHitsWhileColumnIndexingIsOff() throws IOException {
    SearchRepository repo =
        newRepository(
            Map.of(Entity.TABLE, TABLE_MAPPING, Entity.TABLE_COLUMN, COLUMN_MAPPING), "cluster");
    AggregationRequest aggregation = new AggregationRequest().withIndex("column_search_index");

    SubjectContext reader = reader();
    Response search;
    Response aggregate;
    try (MockedStatic<SettingsCache> settingsCache = columnIndexing(false)) {
      search = repo.search(new SearchRequest().withIndex(Entity.TABLE_COLUMN), reader);
      aggregate = repo.aggregate(aggregation, reader);
      repo.search(new SearchRequest().withIndex(Entity.TABLE), reader);
    }

    for (Response response : List.of(search, aggregate)) {
      JsonNode body = JsonUtils.readTree((String) response.getEntity());
      assertEquals(0, body.at("/hits/total/value").asInt());
      assertTrue(body.at("/hits/hits").isEmpty());
      assertTrue(body.get("aggregations").isObject());
    }
    assertEquals(
        List.of(new SearchRequest().withIndex(Entity.TABLE)),
        engine.operations(ReadOperation.Search.class).stream()
            .map(ReadOperation.Search::request)
            .toList());
    assertTrue(engine.operations(ReadOperation.Aggregate.class).isEmpty());
  }

  @Test
  void deleteIndexDeletesTheRebuiltIndexBehindAnAliasedCanonicalName() {
    // Elasticsearch reports an alias name as existing, but refuses to delete an index through it.
    when(searchClient.indexExists("cluster_column_search_index")).thenReturn(true);
    when(searchClient.getIndicesByAlias("cluster_column_search_index"))
        .thenReturn(Set.of("cluster_column_search_index_rebuild_1"));

    repository.deleteIndex(COLUMN_MAPPING);

    verify(searchClient).deleteIndex("cluster_column_search_index_rebuild_1");
    verify(searchClient, never()).deleteIndex(COLUMN_MAPPING);
  }

  @Test
  void reconcileDeletesTheColumnIndexWhileColumnIndexingIsOff() {
    SearchRepository repo = newRepository(Map.of(Entity.TABLE_COLUMN, COLUMN_MAPPING), "cluster");
    when(searchClient.indexExists("cluster_column_search_index")).thenReturn(true);

    try (MockedStatic<SettingsCache> settingsCache = columnIndexing(false)) {
      repo.reconcileColumnIndex();
    }

    verify(searchClient).deleteIndex(COLUMN_MAPPING);
    verify(searchClient, never()).createIndex(any(IndexMapping.class), any());
  }

  @Test
  void reconcileCreatesAMissingColumnIndexWithItsAliasesWhileColumnIndexingIsOn() {
    SearchRepository repo = newRepository(Map.of(Entity.TABLE_COLUMN, COLUMN_MAPPING), "cluster");
    when(searchClient.indexExists("cluster_column_search_index")).thenReturn(false);

    try (MockedStatic<SettingsCache> settingsCache = columnIndexing(true)) {
      repo.reconcileColumnIndex();
    }

    verify(searchClient).createIndex(eq(COLUMN_MAPPING), any(String.class));
    verify(searchClient).createAliases(COLUMN_MAPPING);
    verify(searchClient, never()).deleteIndex(COLUMN_MAPPING);
  }

  @Test
  void reconcileLeavesAnExistingColumnIndexAloneWhileColumnIndexingIsOn() {
    SearchRepository repo = newRepository(Map.of(Entity.TABLE_COLUMN, COLUMN_MAPPING), "cluster");
    when(searchClient.indexExists("cluster_column_search_index")).thenReturn(true);

    try (MockedStatic<SettingsCache> settingsCache = columnIndexing(true)) {
      repo.reconcileColumnIndex();
    }

    verify(searchClient, never()).createIndex(any(IndexMapping.class), any());
    verify(searchClient, never()).deleteIndex(COLUMN_MAPPING);
  }

  @Test
  void startupCreatesTheColumnIndexOnlyWhileColumnIndexingIsOn() {
    SearchRepository repo =
        newRepository(
            Map.of(Entity.TABLE, TABLE_MAPPING, Entity.TABLE_COLUMN, COLUMN_MAPPING), "cluster");

    try (MockedStatic<SettingsCache> settingsCache = columnIndexing(false)) {
      repo.createMissingIndexes();
    }

    verify(searchClient).createIndex(eq(TABLE_MAPPING), any(String.class));
    verify(searchClient, never()).createIndex(eq(COLUMN_MAPPING), any(String.class));

    try (MockedStatic<SettingsCache> settingsCache = columnIndexing(true)) {
      repo.createMissingIndexes();
    }

    verify(searchClient).createIndex(eq(COLUMN_MAPPING), any(String.class));
  }

  private static MockedStatic<SettingsCache> columnIndexing(boolean enabled) {
    MockedStatic<SettingsCache> settingsCache = mockStatic(SettingsCache.class);
    settingsCache.when(() -> SettingsCache.isColumnIndexingEnabled()).thenReturn(enabled);
    return settingsCache;
  }

  private static Table tableWithOneColumn() {
    UUID tableId = UUID.randomUUID();
    Table table = mock(Table.class);
    when(table.getId()).thenReturn(tableId);
    when(table.getName()).thenReturn("orders");
    when(table.getFullyQualifiedName()).thenReturn("svc.db.schema.orders");
    when(table.getEntityReference())
        .thenReturn(
            new EntityReference().withId(tableId).withType(Entity.TABLE).withName("orders"));
    when(table.getColumns())
        .thenReturn(
            List.of(
                new Column()
                    .withName("id")
                    .withFullyQualifiedName("svc.db.schema.orders.id")
                    .withDataType(ColumnDataType.INT)));
    return table;
  }

  @Test
  void inheritedFieldChangesMarkAddedOwnersDomainsFollowersAndNestedDisplayName() throws Exception {
    EntityInterface<?> serviceEntity =
        mockEntity(Entity.DATABASE_SERVICE, UUID.randomUUID(), "svc");
    when(serviceEntity.getOwners())
        .thenReturn(List.of(new EntityReference().withId(UUID.randomUUID()).withType(Entity.USER)));
    when(serviceEntity.getDomains())
        .thenReturn(
            List.of(new EntityReference().withId(UUID.randomUUID()).withType(Entity.DOMAIN)));
    when(serviceEntity.getFollowers())
        .thenReturn(List.of(new EntityReference().withId(UUID.randomUUID()).withType(Entity.USER)));

    ChangeDescription changeDescription =
        changeDescription(
            List.of(
                new FieldChange().withName(Entity.FIELD_OWNERS).withNewValue("[]"),
                new FieldChange().withName(Entity.FIELD_DOMAINS).withNewValue("[]"),
                new FieldChange().withName(Entity.FIELD_FOLLOWERS).withNewValue("[]"),
                new FieldChange()
                    .withName(Entity.FIELD_DISPLAY_NAME)
                    .withNewValue("Renamed Service"),
                new FieldChange().withName(Entity.FIELD_DISABLED).withNewValue(true)),
            List.of(),
            List.of());

    Pair<String, Map<String, Object>> updates =
        invokeGetInheritedFieldChanges(changeDescription, serviceEntity);

    assertTrue(updates.getLeft().contains("updatedOwners"));
    assertTrue(updates.getLeft().contains("updatedDomains"));
    assertTrue(updates.getLeft().contains("updatedFollowers"));
    assertTrue(updates.getLeft().contains("ctx._source.service.displayName = params.displayName"));
    assertTrue(updates.getLeft().contains("ctx._source.put('disabled', params.disabled);"));
    assertEquals(true, updates.getRight().get(Entity.FIELD_DISABLED));
    assertEquals("Renamed Service", updates.getRight().get(Entity.FIELD_DISPLAY_NAME));
    assertTrue(
        ((List<EntityReference>) updates.getRight().get("updatedOwners"))
            .stream().allMatch(EntityReference::getInherited));
    assertTrue(
        ((List<EntityReference>) updates.getRight().get("updatedDomains"))
            .stream().allMatch(EntityReference::getInherited));
    assertTrue(
        ((List<EntityReference>) updates.getRight().get("updatedFollowers"))
            .stream().allMatch(EntityReference::getInherited));
  }

  @Test
  void inheritedFieldChangesHandleUpdatedTestSuitesAndDeletedInheritedReferences()
      throws Exception {
    EntityInterface<?> tableEntity = mockEntity(Entity.TABLE, UUID.randomUUID(), "orders");
    when(tableEntity.getOwners())
        .thenReturn(List.of(new EntityReference().withId(UUID.randomUUID()).withType(Entity.USER)));
    when(tableEntity.getDomains())
        .thenReturn(
            List.of(new EntityReference().withId(UUID.randomUUID()).withType(Entity.DOMAIN)));
    when(tableEntity.getFollowers())
        .thenReturn(List.of(new EntityReference().withId(UUID.randomUUID()).withType(Entity.USER)));

    ChangeDescription changeDescription =
        changeDescription(
            List.of(),
            List.of(
                new FieldChange()
                    .withName(Entity.FIELD_TEST_SUITES)
                    .withNewValue(List.of("suite1")),
                new FieldChange().withName(Entity.FIELD_DISPLAY_NAME).withNewValue("Orders Table"),
                new FieldChange().withName(Entity.FIELD_DISABLED).withNewValue(false)),
            List.of(
                new FieldChange().withName(Entity.FIELD_OWNERS).withOldValue("[]"),
                new FieldChange().withName(Entity.FIELD_DOMAINS).withOldValue("[]"),
                new FieldChange().withName(Entity.FIELD_FOLLOWERS).withOldValue("[]"),
                new FieldChange().withName(Entity.FIELD_DISABLED).withOldValue(true)));

    Pair<String, Map<String, Object>> updates =
        invokeGetInheritedFieldChanges(changeDescription, tableEntity);

    assertTrue(updates.getLeft().contains("removedOwners"));
    assertTrue(updates.getLeft().contains("removedDomains"));
    assertTrue(updates.getLeft().contains("removedFollowers"));
    assertTrue(updates.getLeft().contains("ctx._source.testSuites = params.testSuites"));
    assertTrue(updates.getLeft().contains("ctx._source.table.displayName = params.displayName"));
    assertTrue(updates.getLeft().contains("ctx._source.remove('disabled')"));
    assertEquals(List.of("suite1"), updates.getRight().get(Entity.FIELD_TEST_SUITES));
    assertEquals("Orders Table", updates.getRight().get(Entity.FIELD_DISPLAY_NAME));
  }

  @Test
  void inheritedReferenceUpdatesCarryOnlyOnePageOfDescendants() throws Exception {
    final EntityRepository<?> tables = Entity.getEntityRepository(Entity.TABLE);
    final EntityDAO<?> dao = tables.getDao();
    final String databaseFqn = "svc.db";
    final int pageSize = 128;
    final List<Table> descendants =
        IntStream.range(0, pageSize * 2 + 1)
            .mapToObj(
                index ->
                    new Table()
                        .withId(UUID.randomUUID())
                        .withFullyQualifiedName(databaseFqn + ".schema.table" + index))
            .toList();
    final List<EntityDAO.EntityIdFqnPair> rows =
        IntStream.range(0, descendants.size())
            .mapToObj(
                index ->
                    new EntityDAO.EntityIdFqnPair(
                        descendants.get(index).getId(),
                        descendants.get(index).getFullyQualifiedName(),
                        "stored.%04d".formatted(index)))
            .toList();
    when(dao.listDescendantsAfter(eq(databaseFqn), nullable(String.class), eq(pageSize), eq(true)))
        .thenReturn(
            rows.subList(0, pageSize),
            rows.subList(pageSize, 2 * pageSize),
            rows.subList(2 * pageSize, rows.size()));
    doAnswer(
            invocation -> {
              final List<UUID> ids = invocation.getArgument(1);
              return descendants.stream().filter(table -> ids.contains(table.getId())).toList();
            })
        .when(tables)
        .get(isNull(), anyList(), isNull(), eq(Include.ALL));

    new InheritedReferenceListPropagation(repository, Entity::getEntityRepository)
        .reconcile(
            Entity.DATABASE,
            databaseFqn,
            Set.of(Entity.FIELD_OWNERS, Entity.FIELD_DOMAINS),
            Set.of());

    final ArgumentCaptor<List<String>> ids = ArgumentCaptor.forClass(List.class);
    final ArgumentCaptor<Pair<String, Map<String, Object>>> requests =
        ArgumentCaptor.forClass(Pair.class);
    verify(searchClient, times(3))
        .updateChildren(
            eq(List.of("cluster_table_search_index")),
            eq(ID_FIELD),
            ids.capture(),
            requests.capture());
    assertEquals(
        List.of(pageSize, pageSize, 1), ids.getAllValues().stream().map(List::size).toList());
    verify(dao).listDescendantsAfter(databaseFqn, null, pageSize, true);
    verify(dao).listDescendantsAfter(databaseFqn, rows.get(pageSize - 1).nameHash, pageSize, true);
    verify(dao)
        .listDescendantsAfter(databaseFqn, rows.get(2 * pageSize - 1).nameHash, pageSize, true);
    for (int page = 0; page < requests.getAllValues().size(); page++) {
      final Map<?, ?> children =
          (Map<?, ?>) requests.getAllValues().get(page).getRight().get("children");
      assertEquals(Set.copyOf(ids.getAllValues().get(page)), children.keySet());
    }
  }

  @Test
  void aParentOwnerChangeReturnsBeforeItsDescendantsAreReconciled() throws Exception {
    final UUID databaseId = UUID.randomUUID();
    final EntityInterface<?> database = mockEntity(Entity.DATABASE, databaseId, "db");
    final Table table = new Table().withId(UUID.randomUUID()).withFullyQualifiedName("svc.db.s.t");
    final EntityRepository<?> tables = Entity.getEntityRepository(Entity.TABLE);
    final CountDownLatch release = new CountDownLatch(1);
    final AtomicReference<Thread> reconciledOn = new AtomicReference<>();
    final String databaseFqn = database.getFullyQualifiedName();
    final EntityDAO.EntityIdFqnPair row =
        new EntityDAO.EntityIdFqnPair(table.getId(), table.getFullyQualifiedName(), "hash.t");
    // The update looks for one descendant before it queues; the pages run on the queue's thread.
    when(tables.getDao().listDescendantsAfter(databaseFqn, null, 1, true)).thenReturn(List.of(row));
    when(tables
            .getDao()
            .listDescendantsAfter(
                eq(databaseFqn),
                nullable(String.class),
                eq(InheritedReferenceListPropagation.PAGE_SIZE),
                eq(true)))
        .thenAnswer(
            invocation -> {
              reconciledOn.set(Thread.currentThread());
              assertTrue(release.await(10, TimeUnit.SECONDS));
              return List.of(
                  new EntityDAO.EntityIdFqnPair(
                      table.getId(), table.getFullyQualifiedName(), "hash.t"));
            })
        .thenReturn(List.of());
    doReturn(List.of(table)).when(tables).get(isNull(), anyList(), isNull(), eq(Include.ALL));
    final ChangeDescription ownerAdded =
        changeDescription(
            List.of(new FieldChange().withName(Entity.FIELD_OWNERS).withNewValue("[]")),
            List.of(),
            List.of());

    repository.propagateInheritedFieldsToChildren(
        Entity.DATABASE, databaseId.toString(), ownerAdded, DATABASE_MAPPING, database);

    verify(searchClient, never()).updateChildren(anyList(), eq(ID_FIELD), anyList(), any());
    release.countDown();
    verify(searchClient, timeout(10_000))
        .updateChildren(
            eq(List.of("cluster_table_search_index")),
            eq(ID_FIELD),
            eq(List.of(table.getId().toString())),
            any());
    assertNotSame(Thread.currentThread(), reconciledOn.get());
  }

  @Test
  void aFailedReconcilePageOfABulkUpdateGoesToTheRetryQueue() throws Exception {
    when(searchClient.getSearchType())
        .thenReturn(ElasticSearchConfiguration.SearchType.ELASTICSEARCH);
    runReconcilesInline();
    final EntityInterface<?> service =
        mockEntity(Entity.DATABASE_SERVICE, UUID.randomUUID(), "service");
    final ChangeDescription domainAdded =
        changeDescription(
            List.of(new FieldChange().withName(Entity.FIELD_DOMAINS).withNewValue("[]")),
            List.of(),
            List.of());
    when(service.getChangeDescription()).thenReturn(domainAdded);
    final Table table = new Table().withId(UUID.randomUUID()).withFullyQualifiedName("svc.db.s.t");
    final EntityRepository<?> tables = Entity.getEntityRepository(Entity.TABLE);
    when(tables
            .getDao()
            .listDescendantsAfter(
                eq(service.getFullyQualifiedName()), nullable(String.class), anyInt(), eq(true)))
        .thenReturn(
            List.of(
                new EntityDAO.EntityIdFqnPair(
                    table.getId(), table.getFullyQualifiedName(), "hash.t")));
    doReturn(List.of(table)).when(tables).get(isNull(), anyList(), isNull(), eq(Include.ALL));
    doThrow(new IOException("version conflicts left after retries"))
        .when(searchClient)
        .updateChildren(anyList(), eq(ID_FIELD), anyList(), any());

    try (MockedStatic<SearchIndexRetryQueue> retryQueue = mockStatic(SearchIndexRetryQueue.class);
        MockedConstruction<ElasticSearchBulkSink> ignored =
            mockConstruction(
                ElasticSearchBulkSink.class,
                (bulkSink, context) -> {
                  when(bulkSink.flushAndAwait(60)).thenReturn(true);
                  when(bulkSink.getStats()).thenReturn(new StepStats().withFailedRecords(0));
                })) {
      repository.updateEntitiesIndex(List.of(service));

      retryQueue.verify(
          () ->
              SearchIndexRetryQueue.enqueueWithPropagation(
                  argThat(
                      (EntityReference parent) ->
                          service.getId().equals(parent.getId())
                              && Entity.DATABASE_SERVICE.equals(parent.getType())),
                  eq(domainAdded),
                  eq(InheritedReferenceReconciler.REQUEUE_REASON)));
    }
  }

  @Test
  void aGlossaryTermOwnerChangeRefreshesTheChunksOfItsNestedTerms() throws Exception {
    runReconcilesInline();
    final List<UUID> refreshed = new ArrayList<>();
    setPrivateField(
        repository,
        "childChunkAccess",
        InlineChildChunkAccessRefresh.recording(
            (type, ids) -> ids.stream().map(id -> new GlossaryTerm().withId(id)).toList(),
            entities -> entities.forEach(entity -> refreshed.add(entity.getId()))));
    final UUID parentId = UUID.randomUUID();
    final EntityInterface<?> parent = mockEntity(Entity.GLOSSARY_TERM, parentId, "parent");
    final GlossaryTerm nested =
        new GlossaryTerm()
            .withId(UUID.randomUUID())
            .withFullyQualifiedName(parent.getFullyQualifiedName() + ".child");
    final EntityRepository<?> terms = Entity.getEntityRepository(Entity.GLOSSARY_TERM);
    when(terms
            .getDao()
            .listDescendantsAfter(
                eq(parent.getFullyQualifiedName()), nullable(String.class), anyInt(), eq(true)))
        .thenReturn(
            List.of(
                new EntityDAO.EntityIdFqnPair(
                    nested.getId(), nested.getFullyQualifiedName(), "hash.child")));
    doReturn(List.of(nested)).when(terms).get(isNull(), anyList(), isNull(), eq(Include.ALL));
    final ChangeDescription ownerAdded =
        changeDescription(
            List.of(new FieldChange().withName(Entity.FIELD_OWNERS).withNewValue("[]")),
            List.of(),
            List.of());

    repository.propagateInheritedFieldsToChildren(
        Entity.GLOSSARY_TERM, parentId.toString(), ownerAdded, DATABASE_SCHEMA_MAPPING, parent);

    assertEquals(List.of(nested.getId()), refreshed);
  }

  @Test
  void aCollectionDomainChangeDuringAServiceReconcileIsNotUndoneByThePageItHolds()
      throws Exception {
    final SearchRepository repo =
        newRepository(
            Map.of(
                Entity.API_SERVICE, API_SERVICE_MAPPING,
                Entity.API_COLLECTION, API_COLLECTION_MAPPING,
                Entity.API_ENDPOINT, API_ENDPOINT_MAPPING),
            "cluster");
    final ThreadPoolExecutor queue =
        new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(10));
    setPrivateField(
        repo,
        "inheritedReferences",
        new InheritedReferenceReconciler(repo::reconcileInheritedReferences, queue, Duration.ZERO));
    final EntityInterface<?> service = mockEntity(Entity.API_SERVICE, UUID.randomUUID(), "service");
    final EntityInterface<?> collection =
        mockEntity(Entity.API_COLLECTION, UUID.randomUUID(), "orders");
    final EntityReference serviceDomain =
        new EntityReference().withId(UUID.randomUUID()).withType(Entity.DOMAIN).withName("api");
    final EntityReference collectionDomain =
        new EntityReference().withId(UUID.randomUUID()).withType(Entity.DOMAIN).withName("orders");
    when(collection.getDomains()).thenReturn(List.of(collectionDomain));
    final APIEndpoint endpoint =
        new APIEndpoint()
            .withId(UUID.randomUUID())
            .withFullyQualifiedName(collection.getFullyQualifiedName() + ".get");
    final EntityRepository<?> endpoints = Entity.getEntityRepository(Entity.API_ENDPOINT);
    final EntityDAO.EntityIdFqnPair row =
        new EntityDAO.EntityIdFqnPair(endpoint.getId(), endpoint.getFullyQualifiedName(), "h.get");
    when(endpoints
            .getDao()
            .listDescendantsAfter(anyString(), nullable(String.class), anyInt(), eq(true)))
        .thenReturn(List.of(row));
    final CountDownLatch pageRead = new CountDownLatch(1);
    final CountDownLatch collectionChanged = new CountDownLatch(1);
    final AtomicInteger reads = new AtomicInteger();
    // The service's page reads the domain the endpoint inherits from the service, then waits for
    // the collection's change; the page of the next read sees the collection's domain.
    doAnswer(
            invocation -> {
              if (reads.getAndIncrement() == 0) {
                final APIEndpoint stale =
                    JsonUtils.deepCopy(endpoint, APIEndpoint.class)
                        .withDomains(List.of(serviceDomain.withInherited(true)));
                pageRead.countDown();
                assertTrue(collectionChanged.await(10, TimeUnit.SECONDS));
                return List.of(stale);
              }
              return List.of(
                  JsonUtils.deepCopy(endpoint, APIEndpoint.class)
                      .withDomains(List.of(collectionDomain.withInherited(true))));
            })
        .when(endpoints)
        .get(isNull(), anyList(), isNull(), eq(Include.ALL));
    final ChangeDescription domainAdded =
        changeDescription(
            List.of(new FieldChange().withName(Entity.FIELD_DOMAINS).withNewValue("[]")),
            List.of(),
            List.of());

    // The worker is released and stopped even when a step fails, so it cannot outlive the test.
    try {
      repo.propagateInheritedFieldsToChildren(
          Entity.API_SERVICE,
          service.getId().toString(),
          domainAdded,
          API_SERVICE_MAPPING,
          service);
      assertTrue(pageRead.await(10, TimeUnit.SECONDS));
      repo.propagateInheritedFieldsToChildren(
          Entity.API_COLLECTION,
          collection.getId().toString(),
          domainAdded,
          API_COLLECTION_MAPPING,
          collection);
    } finally {
      collectionChanged.countDown();
      queue.shutdown();
    }
    assertTrue(queue.awaitTermination(10, TimeUnit.SECONDS));

    assertEquals(
        List.of(collectionDomain.getId().toString()),
        searchDomainsOf(endpoint.getId()),
        "the endpoint's search document after every write");
  }

  /**
   * A data product move changes a table's domain relationships and its search documents without
   * moving the table's {@code updatedAt}. A database reconcile page that read the table before the
   * move passes the page's {@code updatedAt} guard when it writes, so the reconcile that the move
   * queues must write the table and its column documents again from a read after the page.
   */
  @Test
  void aDataProductMoveDuringADatabaseReconcileIsNotUndoneByThePageItHolds() throws Exception {
    final SearchRepository repo =
        newRepository(
            Map.of(
                Entity.DATABASE, DATABASE_MAPPING,
                Entity.TABLE, TABLE_MAPPING,
                Entity.TABLE_COLUMN, COLUMN_MAPPING),
            "cluster");
    final ThreadPoolExecutor queue =
        new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(10));
    setPrivateField(
        repo,
        "inheritedReferences",
        new InheritedReferenceReconciler(repo::reconcileInheritedReferences, queue, Duration.ZERO));
    final EntityInterface<?> database = mockEntity(Entity.DATABASE, UUID.randomUUID(), "db");
    final EntityReference databaseDomain = domain("finance");
    final EntityReference sales = domain("sales");
    final Table table =
        new Table()
            .withId(UUID.randomUUID())
            .withName("orders")
            .withFullyQualifiedName(database.getFullyQualifiedName() + ".orders")
            .withUpdatedAt(TABLE_READ_BY_THE_PAGE);
    final EntityRepository<?> tables = Entity.getEntityRepository(Entity.TABLE);
    when(tables
            .getDao()
            .listDescendantsAfter(
                eq(database.getFullyQualifiedName()), nullable(String.class), anyInt(), eq(true)))
        .thenReturn(
            List.of(
                new EntityDAO.EntityIdFqnPair(
                    table.getId(), table.getFullyQualifiedName(), "h.orders")));
    when(tables.getDao().findReferencesByIds(anyList(), eq(Include.ALL)))
        .thenReturn(List.of(table.getEntityReference()));
    final CountDownLatch pageRead = new CountDownLatch(1);
    final CountDownLatch moved = new CountDownLatch(1);
    final AtomicInteger reads = new AtomicInteger();
    // The database's page reads the table with the domain it inherits from the database, then
    // waits for the move; every later read sees the table in the domain it was moved to.
    doAnswer(
            invocation -> {
              if (reads.getAndIncrement() == 0) {
                final Table stale =
                    JsonUtils.deepCopy(table, Table.class)
                        .withDomains(List.of(databaseDomain.withInherited(true)));
                pageRead.countDown();
                assertTrue(moved.await(10, TimeUnit.SECONDS));
                return List.of(stale);
              }
              return List.of(JsonUtils.deepCopy(table, Table.class).withDomains(List.of(sales)));
            })
        .when(tables)
        .get(isNull(), anyList(), isNull(), eq(Include.ALL));
    final ChangeDescription domainAdded =
        changeDescription(
            List.of(new FieldChange().withName(Entity.FIELD_DOMAINS).withNewValue("[]")),
            List.of(),
            List.of());

    // The worker is released and stopped even when a step fails, so it cannot outlive the test.
    try {
      repo.propagateInheritedFieldsToChildren(
          Entity.DATABASE, database.getId().toString(), domainAdded, DATABASE_MAPPING, database);
      assertTrue(pageRead.await(10, TimeUnit.SECONDS));
      repo.updateAssetDomainsByIds(
          List.of(table.getId()), List.of(databaseDomain.getName()), List.of(sales));
      repo.propagateInheritedDomainsToChildren(
          List.of(table.getEntityReference().withType(Entity.TABLE)), List.of(sales));
    } finally {
      moved.countDown();
      queue.shutdown();
    }
    assertTrue(queue.awaitTermination(10, TimeUnit.SECONDS));

    final String movedTo = sales.getId().toString();
    assertEquals(
        List.of(movedTo), tableDomains(table.getId()), "the table's search document at the end");
    assertEquals(List.of(movedTo), columnDomains(table.getId()), "its column documents at the end");
  }

  private static EntityReference domain(final String name) {
    return new EntityReference().withId(UUID.randomUUID()).withType(Entity.DOMAIN).withName(name);
  }

  // The domain ids of a table's own document after every write made to it, in order: the move's
  // update of its assets sets them, and a reconcile page writes the ones it read.
  @SuppressWarnings("unchecked")
  private List<String> tableDomains(final UUID tableId) {
    List<String> domains = List.of();
    for (final var invocation : Mockito.mockingDetails(searchClient).getInvocations()) {
      final String method = invocation.getMethod().getName();
      final Object[] args = invocation.getArguments();
      if ("updateAssetDomainsByIds".equals(method) && ((List<UUID>) args[0]).contains(tableId)) {
        domains =
            ((List<EntityReference>) args[2]).stream().map(d -> d.getId().toString()).toList();
      } else if (UPDATE_CHILDREN.equals(method) && args.length == 4 && ID_FIELD.equals(args[1])) {
        domains =
            pageWrite(tableId, ((Pair<String, Map<String, Object>>) args[3]).getRight(), domains);
      }
    }
    return domains;
  }

  // The same for the column documents of the table, which a move rewrites with the table's ids and
  // a reconcile page rewrites with the table's id in the page.
  @SuppressWarnings("unchecked")
  private List<String> columnDomains(final UUID tableId) {
    List<String> domains = List.of();
    for (final var invocation : Mockito.mockingDetails(searchClient).getInvocations()) {
      final Object[] args = invocation.getArguments();
      if (UPDATE_CHILDREN.equals(invocation.getMethod().getName())
          && args.length == 4
          && TABLE_ID_FIELD.equals(args[1])) {
        final Map<String, Object> params = ((Pair<String, Map<String, Object>>) args[3]).getRight();
        if (params.get("updatedDomains") instanceof List<?> updated
            && ((List<String>) args[2]).contains(tableId.toString())) {
          domains =
              updated.stream().map(ref -> ((EntityReference) ref).getId().toString()).toList();
        } else {
          domains = pageWrite(tableId, params, domains);
        }
      }
    }
    return domains;
  }

  // What a page of the reconcile writes for one child, or the domains it already has.
  private static List<String> pageWrite(
      final UUID childId, final Map<String, Object> params, final List<String> current) {
    final JsonNode child = JsonUtils.valueToTree(params.get("children")).path(childId.toString());
    final List<String> written = new ArrayList<>();
    child
        .path("fields")
        .path(Entity.FIELD_DOMAINS)
        .forEach(ref -> written.add(ref.path("id").asText()));
    return child.has("fields") ? written : current;
  }

  // The domain ids a document ends with, applying the child writes in the order they were made:
  // an update-by-query on the parent's id sets the parent's domains, a page writes its own read.
  @SuppressWarnings("unchecked")
  private List<String> searchDomainsOf(final UUID childId) {
    List<String> domains = List.of();
    for (final var invocation : Mockito.mockingDetails(searchClient).getInvocations()) {
      final String method = invocation.getMethod().getName();
      final Object[] args = invocation.getArguments();
      if (UPDATE_CHILDREN_IN_BACKGROUND.equals(method)) {
        final Map<String, Object> params = ((Pair<String, Map<String, Object>>) args[2]).getRight();
        if (params.get("updatedDomains") instanceof List<?> updated) {
          domains =
              updated.stream().map(ref -> ((EntityReference) ref).getId().toString()).toList();
        }
      } else if (UPDATE_CHILDREN.equals(method) && args.length == 4 && ID_FIELD.equals(args[1])) {
        final Map<String, Object> params = ((Pair<String, Map<String, Object>>) args[3]).getRight();
        final JsonNode child =
            JsonUtils.valueToTree(params.get("children")).path(childId.toString());
        if (child.has("fields")) {
          final List<String> written = new ArrayList<>();
          child
              .path("fields")
              .path(Entity.FIELD_DOMAINS)
              .forEach(ref -> written.add(ref.path("id").asText()));
          domains = written;
        }
      }
    }
    return domains;
  }

  private void runReconcilesInline() throws Exception {
    setPrivateField(
        repository,
        "inheritedReferences",
        new InheritedReferenceReconciler(
            repository::reconcileInheritedReferences, Runnable::run, Duration.ZERO));
  }

  // The changes handed to the reconcile queue, each taking one of its slots; none of them run.
  private List<Runnable> queuedReconciles() throws Exception {
    final List<Runnable> queued = new ArrayList<>();
    setPrivateField(
        repository,
        "inheritedReferences",
        new InheritedReferenceReconciler(
            repository::reconcileInheritedReferences, queued::add, Duration.ZERO));
    return queued;
  }

  private static List<EntityReference> tablesNamed(final List<UUID> ids) {
    return ids.stream()
        .map(
            id ->
                new EntityReference()
                    .withId(id)
                    .withType(Entity.TABLE)
                    .withFullyQualifiedName("svc.db.s.t" + id))
        .toList();
  }

  /**
   * A domain or data product move of many tables takes one queue slot per terms-query chunk of
   * 1,024, not one per table, and the change in that slot reconciles every moved table: the test
   * case under each table, in either chunk, ends with the new domain.
   */
  @Test
  void aMoveOfManyTablesTakesOneQueueSlotPerChunk() throws Exception {
    setPrivateField(repository, "childChunkAccess", mock(ChildChunkAccessRefresh.class));
    final List<Runnable> queued = queuedReconciles();
    final List<UUID> ids = IntStream.range(0, 1500).mapToObj(i -> UUID.randomUUID()).toList();
    when(Entity.getEntityRepository(Entity.TABLE)
            .getDao()
            .findReferencesByIds(anyList(), eq(Include.ALL)))
        .thenAnswer(invocation -> tablesNamed(invocation.getArgument(0)));
    final EntityReference sales =
        new EntityReference().withId(UUID.randomUUID()).withType(Entity.DOMAIN).withName("Sales");
    final List<UUID> testCaseIds = oneTestCaseUnder(tablesNamed(ids), sales);

    repository.propagateInheritedDomainsToChildren(
        ids.stream().map(id -> new EntityReference().withId(id).withType(Entity.TABLE)).toList(),
        List.of(sales));

    assertEquals(2, queued.size(), "one slot per chunk of 1,024 moved tables");
    queued.forEach(Runnable::run);
    final Map<String, List<String>> written = domainsWrittenToTestCases();
    assertEquals(testCaseIds.size(), written.size(), "a test case under each table is written");
    for (final UUID testCaseId : testCaseIds) {
      assertEquals(
          List.of(sales.getId().toString()),
          written.get(testCaseId.toString()),
          "the test case under a table of either chunk ends with the new domain");
    }
  }

  /**
   * The own documents of the moved tables are written a page of the descendant reconcile's size at
   * a time, not one request per table: a move of 300 tables is 3 writes (128, 128 and 44 tables) of
   * their table documents, each a synchronous, refreshed update-by-query on the engine.
   */
  @Test
  @SuppressWarnings("unchecked")
  void aMoveOfManyTablesWritesTheirOwnDocumentsInPages() throws Exception {
    setPrivateField(repository, "childChunkAccess", mock(ChildChunkAccessRefresh.class));
    final List<Runnable> queued = queuedReconciles();
    final List<UUID> ids =
        IntStream.range(0, MOVED_TABLES_OF_THREE_PAGES).mapToObj(i -> UUID.randomUUID()).toList();
    final EntityReference sales = domain("Sales");
    final EntityRepository<?> tables = Entity.getEntityRepository(Entity.TABLE);
    when(tables.getDao().findReferencesByIds(anyList(), eq(Include.ALL)))
        .thenAnswer(invocation -> tablesNamed(invocation.getArgument(0)));
    doAnswer(
            invocation ->
                ((List<UUID>) invocation.getArgument(1))
                    .stream()
                        .map(id -> new Table().withId(id).withDomains(List.of(sales)))
                        .toList())
        .when(tables)
        .get(isNull(), anyList(), isNull(), eq(Include.ALL));

    repository.propagateInheritedDomainsToChildren(
        ids.stream().map(id -> new EntityReference().withId(id).withType(Entity.TABLE)).toList(),
        List.of(sales));
    queued.forEach(Runnable::run);

    final List<Integer> tablesPerWrite = new ArrayList<>();
    for (final var invocation : Mockito.mockingDetails(searchClient).getInvocations()) {
      final Object[] args = invocation.getArguments();
      if (UPDATE_CHILDREN.equals(invocation.getMethod().getName())
          && args.length == 4
          && List.of(TABLE_INDEX).equals(args[0])
          && ID_FIELD.equals(args[1])) {
        tablesPerWrite.add(((List<String>) args[2]).size());
      }
    }
    assertEquals(
        List.of(
            InheritedReferenceListPropagation.PAGE_SIZE,
            InheritedReferenceListPropagation.PAGE_SIZE,
            MOVED_TABLES_OF_THREE_PAGES - 2 * InheritedReferenceListPropagation.PAGE_SIZE),
        tablesPerWrite,
        "the tables of each write to the table index");
  }

  /**
   * A moved test case has no descendants to reconcile, but a page of its table's database or schema
   * writes its document, so its own document is queued; a moved topic is below no reconciled level
   * and is not.
   */
  @Test
  void aMoveQueuesTheMovedAssetsThatAPageAboveWritesAndNoOthers() throws Exception {
    setPrivateField(repository, "childChunkAccess", mock(ChildChunkAccessRefresh.class));
    final List<Runnable> queued = queuedReconciles();
    final EntityReference sales = domain("Sales");
    final TestCase testCase =
        new TestCase()
            .withId(UUID.randomUUID())
            .withFullyQualifiedName("svc.db.s.orders.rows")
            .withDomains(List.of(sales));
    final EntityRepository<?> testCases = Entity.getEntityRepository(Entity.TEST_CASE);
    when(testCases.getDao().findReferencesByIds(anyList(), eq(Include.ALL)))
        .thenReturn(
            List.of(
                new EntityReference()
                    .withId(testCase.getId())
                    .withType(Entity.TEST_CASE)
                    .withFullyQualifiedName(testCase.getFullyQualifiedName())));
    doReturn(List.of(testCase)).when(testCases).get(isNull(), anyList(), isNull(), eq(Include.ALL));

    repository.propagateInheritedDomainsToChildren(
        List.of(new EntityReference().withId(UUID.randomUUID()).withType("topic")), List.of(sales));
    assertEquals(List.of(), queued, "a topic is written by no page of a level above");
    repository.propagateInheritedDomainsToChildren(
        List.of(new EntityReference().withId(testCase.getId()).withType(Entity.TEST_CASE)),
        List.of(sales));
    assertEquals(1, queued.size());
    queued.forEach(Runnable::run);

    assertEquals(
        List.of(sales.getId().toString()),
        domainsWrittenToTestCases().get(testCase.getId().toString()),
        "the moved test case's own document is written from the catalog");
  }

  /**
   * A moved service has descendants to reconcile but sits below no reconciled level, so no page
   * writes its document and its move does not read it from the catalog again.
   */
  @Test
  void aMovedServiceIsNotWrittenAgainFromTheCatalog() throws Exception {
    setPrivateField(repository, "childChunkAccess", mock(ChildChunkAccessRefresh.class));
    final List<Runnable> queued = queuedReconciles();
    final UUID serviceId = UUID.randomUUID();
    final EntityRepository<?> services = Entity.getEntityRepository(Entity.DATABASE_SERVICE);
    when(services.getDao().findReferencesByIds(anyList(), eq(Include.ALL)))
        .thenReturn(
            List.of(
                new EntityReference()
                    .withId(serviceId)
                    .withType(Entity.DATABASE_SERVICE)
                    .withFullyQualifiedName("svc")));

    repository.propagateInheritedDomainsToChildren(
        List.of(new EntityReference().withId(serviceId).withType(Entity.DATABASE_SERVICE)),
        List.of(domain("Sales")));
    assertEquals(1, queued.size(), "its descendants are reconciled");
    queued.forEach(Runnable::run);

    verify(services, never()).get(isNull(), anyList(), isNull(), eq(Include.ALL));
  }

  /**
   * The moves of assets read the catalog through the repository lookup the search repository was
   * built with, not through the global registry.
   */
  @Test
  @SuppressWarnings("unchecked")
  void aMoveReadsTheMovedAssetsThroughTheRepositoryLookupItWasGiven() throws Exception {
    final EntityRepository<?> given = mock(EntityRepository.class);
    final EntityDAO<?> givenDao = mock(EntityDAO.class);
    doReturn(givenDao).when(given).getDao();
    final SearchRepository repo =
        newRepository(Map.of(Entity.TABLE, TABLE_MAPPING), CLUSTER, type -> given);
    final UUID tableId = UUID.randomUUID();

    repo.propagateInheritedDomainsToChildren(
        List.of(new EntityReference().withId(tableId).withType(Entity.TABLE)),
        List.of(domain("Sales")));

    verify(givenDao).findReferencesByIds(List.of(tableId), Include.ALL);
    verify(Entity.getEntityRepository(Entity.TABLE).getDao(), never())
        .findReferencesByIds(anyList(), any(Include.class));
  }

  /**
   * A database error while the move reads its assets from the catalog does not skip the move's
   * domain write to the assets' children, and queues each moved asset for a replay of its domain
   * change, as an engine error of that write does.
   */
  @Test
  @SuppressWarnings("unchecked")
  void aDatabaseErrorReadingTheMovedAssetsQueuesEachOfThemAndKeepsTheChildWrite() throws Exception {
    final List<UUID> ids = List.of(UUID.randomUUID(), UUID.randomUUID());
    when(Entity.getEntityRepository(Entity.TABLE)
            .getDao()
            .findReferencesByIds(anyList(), eq(Include.ALL)))
        .thenThrow(new ConnectionException(new SQLException("pool exhausted")));

    try (MockedStatic<SearchIndexRetryQueue> retryQueue = mockStatic(SearchIndexRetryQueue.class)) {
      repository.propagateInheritedDomainsToChildren(
          ids.stream().map(id -> new EntityReference().withId(id).withType(Entity.TABLE)).toList(),
          List.of(domain("Sales")));

      for (final UUID id : ids) {
        retryQueue.verify(
            () ->
                SearchIndexRetryQueue.enqueueWithPropagation(
                    argThat(
                        (EntityReference queued) ->
                            id.equals(queued.getId()) && Entity.TABLE.equals(queued.getType())),
                    argThat(
                        (ChangeDescription change) ->
                            Entity.FIELD_DOMAINS.equals(
                                change.getFieldsUpdated().getFirst().getName())),
                    nullable(String.class)));
      }
    }
    verify(searchClient)
        .updateChildren(
            eq(List.of(CLUSTER + "_" + Entity.TABLE_COLUMN)),
            eq(TABLE_ID_FIELD),
            eq(ids.stream().map(UUID::toString).toList()),
            any(Pair.class));
  }

  /**
   * A replay of a database's change reconciles both its owners and its domains whatever field the
   * retry row's change names, since the row keeps only the newest change of the database; and a
   * page that fails reports to that row, so no new row with no attempts is queued.
   */
  @Test
  void aReplayReconcilesEveryInheritedListAndReportsAFailureToItsRow() throws Exception {
    final SearchRepository repo =
        newRepository(
            Map.of(Entity.DATABASE, DATABASE_MAPPING, Entity.TABLE, TABLE_MAPPING), CLUSTER);
    final List<InheritedReferenceReconciler.Reconcile> ran = new ArrayList<>();
    setPrivateField(
        repo,
        "inheritedReferences",
        new InheritedReferenceReconciler(
            reconcile -> {
              ran.add(reconcile);
              throw new IOException("a page failed");
            },
            Runnable::run,
            Duration.ZERO));
    final UUID databaseId = UUID.randomUUID();
    final EntityInterface<?> database = mockEntity(Entity.DATABASE, databaseId, "db");
    when(Entity.getEntityRepository(Entity.TABLE)
            .getDao()
            .listDescendantsAfter(anyString(), nullable(String.class), anyInt(), eq(true)))
        .thenReturn(List.of(new EntityDAO.EntityIdFqnPair(UUID.randomUUID(), "db.s.t", "h.t")));
    final ChangeDescription domainsOnly =
        changeDescription(
            List.of(), List.of(new FieldChange().withName(Entity.FIELD_DOMAINS)), List.of());
    final RecordedClaim claim = new RecordedClaim();

    final boolean queued;
    try (MockedStatic<SearchIndexRetryQueue> retryQueue = mockStatic(SearchIndexRetryQueue.class);
        MockedStatic<Entity> entities = mockStatic(Entity.class, Mockito.CALLS_REAL_METHODS)) {
      entities
          .when(
              () ->
                  Entity.getEntity(
                      eq(Entity.DATABASE), eq(databaseId), anyString(), eq(Include.ALL), eq(false)))
          .thenReturn(database);
      queued = repo.propagateEntityAfterRetry(database, domainsOnly, claim);
      retryQueue.verify(
          () ->
              SearchIndexRetryQueue.enqueueWithPropagation(
                  any(EntityReference.class), any(), any()),
          never());
    }

    assertTrue(queued, "the row waits for the reconcile");
    assertEquals(Set.of(Entity.FIELD_OWNERS, Entity.FIELD_DOMAINS), ran.getFirst().fields());
    assertEquals(0, claim.finished.get());
    assertEquals(1, claim.missed.get(), "the failed page is reported to the row");
  }

  /** A replay's chunk refresh that fails, at once or later, counts one attempt on the held row. */
  @ParameterizedTest
  @CsvSource({"true,true", "true,false", "false,true", "false,false"})
  void aReplayChunkFailureRetainsItsAttemptBudget(boolean reconciled, boolean inline)
      throws Exception {
    try (ReplayedRow row = new ReplayedRow(reconciled, false, inline, true)) {
      row.replay();
      row.queuedRefreshes().forEach(Runnable::run);
      verify(row.queue)
          .updateFailureAndRetryCount(
              eq(row.record.getEntityId()),
              eq(row.record.getEntityFqn()),
              anyString(),
              eq(SearchIndexRetryQueue.STATUS_FAILED),
              eq(row.record.getClaimToken()));
      verify(row.queue, never()).deleteClaimed(any(), any(), any());
      verify(row.queue, never()).enqueueRetry(any(), any(), any());
      verify(row.queue, never()).enqueue(any(), any(), any(), any());
      assertEquals(reconciled ? 2 : 0, row.reconciles.get(), "own document, then descendants");
    }
  }

  /** A replay's row is completed, and its claim stops renewing, once every chunk refresh ran. */
  @ParameterizedTest
  @CsvSource({"true,false", "false,false", "true,true"})
  void aReplaysRowIsCompletedOnlyOnceItsChunkRefreshesEnd(boolean reconciled, boolean nested)
      throws Exception {
    try (ReplayedRow row = new ReplayedRow(reconciled, nested, false, false)) {
      row.replay();
      row.worker.renewHeldClaims();
      final List<Runnable> queued = row.queuedRefreshes();
      assertTrue(!nested || queued.size() >= 2, "the replay's and the nested refresh are queued");
      row.verifyCompleted(0);
      queued.subList(0, queued.size() - 1).forEach(Runnable::run);
      row.verifyCompleted(0);
      queued.getLast().run();
      row.verifyCompleted(1);
      row.worker.renewHeldClaims();
      verify(row.queue, times(1))
          .renewClaim(
              row.record.getEntityId(), row.record.getEntityFqn(), row.record.getClaimToken());
      verify(row.queue, never()).updateFailureAndRetryCount(any(), any(), any(), any(), any());
    }
  }

  /** A stop that cuts short a replay's queued chunk refresh gives its row back, no attempt spent. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aStopThatCutsAReplaysChunkRefreshGivesItsRowBackWithoutAnAttempt(boolean reconciled)
      throws Exception {
    try (ReplayedRow row = new ReplayedRow(reconciled, false, false, false)) {
      row.replay();
      row.chunkAccess.close();
      verify(row.queue)
          .releaseClaim(
              row.record.getEntityId(),
              row.record.getEntityFqn(),
              SearchIndexRetryQueue.STATUS_PENDING_RETRY_2,
              row.record.getClaimToken());
      row.verifyCompleted(0);
      verify(row.queue, never()).updateFailureAndRetryCount(any(), any(), any(), any(), any());
    }
  }

  /**
   * A replay with nothing to reconcile, and no own document to write because no level above the
   * service reconciles it, leaves the row for the retry worker to complete. */
  @Test
  void aReplayOfAServiceWithNoDescendantToWriteQueuesNoReconcile() throws Exception {
    final SearchRepository repo =
        newRepository(
            Map.of(
                Entity.DATABASE_SERVICE,
                DATABASE_SERVICE_MAPPING,
                Entity.DATABASE,
                DATABASE_MAPPING),
            CLUSTER);
    final UUID databaseId = UUID.randomUUID();
    final EntityInterface<?> database = mockEntity(Entity.DATABASE_SERVICE, databaseId, "db");
    final RecordedClaim claim = new RecordedClaim();

    final boolean queued;
    try (MockedStatic<Entity> entities = mockStatic(Entity.class, Mockito.CALLS_REAL_METHODS)) {
      entities
          .when(
              () ->
                  Entity.getEntity(
                      eq(Entity.DATABASE_SERVICE),
                      eq(databaseId),
                      anyString(),
                      eq(Include.ALL),
                      eq(false)))
          .thenReturn(database);
      queued = repo.propagateEntityAfterRetry(database, ownersAdded(), claim);
    }

    assertFalse(queued);
    assertEquals(0, claim.finished.get() + claim.missed.get());
  }

  /**
   * The retry row a failed reconcile queues holds only the owners and domains changes of the
   * parent, not the rest of its change.
   */
  @Test
  void aFailedReconcileQueuesOnlyTheChangesOfTheFieldsItWrites() throws Exception {
    final SearchRepository repo =
        newRepository(
            Map.of(Entity.DATABASE, DATABASE_MAPPING, Entity.TABLE, TABLE_MAPPING), CLUSTER);
    setPrivateField(
        repo,
        "inheritedReferences",
        new InheritedReferenceReconciler(
            reconcile -> {
              throw new IOException("a page failed");
            },
            Runnable::run,
            Duration.ZERO));
    final EntityInterface<?> database = mockEntity(Entity.DATABASE, UUID.randomUUID(), "db");
    when(Entity.getEntityRepository(Entity.TABLE)
            .getDao()
            .listDescendantsAfter(anyString(), nullable(String.class), anyInt(), eq(true)))
        .thenReturn(List.of(new EntityDAO.EntityIdFqnPair(UUID.randomUUID(), "db.s.t", "h.t")));
    final ChangeDescription ownersAndDescription =
        changeDescription(
            List.of(new FieldChange().withName(Entity.FIELD_OWNERS)),
            List.of(new FieldChange().withName(Entity.FIELD_DESCRIPTION)),
            List.of());

    try (MockedStatic<SearchIndexRetryQueue> retryQueue = mockStatic(SearchIndexRetryQueue.class)) {
      repo.propagateInheritedFieldsToChildren(
          Entity.DATABASE,
          database.getId().toString(),
          ownersAndDescription,
          DATABASE_MAPPING,
          database);

      retryQueue.verify(
          () ->
              SearchIndexRetryQueue.enqueueWithPropagation(
                  any(EntityReference.class),
                  argThat(
                      (ChangeDescription queued) ->
                          queued.getFieldsAdded().size() == 1
                              && Entity.FIELD_OWNERS.equals(
                                  queued.getFieldsAdded().getFirst().getName())
                              && queued.getFieldsUpdated().isEmpty()),
                  eq(InheritedReferenceReconciler.REQUEUE_REASON)));
    }
  }

  // A real worker replaying the row of a database, which its service's level reconciles, or of a
  // database service, a root that queues none.
  private final class ReplayedRow implements AutoCloseable {
    // A pool whose thread factory makes no thread queues every change and runs none.
    private final ThreadPoolExecutor pending =
        new ThreadPoolExecutor(
            1, 1, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(10), noThread -> null);
    final SearchIndexRetryQueueDAO queue =
        mock(
            SearchIndexRetryQueueDAO.class,
            call -> call.getMethod().getReturnType() == int.class ? 1 : null);
    final AtomicInteger reconciles = new AtomicInteger();
    final ChildChunkAccessRefresh chunkAccess;
    final SearchIndexRetryRecord record;
    final SearchIndexRetryWorker worker;
    private final EntityInterface<?> parent;
    private final MockedStatic<Entity> entities;

    ReplayedRow(boolean reconciled, boolean nested, boolean inline, boolean failing)
        throws Exception {
      final String type = reconciled ? Entity.DATABASE : Entity.DATABASE_SERVICE;
      final SearchRepository repo =
          newRepository(
              Map.of(
                  Entity.DATABASE_SERVICE,
                  DATABASE_SERVICE_MAPPING,
                  Entity.DATABASE,
                  DATABASE_MAPPING,
                  Entity.TABLE,
                  TABLE_MAPPING),
              CLUSTER);
      setPrivateField(
          repo,
          "inheritedReferences",
          new InheritedReferenceReconciler(
              reconcile -> {
                reconciles.incrementAndGet();
                if (nested) {
                  scheduleNestedGlossaryRefresh(repo, reconcile);
                }
              },
              Runnable::run,
              Duration.ZERO));
      final Executor executor = inline ? Runnable::run : pending;
      chunkAccess =
          failing
              ? InlineChildChunkAccessRefresh.failingListing(executor)
              : InlineChildChunkAccessRefresh.listingNothing(executor);
      setPrivateField(repo, "childChunkAccess", chunkAccess);
      final UUID id = UUID.randomUUID();
      parent = mockEntity(type, id, "db");
      if (reconciled) {
        when(Entity.getEntityRepository(Entity.TABLE)
                .getDao()
                .listDescendantsAfter(anyString(), nullable(String.class), anyInt(), eq(true)))
            .thenReturn(List.of(new EntityDAO.EntityIdFqnPair(UUID.randomUUID(), "db.s.t", "h.t")));
      }
      record =
          new SearchIndexRetryRecord(
              id.toString(),
              parent.getFullyQualifiedName(),
              SearchIndexRetryQueue.withPropagationContext("initial failure", ownersAdded()),
              SearchIndexRetryQueue.STATUS_IN_PROGRESS,
              type,
              2,
              null,
              "replay-claim");
      final CollectionDAO collectionDAO = mock(CollectionDAO.class);
      when(collectionDAO.searchIndexRetryQueueDAO()).thenReturn(queue);
      worker = new SearchIndexRetryWorker(collectionDAO, repo);
      entities = mockStatic(Entity.class, Mockito.CALLS_REAL_METHODS);
      entities.when(Entity::getCollectionDAO).thenReturn(collectionDAO);
      entities
          .when(() -> Entity.getEntity(eq(type), eq(id), anyString(), eq(Include.ALL), eq(false)))
          .thenReturn(parent);
    }

    void replay() throws IOException {
      if (!worker.propagateAfterRetry(parent, record)) {
        worker.completeClaim(record);
      }
    }

    void verifyCompleted(int times) {
      verify(queue, times(times))
          .deleteClaimed(record.getEntityId(), record.getEntityFqn(), record.getClaimToken());
    }

    List<Runnable> queuedRefreshes() {
      final List<Runnable> queued = new ArrayList<>();
      pending.getQueue().drainTo(queued);
      return queued;
    }

    @Override
    public void close() {
      entities.close();
      pending.shutdownNow();
    }
  }

  // The chunk refresh that a replay's reconcile schedules for the glossary terms it wrote.
  @SuppressWarnings("unchecked")
  private void scheduleNestedGlossaryRefresh(
      SearchRepository repo, InheritedReferenceReconciler.Reconcile reconcile) throws IOException {
    final var glossary =
        new InheritedReferenceReconciler.Reconcile(
            Entity.GLOSSARY_TERM,
            reconcile.parents(),
            reconcile.fields(),
            reconcile.skipped(),
            false);
    final var term = new EntityReference().withId(UUID.randomUUID()).withType(Entity.GLOSSARY_TERM);
    try {
      ((Consumer<List<EntityReference>>)
              invokePrivateMethod(
                  repo,
                  "nestedChunkRefresh",
                  new Class<?>[] {InheritedReferenceReconciler.Reconcile.class},
                  glossary))
          .accept(List.of(term));
    } catch (Exception e) {
      throw new IOException(e);
    }
  }

  private static final class RecordedClaim implements InheritedReferenceReconciler.ReplayClaim {
    private final AtomicInteger finished = new AtomicInteger();
    private final AtomicInteger missed = new AtomicInteger();

    @Override
    public void finished() {
      finished.incrementAndGet();
    }

    @Override
    public void missed(String reason) {
      missed.incrementAndGet();
    }

    @Override
    public InheritedReferenceReconciler.ChunkRefreshReport chunkRefresh() {
      return new InheritedReferenceReconciler.ChunkRefreshReport(
          () -> {},
          () -> {
            throw new AssertionError("Unexpected chunk retry");
          },
          () -> {
            throw new AssertionError("Unexpected chunk release");
          });
    }
  }

  // One test case under each table, which the catalog reads back with the given domain.
  @SuppressWarnings("unchecked")
  private List<UUID> oneTestCaseUnder(
      final List<EntityReference> tables, final EntityReference domain) throws Exception {
    final EntityRepository<?> testCases = Entity.getEntityRepository(Entity.TEST_CASE);
    final Map<UUID, TestCase> catalog = new HashMap<>();
    for (final EntityReference table : tables) {
      final TestCase testCase =
          new TestCase()
              .withId(UUID.randomUUID())
              .withFullyQualifiedName(table.getFullyQualifiedName() + ".case")
              .withDomains(List.of(domain));
      catalog.put(testCase.getId(), testCase);
      when(testCases
              .getDao()
              .listDescendantsAfter(
                  eq(table.getFullyQualifiedName()), nullable(String.class), anyInt(), eq(true)))
          .thenReturn(
              List.of(
                  new EntityDAO.EntityIdFqnPair(
                      testCase.getId(), testCase.getFullyQualifiedName(), "h.case")));
    }
    doAnswer(
            invocation ->
                ((List<UUID>) invocation.getArgument(1)).stream().map(catalog::get).toList())
        .when(testCases)
        .get(isNull(), anyList(), isNull(), eq(Include.ALL));
    return List.copyOf(catalog.keySet());
  }

  // The domain ids last written to each test case document by the reconcile's pages.
  @SuppressWarnings("unchecked")
  private Map<String, List<String>> domainsWrittenToTestCases() {
    final Map<String, List<String>> domains = new HashMap<>();
    for (final var invocation : Mockito.mockingDetails(searchClient).getInvocations()) {
      final Object[] args = invocation.getArguments();
      if (UPDATE_CHILDREN.equals(invocation.getMethod().getName())
          && args.length == 4
          && List.of(TEST_CASE_INDEX).equals(args[0])) {
        final Map<String, Object> params = ((Pair<String, Map<String, Object>>) args[3]).getRight();
        final JsonNode children = JsonUtils.valueToTree(params.get("children"));
        children
            .fieldNames()
            .forEachRemaining(
                childId -> {
                  final List<String> written = new ArrayList<>();
                  children
                      .path(childId)
                      .path("fields")
                      .path(Entity.FIELD_DOMAINS)
                      .forEach(ref -> written.add(ref.path("id").asText()));
                  domains.put(childId, written);
                });
      }
    }
    return domains;
  }

  /** Most tables have no test suite or test case: their owner change has nothing to reconcile. */
  @Test
  void aTableOwnerChangeWithNoTestSuiteOrTestCaseTakesNoQueueSlot() throws Exception {
    final List<Runnable> queued = queuedReconciles();
    final UUID id = UUID.randomUUID();
    final EntityInterface<?> table = mockEntity(Entity.TABLE, id, "orders");

    repository.propagateInheritedFieldsToChildren(
        Entity.TABLE, id.toString(), ownersAdded(), TABLE_MAPPING, table);

    assertEquals(List.of(), queued);
  }

  @Test
  void aTableOwnerChangeWithATestCaseIsQueued() throws Exception {
    final List<Runnable> queued = queuedReconciles();
    final UUID id = UUID.randomUUID();
    final EntityInterface<?> table = mockEntity(Entity.TABLE, id, "orders");
    final String fqn = table.getFullyQualifiedName();
    when(Entity.getEntityRepository(Entity.TEST_CASE)
            .getDao()
            .listDescendantsAfter(eq(fqn), nullable(String.class), anyInt(), eq(true)))
        .thenReturn(
            List.of(new EntityDAO.EntityIdFqnPair(UUID.randomUUID(), fqn + ".rows", "h.rows")));

    repository.propagateInheritedFieldsToChildren(
        Entity.TABLE, id.toString(), ownersAdded(), TABLE_MAPPING, table);

    assertEquals(1, queued.size());
  }

  /**
   * A table's owner change writes its column documents itself, while a database reconcile page
   * that read the table before the change writes them too. When the page's write lands between the
   * table write's read of the documents and its own write, the columns still end with the table's
   * owner: the table write is not given up on the version conflict the page caused, and the page
   * leaves a document the table wrote later alone.
   */
  @Test
  void aTableOwnerChangeKeepsItsColumnsWhenAnOlderDatabasePageWritesThemInBetween()
      throws Exception {
    final SearchRepository repo =
        newRepository(
            Map.of(
                Entity.DATABASE, DATABASE_MAPPING,
                Entity.TABLE, TABLE_MAPPING,
                Entity.TABLE_COLUMN, COLUMN_MAPPING),
            "cluster");
    final EntityReference databaseOwner = user("database-owner");
    final EntityReference tableOwner = user("table-owner");
    final Table readByThePage =
        new Table()
            .withId(UUID.randomUUID())
            .withName("orders")
            .withFullyQualifiedName(DATABASE_FQN + ".s.orders")
            .withUpdatedAt(TABLE_READ_BY_THE_PAGE)
            .withOwners(List.of(databaseOwner.withInherited(true)));
    final Table changed =
        JsonUtils.deepCopy(readByThePage, Table.class)
            .withUpdatedAt(TABLE_CHANGED)
            .withOwners(List.of(tableOwner));
    final EntityRepository<?> tables = Entity.getEntityRepository(Entity.TABLE);
    when(tables
            .getDao()
            .listDescendantsAfter(eq(DATABASE_FQN), nullable(String.class), anyInt(), eq(true)))
        .thenReturn(
            List.of(
                new EntityDAO.EntityIdFqnPair(
                    readByThePage.getId(), readByThePage.getFullyQualifiedName(), "h.orders")));
    doReturn(List.of(readByThePage))
        .when(tables)
        .get(isNull(), anyList(), isNull(), eq(Include.ALL));
    final ColumnDocument columns =
        ColumnDocument.of(
            searchClient,
            readByThePage.getId(),
            () ->
                repo.reconcileInheritedReferences(
                    new InheritedReferenceReconciler.Reconcile(
                        Entity.DATABASE,
                        DATABASE_FQN,
                        Set.of(Entity.FIELD_OWNERS),
                        Set.of(),
                        () -> {})));

    invokePrivateMethod(
        repo,
        "syncTableColumns",
        new Class<?>[] {Table.class, ChangeDescription.class},
        changed,
        ownersAdded());

    assertTrue(columns.pageWrote(), "the database page wrote the columns in between");
    assertEquals(
        List.of(tableOwner.getId().toString()),
        columns.ownerIds(),
        "the column documents after every write");
  }

  /**
   * The table's write that retries on a conflict is applied again to every document the query still
   * matches. When a newer write of the same table, such as another owner change, lands on the
   * column documents before that retry, the older write does not put its state over it.
   */
  @Test
  void aTableOwnerChangeDoesNotOverwriteANewerWriteOfItsColumnsOnRetry() throws Exception {
    final SearchRepository repo =
        newRepository(
            Map.of(Entity.TABLE, TABLE_MAPPING, Entity.TABLE_COLUMN, COLUMN_MAPPING), "cluster");
    final EntityReference olderOwner = user("older-owner");
    final EntityReference newerOwner = user("newer-owner");
    final Table older =
        new Table()
            .withId(UUID.randomUUID())
            .withName("orders")
            .withFullyQualifiedName(DATABASE_FQN + ".s.orders")
            .withUpdatedAt(TABLE_CHANGED)
            .withOwners(List.of(olderOwner));
    final Table newer =
        JsonUtils.deepCopy(older, Table.class)
            .withUpdatedAt(TABLE_CHANGED_AGAIN)
            .withOwners(List.of(newerOwner));
    final ColumnDocument columns =
        ColumnDocument.of(
            searchClient,
            older.getId(),
            () ->
                invokePrivateMethod(
                    repo,
                    "syncTableColumns",
                    new Class<?>[] {Table.class, ChangeDescription.class},
                    newer,
                    ownersAdded()));

    invokePrivateMethod(
        repo,
        "syncTableColumns",
        new Class<?>[] {Table.class, ChangeDescription.class},
        older,
        ownersAdded());

    assertEquals(
        List.of(newerOwner.getId().toString()),
        columns.ownerIds(),
        "the column documents after every write");
  }

  /**
   * A change that leaves the column tree as it is upserts the column documents from the table when
   * the in-place write fails, rather than deleting them and indexing them again: a failed index
   * write would leave the table with no column documents, which no later update-by-query matches.
   * The bulk write reports its failures to the retry queue, not to the caller, so the columns are
   * not reported as written and the change's reconcile writes their owners and domains.
   */
  @Test
  void aTableWhoseColumnWriteFailedUpsertsItsColumnsWithoutDeletingThem() throws Exception {
    final SearchRepository repo =
        newRepository(
            Map.of(Entity.TABLE, TABLE_MAPPING, Entity.TABLE_COLUMN, COLUMN_MAPPING), "cluster");
    final Table table =
        followedTableWithOneColumn(
            new EntityReference().withId(UUID.randomUUID()).withType(Entity.USER));
    doThrow(new IOException("conflicts left after retries"))
        .when(searchClient)
        .updateChildren(anyList(), eq(TABLE_ID_FIELD), anyList(), any(Pair.class));

    final Object written =
        invokePrivateMethod(
            repo,
            "syncTableColumns",
            new Class<?>[] {Table.class, ChangeDescription.class},
            table,
            ownersAdded());

    assertEquals(false, written);
    verify(searchClient, never()).deleteEntityByFields(anyList(), anyList());
    verify(searchClient).createEntities(anyString(), anyList());
  }

  /**
   * A column document carries its table's owners as the table holds them, without the inherited
   * mark the plain update-by-query changes. When a table's owner change can write its column
   * documents neither in place nor by an upsert, its reconcile writes the table's owners onto them
   * from a read of the table, so the columns follow the table.
   */
  @Test
  void aTableWhoseColumnWritesFailedHasItsColumnsFollowItsOwners() throws Exception {
    final SearchRepository repo =
        newRepository(
            Map.of(Entity.TABLE, TABLE_MAPPING, Entity.TABLE_COLUMN, COLUMN_MAPPING), "cluster");
    runReconcilesInline(repo);
    final EntityReference ownerA = user("owner-a");
    final EntityReference ownerB = user("owner-b");
    final Table table = tableOwnedBy(ownerB);
    final ColumnOwners columns = ColumnOwners.of(searchClient, table.getId(), ownerA);
    doReturn(List.of(table))
        .when(Entity.getEntityRepository(Entity.TABLE))
        .get(isNull(), anyList(), isNull(), eq(Include.ALL));
    final ChangeDescription ownerChange = ownerReplaced(ownerA, ownerB);

    final Object written =
        invokePrivateMethod(
            repo,
            "syncTableColumns",
            new Class<?>[] {Table.class, ChangeDescription.class},
            table,
            ownerChange);
    repo.propagateInheritedFieldsToChildren(
        Entity.TABLE, table.getId().toString(), ownerChange, TABLE_MAPPING, table);

    assertEquals(false, written);
    assertEquals(
        List.of(ownerB.getId().toString()), columns.ownerIds(), "the column documents' owners");
    assertFalse(columns.cascadeWroteOwners(), "the plain update-by-query left the owners alone");
  }

  /**
   * A table's queued owner change is replayed from the retry queue. A table with no test suite is
   * reindexed alone, which writes its own document only; the replay writes the table's owners onto
   * its column documents from a read of the table.
   */
  @Test
  void aReplayOfATableOwnerChangeHasItsColumnsFollowItsOwners() throws Exception {
    final SearchRepository repo =
        newRepository(
            Map.of(Entity.TABLE, TABLE_MAPPING, Entity.TABLE_COLUMN, COLUMN_MAPPING), "cluster");
    runReconcilesInline(repo);
    final EntityReference ownerA = user("owner-a");
    final EntityReference ownerB = user("owner-b");
    final Table table = spy(tableOwnedBy(ownerB));
    doReturn(
            new EntityReference()
                .withId(table.getId())
                .withType(Entity.TABLE)
                .withFullyQualifiedName(table.getFullyQualifiedName()))
        .when(table)
        .getEntityReference();
    final ColumnOwners columns = ColumnOwners.of(searchClient, table.getId(), ownerA);
    doReturn(List.of(table))
        .when(Entity.getEntityRepository(Entity.TABLE))
        .get(isNull(), anyList(), isNull(), eq(Include.ALL));
    final RecordedClaim claim = new RecordedClaim();
    final UUID tableId = table.getId();

    final boolean queued;
    try (MockedStatic<Entity> entities = mockStatic(Entity.class, Mockito.CALLS_REAL_METHODS)) {
      entities
          .when(
              () ->
                  Entity.getEntity(
                      eq(Entity.TABLE), eq(tableId), anyString(), eq(Include.ALL), eq(false)))
          .thenReturn(table);
      queued = repo.propagateEntityAfterRetry(table, ownerReplaced(ownerA, ownerB), claim);
    }

    assertTrue(queued, "the row waits for the reconcile");
    assertEquals(1, claim.finished.get());
    assertEquals(
        List.of(ownerB.getId().toString()), columns.ownerIds(), "the column documents' owners");
  }

  /**
   * A schema moved to another domain is replayed from the retry queue. A reconcile page of its
   * database that read the schema before the move can write after the replay's reindex, so the
   * replay writes the schema's own document from a read of the schema too.
   */
  @Test
  void aReplayOfASchemaDomainChangeWritesTheSchemasOwnDocument() throws Exception {
    final SearchRepository repo =
        newRepository(Map.of(Entity.DATABASE_SCHEMA, DATABASE_SCHEMA_MAPPING), "cluster");
    runReconcilesInline(repo);
    final DatabaseSchema schema =
        spy(
            new DatabaseSchema()
                .withId(UUID.randomUUID())
                .withName("s")
                .withFullyQualifiedName(DATABASE_FQN + ".s")
                .withUpdatedAt(TABLE_CHANGED));

    final boolean queued = replayDomainChange(repo, schema, Entity.DATABASE_SCHEMA);

    assertTrue(queued, "the row waits for the reconcile");
    verifyOwnDocumentWritten(schema.getId());
  }

  /**
   * An entity with no descendants has nothing else to reconcile: its replay writes its own
   * document only.
   */
  @Test
  void aReplayOfALeafDomainChangeWritesItsOwnDocument() throws Exception {
    final IndexMapping endpointMapping =
        IndexMapping.builder()
            .indexName("api_endpoint_search_index")
            .alias("apiEndpoint")
            .childAliases(List.of())
            .indexMappingFile("/elasticsearch/%s/api_endpoint_index_mapping.json")
            .build();
    final SearchRepository repo = newRepository(Map.of(Entity.API_ENDPOINT, endpointMapping), "c");
    runReconcilesInline(repo);
    final APIEndpoint endpoint =
        spy(
            new APIEndpoint()
                .withId(UUID.randomUUID())
                .withName("e")
                .withFullyQualifiedName("svc.collection.e")
                .withUpdatedAt(TABLE_CHANGED));

    final boolean queued = replayDomainChange(repo, endpoint, Entity.API_ENDPOINT);

    assertTrue(queued, "the row waits for the reconcile");
    verifyOwnDocumentWritten(endpoint.getId());
  }

  private boolean replayDomainChange(
      final SearchRepository repo, final EntityInterface<?> entity, final String entityType)
      throws Exception {
    doReturn(
            new EntityReference()
                .withId(entity.getId())
                .withType(entityType)
                .withFullyQualifiedName(entity.getFullyQualifiedName()))
        .when(entity)
        .getEntityReference();
    doReturn(List.of(entity))
        .when(Entity.getEntityRepository(entityType))
        .get(isNull(), anyList(), isNull(), eq(Include.ALL));
    final ChangeDescription domainsOnly =
        changeDescription(
            List.of(), List.of(new FieldChange().withName(Entity.FIELD_DOMAINS)), List.of());
    final RecordedClaim claim = new RecordedClaim();
    final UUID id = entity.getId();

    final boolean queued;
    try (MockedStatic<Entity> entities = mockStatic(Entity.class, Mockito.CALLS_REAL_METHODS)) {
      entities
          .when(
              () ->
                  Entity.getEntity(eq(entityType), eq(id), anyString(), eq(Include.ALL), eq(false)))
          .thenReturn(entity);
      queued = repo.propagateEntityAfterRetry(entity, domainsOnly, claim);
    }
    assertEquals(1, claim.finished.get());
    return queued;
  }

  @SuppressWarnings("unchecked")
  private void verifyOwnDocumentWritten(final UUID id) throws IOException {
    verify(searchClient)
        .updateChildren(anyList(), eq("_id"), eq(List.of(id.toString())), any(Pair.class));
  }

  private void runReconcilesInline(final SearchRepository repo) throws Exception {
    setPrivateField(
        repo,
        "inheritedReferences",
        new InheritedReferenceReconciler(
            repo::reconcileInheritedReferences, Runnable::run, Duration.ZERO));
  }

  private static Table tableOwnedBy(final EntityReference owner) {
    return new Table()
        .withId(UUID.randomUUID())
        .withName("orders")
        .withFullyQualifiedName(DATABASE_FQN + ".s.orders")
        .withUpdatedAt(TABLE_CHANGED)
        .withOwners(List.of(owner))
        .withColumns(
            List.of(
                new Column()
                    .withName("amount")
                    .withFullyQualifiedName(DATABASE_FQN + ".s.orders.amount")));
  }

  private ChangeDescription ownerReplaced(final EntityReference from, final EntityReference to) {
    return changeDescription(
        List.of(new FieldChange().withName(Entity.FIELD_OWNERS).withNewValue(List.of(to))),
        List.of(),
        List.of(new FieldChange().withName(Entity.FIELD_OWNERS).withOldValue(List.of(from))));
  }

  /**
   * The owners of one table's column documents as the engine keeps them, written by the table with
   * no inherited mark. The table's own write of them fails. A reconcile page writes the owners it
   * read unless the documents hold a newer {@code updatedAt}. The plain update-by-query replaces
   * owners only where the first one is marked inherited, as its script does.
   */
  private static final class ColumnOwners {
    private final String tableId;
    private List<EntityReference> owners;
    private boolean cascadeWroteOwners;

    private ColumnOwners(final String tableId, final EntityReference owner) {
      this.tableId = tableId;
      this.owners = List.of(owner);
    }

    @SuppressWarnings("unchecked")
    static ColumnOwners of(
        final SearchClient client, final UUID tableId, final EntityReference owner)
        throws IOException {
      final ColumnOwners document = new ColumnOwners(tableId.toString(), owner);
      doAnswer(
              invocation -> {
                final Pair<String, Map<String, Object>> update = invocation.getArgument(3);
                if (!update.getValue().containsKey("children")) {
                  throw new IOException("conflicts left after retries");
                }
                document.pageWrite(update.getValue());
                return null;
              })
          .when(client)
          .updateChildren(anyList(), eq(TABLE_ID_FIELD), anyList(), any(Pair.class));
      doAnswer(
              invocation -> {
                final List<String> targets = invocation.getArgument(0);
                final Pair<String, Map<String, Object>> update = invocation.getArgument(2);
                if (targets.contains("cluster_" + Entity.TABLE_COLUMN)
                    && update.getKey().contains("ctx._source.owners")) {
                  document.cascadeWrite(update.getValue());
                }
                return null;
              })
          .when(client)
          .updateChildrenInBackground(anyList(), any(Pair.class), any(Pair.class));
      return document;
    }

    private void pageWrite(final Map<String, Object> params) {
      final JsonNode child = JsonUtils.valueToTree(params.get("children")).path(tableId);
      if (child.path(UPDATED_AT).asLong() >= COLUMNS_INDEXED) {
        owners =
            JsonUtils.readOrConvertValues(
                child.path("fields").path(Entity.FIELD_OWNERS), EntityReference.class);
      }
    }

    private void cascadeWrite(final Map<String, Object> params) {
      cascadeWroteOwners = true;
      if ((owners.isEmpty() || Boolean.TRUE.equals(owners.getFirst().getInherited()))
          && params.containsKey("updatedOwners")) {
        owners = JsonUtils.readOrConvertValues(params.get("updatedOwners"), EntityReference.class);
      }
    }

    List<String> ownerIds() {
      return owners.stream().map(owner -> owner.getId().toString()).toList();
    }

    boolean cascadeWroteOwners() {
      return cascadeWroteOwners;
    }
  }

  private static EntityReference user(final String name) {
    return new EntityReference().withId(UUID.randomUUID()).withType(Entity.USER).withName(name);
  }

  /** A write the engine applies while another is between its read and its write. */
  @FunctionalInterface
  private interface Interleaved {
    void write() throws Exception;
  }

  /**
   * The column documents of one table as the engine keeps them, with a version that every write
   * moves. The table's own write reads them, lets the {@code interleaved} write run once, and then
   * writes: in the background it skips them when their version moved (conflicts=proceed), as a
   * reconciled write it retries and writes, unless its script holds back a write that is older than
   * the document (it mentions the document's {@code updatedAt} and sets {@code ctx.op = 'noop'}). A
   * reconcile page writes its read unless the documents hold a newer {@code updatedAt}, and, like
   * the page's script, leaves their {@code updatedAt} alone.
   */
  private static final class ColumnDocument {
    private final String tableId;
    private final Interleaved interleaved;
    private List<String> ownerIds = List.of();
    private long updatedAt = COLUMNS_INDEXED;
    private int version;
    private boolean interleavedRan;
    private boolean pageWrote;

    private ColumnDocument(final String tableId, final Interleaved interleaved) {
      this.tableId = tableId;
      this.interleaved = interleaved;
    }

    @SuppressWarnings("unchecked")
    static ColumnDocument of(
        final SearchClient client, final UUID tableId, final Interleaved interleaved)
        throws IOException {
      final ColumnDocument document = new ColumnDocument(tableId.toString(), interleaved);
      doAnswer(
              invocation -> {
                document.tableWrite(invocation.getArgument(2), false);
                return null;
              })
          .when(client)
          .updateChildren(anyList(), any(Pair.class), any(Pair.class));
      doAnswer(
              invocation -> {
                final Pair<String, Map<String, Object>> update = invocation.getArgument(3);
                if (update.getValue().containsKey("children")) {
                  document.pageWrite(update.getValue());
                } else {
                  document.tableWrite(update, true);
                }
                return null;
              })
          .when(client)
          .updateChildren(anyList(), eq(TABLE_ID_FIELD), anyList(), any(Pair.class));
      return document;
    }

    private void tableWrite(
        final Pair<String, Map<String, Object>> update, final boolean retriesConflicts)
        throws Exception {
      final int read = version;
      if (!interleavedRan) {
        interleavedRan = true;
        interleaved.write();
      }
      final JsonNode fields = JsonUtils.valueToTree(update.getValue());
      final long writtenAt = fields.path(UPDATED_AT).asLong();
      final boolean holdsBackOlder =
          update.getKey().contains("ctx._source.updatedAt")
              && update.getKey().contains("ctx.op = 'noop'");
      if ((retriesConflicts || version == read) && !(holdsBackOlder && updatedAt > writtenAt)) {
        write(fields.path(Entity.FIELD_OWNERS), writtenAt);
      }
    }

    private void pageWrite(final Map<String, Object> params) {
      final JsonNode child = JsonUtils.valueToTree(params.get("children")).path(tableId);
      final long readAt = child.path(UPDATED_AT).asLong();
      if (child.has("fields") && updatedAt <= readAt) {
        pageWrote = true;
        write(child.path("fields").path(Entity.FIELD_OWNERS), updatedAt);
      }
    }

    private void write(final JsonNode owners, final long writtenAt) {
      final List<String> written = new ArrayList<>();
      owners.forEach(owner -> written.add(owner.path("id").asText()));
      ownerIds = written;
      updatedAt = writtenAt;
      version++;
    }

    List<String> ownerIds() {
      return ownerIds;
    }

    boolean pageWrote() {
      return pageWrote;
    }
  }

  /** A bulk write of many tables, each with test cases, takes one queue slot. */
  @Test
  void aBulkUpdateOfManyTablesTakesOneQueueSlot() throws Exception {
    when(searchClient.getSearchType())
        .thenReturn(ElasticSearchConfiguration.SearchType.ELASTICSEARCH);
    final List<Runnable> queued = queuedReconciles();
    final ChangeDescription ownerAdded = ownersAdded();
    final List<EntityInterface<?>> tables = new ArrayList<>();
    for (int i = 0; i < 50; i++) {
      final EntityInterface<?> table = mockEntity(Entity.TABLE, UUID.randomUUID(), "t" + i);
      when(table.getChangeDescription()).thenReturn(ownerAdded);
      tables.add(table);
    }
    when(Entity.getEntityRepository(Entity.TEST_CASE)
            .getDao()
            .listDescendantsAfter(anyString(), nullable(String.class), anyInt(), eq(true)))
        .thenReturn(List.of(new EntityDAO.EntityIdFqnPair(UUID.randomUUID(), "case", "h.case")));

    try (MockedConstruction<ElasticSearchBulkSink> ignored =
        mockConstruction(
            ElasticSearchBulkSink.class,
            (bulkSink, context) -> {
              when(bulkSink.flushAndAwait(60)).thenReturn(true);
              when(bulkSink.getStats()).thenReturn(new StepStats().withFailedRecords(0));
            })) {
      repository.updateEntitiesIndex(tables);
    }

    assertEquals(1, queued.size());
  }

  @Test
  void aBulkUpdateWhosePropagationFailsIsQueuedForRetry() throws Exception {
    when(searchClient.getSearchType())
        .thenReturn(ElasticSearchConfiguration.SearchType.ELASTICSEARCH);
    final EntityInterface<?> service =
        mockEntity(Entity.DATABASE_SERVICE, UUID.randomUUID(), "service");
    final ChangeDescription displayNameChange =
        changeDescription(
            List.of(),
            List.of(
                new FieldChange()
                    .withName(Entity.FIELD_DISPLAY_NAME)
                    .withOldValue("Old Service")
                    .withNewValue("New Service")),
            List.of());
    when(service.getChangeDescription()).thenReturn(displayNameChange);
    final IOException engineDown = new IOException("engine down");
    when(searchClient.updateChildrenInBackground(any(List.class), any(Pair.class), any(Pair.class)))
        .thenThrow(engineDown);

    try (MockedStatic<SearchIndexRetryQueue> retryQueue = mockStatic(SearchIndexRetryQueue.class);
        MockedConstruction<ElasticSearchBulkSink> ignored =
            mockConstruction(
                ElasticSearchBulkSink.class,
                (bulkSink, context) -> {
                  when(bulkSink.flushAndAwait(60)).thenReturn(true);
                  when(bulkSink.getStats()).thenReturn(new StepStats().withFailedRecords(0));
                })) {
      repository.updateEntitiesIndex(List.of(service));

      retryQueue.verify(
          () ->
              SearchIndexRetryQueue.enqueueWithPropagation(
                  service, displayNameChange, "propagateEntitiesAfterBulkFlush", engineDown));
    }
  }

  @Test
  void inheritedFieldChangesSimpleValueBindsValueAsParamAndTerminatesStatements() throws Exception {
    EntityInterface<?> tagEntity = mockEntity(Entity.TAG, UUID.randomUUID(), "PII.Sensitive");

    String renamedTag = "O'Brien's Tag";
    String certification = "Gold's";
    ChangeDescription changeDescription =
        changeDescription(
            List.of(),
            List.of(
                new FieldChange().withName("name").withNewValue(renamedTag),
                new FieldChange().withName("certification").withNewValue(certification)),
            List.of());

    Pair<String, Map<String, Object>> updates =
        invokeGetInheritedFieldChanges(changeDescription, tagEntity);

    String script = updates.getLeft();

    assertTrue(
        script.contains("ctx._source.put('name', params.name);"),
        "SIMPLE_VALUE must bind the value as a param and terminate the statement");
    assertTrue(
        script.contains("ctx._source.put('certification', params.certification);"),
        "Each propagated SIMPLE_VALUE field must produce its own terminated statement");
    assertFalse(
        script.contains(renamedTag) || script.contains(certification),
        "Raw values must not be inlined into the Painless source (would break compilation)");
    assertEquals(renamedTag, updates.getRight().get("name"));
    assertEquals(certification, updates.getRight().get("certification"));
  }

  @Test
  @SuppressWarnings("unchecked")
  void inheritedFieldChangesAddTagsMarksThemAsDerived() throws Exception {
    EntityInterface<?> tableEntity = mockEntity(Entity.TABLE, UUID.randomUUID(), "orders");

    TagLabel tag1 =
        new TagLabel()
            .withTagFQN("PII.Sensitive")
            .withLabelType(TagLabel.LabelType.MANUAL)
            .withState(TagLabel.State.CONFIRMED);
    TagLabel tag2 =
        new TagLabel()
            .withTagFQN("Tier.Tier1")
            .withLabelType(TagLabel.LabelType.MANUAL)
            .withState(TagLabel.State.CONFIRMED);
    String tagsJson = JsonUtils.pojoToJson(List.of(tag1, tag2));

    ChangeDescription changeDescription =
        changeDescription(
            List.of(new FieldChange().withName("tags").withNewValue(tagsJson)),
            List.of(),
            List.of());

    Pair<String, Map<String, Object>> updates =
        invokeGetInheritedFieldChanges(changeDescription, tableEntity);

    String script = updates.getLeft();
    Map<String, Object> data = updates.getRight();

    assertTrue(script.contains("ctx._source.tags"));
    assertTrue(script.contains("params.tagAdded"));
    assertNotNull(data.get("tagAdded"));
    List<TagLabel> addedTags = (List<TagLabel>) data.get("tagAdded");
    assertEquals(2, addedTags.size());
    assertTrue(addedTags.stream().allMatch(t -> t.getLabelType() == TagLabel.LabelType.DERIVED));
    assertEquals("PII.Sensitive", addedTags.get(0).getTagFQN());
    assertEquals("Tier.Tier1", addedTags.get(1).getTagFQN());
  }

  /**
   * A change description can carry the labels as TagLabel objects rather than the JSON string a
   * PATCH records. This pins that shape down: the script and params must come out the same either
   * way.
   */
  @Test
  @SuppressWarnings("unchecked")
  void inheritedFieldChangesAcceptTagLabelObjectsNotJustJsonStrings() throws Exception {
    EntityInterface<?> tableEntity = mockEntity(Entity.TABLE, UUID.randomUUID(), "orders");

    TagLabel tag =
        new TagLabel()
            .withTagFQN("g.term")
            .withSource(TagLabel.TagSource.GLOSSARY)
            .withLabelType(TagLabel.LabelType.DERIVED);

    ChangeDescription changeDescription =
        changeDescription(
            List.of(),
            List.of(),
            List.of(new FieldChange().withName("tags").withOldValue(List.of(tag))));

    Pair<String, Map<String, Object>> updates =
        invokeGetInheritedFieldChanges(changeDescription, tableEntity);

    assertTrue(
        updates.getLeft().contains("params.tagDeleted"),
        () -> "delete script not generated: " + updates.getLeft());
    List<TagLabel> deletedTags = (List<TagLabel>) updates.getRight().get("tagDeleted");
    assertNotNull(deletedTags, "tagDeleted params missing");
    assertEquals(1, deletedTags.size(), "the label list must survive conversion");
    assertEquals("g.term", deletedTags.getFirst().getTagFQN());
  }

  @Test
  @SuppressWarnings("unchecked")
  void inheritedFieldChangesDeleteTagsMarksThemAsDerived() throws Exception {
    EntityInterface<?> tableEntity = mockEntity(Entity.TABLE, UUID.randomUUID(), "orders");

    TagLabel tag =
        new TagLabel()
            .withTagFQN("PII.Sensitive")
            .withLabelType(TagLabel.LabelType.MANUAL)
            .withState(TagLabel.State.CONFIRMED);
    String tagsJson = JsonUtils.pojoToJson(List.of(tag));

    ChangeDescription changeDescription =
        changeDescription(
            List.of(),
            List.of(),
            List.of(new FieldChange().withName("tags").withOldValue(tagsJson)));

    Pair<String, Map<String, Object>> updates =
        invokeGetInheritedFieldChanges(changeDescription, tableEntity);

    String script = updates.getLeft();
    Map<String, Object> data = updates.getRight();

    assertTrue(script.contains("params.tagDeleted"));
    assertTrue(script.contains("ctx._source.tags"));
    assertNotNull(data.get("tagDeleted"));
    List<TagLabel> deletedTags = (List<TagLabel>) data.get("tagDeleted");
    assertEquals(1, deletedTags.size());
    assertEquals(TagLabel.LabelType.DERIVED, deletedTags.get(0).getLabelType());
    assertEquals("PII.Sensitive", deletedTags.get(0).getTagFQN());
  }

  @Test
  @SuppressWarnings("unchecked")
  void inheritedFieldChangesUpdateTagsPopulatesBothAddedAndDeleted() throws Exception {
    EntityInterface<?> tableEntity = mockEntity(Entity.TABLE, UUID.randomUUID(), "orders");

    TagLabel oldTag =
        new TagLabel()
            .withTagFQN("PII.Sensitive")
            .withLabelType(TagLabel.LabelType.MANUAL)
            .withState(TagLabel.State.CONFIRMED);
    TagLabel newTag =
        new TagLabel()
            .withTagFQN("PII.NonSensitive")
            .withLabelType(TagLabel.LabelType.MANUAL)
            .withState(TagLabel.State.CONFIRMED);
    String oldJson = JsonUtils.pojoToJson(List.of(oldTag));
    String newJson = JsonUtils.pojoToJson(List.of(newTag));

    ChangeDescription changeDescription =
        changeDescription(
            List.of(),
            List.of(new FieldChange().withName("tags").withOldValue(oldJson).withNewValue(newJson)),
            List.of());

    Pair<String, Map<String, Object>> updates =
        invokeGetInheritedFieldChanges(changeDescription, tableEntity);

    String script = updates.getLeft();
    Map<String, Object> data = updates.getRight();

    assertTrue(script.contains("params.tagAdded"));
    assertTrue(script.contains("params.tagDeleted"));

    List<TagLabel> addedTags = (List<TagLabel>) data.get("tagAdded");
    List<TagLabel> deletedTags = (List<TagLabel>) data.get("tagDeleted");

    assertEquals(1, addedTags.size());
    assertEquals("PII.NonSensitive", addedTags.get(0).getTagFQN());
    assertEquals(TagLabel.LabelType.DERIVED, addedTags.get(0).getLabelType());

    assertEquals(1, deletedTags.size());
    assertEquals("PII.Sensitive", deletedTags.get(0).getTagFQN());
    assertEquals(TagLabel.LabelType.DERIVED, deletedTags.get(0).getLabelType());
  }

  @Test
  void inheritedFieldChangesIgnoreTagsForEntityWithoutTagDescriptor() throws Exception {
    EntityInterface<?> domainEntity = mockEntity(Entity.DOMAIN, UUID.randomUUID(), "engineering");

    TagLabel tag =
        new TagLabel()
            .withTagFQN("PII.Sensitive")
            .withLabelType(TagLabel.LabelType.MANUAL)
            .withState(TagLabel.State.CONFIRMED);
    String tagsJson = JsonUtils.pojoToJson(List.of(tag));

    ChangeDescription changeDescription =
        changeDescription(
            List.of(new FieldChange().withName("tags").withNewValue(tagsJson)),
            List.of(),
            List.of());

    Pair<String, Map<String, Object>> updates =
        invokeGetInheritedFieldChanges(changeDescription, domainEntity);

    assertFalse(updates.getLeft().contains("tagAdded"));
    assertNull(updates.getRight().get("tagAdded"));
  }

  @Test
  void inheritedFieldChangesTagAddScriptContainsDedupAndSortLogic() throws Exception {
    EntityInterface<?> tableEntity = mockEntity(Entity.TABLE, UUID.randomUUID(), "orders");

    TagLabel tag =
        new TagLabel()
            .withTagFQN("PII.Sensitive")
            .withLabelType(TagLabel.LabelType.MANUAL)
            .withState(TagLabel.State.CONFIRMED);
    String tagsJson = JsonUtils.pojoToJson(List.of(tag));

    ChangeDescription changeDescription =
        changeDescription(
            List.of(new FieldChange().withName("tags").withNewValue(tagsJson)),
            List.of(),
            List.of());

    Pair<String, Map<String, Object>> updates =
        invokeGetInheritedFieldChanges(changeDescription, tableEntity);

    String script = updates.getLeft();
    assertTrue(script.contains("equalsIgnoreCase"), "Script should deduplicate by tagFQN");
    assertTrue(script.contains("Collections.sort"), "Script should sort tags after adding");
  }

  @Test
  void inheritedFieldChangesTagDeleteScriptRemovesByFqn() throws Exception {
    EntityInterface<?> tableEntity = mockEntity(Entity.TABLE, UUID.randomUUID(), "orders");

    TagLabel tag =
        new TagLabel()
            .withTagFQN("PII.Sensitive")
            .withLabelType(TagLabel.LabelType.MANUAL)
            .withState(TagLabel.State.CONFIRMED);
    String tagsJson = JsonUtils.pojoToJson(List.of(tag));

    ChangeDescription changeDescription =
        changeDescription(
            List.of(),
            List.of(),
            List.of(new FieldChange().withName("tags").withOldValue(tagsJson)));

    Pair<String, Map<String, Object>> updates =
        invokeGetInheritedFieldChanges(changeDescription, tableEntity);

    String script = updates.getLeft();
    assertTrue(script.contains("equalsIgnoreCase"), "Delete script should match by tagFQN");
    assertTrue(
        script.contains("existingTag.labelType"),
        "Delete script should only remove the cascade's DERIVED copies");
    assertTrue(script.contains(TagLabel.LabelType.DERIVED.value()));
    assertFalse(
        script.contains(TagLabel.LabelType.PROPAGATED.value()),
        "a lineage-propagated label belongs to the child and must not be removed");
    assertTrue(script.contains("ctx._source.tags.remove(i)"), "Script should remove matched tags");
    assertFalse(
        script.contains("Collections.sort"), "Delete-only script should not sort (no additions)");
  }

  @Test
  @SuppressWarnings("unchecked")
  void inheritedFieldChangesTagAddWithEmptyListProducesEmptyData() throws Exception {
    EntityInterface<?> tableEntity = mockEntity(Entity.TABLE, UUID.randomUUID(), "orders");

    String emptyTagsJson = JsonUtils.pojoToJson(List.of());

    ChangeDescription changeDescription =
        changeDescription(
            List.of(new FieldChange().withName("tags").withNewValue(emptyTagsJson)),
            List.of(),
            List.of());

    Pair<String, Map<String, Object>> updates =
        invokeGetInheritedFieldChanges(changeDescription, tableEntity);

    assertNotNull(updates.getRight().get("tagAdded"));
    List<TagLabel> addedTags = (List<TagLabel>) updates.getRight().get("tagAdded");
    assertTrue(addedTags.isEmpty());
  }

  @Test
  @SuppressWarnings("unchecked")
  void inheritedFieldChangesAddDataProductsOnTableMarksInherited() throws Exception {
    EntityInterface<?> tableEntity = mockEntity(Entity.TABLE, UUID.randomUUID(), "orders");
    UUID dpId = UUID.randomUUID();
    when(tableEntity.getDataProducts())
        .thenReturn(
            List.of(
                new EntityReference().withId(dpId).withType(Entity.DATA_PRODUCT).withName("dp1")));

    ChangeDescription changeDescription =
        changeDescription(
            List.of(new FieldChange().withName(Entity.FIELD_DATA_PRODUCTS).withNewValue("[]")),
            List.of(),
            List.of());

    Pair<String, Map<String, Object>> updates =
        invokeGetInheritedFieldChanges(changeDescription, tableEntity);

    String script = updates.getLeft();
    Map<String, Object> data = updates.getRight();

    assertTrue(script.contains("updatedDataProducts"));
    assertNotNull(data.get("updatedDataProducts"));
    List<EntityReference> refs = (List<EntityReference>) data.get("updatedDataProducts");
    assertEquals(1, refs.size());
    assertTrue(refs.stream().allMatch(EntityReference::getInherited));
    assertEquals(dpId, refs.get(0).getId());
  }

  @Test
  @SuppressWarnings("unchecked")
  void inheritedFieldChangesDeleteDataProductsOnTable() throws Exception {
    EntityInterface<?> tableEntity = mockEntity(Entity.TABLE, UUID.randomUUID(), "orders");
    UUID dpId = UUID.randomUUID();
    when(tableEntity.getDataProducts())
        .thenReturn(
            List.of(
                new EntityReference().withId(dpId).withType(Entity.DATA_PRODUCT).withName("dp1")));

    ChangeDescription changeDescription =
        changeDescription(
            List.of(),
            List.of(),
            List.of(new FieldChange().withName(Entity.FIELD_DATA_PRODUCTS).withOldValue("[]")));

    Pair<String, Map<String, Object>> updates =
        invokeGetInheritedFieldChanges(changeDescription, tableEntity);

    String script = updates.getLeft();
    Map<String, Object> data = updates.getRight();

    assertTrue(script.contains("removedDataProducts"));
    assertNotNull(data.get("removedDataProducts"));
    List<EntityReference> refs = (List<EntityReference>) data.get("removedDataProducts");
    assertEquals(1, refs.size());
    assertTrue(refs.stream().allMatch(EntityReference::getInherited));
  }

  @Test
  @SuppressWarnings("unchecked")
  void inheritedFieldChangesUpdateDataProductsOnTable() throws Exception {
    EntityInterface<?> tableEntity = mockEntity(Entity.TABLE, UUID.randomUUID(), "orders");
    UUID dpId = UUID.randomUUID();
    when(tableEntity.getDataProducts())
        .thenReturn(
            List.of(
                new EntityReference().withId(dpId).withType(Entity.DATA_PRODUCT).withName("dp1")));

    ChangeDescription changeDescription =
        changeDescription(
            List.of(),
            List.of(new FieldChange().withName(Entity.FIELD_DATA_PRODUCTS).withNewValue("[]")),
            List.of());

    Pair<String, Map<String, Object>> updates =
        invokeGetInheritedFieldChanges(changeDescription, tableEntity);

    String script = updates.getLeft();
    Map<String, Object> data = updates.getRight();

    assertTrue(script.contains("updatedDataProducts"));
    assertNotNull(data.get("updatedDataProducts"));
    List<EntityReference> refs = (List<EntityReference>) data.get("updatedDataProducts");
    assertEquals(1, refs.size());
    assertTrue(refs.stream().allMatch(EntityReference::getInherited));
  }

  @Test
  void inheritedFieldChangesAddRawReplaceTestSuites() throws Exception {
    EntityInterface<?> tableEntity = mockEntity(Entity.TABLE, UUID.randomUUID(), "orders");

    ChangeDescription changeDescription =
        changeDescription(
            List.of(
                new FieldChange()
                    .withName(Entity.FIELD_TEST_SUITES)
                    .withNewValue(List.of("suite1", "suite2"))),
            List.of(),
            List.of());

    Pair<String, Map<String, Object>> updates =
        invokeGetInheritedFieldChanges(changeDescription, tableEntity);

    assertTrue(updates.getLeft().contains("ctx._source.testSuites = params.testSuites"));
    assertEquals(List.of("suite1", "suite2"), updates.getRight().get(Entity.FIELD_TEST_SUITES));
  }

  @Test
  void inheritedFieldChangesDeleteRawReplaceTestSuites() throws Exception {
    EntityInterface<?> tableEntity = mockEntity(Entity.TABLE, UUID.randomUUID(), "orders");

    ChangeDescription changeDescription =
        changeDescription(
            List.of(),
            List.of(),
            List.of(
                new FieldChange()
                    .withName(Entity.FIELD_TEST_SUITES)
                    .withOldValue(List.of("suite1", "suite2"))));

    Pair<String, Map<String, Object>> updates =
        invokeGetInheritedFieldChanges(changeDescription, tableEntity);

    assertTrue(updates.getLeft().contains("ctx._source.testSuites = params.testSuites"));
    assertEquals(List.of("suite1", "suite2"), updates.getRight().get(Entity.FIELD_TEST_SUITES));
  }

  @Test
  void inheritedFieldChangesDeleteNestedFieldDisplayName() throws Exception {
    EntityInterface<?> serviceEntity =
        mockEntity(Entity.DATABASE_SERVICE, UUID.randomUUID(), "svc");

    ChangeDescription changeDescription =
        changeDescription(
            List.of(),
            List.of(),
            List.of(
                new FieldChange().withName(Entity.FIELD_DISPLAY_NAME).withOldValue("Old Name")));

    Pair<String, Map<String, Object>> updates =
        invokeGetInheritedFieldChanges(changeDescription, serviceEntity);

    assertEquals(
        "String propagatedFieldsBefore = [ctx._source.get('service')].toString(); "
            + "ctx._source.service.displayName = params.displayName;  "
            + "if ([ctx._source.get('service')].toString().equals(propagatedFieldsBefore)) "
            + "{ ctx.op = 'noop'; }",
        updates.getLeft().strip());
    assertEquals("svc", updates.getRight().get(Entity.FIELD_DISPLAY_NAME));
  }

  @Test
  void inheritedFieldChangesEntityReferenceListUpdateMarksInherited() throws Exception {
    EntityInterface<?> tableEntity = mockEntity(Entity.TABLE, UUID.randomUUID(), "orders");
    UUID ownerId = UUID.randomUUID();
    when(tableEntity.getOwners())
        .thenReturn(
            List.of(new EntityReference().withId(ownerId).withType(Entity.USER).withName("user1")));

    ChangeDescription changeDescription =
        changeDescription(
            List.of(),
            List.of(new FieldChange().withName(Entity.FIELD_OWNERS).withNewValue("[]")),
            List.of());

    Pair<String, Map<String, Object>> updates =
        invokeGetInheritedFieldChanges(changeDescription, tableEntity);

    assertTrue(updates.getLeft().contains("updatedOwners"));
    @SuppressWarnings("unchecked")
    List<EntityReference> refs = (List<EntityReference>) updates.getRight().get("updatedOwners");
    assertNotNull(refs);
    assertEquals(1, refs.size());
    assertTrue(refs.stream().allMatch(EntityReference::getInherited));
  }

  @Test
  void inheritedFieldChangesUnknownFieldReturnsEmptyRefList() throws Exception {
    EntityInterface<?> tableEntity = mockEntity(Entity.TABLE, UUID.randomUUID(), "orders");
    when(tableEntity.getDataProducts()).thenReturn(null);

    ChangeDescription changeDescription =
        changeDescription(
            List.of(new FieldChange().withName(Entity.FIELD_DATA_PRODUCTS).withNewValue("[]")),
            List.of(),
            List.of());

    Pair<String, Map<String, Object>> updates =
        invokeGetInheritedFieldChanges(changeDescription, tableEntity);

    assertTrue(updates.getLeft().contains("updatedDataProducts"));
    @SuppressWarnings("unchecked")
    List<EntityReference> refs =
        (List<EntityReference>) updates.getRight().get("updatedDataProducts");
    assertNotNull(refs);
    assertTrue(refs.isEmpty(), "Null dataProducts should resolve to empty list");
  }

  @Test
  void getScriptWithParamsBuildsFollowerDescriptionAndReducedQueryDomainUpdates() {
    EntityInterface<?> queryEntity = mockEntity(Entity.QUERY, UUID.randomUUID(), "daily_query");
    EntityReference queryDomain =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType(Entity.DOMAIN)
            .withName("analytics")
            .withDisplayName("Analytics")
            .withFullyQualifiedName("analytics")
            .withDescription("Analytics domain")
            .withDeleted(false)
            .withInherited(true)
            .withHref(URI.create("http://localhost/api/v1/domains/analytics"));
    when(queryEntity.getUpdatedAt()).thenReturn(1234L);
    when(queryEntity.getDescription()).thenReturn("Updated query description");
    when(queryEntity.getDomains()).thenReturn(List.of(queryDomain));
    EntityReference follower = new EntityReference().withId(UUID.randomUUID());

    Map<String, Object> params = new HashMap<>();
    ChangeDescription changeDescription =
        changeDescription(
            List.of(
                new FieldChange().withName(Entity.FIELD_FOLLOWERS).withNewValue(List.of(follower)),
                new FieldChange().withName(Entity.FIELD_DESCRIPTION).withNewValue("ignored")),
            List.of(
                new FieldChange()
                    .withName(Entity.FIELD_USAGE_SUMMARY)
                    .withNewValue(new UsageDetails()),
                new FieldChange()
                    .withName("queryUsedIn")
                    .withNewValue(List.of(Map.of("name", "dashboard")))),
            List.of());

    String script = repository.getScriptWithParams(queryEntity, params, changeDescription);

    assertTrue(script.contains("ctx._source.updatedAt=params.updatedAt;"));
    assertTrue(script.contains("ctx._source.followers.removeAll(params.removedFollowers);"));
    assertTrue(script.contains("ctx._source.description = params.description;"));
    assertTrue(script.contains("ctx._source.usageSummary = params.usageSummary;"));
    assertTrue(script.contains("ctx._source.queryUsedIn = params.queryUsedIn;"));
    assertTrue(script.contains("ctx._source.domains = params.domains;"));
    assertEquals(1234L, params.get("updatedAt"));
    assertEquals("Updated query description", params.get(Entity.FIELD_DESCRIPTION));
    assertEquals(List.of(follower.getId().toString()), params.get("addedFollowers"));
    assertEquals(List.of(), params.get("removedFollowers"));
    assertNotNull(params.get(Entity.FIELD_USAGE_SUMMARY));
    assertEquals(List.of(Map.of("name", "dashboard")), params.get("queryUsedIn"));
    assertEquals(
        List.of(
            Map.of(
                "id", queryDomain.getId().toString(),
                "type", Entity.DOMAIN,
                "name", "analytics",
                "displayName", "Analytics",
                "fullyQualifiedName", "analytics",
                "description", "Analytics domain",
                "deleted", false)),
        params.get(Entity.FIELD_DOMAINS));
  }

  @Test
  void requiresPropagationRecognizesGlossaryTagCertificationPageAndRelationshipChanges()
      throws Exception {
    EntityInterface<?> glossaryTerm =
        mockEntity(Entity.GLOSSARY_TERM, UUID.randomUUID(), "Revenue");
    EntityInterface<?> page = mockEntity(Entity.PAGE, UUID.randomUUID(), "docs");
    EntityInterface<?> table = mockEntity(Entity.TABLE, UUID.randomUUID(), "orders");
    Tag certificationTag = mock(Tag.class);
    EntityReference tagReference =
        new EntityReference().withId(UUID.randomUUID()).withType(Entity.TAG).withName("Gold");
    when(certificationTag.getEntityReference()).thenReturn(tagReference);
    when(certificationTag.getId()).thenReturn(tagReference.getId());
    when(certificationTag.getCertification()).thenReturn(new AssetCertification());

    assertTrue(
        invokeRequiresPropagation(
            changeDescription(
                List.of(
                    new FieldChange()
                        .withName(Entity.FIELD_TAGS)
                        .withNewValue(
                            JsonUtils.pojoToJson(
                                List.of(new TagLabel().withTagFQN("Glossary.Revenue"))))),
                List.of(),
                List.of()),
            Entity.GLOSSARY_TERM,
            glossaryTerm));
    assertFalse(
        invokeRequiresPropagation(
            changeDescription(
                List.of(),
                List.of(new FieldChange().withName("parent").withNewValue("{}")),
                List.of()),
            Entity.PAGE,
            page));
    assertFalse(
        invokeRequiresPropagation(
            changeDescription(
                List.of(
                    new FieldChange().withName("upstreamEntityRelationship").withNewValue("{}")),
                List.of(),
                List.of()),
            Entity.TABLE,
            table));
    assertTrue(
        invokeRequiresPropagation(
            changeDescription(
                List.of(),
                List.of(
                    new FieldChange()
                        .withName("certification")
                        .withOldValue("{}")
                        .withNewValue("{}")),
                List.of()),
            Entity.TAG,
            certificationTag));
    assertFalse(invokeRequiresPropagation(null, Entity.TABLE, table));
  }

  @Test
  void requiresPropagationReturnsTrueForInheritableFieldAdded() throws Exception {
    EntityInterface<?> table = mockEntity(Entity.TABLE, UUID.randomUUID(), "orders");
    assertTrue(
        invokeRequiresPropagation(
            changeDescription(
                List.of(new FieldChange().withName("owners").withNewValue("[]")),
                List.of(),
                List.of()),
            Entity.TABLE,
            table));
  }

  @Test
  void requiresPropagationReturnsTrueForInheritableFieldUpdated() throws Exception {
    EntityInterface<?> table = mockEntity(Entity.TABLE, UUID.randomUUID(), "orders");
    assertTrue(
        invokeRequiresPropagation(
            changeDescription(
                List.of(),
                List.of(
                    new FieldChange().withName("domains").withOldValue("{}").withNewValue("{}")),
                List.of()),
            Entity.TABLE,
            table));
  }

  @Test
  void requiresPropagationReturnsTrueForInheritableFieldDeleted() throws Exception {
    EntityInterface<?> table = mockEntity(Entity.TABLE, UUID.randomUUID(), "orders");
    assertTrue(
        invokeRequiresPropagation(
            changeDescription(
                List.of(),
                List.of(),
                List.of(new FieldChange().withName("followers").withOldValue("[]"))),
            Entity.TABLE,
            table));
  }

  @Test
  void requiresPropagationReturnsFalseForNonInheritableField() throws Exception {
    EntityInterface<?> table = mockEntity(Entity.TABLE, UUID.randomUUID(), "orders");
    assertFalse(
        invokeRequiresPropagation(
            changeDescription(
                List.of(),
                List.of(
                    new FieldChange()
                        .withName("description")
                        .withOldValue("old")
                        .withNewValue("new")),
                List.of()),
            Entity.TABLE,
            table));
  }

  @Test
  void requiresPropagationReturnsFalseForGlossaryTermNameChangeNotInDescriptors() throws Exception {
    EntityInterface<?> glossaryTerm =
        mockEntity(Entity.GLOSSARY_TERM, UUID.randomUUID(), "Revenue");
    assertFalse(
        invokeRequiresPropagation(
            changeDescription(
                List.of(),
                List.of(
                    new FieldChange()
                        .withName("name")
                        .withOldValue("Revenue")
                        .withNewValue("Income")),
                List.of()),
            Entity.GLOSSARY_TERM,
            glossaryTerm));
  }

  @Test
  void requiresPropagationReturnsTrueForGlossaryTermTagDeleted() throws Exception {
    EntityInterface<?> glossaryTerm =
        mockEntity(Entity.GLOSSARY_TERM, UUID.randomUUID(), "Revenue");
    assertTrue(
        invokeRequiresPropagation(
            changeDescription(
                List.of(),
                List.of(),
                List.of(
                    new FieldChange()
                        .withName(Entity.FIELD_TAGS)
                        .withOldValue(
                            JsonUtils.pojoToJson(
                                List.of(new TagLabel().withTagFQN("PII.Sensitive")))))),
            Entity.GLOSSARY_TERM,
            glossaryTerm));
  }

  @Test
  void requiresPropagationReturnsTrueForTagNameChange() throws Exception {
    Tag tag = mock(Tag.class);
    EntityReference tagRef =
        new EntityReference().withId(UUID.randomUUID()).withType(Entity.TAG).withName("PII");
    when(tag.getEntityReference()).thenReturn(tagRef);
    when(tag.getId()).thenReturn(tagRef.getId());
    when(tag.getCertification()).thenReturn(null);
    assertTrue(
        invokeRequiresPropagation(
            changeDescription(
                List.of(),
                List.of(
                    new FieldChange()
                        .withName("name")
                        .withOldValue("PII")
                        .withNewValue("PersonalData")),
                List.of()),
            Entity.TAG,
            tag));
  }

  @Test
  void requiresPropagationReturnsTrueForTagCertificationUpdateEvenWhenCertificationIsNull()
      throws Exception {
    Tag tag = mock(Tag.class);
    EntityReference tagRef =
        new EntityReference().withId(UUID.randomUUID()).withType(Entity.TAG).withName("Bronze");
    when(tag.getEntityReference()).thenReturn(tagRef);
    when(tag.getId()).thenReturn(tagRef.getId());
    when(tag.getCertification()).thenReturn(null);
    assertTrue(
        invokeRequiresPropagation(
            changeDescription(
                List.of(),
                List.of(
                    new FieldChange()
                        .withName("certification")
                        .withOldValue("{}")
                        .withNewValue("{}")),
                List.of()),
            Entity.TAG,
            tag));
  }

  @Test
  void requiresPropagationReturnsTrueForTableCertificationUpdate() throws Exception {
    // Regression for issue #28229: a cert-only PATCH on a Table must open the propagation gate
    // so cascadeCertificationToChildren can push the new cert onto every denormalized child doc
    // (test_case, test_case_result, test_case_resolution_status, test_suite, column).
    EntityInterface<?> table = mockEntity(Entity.TABLE, UUID.randomUUID(), "orders");
    assertTrue(
        invokeRequiresPropagation(
            changeDescription(
                List.of(),
                List.of(
                    new FieldChange()
                        .withName("certification")
                        .withOldValue("{}")
                        .withNewValue("{}")),
                List.of()),
            Entity.TABLE,
            table));
  }

  @Test
  void requiresPropagationReturnsTrueForTableCertificationAdded() throws Exception {
    EntityInterface<?> table = mockEntity(Entity.TABLE, UUID.randomUUID(), "orders");
    assertTrue(
        invokeRequiresPropagation(
            changeDescription(
                List.of(new FieldChange().withName("certification").withNewValue("{}")),
                List.of(),
                List.of()),
            Entity.TABLE,
            table));
  }

  @Test
  void requiresPropagationReturnsTrueForTableCertificationRemoved() throws Exception {
    EntityInterface<?> table = mockEntity(Entity.TABLE, UUID.randomUUID(), "orders");
    assertTrue(
        invokeRequiresPropagation(
            changeDescription(
                List.of(),
                List.of(),
                List.of(new FieldChange().withName("certification").withOldValue("{}"))),
            Entity.TABLE,
            table));
  }

  @Test
  void requiresPropagationReturnsFalseForUpstreamEntityRelationshipNotInDescriptors()
      throws Exception {
    EntityInterface<?> table = mockEntity(Entity.TABLE, UUID.randomUUID(), "orders");
    assertFalse(
        invokeRequiresPropagation(
            changeDescription(
                List.of(),
                List.of(
                    new FieldChange()
                        .withName("upstreamEntityRelationship")
                        .withOldValue("{}")
                        .withNewValue("{}")),
                List.of()),
            Entity.TABLE,
            table));
  }

  @Test
  void requiresPropagationReturnsFalseForTagEntityWithTagFieldChangeNotInDescriptors()
      throws Exception {
    Tag tag = mock(Tag.class);
    EntityReference tagRef =
        new EntityReference().withId(UUID.randomUUID()).withType(Entity.TAG).withName("PII");
    when(tag.getEntityReference()).thenReturn(tagRef);
    when(tag.getId()).thenReturn(tagRef.getId());
    when(tag.getCertification()).thenReturn(null);
    assertFalse(
        invokeRequiresPropagation(
            changeDescription(
                List.of(
                    new FieldChange()
                        .withName(Entity.FIELD_TAGS)
                        .withNewValue(
                            JsonUtils.pojoToJson(
                                List.of(new TagLabel().withTagFQN("Classification.Tag"))))),
                List.of(),
                List.of()),
            Entity.TAG,
            tag));
  }

  @Test
  void requiresPropagationReturnsFalseForPageParentNotInDescriptors() throws Exception {
    EntityInterface<?> page = mockEntity(Entity.PAGE, UUID.randomUUID(), "docs");
    assertFalse(
        invokeRequiresPropagation(
            changeDescription(
                List.of(new FieldChange().withName("parent").withNewValue("{}")),
                List.of(),
                List.of()),
            Entity.PAGE,
            page));
  }

  @Test
  void propagateToRelatedEntitiesUsesClusteredPageIndexForParentChanges() {
    EntityInterface<?> page = mockEntity(Entity.PAGE, UUID.randomUUID(), "child");
    when(page.getFullyQualifiedName()).thenReturn("docs.parent.child");

    ChangeDescription changeDescription =
        changeDescription(
            List.of(new FieldChange().withName("parent")),
            List.of(
                new FieldChange()
                    .withName("parent")
                    .withOldValue(
                        JsonUtils.pojoToJson(
                            new EntityReference().withFullyQualifiedName("docs.old-parent")))),
            List.of(
                new FieldChange()
                    .withName("parent")
                    .withOldValue(
                        JsonUtils.pojoToJson(
                            new EntityReference().withFullyQualifiedName("docs.removed-parent")))));

    repository.propagateToRelatedEntities(Entity.PAGE, changeDescription, PAGE_MAPPING, page);

    verify(searchClient)
        .updateByFqnPrefix(
            "cluster_page_search_index",
            "child",
            "docs.parent.child",
            Entity.FIELD_FULLY_QUALIFIED_NAME);
    verify(searchClient)
        .updateByFqnPrefix(
            "cluster_page_search_index",
            "docs.old-parent.child",
            "docs.parent.child",
            Entity.FIELD_FULLY_QUALIFIED_NAME);
    verify(searchClient)
        .updateByFqnPrefix(
            "cluster_page_search_index",
            "docs.removed-parent.child",
            "child",
            Entity.FIELD_FULLY_QUALIFIED_NAME);
    verify(searchClient)
        .updateEntity(
            "cluster_page_search_index",
            page.getId().toString(),
            Map.of("field", "parent"),
            "ctx._source.remove(params.field)");
  }

  @Test
  @SuppressWarnings("unchecked")
  void propagateToRelatedEntitiesRelabelsGlossaryTermCopiesWithoutPrefixRewrite()
      throws IOException {
    EntityInterface<?> glossaryTerm = mockEntity(Entity.GLOSSARY_TERM, UUID.randomUUID(), "Income");
    when(glossaryTerm.getFullyQualifiedName()).thenReturn("BusinessGlossary.Income");
    when(glossaryTerm.getDisplayName()).thenReturn("Income Display");

    ChangeDescription changeDescription =
        changeDescription(
            List.of(),
            List.of(
                new FieldChange()
                    .withName(Entity.FIELD_NAME)
                    .withOldValue("Revenue")
                    .withNewValue("Income"),
                new FieldChange()
                    .withName(Entity.FIELD_DISPLAY_NAME)
                    .withOldValue("Revenue Display")
                    .withNewValue("Income Display")),
            List.of());

    repository.propagateToRelatedEntities(
        Entity.GLOSSARY_TERM, changeDescription, TABLE_MAPPING, glossaryTerm);

    // The term's updater rewrites the tag FQNs on assets; the prefix script that used to run here
    // also substring-replaced the assets' own FQNs.
    verify(searchClient, never()).updateByFqnPrefix(any(), any(), any(), any());
    ArgumentCaptor<Pair<String, Map<String, Object>>> update = ArgumentCaptor.forClass(Pair.class);
    verify(searchClient)
        .updateChildren(
            eq(List.of(GLOBAL_ALIAS)),
            eq(
                new org.apache.commons.lang3.tuple.ImmutablePair<>(
                    "tags.tagFQN", "BusinessGlossary.Income")),
            update.capture());
    assertEquals(
        Map.of(Entity.FIELD_DISPLAY_NAME, "Income Display"),
        update.getValue().getValue().get("updates"));
  }

  @Test
  void bulkIndexPipelineExecutionsBuildsExecutionDocuments() throws IOException {
    Pipeline pipeline = mock(Pipeline.class);
    PipelineStatus pipelineStatus = mock(PipelineStatus.class);
    EntityReference service = new EntityReference().withName("airflow");
    when(pipeline.getId()).thenReturn(UUID.randomUUID());
    when(pipeline.getFullyQualifiedName()).thenReturn("service.pipeline");
    when(pipeline.getName()).thenReturn("pipeline");
    when(pipeline.getService()).thenReturn(service);
    when(pipeline.getServiceType())
        .thenReturn(
            org.openmetadata.schema.api.services.CreatePipelineService.PipelineServiceType.Airflow);
    when(pipelineStatus.getExecutionId()).thenReturn("run-1");
    when(pipelineStatus.getTimestamp()).thenReturn(100L);
    when(pipelineStatus.getEndTime()).thenReturn(160L);
    when(pipelineStatus.getVersion()).thenReturn("1.2");
    when(pipelineStatus.getExecutionStatus())
        .thenReturn(org.openmetadata.schema.type.StatusType.Successful);

    UUID ownerId = UUID.randomUUID();
    UUID pipelineId = pipeline.getId();
    Pipeline withAccessFields =
        new Pipeline()
            .withId(pipelineId)
            .withName("pipeline")
            .withFullyQualifiedName("service.pipeline")
            .withService(service)
            .withServiceType(
                org.openmetadata.schema.api.services.CreatePipelineService.PipelineServiceType
                    .Airflow)
            .withOwners(List.of(new EntityReference().withId(ownerId).withType(Entity.USER)))
            .withDomains(List.of())
            .withTags(List.of());
    when(pipeline.getEntityReference())
        .thenReturn(new EntityReference().withId(pipelineId).withType(Entity.PIPELINE));

    try (MockedStatic<Entity> entity = mockStatic(Entity.class, Mockito.CALLS_REAL_METHODS)) {
      entity
          .when(
              () ->
                  Entity.getEntity(
                      Entity.PIPELINE,
                      pipelineId,
                      PipelineExecutionIndex.ACCESS_FIELDS,
                      Include.ALL))
          .thenReturn(withAccessFields);
      entity
          .when(() -> Entity.getEntityTags(Entity.PIPELINE, withAccessFields))
          .thenReturn(List.of());
      repository.bulkIndexPipelineExecutions(pipeline, List.of(pipelineStatus));
    }

    @SuppressWarnings("unchecked")
    ArgumentCaptor<List<Map<String, String>>> docsCaptor = ArgumentCaptor.forClass(List.class);
    verify(searchClient)
        .createEntities(eq("cluster_pipeline_status_search_index"), docsCaptor.capture());
    assertEquals(1, docsCaptor.getValue().size());
    String docId = docsCaptor.getValue().getFirst().keySet().iterator().next();
    assertEquals("service.pipeline_run-1_100", docId);
    String doc = docsCaptor.getValue().getFirst().values().iterator().next();
    assertTrue(doc.contains("\"runtime\":60"));
    assertTrue(doc.contains(ownerId.toString()), "the run carries its pipeline's owners: " + doc);
  }

  @Test
  void aTableReferenceRefreshPreservesVectorsEvenWhenItsFingerprintChanged() throws Exception {
    SearchRepository spyRepository = spy(repository);
    EntityReference entityReference =
        new EntityReference().withId(UUID.randomUUID()).withType(Entity.TABLE);
    @SuppressWarnings("unchecked")
    org.openmetadata.service.jdbi3.EntityRepository<EntityInterface<?>> entityRepository =
        mock(org.openmetadata.service.jdbi3.EntityRepository.class);
    EntityInterface<?> entity = mockEntity(Entity.TABLE, entityReference.getId(), "orders");
    float[] embedding = new float[] {1};
    Map<String, Object> stored = new HashMap<>(Map.of("embedding", embedding));
    VectorIndexService vector = mock(VectorIndexService.class);
    doAnswer(
            call -> {
              stored.clear();
              return null;
            })
        .when(vector)
        .clearEntityEmbedding(anyString(), anyString());
    setPrivateField(spyRepository, "vectorEmbeddingHandler", new VectorEmbeddingHandler(vector));

    doNothing().when(spyRepository).updateEntityIndex(entity);

    try (var entityMock = mockStatic(Entity.class)) {
      entityMock.when(Entity::getSearchRepository).thenReturn(spyRepository);
      entityMock.when(() -> Entity.isVectorEmbeddable(entity)).thenReturn(true);
      entityMock.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(entityRepository);
      when(entityRepository.getFields("*")).thenReturn(null);
      Mockito.<EntityInterface<?>>when(
              entityRepository.get(null, entityReference.getId(), null, Include.NON_DELETED, false))
          .thenReturn(entity);

      spyRepository.updateEntity(entityReference);
    }

    assertSame(embedding, stored.get("embedding"));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void aMemoryReferenceRefreshRemovesOldVectorSourceLabels(boolean deleted) throws Exception {
    SearchRepository search =
        spy(newRepository(Map.of(Entity.CONTEXT_MEMORY, TABLE_MAPPING), "cluster"));
    ContextMemory memory =
        new ContextMemory()
            .withId(UUID.randomUUID())
            .withName("memory")
            .withFullyQualifiedName("memory")
            .withQuestion("What is the refund window?")
            .withAnswer("Thirty days")
            .withDeleted(deleted)
            .withSourceFile(
                new EntityReference()
                    .withId(UUID.randomUUID())
                    .withType(Entity.CONTEXT_FILE)
                    .withName("private-acquisition-plan"));
    Map<String, Object> stored = new HashMap<>();
    stored.put("textToEmbed", "source file: private-acquisition-plan");
    stored.put("textToLLMContext", "source file: private-acquisition-plan");
    VectorIndexService vector = mock(VectorIndexService.class);
    EmbeddingClient embedding = mock(EmbeddingClient.class);
    when(embedding.embed(anyString())).thenReturn(new float[] {1});
    doAnswer(
            call -> {
              stored.clear();
              return null;
            })
        .when(vector)
        .clearEntityEmbedding(anyString(), anyString());
    doAnswer(
            call -> {
              stored.putAll(VectorDocBuilder.buildEmbeddingFields(call.getArgument(0), embedding));
              return null;
            })
        .when(vector)
        .updateEntityEmbeddings(any(), anyString());
    setPrivateField(search, "vectorEmbeddingHandler", new VectorEmbeddingHandler(vector));
    when(searchIndexFactory.buildIndex(Entity.CONTEXT_MEMORY, memory))
        .thenReturn(new MapBackedSearchIndex(memory, Map.of("answer", memory.getAnswer())));
    doReturn(TABLE_MAPPING).when(search).getIndexMapping(Entity.CONTEXT_MEMORY);
    @SuppressWarnings("unchecked")
    EntityRepository<ContextMemory> memories = mock(EntityRepository.class);
    Entity.registerEntity(ContextMemory.class, Entity.CONTEXT_MEMORY, memories);
    doReturn(memory)
        .when(memories)
        .get(isNull(), eq(memory.getId()), any(), eq(Include.ALL), eq(false));
    ContextMemoryBodyTextContributor.INSTANCE.register();

    try (MockedStatic<Entity> entities = mockStatic(Entity.class)) {
      entities.when(Entity::getSearchRepository).thenReturn(search);
      entities.when(() -> Entity.getEntityRepository(Entity.CONTEXT_MEMORY)).thenReturn(memories);
      entities.when(() -> Entity.isSearchIndexable(memory)).thenReturn(true);
      entities.when(() -> Entity.isVectorEmbeddable(memory)).thenReturn(true);
      search.updateEntity(memory.getEntityReference(), Include.ALL);
    }

    assertFalse(stored.toString().contains("private-acquisition-plan"), stored.toString());
    if (!deleted) {
      assertTrue(stored.get("textToLLMContext").toString().contains("Thirty days"));
      assertTrue(stored.get("textToEmbed").toString().contains("Thirty days"));
    }
  }

  @Test
  void aNormalMemoryWriteRemovesReplacedVectorTextWithoutEmbedding() throws Exception {
    SearchRepository search =
        newRepository(Map.of(Entity.CONTEXT_MEMORY, TABLE_MAPPING), "cluster");
    ContextMemory memory =
        new ContextMemory()
            .withId(UUID.randomUUID())
            .withName("memory")
            .withFullyQualifiedName("memory")
            .withQuestion("What is the refund window?")
            .withAnswer("Thirty days");
    Map<String, Object> stored =
        new HashMap<>(
            Map.of(
                "answer", "Sixty days",
                "textToEmbed", "Sixty days",
                "textToLLMContext", "Sixty days",
                "embedding", new float[] {1},
                "fingerprint", "old-fingerprint"));
    when(searchIndexFactory.buildIndex(Entity.CONTEXT_MEMORY, memory))
        .thenReturn(new MapBackedSearchIndex(memory, Map.of("answer", memory.getAnswer())));
    doAnswer(
            call -> {
              stored.putAll(call.<Map<String, Object>>getArgument(2));
              return null;
            })
        .when(searchClient)
        .updateEntity(anyString(), anyString(), any(), anyString());
    VectorIndexService vector = mock(VectorIndexService.class);
    AtomicReference<String> chunkText = new AtomicReference<>("Sixty days");
    doAnswer(call -> chunkText.getAndSet(null)).when(vector).deleteEntityChunks(anyString());
    doAnswer(
            call -> {
              ContextMemoryIndex.VECTOR_FIELDS.forEach(stored::remove);
              return null;
            })
        .when(vector)
        .clearEntityEmbedding(anyString(), anyString());
    AtomicInteger providerCalls = new AtomicInteger();
    doAnswer(call -> providerCalls.incrementAndGet())
        .when(vector)
        .updateEntityEmbeddings(any(), anyString());
    setPrivateField(search, "vectorEmbeddingHandler", new VectorEmbeddingHandler(vector));
    @SuppressWarnings("unchecked")
    EntityRepository<ContextMemory> memories = mock(EntityRepository.class);
    Entity.registerEntity(ContextMemory.class, Entity.CONTEXT_MEMORY, memories);
    ContextMemoryBodyTextContributor.INSTANCE.register();

    try (MockedStatic<Entity> entities = mockStatic(Entity.class)) {
      entities.when(Entity::getSearchRepository).thenReturn(search);
      entities.when(() -> Entity.isSearchIndexable(memory)).thenReturn(true);
      entities.when(() -> Entity.isVectorEmbeddable(memory)).thenReturn(true);
      search.updateEntityIndex(memory);
    }

    assertEquals("Thirty days", stored.get("answer"));
    assertFalse(stored.toString().contains("Sixty days"), stored.toString());
    assertFalse(stored.containsKey("embedding"), stored.toString());
    assertNull(chunkText.get(), "old chunks must disappear before embedding is attempted");
    assertEquals(
        0, providerCalls.get(), "ordinary indexing must leave provider calls asynchronous");
  }

  @Test
  void updateEntityIncludingArchivedKeepsTheDeletedEntity() {
    SearchRepository spyRepository = spy(repository);
    EntityReference reference =
        new EntityReference().withId(UUID.randomUUID()).withType(Entity.CONTEXT_MEMORY);
    @SuppressWarnings("unchecked")
    EntityRepository<EntityInterface<?>> entityRepository = mock(EntityRepository.class);
    EntityInterface<?> archived = mockEntity(Entity.CONTEXT_MEMORY, reference.getId(), "archived");
    when(archived.getDeleted()).thenReturn(true);
    doNothing().when(spyRepository).updateEntityIndex(archived);

    try (var entityMock = mockStatic(Entity.class)) {
      entityMock
          .when(() -> Entity.getEntityRepository(Entity.CONTEXT_MEMORY))
          .thenReturn(entityRepository);
      Mockito.<EntityInterface<?>>when(
              entityRepository.get(null, reference.getId(), null, Include.ALL, false))
          .thenReturn(archived);

      spyRepository.updateEntity(reference, Include.ALL);
    }

    verify(spyRepository).updateEntityIndex(archived);
    assertTrue(archived.getDeleted());
  }

  @Test
  void domainUpdateWrappersDelegateToSearchClient() {
    EntityReference domain =
        new EntityReference().withId(UUID.randomUUID()).withType(Entity.DOMAIN);
    List<String> oldDomains = List.of("old.domain");
    List<EntityReference> newDomains = List.of(domain);
    List<UUID> assetIds = List.of(UUID.randomUUID(), UUID.randomUUID());

    repository.updateAssetDomainsForDataProduct("dataProduct", oldDomains, newDomains);
    repository.updateAssetDomainsByIds(assetIds, oldDomains, newDomains);
    repository.updateDomainFqnByPrefix("old.domain", "new.domain");
    repository.updateAssetDomainFqnByPrefix("old.domain", "new.domain");

    verify(searchClient).updateAssetDomainsForDataProduct("dataProduct", oldDomains, newDomains);
    verify(searchClient).updateAssetDomainsByIds(assetIds, oldDomains, newDomains);
    verify(searchClient).updateDomainFqnByPrefix("old.domain", "new.domain");
    verify(searchClient).updateAssetDomainFqnByPrefix("old.domain", "new.domain");
  }

  @Test
  void createIndexesFinalizesEachRecreatedEntityAndContinuesOnFailure() {
    SearchRepository spyRepository = spy(repository);
    RecreateIndexHandler recreateIndexHandler = mock(RecreateIndexHandler.class);
    ReindexContext context = mock(ReindexContext.class);

    doReturn(recreateIndexHandler).when(spyRepository).createReindexHandler();
    when(recreateIndexHandler.reCreateIndexes(any())).thenReturn(context);
    when(context.getEntities())
        .thenReturn(new LinkedHashSet<>(List.of(Entity.TABLE, Entity.DOMAIN)));
    when(context.getOriginalIndex(any()))
        .thenAnswer(invocation -> Optional.of("original_" + invocation.getArgument(0)));
    when(context.getCanonicalIndex(any()))
        .thenAnswer(invocation -> Optional.of("canonical_" + invocation.getArgument(0)));
    when(context.getStagedIndex(any()))
        .thenAnswer(invocation -> Optional.of("staged_" + invocation.getArgument(0)));
    when(context.getCanonicalAlias(any()))
        .thenAnswer(invocation -> Optional.of("alias_" + invocation.getArgument(0)));
    when(context.getExistingAliases(any()))
        .thenAnswer(invocation -> Set.of("existing_" + invocation.getArgument(0)));
    when(context.getParentAliases(any()))
        .thenAnswer(invocation -> List.of("parent_" + invocation.getArgument(0)));

    doReturn(true)
        .doThrow(new RuntimeException("boom"))
        .when(recreateIndexHandler)
        .finalizeReindex(any(EntityReindexContext.class), eq(true));

    spyRepository.createIndexes();

    @SuppressWarnings("unchecked")
    ArgumentCaptor<EntityReindexContext> contextCaptor =
        ArgumentCaptor.forClass(EntityReindexContext.class);
    verify(recreateIndexHandler, org.mockito.Mockito.times(2))
        .finalizeReindex(contextCaptor.capture(), eq(true));
    assertEquals(Entity.TABLE, contextCaptor.getAllValues().get(0).getEntityType());
    assertEquals("canonical_table", contextCaptor.getAllValues().get(0).getCanonicalIndex());
    assertEquals(
        Set.of("existing_table"), contextCaptor.getAllValues().get(0).getExistingAliases());
    assertEquals(Set.of("parent_table"), contextCaptor.getAllValues().get(0).getParentAliases());
    assertEquals(Entity.DOMAIN, contextCaptor.getAllValues().get(1).getEntityType());
  }

  @Test
  void deleteEntityIndexRemovesDomainReferencesAndChildren() throws Exception {
    EntityInterface<?> domain = mockEntity(Entity.DOMAIN, UUID.randomUUID(), "finance");

    repository.deleteEntityIndex(domain);

    verify(searchClient).deleteEntity("cluster_domain_search_index", domain.getId().toString());
    verify(searchClient)
        .updateChildren(
            List.of(GLOBAL_ALIAS),
            new org.apache.commons.lang3.tuple.ImmutablePair<>(
                "domains.id", domain.getId().toString()),
            new org.apache.commons.lang3.tuple.ImmutablePair<>(
                SearchClient.REMOVE_DOMAINS_CHILDREN_SCRIPT,
                Map.of("id", domain.getId().toString())));
    verify(searchClient)
        .deleteEntityByFields(
            List.of("cluster_domain_search_index"),
            List.of(
                new org.apache.commons.lang3.tuple.ImmutablePair<>(
                    "domain.id", domain.getId().toString())));
  }

  @Test
  void deleteEntityIndexRemovesDataProductReferences() throws Exception {
    EntityInterface<?> dataProduct = mockEntity(Entity.DATA_PRODUCT, UUID.randomUUID(), "revenue");

    repository.deleteEntityIndex(dataProduct);

    verify(searchClient)
        .deleteEntity("cluster_data_product_search_index", dataProduct.getId().toString());
    verify(searchClient)
        .updateChildren(
            List.of(GLOBAL_ALIAS),
            new org.apache.commons.lang3.tuple.ImmutablePair<>(
                "dataProducts.id", dataProduct.getId().toString()),
            new org.apache.commons.lang3.tuple.ImmutablePair<>(
                SearchClient.REMOVE_DATA_PRODUCTS_CHILDREN_SCRIPT,
                Map.of("fqn", dataProduct.getFullyQualifiedName())));
  }

  @Test
  void deleteEntityIndexHandlesBasicTestSuitesByDeletingChildren() throws Exception {
    TestSuite testSuite = mock(TestSuite.class);
    EntityReference entityReference =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType(Entity.TEST_SUITE)
            .withName("suite");
    when(testSuite.getEntityReference()).thenReturn(entityReference);
    when(testSuite.getId()).thenReturn(entityReference.getId());
    when(testSuite.getBasic()).thenReturn(true);

    repository.deleteEntityIndex(testSuite);

    verify(searchClient)
        .deleteEntity("cluster_test_suite_search_index", entityReference.getId().toString());
    verify(searchClient)
        .deleteEntityByFields(
            eq(List.of("cluster_test_case_search_index")),
            eq(
                List.of(
                    new org.apache.commons.lang3.tuple.ImmutablePair<>(
                        "testSuite.id", entityReference.getId().toString()))));
  }

  @Test
  void deleteEntityIndexHandlesNonBasicTestSuitesByUpdatingChildren() throws Exception {
    TestSuite testSuite = mock(TestSuite.class);
    EntityReference entityReference =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType(Entity.TEST_SUITE)
            .withName("suite");
    when(testSuite.getEntityReference()).thenReturn(entityReference);
    when(testSuite.getId()).thenReturn(entityReference.getId());
    when(testSuite.getBasic()).thenReturn(false);

    repository.deleteEntityIndex(testSuite);

    verify(searchClient)
        .updateChildren(
            eq(List.of("cluster_test_case_search_index")),
            eq(
                new org.apache.commons.lang3.tuple.ImmutablePair<>(
                    "testSuites.id", entityReference.getId().toString())),
            eq(
                new org.apache.commons.lang3.tuple.ImmutablePair<>(
                    SearchClient.REMOVE_TEST_SUITE_CHILDREN_SCRIPT,
                    Map.of("suiteId", entityReference.getId().toString()))));
  }

  @Test
  void aConflictedCreateIsQueuedAndLoggedAsAWarning() throws Exception {
    EntityInterface<?> entity = mockEntity(Entity.TABLE, UUID.randomUUID(), "orders");
    when(searchIndexFactory.buildIndex(Entity.TABLE, entity))
        .thenReturn(new MapBackedSearchIndex(entity, Map.of("name", "orders")));
    doThrow(searchFailure(409, VERSION_CONFLICT))
        .when(searchClient)
        .createEntity(anyString(), anyString(), anyString());

    try (MockedStatic<SearchIndexRetryQueue> queue = mockStatic(SearchIndexRetryQueue.class)) {
      List<ILoggingEvent> logged = repositoryLogsOf(() -> repository.createEntityIndex(entity));

      queue.verify(
          () ->
              SearchIndexRetryQueue.enqueue(
                  eq(entity.getId().toString()), anyString(), eq(Entity.TABLE), any()));
      assertWarnedWithoutErrors(logged);
    }
  }

  @Test
  void aRejectedCreateIsStillLoggedAsAnError() throws Exception {
    EntityInterface<?> entity = mockEntity(Entity.TABLE, UUID.randomUUID(), "orders");
    when(searchIndexFactory.buildIndex(Entity.TABLE, entity))
        .thenReturn(new MapBackedSearchIndex(entity, Map.of("name", "orders")));
    doThrow(searchFailure(400, "mapper_parsing_exception"))
        .when(searchClient)
        .createEntity(anyString(), anyString(), anyString());

    try (MockedStatic<SearchIndexRetryQueue> ignored = mockStatic(SearchIndexRetryQueue.class)) {
      List<ILoggingEvent> logged = repositoryLogsOf(() -> repository.createEntityIndex(entity));

      assertTrue(logged.stream().anyMatch(e -> e.getLevel() == Level.ERROR));
    }
  }

  @Test
  void aTimeSeriesConflictThatOutlastsTheRetryStaysAnError() throws Exception {
    // The retry queue cannot rebuild a time-series record, so nothing repairs it.
    EntityTimeSeriesInterface entity =
        mockTimeSeriesEntity(Entity.TABLE, UUID.randomUUID(), "orders_ts");
    when(searchIndexFactory.buildIndex(Entity.TABLE, entity))
        .thenReturn(new MapBackedSearchIndex(entity, Map.of("timestamp", 42)));
    doThrow(searchFailure(409, VERSION_CONFLICT))
        .when(searchClient)
        .createTimeSeriesEntity(anyString(), anyString(), anyString());

    try (MockedStatic<SearchIndexRetryQueue> ignored = mockStatic(SearchIndexRetryQueue.class)) {
      List<ILoggingEvent> logged =
          repositoryLogsOf(() -> repository.createTimeSeriesEntity(entity));

      assertTrue(logged.stream().anyMatch(e -> e.getLevel() == Level.ERROR));
    }
  }

  @Test
  void aConflictedSoftDeleteIsQueuedAndLoggedAsAWarning() throws Exception {
    EntityInterface<?> service = mockEntity(Entity.DATABASE_SERVICE, UUID.randomUUID(), "service");
    doThrow(searchFailure(409, VERSION_CONFLICT))
        .when(searchClient)
        .softDeleteOrRestoreEntity(anyString(), anyString(), anyString());

    try (MockedStatic<SearchIndexRetryQueue> queue = mockStatic(SearchIndexRetryQueue.class)) {
      List<ILoggingEvent> logged =
          repositoryLogsOf(() -> repository.softDeleteOrRestoreEntityIndex(service, true));

      queue.verify(
          () ->
              SearchIndexRetryQueue.enqueue(
                  eq(service.getId().toString()), anyString(), nullable(String.class)));
      assertWarnedWithoutErrors(logged);
    }
  }

  @Test
  void aRejectedSoftDeleteIsStillLoggedAsAnError() throws Exception {
    EntityInterface<?> service = mockEntity(Entity.DATABASE_SERVICE, UUID.randomUUID(), "service");
    doThrow(searchFailure(400, "illegal_argument_exception"))
        .when(searchClient)
        .softDeleteOrRestoreEntity(anyString(), anyString(), anyString());

    try (MockedStatic<SearchIndexRetryQueue> ignored = mockStatic(SearchIndexRetryQueue.class)) {
      List<ILoggingEvent> logged =
          repositoryLogsOf(() -> repository.softDeleteOrRestoreEntityIndex(service, true));

      assertTrue(logged.stream().anyMatch(e -> e.getLevel() == Level.ERROR));
    }
  }

  private static OpenSearchException searchFailure(int status, String type) {
    return new OpenSearchException(
        ErrorResponse.of(r -> r.status(status).error(e -> e.type(type).reason("held"))));
  }

  /** Only this test's thread: other test classes may log through SearchRepository concurrently. */
  private static List<ILoggingEvent> repositoryLogsOf(Runnable write) {
    Logger log = (Logger) LoggerFactory.getLogger(SearchRepository.class);
    String thread = Thread.currentThread().getName();
    ListAppender<ILoggingEvent> logged = new ListAppender<>();
    logged.start();
    log.addAppender(logged);
    try {
      write.run();
    } finally {
      log.detachAppender(logged);
    }
    return logged.list.stream().filter(e -> thread.equals(e.getThreadName())).toList();
  }

  private static void assertWarnedWithoutErrors(List<ILoggingEvent> logged) {
    assertTrue(logged.stream().noneMatch(e -> e.getLevel().isGreaterOrEqual(Level.ERROR)));
    assertTrue(
        logged.stream()
            .anyMatch(
                e ->
                    e.getLevel() == Level.WARN
                        && e.getFormattedMessage().contains("queued for retry")));
  }

  @Test
  void softDeleteOrRestoreEntityIndexPropagatesServiceDeletionToChildren() throws Exception {
    EntityInterface<?> service = mockEntity(Entity.DATABASE_SERVICE, UUID.randomUUID(), "service");
    String scriptTxt =
        new org.openmetadata.service.search.scripts.SoftDeleteScript(true).painless();

    repository.softDeleteOrRestoreEntityIndex(service, true);

    verify(searchClient)
        .softDeleteOrRestoreEntity(
            "cluster_database_service_search_index", service.getId().toString(), scriptTxt);
    verify(searchClient)
        .softDeleteOrRestoreChildren(
            List.of("cluster_database"),
            scriptTxt,
            List.of(
                new org.apache.commons.lang3.tuple.ImmutablePair<>(
                    "service.id", service.getId().toString())));
  }

  @Test
  void softDeleteOrRestoredChildrenUsesEntityTypeFieldForGenericEntities() throws IOException {
    EntityReference table = new EntityReference().withId(UUID.randomUUID()).withType(Entity.TABLE);
    String scriptTxt =
        new org.openmetadata.service.search.scripts.SoftDeleteScript(false).painless();

    repository.softDeleteOrRestoredChildren(table, TABLE_MAPPING, false);

    verify(searchClient)
        .softDeleteOrRestoreChildren(
            List.of("cluster_tableColumn"),
            scriptTxt,
            List.of(
                new org.apache.commons.lang3.tuple.ImmutablePair<>(
                    "table.id", table.getId().toString())));
  }

  /**
   * Regression for the Incident Manager Jackson error. The soft-delete script must NOT target
   * {@code testCaseResolutionStatus} / {@code testCaseResult} — those are time-series indexes
   * whose entity class declares no top-level {@code deleted} field. Non-time-series children on
   * the same parent (here {@code tableColumn}) are still propagated.
   */
  @Test
  @SuppressWarnings("unchecked")
  void softDeleteOrRestoredChildrenSkipsTimeSeriesAliases() throws IOException {
    EntityReference testCase =
        new EntityReference().withId(UUID.randomUUID()).withType(Entity.TEST_CASE);

    repository.softDeleteOrRestoredChildren(testCase, TEST_CASE_MAPPING, true);

    ArgumentCaptor<List<String>> aliasCaptor = ArgumentCaptor.forClass(List.class);
    verify(searchClient)
        .softDeleteOrRestoreChildren(
            aliasCaptor.capture(), eq(new SoftDeleteScript(true).painless()), any(List.class));
    List<String> aliases = aliasCaptor.getValue();
    assertFalse(
        aliases.contains("cluster_" + Entity.TEST_CASE_RESOLUTION_STATUS),
        "testCaseResolutionStatus has no `deleted` field; the soft-delete script must not target it");
    assertFalse(
        aliases.contains("cluster_" + Entity.TEST_CASE_RESULT),
        "testCaseResult has no `deleted` field; the soft-delete script must not target it");
    assertTrue(
        aliases.contains("cluster_tableColumn"),
        "non-time-series children must still receive the propagation script");
  }

  /**
   * When every declared child alias is a time-series entity, the `deleted` script is not sent at
   * all rather than sent with an empty list.
   */
  @Test
  void softDeleteOrRestoredChildrenIsNoOpWhenEveryChildIsTimeSeries() throws IOException {
    IndexMapping timeSeriesOnly =
        IndexMapping.builder()
            .indexName("test_case_search_index")
            .alias("testCase")
            .childAliases(List.of(Entity.TEST_CASE_RESOLUTION_STATUS, Entity.TEST_CASE_RESULT))
            .indexMappingFile("/elasticsearch/%s/test_case_index_mapping.json")
            .build();
    EntityReference testCase =
        new EntityReference().withId(UUID.randomUUID()).withType(Entity.TEST_CASE);

    repository.softDeleteOrRestoredChildren(testCase, timeSeriesOnly, false);

    verify(searchClient, never())
        .softDeleteOrRestoreChildren(
            any(List.class), eq(new SoftDeleteScript(false).painless()), any(List.class));
  }

  // The incident listing scopes on the embedded test case's flag, which no `deleted` script sets.
  @Test
  void softDeleteOrRestoredChildrenFlagsTheIncidentsOfASoftDeletedTestCase() throws IOException {
    EntityReference testCase =
        new EntityReference().withId(UUID.randomUUID()).withType(Entity.TEST_CASE);

    repository.softDeleteOrRestoredChildren(testCase, TEST_CASE_MAPPING, true);

    assertIncidentTestCasesFlagged("testCase.id", testCase.getId(), true);
  }

  // A cascade soft-deletes the test cases under a service without search writes of their own.
  @Test
  void softDeleteOrRestoredChildrenFlagsTheIncidentsUnderARestoredService() throws IOException {
    EntityReference service =
        new EntityReference().withId(UUID.randomUUID()).withType(Entity.DATABASE_SERVICE);
    IndexMapping serviceMapping =
        IndexMapping.builder()
            .indexName("database_service_search_index")
            .alias("databaseService")
            .childAliases(List.of(Entity.DATABASE, Entity.TEST_CASE_RESOLUTION_STATUS))
            .indexMappingFile("/elasticsearch/%s/database_service_index_mapping.json")
            .build();

    repository.softDeleteOrRestoredChildren(service, serviceMapping, false);

    assertIncidentTestCasesFlagged("service.id", service.getId(), false);
  }

  private static final String INCIDENT_ALIAS = "cluster_" + Entity.TEST_CASE_RESOLUTION_STATUS;

  private void assertIncidentTestCasesFlagged(String parentField, UUID parentId, boolean deleted)
      throws IOException {
    ArgumentCaptor<String> script = ArgumentCaptor.forClass(String.class);
    verify(searchClient)
        .softDeleteOrRestoreChildren(
            eq(List.of(INCIDENT_ALIAS)),
            script.capture(),
            eq(List.of(new ImmutablePair<>(parentField, parentId.toString()))));
    assertTrue(
        script.getValue().contains("ctx._source.testCase.deleted = " + deleted), script.getValue());
  }

  @Test
  void getScriptWithParamsBuildsExtensionAndDescriptionUpdates() {
    EntityInterface<?> entity = mockEntity(Entity.TABLE, UUID.randomUUID(), "orders");
    when(entity.getUpdatedAt()).thenReturn(99L);
    when(entity.getDescription()).thenReturn("new description");
    when(entity.getExtension()).thenReturn(Map.of("reviewer", "alice"));

    Map<String, Object> params = new HashMap<>();
    ChangeDescription changeDescription =
        changeDescription(
            List.of(
                new FieldChange().withName("extension").withNewValue(Map.of("reviewer", "alice"))),
            List.of(new FieldChange().withName(Entity.FIELD_DESCRIPTION).withNewValue("ignored")),
            List.of());

    String script = repository.getScriptWithParams(entity, params, changeDescription);

    assertTrue(script.contains("ctx._source.updatedAt=params.updatedAt;"));
    assertTrue(
        script.contains("ctx._source.customPropertiesTyped = params.customPropertiesTyped;"));
    assertTrue(script.contains("ctx._source.extension = params.extension;"));
    assertTrue(script.contains("ctx._source.description = params.description;"));
    assertEquals(99L, params.get("updatedAt"));
    assertEquals("new description", params.get(Entity.FIELD_DESCRIPTION));
    assertEquals(Map.of("reviewer", "alice"), params.get("extension"));
    assertNotNull(params.get("customPropertiesTyped"));
  }

  @Test
  void getScriptWithParamsRemovesFollowersAndDescriptions() {
    EntityInterface<?> entity = mockEntity(Entity.TABLE, UUID.randomUUID(), "orders");
    EntityReference removedFollower = new EntityReference().withId(UUID.randomUUID());
    Map<String, Object> params = new HashMap<>();
    ChangeDescription changeDescription =
        changeDescription(
            List.of(),
            List.of(),
            List.of(
                new FieldChange()
                    .withName(Entity.FIELD_FOLLOWERS)
                    .withOldValue(List.of(removedFollower)),
                new FieldChange()
                    .withName(Entity.FIELD_DESCRIPTION)
                    .withOldValue("old description")));

    String script = repository.getScriptWithParams(entity, params, changeDescription);

    assertTrue(script.contains("ctx._source.followers.removeAll(params.removedFollowers);"));
    assertTrue(script.contains("ctx._source.description = null;"));
    assertEquals(List.of(removedFollower.getId().toString()), params.get("removedFollowers"));
    assertEquals(List.of(), params.get("addedFollowers"));
  }

  @Test
  void getScriptWithParamsAddsAFollowerOnlyWhenTheDocumentLacksIt() {
    EntityInterface<?> entity = mockEntity(Entity.TOPIC, UUID.randomUUID(), "orders");
    EntityReference newFollower = new EntityReference().withId(UUID.randomUUID());
    Map<String, Object> params = new HashMap<>();
    ChangeDescription changeDescription =
        changeDescription(
            List.of(
                new FieldChange()
                    .withName(Entity.FIELD_FOLLOWERS)
                    .withNewValue(List.of(newFollower))),
            List.of(),
            List.of());

    String script = repository.getScriptWithParams(entity, params, changeDescription);

    assertEquals(
        "ctx._source.updatedAt=params.updatedAt;"
            + "if (ctx._source.followers == null) { ctx._source.followers = []; }"
            + "ctx._source.followers.removeAll(params.removedFollowers);"
            + "for (def follower : params.addedFollowers) {"
            + " if (!ctx._source.followers.contains(follower)) { ctx._source.followers.add(follower); } }",
        script);
    assertEquals(List.of(newFollower.getId().toString()), params.get("addedFollowers"));
    assertEquals(List.of(), params.get("removedFollowers"));
  }

  @Test
  void getEntitiesContainingFQNFromESBuildsSearchRequestAndParsesResponse() throws Exception {
    UUID firstId = UUID.randomUUID();
    UUID secondId = UUID.randomUUID();
    String payload =
        "{\"hits\":{\"hits\":["
            + "{\"_source\":{\"id\":\""
            + firstId
            + "\",\"fullyQualifiedName\":\"svc.db.schema.orders\",\"entityType\":\"table\"}},"
            + "{\"_source\":{\"id\":\""
            + secondId
            + "\",\"fullyQualifiedName\":\"svc.db.schema.customers\",\"entityType\":\"table\"}},"
            + "{\"_source\":{\"id\":\""
            + firstId
            + "\",\"fullyQualifiedName\":\"svc.db.schema.orders\",\"entityType\":\"table\"}},"
            + "{\"_source\":{\"id\":\""
            + UUID.randomUUID()
            + "\",\"fullyQualifiedName\":\"\",\"entityType\":\"table\"}}]}}";
    engine.answer(ReadOperation.Search.class, Response.ok(payload).build());

    List<EntityReference> references =
        repository.getEntitiesContainingFQNFromES("svc.db.schema", 10, "table_search_index");

    SearchRequest sent = engine.onlyOperation(ReadOperation.Search.class).request();
    assertEquals("cluster_table_search_index", sent.getIndex());
    assertTrue(sent.getQueryFilter().contains("svc.db.schema"));
    assertSame(ReadPolicy.UNRESTRICTED, engine.policies().getFirst());
    assertEquals(2, references.size());
    assertTrue(references.stream().anyMatch(reference -> firstId.equals(reference.getId())));
    assertTrue(references.stream().anyMatch(reference -> secondId.equals(reference.getId())));
  }

  @Test
  void exportRequestBuildsTheWholeLineageSearchFromParameters() {
    SearchLineageRequest request =
        SearchRepository.exportRequest(
            "svc.db.schema.orders", 2, 3, "{\"term\":true}", true, Entity.TABLE);

    assertEquals("svc.db.schema.orders", request.getFqn());
    assertEquals(2, request.getUpstreamDepth());
    assertEquals(3, request.getDownstreamDepth());
    assertEquals("{\"term\":true}", request.getQueryFilter());
    assertTrue(request.getIncludeDeleted());
    assertEquals(SearchUtils.isConnectedVia(Entity.TABLE), request.getIsConnectedVia());
    assertNotEquals(Boolean.TRUE, request.getGraphPage());
  }

  @Test
  void exportRequestStartsAtTheResolvedRoot() {
    UUID rootId = UUID.randomUUID();
    SearchLineageRequest request =
        SearchRepository.exportRequest(
            "svc.db.schema.orders", 1, 1, null, false, Entity.STORED_PROCEDURE, rootId);

    assertEquals(Entity.STORED_PROCEDURE, request.getEntityType());
    assertEquals(rootId, request.getRootId());
  }

  @Test
  void aRequestsDomainAndViewChecksShareOneWalkOfTheWholeLineage() throws IOException {
    when(searchClient.searchLineage(any(SearchLineageRequest.class)))
        .thenReturn(new SearchLineageResult().withNodes(new HashMap<>()));
    SearchLineageRequest page =
        new SearchLineageRequest()
            .withFqn("svc.db.schema.orders")
            .withPreservePaths(true)
            .withGraphPage(true)
            .withQueryFilter("{\"query\":{\"term\":{\"serviceType\":\"Mysql\"}}}");

    repository.lineageWalkedForPage(page, null);
    repository.lineageWalkedForPage(page, null);
    repository.lineageWalkedForPage(JsonUtils.deepCopy(page, SearchLineageRequest.class), null);

    // Once for the request, and once more for an equal but separate request.
    verify(searchClient, times(2)).searchLineage(any(SearchLineageRequest.class));
  }

  /**
   * root → mid → leaf, all in the caller's domains. A downstream page of the second item up to depth
   * 2 holds leaf but not mid, which links it to the root; the page is cut from nodes already
   * decided on the walk from the root, so leaf stays.
   */
  @Test
  void aDomainOnlyPageKeepsADecidedNodeWhoseLinkToTheRootIsOnAnotherPage() throws IOException {
    String root = "svc.db.schema.root";
    String mid = "svc.db.schema.mid";
    String leaf = "svc.db.schema.leaf";
    EntityCountLineageRequest request =
        new EntityCountLineageRequest()
            .withFqn(root)
            .withDirection(LineageDirection.DOWNSTREAM)
            .withNodeDepth(2)
            .withFrom(1)
            .withSize(1);
    LineageVisibility visibility =
        LineageVisibility.EVERYTHING.with(
            LineageDirection.DOWNSTREAM, Set.of(root, mid, leaf), true);
    Map<String, NodeInformation> nodes = new HashMap<>();
    nodes.put(root, lineageNode(root));
    nodes.put(leaf, lineageNode(leaf));
    Map<String, EsLineageData> edges = new HashMap<>();
    edges.put("mid-leaf", lineageEdge(mid, leaf));
    when(searchClient.searchLineageByEntityCount(request, visibility))
        .thenReturn(new SearchLineageResult().withNodes(nodes).withDownstreamEdges(edges));

    SearchLineageResult page =
        repository.searchLineageByEntityCount(request, domainOnlySubject(), visibility);

    assertEquals(Set.of(root, leaf), page.getNodes().keySet());
    assertEquals(Set.of("mid-leaf"), page.getDownstreamEdges().keySet());
  }

  private static final String WALK_ROOT = "svc.db.schema.walk_root";
  private static final String WALK_OWN_CHILD = "svc.db.schema.walk_own_child";
  private static final String WALK_OWN_GRANDCHILD = "svc.db.schema.walk_own_grandchild";
  private static final String OWN_DOMAIN = "own_domain";
  private static final String OTHER_DOMAIN = "other_domain";
  private static final int WALK_NODE_LIMIT = 3;
  private static final int WALK_FOREIGN_CHILDREN = 4;

  /**
   * The nodes a caller limited by domain is left with are fewer than the walk reads, so the walk
   * must not stop on its raw size: one hop holds more nodes than the limit, most of them outside
   * the caller's domains, and the caller's own node has a child that fits under the limit once the
   * others are pruned.
   */
  @Test
  void aWalkForACallerLimitedByDomainDoesNotStopOnNodesTheirDomainsLeaveOut() throws IOException {
    when(searchClient.walkLineage(any(SearchLineageRequest.class), anyInt()))
        .thenAnswer(call -> downstreamWalkStoppedPast(call.getArgument(1, Integer.class)));

    SearchLineageResult walk =
        repository.walkLineage(downstreamWalk(), subjectLimitedTo(OWN_DOMAIN), WALK_NODE_LIMIT);

    assertEquals(Set.of(WALK_ROOT, WALK_OWN_CHILD, WALK_OWN_GRANDCHILD), walk.getNodes().keySet());
  }

  @Test
  void aWalkForACallerNotLimitedByDomainStopsAtTheNodeLimit() throws IOException {
    when(searchClient.walkLineage(any(SearchLineageRequest.class), anyInt()))
        .thenAnswer(call -> downstreamWalkStoppedPast(call.getArgument(1, Integer.class)));
    SubjectContext everywhere = mock(SubjectContext.class);
    when(everywhere.isAdmin()).thenReturn(false);
    when(everywhere.hasDomainOnlyAccessRole()).thenReturn(false);

    SearchLineageResult walk =
        repository.walkLineage(downstreamWalk(), everywhere, WALK_NODE_LIMIT);

    assertFalse(walk.getNodes().containsKey(WALK_OWN_GRANDCHILD));
    assertEquals(WALK_FOREIGN_CHILDREN + 2, walk.getNodes().size());
  }

  private static SearchLineageRequest downstreamWalk() {
    return new SearchLineageRequest()
        .withFqn(WALK_ROOT)
        .withDirection(LineageDirection.DOWNSTREAM)
        .withUpstreamDepth(0)
        .withDownstreamDepth(2);
  }

  /**
   * The root, its first hop (an own child and foreign children), and the own child's child, which
   * a walk reads only while it holds no more than {@code nodeLimit} nodes after the first hop, as
   * the search stops after the hop that takes it past its limit.
   */
  private static SearchLineageResult downstreamWalkStoppedPast(int nodeLimit) {
    Map<String, NodeInformation> nodes = new HashMap<>();
    Map<String, EsLineageData> edges = new HashMap<>();
    nodes.put(WALK_ROOT, lineageNodeIn(WALK_ROOT, OWN_DOMAIN));
    nodes.put(WALK_OWN_CHILD, lineageNodeIn(WALK_OWN_CHILD, OWN_DOMAIN));
    edges.put(WALK_OWN_CHILD, lineageEdge(WALK_ROOT, WALK_OWN_CHILD));
    for (int i = 0; i < WALK_FOREIGN_CHILDREN; i++) {
      String foreign = "svc.db.schema.walk_foreign_" + i;
      nodes.put(foreign, lineageNodeIn(foreign, OTHER_DOMAIN));
      edges.put(foreign, lineageEdge(WALK_ROOT, foreign));
    }
    if (nodes.size() <= nodeLimit) {
      nodes.put(WALK_OWN_GRANDCHILD, lineageNodeIn(WALK_OWN_GRANDCHILD, OWN_DOMAIN));
      edges.put(WALK_OWN_GRANDCHILD, lineageEdge(WALK_OWN_CHILD, WALK_OWN_GRANDCHILD));
    }
    return new SearchLineageResult().withNodes(nodes).withDownstreamEdges(edges);
  }

  private static NodeInformation lineageNodeIn(String fqn, String domain) {
    NodeInformation node = lineageNode(fqn);
    node.getEntity().put("domains", List.of(Map.of("fullyQualifiedName", domain)));
    return node;
  }

  /** A caller limited by domain who may see {@code domain} and what has no domain. */
  private static SubjectContext subjectLimitedTo(String domain) {
    SubjectContext subject = mock(SubjectContext.class);
    when(subject.isAdmin()).thenReturn(false);
    when(subject.hasDomainOnlyAccessRole()).thenReturn(true);
    when(subject.hasDomains(anyList()))
        .thenAnswer(
            call -> {
              List<EntityReference> domains = call.getArgument(0);
              return domains.isEmpty()
                  || domains.stream().anyMatch(ref -> domain.equals(ref.getFullyQualifiedName()));
            });
    return subject;
  }

  private static SubjectContext domainOnlySubject() {
    SubjectContext subject = mock(SubjectContext.class);
    when(subject.isAdmin()).thenReturn(false);
    when(subject.hasDomainOnlyAccessRole()).thenReturn(true);
    when(subject.hasDomains(anyList())).thenReturn(true);
    return subject;
  }

  private static NodeInformation lineageNode(String fqn) {
    Map<String, Object> entity = new HashMap<>();
    entity.put("fullyQualifiedName", fqn);
    entity.put("id", UUID.randomUUID().toString());
    entity.put("entityType", Entity.TABLE);
    return new NodeInformation().withEntity(entity);
  }

  private static EsLineageData lineageEdge(String from, String to) {
    return new EsLineageData()
        .withFromEntity(new RelationshipRef().withFullyQualifiedName(from))
        .withToEntity(new RelationshipRef().withFullyQualifiedName(to));
  }

  @Test
  void scopeAggregationToLineageEvaluatesNameWildcardsInMemory() {
    SearchLineageResult lineage =
        new SearchLineageResult()
            .withNodes(
                Map.of(
                    "Prod.DW.View_Dim_Countries",
                    new NodeInformation()
                        .withEntity(
                            Map.of(
                                "fullyQualifiedName",
                                "Prod.DW.View_Dim_Countries",
                                "displayName",
                                "View_Dim_Countries")),
                    "Prod.DW.Orders",
                    new NodeInformation()
                        .withEntity(
                            Map.of(
                                "fullyQualifiedName", "Prod.DW.Orders", "displayName", "Orders"))));
    AggregationRequest request =
        new AggregationRequest()
            .withIndex("all")
            .withFieldName("fullyQualifiedName")
            .withFieldValue(".*")
            .withQuery(
                "{\"query\":{\"bool\":{\"must\":[{\"bool\":{\"should\":["
                    + "{\"wildcard\":{\"fullyQualifiedName\":{\"value\":\"*countries*\",\"case_insensitive\":true}}},"
                    + "{\"wildcard\":{\"displayName.keyword\":{\"value\":\"*countries*\",\"case_insensitive\":true}}}],"
                    + "\"minimum_should_match\":1}}]}}}");

    AggregationRequest scoped = SearchRepository.scopeAggregationToLineage(request, lineage);
    JsonNode parsed = JsonUtils.readTree(scoped.getQuery());
    JsonNode must = parsed.path("query").path("bool").path("must");

    assertEquals(1, must.size(), "Wildcard clause should be stripped after in-memory matching");
    JsonNode hashes = must.get(0).path("terms").path("fqnHash.keyword");
    assertEquals(1, hashes.size());
    assertEquals(
        FullyQualifiedName.buildHash("Prod.DW.View_Dim_Countries"), hashes.get(0).asText());
  }

  @Test
  void lineageToAggregateStampsRootIdentityAndSharedGraphWalkFields() throws IOException {
    UUID rootId = UUID.randomUUID();
    EntityReference root =
        new EntityReference().withId(rootId).withType(Entity.PIPELINE).withName("etl");
    LineageAggregationRequest request =
        new LineageAggregationRequest()
            .withFqn("airflow.etl")
            .withUpstreamDepth(2)
            .withDownstreamDepth(3)
            .withIncludeDeleted(false);
    when(searchClient.searchLineage(any(SearchLineageRequest.class)))
        .thenReturn(new SearchLineageResult());

    repository.lineageToAggregate(request, root, true, null);

    ArgumentCaptor<SearchLineageRequest> captor =
        ArgumentCaptor.forClass(SearchLineageRequest.class);
    verify(searchClient).searchLineage(captor.capture());
    SearchLineageRequest walked = captor.getValue();
    assertEquals(Entity.PIPELINE, walked.getEntityType());
    assertEquals(rootId, walked.getRootId());
    assertEquals(true, walked.getIsConnectedVia());
    assertEquals(AbstractLineageGraphBuilder.GRAPH_WALK_FIELDS, walked.getIncludeSourceFields());

    SearchLineageRequest filteredWalk =
        new SearchLineageRequest()
            .withFqn("airflow.etl")
            .withEntityType(Entity.PIPELINE)
            .withRootId(rootId)
            .withUpstreamDepth(2)
            .withDownstreamDepth(3)
            .withIncludeDeleted(false)
            .withIsConnectedVia(true)
            .withLayerFrom(0)
            .withLayerSize(AbstractLineageGraphBuilder.MAX_SEARCH_HITS)
            .withIncludeSourceFields(AbstractLineageGraphBuilder.GRAPH_WALK_FIELDS);
    assertEquals(LineageCacheKey.fromRequest(filteredWalk), LineageCacheKey.fromRequest(walked));
  }

  @Test
  void initializeNLQServiceSupportsDisabledAndEnabledModes() {
    NaturalLanguageSearchConfiguration disabledConfig =
        new NaturalLanguageSearchConfiguration().withEnabled(false);
    ElasticSearchConfiguration config = new ElasticSearchConfiguration();
    config.setNaturalLanguageSearch(disabledConfig);

    repository.initializeNLQService(config);
    assertNull(repository.nlqService);

    NLQService nlqService = mock(NLQService.class);
    NaturalLanguageSearchConfiguration enabledConfig =
        new NaturalLanguageSearchConfiguration()
            .withEnabled(true)
            .withProviderClass("test.Provider");
    config.setNaturalLanguageSearch(enabledConfig);
    try (var nlqServiceFactoryMock = mockStatic(NLQServiceFactory.class)) {
      nlqServiceFactoryMock
          .when(() -> NLQServiceFactory.createNLQService(config))
          .thenReturn(nlqService);

      repository.initializeNLQService(config);
    }

    assertEquals(nlqService, repository.nlqService);
  }

  @Test
  void initializeLineageComponentsDelegatesWhenSearchClientExists() throws Exception {
    repository.initializeLineageComponents();

    verify(searchClient).initializeLineageBuilders();

    setPrivateField(repository, "searchClient", null);
    repository.initializeLineageComponents();
  }

  @Test
  void readIndexMappingReturnsMappingForKnownIndex() {
    String mapping = repository.readIndexMapping(TABLE_MAPPING);
    assertNotNull(mapping);
    assertFalse(mapping.isBlank());
  }

  @Test
  void createOrUpdateIndexTemplatesEnrichesContentForElasticsearch() throws Exception {
    SearchRepository esRepository =
        newRepository(
            Map.of(Entity.TABLE, TABLE_MAPPING),
            "cluster",
            ElasticSearchConfiguration.SearchType.ELASTICSEARCH,
            null);
    when(searchClient.getSearchType())
        .thenReturn(ElasticSearchConfiguration.SearchType.ELASTICSEARCH);
    doNothing().when(searchClient).createOrUpdateIndexTemplate(any(), any(), any());

    try (var esUtils = mockStatic(EsUtils.class)) {
      esUtils
          .when(() -> EsUtils.enrichIndexMappingForElasticsearch(any()))
          .thenAnswer(invocation -> invocation.getArgument(0));

      esRepository.createOrUpdateIndexTemplates();

      esUtils.verify(
          () -> EsUtils.enrichIndexMappingForElasticsearch(any()),
          org.mockito.Mockito.atLeastOnce());
    }
  }

  @Test
  void createOrUpdateIndexTemplatesSkipsEnrichmentForOpenSearch() throws Exception {
    SearchRepository openSearchRepository =
        newRepository(
            Map.of(Entity.TABLE, TABLE_MAPPING),
            "cluster",
            ElasticSearchConfiguration.SearchType.OPENSEARCH,
            null);
    when(searchClient.getSearchType()).thenReturn(ElasticSearchConfiguration.SearchType.OPENSEARCH);

    doNothing().when(searchClient).createOrUpdateIndexTemplate(any(), any(), any());

    try (var esUtils = mockStatic(EsUtils.class)) {
      openSearchRepository.createOrUpdateIndexTemplates();

      esUtils.verify(() -> EsUtils.enrichIndexMappingForElasticsearch(any()), never());
    }
  }

  @Test
  void createEmbeddingClientRejectsUnsupportedOrIncompleteConfigurations() {
    assertThrows(
        IllegalStateException.class,
        () -> repository.createEmbeddingClient(embeddingConfigWithProvider(Provider.BEDROCK)));

    assertThrows(
        IllegalStateException.class,
        () -> repository.createEmbeddingClient(embeddingConfigWithProvider(Provider.OPENAI)));

    assertThrows(
        IllegalStateException.class,
        () -> repository.createEmbeddingClient(embeddingConfigWithProvider(Provider.GOOGLE)));

    assertThrows(
        IllegalStateException.class,
        () -> repository.createEmbeddingClient(embeddingConfigWithProvider(Provider.DJL)));
  }

  @Test
  void googleEmbeddingsUseVertexOnlyWhenProjectIsSet() throws Exception {
    LLMConfiguration config = embeddingConfigWithProvider(Provider.GOOGLE);
    config.getEmbeddings().setGoogle(new LLMGoogleEmbeddingConfig());
    config.setGoogle(new LLMGoogleConfig().withApiKey("fixture").withVertexProject("   "));
    try (var adc = mockStatic(GoogleCredentials.class)) {
      assertInstanceOf(GoogleEmbeddingClient.class, repository.createEmbeddingClient(config));
      adc.verifyNoInteractions();
      GoogleCredentials credentials = mock(GoogleCredentials.class);
      adc.when(GoogleCredentials::getApplicationDefault).thenReturn(credentials);
      config.getGoogle().withVertexProject("test-project");
      assertInstanceOf(
          VertexAIEmbeddingClient.class,
          repository.createEmbeddingClient(config),
          "Setting vertexProject selects Vertex AI embeddings even when apiKey is set for chat");
      config.getGoogle().withApiKey(null);
      assertInstanceOf(VertexAIEmbeddingClient.class, repository.createEmbeddingClient(config));
      adc.verify(GoogleCredentials::getApplicationDefault, times(2));
    }
  }

  private LLMConfiguration embeddingConfigWithProvider(Provider provider) {
    return new LLMConfiguration().withEmbeddings(new LLMEmbeddingsConfig().withProvider(provider));
  }

  @Test
  void initializeVectorSearchServiceSkipsWhenEmbeddingsAreDisabled() {
    SearchRepository spyRepository = spy(repository);
    doReturn(false).when(spyRepository).isVectorEmbeddingEnabled();

    spyRepository.initializeVectorSearchService();

    assertNull(spyRepository.getEmbeddingClient());
    assertNull(spyRepository.getVectorIndexService());
    assertNull(spyRepository.getVectorEmbeddingHandler());
    verifyNoInteractions(searchClient);
  }

  @Test
  void initializeVectorSearchServiceInitializesOpenSearchVectorSupport() throws Exception {
    NaturalLanguageSearchConfiguration nlConfig = new NaturalLanguageSearchConfiguration();
    SearchRepository openSearchRepository =
        newRepository(
            Map.of(Entity.TABLE, TABLE_MAPPING),
            "cluster",
            ElasticSearchConfiguration.SearchType.OPENSEARCH,
            nlConfig);
    SearchRepository spyRepository = spy(openSearchRepository);
    OpenSearchClient openSearchClient = mock(OpenSearchClient.class);
    os.org.opensearch.client.opensearch.OpenSearchClient rawClient =
        mock(os.org.opensearch.client.opensearch.OpenSearchClient.class, RETURNS_DEEP_STUBS);
    EmbeddingClient embeddingClient = mock(EmbeddingClient.class);
    OpenSearchVectorService vectorService = mock(OpenSearchVectorService.class);

    when(openSearchClient.getNewClient()).thenReturn(rawClient);
    when(rawClient._transport().options())
        .thenThrow(new IllegalStateException("inspection unavailable"));
    lenient()
        .when(openSearchClient.getBulkConnectionBudget())
        .thenReturn(BulkConnectionBudget.forPoolCapacity(1_000));
    when(embeddingClient.getDimension()).thenReturn(1536);
    doReturn(true).when(spyRepository).isVectorEmbeddingEnabled();
    doReturn(embeddingClient)
        .when(spyRepository)
        .createEmbeddingClient(nullable(LLMConfiguration.class));
    setPrivateField(spyRepository, "searchClient", openSearchClient);

    try (var settingsCacheMock = mockStatic(SettingsCache.class);
        var vectorServiceMock = mockStatic(OpenSearchVectorService.class)) {
      settingsCacheMock
          .when(() -> SettingsCache.getSetting(SettingsType.SEARCH_SETTINGS, SearchSettings.class))
          .thenReturn(null);
      vectorServiceMock
          .when(() -> OpenSearchVectorService.init(rawClient, embeddingClient))
          .thenAnswer(invocation -> null);
      vectorServiceMock.when(OpenSearchVectorService::getInstance).thenReturn(vectorService);

      spyRepository.initializeVectorSearchService();
    }

    assertSame(embeddingClient, spyRepository.getEmbeddingClient());
    assertSame(vectorService, spyRepository.getVectorIndexService());
    assertNotNull(spyRepository.getVectorEmbeddingHandler());
  }

  @Test
  void registerStagedIndexStillRoutesWritesWhenTheEmbeddingMappingCheckFails() throws Exception {
    SearchRepository repository =
        newRepository(
            Map.of(Entity.TABLE, TABLE_MAPPING),
            "cluster",
            ElasticSearchConfiguration.SearchType.OPENSEARCH,
            new NaturalLanguageSearchConfiguration());
    OpenSearchClient openSearchClient = mock(OpenSearchClient.class);
    when(openSearchClient.getNewClient()).thenThrow(new IllegalStateException("no client"));
    EmbeddingClient embeddingClient = mock(EmbeddingClient.class);
    when(embeddingClient.getDimension()).thenReturn(384);
    setPrivateField(repository, "searchClient", openSearchClient);
    setPrivateField(repository, "embeddingClient", embeddingClient);

    repository.registerStagedIndex(Entity.TABLE, "table_search_index_rebuild_1");

    assertEquals(
        "table_search_index_rebuild_1",
        repository.routeToStagedIfActive(TABLE_MAPPING.getIndexName("cluster")));
  }

  @Test
  void initializeVectorSearchServiceInitializesElasticSearchVectorSupport() throws Exception {
    NaturalLanguageSearchConfiguration nlConfig =
        new NaturalLanguageSearchConfiguration().withSemanticSearchEnabled(true);
    SearchRepository esRepository =
        newRepository(
            Map.of(Entity.TABLE, TABLE_MAPPING),
            "cluster",
            ElasticSearchConfiguration.SearchType.ELASTICSEARCH,
            nlConfig);
    SearchRepository spyRepository = spy(esRepository);
    ElasticSearchClient elasticSearchClient = mock(ElasticSearchClient.class);
    ElasticsearchClient rawClient = mock(ElasticsearchClient.class);
    EmbeddingClient embeddingClient = mock(EmbeddingClient.class);
    ElasticSearchVectorService vectorService = mock(ElasticSearchVectorService.class);

    when(elasticSearchClient.getNewClient()).thenReturn(rawClient);
    lenient()
        .when(elasticSearchClient.getBulkConnectionBudget())
        .thenReturn(BulkConnectionBudget.forPoolCapacity(1_000));
    when(embeddingClient.getDimension()).thenReturn(1536);
    doReturn(true).when(spyRepository).isVectorEmbeddingEnabled();
    doReturn(embeddingClient)
        .when(spyRepository)
        .createEmbeddingClient(nullable(LLMConfiguration.class));
    setPrivateField(spyRepository, "searchClient", elasticSearchClient);

    try (var settingsCacheMock = mockStatic(SettingsCache.class);
        var vectorServiceMock = mockStatic(ElasticSearchVectorService.class)) {
      settingsCacheMock
          .when(() -> SettingsCache.getSetting(SettingsType.SEARCH_SETTINGS, SearchSettings.class))
          .thenReturn(null);
      vectorServiceMock
          .when(
              () ->
                  ElasticSearchVectorService.init(
                      rawClient,
                      embeddingClient,
                      VectorSearchQueryBuilder.DEFAULT_KNN_NUM_CANDIDATES_MULTIPLIER))
          .thenAnswer(invocation -> null);
      vectorServiceMock.when(ElasticSearchVectorService::getInstance).thenReturn(vectorService);

      spyRepository.initializeVectorSearchService();

      vectorServiceMock.verify(
          () ->
              ElasticSearchVectorService.init(
                  rawClient,
                  embeddingClient,
                  VectorSearchQueryBuilder.DEFAULT_KNN_NUM_CANDIDATES_MULTIPLIER));
    }

    assertSame(embeddingClient, spyRepository.getEmbeddingClient());
    assertSame(vectorService, spyRepository.getVectorIndexService());
    assertTrue(spyRepository.reconcileEmbeddingMappings().isEmpty());
    assertNotNull(spyRepository.getVectorEmbeddingHandler());
  }

  @Test
  void getHybridWeightsReadsTheAdminWeightsOfTheSearchSettings() throws Exception {
    SearchRepository openSearchRepository =
        newRepository(
            Map.of(Entity.TABLE, TABLE_MAPPING),
            "cluster",
            ElasticSearchConfiguration.SearchType.OPENSEARCH,
            new NaturalLanguageSearchConfiguration().withSemanticSearchEnabled(true));
    SearchSettings adminWeights =
        new SearchSettings()
            .withGlobalSettings(
                new GlobalSettings().withKeywordWeight(0.7).withSemanticWeight(0.7));

    try (MockedStatic<SettingsCache> settingsCacheMock = mockStatic(SettingsCache.class)) {
      settingsCacheMock
          .when(() -> SettingsCache.getSetting(SettingsType.SEARCH_SETTINGS, SearchSettings.class))
          .thenReturn(adminWeights);

      assertEquals(
          new SearchRepository.HybridWeights(0.7, 0.7), openSearchRepository.getHybridWeights());
    }
  }

  @Test
  void getHybridWeightsFallsBackToTheDefaultsWithoutNaturalLanguageSearchConfiguration() {
    SearchRepository unconfiguredRepository =
        newRepository(
            Map.of(Entity.TABLE, TABLE_MAPPING),
            "cluster",
            ElasticSearchConfiguration.SearchType.ELASTICSEARCH,
            null);

    try (MockedStatic<SettingsCache> settingsCacheMock = mockStatic(SettingsCache.class)) {
      settingsCacheMock
          .when(() -> SettingsCache.getSetting(SettingsType.SEARCH_SETTINGS, SearchSettings.class))
          .thenReturn(null);

      assertEquals(
          new SearchRepository.HybridWeights(0.6, 0.4), unconfiguredRepository.getHybridWeights());
    }
  }

  @Test
  void requestAndAggregationWrappersDelegateToSearchClient() throws IOException {
    SearchRequest request = new SearchRequest().withQuery("orders");
    SubjectContext subjectContext = reader();
    AggregationRequest aggregationRequest = new AggregationRequest();
    Response response = Response.ok("payload").build();
    QueryCostSearchResult queryCostResult = mock(QueryCostSearchResult.class);

    engine.answer(ReadOperation.PreviewSearch.class, response);
    engine.answer(ReadOperation.SourceUrlLookup.class, response);
    engine.answer(ReadOperation.Aggregate.class, response);
    engine.answer(ReadOperation.CountByType.class, response);
    when(searchClient.searchWithNLQ(request, AccessScope.forUser(subjectContext)))
        .thenReturn(response);
    when(searchClient.searchWithDirectQuery(request, AccessScope.forUser(subjectContext)))
        .thenReturn(response);
    when(searchClient.getDocByID("idx", "00000000-0000-0000-0000-000000000123"))
        .thenReturn(response);
    when(searchClient.getQueryCostRecords("service")).thenReturn(queryCostResult);

    assertSame(response, repository.previewSearch(request, subjectContext, null));
    assertSame(response, repository.searchWithNLQ(request, subjectContext));
    assertSame(response, repository.searchWithDirectQuery(request, subjectContext));
    assertSame(
        response,
        repository.getDocument("idx", UUID.fromString("00000000-0000-0000-0000-000000000123")));
    assertSame(response, repository.searchBySourceUrl("https://src", subjectContext));
    assertSame(response, repository.aggregate(aggregationRequest));
    // The subject-aware overload is what SearchResource.aggregate calls, so the aggregation
    // buckets are computed only over documents the caller is permitted to see.
    assertSame(response, repository.aggregate(aggregationRequest, subjectContext));
    assertSame(response, repository.getEntityTypeCounts(request, "global"));
    // The subject-aware overload is what SearchResource calls, so a ContextMemory count matches
    // what the same caller sees in the listing instead of being capped at org-wide memories.
    assertSame(response, repository.getEntityTypeCounts(request, "global", subjectContext));
    assertSame(queryCostResult, repository.getQueryCostRecords("service"));

    List<ReadPolicy> aggregatePolicies = engine.policiesFor(ReadOperation.Aggregate.class);
    assertSame(ReadPolicy.UNRESTRICTED, aggregatePolicies.get(0));
    assertNotSame(ReadPolicy.UNRESTRICTED, aggregatePolicies.get(1));
    List<ReadPolicy> countPolicies = engine.policiesFor(ReadOperation.CountByType.class);
    assertSame(ReadPolicy.UNRESTRICTED, countPolicies.get(0));
    assertNotSame(ReadPolicy.UNRESTRICTED, countPolicies.get(1));
  }

  @Test
  void listAndPaginationWrappersUseMappedIndices() throws IOException {
    SearchListFilter filter = mock(SearchListFilter.class);
    SearchSortFilter sortFilter = mock(SearchSortFilter.class);
    SearchResultListMapper listMapper = new SearchResultListMapper(List.of(), 3L);
    SubjectContext subjectContext = reader();

    when(filter.getCondition(Entity.TABLE)).thenReturn("status = 'Active'");
    when(filter.getMemoryStatuses()).thenReturn(List.of(ContextMemoryStatus.DEPRECATED));
    engine.answer(ReadOperation.OffsetPage.class, listMapper);
    engine.answer(ReadOperation.DeepPage.class, listMapper);

    assertSame(
        listMapper, repository.listWithOffset(filter, 25, 10, Entity.TABLE, sortFilter, "orders"));
    assertSame(
        listMapper,
        repository.listWithOffset(
            filter, 25, 10, Entity.TABLE, sortFilter, "orders", "query", subjectContext));
    assertSame(
        listMapper,
        repository.listWithDeepPagination(
            Entity.TABLE,
            "orders",
            "status = 'Active'",
            new String[] {"name"},
            sortFilter,
            15,
            new Object[] {"after"}));

    List<ReadOperation.OffsetPage> pages = engine.operations(ReadOperation.OffsetPage.class);
    assertEquals("cluster_table_search_index", pages.get(0).index());
    assertEquals("status = 'Active'", pages.get(0).filter());
    assertEquals("orders", pages.get(0).query());
    assertEquals("query", pages.get(1).queryString());
    assertEquals(25, pages.get(0).spec().limit());
    assertEquals(10, pages.get(0).spec().offset());
    assertEquals(List.of(ContextMemoryStatus.DEPRECATED), pages.get(0).spec().memoryStatuses());
    assertSame(ReadPolicy.UNRESTRICTED, engine.policiesFor(ReadOperation.OffsetPage.class).get(0));
    ReadOperation.DeepPage deep = engine.onlyOperation(ReadOperation.DeepPage.class);
    assertEquals("cluster_table_search_index", deep.index());
    assertEquals(15, deep.spec().cursor().size());
  }

  @Test
  void lineageAndRelationshipWrappersDelegateToSearchClient() throws IOException {
    SearchLineageRequest lineageRequest = new SearchLineageRequest().withFqn("svc.db.orders");
    EntityCountLineageRequest entityCountRequest = new EntityCountLineageRequest();
    SearchEntityRelationshipRequest entityRelationshipRequest =
        new SearchEntityRelationshipRequest();
    SearchLineageResult lineageResult = new SearchLineageResult();
    SearchEntityRelationshipResult entityRelationshipResult = new SearchEntityRelationshipResult();
    LineagePaginationInfo paginationInfo = new LineagePaginationInfo();
    Response response = Response.ok("lineage").build();

    when(searchClient.searchLineage(lineageRequest)).thenReturn(lineageResult);
    when(searchClient.searchPlatformLineage("alias", "{}", false)).thenReturn(lineageResult);
    when(searchClient.searchLineageWithDirection(lineageRequest)).thenReturn(lineageResult);
    when(searchClient.getLineagePaginationInfo(
            "svc.db.orders", 1, 2, "{}", false, Entity.TABLE, null, null, null))
        .thenReturn(paginationInfo);
    when(searchClient.searchLineageByEntityCount(entityCountRequest)).thenReturn(lineageResult);
    when(searchClient.searchEntityRelationship("svc.db.orders", 1, 2, "{}", false))
        .thenReturn(response);
    when(searchClient.searchDataQualityLineage(
            "svc.db.orders",
            null,
            1,
            "{}",
            false,
            AccessScope.system(SystemReason.INTERNAL_QUALITY_LINEAGE)))
        .thenReturn(response);
    when(searchClient.searchSchemaEntityRelationship("svc.db.orders", 1, 2, "{}", false))
        .thenReturn(response);
    when(searchClient.searchEntityRelationship(entityRelationshipRequest))
        .thenReturn(entityRelationshipResult);
    when(searchClient.searchEntityRelationshipWithDirection(entityRelationshipRequest))
        .thenReturn(entityRelationshipResult);

    assertSame(lineageResult, repository.searchLineage(lineageRequest));
    assertSame(lineageResult, repository.searchPlatformLineage("alias", "{}", false));
    assertSame(lineageResult, repository.searchLineageWithDirection(lineageRequest));
    assertSame(
        paginationInfo,
        repository.getLineagePaginationInfo("svc.db.orders", 1, 2, "{}", false, Entity.TABLE));
    assertSame(lineageResult, repository.searchLineageByEntityCount(entityCountRequest));
    assertSame(response, repository.searchEntityRelationship("svc.db.orders", 1, 2, "{}", false));
    assertSame(
        response, repository.searchDataQualityLineage("svc.db.orders", null, 1, "{}", false));
    assertSame(
        response, repository.searchSchemaEntityRelationship("svc.db.orders", 1, 2, "{}", false));
    assertSame(
        entityRelationshipResult, repository.searchEntityRelationship(entityRelationshipRequest));
    assertSame(
        entityRelationshipResult,
        repository.searchEntityRelationshipWithDirection(entityRelationshipRequest));
  }

  @Test
  void createBulkSinkUsesSearchTypeSpecificImplementation() {
    when(searchClient.getSearchType()).thenReturn(ElasticSearchConfiguration.SearchType.OPENSEARCH);
    try (MockedConstruction<OpenSearchBulkSink> ignored =
        mockConstruction(OpenSearchBulkSink.class)) {
      assertNotNull(repository.createBulkSink(10, 2, 1024L));
    }

    when(searchClient.getSearchType())
        .thenReturn(ElasticSearchConfiguration.SearchType.ELASTICSEARCH);
    try (MockedConstruction<ElasticSearchBulkSink> ignored =
        mockConstruction(ElasticSearchBulkSink.class)) {
      assertNotNull(repository.createBulkSink(10, 2, 1024L));
    }
  }

  @Test
  void bulkTimeoutCompletedDuringClosePropagatesWithoutReplayOrRetry() throws Exception {
    when(searchClient.getSearchType())
        .thenReturn(ElasticSearchConfiguration.SearchType.ELASTICSEARCH);
    EntityInterface<?> service =
        mockEntity(Entity.DATABASE_SERVICE, UUID.randomUUID(), "database-service");
    String serviceId = service.getId().toString();
    when(service.getChangeDescription())
        .thenReturn(
            changeDescription(
                List.of(),
                List.of(
                    new FieldChange()
                        .withName(Entity.FIELD_DISPLAY_NAME)
                        .withOldValue("Old Service")
                        .withNewValue("New Service")),
                List.of()));

    try (MockedStatic<SearchIndexRetryQueue> retryQueue = mockStatic(SearchIndexRetryQueue.class);
        MockedConstruction<ElasticSearchBulkSink> bulkSinks =
            mockConstruction(
                ElasticSearchBulkSink.class,
                (bulkSink, context) -> {
                  when(bulkSink.flushAndAwait(60)).thenReturn(false);
                  when(bulkSink.getStats()).thenReturn(new StepStats().withFailedRecords(0));
                })) {
      repository.updateEntitiesIndex(List.of(service));

      ElasticSearchBulkSink bulkSink = bulkSinks.constructed().getFirst();
      InOrder propagationOrder = inOrder(bulkSink, searchClient);
      propagationOrder.verify(bulkSink).close();
      propagationOrder
          .verify(searchClient)
          .updateChildrenInBackground(
              eq(List.of("cluster_database")), any(Pair.class), any(Pair.class));
      verify(searchClient, never())
          .updateEntity(any(String.class), eq(serviceId), any(), any(String.class));
      retryQueue.verifyNoInteractions();
    }
  }

  @Test
  void bulkFailureDoesNotPropagateAnUnconfirmedRoot() throws Exception {
    when(searchClient.getSearchType())
        .thenReturn(ElasticSearchConfiguration.SearchType.ELASTICSEARCH);
    EntityInterface<?> service =
        mockEntity(Entity.DATABASE_SERVICE, UUID.randomUUID(), "database-service");
    ChangeDescription displayNameChange =
        changeDescription(
            List.of(),
            List.of(
                new FieldChange()
                    .withName(Entity.FIELD_DISPLAY_NAME)
                    .withOldValue("Old Service")
                    .withNewValue("New Service")),
            List.of());
    when(service.getChangeDescription()).thenReturn(displayNameChange);

    try (MockedStatic<SearchIndexRetryQueue> retryQueue = mockStatic(SearchIndexRetryQueue.class);
        MockedConstruction<ElasticSearchBulkSink> bulkSinks =
            mockConstruction(
                ElasticSearchBulkSink.class,
                (bulkSink, context) -> {
                  when(bulkSink.flushAndAwait(60)).thenReturn(true);
                  when(bulkSink.getStats()).thenReturn(new StepStats().withFailedRecords(1));
                })) {
      repository.updateEntitiesIndex(List.of(service));

      ElasticSearchBulkSink bulkSink = bulkSinks.constructed().getFirst();
      verify(bulkSink).close();
      verify(searchClient, never())
          .updateChildren(any(List.class), any(Pair.class), any(Pair.class));
      retryQueue.verify(
          () ->
              SearchIndexRetryQueue.enqueueWithPropagation(
                  eq(service),
                  eq(displayNameChange),
                  eq(
                      "updateEntitiesBulk: outcome unknown after bulk write; skipped stale fallback"),
                  any(IOException.class)));
    }
  }

  @Test
  void nonQuiescentBulkDefersPropagationUntilRetryCompletes() throws Exception {
    when(searchClient.getSearchType())
        .thenReturn(ElasticSearchConfiguration.SearchType.ELASTICSEARCH);
    EntityInterface<?> service =
        mockEntity(Entity.DATABASE_SERVICE, UUID.randomUUID(), "database-service");
    ChangeDescription displayNameChange =
        changeDescription(
            List.of(),
            List.of(
                new FieldChange()
                    .withName(Entity.FIELD_DISPLAY_NAME)
                    .withOldValue("Old Service")
                    .withNewValue("New Service")),
            List.of());
    when(service.getChangeDescription()).thenReturn(displayNameChange);

    try (MockedStatic<SearchIndexRetryQueue> retryQueue = mockStatic(SearchIndexRetryQueue.class);
        MockedConstruction<ElasticSearchBulkSink> bulkSinks =
            mockConstruction(
                ElasticSearchBulkSink.class,
                (bulkSink, context) -> {
                  when(bulkSink.flushAndAwait(60)).thenReturn(false);
                  when(bulkSink.getActiveBulkRequestCount()).thenReturn(1);
                  when(bulkSink.getStats()).thenReturn(new StepStats().withFailedRecords(0));
                })) {
      repository.updateEntitiesIndex(List.of(service));

      verify(searchClient, never())
          .updateChildren(any(List.class), any(Pair.class), any(Pair.class));
      retryQueue.verify(
          () ->
              SearchIndexRetryQueue.enqueueWithPropagation(
                  eq(service),
                  eq(displayNameChange),
                  eq(
                      "updateEntitiesBulk: outcome unknown after bulk write; skipped stale fallback"),
                  any(IOException.class)));
    }
  }

  @Test
  @SuppressWarnings("unchecked")
  void partiallyFailedBulkPropagatesOnlyConfirmedRoots() throws Exception {
    when(searchClient.getSearchType())
        .thenReturn(ElasticSearchConfiguration.SearchType.ELASTICSEARCH);
    EntityInterface<?> failedService =
        mockEntity(Entity.DATABASE_SERVICE, UUID.randomUUID(), "failed-service");
    EntityInterface<?> successfulService =
        mockEntity(Entity.DATABASE_SERVICE, UUID.randomUUID(), "successful-service");
    ChangeDescription displayNameChange =
        changeDescription(
            List.of(),
            List.of(
                new FieldChange()
                    .withName(Entity.FIELD_DISPLAY_NAME)
                    .withOldValue("Old Service")
                    .withNewValue("New Service")),
            List.of());
    when(failedService.getChangeDescription()).thenReturn(displayNameChange);
    when(successfulService.getChangeDescription()).thenReturn(displayNameChange);
    AtomicReference<BulkSink.FailureCallback> failureCallback = new AtomicReference<>();

    try (MockedStatic<SearchIndexRetryQueue> retryQueue = mockStatic(SearchIndexRetryQueue.class);
        MockedConstruction<ElasticSearchBulkSink> bulkSinks =
            mockConstruction(
                ElasticSearchBulkSink.class,
                (bulkSink, context) -> {
                  doAnswer(
                          invocation -> {
                            failureCallback.set(invocation.getArgument(0));
                            return null;
                          })
                      .when(bulkSink)
                      .setFailureCallback(any());
                  doAnswer(
                          invocation -> {
                            failureCallback
                                .get()
                                .onFailure(
                                    Entity.DATABASE_SERVICE,
                                    failedService.getId().toString(),
                                    failedService.getFullyQualifiedName(),
                                    "rejected",
                                    IndexingFailureRecorder.FailureStage.PROCESS);
                            return null;
                          })
                      .when(bulkSink)
                      .write(any(), any());
                  when(bulkSink.flushAndAwait(60)).thenReturn(true);
                  when(bulkSink.getStats()).thenReturn(new StepStats().withFailedRecords(0));
                })) {
      repository.updateEntitiesIndex(List.of(failedService, successfulService));

      ArgumentCaptor<Pair<String, String>> parentMatch = ArgumentCaptor.forClass(Pair.class);
      verify(searchClient)
          .updateChildrenInBackground(any(List.class), parentMatch.capture(), any(Pair.class));
      assertEquals(successfulService.getId().toString(), parentMatch.getValue().getValue());
      verify(bulkSinks.constructed().getFirst()).close();
      retryQueue.verify(
          () ->
              SearchIndexRetryQueue.enqueueWithPropagation(
                  failedService, displayNameChange, "updateEntitiesBulk PROCESS: rejected"));
      retryQueue.verifyNoMoreInteractions();
    }
  }

  @Test
  void createReindexHandlerAndDeleteRelationshipHelpersUseExpectedImplementations()
      throws IOException {
    repository.createReindexHandler();

    repository.deleteRelationshipFromSearch(
        UUID.fromString("00000000-0000-0000-0000-000000000001"),
        UUID.fromString("00000000-0000-0000-0000-000000000002"));

    verify(searchClient)
        .updateChildren(
            eq(List.of(GLOBAL_ALIAS)),
            eq(
                new org.apache.commons.lang3.tuple.ImmutablePair<>(
                    "upstreamEntityRelationship.docId.keyword",
                    "00000000-0000-0000-0000-000000000001-00000000-0000-0000-0000-000000000002")),
            any(org.apache.commons.lang3.tuple.Pair.class));
    assertInstanceOf(RecreateWithEmbeddings.class, repository.createReindexHandler());
  }

  @Test
  void reportingWrappersDelegateToSearchClient() throws IOException {
    SearchAggregation searchAggregation = mock(SearchAggregation.class);
    SearchListFilter filter = mock(SearchListFilter.class);
    SubjectContext subjectContext = reader();
    jakarta.json.JsonObject aggregationResult = mock(jakarta.json.JsonObject.class);
    DataQualityReport report = new DataQualityReport();
    Response response = Response.ok("chart").build();
    org.openmetadata.schema.api.entityRelationship.SearchSchemaEntityRelationshipResult
        schemaResult =
            new org.openmetadata
                .schema
                .api
                .entityRelationship
                .SearchSchemaEntityRelationshipResult();

    when(filter.getCondition(Entity.TABLE)).thenReturn("deleted = false");
    engine.answer(ReadOperation.FieldLookup.class, response);
    engine.answer(ReadOperation.RawAggregate.class, aggregationResult);
    engine.answer(ReadOperation.GenericAggregate.class, report);
    when(searchClient.listDataInsightChartResult(
            10L,
            20L,
            "tier1",
            "teamA",
            DataInsightChartResult.DataInsightChartType.UNUSED_ASSETS,
            25,
            5,
            "{}",
            "raw_cost_analysis_report_data_index"))
        .thenReturn(response);
    AccessScope caller = AccessScope.forUser(subjectContext);
    when(searchClient.getSchemaEntityRelationship(
            "svc.db.schema", "{}", "*", 1, 2, 3, 4, false, caller))
        .thenReturn(schemaResult);

    assertSame(
        response,
        repository.searchByField("name", "orders", "table", false, 0, 10, subjectContext));
    assertSame(
        aggregationResult, repository.aggregate("query", Entity.TABLE, searchAggregation, filter));
    assertSame(report, repository.genericAggregation("query", "table", searchAggregation));
    assertSame(
        report, repository.genericAggregation("query", "table", searchAggregation, subjectContext));
    assertSame(
        response,
        repository.listDataInsightChartResult(
            AccessScope.system(AccessScope.SystemReason.UNIT_TEST),
            10L,
            20L,
            "tier1",
            "teamA",
            DataInsightChartResult.DataInsightChartType.UNUSED_ASSETS,
            25,
            5,
            "{}",
            "raw_cost_analysis_report_data_index"));
    assertSame(
        schemaResult,
        repository.getSchemaEntityRelationship(
            "svc.db.schema", "{}", "*", 1, 2, 3, 4, false, caller));
  }

  @Test
  void repositoryMetadataHelpersExposeUnderlyingState() throws Exception {
    Object highLevelClient = new Object();
    EmbeddingClient embeddingClient = mock(EmbeddingClient.class);

    when(searchClient.getHighLevelClient()).thenReturn(highLevelClient);
    when(embeddingClient.getModelId()).thenReturn("text-embedding-3-large");
    setPrivateField(repository, "embeddingClient", embeddingClient);

    assertEquals(
        Set.of(
            Entity.TABLE,
            Entity.DOMAIN,
            Entity.DATA_PRODUCT,
            Entity.DATABASE_SERVICE,
            Entity.MLMODEL_SERVICE,
            Entity.TAG,
            Entity.GLOSSARY_TERM,
            Entity.GLOSSARY,
            Entity.CLASSIFICATION,
            Entity.PAGE,
            Entity.TEST_SUITE,
            Entity.TEST_CASE,
            Entity.QUERY),
        repository.getSearchEntities());
    assertSame(highLevelClient, repository.getHighLevelClient());
    assertEquals("text-embedding-3-large", repository.getModelIdentifier());
  }

  @Test
  void repositoryLifecycleHelpersDelegateToInternalOperations() {
    SearchRepository spyRepository =
        spy(
            newRepository(
                Map.ofEntries(
                    Map.entry(Entity.TABLE, TABLE_MAPPING),
                    Map.entry(Entity.DOMAIN, DOMAIN_MAPPING),
                    Map.entry(Entity.DATA_PRODUCT, DATA_PRODUCT_MAPPING)),
                "cluster"));

    doNothing().when(spyRepository).updateIndex(any(IndexMapping.class));
    doNothing().when(spyRepository).initializeVectorSearchService();

    spyRepository.updateIndexes();
    spyRepository.prepareForReindex();

    verify(spyRepository).updateIndex(TABLE_MAPPING);
    verify(spyRepository).updateIndex(DOMAIN_MAPPING);
    verify(spyRepository).updateIndex(DATA_PRODUCT_MAPPING);
    verify(spyRepository).initializeVectorSearchService();
  }

  private SearchRepository newRepository(
      Map<String, IndexMapping> entityIndexMap, String clusterAlias) {
    return newRepository(
        entityIndexMap, clusterAlias, ElasticSearchConfiguration.SearchType.ELASTICSEARCH, null);
  }

  private SearchRepository newRepository(
      final Map<String, IndexMapping> entityIndexMap,
      final String clusterAlias,
      final Function<String, EntityRepository<?>> repositories) {
    TestSearchRepository.overrideRepositories(repositories);
    return newRepository(entityIndexMap, clusterAlias);
  }

  private SearchRepository newRepository(
      Map<String, IndexMapping> entityIndexMap,
      String clusterAlias,
      ElasticSearchConfiguration.SearchType searchType,
      NaturalLanguageSearchConfiguration nlConfig) {
    ElasticSearchConfiguration config = new ElasticSearchConfiguration();
    config.setClusterAlias(clusterAlias);
    config.setSearchType(searchType);
    config.setNaturalLanguageSearch(nlConfig);

    IndexMappingLoader mappingLoader = mock(IndexMappingLoader.class);
    when(mappingLoader.getIndexMapping()).thenReturn(entityIndexMap);
    EntityLifecycleEventDispatcher dispatcher = mock(EntityLifecycleEventDispatcher.class);
    TestSearchRepository.overrideSearchClient(searchClient);
    TestSearchRepository.overrideSearchIndexFactory(searchIndexFactory);
    try (var loaderMock = mockStatic(IndexMappingLoader.class);
        var dispatcherMock = mockStatic(EntityLifecycleEventDispatcher.class)) {
      loaderMock.when(IndexMappingLoader::getInstance).thenReturn(mappingLoader);
      dispatcherMock.when(EntityLifecycleEventDispatcher::getInstance).thenReturn(dispatcher);
      return new TestSearchRepository(config, 4, TestSearchRepository.repositories());
    } finally {
      TestSearchRepository.clearOverrides();
    }
  }

  private EntityInterface<?> mockEntity(String entityType, UUID id, String name) {
    EntityInterface<?> entity = mock(EntityInterface.class);
    EntityReference entityReference =
        new EntityReference().withId(id).withType(entityType).withName(name);
    when(entity.getEntityReference()).thenReturn(entityReference);
    when(entity.getId()).thenReturn(id);
    when(entity.getName()).thenReturn(name);
    when(entity.getFullyQualifiedName()).thenReturn("svc.db.schema." + name);
    when(entity.getVersion()).thenReturn(1.0);
    return entity;
  }

  private EntityTimeSeriesInterface mockTimeSeriesEntity(String entityType, UUID id, String name) {
    EntityTimeSeriesInterface entity = mock(EntityTimeSeriesInterface.class);
    EntityReference entityReference =
        new EntityReference().withId(id).withType(entityType).withName(name);
    when(entity.getEntityReference()).thenReturn(entityReference);
    when(entity.getId()).thenReturn(id);
    return entity;
  }

  private ChangeDescription changeDescription(
      List<FieldChange> fieldsAdded,
      List<FieldChange> fieldsUpdated,
      List<FieldChange> fieldsDeleted) {
    return new ChangeDescription()
        .withFieldsAdded(fieldsAdded)
        .withFieldsUpdated(fieldsUpdated)
        .withFieldsDeleted(fieldsDeleted);
  }

  @SuppressWarnings("unchecked")
  private Pair<String, Map<String, Object>> invokeGetInheritedFieldChanges(
      ChangeDescription changeDescription, EntityInterface<?> entity) throws Exception {
    Method method =
        SearchRepository.class.getDeclaredMethod(
            "getInheritedFieldChanges",
            ChangeDescription.class,
            EntityInterface.class,
            String.class,
            Predicate.class);
    method.setAccessible(true);
    Predicate<PropagationDescriptor> everyDescriptor = descriptor -> true;
    return (Pair<String, Map<String, Object>>)
        method.invoke(
            repository,
            changeDescription,
            entity,
            entity.getEntityReference().getType(),
            everyDescriptor);
  }

  private boolean invokeRequiresPropagation(
      ChangeDescription changeDescription, String entityType, EntityInterface<?> entity)
      throws Exception {
    return (Boolean)
        invokePrivateMethod(
            repository,
            "requiresPropagation",
            new Class<?>[] {ChangeDescription.class, String.class, EntityInterface.class},
            changeDescription,
            entityType,
            entity);
  }

  private Object invokePrivateMethod(
      Object target, String methodName, Class<?>[] parameterTypes, Object... args)
      throws Exception {
    Method method = SearchRepository.class.getDeclaredMethod(methodName, parameterTypes);
    method.setAccessible(true);
    return method.invoke(target, args);
  }

  private void setPrivateField(Object target, String fieldName, Object value) throws Exception {
    Field field = SearchRepository.class.getDeclaredField(fieldName);
    field.setAccessible(true);
    field.set(target, value);
  }

  private static final class TestSearchRepository extends SearchRepository {
    private static final ThreadLocal<SearchClient> SEARCH_CLIENT_OVERRIDE = new ThreadLocal<>();
    private static final ThreadLocal<SearchIndexFactory> INDEX_FACTORY_OVERRIDE =
        new ThreadLocal<>();

    private static final ThreadLocal<Function<String, EntityRepository<?>>> REPOSITORIES_OVERRIDE =
        new ThreadLocal<>();

    private TestSearchRepository(
        final ElasticSearchConfiguration config,
        final int maxDBConnections,
        final Function<String, EntityRepository<?>> repositories) {
      super(config, maxDBConnections, repositories);
    }

    static void overrideRepositories(final Function<String, EntityRepository<?>> repositories) {
      REPOSITORIES_OVERRIDE.set(repositories);
    }

    static Function<String, EntityRepository<?>> repositories() {
      final Function<String, EntityRepository<?>> override = REPOSITORIES_OVERRIDE.get();
      return override == null ? Entity::getEntityRepository : override;
    }

    static void overrideSearchClient(SearchClient searchClient) {
      SEARCH_CLIENT_OVERRIDE.set(searchClient);
    }

    static void overrideSearchIndexFactory(SearchIndexFactory searchIndexFactory) {
      INDEX_FACTORY_OVERRIDE.set(searchIndexFactory);
    }

    static void clearOverrides() {
      SEARCH_CLIENT_OVERRIDE.remove();
      INDEX_FACTORY_OVERRIDE.remove();
      REPOSITORIES_OVERRIDE.remove();
    }

    @Override
    public SearchClient buildSearchClient(ElasticSearchConfiguration config) {
      return SEARCH_CLIENT_OVERRIDE.get();
    }

    @Override
    public SearchIndexFactory buildIndexFactory() {
      return INDEX_FACTORY_OVERRIDE.get();
    }
  }

  private static final class MapBackedSearchIndex
      implements org.openmetadata.service.search.indexes.SearchIndex {
    private final Object entity;
    private final Map<String, Object> document;

    private MapBackedSearchIndex(Object entity, Map<String, Object> document) {
      this.entity = entity;
      this.document = document;
    }

    @Override
    public Object getEntity() {
      return entity;
    }

    @Override
    public String getEntityTypeName() {
      return "stub";
    }

    @Override
    public Map<String, Object> buildSearchIndexDoc() {
      return document;
    }

    @Override
    public Map<String, Object> buildSearchIndexDocInternal(Map<String, Object> esDoc) {
      return document;
    }
  }

  private static SubjectContext reader() {
    return new SubjectContext(
        new User().withId(UUID.randomUUID()).withName("reader").withIsAdmin(true), null);
  }

  /** Records every operation the gateway lets through and answers from canned results. */
  private static final class RecordingEngine implements SearchEngine {
    private final List<ReadOperation<?>> operations = new ArrayList<>();
    private final List<ReadPolicy> policies = new ArrayList<>();
    private final Map<Class<?>, Object> answers = new HashMap<>();

    void answer(Class<?> operationType, Object result) {
      answers.put(operationType, result);
    }

    @Override
    @SuppressWarnings("unchecked")
    public <R> R execute(ReadOperation<R> operation, ReadPolicy policy) {
      operations.add(operation);
      policies.add(policy);
      R result = (R) answers.get(operation.getClass());
      return result != null ? result : empty(operation);
    }

    List<ReadPolicy> policies() {
      return policies;
    }

    <T extends ReadOperation<?>> List<T> operations(Class<T> type) {
      return operations.stream().filter(type::isInstance).map(type::cast).toList();
    }

    <T extends ReadOperation<?>> T onlyOperation(Class<T> type) {
      List<T> matching = operations(type);
      assertEquals(1, matching.size());
      return matching.getFirst();
    }

    List<ReadPolicy> policiesFor(Class<? extends ReadOperation<?>> type) {
      List<ReadPolicy> matching = new ArrayList<>();
      for (int i = 0; i < operations.size(); i++) {
        if (type.isInstance(operations.get(i))) {
          matching.add(policies.get(i));
        }
      }
      return matching;
    }
  }
}
