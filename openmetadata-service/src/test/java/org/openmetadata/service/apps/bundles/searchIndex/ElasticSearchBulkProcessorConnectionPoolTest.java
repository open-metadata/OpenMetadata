package org.openmetadata.service.apps.bundles.searchIndex;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import es.co.elastic.clients.elasticsearch.core.bulk.BulkOperation;
import java.lang.reflect.Field;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.service.configuration.elasticsearch.ElasticSearchConfiguration;
import org.openmetadata.service.search.elasticsearch.ElasticSearchClient;

/**
 * Drives the real Elasticsearch client and its HC5 connection pool against a slow node: the reindex
 * must get slower when the cluster does, never drop documents.
 */
class ElasticSearchBulkProcessorConnectionPoolTest {
  private static final String INDEX = "query_search_index";

  @Test
  void slowClusterNeverMakesBulksWaitForAPooledConnection() throws Exception {
    BulkCircuitBreaker breaker = new BulkCircuitBreaker(5, 30_000, 10_000);
    try (FakeSearchCluster cluster = FakeSearchCluster.start(1_200);
        ProcessorRun run =
            ProcessorRun.start(
                cluster.configuration(searchType(), 5, 1), 10, breaker, retries(5, 100))) {
      run.index(9);

      assertTrue(run.processor().flushAndWait(60, TimeUnit.SECONDS));
      assertEquals(0, run.failed().get(), "no bulk may fail because the pool was busy");
      assertEquals(9, run.succeeded().get());
      assertEquals(9, cluster.indexedDocuments());
      assertTrue(
          cluster.maxConcurrentBulks() <= 3,
          "a 5-connection pool leaves 2 for searches, so at most 3 bulks may be in flight");
      assertEquals(BulkCircuitBreaker.State.CLOSED, breaker.getState());
    }
  }

  @Test
  void openCircuitPausesBulksUntilTheClusterRecovers() throws Exception {
    BulkCircuitBreaker breaker = new BulkCircuitBreaker(2, 30_000, 200);
    try (FakeSearchCluster cluster = FakeSearchCluster.start(50);
        ProcessorRun run =
            ProcessorRun.start(
                cluster.configuration(searchType(), 20, 5), 4, breaker, retries(5, 50))) {
      // The ES client sends a repeatable body, so HC5 re-executes a 429 once by itself; reject
      // that resend too so the processor sees four failed bulks, as it would on a saturated node.
      cluster.rejectNextBulks(8);
      run.index(8);

      assertTrue(run.processor().flushAndWait(30, TimeUnit.SECONDS));
      assertEquals(8, cluster.rejectedBulks(), "four bulks rejected twice open the circuit");
      assertEquals(0, run.failed().get(), "an open circuit must pause bulks, not drop them");
      assertEquals(8, run.succeeded().get());
      assertEquals(8, cluster.indexedDocuments());
      assertEquals(BulkCircuitBreaker.State.CLOSED, breaker.getState());
    }
  }

  @Test
  void circuitThatStaysOpenFailsItsBulksOnceTheirDeadlinePasses() throws Exception {
    BulkCircuitBreaker breaker = new BulkCircuitBreaker(2, 30_000, 100);
    try (FakeSearchCluster cluster = FakeSearchCluster.start(20);
        ProcessorRun run =
            ProcessorRun.start(
                cluster.configuration(searchType(), 20, 5),
                3,
                breaker,
                new BulkRetryPolicy(1, 50, 1_000, 500))) {
      cluster.rejectNextBulks(Integer.MAX_VALUE);
      run.index(3);

      assertTrue(run.processor().flushAndWait(30, TimeUnit.SECONDS));
      assertEquals(3, run.failed().get(), "a cluster that never recovers must still end the run");
      assertEquals(0, cluster.indexedDocuments());
    }
  }

