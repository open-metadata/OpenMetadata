package org.openmetadata.service.apps.bundles.searchIndex;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import es.co.elastic.clients.elasticsearch.ElasticsearchClient;
import es.co.elastic.clients.elasticsearch.core.IndexRequest;
import es.co.elastic.clients.elasticsearch.core.UpdateRequest;
import es.co.elastic.clients.elasticsearch.core.bulk.BulkOperation;
import es.co.elastic.clients.json.JsonData;
import es.co.elastic.clients.json.jackson.JacksonJsonpMapper;
import es.co.elastic.clients.util.ObjectBuilder;
import java.io.ByteArrayOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.EntityTimeSeriesInterface;
import org.openmetadata.schema.api.lineage.EsLineageData;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.search.IndexMapping;
import org.openmetadata.service.Entity;
import org.openmetadata.service.apps.bundles.searchIndex.stats.StageStatsTracker;
import org.openmetadata.service.apps.bundles.searchIndex.stats.StatsResult;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.search.ReindexContext;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.search.elasticsearch.ElasticSearchClient;
import org.openmetadata.service.search.elasticsearch.EsUtils;
import org.openmetadata.service.search.indexes.DocBuildContext;
import org.openmetadata.service.search.indexes.SearchIndex;
import org.openmetadata.service.search.vector.VectorIndexService;
import org.openmetadata.service.search.vector.client.EmbeddingClient;

class ElasticSearchBulkSinkBehaviorTest {

  private static final String ENTITY_TYPE = "table";

  private SearchRepository searchRepository;
  private ElasticSearchClient searchClient;
  private IndexMapping indexMapping;

  @BeforeEach
  void setUp() {
    searchRepository = mock(SearchRepository.class);
    searchClient = mock(ElasticSearchClient.class);
    indexMapping = mock(IndexMapping.class);

    when(searchRepository.getSearchClient()).thenReturn(searchClient);
    lenient()
        .when(searchClient.getBulkConnectionBudget())
        .thenReturn(BulkConnectionBudget.forPoolCapacity(1_000));
    when(searchRepository.getIndexMapping(ENTITY_TYPE)).thenReturn(indexMapping);
    when(searchRepository.getClusterAlias()).thenReturn("cluster");
    when(indexMapping.getIndexName("cluster")).thenReturn("table_index");
  }

  @Test
  void writeReturnsEarlyForEmptyEntitiesAndRejectsMissingEntityType() throws Exception {
    try (MockedConstruction<ElasticSearchBulkSink.CustomBulkProcessor> processorConstruction =
        mockConstruction(ElasticSearchBulkSink.CustomBulkProcessor.class)) {
      ElasticSearchBulkSink sink = new ElasticSearchBulkSink(searchRepository, 10, 2, 1000L);

      sink.write(
          List.of(), Map.of(BulkSink.STATS_TRACKER_CONTEXT_KEY, mock(StageStatsTracker.class)));

      assertThrows(
          IllegalArgumentException.class,
          () -> sink.write(List.of(mock(EntityInterface.class)), Map.of()));
      verify(processorConstruction.constructed().getFirst(), never())
          .add(any(), any(), any(), any(), anyLong());
    }
  }

  @Test
  void writeSkipsWhenIndexMappingMissingAndExtractsTrackersSafely() throws Exception {
    StageStatsTracker tracker = mock(StageStatsTracker.class);
    when(searchRepository.getIndexMapping(ENTITY_TYPE)).thenReturn(null);

    try (MockedConstruction<ElasticSearchBulkSink.CustomBulkProcessor> processorConstruction =
        mockConstruction(ElasticSearchBulkSink.CustomBulkProcessor.class)) {
      ElasticSearchBulkSink sink = new ElasticSearchBulkSink(searchRepository, 10, 2, 1000L);

      sink.write(
          List.of(mock(EntityInterface.class)),
          Map.of("entityType", ENTITY_TYPE, BulkSink.STATS_TRACKER_CONTEXT_KEY, tracker));

      assertSame(tracker, sink.extractTracker(Map.of(BulkSink.STATS_TRACKER_CONTEXT_KEY, tracker)));
      assertNull(sink.extractTracker(Map.of(BulkSink.STATS_TRACKER_CONTEXT_KEY, "not-a-tracker")));
      assertNull(sink.extractTracker(null));
      verify(processorConstruction.constructed().getFirst(), never())
          .add(any(), any(), any(), any(), anyLong());
    }
  }

  private record TableWrite(
      ElasticSearchBulkSink sink,
      ElasticSearchBulkSink.CustomBulkProcessor processor,
      StageStatsTracker tracker,
      UUID entityId) {}

