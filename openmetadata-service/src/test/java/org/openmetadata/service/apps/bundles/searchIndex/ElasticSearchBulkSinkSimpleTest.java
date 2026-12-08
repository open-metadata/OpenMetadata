package org.openmetadata.service.apps.bundles.searchIndex;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.openmetadata.service.workflows.searchIndex.ReindexingUtil.ENTITY_TYPE_KEY;

import es.co.elastic.clients.elasticsearch.ElasticsearchClient;
import es.co.elastic.clients.elasticsearch.core.bulk.BulkOperation;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.system.StepStats;
import org.openmetadata.search.IndexMapping;
import org.openmetadata.service.Entity;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.search.elasticsearch.ElasticSearchClient;

@ExtendWith(MockitoExtension.class)
class ElasticSearchBulkSinkSimpleTest {

  @Mock private SearchRepository searchRepository;
  @Mock private ElasticSearchClient searchClient;
  @Mock private ElasticsearchClient restHighLevelClient;
  @Mock private IndexMapping indexMapping;

  private ElasticSearchBulkSink elasticSearchBulkSink;

  @BeforeEach
  void setUp() {
    lenient().when(searchRepository.getSearchClient()).thenReturn(searchClient);
    lenient()
        .when(searchClient.getBulkConnectionBudget())
        .thenReturn(BulkConnectionBudget.forPoolCapacity(1_000));
    lenient().when(searchClient.getNewClient()).thenReturn(restHighLevelClient);
    lenient().when(searchRepository.getClusterAlias()).thenReturn("default");
    lenient().when(indexMapping.getIndexName("default")).thenReturn("test_index");
    lenient().when(searchRepository.getIndexMapping("table")).thenReturn(indexMapping);

    elasticSearchBulkSink = new ElasticSearchBulkSink(searchRepository, 10, 2, 1000000L);
  }

  @Test
  void testSinkCreation() {
    assertNotNull(elasticSearchBulkSink);
    assertEquals(10, elasticSearchBulkSink.getBatchSize());
    assertEquals(2, elasticSearchBulkSink.getConcurrentRequests());
  }

  @Test
  void testGetStats() {
    StepStats stats = elasticSearchBulkSink.getStats();
    assertNotNull(stats);
    assertEquals(0, stats.getTotalRecords());
    assertEquals(0, stats.getSuccessRecords());
    assertEquals(0, stats.getFailedRecords());
  }

  @Test
  void testCountsSuccessfulOntologyBatch() throws Exception {
    var entities = List.of(new OntologyConcept(), new OntologyConcept());
    when(searchRepository.getIndexMapping(Entity.ONTOLOGY_CONCEPT)).thenReturn(indexMapping);
    when(searchRepository.writeSpecializedIndexBatch(
            Entity.ONTOLOGY_CONCEPT, entities, "test_index", null))
        .thenReturn(true);

    try {
      elasticSearchBulkSink.write(entities, Map.of(ENTITY_TYPE_KEY, Entity.ONTOLOGY_CONCEPT));
      var stats = elasticSearchBulkSink.getStats();
      assertEquals(2, stats.getSuccessRecords());
      assertEquals(2, stats.getTotalRecords());
    } finally {
      elasticSearchBulkSink.close();
    }
  }

  @Test
  void testUpdateConfiguration() {
    elasticSearchBulkSink.updateBatchSize(20);
    assertEquals(20, elasticSearchBulkSink.getBatchSize());

    elasticSearchBulkSink.updateConcurrentRequests(5);
    assertEquals(5, elasticSearchBulkSink.getConcurrentRequests());
  }

  @Test
  void testContextDataHandling() {
    Map<String, Object> contextData = new HashMap<>();
    contextData.put("entityType", "table");
    contextData.put("recreateIndex", true);

    Boolean recreateIndex = (Boolean) contextData.getOrDefault("recreateIndex", false);
    assertEquals(true, recreateIndex);

    contextData.put("recreateIndex", false);
    recreateIndex = (Boolean) contextData.getOrDefault("recreateIndex", false);
    assertEquals(false, recreateIndex);

    contextData.remove("recreateIndex");
    recreateIndex = (Boolean) contextData.getOrDefault("recreateIndex", false);
    assertEquals(false, recreateIndex);
  }