  @Test
  void closingWhileBulksArePausedRecordsThemAsFailedInsteadOfLosingThem() throws Exception {
    BulkCircuitBreaker breaker = new BulkCircuitBreaker(1, 30_000, 300);
    try (FakeSearchCluster cluster = FakeSearchCluster.start(20);
        ProcessorRun run =
            ProcessorRun.start(
                cluster.configuration(searchType(), 20, 5), 2, breaker, retries(5, 50))) {
      cluster.rejectNextBulks(Integer.MAX_VALUE);
      run.index(2);
      await()
          .atMost(Duration.ofSeconds(5))
          .until(() -> breaker.getState() != BulkCircuitBreaker.State.CLOSED);

      assertFalse(run.processor().awaitClose(1, TimeUnit.SECONDS));
      await()
          .atMost(Duration.ofSeconds(10))
          .untilAsserted(() -> assertEquals(2, run.failed().get()));
    }
  }

  @Test
  void aFlushWaitingForPermitsDoesNotStopPausedBulksFromResuming() throws Exception {
    BulkCircuitBreaker breaker = new BulkCircuitBreaker(1, 30_000, 600);
    BulkProcessorSettings settings =
        new BulkProcessorSettings(2, 1_048_576L, 2, 500L, retries(5, 50));
    try (FakeSearchCluster cluster = FakeSearchCluster.start(50);
        ProcessorRun run =
            ProcessorRun.start(cluster.configuration(searchType(), 20, 5), settings, breaker)) {
      // HC5 re-sends each 429 once on this client, so reject both copies of the two bulks.
      cluster.rejectNextBulks(4);

      // Two full bulks are rejected and pause holding both send permits; the fifth document then
      // waits for a permit inside a flush while the periodic flush queues up behind it.
      run.index(5);

      assertTrue(run.processor().flushAndWait(30, TimeUnit.SECONDS));
      assertEquals(0, run.failed().get(), "paused bulks must resume while a flush waits");
      assertEquals(5, run.succeeded().get());
      assertEquals(5, cluster.indexedDocuments());
    }
  }

  @Test
  void aBackoffLongerThanTheBulksDeadlineFailsTheBulkInsteadOfParkingIt() throws Exception {
    BulkCircuitBreaker breaker = new BulkCircuitBreaker(100, 30_000, 100);
    try (FakeSearchCluster cluster = FakeSearchCluster.start(20);
        ProcessorRun run =
            ProcessorRun.start(
                cluster.configuration(searchType(), 20, 5),
                2,
                breaker,
                new BulkRetryPolicy(5, 10_000, 10_000, 500))) {
      cluster.rejectNextBulks(Integer.MAX_VALUE);
      run.index(2);

      assertTrue(
          run.processor().flushAndWait(5, TimeUnit.SECONDS),
          "a retry that would end after the bulk's deadline must not be scheduled");
      assertEquals(2, run.failed().get());
    }
  }

  @Test
  void aFailedProbeDoesNotGiveItsBulkAFreshPause() throws Exception {
    BulkCircuitBreaker breaker = new BulkCircuitBreaker(1, 30_000, 100);
    try (FakeSearchCluster cluster = FakeSearchCluster.start(20);
        ProcessorRun run =
            ProcessorRun.start(
                cluster.configuration(searchType(), 20, 5),
                1,
                breaker,
                new BulkRetryPolicy(1_000, 10, 10, 500))) {
      cluster.rejectNextBulks(Integer.MAX_VALUE);
      run.index(1);

      assertTrue(
          run.processor().flushAndWait(4, TimeUnit.SECONDS),
          "probes that keep failing must not keep the bulk alive past its deadline");
      assertEquals(1, run.failed().get());
    }
  }

  @Test
  void anInterruptedCloseStillShutsTheSchedulerDown() throws Exception {
    BulkCircuitBreaker breaker = new BulkCircuitBreaker(5, 30_000, 10_000);
    try (FakeSearchCluster cluster = FakeSearchCluster.start(2_000);
        ProcessorRun run =
            ProcessorRun.start(
                cluster.configuration(searchType(), 20, 5), 2, breaker, retries(5, 50))) {
      run.index(1);
      Thread closer = Thread.ofPlatform().start(() -> closeQuietly(run));
      await()
          .atMost(Duration.ofSeconds(5))
          .until(() -> closer.getState() == Thread.State.TIMED_WAITING);

      closer.interrupt();
      closer.join(5_000);

      assertTrue(run.scheduler().isShutdown(), "an interrupted close must not leak the scheduler");
    }
  }