  private TableWrite submitTable(long maxPayload, Map<String, Object> fields) throws Exception {
    EntityInterface<?> entity = mock(EntityInterface.class);
    StageStatsTracker tracker = mock(StageStatsTracker.class);
    UUID entityId = UUID.randomUUID();
    when(entity.getId()).thenReturn(entityId);

    try (MockedConstruction<ElasticSearchBulkSink.CustomBulkProcessor> processorConstruction =
            mockConstruction(ElasticSearchBulkSink.CustomBulkProcessor.class);
        MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
      ElasticSearchBulkSink sink = new ElasticSearchBulkSink(searchRepository, 10, 2, maxPayload);
      ElasticSearchBulkSink.CustomBulkProcessor processor =
          processorConstruction.constructed().getFirst();

      entityMock.when(Entity::getSearchRepository).thenReturn(searchRepository);
      SearchIndex searchIndex = new StubSearchIndex(fields);
      entityMock.when(() -> Entity.getEntityTypeFromObject(entity)).thenReturn(ENTITY_TYPE);
      entityMock.when(() -> Entity.buildSearchIndex(ENTITY_TYPE, entity)).thenReturn(searchIndex);

      invokePrivate(
          sink,
          "addEntity",
          new Class<?>[] {
            EntityInterface.class,
            String.class,
            ReindexContext.class,
            StageStatsTracker.class,
            boolean.class,
            Map.class,
            Map.class,
            boolean.class,
            Map.class
          },
          entity,
          "table_index",
          null,
          tracker,
          false,
          Map.of(),
          Map.of(),
          false,
          Map.of());

      return new TableWrite(sink, processor, tracker, entityId);
    }
  }

  private static byte[] serialize(Object request) {
    final JacksonJsonpMapper mapper = new JacksonJsonpMapper();
    final ByteArrayOutputStream body = new ByteArrayOutputStream();
    try (var generator = mapper.jsonProvider().createGenerator(body)) {
      mapper.serialize(request, generator);
    }
    return body.toByteArray();
  }

  @Test
  void addEntityRecordsSuccessAndProcessStats() throws Exception {
    final var write = submitTable(1000L, Map.of("東京🚀", new BigDecimal("1.2300")));
    final ArgumentCaptor<BulkOperation> operation = ArgumentCaptor.captor();
    final ArgumentCaptor<Long> estimatedSize = ArgumentCaptor.captor();
    verify(write.processor())
        .add(
            operation.capture(),
            eq(write.entityId().toString()),
            eq(ENTITY_TYPE),
            eq(write.tracker()),
            estimatedSize.capture());
    final byte[] body = serialize(operation.getValue().index().document());
    assertArrayEquals("{\"東京🚀\":1.2300}".getBytes(StandardCharsets.UTF_8), body);
    assertEquals(150L + body.length, estimatedSize.getValue());
    verify(write.tracker()).incrementPendingSink();
    verify(write.tracker()).recordProcess(StatsResult.SUCCESS);
    assertEquals(1, write.sink().getProcessStats().getSuccessRecords());
    assertEquals(0, write.sink().getProcessStats().getFailedRecords());
  }

  @Test
  void oversizedTableIsIndexedDirectlyWithItsSerializedBody() throws Exception {
    final var rawClient = mock(ElasticsearchClient.class);
    when(searchClient.getNewClient()).thenReturn(rawClient);
    final var write = submitTable(160L, Map.of("name", "東京🚀"));
    final ArgumentCaptor<
            Function<IndexRequest.Builder<JsonData>, ObjectBuilder<IndexRequest<JsonData>>>>
        request = ArgumentCaptor.captor();
    verify(rawClient).index(request.capture());
    final var index = IndexRequest.of(request.getValue());
    assertEquals(write.entityId().toString(), index.id());
    assertArrayEquals("{\"name\":\"東京🚀\"}".getBytes(StandardCharsets.UTF_8), serialize(index));
  }