  /**
   * Mirror of {@code OpenSearchBulkSinkSimpleTest#semaphoreTimeoutRecordsPermanentFailure...}.
   * The Elasticsearch sink shares the leaked-future failure mode — without the bounded
   * tryAcquire, an exhausted semaphore parks every flush forever and the pipeline freezes at
   * a fixed record count. This test pins the same contract for ES: timed-out tryAcquire
   * records the bulk as a permanent failure, leaves activeBulkRequests at zero, and does NOT
   * release a permit it never took.
   */
  @Test
  void semaphoreTimeoutRecordsPermanentFailureWithoutIncrementingActiveRequests() throws Exception {
    // A zero bulk lifetime means its flush cannot wait at all for a free slot.
    ElasticSearchBulkSink sink =
        new ElasticSearchBulkSink(
            searchRepository, 10, 2, 1000000L, new BulkRetryPolicy(3, 100, 10_000, 0));
    try {
      ElasticSearchBulkSink.CustomBulkProcessor processor = getCustomBulkProcessor(sink);

      BulkSendPermits sendPermits = getField(processor, "sendPermits", BulkSendPermits.class);
      Semaphore semaphore = getField(sendPermits, "processorSlots", Semaphore.class);
      semaphore.acquire(2);
      int permitsBefore = semaphore.availablePermits();

      AtomicInteger activeBulkRequests =
          getField(processor, "activeBulkRequests", AtomicInteger.class);
      AtomicLong totalFailed = getField(sink, "totalFailed", AtomicLong.class);
      long failedBefore = totalFailed.get();
      int activeBefore = activeBulkRequests.get();

      @SuppressWarnings("unchecked")
      List<BulkOperation> buffer = getField(processor, "buffer", List.class);
      buffer.add(mock(BulkOperation.class));

      Method flushInternal =
          ElasticSearchBulkSink.CustomBulkProcessor.class.getDeclaredMethod("flushInternal");
      flushInternal.setAccessible(true);
      flushInternal.invoke(processor);

      assertEquals(failedBefore + 1, totalFailed.get(), "totalFailed must increment on timeout");
      assertEquals(
          activeBefore,
          activeBulkRequests.get(),
          "activeBulkRequests must not increment when semaphore acquire times out");
      assertEquals(
          permitsBefore,
          semaphore.availablePermits(),
          "permits must not change when tryAcquire returns false");
      assertTrue(buffer.isEmpty(), "buffer should be cleared after permanent failure");
    } finally {
      sink.close();
    }
  }

  @Test
  void liveWritesBuildDocumentsOffTheReindexPool() throws Exception {
    ElasticSearchBulkSink live = new ElasticSearchBulkSink(searchRepository, 10, 2, 1000000L);
    ElasticSearchBulkSink reindex =
        new ElasticSearchBulkSink(
            searchRepository, 10, 2, 1000000L, new BulkRetryPolicy(3, 1_000, 10_000));
    try {
      // A reindex out of send slots blocks its doc-build tasks; live writes must not queue there.
      assertNotSame(
          getField(reindex, "docBuildExecutor", Executor.class),
          getField(live, "docBuildExecutor", Executor.class));
    } finally {
      live.close();
      reindex.close();
    }
  }

  /**
   * A flush returns as the last in-flight bulk finishes, not at the waiter's next polling tick. A
   * CSV import flushes after every batch; 100 ms ticks cost it about 200 ms a batch. The median
   * over several trials keeps one slow trial on a busy machine from failing the test.
   */
  @Test
  void aFlushReturnsAsSoonAsTheLastInFlightBulkFinishes() throws Exception {
    ElasticSearchBulkSink sink = new ElasticSearchBulkSink(searchRepository, 10, 2, 1000000L);
    try {
      ElasticSearchBulkSink.CustomBulkProcessor processor = getCustomBulkProcessor(sink);
      BulkSendPermits sendPermits = getField(processor, "sendPermits", BulkSendPermits.class);
      Semaphore slots = getField(sendPermits, "processorSlots", Semaphore.class);
      AtomicInteger active = getField(processor, "activeBulkRequests", AtomicInteger.class);
      Method finishBulk =
          ElasticSearchBulkSink.CustomBulkProcessor.class.getDeclaredMethod("finishBulk");
      finishBulk.setAccessible(true);
      List<Long> waits = new java.util.ArrayList<>();
      for (int trial = 0; trial < 15; trial++) {
        slots.acquire(); // the in-flight bulk holds a slot, which finishBulk releases
        active.incrementAndGet();
        java.util.concurrent.CompletableFuture<Long> returnedAt =
            java.util.concurrent.CompletableFuture.supplyAsync(
                () -> {
                  try {
                    assertTrue(processor.flushAndWait(10, java.util.concurrent.TimeUnit.SECONDS));
                  } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                  }
                  return System.nanoTime();
                });
        Thread.sleep(30 + 7L * trial % 70); // lands anywhere in a 100 ms polling tick
        long finishedAt = System.nanoTime();
        finishBulk.invoke(processor);
        waits.add(
            java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(
                returnedAt.get(5, java.util.concurrent.TimeUnit.SECONDS) - finishedAt));
      }
      List<Long> sorted = waits.stream().sorted().toList();
      long median = sorted.get(sorted.size() / 2);
      assertTrue(
          median < 25, "median wait after the last bulk finished: " + median + " ms " + waits);
    } finally {
      sink.close();
    }
  }

  @SuppressWarnings("unchecked")
  private static <T> T getField(Object target, String name, Class<T> type) throws Exception {
    Class<?> cls = target.getClass();
    while (cls != null) {
      try {
        Field f = cls.getDeclaredField(name);
        f.setAccessible(true);
        return (T) f.get(target);
      } catch (NoSuchFieldException e) {
        cls = cls.getSuperclass();
      }
    }
    throw new NoSuchFieldException(name);
  }

  private ElasticSearchBulkSink.CustomBulkProcessor getCustomBulkProcessor(
      ElasticSearchBulkSink sink) throws Exception {
    Field f = ElasticSearchBulkSink.class.getDeclaredField("bulkProcessor");
    f.setAccessible(true);
    return (ElasticSearchBulkSink.CustomBulkProcessor) f.get(sink);
  }
}