  private static void closeQuietly(ProcessorRun run) {
    try {
      run.processor().awaitClose(30, TimeUnit.SECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  @Test
  void liveWritesKeepFlowingWhileAReindexWaitsOutAnOpenCircuit() throws Exception {
    BulkCircuitBreaker reindexBreaker = new BulkCircuitBreaker(1, 30_000, 2_000);
    try (FakeSearchCluster cluster = FakeSearchCluster.start(20);
        ProcessorRun reindex =
            ProcessorRun.start(
                cluster.configuration(searchType(), 5, 5),
                new BulkProcessorSettings(1, 1_048_576L, 3, 60_000L, retries(5, 50)),
                reindexBreaker);
        ProcessorRun live =
            ProcessorRun.startOn(
                reindex.client(),
                new BulkProcessorSettings(1, 1_048_576L, 1, 60_000L, BulkRetryPolicy.LIVE),
                new BulkCircuitBreaker(5, 30_000, 10_000))) {
      // A 5-connection pool gives the server 3 bulk permits. The reindex sends 3 bulks, they are
      // rejected, and its retries pause behind the open circuit until the probe 2 s later.
      // HC5 re-sends each 429 once on this client, so reject both copies of every bulk.
      cluster.rejectNextBulks(6);
      reindex.index(3);
      await()
          .atMost(Duration.ofSeconds(5))
          .until(() -> reindexBreaker.getState() == BulkCircuitBreaker.State.OPEN);

      assertTimeoutPreemptively(
          Duration.ofMillis(1_500),
          () -> {
            live.index(1);
            assertTrue(live.processor().flushAndWait(1, TimeUnit.SECONDS));
          },
          "a reindex waiting out an open circuit must not hold the connections live writes need");
      assertEquals(1, live.succeeded().get());
    }
  }

  @Test
  void aBulkThatNeverGetsAConnectionLeavesTheProbeToTheNextBulk() throws Exception {
    BulkCircuitBreaker breaker = new BulkCircuitBreaker(1, 30_000, 1_000);
    try (FakeSearchCluster cluster = FakeSearchCluster.start(20);
        ProcessorRun run =
            ProcessorRun.start(
                cluster.configuration(searchType(), 5, 5),
                1,
                breaker,
                new BulkRetryPolicy(5, 50, 1_000, 500))) {
      breaker.recordFailure();
      await().atMost(Duration.ofSeconds(5)).until(() -> breaker.millisUntilProbe() == 0);
      BulkConnectionBudget budget = run.client().getBulkConnectionBudget();

      // Other writers hold every connection, so the first bulk reaches its deadline unsent.
      holdConnections(budget, budget.permits());
      run.index(1);
      releaseConnections(budget, budget.permits());
      run.index(1);

      assertTrue(run.processor().flushAndWait(5, TimeUnit.SECONDS));
      assertEquals(1, run.failed().get(), "the bulk that never got a connection fails");
      assertEquals(1, run.succeeded().get(), "the next bulk must be free to probe");
      assertEquals(1, cluster.indexedDocuments());
      assertEquals(BulkCircuitBreaker.State.CLOSED, breaker.getState());
    }
  }

  @Test
  void anInterruptedWaitForAConnectionFailsTheBulkAndKeepsTheInterrupt() throws Exception {
    BulkCircuitBreaker breaker = new BulkCircuitBreaker(5, 30_000, 10_000);
    try (FakeSearchCluster cluster = FakeSearchCluster.start(20);
        ProcessorRun run =
            ProcessorRun.start(
                cluster.configuration(searchType(), 5, 5), 1, breaker, retries(5, 50))) {
      BulkConnectionBudget budget = run.client().getBulkConnectionBudget();
      holdConnections(budget, budget.permits());
      AtomicBoolean interruptKept = new AtomicBoolean();
      Thread producer =
          Thread.ofPlatform()
              .start(
                  () -> {
                    run.index(1);
                    interruptKept.set(Thread.currentThread().isInterrupted());
                  });
      await()
          .atMost(Duration.ofSeconds(5))
          .until(() -> producer.getState() == Thread.State.TIMED_WAITING);

      producer.interrupt();
      producer.join(5_000);
      releaseConnections(budget, budget.permits());

      assertEquals(1, run.failed().get(), "an interrupted bulk is recorded, not left pending");
      assertTrue(interruptKept.get(), "the producer must still see its interrupt");
      assertTrue(run.processor().flushAndWait(5, TimeUnit.SECONDS), "the bulk frees its slot");
      assertEquals(0, cluster.indexedDocuments());
    }
  }

  private static void holdConnections(BulkConnectionBudget budget, int connections)
      throws InterruptedException {
    for (int i = 0; i < connections; i++) {
      assertTrue(budget.tryAcquire(0, TimeUnit.MILLISECONDS));
    }
  }

  private static void releaseConnections(BulkConnectionBudget budget, int connections) {
    for (int i = 0; i < connections; i++) {
      budget.release();
    }
  }

  @Test
  void itemsRejectedForIndexingCapacityAreReSentInsteadOfRecordedAsFailed() throws Exception {
    BulkCircuitBreaker breaker = new BulkCircuitBreaker(5, 30_000, 10_000);
    try (FakeSearchCluster cluster = FakeSearchCluster.start(20);
        ProcessorRun run =
            ProcessorRun.start(
                cluster.configuration(searchType(), 20, 5), 2, breaker, retries(5, 50))) {
      // HTTP 200 with every item carrying its own 429: the request reached the cluster, but it had
      // no indexing-pressure budget left for the documents.
      cluster.rejectItemsInNextBulks(2);
      run.index(2);

      assertTrue(run.processor().flushAndWait(30, TimeUnit.SECONDS));
      assertEquals(2, cluster.rejectedItems());
      assertEquals(
          0,
          run.failed().get(),
          "an item the cluster had no capacity for is not a document that failed to index");
      assertEquals(2, run.succeeded().get());
      assertEquals(2, cluster.indexedDocuments());
    }
  }

  @Test
  void itemsStillRejectedWhenTheRetryBudgetRunsOutAreRecordedAsFailed() throws Exception {
    BulkCircuitBreaker breaker = new BulkCircuitBreaker(5, 30_000, 10_000);
    try (FakeSearchCluster cluster = FakeSearchCluster.start(20);
        ProcessorRun run =
            ProcessorRun.start(
                cluster.configuration(searchType(), 20, 5), 2, breaker, retries(2, 50))) {
      cluster.rejectItemsInNextBulks(Integer.MAX_VALUE);
      run.index(1);

      assertTrue(run.processor().flushAndWait(30, TimeUnit.SECONDS));
      assertEquals(1, run.failed().get(), "a run must still end when the cluster never recovers");
      assertEquals(0, cluster.indexedDocuments());
      assertEquals(3, cluster.rejectedItems(), "the first send plus two retries");
    }
  }

  @Test
  void closingWhileItemsAwaitAReSendCountsEachDocumentOnce() throws Exception {
    BulkCircuitBreaker breaker = new BulkCircuitBreaker(5, 30_000, 10_000);
    try (FakeSearchCluster cluster = FakeSearchCluster.start(3_000);
        ProcessorRun run =
            ProcessorRun.start(
                cluster.configuration(searchType(), 20, 5),
                new BulkProcessorSettings(2, 1_048_576L, 2, 60_000L, retries(5, 50)),
                breaker)) {
      // One bulk that settles both ways: the cluster writes the second document and turns the
      // first away for capacity. awaitClose shuts the scheduler down while that bulk is still on
      // the wire, so the re-send the first item needs is refused the moment the response lands.
      cluster.rejectFirstItemInNextBulks(1);
      run.index(2);

      assertFalse(run.processor().awaitClose(1, TimeUnit.SECONDS));

      await()
          .atMost(Duration.ofSeconds(10))
          .untilAsserted(
              () -> {
                assertEquals(
                    1,
                    run.failed().get(),
                    "only the item awaiting a re-send fails, succeeded=" + run.succeeded().get());
                assertEquals(1, run.succeeded().get(), "the item the cluster wrote succeeds");
              });
      assertEquals(1, cluster.indexedDocuments());
      assertEquals(1, cluster.rejectedItems());
    }
  }

  @Test
  void aFloodStageBlockFailsItsItemsAtOnceAndNoFurtherBulkIsSent() throws Exception {
    BulkCircuitBreaker breaker = new BulkCircuitBreaker(5, 30_000, 10_000);
    List<String> blocks = new CopyOnWriteArrayList<>();
    try (FakeSearchCluster cluster = FakeSearchCluster.start(20);
        ProcessorRun run =
            ProcessorRun.start(
                cluster.configuration(searchType(), 20, 5), 2, breaker, retries(5, 50))) {
      run.writeBlock().arm(blocks::add);
      cluster.blockWritesForDisk(true);
      run.index(1);

      assertTrue(run.processor().flushAndWait(30, TimeUnit.SECONDS));
      assertEquals(1, cluster.rejectedItems(), "a 429 from a full disk is not re-sent");
      assertEquals(1, run.failed().get());
      await().atMost(Duration.ofSeconds(5)).until(() -> blocks.size() == 1);
      assertTrue(blocks.getFirst().contains("flood-stage"), blocks.getFirst());

      run.index(3);

      assertTrue(run.processor().flushAndWait(30, TimeUnit.SECONDS));
      assertEquals(1, cluster.bulksReceived(), "once blocked, later bulks fail without a send");
      assertEquals(4, run.failed().get());
      assertEquals(1, blocks.size(), "the block is reported once");
    }
  }

  /**
   * A worker waits for its items to be counted, then completes its partition. The block must be
   * known by then, or the partition completes and its entity can be promoted from an incomplete
   * staged index.
   */
  @Test
  void aBlockedItemIsCountedOnlyOnceTheSinkKnowsOfTheBlock() throws Exception {
    BulkCircuitBreaker breaker = new BulkCircuitBreaker(5, 30_000, 10_000);
    AtomicReference<String> blockKnownWhenCounted = new AtomicReference<>("never counted");
    try (FakeSearchCluster cluster = FakeSearchCluster.start(20);
        ProcessorRun run =
            ProcessorRun.start(
                cluster.configuration(searchType(), 20, 5), 2, breaker, retries(5, 50))) {
      run.writeBlock().arm(reason -> {});
      run.processor()
          .setFailureCallback(
              (entityType, entityId, entityFqn, errorMessage, stage) ->
                  blockKnownWhenCounted.set(run.writeBlock().blockedReason()));
      cluster.blockWritesForDisk(true);
      run.index(1);

      assertTrue(run.processor().flushAndWait(30, TimeUnit.SECONDS));
      assertNotNull(blockKnownWhenCounted.get(), "the item was counted before the block was known");
      assertTrue(blockKnownWhenCounted.get().contains("flood-stage"), blockKnownWhenCounted.get());
    }
  }

  @Test
  void aSinkNobodyArmedDoesNotReSendABlockedItemAndSendsAgainOnceTheBlockLifts() throws Exception {
    BulkCircuitBreaker breaker = new BulkCircuitBreaker(5, 30_000, 10_000);
    try (FakeSearchCluster cluster = FakeSearchCluster.start(20);
        ProcessorRun run =
            ProcessorRun.start(
                cluster.configuration(searchType(), 20, 5), 2, breaker, retries(5, 50))) {
      cluster.blockWritesForDisk(true);
      run.index(1);
      assertTrue(run.processor().flushAndWait(30, TimeUnit.SECONDS));
      assertEquals(1, cluster.rejectedItems());
      assertEquals(1, run.failed().get());

      cluster.blockWritesForDisk(false);
      run.index(1);

      assertTrue(run.processor().flushAndWait(30, TimeUnit.SECONDS));
      assertEquals(1, cluster.indexedDocuments(), "live writes resume once disk is freed");
      assertEquals(1, run.succeeded().get());
      assertNull(run.writeBlock().blockedReason());
    }
  }

  @Test
  void aBulkRefusedByAReadOnlyClusterStopsTheSink() throws Exception {
    BulkCircuitBreaker breaker = new BulkCircuitBreaker(5, 30_000, 10_000);
    List<String> blocks = new CopyOnWriteArrayList<>();
    try (FakeSearchCluster cluster = FakeSearchCluster.start(20);
        ProcessorRun run =
            ProcessorRun.start(
                cluster.configuration(searchType(), 20, 5), 2, breaker, retries(5, 50))) {
      run.writeBlock().arm(blocks::add);
      cluster.makeClusterReadOnly(true);
      run.index(1);

      assertTrue(run.processor().flushAndWait(30, TimeUnit.SECONDS));
      await().atMost(Duration.ofSeconds(5)).until(() -> blocks.size() == 1);
      assertTrue(blocks.getFirst().contains("cluster read-only"), blocks.getFirst());
      assertEquals(1, cluster.bulksReceived());
      assertEquals(1, run.failed().get());
    }
  }

  private static BulkRetryPolicy retries(int maxRetries, long initialBackoffMillis) {
    return new BulkRetryPolicy(maxRetries, initialBackoffMillis, 1_000L);
  }

  private static ElasticSearchConfiguration.SearchType searchType() {
    return ElasticSearchConfiguration.SearchType.ELASTICSEARCH;
  }

  private record ProcessorRun(
      ElasticSearchBulkSink.CustomBulkProcessor processor,
      AtomicLong succeeded,
      AtomicLong failed,
      ClusterWriteBlockLatch writeBlock,
      ElasticSearchClient client,
      boolean ownsClient)
      implements AutoCloseable {

    static ProcessorRun start(
        ElasticSearchConfiguration configuration,
        int concurrentRequests,
        BulkCircuitBreaker breaker,
        BulkRetryPolicy retryPolicy) {
      return start(
          configuration,
          new BulkProcessorSettings(1, 1_048_576L, concurrentRequests, 60_000L, retryPolicy),
          breaker);
    }

    static ProcessorRun start(
        ElasticSearchConfiguration configuration,
        BulkProcessorSettings settings,
        BulkCircuitBreaker breaker) {
      return create(new ElasticSearchClient(configuration), settings, breaker, true);
    }

    /** A processor on a client another run owns, sharing that client's connection budget. */
    static ProcessorRun startOn(
        ElasticSearchClient client, BulkProcessorSettings settings, BulkCircuitBreaker breaker) {
      return create(client, settings, breaker, false);
    }

    private static ProcessorRun create(
        ElasticSearchClient client,
        BulkProcessorSettings settings,
        BulkCircuitBreaker breaker,
        boolean ownsClient) {
      AtomicLong succeeded = new AtomicLong();
      AtomicLong failed = new AtomicLong();
      ClusterWriteBlockLatch writeBlock = new ClusterWriteBlockLatch();
      ElasticSearchBulkSink.CustomBulkProcessor processor =
          new ElasticSearchBulkSink.CustomBulkProcessor(
              client,
              settings,
              new BulkProcessorCounters(
                  new AtomicLong(), succeeded, failed, new AtomicLong(), () -> {}),
              breaker,
              writeBlock);
      return new ProcessorRun(processor, succeeded, failed, writeBlock, client, ownsClient);
    }

    ScheduledExecutorService scheduler() throws ReflectiveOperationException {
      Field field = processor.getClass().getDeclaredField("scheduler");
      field.setAccessible(true);
      return (ScheduledExecutorService) field.get(processor);
    }

    void index(int documents) {
      for (int i = 0; i < documents; i++) {
        String docId = "query-" + i;
        processor.add(
            BulkOperation.of(
                op -> op.index(idx -> idx.index(INDEX).id(docId).document(Map.of("id", docId)))));
      }
    }

    @Override
    public void close() throws Exception {
      try {
        processor.awaitClose(10, TimeUnit.SECONDS);
      } finally {
        if (ownsClient) {
          // ElasticSearchClient.close() leaves the low-level client open; close its transport.
          client.getNewClient()._transport().close();
        }
      }
    }
  }
}