  @Test
  void anEntityWithACurrentStoredEmbeddingIsIndexedWithItAndItsChunksAreBackfilled()
      throws Exception {
    EntityInterface<?> entity = mock(EntityInterface.class);
    UUID entityId = UUID.randomUUID();
    when(entity.getId()).thenReturn(entityId);
    VectorIndexService vectorService = mock(VectorIndexService.class);
    when(searchRepository.getVectorIndexService()).thenReturn(vectorService);
    when(vectorService.backfillEntityChunks(any(), any())).thenReturn(true);
    JsonNode storedEmbedding =
        new ObjectMapper().readTree("{\"fingerprint\":\"fp\",\"embedding\":[0.1,0.2,0.3]}");
    ReindexContext recreate = new ReindexContext();
    recreate.setStagedChunkIndex("data_asset_embeddings_chunks_g1");

    try (MockedConstruction<ElasticSearchBulkSink.CustomBulkProcessor> processorConstruction =
            mockConstruction(ElasticSearchBulkSink.CustomBulkProcessor.class);
        MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
      ElasticSearchBulkSink sink = new ElasticSearchBulkSink(searchRepository, 10, 2, 1000L);
      ElasticSearchBulkSink.CustomBulkProcessor processor =
          processorConstruction.constructed().getFirst();
      entityMock.when(Entity::getSearchRepository).thenReturn(searchRepository);
      entityMock.when(() -> Entity.getEntityTypeFromObject(entity)).thenReturn(ENTITY_TYPE);
      entityMock.when(() -> Entity.isVectorEmbeddable(entity)).thenReturn(true);
      entityMock
          .when(() -> Entity.buildSearchIndex(ENTITY_TYPE, entity))
          .thenReturn(new StubSearchIndex(Map.of("name", "orders")));

      invokePrivate(
          sink,
          "addEntity",
          new Class<?>[] {
            EntityInterface.class,
            String.class,
            ReindexContext.class,
            StageStatsTracker.class,
            boolean.class,
            Map.class,
            Map.class,
            boolean.class,
            Map.class
          },
          entity,
          "table_index",
          recreate,
          null,
          true,
          Map.of(entityId.toString(), storedEmbedding),
          Map.of(),
          false,
          Map.of());

      ArgumentCaptor<BulkOperation> operationCaptor = ArgumentCaptor.forClass(BulkOperation.class);
      verify(processor)
          .add(
              operationCaptor.capture(),
              eq(entityId.toString()),
              eq(ENTITY_TYPE),
              isNull(),
              anyLong());
      Map<String, Object> indexed =
          EsUtils.jsonDataToMap((JsonData) operationCaptor.getValue().index().document());
      assertEquals("orders", indexed.get("name"));
      assertEquals("fp", indexed.get("fingerprint"));
      assertEquals(List.of(0.1, 0.2, 0.3), indexed.get("embedding"));
      verify(vectorService).backfillEntityChunks(entity, "data_asset_embeddings_chunks_g1");
      assertEquals(1, sink.getVectorStats().getSuccessRecords());
    }
  }

  @Test
  void relationshipPartialUpdateUsesFullDocumentUpsertWithoutRewritingOtherFields()
      throws Exception {
    EntityInterface<?> entity = mock(EntityInterface.class);
    UUID entityId = UUID.randomUUID();
    when(entity.getId()).thenReturn(entityId);
    when(entity.getEntityReference())
        .thenReturn(new EntityReference().withId(entityId).withType(Entity.TEST_CASE));
    SearchRepository.ScriptedPartialUpdate partialUpdate =
        new SearchRepository.ScriptedPartialUpdate(
            "ctx._source.testSuites = params.testSuites;",
            Map.of("testSuites", List.of(Map.of("id", "suite-id"))));
    when(searchRepository.buildBulkScriptedPartialUpdate(entity, 17L)).thenReturn(partialUpdate);

    try (MockedConstruction<ElasticSearchBulkSink.CustomBulkProcessor> processorConstruction =
            mockConstruction(ElasticSearchBulkSink.CustomBulkProcessor.class);
        MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
      ElasticSearchBulkSink sink = new ElasticSearchBulkSink(searchRepository, 10, 2, 1000L);
      ElasticSearchBulkSink.CustomBulkProcessor processor =
          processorConstruction.constructed().getFirst();
      entityMock.when(Entity::getSearchRepository).thenReturn(searchRepository);
      entityMock.when(() -> Entity.getEntityTypeFromObject(entity)).thenReturn(Entity.TEST_CASE);
      entityMock
          .when(() -> Entity.buildSearchIndex(Entity.TEST_CASE, entity))
          .thenReturn(
              new StubSearchIndex(Map.of("name", "current", "description", "current description")));

      invokePrivate(
          sink,
          "addEntity",
          new Class<?>[] {
            EntityInterface.class,
            String.class,
            ReindexContext.class,
            StageStatsTracker.class,
            boolean.class,
            Map.class,
            Map.class,
            boolean.class,
            Map.class
          },
          entity,
          "table_index",
          null,
          null,
          false,
          Map.of(),
          Collections.emptyMap(),
          true,
          Map.of(entityId, 17L));

      ArgumentCaptor<BulkOperation> operationCaptor = ArgumentCaptor.forClass(BulkOperation.class);
      verify(processor)
          .add(
              operationCaptor.capture(),
              eq(entityId.toString()),
              eq(Entity.TEST_CASE),
              isNull(),
              anyLong());
      BulkOperation operation = operationCaptor.getValue();
      assertTrue(operation.isUpdate());
      assertFalse(Boolean.TRUE.equals(operation.update().action().scriptedUpsert()));
      assertEquals(
          "current description",
          EsUtils.jsonDataToMap((JsonData) operation.update().action().upsert())
              .get("description"));
      assertEquals(
          17L,
          ((Number)
                  EsUtils.jsonDataToMap((JsonData) operation.update().action().upsert())
                      .get("testSuitesRevision"))
              .longValue());
      assertEquals(
          "ctx._source.testSuites = params.testSuites;",
          operation.update().action().script().source().scriptString());
    }
  }

