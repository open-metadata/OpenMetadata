package org.openmetadata.service.apps.bundles.searchIndex;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.openmetadata.service.workflows.searchIndex.ReindexingUtil.ENTITY_TYPE_KEY;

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
import org.openmetadata.service.search.opensearch.OpenSearchClient;
import os.org.opensearch.client.opensearch.core.bulk.BulkOperation;

@ExtendWith(MockitoExtension.class)
class OpenSearchBulkSinkSimpleTest {

  @Mock private SearchRepository searchRepository;
  @Mock private OpenSearchClient searchClient;
  @Mock private os.org.opensearch.client.opensearch.OpenSearchClient restHighLevelClient;
  @Mock private IndexMapping indexMapping;

  private OpenSearchBulkSink openSearchBulkSink;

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

    // Create the sink
    openSearchBulkSink = new OpenSearchBulkSink(searchRepository, 10, 2, 1000000L);
  }

  @Test
  void testSinkCreation() {
    assertNotNull(openSearchBulkSink);
    assertEquals(10, openSearchBulkSink.getBatchSize());
    assertEquals(2, openSearchBulkSink.getConcurrentRequests());
  }

  @Test
  void testGetStats() {
    StepStats stats = openSearchBulkSink.getStats();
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
      openSearchBulkSink.write(entities, Map.of(ENTITY_TYPE_KEY, Entity.ONTOLOGY_CONCEPT));
      var stats = openSearchBulkSink.getStats();
      assertEquals(2, stats.getSuccessRecords());
      assertEquals(2, stats.getTotalRecords());
    } finally {
      openSearchBulkSink.close();
    }
  }

  @Test
  void testUpdateConfiguration() {
    openSearchBulkSink.updateBatchSize(20);
    assertEquals(20, openSearchBulkSink.getBatchSize());

    openSearchBulkSink.updateConcurrentRequests(5);
    assertEquals(5, openSearchBulkSink.getConcurrentRequests());
  }

  /**
   * Regression: when the bulk processor's concurrentRequestSemaphore is exhausted (e.g., a
   * leaked async future never released its permit), the bounded {@code tryAcquire} must record
   * the bulk as a permanent failure, leave {@code activeBulkRequests} at zero, and decrement the
   * pending-bulk-requests metric. Previously the unbounded {@code acquire()} would park the
   * caller forever and the entire pipeline froze at a fixed record count.
   */
  @Test
  void semaphoreTimeoutRecordsPermanentFailureWithoutIncrementingActiveRequests() throws Exception {
    // A zero bulk lifetime means its flush cannot wait at all for a free slot.
    OpenSearchBulkSink sink =
        new OpenSearchBulkSink(
            searchRepository, 10, 2, 1000000L, new BulkRetryPolicy(3, 100, 10_000, 0));
    try {
      OpenSearchBulkSink.CustomBulkProcessor processor = getCustomBulkProcessor(sink);

      // Drain the semaphore so flushInternal cannot acquire a permit. The sink was constructed
      // with concurrentRequests=2 (see setUp), so drain both.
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
          OpenSearchBulkSink.CustomBulkProcessor.class.getDeclaredMethod("flushInternal");
      flushInternal.setAccessible(true);
      flushInternal.invoke(processor);

      // Permanent failure recorded — the 1 op we put in the buffer is now counted as failed.
      assertEquals(failedBefore + 1, totalFailed.get(), "totalFailed must increment on timeout");
      // Active bulk count must stay at the pre-flush value: we never entered the in-flight state.
      assertEquals(
          activeBefore,
          activeBulkRequests.get(),
          "activeBulkRequests must not increment when semaphore acquire times out");
      // Permits unchanged — the failed acquire path must NOT release a permit it never took.
      assertEquals(
          permitsBefore,
          semaphore.availablePermits(),
          "permits must not change when tryAcquire returns false");
      // Buffer drained — the failed batch shouldn't sit around to be re-flushed.
      assertTrue(buffer.isEmpty(), "buffer should be cleared after permanent failure");
    } finally {
      sink.close();
    }
  }

  @Test
  void liveWritesBuildDocumentsOffTheReindexPool() throws Exception {
    OpenSearchBulkSink live = new OpenSearchBulkSink(searchRepository, 10, 2, 1000000L);
    OpenSearchBulkSink reindex =
        new OpenSearchBulkSink(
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

  @SuppressWarnings("unchecked")
  /**
   * A flush returns as the last in-flight bulk finishes, not at the waiter's next polling tick. A
   * CSV import flushes after every batch; 100 ms ticks cost it about 200 ms a batch. The median
   * over several trials keeps one slow trial on a busy machine from failing the test.
   */
  @Test
  void aFlushReturnsAsSoonAsTheLastInFlightBulkFinishes() throws Exception {
    OpenSearchBulkSink sink = new OpenSearchBulkSink(searchRepository, 10, 2, 1000000L);
    try {
      OpenSearchBulkSink.CustomBulkProcessor processor = getCustomBulkProcessor(sink);
      BulkSendPermits sendPermits = getField(processor, "sendPermits", BulkSendPermits.class);
      Semaphore slots = getField(sendPermits, "processorSlots", Semaphore.class);
      AtomicInteger active = getField(processor, "activeBulkRequests", AtomicInteger.class);
      Method finishBulk =
          OpenSearchBulkSink.CustomBulkProcessor.class.getDeclaredMethod("finishBulk");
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

  private OpenSearchBulkSink.CustomBulkProcessor getCustomBulkProcessor(OpenSearchBulkSink sink)
      throws Exception {
    Field f = OpenSearchBulkSink.class.getDeclaredField("bulkProcessor");
    f.setAccessible(true);
    return (OpenSearchBulkSink.CustomBulkProcessor) f.get(sink);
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
}