  @Test
  void scriptedUpsertConvertsNullFieldsIntoExplicitRemovals() throws Exception {
    Map<String, Object> parameters = new HashMap<>();
    parameters.put("name", "current");
    parameters.put("description", null);
    parameters.put("fieldsToRemove", List.of("displayName"));
    SearchRepository.ScriptedPartialUpdate partialUpdate =
        new SearchRepository.ScriptedPartialUpdate("remove-null-fields", parameters, true);

    try (MockedConstruction<ElasticSearchBulkSink.CustomBulkProcessor> processorConstruction =
        mockConstruction(ElasticSearchBulkSink.CustomBulkProcessor.class)) {
      ElasticSearchBulkSink sink = new ElasticSearchBulkSink(searchRepository, 10, 2, 1000L);

      invokePrivate(
          sink,
          "addScriptedPartialUpdate",
          new Class<?>[] {
            String.class,
            String.class,
            String.class,
            SearchRepository.ScriptedPartialUpdate.class,
            String.class,
            StageStatsTracker.class
          },
          "test_case_index",
          "test-case-id",
          Entity.TEST_CASE,
          partialUpdate,
          "{\"name\":\"current\"}",
          null);

      ArgumentCaptor<BulkOperation> operationCaptor = ArgumentCaptor.forClass(BulkOperation.class);
      verify(processorConstruction.constructed().getFirst())
          .add(
              operationCaptor.capture(),
              eq("test-case-id"),
              eq(Entity.TEST_CASE),
              isNull(),
              anyLong());
      Map<String, JsonData> scriptParameters =
          operationCaptor.getValue().update().action().script().params();
      assertFalse(scriptParameters.containsKey("description"));
      assertEquals("current", scriptParameters.get("name").to(String.class));
      assertEquals(
          List.of("description", "displayName"),
          scriptParameters.get("fieldsToRemove").to(List.class));
    }
  }

  @Test
  void oversizedScriptedUpdateIsSentDirectlyInsteadOfPoisoningTheBulkBatch() throws Exception {
    ElasticsearchClient rawClient = mock(ElasticsearchClient.class);
    StageStatsTracker tracker = mock(StageStatsTracker.class);
    when(searchClient.getNewClient()).thenReturn(rawClient);
    SearchRepository.ScriptedPartialUpdate partialUpdate =
        new SearchRepository.ScriptedPartialUpdate(
            "ctx._source.tests = params.tests;", Map.of("tests", "x".repeat(2048)));

    try (MockedConstruction<ElasticSearchBulkSink.CustomBulkProcessor> processorConstruction =
        mockConstruction(ElasticSearchBulkSink.CustomBulkProcessor.class)) {
      ElasticSearchBulkSink sink = new ElasticSearchBulkSink(searchRepository, 10, 2, 128L);

      invokePrivate(
          sink,
          "addScriptedPartialUpdate",
          new Class<?>[] {
            String.class,
            String.class,
            String.class,
            SearchRepository.ScriptedPartialUpdate.class,
            String.class,
            StageStatsTracker.class
          },
          "test_suite_index",
          "suite-id",
          Entity.TEST_SUITE,
          partialUpdate,
          "{\"東京🚀\":1.2300}",
          tracker);

      verify(processorConstruction.constructed().getFirst(), never())
          .add(any(), any(), any(), any(), anyLong());
      final ArgumentCaptor<
              Function<
                  UpdateRequest.Builder<JsonData, Object>,
                  ObjectBuilder<UpdateRequest<JsonData, Object>>>>
          request = ArgumentCaptor.captor();
      verify(rawClient).update(request.capture(), eq(JsonData.class));
      final byte[] body = serialize(UpdateRequest.of(request.getValue()));
      assertTrue(new String(body, StandardCharsets.UTF_8).contains("\"upsert\":{\"東京🚀\":1.2300}"));
      verify(tracker).incrementPendingSink();
      verify(tracker).recordSink(StatsResult.SUCCESS);
      assertEquals(1, sink.getStats().getTotalRecords());
      assertEquals(1, sink.getStats().getSuccessRecords());
    }
  }

  @Test
  void fullTestCaseDocumentUsesRelationshipPreservingUpdate() throws Exception {
    final UUID entityId = UUID.randomUUID();
    final TestCase entity = new TestCase().withId(entityId);

    try (MockedConstruction<ElasticSearchBulkSink.CustomBulkProcessor> processorConstruction =
            mockConstruction(ElasticSearchBulkSink.CustomBulkProcessor.class);
        MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
      ElasticSearchBulkSink sink = new ElasticSearchBulkSink(searchRepository, 10, 2, 1000L);
      ElasticSearchBulkSink.CustomBulkProcessor processor =
          processorConstruction.constructed().getFirst();
      entityMock.when(Entity::getSearchRepository).thenReturn(searchRepository);
      entityMock.when(() -> Entity.getEntityTypeFromObject(entity)).thenReturn(Entity.TEST_CASE);
      entityMock
          .when(() -> Entity.buildSearchIndex(Entity.TEST_CASE, entity))
          .thenReturn(new StubSearchIndex(Map.of("name", "current")));

      invokePrivate(
          sink,
          "addEntity",
          new Class<?>[] {
            EntityInterface.class,
            String.class,
            ReindexContext.class,
            StageStatsTracker.class,
            boolean.class,
            Map.class,
            Map.class,
            boolean.class,
            Map.class
          },
          entity,
          "test_case_index",
          null,
          null,
          false,
          Map.of(),
          Collections.emptyMap(),
          false,
          Map.of());

      ArgumentCaptor<BulkOperation> operationCaptor = ArgumentCaptor.forClass(BulkOperation.class);
      verify(processor)
          .add(
              operationCaptor.capture(),
              eq(entityId.toString()),
              eq(Entity.TEST_CASE),
              isNull(),
              anyLong());
      assertTrue(operationCaptor.getValue().isUpdate());
      assertTrue(
          Boolean.TRUE.equals(operationCaptor.getValue().update().action().scriptedUpsert()));
      assertTrue(
          EsUtils.jsonDataToMap((JsonData) operationCaptor.getValue().update().action().upsert())
              .isEmpty());
      final var script = operationCaptor.getValue().update().action().script();
      assertTrue(script.source().scriptString().contains("k != 'testSuitesRevision'"));
      assertEquals("current", script.params().get("name").to(String.class));
    }
  }

  @Test
  void addEntityRecordsEntityNotFoundWarningsWithoutCallback() throws Exception {
    EntityInterface<?> entity = mock(EntityInterface.class);
    StageStatsTracker tracker = mock(StageStatsTracker.class);
    BulkSink.FailureCallback failureCallback = mock(BulkSink.FailureCallback.class);
    UUID entityId = UUID.randomUUID();
    when(entity.getId()).thenReturn(entityId);
    when(entity.getFullyQualifiedName()).thenReturn("table.fqn");

    try (MockedConstruction<ElasticSearchBulkSink.CustomBulkProcessor> processorConstruction =
            mockConstruction(ElasticSearchBulkSink.CustomBulkProcessor.class);
        MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
      ElasticSearchBulkSink sink = new ElasticSearchBulkSink(searchRepository, 10, 2, 1000L);
      sink.setFailureCallback(failureCallback);

      entityMock.when(() -> Entity.getEntityTypeFromObject(entity)).thenReturn(ENTITY_TYPE);
      entityMock
          .when(() -> Entity.buildSearchIndex(ENTITY_TYPE, entity))
          .thenThrow(EntityNotFoundException.byId(entityId.toString()));

      invokePrivate(
          sink,
          "addEntity",
          new Class<?>[] {
            EntityInterface.class,
            String.class,
            ReindexContext.class,
            StageStatsTracker.class,
            boolean.class,
            Map.class,
            Map.class,
            boolean.class,
            Map.class
          },
          entity,
          "table_index",
          null,
          tracker,
          false,
          Map.of(),
          Collections.emptyMap(),
          false,
          Map.of());

      verify(processorConstruction.constructed().getFirst()).setFailureCallback(failureCallback);
      verify(tracker).recordProcess(StatsResult.WARNING);
      verifyNoInteractions(failureCallback);
      assertEquals(0, sink.getStats().getFailedRecords());
      assertEquals(1, sink.getStats().getWarningRecords());
      assertEquals(0, sink.getProcessStats().getFailedRecords());
      assertEquals(1, sink.getProcessStats().getWarningRecords());
    }
  }

  @Test
  void addTimeSeriesEntityRecordsSuccessAndGenericFailures() throws Exception {
    EntityTimeSeriesInterface successEntity = mock(EntityTimeSeriesInterface.class);
    EntityTimeSeriesInterface failedEntity = mock(EntityTimeSeriesInterface.class);
    StageStatsTracker tracker = mock(StageStatsTracker.class);
    BulkSink.FailureCallback failureCallback = mock(BulkSink.FailureCallback.class);
    UUID successId = UUID.randomUUID();
    UUID failedId = UUID.randomUUID();
    when(successEntity.getId()).thenReturn(successId);
    when(failedEntity.getId()).thenReturn(failedId);

    try (MockedConstruction<ElasticSearchBulkSink.CustomBulkProcessor> processorConstruction =
            mockConstruction(ElasticSearchBulkSink.CustomBulkProcessor.class);
        MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
      ElasticSearchBulkSink sink = new ElasticSearchBulkSink(searchRepository, 10, 2, 1000L);
      ElasticSearchBulkSink.CustomBulkProcessor processor =
          processorConstruction.constructed().getFirst();
      sink.setFailureCallback(failureCallback);

      entityMock.when(Entity::getSearchRepository).thenReturn(searchRepository);
      SearchIndex searchIndex = new StubSearchIndex(Map.of("field", "value"));
      entityMock
          .when(() -> Entity.buildSearchIndex(ENTITY_TYPE, successEntity))
          .thenReturn(searchIndex);
      entityMock
          .when(() -> Entity.buildSearchIndex(ENTITY_TYPE, failedEntity))
          .thenThrow(new IllegalStateException("boom"));

      invokePrivate(
          sink,
          "addTimeSeriesEntity",
          new Class<?>[] {
            EntityTimeSeriesInterface.class, String.class, String.class, StageStatsTracker.class
          },
          successEntity,
          "table_index",
          ENTITY_TYPE,
          tracker);
      invokePrivate(
          sink,
          "addTimeSeriesEntity",
          new Class<?>[] {
            EntityTimeSeriesInterface.class, String.class, String.class, StageStatsTracker.class
          },
          failedEntity,
          "table_index",
          ENTITY_TYPE,
          tracker);

      verify(processor)
          .add(any(), eq(successId.toString()), eq(ENTITY_TYPE), eq(tracker), anyLong());
      verify(tracker).incrementPendingSink();
      verify(tracker).recordProcess(StatsResult.SUCCESS);
      verify(tracker).recordProcess(StatsResult.FAILED);
      verify(failureCallback)
          .onFailure(
              ENTITY_TYPE,
              failedId.toString(),
              null,
              "boom",
              IndexingFailureRecorder.FailureStage.PROCESS);
      assertEquals(1, sink.getProcessStats().getSuccessRecords());
      assertEquals(1, sink.getProcessStats().getFailedRecords());
    }
  }

  @Test
  void flushAndCloseDelegateToProcessorAndPreserveInterrupts() throws Exception {
    try (MockedConstruction<ElasticSearchBulkSink.CustomBulkProcessor> processorConstruction =
        mockConstruction(ElasticSearchBulkSink.CustomBulkProcessor.class)) {
      ElasticSearchBulkSink sink = new ElasticSearchBulkSink(searchRepository, 10, 2, 1000L);
      ElasticSearchBulkSink.CustomBulkProcessor processor =
          processorConstruction.constructed().getFirst();
      ElasticSearchBulkSink.CustomBulkProcessor columnProcessor =
          processorConstruction.constructed().get(1);

      setAtomicField(sink, "totalSubmitted", 3);
      setAtomicField(sink, "totalSuccess", 2);
      setAtomicField(sink, "totalFailed", 1);
      setAtomicField(sink, "processSuccess", 4);
      setAtomicField(sink, "processFailed", 2);

      when(processor.flushAndWait(5, TimeUnit.SECONDS)).thenReturn(true);
      when(columnProcessor.flushAndWait(anyLong(), eq(TimeUnit.SECONDS))).thenReturn(true);
      when(processor.awaitClose(60, TimeUnit.SECONDS)).thenReturn(true);
      when(columnProcessor.awaitClose(30, TimeUnit.SECONDS)).thenReturn(true);

      assertTrue(sink.flushAndAwait(5));
      sink.close();

      verify(processor).flushAndWait(5, TimeUnit.SECONDS);
      verify(columnProcessor).flushAndWait(anyLong(), eq(TimeUnit.SECONDS));
      verify(processor).flush();
      verify(columnProcessor).flush();
      verify(processor).awaitClose(60, TimeUnit.SECONDS);
      verify(columnProcessor).awaitClose(30, TimeUnit.SECONDS);
      assertEquals(3, sink.getStats().getTotalRecords());
      assertEquals(2, sink.getStats().getSuccessRecords());
      assertEquals(1, sink.getStats().getFailedRecords());
      assertEquals(6, sink.getProcessStats().getTotalRecords());

      when(processor.flushAndWait(7, TimeUnit.SECONDS)).thenThrow(new InterruptedException("stop"));
      assertFalse(sink.flushAndAwait(7));
      assertTrue(Thread.currentThread().isInterrupted());
      Thread.interrupted();
    }
  }

  @Test
  void settersUpdateConfigurationAndForwardFailureCallbacks() {
    try (MockedConstruction<ElasticSearchBulkSink.CustomBulkProcessor> processorConstruction =
        mockConstruction(ElasticSearchBulkSink.CustomBulkProcessor.class)) {
      ElasticSearchBulkSink sink = new ElasticSearchBulkSink(searchRepository, 10, 2, 1000L);
      ElasticSearchBulkSink.CustomBulkProcessor processor =
          processorConstruction.constructed().getFirst();
      BulkSink.FailureCallback failureCallback = mock(BulkSink.FailureCallback.class);

      sink.updateBatchSize(25);
      sink.updateConcurrentRequests(4);
      sink.setFailureCallback(failureCallback);

      assertEquals(25, sink.getBatchSize());
      assertEquals(4, sink.getConcurrentRequests());
      verify(processor).setFailureCallback(failureCallback);
    }
  }

  @Test
  void addEntityLooksUpEntityContextFromMap() throws Exception {
    EntityInterface<?> entity = mock(EntityInterface.class);
    UUID entityId = UUID.randomUUID();
    when(entity.getId()).thenReturn(entityId);
    List<EsLineageData> edges = List.of(new EsLineageData());
    DocBuildContext ctxForEntity = DocBuildContext.withUpstreamLineage(edges);
    Map<UUID, DocBuildContext> docBuildContexts = Map.of(entityId, ctxForEntity);

    try (MockedConstruction<ElasticSearchBulkSink.CustomBulkProcessor> ignored =
            mockConstruction(ElasticSearchBulkSink.CustomBulkProcessor.class);
        MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
      entityMock.when(Entity::getSearchRepository).thenReturn(searchRepository);
      ElasticSearchBulkSink sink = new ElasticSearchBulkSink(searchRepository, 10, 2, 1000L);
      ContextCapturingIndex.reset();
      entityMock.when(() -> Entity.getEntityTypeFromObject(entity)).thenReturn(ENTITY_TYPE);
      entityMock
          .when(() -> Entity.buildSearchIndex(ENTITY_TYPE, entity))
          .thenReturn(new ContextCapturingIndex());

      invokePrivate(
          sink,
          "addEntity",
          new Class<?>[] {
            EntityInterface.class,
            String.class,
            ReindexContext.class,
            StageStatsTracker.class,
            boolean.class,
            Map.class,
            Map.class,
            boolean.class,
            Map.class
          },
          entity,
          "table_index",
          null,
          null,
          false,
          Map.of(),
          docBuildContexts,
          false,
          Map.of());

      assertSame(ctxForEntity, ContextCapturingIndex.observedContext);
      assertSame(edges, ContextCapturingIndex.observedContext.prefetchedUpstreamLineage());
    }
  }

  @Test
  void addEntityFallsBackToEmptyContextWhenEntityNotInMap() throws Exception {
    EntityInterface<?> entity = mock(EntityInterface.class);
    when(entity.getId()).thenReturn(UUID.randomUUID());

    try (MockedConstruction<ElasticSearchBulkSink.CustomBulkProcessor> ignored =
            mockConstruction(ElasticSearchBulkSink.CustomBulkProcessor.class);
        MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
      entityMock.when(Entity::getSearchRepository).thenReturn(searchRepository);
      ElasticSearchBulkSink sink = new ElasticSearchBulkSink(searchRepository, 10, 2, 1000L);
      ContextCapturingIndex.reset();
      entityMock.when(() -> Entity.getEntityTypeFromObject(entity)).thenReturn(ENTITY_TYPE);
      entityMock
          .when(() -> Entity.buildSearchIndex(ENTITY_TYPE, entity))
          .thenReturn(new ContextCapturingIndex());

      invokePrivate(
          sink,
          "addEntity",
          new Class<?>[] {
            EntityInterface.class,
            String.class,
            ReindexContext.class,
            StageStatsTracker.class,
            boolean.class,
            Map.class,
            Map.class,
            boolean.class,
            Map.class
          },
          entity,
          "table_index",
          null,
          null,
          false,
          Map.of(),
          Collections.emptyMap(),
          false,
          Map.of());

      assertSame(DocBuildContext.empty(), ContextCapturingIndex.observedContext);
    }
  }

  /**
   * A live bulk write has no partition, so nothing retries its misses at a partition end. The sink
   * retries them once it has flushed its documents, when it closes, and counts them.
   */
  @Test
  void aChunkMissOfAWriteWithoutAPartitionIsRetriedWhenTheSinkCloses() throws Exception {
    EntityInterface<?> entity = mock(EntityInterface.class);
    UUID entityId = UUID.randomUUID();
    EntityReference reference = new EntityReference().withId(entityId).withType(ENTITY_TYPE);
    when(entity.getId()).thenReturn(entityId);
    when(entity.getEntityReference()).thenReturn(reference);
    VectorIndexService vectorService = mock(VectorIndexService.class);
    EmbeddingClient embeddingClient = mock(EmbeddingClient.class);
    when(embeddingClient.getDimension()).thenReturn(3);
    when(embeddingClient.isAvailable()).thenReturn(true);
    when(vectorService.getEmbeddingClient()).thenReturn(embeddingClient);
    when(vectorService.backfillEntityChunks(entity, null)).thenReturn(false, true);
    when(searchRepository.getVectorIndexService()).thenReturn(vectorService);
    JsonNode storedEmbedding =
        new ObjectMapper().readTree("{\"fingerprint\":\"fp\",\"embedding\":[0.1,0.2,0.3]}");
    ElasticSearchBulkSink sink;

    try (MockedConstruction<ElasticSearchBulkSink.CustomBulkProcessor> ignored =
            mockConstruction(ElasticSearchBulkSink.CustomBulkProcessor.class);
        MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
      sink = new ElasticSearchBulkSink(searchRepository, 10, 2, 1000L);
      entityMock.when(Entity::getSearchRepository).thenReturn(searchRepository);
      entityMock.when(() -> Entity.getEntityTypeFromObject(entity)).thenReturn(ENTITY_TYPE);
      entityMock.when(() -> Entity.isVectorEmbeddable(entity)).thenReturn(true);
      entityMock
          .when(() -> Entity.buildSearchIndex(ENTITY_TYPE, entity))
          .thenReturn(new StubSearchIndex(Map.of("name", "orders")));
      entityMock
          .when(() -> Entity.getEntity(reference, "*", Include.NON_DELETED))
          .thenReturn(entity);
      invokePrivate(
          sink,
          "addEntity",
          new Class<?>[] {
            EntityInterface.class,
            String.class,
            ReindexContext.class,
            StageStatsTracker.class,
            boolean.class,
            Map.class,
            Map.class,
            boolean.class,
            Map.class
          },
          entity,
          "table_index",
          null,
          null,
          true,
          Map.of(entityId.toString(), storedEmbedding),
          Map.of(),
          false,
          Map.of());

      sink.close();
    }

    verify(vectorService, times(2)).backfillEntityChunks(entity, null);
    assertEquals(1, sink.getVectorStats().getSuccessRecords());
    assertEquals(0, sink.getVectorStats().getFailedRecords());
  }

  private Object invokePrivate(
      Object target, String methodName, Class<?>[] parameterTypes, Object... args)
      throws Exception {
    Method method = target.getClass().getDeclaredMethod(methodName, parameterTypes);
    method.setAccessible(true);
    return method.invoke(target, args);
  }

  private void setAtomicField(Object target, String fieldName, long value) throws Exception {
    Field field = target.getClass().getDeclaredField(fieldName);
    field.setAccessible(true);
    ((AtomicLong) field.get(target)).set(value);
  }

  private static class StubSearchIndex implements SearchIndex {
    private final Map<String, Object> doc;

    private StubSearchIndex(Map<String, Object> doc) {
      this.doc = doc;
    }

    @Override
    public Map<String, Object> buildSearchIndexDoc(DocBuildContext ctx) {
      return doc;
    }

    @Override
    public Object getEntity() {
      return Map.of();
    }

    @Override
    public String getEntityTypeName() {
      return "stub";
    }

    @Override
    public Map<String, Object> buildSearchIndexDocInternal(Map<String, Object> esDoc) {
      return doc;
    }
  }

  private static class ContextCapturingIndex implements SearchIndex {
    private static DocBuildContext observedContext;

    static void reset() {
      observedContext = null;
    }

    @Override
    public Map<String, Object> buildSearchIndexDoc(DocBuildContext ctx) {
      observedContext = ctx;
      return Map.of("field", "value");
    }

    @Override
    public Object getEntity() {
      return Map.of();
    }

    @Override
    public String getEntityTypeName() {
      return "stub-ctx";
    }

    @Override
    public Map<String, Object> buildSearchIndexDocInternal(Map<String, Object> esDoc) {
      return esDoc;
    }
  }
}
