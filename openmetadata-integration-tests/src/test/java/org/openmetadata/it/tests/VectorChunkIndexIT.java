package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import es.co.elastic.clients.elasticsearch.ElasticsearchClient;
import es.co.elastic.clients.json.jackson.JacksonJsonpMapper;
import es.co.elastic.clients.transport.rest5_client.Rest5ClientTransport;
import es.co.elastic.clients.transport.rest5_client.low_level.Rest5Client;
import java.io.IOException;
import java.lang.reflect.Constructor;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.apache.hc.core5.http.HttpHost;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.configuration.LLMConfiguration;
import org.openmetadata.schema.configuration.LLMEmbeddingsConfig;
import org.openmetadata.schema.configuration.LLMGoogleConfig;
import org.openmetadata.schema.configuration.LLMGoogleEmbeddingConfig;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.clients.llm.LlmConfigHolder;
import org.openmetadata.service.search.SearchAccessDecision;
import org.openmetadata.service.search.vector.AbstractVectorIndexService;
import org.openmetadata.service.search.vector.ChunkIndexCleanup;
import org.openmetadata.service.search.vector.ChunkSetHealRunner;
import org.openmetadata.service.search.vector.ElasticSearchVectorService;
import org.openmetadata.service.search.vector.OpenSearchVectorService;
import org.openmetadata.service.search.vector.VectorDocBuilder;
import org.openmetadata.service.search.vector.VectorEmbeddingHandler;
import org.openmetadata.service.search.vector.VectorIndexService.ChunkHit;
import org.openmetadata.service.search.vector.VectorIndexService.ChunkSetsBounded;
import org.openmetadata.service.search.vector.VectorIndexService.DeletedEntityChunksRemoved;
import org.openmetadata.service.search.vector.VectorIndexService.LiveEntities;
import org.openmetadata.service.search.vector.VectorSearchParameters;
import org.openmetadata.service.search.vector.client.EmbeddingClient;
import org.openmetadata.service.search.vector.utils.EmbeddedEntityTypes;
import org.openmetadata.service.security.policyevaluator.CompiledRule;
import org.openmetadata.service.security.policyevaluator.SubjectContext;
import org.openmetadata.service.security.policyevaluator.SubjectContext.PolicyContext;
import org.opensearch.testcontainers.OpenSearchContainer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.testcontainers.elasticsearch.ElasticsearchContainer;
import org.testcontainers.utility.DockerImageName;
import os.org.opensearch.client.opensearch.OpenSearchClient;
import os.org.opensearch.client.transport.httpclient5.ApacheHttpClient5TransportBuilder;

/**
 * The chunk index is one implementation for both engines, and an engine supplies only its request
 * dialect. A mocked transport cannot tell whether a real engine accepts that dialect, so each
 * scenario runs here against OpenSearch and against Elasticsearch. The scenarios of one engine
 * share its cluster and its staged-recreate state, so they run one at a time.
 */
class VectorChunkIndexIT {

  private static final String QUESTION = "which table holds online orders";
  private static final Logger LOG = LoggerFactory.getLogger(VectorChunkIndexIT.class);
  private static final int CASCADE_SIZE = 200;
  private static final int LAST_VERSION_WITHOUT_ACCESS_FIELDS = 8;
  // OrderedLaneExecutor runs at most 32 lanes.
  private static final int MAX_LANES = 32;

  // A server registers each entity type as its repository starts, and the vector handler skips an
  // entity whose type it cannot read. This JVM starts no repository, so the table type is
  // registered here.
  static {
    EntityInterface.CANONICAL_ENTITY_NAME_MAP.putIfAbsent(Entity.TABLE, Entity.TABLE);
  }

  /** Returns one vector for any text and counts the texts it is asked to embed. */
  private static final class CountingProvider extends EmbeddingClient {
    private final AtomicInteger textsEmbedded = new AtomicInteger();
    private volatile boolean failing;
    private float marker = 0.5f;

    @Override
    protected float[] doEmbed(String text) {
      textsEmbedded.incrementAndGet();
      if (failing) {
        throw new IllegalStateException("provider rate limit");
      }
      return new float[] {marker, 0.25f, 0.125f};
    }

    void failing(boolean failing) {
      this.failing = failing;
    }

    @Override
    public int getDimension() {
      return 3;
    }

    @Override
    public String getModelId() {
      return "vector-chunk-index";
    }

    int textsEmbedded() {
      return textsEmbedded.get();
    }
  }

  /**
   * The database the chunk indexes are checked against, as each scenario declares it: every entity
   * is live until a scenario deletes it. The cleanups a promotion starts, and the checks a server
   * schedules, are kept for the scenario to run, so none runs behind another scenario.
   */
  private static final class TestDatabase {
    private final Set<String> deleted = ConcurrentHashMap.newKeySet();
    private final List<Runnable> startedCleanups = new CopyOnWriteArrayList<>();
    private final List<Runnable> scheduledChecks = new CopyOnWriteArrayList<>();
    private volatile boolean unreachable;

    ChunkIndexCleanup cleanup() {
      return cleanupCheckedBy(scheduledChecks);
    }

    /** The cleanups of a server whose scheduled checks go to {@code checks}. */
    ChunkIndexCleanup cleanupCheckedBy(List<Runnable> checks) {
      return new ChunkIndexCleanup(
          this::liveOf, FreeLease::new, startedCleanups::add, (period, check) -> checks.add(check));
    }

    private Set<String> liveOf(String entityType, List<String> ids) {
      if (unreachable) {
        throw new IllegalStateException("the database is unreachable");
      }
      return ids.stream().filter(id -> !deleted.contains(id)).collect(Collectors.toSet());
    }

    void delete(Table table) {
      deleted.add(id(table));
    }

    void unreachable(boolean unreachable) {
      this.unreachable = unreachable;
    }

    /** The server that started them stopped: its cleanups and scheduled checks never run. */
    void forgetStartedCleanups() {
      startedCleanups.clear();
      scheduledChecks.clear();
    }

    int startedCleanups() {
      return startedCleanups.size();
    }

    void runStartedCleanups() {
      List<Runnable> passes = List.copyOf(startedCleanups);
      startedCleanups.clear();
      assertTimeoutPreemptively(Duration.ofMinutes(2), () -> passes.forEach(Runnable::run));
    }
  }

  /** The lease of a cluster with one server. */
  private static final class FreeLease implements ChunkSetHealRunner.Lease {
    @Override
    public boolean tryAcquire() {
      return true;
    }

    @Override
    public void release() {
      // Nothing else waits for it.
    }
  }

  /**
   * The requests a scenario sends, each with the index it addresses: the one in its path, or for a
   * bulk the one its first action names. It can also answer the reads of a chunk header in one
   * index with a 503, as a cluster under load does.
   */
  private static final class RequestLog {
    private static final Pattern BULK_INDEX = Pattern.compile("\"_index\":\"([^\"]+)\"");
    private final List<String> sent = new CopyOnWriteArrayList<>();
    private volatile String unreadableHeaderIndex;
    private final AtomicInteger throttledHeaderReads = new AtomicInteger();
    private volatile Runnable beforeNextBulk;

    void record(String method, String endpoint, String body) {
      sent.add(method + " " + endpoint + " -> " + target(endpoint, body));
    }

    /** The status to answer instead of the cluster, or 0 to send the request on. */
    int injectedStatus(String endpoint, String body) {
      runWriterBeforeABulk(endpoint);
      String index = unreadableHeaderIndex;
      boolean headerRead =
          endpoint.contains("/_mget") && body != null && body.contains("_0\"")
              || endpoint.contains("/_doc/") && endpoint.contains("_0?");
      boolean persistent = index != null && endpoint.startsWith("/" + index + "/") && headerRead;
      boolean throttled =
          headerRead && throttledHeaderReads.getAndUpdate(n -> Math.max(0, n - 1)) > 0;
      return persistent ? 503 : throttled ? 429 : 0;
    }

    private void runWriterBeforeABulk(String endpoint) {
      Runnable writer = beforeNextBulk;
      if (writer != null && endpoint.equals("/_bulk")) {
        beforeNextBulk = null;
        writer.run();
      }
    }

    void throttleNextHeaderReads(int times) {
      throttledHeaderReads.set(times);
    }

    void beforeNextBulk(Runnable writer) {
      beforeNextBulk = writer;
    }

    long headerReadsOf(String index) {
      return sent.stream()
          .filter(request -> request.startsWith("POST /" + index + "/_mget"))
          .count();
    }

    void failHeaderReadsOf(String index) {
      unreadableHeaderIndex = index;
    }

    void acceptHeaderReads() {
      unreadableHeaderIndex = null;
    }

    void clear() {
      sent.clear();
    }

    long countTo(String index) {
      return sent.stream().filter(request -> request.endsWith("-> " + index)).count();
    }

    long deletesByQuery() {
      return sent.stream().filter(request -> request.contains("/_delete_by_query")).count();
    }

    private static String target(String endpoint, String body) {
      String index = endpoint.substring(1).split("[/?]")[0];
      if ("_bulk".equals(index) && body != null) {
        Matcher named = BULK_INDEX.matcher(body);
        index = named.find() ? named.group(1) : index;
      }
      return index;
    }

    @Override
    public String toString() {
      return String.join("\n", sent);
    }
  }

  private static final class CountedOpenSearchVectorService extends OpenSearchVectorService {
    private final RequestLog requests;

    CountedOpenSearchVectorService(
        OpenSearchClient client,
        EmbeddingClient provider,
        RequestLog requests,
        ChunkIndexCleanup cleanup) {
      super(client, provider, cleanup);
      this.requests = requests;
    }

    @Override
    protected RawResponse performRequest(String method, String endpoint, String body)
        throws IOException {
      requests.record(method, endpoint, body);
      int injected = requests.injectedStatus(endpoint, body);
      return injected > 0
          ? injectedResponse(injected)
          : super.performRequest(method, endpoint, body);
    }

    // The response record's constructor is protected, so a subclass outside its package builds it
    // reflectively.
    private static RawResponse injectedResponse(int status) throws IOException {
      try {
        Constructor<RawResponse> constructor =
            RawResponse.class.getDeclaredConstructor(int.class, String.class);
        constructor.setAccessible(true);
        return constructor.newInstance(status, "{\"error\":\"injected\"}");
      } catch (ReflectiveOperationException e) {
        throw new IOException("Could not build a " + status + " response", e);
      }
    }
  }

  private static final class CountedElasticSearchVectorService extends ElasticSearchVectorService {
    private final RequestLog requests;

    CountedElasticSearchVectorService(
        ElasticsearchClient client,
        EmbeddingClient provider,
        RequestLog requests,
        ChunkIndexCleanup cleanup) {
      super(client, provider, cleanup);
      this.requests = requests;
    }

    @Override
    protected RawResponse performRequest(String method, String endpoint, String body)
        throws IOException {
      requests.record(method, endpoint, body);
      int injected = requests.injectedStatus(endpoint, body);
      return injected > 0
          ? injectedResponse(injected)
          : super.performRequest(method, endpoint, body);
    }

    // The response record's constructor is protected, so a subclass outside its package builds it
    // reflectively.
    private static RawResponse injectedResponse(int status) throws IOException {
      try {
        Constructor<RawResponse> constructor =
            RawResponse.class.getDeclaredConstructor(int.class, String.class);
        constructor.setAccessible(true);
        return constructor.newInstance(status, "{\"error\":\"injected\"}");
      } catch (ReflectiveOperationException e) {
        throw new IOException("Could not build a " + status + " response", e);
      }
    }
  }

  @Nested
  @TestInstance(TestInstance.Lifecycle.PER_CLASS)
  @Execution(ExecutionMode.SAME_THREAD)
  class OnOpenSearch {
    private final CountingProvider provider = new CountingProvider();
    private final OpenSearchContainer<?> container =
        new OpenSearchContainer<>(DockerImageName.parse("opensearchproject/opensearch:3.10.1"))
            .withStartupTimeout(Duration.ofMinutes(5))
            .withEnv("DISABLE_SECURITY_PLUGIN", "true")
            .withEnv("DISABLE_INSTALL_DEMO_CONFIG", "true")
            .withEnv("OPENSEARCH_INITIAL_ADMIN_PASSWORD", "Test@12345")
            .withEnv("OPENSEARCH_JAVA_OPTS", "-Xms512m -Xmx512m");
    private final RequestLog requests = new RequestLog();
    private final TestDatabase database = new TestDatabase();
    private OpenSearchClient client;
    private OpenSearchVectorService service;
    private OpenSearchVectorService countedService;

    @BeforeAll
    void start() {
      container.start();
      HttpHost host = new HttpHost("http", container.getHost(), container.getMappedPort(9200));
      client =
          new OpenSearchClient(
              ApacheHttpClient5TransportBuilder.builder(host)
                  .setHttpClientConfigCallback(builder -> builder.disableContentCompression())
                  .build());
      service = new OpenSearchVectorService(client, provider, database.cleanup());
      countedService =
          new CountedOpenSearchVectorService(client, provider, requests, database.cleanup());
    }

    @AfterAll
    void stop() throws Exception {
      client._transport().close();
      container.stop();
    }

    @Test
    void capturedSearchDecisionControlsLegacyChunkVisibility() throws Exception {
      assertCapturedSearchDecisionControlsLegacyChunks(service);
    }

    @Test
    void legacyChunksGainPolicyMetadataWithoutEmbedding() {
      String index = "legacy_chunks_" + UUID.randomUUID();
      var upgraded =
          new OpenSearchVectorService(client, provider, database.cleanup()) {
            @Override
            public String getChunkIndexName() {
              return index;
            }
          };
      assertLegacyChunksGainPolicyMetadata(service, upgraded, provider);
    }

    @Test
    void switchingGoogleEmbeddingBackendsRefreshesBothEntityAndChunkVectors() {
      assertSwitchingGoogleEmbeddingBackendsRefreshesBoth(service, provider);
    }

    @Test
    void aFullRecreateServesOnlyTheEntitiesItIndexed() {
      assertAFullRecreateServesOnlyTheEntitiesItIndexed(service, provider);
    }

    @Test
    void aMissedChunkWriteStillPromotesAndTheNextWriteHealsIt() {
      assertAMissedChunkWriteStillPromotesAndTheNextWriteHealsIt(service);
    }

    @Test
    void aProviderOutageOnAFirstRebuildStillPromotes() {
      assertAProviderOutageOnAFirstRebuildStillPromotes(service, provider);
    }

    @Test
    void aDeleteThatFailedInTheGenerationIsRemovedBeforeTheSwap() {
      assertADeleteThatFailedInTheGenerationIsRemovedBeforeTheSwap(service, database);
    }

    @Test
    void aDeleteAnotherServerSentOnlyToTheLiveIndexDoesNotGoLive() {
      assertADeleteAnotherServerSentOnlyToTheLiveIndexDoesNotGoLive(
          service, new OpenSearchVectorService(client, provider, database.cleanup()), database);
    }

    @Test
    void aGenerationTheCheckCannotFinishGoesLiveAndIsSweptOnceLive() {
      assertAGenerationTheCheckCannotFinishGoesLiveAndIsSweptOnceLive(service, database);
    }

    @Test
    void aServerThatSwappedAndStoppedLeavesTheSweepToAnother() {
      List<Runnable> checks = new CopyOnWriteArrayList<>();
      assertAServerThatSwappedAndStoppedLeavesTheSweepToAnother(
          service,
          new OpenSearchVectorService(client, provider, database.cleanupCheckedBy(checks)),
          checks,
          database);
    }

    @Test
    void aGrowthWhoseHeaderFailedLeavesNoChunkBehind() {
      assertAGrowthWhoseHeaderFailedLeavesNoChunkBehind(service);
    }

    @Test
    void aRetriedEmbeddingMergesIntoTheIndexedEntityDocument() {
      assertARetriedEmbeddingMergesIntoTheIndexedEntityDocument(service);
    }

    @Test
    void aDeleteSendsOnlyTheRequestsItsHeaderBoundNeeds() {
      assertADeleteSendsOnlyTheRequestsItsHeaderBoundNeeds(countedService, requests);
    }

    @Test
    void aDeleteThatCannotReadTheHeaderFailsAndKeepsEveryChunk() {
      assertADeleteThatCannotReadTheHeaderFailsAndKeepsEveryChunk(countedService, requests);
    }

    @Test
    void aDeleteRetriesAHeaderReadTheClusterThrottledOnce() {
      assertADeleteRetriesAHeaderReadTheClusterThrottledOnce(countedService, requests);
    }

    @Test
    void writersRacingOnOneEntityKeepTheBound() {
      assertWritersRacingOnOneEntityKeepTheBound(countedService, requests);
    }

    @Test
    void theHealRemovesTheChunksNoHeaderCounts() throws IOException {
      assertTheHealRemovesTheChunksNoHeaderCounts(service);
    }

    @Test
    void aDescendantOfAHardDeleteLosesItsChunks() {
      assertADescendantOfAHardDeleteLosesItsChunks(service);
    }

    @Test
    void aDescendantOfASoftDeleteLosesItsChunks() {
      assertADescendantOfASoftDeleteLosesItsChunks(service);
    }

    @Test
    void aRestoredDescendantGetsItsChunksBack() {
      assertARestoredDescendantGetsItsChunksBack(service);
    }

    @Test
    void theSweepRemovesTheChunksOfDeletedEntitiesOnce() throws IOException {
      assertTheSweepRemovesTheChunksOfDeletedEntitiesOnce(service);
    }

    @Test
    void aCascadeDeletesItsDescendantsChunksInAFewRequestsPerLane() {
      assertACascadeDeletesItsDescendantsChunksInAFewRequestsPerLane(
          service, countedService, requests);
    }
  }

  @Nested
  @TestInstance(TestInstance.Lifecycle.PER_CLASS)
  @Execution(ExecutionMode.SAME_THREAD)
  class OnElasticsearch {
    private final CountingProvider provider = new CountingProvider();
    private final ElasticsearchContainer container =
        new ElasticsearchContainer("docker.elastic.co/elasticsearch/elasticsearch:9.3.0")
            .withEnv("discovery.type", "single-node")
            .withEnv("xpack.security.enabled", "false")
            .withEnv("ES_JAVA_OPTS", "-Xms512m -Xmx512m")
            .withStartupTimeout(Duration.ofMinutes(5));
    private final RequestLog requests = new RequestLog();
    private final TestDatabase database = new TestDatabase();
    private Rest5Client restClient;
    private ElasticsearchClient client;
    private ElasticSearchVectorService service;
    private ElasticSearchVectorService countedService;

    @BeforeAll
    void start() {
      container.start();
      restClient =
          Rest5Client.builder(
                  new HttpHost("http", container.getHost(), container.getMappedPort(9200)))
              .setHttpClientConfigCallback(builder -> builder.disableContentCompression())
              .build();
      client =
          new ElasticsearchClient(new Rest5ClientTransport(restClient, new JacksonJsonpMapper()));
      service = new ElasticSearchVectorService(client, provider, database.cleanup());
      countedService =
          new CountedElasticSearchVectorService(client, provider, requests, database.cleanup());
    }

    @AfterAll
    void stop() throws Exception {
      restClient.close();
      container.stop();
    }

    @Test
    void capturedSearchDecisionControlsLegacyChunkVisibility() throws Exception {
      assertCapturedSearchDecisionControlsLegacyChunks(service);
    }

    @Test
    void legacyChunksGainPolicyMetadataWithoutEmbedding() {
      String index = "legacy_chunks_" + UUID.randomUUID();
      var upgraded =
          new ElasticSearchVectorService(client, provider, database.cleanup()) {
            @Override
            public String getChunkIndexName() {
              return index;
            }
          };
      assertLegacyChunksGainPolicyMetadata(service, upgraded, provider);
    }

    @Test
    void switchingGoogleEmbeddingBackendsRefreshesBothEntityAndChunkVectors() {
      assertSwitchingGoogleEmbeddingBackendsRefreshesBoth(service, provider);
    }

    @Test
    void aFullRecreateServesOnlyTheEntitiesItIndexed() {
      assertAFullRecreateServesOnlyTheEntitiesItIndexed(service, provider);
    }

    @Test
    void aMissedChunkWriteStillPromotesAndTheNextWriteHealsIt() {
      assertAMissedChunkWriteStillPromotesAndTheNextWriteHealsIt(service);
    }

    @Test
    void aProviderOutageOnAFirstRebuildStillPromotes() {
      assertAProviderOutageOnAFirstRebuildStillPromotes(service, provider);
    }

    @Test
    void aDeleteThatFailedInTheGenerationIsRemovedBeforeTheSwap() {
      assertADeleteThatFailedInTheGenerationIsRemovedBeforeTheSwap(service, database);
    }

    @Test
    void aDeleteAnotherServerSentOnlyToTheLiveIndexDoesNotGoLive() {
      assertADeleteAnotherServerSentOnlyToTheLiveIndexDoesNotGoLive(
          service, new ElasticSearchVectorService(client, provider, database.cleanup()), database);
    }

    @Test
    void aGenerationTheCheckCannotFinishGoesLiveAndIsSweptOnceLive() {
      assertAGenerationTheCheckCannotFinishGoesLiveAndIsSweptOnceLive(service, database);
    }

    @Test
    void aServerThatSwappedAndStoppedLeavesTheSweepToAnother() {
      List<Runnable> checks = new CopyOnWriteArrayList<>();
      assertAServerThatSwappedAndStoppedLeavesTheSweepToAnother(
          service,
          new ElasticSearchVectorService(client, provider, database.cleanupCheckedBy(checks)),
          checks,
          database);
    }

    @Test
    void aGrowthWhoseHeaderFailedLeavesNoChunkBehind() {
      assertAGrowthWhoseHeaderFailedLeavesNoChunkBehind(service);
    }

    @Test
    void aRetriedEmbeddingMergesIntoTheIndexedEntityDocument() {
      assertARetriedEmbeddingMergesIntoTheIndexedEntityDocument(service);
    }

    @Test
    void aDeleteSendsOnlyTheRequestsItsHeaderBoundNeeds() {
      assertADeleteSendsOnlyTheRequestsItsHeaderBoundNeeds(countedService, requests);
    }

    @Test
    void aDeleteThatCannotReadTheHeaderFailsAndKeepsEveryChunk() {
      assertADeleteThatCannotReadTheHeaderFailsAndKeepsEveryChunk(countedService, requests);
    }

    @Test
    void aDeleteRetriesAHeaderReadTheClusterThrottledOnce() {
      assertADeleteRetriesAHeaderReadTheClusterThrottledOnce(countedService, requests);
    }

    @Test
    void writersRacingOnOneEntityKeepTheBound() {
      assertWritersRacingOnOneEntityKeepTheBound(countedService, requests);
    }

    @Test
    void theHealRemovesTheChunksNoHeaderCounts() throws IOException {
      assertTheHealRemovesTheChunksNoHeaderCounts(service);
    }

    @Test
    void aDescendantOfAHardDeleteLosesItsChunks() {
      assertADescendantOfAHardDeleteLosesItsChunks(service);
    }

    @Test
    void aDescendantOfASoftDeleteLosesItsChunks() {
      assertADescendantOfASoftDeleteLosesItsChunks(service);
    }

    @Test
    void aRestoredDescendantGetsItsChunksBack() {
      assertARestoredDescendantGetsItsChunksBack(service);
    }

    @Test
    void theSweepRemovesTheChunksOfDeletedEntitiesOnce() throws IOException {
      assertTheSweepRemovesTheChunksOfDeletedEntitiesOnce(service);
    }

    @Test
    void aCascadeDeletesItsDescendantsChunksInAFewRequestsPerLane() {
      assertACascadeDeletesItsDescendantsChunksInAFewRequestsPerLane(
          service, countedService, requests);
    }
  }

  /**
   * A recursive hard delete sends its descendants no delete event: the delete of their ancestor
   * removes their entity documents by query. Each descendant is still prepared for the hard delete
   * while its rows exist, and that is where the vector handler removes its chunks, after the delete
   * and off the calling thread.
   */
  private static void assertADescendantOfAHardDeleteLosesItsChunks(
      AbstractVectorIndexService service) {
    String live = service.getChunkIndexName();
    VectorEmbeddingHandler handler = new VectorEmbeddingHandler(service);
    Table orders = table("orders", "Orders placed online");
    Table ledger = table("ledger", "word ".repeat(940));
    try {
      writeChunks(service, orders, null);
      writeChunks(service, ledger, null);
      assertEquals(3, storedChunkIds(service, live, ledger).size());

      handler.prepareHardDelete(orders).run();
      handler.prepareHardDelete(ledger).run();

      awaitNoChunks(service, live, List.of(orders, ledger));
    } finally {
      service.deleteEntityChunks(id(orders));
      service.deleteEntityChunks(id(ledger));
    }
  }

  /**
   * A recursive soft delete updates each descendant to deleted, in bulk, and sends it no soft
   * delete event. A kNN reads only chunks marked not deleted, and a chunk keeps the flag it was
   * written with, so the update itself must remove the descendant's chunks.
   */
  private static void assertADescendantOfASoftDeleteLosesItsChunks(
      AbstractVectorIndexService service) {
    String live = service.getChunkIndexName();
    VectorEmbeddingHandler handler = new VectorEmbeddingHandler(service);
    Table ledger = table("ledger", "word ".repeat(940));
    try {
      writeChunks(service, ledger, null);
      assertEquals(3, storedChunkIds(service, live, ledger).size());

      handler.onEntityUpdated(
          table("ledger", "word ".repeat(940)).withId(ledger.getId()).withDeleted(true),
          null,
          null);

      assertEquals(Set.of(), storedChunkIds(service, live, ledger));
    } finally {
      service.deleteEntityChunks(id(ledger));
    }
  }

  /**
   * A restore updates each descendant back to not deleted, and for a live entity the vector handler
   * makes this call (VectorEmbeddingHandlerTest covers that branch). The soft delete removed the
   * chunk set, header included, so the update writes the whole set again and a kNN finds the
   * entity once more.
   */
  private static void assertARestoredDescendantGetsItsChunksBack(
      AbstractVectorIndexService service) {
    String live = service.getChunkIndexName();
    VectorEmbeddingHandler handler = new VectorEmbeddingHandler(service);
    Table ledger = table("ledger", "word ".repeat(940));
    String entityIndex = "table_search_index_restore";
    try {
      service.executeGenericRequest(
          "PUT",
          "/" + entityIndex + "/_doc/" + id(ledger) + "?refresh=true",
          JsonUtils.pojoToJson(Map.of("name", "ledger")));
      writeChunks(service, ledger, null);
      handler.onEntityUpdated(
          table("ledger", "word ".repeat(940)).withId(ledger.getId()).withDeleted(true),
          null,
          null);
      assertEquals(Set.of(), storedChunkIds(service, live, ledger));

      service.updateEntityEmbeddings(ledger, entityIndex);

      assertEquals(3, storedChunkIds(service, live, ledger).size());
      refresh(service, live);
      assertTrue(parentsFound(service).contains(id(ledger)), "a kNN finds the restored entity");
    } finally {
      service.deleteEntityChunks(id(ledger));
      service.executeGenericRequest("DELETE", "/" + entityIndex, null);
    }
  }

  /**
   * A level of a recursive delete is prepared together. Its chunk sets are deleted in one task per
   * ordered lane, each reading all its headers in one request and deleting in two bulks, so the
   * requests grow with the lanes, not with the descendants.
   */
  private static void assertACascadeDeletesItsDescendantsChunksInAFewRequestsPerLane(
      AbstractVectorIndexService service,
      AbstractVectorIndexService countedService,
      RequestLog requests) {
    String live = service.getChunkIndexName();
    VectorEmbeddingHandler handler = new VectorEmbeddingHandler(countedService);
    List<Table> tables =
        IntStream.range(0, CASCADE_SIZE)
            .mapToObj(
                i -> table("t" + i, i % 2 == 0 ? "Orders placed online" : "word ".repeat(940)))
            .toList();
    try {
      tables.forEach(table -> writeChunks(service, table, null));
      requests.clear();

      handler.prepareHardDelete(tables).run();

      awaitNoChunks(service, live, tables);
      long headerReads = requests.headerReadsOf(live);
      long sent = requests.countTo(live);
      LOG.info(
          "Deleting the chunks of {} descendants sent {} requests, {} header reads",
          CASCADE_SIZE,
          sent,
          headerReads);
      assertTrue(headerReads <= MAX_LANES, "one header read per lane at most: " + headerReads);
      assertTrue(sent <= 3L * MAX_LANES, "three requests per lane at most: " + requests);
    } finally {
      requests.clear();
      service.deleteEntitiesChunks(tables.stream().map(VectorChunkIndexIT::id).toList());
    }
  }

  /**
   * Recursive deletes used to leave their descendants' chunks behind. The sweep removes, once per
   * index, the chunks of every entity the database no longer holds live, keeping the rest of the
   * index's metadata. An index created empty records it from the start. A mapping update replaces
   * the metadata whole, which is how the record is cleared here to stand for an index written by an
   * earlier release.
   */
  private static void assertTheSweepRemovesTheChunksOfDeletedEntitiesOnce(
      AbstractVectorIndexService service) throws IOException {
    String live = service.getChunkIndexName();
    Table kept = table("orders", "Orders placed online");
    Table hardDeleted = table("ledger", "word ".repeat(940));
    Table softDeleted = table("refunds", "Refunds issued");
    LiveEntities database = (type, ids) -> Set.of(id(kept));
    LiveEntities everyEntityLive = (type, ids) -> Set.copyOf(ids);
    try {
      service.removeChunksOfDeletedEntities(everyEntityLive);
      List.of(kept, hardDeleted, softDeleted).forEach(table -> writeChunks(service, table, null));
      refresh(service, live);
      assertEquals(
          Optional.empty(),
          service.removeChunksOfDeletedEntities(database),
          "an index that records the sweep is not swept again");
      String target = liveTarget(service);
      int docVersion = chunkIndexMeta(service, target).path("chunkDocVersion").asInt();
      putMeta(service, target, "{\"chunkDocVersion\":" + docVersion + "}");

      Optional<DeletedEntityChunksRemoved> removed =
          service.removeChunksOfDeletedEntities(database);

      assertTrue(removed.isPresent());
      assertTrue(removed.get().parents() >= 2, removed::toString);
      assertEquals(1, storedChunkIds(service, live, kept).size());
      assertEquals(Set.of(), storedChunkIds(service, live, hardDeleted));
      assertEquals(Set.of(), storedChunkIds(service, live, softDeleted));
      JsonNode meta = chunkIndexMeta(service, target);
      assertTrue(meta.path("chunksOfDeletedEntitiesRemoved").asBoolean(false), meta::toString);
      assertEquals(docVersion, meta.path("chunkDocVersion").asInt(), meta::toString);
      assertEquals(Optional.empty(), service.removeChunksOfDeletedEntities(database), "once");
    } finally {
      service.deleteEntitiesChunks(List.of(id(kept), id(hardDeleted), id(softDeleted)));
    }
  }

  private static void awaitNoChunks(
      AbstractVectorIndexService service, String index, List<Table> parents) {
    Awaitility.await("the chunks of " + ids(parents) + " are deleted")
        .atMost(Duration.ofSeconds(20))
        .pollInterval(Duration.ofMillis(200))
        .until(() -> parents.stream().allMatch(t -> storedChunkIds(service, index, t).isEmpty()));
  }

  private static void assertSwitchingGoogleEmbeddingBackendsRefreshesBoth(
      AbstractVectorIndexService service, CountingProvider provider) {
    Table orders = table("switch_orders", "order ".repeat(400));
    String entityIndex = "table_search_index_vertex_switch";
    String doc = "/" + entityIndex + "/_doc/" + id(orders);
    LLMConfiguration config =
        new LLMConfiguration()
            .withGoogle(new LLMGoogleConfig())
            .withEmbeddings(
                new LLMEmbeddingsConfig()
                    .withProvider(LLMEmbeddingsConfig.Provider.GOOGLE)
                    .withGoogle(
                        new LLMGoogleEmbeddingConfig()
                            .withEmbeddingModelId(provider.getModelId())
                            .withEmbeddingDimension(provider.getDimension())));
    try (var holder = mockStatic(LlmConfigHolder.class)) {
      holder.when(LlmConfigHolder::get).thenReturn(config);
      service.executeGenericRequest("PUT", doc + "?refresh=true", "{\"name\":\"switch_orders\"}");
      // Seed real search documents as AI Studio did before this option existed.
      List<Map<String, Object>> original = VectorDocBuilder.fromEntity(orders, provider);
      assertEquals(2, original.size());
      assertTrue(
          service.writeEntityEmbedding(
              entityIndex,
              id(orders),
              VectorDocBuilder.legacyEmbeddingFields(original.getFirst())));
      assertTrue(service.writeEntityChunks(id(orders), original, null));
      refresh(service, entityIndex);
      refresh(service, service.getChunkIndexName());
      assertStoredMarker(service, doc, 0.5);
      assertStoredMarker(service, chunkDocument(service, orders, 1), 0.5);
      assertTrue(canReuse(service, entityIndex, orders));

      config.getGoogle().setVertexProject("test-project");
      provider.marker = 0.75f;
      assertFalse(
          canReuse(service, entityIndex, orders),
          "The recreate must not splice the previous backend's entity vector");
      assertStagedSwitchVectors(service, provider, orders, original.size());
      int calls = provider.textsEmbedded();
      service.updateEntityEmbeddings(orders, entityIndex);
      refresh(service, entityIndex);
      refresh(service, service.getChunkIndexName());
      assertEquals(calls + original.size(), provider.textsEmbedded());
      assertStoredMarker(service, doc, 0.75);
      for (int chunk = 0; chunk < original.size(); chunk++) {
        assertStoredMarker(service, chunkDocument(service, orders, chunk), 0.75);
      }
      assertTrue(canReuse(service, entityIndex, orders));
      service.updateEntityEmbeddings(orders, entityIndex);
      assertEquals(
          calls + original.size(),
          provider.textsEmbedded(),
          "The next unchanged run reuses both types");

      assertStagedSwitchVectors(service, provider, orders, 0);
      config.getGoogle().setVertexProject("");
      provider.marker = 0.5f;
      assertFalse(
          canReuse(service, entityIndex, orders),
          "Turning Vertex off also crosses the backend boundary");
      service.updateEntityEmbeddings(orders, entityIndex);
      assertStoredMarker(service, doc, 0.5);
      assertStoredMarker(service, chunkDocument(service, orders, 1), 0.5);
    } finally {
      provider.marker = 0.5f;
      service.deleteEntityChunks(id(orders));
      service.executeGenericRequest("DELETE", "/" + entityIndex, null);
    }
  }

  private static void assertStagedSwitchVectors(
      AbstractVectorIndexService service,
      CountingProvider provider,
      Table table,
      int expectedNewVectors) {
    String staged = service.beginStagedChunkRecreate();
    assertNotNull(staged);
    try {
      int calls = provider.textsEmbedded();
      assertTrue(service.backfillEntityChunks(table, staged));
      assertEquals(expectedNewVectors, provider.textsEmbedded() - calls);
      assertStoredMarker(service, "/" + staged + "/_doc/" + id(table) + "_0", provider.marker);
      assertStoredMarker(service, "/" + staged + "/_doc/" + id(table) + "_1", provider.marker);
    } finally {
      service.clearStagedChunkState(staged);
      service.executeGenericRequest("DELETE", "/" + staged, null);
    }
  }

  private static boolean canReuse(
      AbstractVectorIndexService service, String entityIndex, Table table) {
    return service
        .getExistingEmbeddingsBatch(
            entityIndex,
            Map.of(id(table), () -> VectorDocBuilder.computeFingerprintForEntity(table)))
        .containsKey(id(table));
  }

  private static String chunkDocument(AbstractVectorIndexService service, Table table, int chunk) {
    return "/" + service.getChunkIndexName() + "/_doc/" + id(table) + "_" + chunk;
  }

  private static void assertStoredMarker(
      AbstractVectorIndexService service, String doc, double expected) {
    JsonNode vector =
        JsonUtils.readTree(
                service.executeGenericRequest("GET", doc + "?_source_includes=embedding", null))
            .at("/_source/embedding");
    assertEquals(3, vector.size(), doc);
    assertEquals(expected, vector.get(0).doubleValue(), 0.0001, doc);
  }

  /**
   * A full recreate writes into a staged generation and swaps it in once every entity type has
   * finished. An entity whose text is unchanged keeps its stored vectors, so it costs no provider
   * call. An entity the run did not index was deleted without a delete event, so its chunks go with
   * the generation the swap removes.
   */
  private static void assertAFullRecreateServesOnlyTheEntitiesItIndexed(
      AbstractVectorIndexService service, CountingProvider provider) {
    Table embeddedAgain = table("orders", "Orders placed online");
    Table unchanged = table("customers", "Customers who ordered");
    Table deletedWithoutAnEvent = table("refunds", "Refunds issued");
    List<Table> seeded = List.of(embeddedAgain, unchanged, deletedWithoutAnEvent);
    seeded.forEach(table -> writeChunks(service, table, null));
    refresh(service, service.getChunkIndexName());
    assertOnePassage(service, deletedWithoutAnEvent, "Refunds issued");
    assertEquals(ids(seeded), parentsFound(service));

    String staged = service.beginStagedChunkRecreate();
    assertNotNull(staged, "A reachable embedding provider stages a generation");
    writeChunks(service, embeddedAgain, staged);
    int embeddedBeforeTheCopy = provider.textsEmbedded();
    service.backfillEntityChunks(unchanged, staged);
    assertEquals(
        embeddedBeforeTheCopy,
        provider.textsEmbedded(),
        "The stored vectors of an unchanged entity are copied, not embedded again");
    refresh(service, staged);
    assertEquals(ids(seeded), parentsFound(service), "Reads keep the old chunks until the swap");

    EmbeddedEntityTypes.ALL.forEach(type -> service.markEntityTypeReindexed(type, true, staged));

    assertEquals(ids(List.of(embeddedAgain, unchanged)), parentsFound(service));
    assertOnePassage(service, embeddedAgain, "Orders placed online");
    assertOnePassage(service, unchanged, "Customers who ordered");
    assertEquals(
        List.of(), service.searchChunksByParent(id(deletedWithoutAnEvent), QUESTION, 5, null));
    assertEquals(
        Set.of(service.getChunkIndexName(), service.getIndexAlias()), aliasesOf(service, staged));
  }

  /**
   * The cluster rejects one entity's chunk bulk while every entity index is promoted. The miss is
   * reported to the caller, the generation still goes live with the entity indexes, and the
   * entity's next chunk write gives it its chunks again.
   */
  private static void assertAMissedChunkWriteStillPromotesAndTheNextWriteHealsIt(
      AbstractVectorIndexService service) {
    Table invoices = table("invoices", "Invoices sent");
    Table payments = table("payments", "Payments received");
    try {
      writeChunks(service, invoices, null);
      refresh(service, service.getChunkIndexName());

      String staged = service.beginStagedChunkRecreate();
      assertNotNull(staged, "A reachable embedding provider stages a generation");
      writeChunks(service, payments, staged);
      assertFalse(
          service.writeEntityChunks(id(invoices), unindexableChunks(service, invoices), staged),
          "The caller is told about the miss");
      refresh(service, staged);
      EmbeddedEntityTypes.ALL.forEach(type -> service.markEntityTypeReindexed(type, true, staged));

      assertEquals(
          Set.of(service.getChunkIndexName(), service.getIndexAlias()), aliasesOf(service, staged));
      assertEquals(Set.of(id(payments)), parentsFound(service));

      writeChunks(service, invoices, null);
      refresh(service, service.getChunkIndexName());
      assertOnePassage(service, invoices, "Invoices sent");
    } finally {
      service.deleteEntityChunks(id(invoices));
      service.deleteEntityChunks(id(payments));
      refresh(service, service.getChunkIndexName());
    }
  }

  /**
   * A first rebuild on a catalog with no chunks yet: the provider fails for one entity, which had
   * nothing live to lose, so the generation still goes live with every other entity's chunks.
   */
  private static void assertAProviderOutageOnAFirstRebuildStillPromotes(
      AbstractVectorIndexService service, CountingProvider provider) {
    Table carriers = table("carriers", "Carriers we ship with");
    Table shipments = table("shipments", "Shipments in transit");
    try {
      String staged = service.beginStagedChunkRecreate();
      assertNotNull(staged, "A reachable embedding provider stages a generation");
      writeChunks(service, carriers, staged);
      provider.failing(true);
      assertFalse(service.backfillEntityChunks(shipments, staged), "The miss is reported");
      provider.failing(false);
      refresh(service, staged);
      EmbeddedEntityTypes.ALL.forEach(type -> service.markEntityTypeReindexed(type, true, staged));

      assertEquals(
          Set.of(service.getChunkIndexName(), service.getIndexAlias()), aliasesOf(service, staged));
      assertEquals(Set.of(id(carriers)), parentsFound(service));
    } finally {
      provider.failing(false);
      service.deleteEntityChunks(id(carriers));
      service.deleteEntityChunks(id(shipments));
      refresh(service, service.getChunkIndexName());
    }
  }

  /**
   * An entity is deleted while a rebuild runs, and its delete from the staged generation fails.
   * The generation is checked against the database before the swap, so it goes live without the
   * deleted entity's chunks.
   */
  private static void assertADeleteThatFailedInTheGenerationIsRemovedBeforeTheSwap(
      AbstractVectorIndexService service, TestDatabase database) {
    Table orders = table("orders", "Orders placed online");
    Table refunds = table("refunds", "Refunds issued");
    String staged = null;
    try {
      writeChunks(service, orders, null);
      writeChunks(service, refunds, null);
      staged = service.beginStagedChunkRecreate();
      assertNotNull(staged, "A reachable embedding provider stages a generation");
      writeChunks(service, orders, staged);
      writeChunks(service, refunds, staged);
      refresh(service, staged);
      writeBlock(service, staged, true);

      database.delete(refunds);
      service.deleteEntityChunks(id(refunds));
      writeBlock(service, staged, false);
      assertEquals(
          Set.of(id(refunds) + "_0"),
          storedChunkIds(service, staged, refunds),
          "The delete missed the generation");
      String generation = staged;
      EmbeddedEntityTypes.ALL.forEach(
          type -> service.markEntityTypeReindexed(type, true, generation));

      assertEquals(
          Set.of(service.getChunkIndexName(), service.getIndexAlias()),
          aliasesOf(service, staged),
          "The generation goes live");
      assertEquals(Set.of(), storedChunkIds(service, staged, refunds));
      refresh(service, staged);
      assertEquals(Set.of(id(orders)), parentsFound(service));
    } finally {
      if (staged != null) {
        writeBlock(service, staged, false);
      }
      service.deleteEntityChunks(id(orders));
      service.deleteEntityChunks(id(refunds));
      refresh(service, service.getChunkIndexName());
    }
  }

  /**
   * A server that has not found the generation yet deletes two entities from the live index only.
   * The first is gone from the database when the generation is checked, so its chunks are removed
   * before the swap. The second is deleted between the check and the swap, so the generation goes
   * live with its chunks, and the sweep that going live starts removes them.
   */
  private static void assertADeleteAnotherServerSentOnlyToTheLiveIndexDoesNotGoLive(
      AbstractVectorIndexService service,
      AbstractVectorIndexService anotherServer,
      TestDatabase database) {
    Table orders = table("orders", "Orders placed online");
    Table refunds = table("refunds", "Refunds issued");
    Table invoices = table("invoices", "Invoices sent");
    List<Table> tables = List.of(orders, refunds, invoices);
    try {
      tables.forEach(table -> writeChunks(service, table, null));
      anotherServer.deleteEntityChunks(UUID.randomUUID().toString());
      String staged = service.beginStagedChunkRecreate();
      assertNotNull(staged, "A reachable embedding provider stages a generation");
      tables.forEach(table -> writeChunks(service, table, staged));

      anotherServer.deleteEntityChunks(id(refunds));
      anotherServer.deleteEntityChunks(id(invoices));
      database.delete(refunds);
      assertEquals(
          Set.of(id(refunds) + "_0"),
          storedChunkIds(service, staged, refunds),
          "Its lookup still says there is no generation, so it deleted from the live index only");
      refresh(service, staged);
      database.forgetStartedCleanups();
      EmbeddedEntityTypes.ALL.forEach(type -> service.markEntityTypeReindexed(type, true, staged));

      assertEquals(
          Set.of(service.getChunkIndexName(), service.getIndexAlias()), aliasesOf(service, staged));
      assertEquals(Set.of(), storedChunkIds(service, staged, refunds), "Removed before the swap");
      assertEquals(Set.of(id(invoices) + "_0"), storedChunkIds(service, staged, invoices));
      assertFalse(chunkIndexMeta(service, staged).has("chunksOfDeletedEntitiesRemoved"));
      assertEquals(1, database.startedCleanups(), "Going live starts the sweep");

      database.delete(invoices);
      database.runStartedCleanups();

      assertEquals(Set.of(), storedChunkIds(service, staged, invoices), "Removed once live");
      assertTrue(
          chunkIndexMeta(service, staged).path("chunksOfDeletedEntitiesRemoved").asBoolean());
      refresh(service, staged);
      assertEquals(Set.of(id(orders)), parentsFound(service));
    } finally {
      tables.forEach(table -> service.deleteEntityChunks(id(table)));
      refresh(service, service.getChunkIndexName());
    }
  }

  /**
   * The check before the swap cannot reach the database, so it cannot remove the chunks of an
   * entity deleted during the run. The generation goes live anyway, without the sweep's record, and
   * the sweep that going live starts removes them once the database answers.
   */
  private static void assertAGenerationTheCheckCannotFinishGoesLiveAndIsSweptOnceLive(
      AbstractVectorIndexService service, TestDatabase database) {
    Table orders = table("orders", "Orders placed online");
    Table refunds = table("refunds", "Refunds issued");
    List<Table> tables = List.of(orders, refunds);
    try {
      String staged = service.beginStagedChunkRecreate();
      assertNotNull(staged, "A reachable embedding provider stages a generation");
      tables.forEach(table -> writeChunks(service, table, staged));
      database.delete(refunds);
      refresh(service, staged);
      database.forgetStartedCleanups();
      database.unreachable(true);

      EmbeddedEntityTypes.ALL.forEach(type -> service.markEntityTypeReindexed(type, true, staged));

      assertEquals(
          Set.of(service.getChunkIndexName(), service.getIndexAlias()), aliasesOf(service, staged));
      assertEquals(Set.of(id(refunds) + "_0"), storedChunkIds(service, staged, refunds));
      assertFalse(chunkIndexMeta(service, staged).has("chunksOfDeletedEntitiesRemoved"));
      assertEquals(1, database.startedCleanups(), "Going live starts the sweep");

      database.unreachable(false);
      database.runStartedCleanups();

      assertEquals(Set.of(), storedChunkIds(service, staged, refunds), "Removed once live");
      assertTrue(
          chunkIndexMeta(service, staged).path("chunksOfDeletedEntitiesRemoved").asBoolean());
      assertEquals(Set.of(id(orders) + "_0"), storedChunkIds(service, staged, orders));
    } finally {
      database.unreachable(false);
      tables.forEach(table -> service.deleteEntityChunks(id(table)));
      refresh(service, service.getChunkIndexName());
    }
  }

  /**
   * The server that swaps a generation in starts its sweep, but stops before the sweep runs. Every
   * server checks on a schedule whether the live index records the sweep, so another server finds
   * it missing and runs the pass under the lease.
   */
  private static void assertAServerThatSwappedAndStoppedLeavesTheSweepToAnother(
      AbstractVectorIndexService service,
      AbstractVectorIndexService anotherServer,
      List<Runnable> anotherServersChecks,
      TestDatabase database) {
    Table orders = table("orders", "Orders placed online");
    Table invoices = table("invoices", "Invoices sent");
    List<Table> tables = List.of(orders, invoices);
    try {
      anotherServer.startChunkIndexCleanup();
      database.runStartedCleanups();
      assertEquals(1, anotherServersChecks.size(), "Its startup schedules one check");
      String staged = service.beginStagedChunkRecreate();
      assertNotNull(staged, "A reachable embedding provider stages a generation");
      tables.forEach(table -> writeChunks(service, table, staged));
      refresh(service, staged);
      EmbeddedEntityTypes.ALL.forEach(type -> service.markEntityTypeReindexed(type, true, staged));
      database.forgetStartedCleanups();
      database.delete(invoices);
      assertFalse(chunkIndexMeta(service, staged).has("chunksOfDeletedEntitiesRemoved"));

      assertTimeoutPreemptively(
          Duration.ofMinutes(2), () -> anotherServersChecks.forEach(Runnable::run));

      assertEquals(Set.of(), storedChunkIds(service, staged, invoices), "Removed by the other");
      assertTrue(
          chunkIndexMeta(service, staged).path("chunksOfDeletedEntitiesRemoved").asBoolean());
      assertEquals(Set.of(id(orders) + "_0"), storedChunkIds(service, staged, orders));
    } finally {
      tables.forEach(table -> service.deleteEntityChunks(id(table)));
      refresh(service, service.getChunkIndexName());
    }
  }

  /**
   * An entity grows from one chunk to three and the write of its header fails, so chunks 1 and 2
   * are stored past the count the old header recorded. A shrink back to one chunk keeps only chunk
   * 0, and a delete of the entity leaves none, in the live index and in a staged generation. Stored
   * ids are read in real time, so no refresh hides a chunk left behind.
   */
  private static void assertAGrowthWhoseHeaderFailedLeavesNoChunkBehind(
      AbstractVectorIndexService service) {
    Table orders = table("orders", "Orders placed online");
    String live = service.getChunkIndexName();
    String staged = null;
    try {
      staged = service.beginStagedChunkRecreate();
      assertNotNull(staged, "A reachable embedding provider stages a generation");
      for (String target : Arrays.asList(null, staged)) {
        String index = target == null ? live : target;
        growWithTheHeaderFailing(service, orders, target, index);
        writeChunks(service, orders.withDescription("Orders placed online"), target);
        assertEquals(Set.of(id(orders) + "_0"), storedChunkIds(service, index, orders));
        growWithTheHeaderFailing(service, orders, target, index);
      }

      service.deleteEntityChunks(id(orders));

      assertEquals(Set.of(), storedChunkIds(service, live, orders));
      assertEquals(Set.of(), storedChunkIds(service, staged, orders));
    } finally {
      if (staged != null) {
        service.clearStagedChunkState(staged);
      }
      service.deleteEntityChunks(id(orders));
      refresh(service, live);
    }
  }

  /**
   * A reindex that could not embed an entity indexes its document without an embedding and retries
   * it when the partition ends. The retry merges chunk 0's embedding fields into that document, so
   * the entity ends as a first attempt that succeeded would have left it. A document the bulk never
   * indexed is reported as a miss, not created.
   */
  private static void assertARetriedEmbeddingMergesIntoTheIndexedEntityDocument(
      AbstractVectorIndexService service) {
    Table orders = table("orders", "Orders placed online");
    String entityIndex = "table_search_index_retry";
    String document = "/" + entityIndex + "/_doc/" + id(orders);
    try {
      service.executeGenericRequest(
          "PUT", document + "?refresh=true", JsonUtils.pojoToJson(Map.of("name", "orders")));
      Map<String, Object> fields =
          VectorDocBuilder.legacyEmbeddingFields(
              VectorDocBuilder.fromEntity(orders, service.getEmbeddingClient()).getFirst());

      assertTrue(service.writeEntityEmbedding(entityIndex, id(orders), fields));
      JsonNode source =
          JsonUtils.readTree(
                  service.executeGenericRequest(
                      "GET", document + "?_source_includes=name,fingerprint,embedding", null))
              .path("_source");
      assertEquals("orders", source.path("name").asText());
      assertEquals(
          VectorDocBuilder.computeFingerprintForEntity(orders),
          source.path("fingerprint").asText());
      assertEquals(3, source.path("embedding").size());
      assertFalse(
          service.writeEntityEmbedding(entityIndex, UUID.randomUUID().toString(), fields),
          "A document the bulk never indexed is a miss");
    } finally {
      service.executeGenericRequest("DELETE", "/" + entityIndex, null);
    }
  }

  /**
   * The header's count bounds every chunk id an entity has, so a delete reads the header once and
   * deletes by id: the chunks past chunk 0, then chunk 0. It sends no delete-by-query, and an entity
   * with no chunks costs that one read. Ids are deleted in real time, so chunks no refresh has made
   * searchable yet go too.
   */
  private static void assertADeleteSendsOnlyTheRequestsItsHeaderBoundNeeds(
      AbstractVectorIndexService service, RequestLog requests) {
    String live = service.getChunkIndexName();
    Table neverEmbedded = table("archive", "Archived orders");
    Table oneChunk = table("orders", "Orders placed online");
    Table threeChunks = table("ledger", "word ".repeat(940));
    Map<String, Long> expected = Map.of("archive", 1L, "orders", 2L, "ledger", 3L);
    Map<String, Long> sent = new HashMap<>();
    Map<String, Long> deletesByQuery = new HashMap<>();
    List<Table> tables = List.of(neverEmbedded, oneChunk, threeChunks);
    try {
      writeChunks(service, oneChunk, null);
      writeChunks(service, threeChunks, null);
      assertEquals(3, storedChunkIds(service, live, threeChunks).size());
      service.deleteEntityChunks(UUID.randomUUID().toString());

      for (Table table : tables) {
        requests.clear();
        service.deleteEntityChunks(id(table));
        sent.put(table.getName(), requests.countTo(live));
        deletesByQuery.put(table.getName(), requests.deletesByQuery());
        assertEquals(Set.of(), storedChunkIds(service, live, table), table.getName());
      }

      assertEquals(expected, sent, "requests to the chunk index per delete");
      assertEquals(Map.of("archive", 0L, "orders", 0L, "ledger", 0L), deletesByQuery);
    } finally {
      requests.clear();
      tables.forEach(table -> service.deleteEntityChunks(id(table)));
    }
  }

  /**
   * A chunk header the cluster cannot answer for is not a missing one. The delete fails and
   * deletes nothing, so the header and its count stay for the next delete, which removes every
   * chunk, including those no refresh has made searchable.
   */
  private static void assertADeleteThatCannotReadTheHeaderFailsAndKeepsEveryChunk(
      AbstractVectorIndexService service, RequestLog requests) {
    String live = service.getChunkIndexName();
    Table ledger = table("ledger", "word ".repeat(940));
    try {
      writeChunks(service, ledger, null);
      refreshInterval(service, live, "-1");
      writeChunks(service, ledger.withDescription("word ".repeat(941)), null);
      requests.failHeaderReadsOf(live);

      assertThrows(RuntimeException.class, () -> service.deleteEntityChunks(id(ledger)));
      requests.acceptHeaderReads();

      assertEquals(
          Set.of(id(ledger) + "_0", id(ledger) + "_1", id(ledger) + "_2"),
          storedChunkIds(service, live, ledger));
      service.deleteEntityChunks(id(ledger));
      assertEquals(Set.of(), storedChunkIds(service, live, ledger));
    } finally {
      requests.acceptHeaderReads();
      refreshInterval(service, live, "null");
      refresh(service, live);
      service.deleteEntityChunks(id(ledger));
    }
  }

  /**
   * A header read the cluster answers once with a 429 is retried: the delete removes every chunk,
   * at the cost of one more read.
   */
  private static void assertADeleteRetriesAHeaderReadTheClusterThrottledOnce(
      AbstractVectorIndexService service, RequestLog requests) {
    String live = service.getChunkIndexName();
    Table ledger = table("ledger", "word ".repeat(940));
    try {
      writeChunks(service, ledger, null);
      assertEquals(3, storedChunkIds(service, live, ledger).size());
      requests.clear();
      requests.throttleNextHeaderReads(1);

      service.deleteEntityChunks(id(ledger));

      assertEquals(2, requests.headerReadsOf(live), "the throttled read, then its retry");
      assertEquals(Set.of(), storedChunkIds(service, live, ledger));
    } finally {
      requests.throttleNextHeaderReads(0);
      service.deleteEntityChunks(id(ledger));
    }
  }

  /**
   * One writer shrinks an entity to two chunks while another grows it to five. Chunk 0 is written
   * only over the version each writer read, so the one that loses reads the other's header and
   * applies its set over it: the entity ends with one whole set and nothing past its count.
   */
  private static void assertWritersRacingOnOneEntityKeepTheBound(
      AbstractVectorIndexService service, RequestLog requests) {
    String live = service.getChunkIndexName();
    Table orders = table("orders", "word ".repeat(940));
    List<Map<String, Object>> five =
        VectorDocBuilder.fromEntity(
            table("orders", "word ".repeat(1700)).withId(orders.getId()),
            service.getEmbeddingClient());
    List<Map<String, Object>> two =
        VectorDocBuilder.fromEntity(
            table("orders", "word ".repeat(500)).withId(orders.getId()),
            service.getEmbeddingClient());
    try {
      writeChunks(service, orders, null);
      assertEquals(5, five.size(), "the longer text spans five chunks");
      assertEquals(2, two.size(), "the shorter text spans two chunks");
      requests.beforeNextBulk(() -> assertTrue(service.writeEntityChunks(id(orders), five, null)));

      assertTrue(service.writeEntityChunks(id(orders), two, null));

      assertEquals(
          Set.of(id(orders) + "_0", id(orders) + "_1"), storedChunkIds(service, live, orders));
      service.deleteEntityChunks(id(orders));
      assertEquals(Set.of(), storedChunkIds(service, live, orders));
    } finally {
      requests.beforeNextBulk(null);
      service.deleteEntityChunks(id(orders));
    }
  }

  /**
   * Chunk sets written before chunk 0 was a conditional write can hold chunks no header counts: past
   * a header, or with no chunk 0 at all. The heal removes them once and records it on the index,
   * keeping the rest of the index's metadata. A mapping update replaces the metadata whole, which
   * is how the record is cleared here to stand for an index written by an earlier release.
   */
  private static void assertTheHealRemovesTheChunksNoHeaderCounts(
      AbstractVectorIndexService service) throws IOException {
    String live = service.getChunkIndexName();
    Table orders = table("orders", "word ".repeat(500));
    Table refunds = table("refunds", "Refunds issued");
    try {
      writeChunks(service, orders, null);
      String target = liveTarget(service);
      int docVersion = chunkIndexMeta(service, target).path("chunkDocVersion").asInt();
      putMeta(service, target, "{\"chunkDocVersion\":" + docVersion + "}");
      assertFalse(
          chunkIndexMeta(service, target).has("chunkSetsBounded"), "_meta is replaced whole");
      storeLegacyChunk(service, live, orders, 4);
      storeLegacyChunk(service, live, refunds, 2);
      refresh(service, live);

      assertEquals(
          Optional.of(new ChunkSetsBounded(target, 2, 2)),
          service.removeChunksNoHeaderCounts(),
          "every shard answered, and one chunk of each entity was past its header");

      assertEquals(
          Set.of(id(orders) + "_0", id(orders) + "_1"), storedChunkIds(service, live, orders));
      assertEquals(Set.of(), storedChunkIds(service, live, refunds));
      JsonNode meta = chunkIndexMeta(service, target);
      assertTrue(meta.path("chunkSetsBounded").asBoolean(false), meta::toString);
      assertEquals(docVersion, meta.path("chunkDocVersion").asInt(), meta::toString);
    } finally {
      service.deleteEntityChunks(id(orders));
      service.deleteEntityChunks(id(refunds));
    }
  }

  private static void storeLegacyChunk(
      AbstractVectorIndexService service, String index, Table parent, int chunkIndex) {
    service.executeGenericRequest(
        "PUT",
        "/" + index + "/_doc/" + id(parent) + "_" + chunkIndex,
        JsonUtils.pojoToJson(
            Map.of(
                "parentId", id(parent), "chunkIndex", chunkIndex, "chunkCount", chunkIndex + 1)));
  }

  private static String liveTarget(AbstractVectorIndexService service) {
    String base = service.getChunkIndexName();
    return JsonUtils.readTree(service.executeGenericRequest("GET", "/" + base + "/_alias", null))
        .fieldNames()
        .next();
  }

  private static JsonNode chunkIndexMeta(AbstractVectorIndexService service, String index) {
    return JsonUtils.readTree(service.executeGenericRequest("GET", "/" + index + "/_mapping", null))
        .path(index)
        .path("mappings")
        .path("_meta");
  }

  private static void putMeta(AbstractVectorIndexService service, String index, String meta) {
    service.executeGenericRequest("PUT", "/" + index + "/_mapping", "{\"_meta\":" + meta + "}");
  }

  private static void refreshInterval(
      AbstractVectorIndexService service, String index, String interval) {
    service.executeGenericRequest(
        "PUT", "/" + index + "/_settings", "{\"index.refresh_interval\":" + quoted(interval) + "}");
  }

  private static String quoted(String interval) {
    return "null".equals(interval) ? interval : "\"" + interval + "\"";
  }

  private static void growWithTheHeaderFailing(
      AbstractVectorIndexService service, Table table, String target, String index) {
    writeChunks(service, table.withDescription("Orders placed online"), target);
    List<Map<String, Object>> threeChunks =
        VectorDocBuilder.fromEntity(
            table.withDescription("word ".repeat(940)), service.getEmbeddingClient());
    assertEquals(3, threeChunks.size(), "The description spans three chunks");
    List<Map<String, Object>> brokenHeader = new ArrayList<>(threeChunks);
    brokenHeader.set(0, withUnindexableFingerprint(threeChunks.getFirst()));

    assertFalse(
        service.writeEntityChunks(id(table), brokenHeader, target), "The header write fails");
    assertEquals(
        Set.of(id(table) + "_0", id(table) + "_1", id(table) + "_2"),
        storedChunkIds(service, index, table),
        "Chunks 1 and 2 are stored past the old count");
  }

  // A keyword field holding an object fails that bulk item on both engines. The reservation that
  // precedes the other chunks carries no fingerprint, so only the final header fails.
  private static Map<String, Object> withUnindexableFingerprint(Map<String, Object> chunk) {
    Map<String, Object> broken = new HashMap<>(chunk);
    broken.put("fingerprint", Map.of("not", "a keyword"));
    return broken;
  }

  // A multi-get is real time, so it sees writes no refresh has made searchable yet.
  private static Set<String> storedChunkIds(
      AbstractVectorIndexService service, String index, Table table) {
    List<String> ids = IntStream.range(0, 5).mapToObj(i -> id(table) + "_" + i).toList();
    JsonNode docs =
        JsonUtils.readTree(
                service.executeGenericRequest(
                    "POST",
                    "/" + index + "/_mget?_source=false",
                    JsonUtils.pojoToJson(Map.of("ids", ids))))
            .path("docs");
    Set<String> stored = new HashSet<>();
    docs.forEach(
        doc -> {
          if (doc.path("found").asBoolean(false)) {
            stored.add(doc.path("_id").asText());
          }
        });
    return stored;
  }

  private static void writeBlock(AbstractVectorIndexService service, String index, boolean on) {
    service.executeGenericRequest(
        "PUT", "/" + index + "/_settings", "{\"index.blocks.write\":" + on + "}");
  }

  // An integer field holding text fails that bulk item on both engines.
  private static List<Map<String, Object>> unindexableChunks(
      AbstractVectorIndexService service, Table table) {
    return VectorDocBuilder.fromEntity(table, service.getEmbeddingClient()).stream()
        .map(VectorChunkIndexIT::withTextChunkCount)
        .toList();
  }

  private static Map<String, Object> withTextChunkCount(Map<String, Object> chunk) {
    Map<String, Object> broken = new HashMap<>(chunk);
    broken.put("chunkCount", "not a number");
    return broken;
  }

  private static void writeChunks(
      AbstractVectorIndexService service, Table table, String stagedChunkTarget) {
    service.writeEntityChunks(
        id(table),
        VectorDocBuilder.fromEntity(table, service.getEmbeddingClient()),
        stagedChunkTarget);
  }

  // The service does not refresh after a write, so the scenario does before it reads.
  private static void refresh(AbstractVectorIndexService service, String index) {
    service.executeGenericRequest("POST", "/" + index + "/_refresh", null);
  }

  private static void assertOnePassage(
      AbstractVectorIndexService service, Table parent, String description) {
    List<String> passages = service.searchChunksByParent(id(parent), QUESTION, 5, null);

    assertEquals(1, passages.size(), passages::toString);
    assertTrue(passages.getFirst().contains(description), passages::toString);
  }

  private static void assertCapturedSearchDecisionControlsLegacyChunks(
      AbstractVectorIndexService service) throws IOException {
    User reader = new User().withId(UUID.randomUUID()).withName("chunk-reader").withIsAdmin(false);
    SubjectContext caller = spy(new SubjectContext(reader, null));
    PolicyContext policy = mock(PolicyContext.class);
    when(policy.getEntityType()).thenReturn(Entity.USER);
    when(policy.getEntityName()).thenReturn(reader.getName());
    when(policy.getRules())
        .thenReturn(
            List.of(
                new CompiledRule(
                    new Rule()
                        .withName("view-table-chunks")
                        .withEffect(Rule.Effect.ALLOW)
                        .withResources(List.of(Entity.TABLE))
                        .withOperations(List.of(MetadataOperation.VIEW_BASIC)))));
    doAnswer(ignored -> List.of(policy).iterator()).when(caller).getPolicies(any());

    String parentId = UUID.randomUUID().toString();
    service.writeEntityChunks(parentId, List.of(), null);
    String index = service.getChunkIndexName();
    float[] vector = service.getEmbeddingClient().embedQuery(QUESTION);
    String legacyId = parentId + "_0";
    String v9Id = parentId + "_1";
    String currentId = parentId + "_2";
    try {
      writeVersionedChunk(
          service, index, legacyId, parentId, vector, 0, LAST_VERSION_WITHOUT_ACCESS_FIELDS);
      writeVersionedChunk(service, index, v9Id, parentId, vector, 1, 9);
      writeVersionedChunk(
          service, index, currentId, parentId, vector, 2, VectorDocBuilder.CHUNK_DOC_VERSION);
      refresh(service, index);

      Map<String, List<String>> filters = Map.of("parentId", List.of(parentId));
      VectorSearchParameters defaults =
          new VectorSearchParameters(QUESTION, filters, 10, 0, 10, 0, null, caller, null);
      VectorSearchParameters capturedOff =
          new VectorSearchParameters(
              QUESTION,
              filters,
              10,
              0,
              10,
              0,
              null,
              caller,
              null,
              SearchAccessDecision.NOT_ENFORCED);

      assertEquals(Set.of(v9Id, currentId), matchingChunkIds(service, index, vector, defaults));
      assertEquals(
          Set.of(legacyId, v9Id, currentId), matchingChunkIds(service, index, vector, capturedOff));
      assertEquals(
          Set.of(v9Id, currentId),
          service.requireChunkHitsByParent(parentId, QUESTION, 10, caller).stream()
              .map(ChunkHit::textToLLMContext)
              .collect(Collectors.toSet()));
      assertEquals(
          Set.of(legacyId, v9Id, currentId),
          service
              .requireChunkHitsByParent(
                  parentId, QUESTION, 10, caller, SearchAccessDecision.NOT_ENFORCED)
              .stream()
              .map(ChunkHit::textToLLMContext)
              .collect(Collectors.toSet()));
    } finally {
      service.executeGenericRequest(
          "POST",
          "/" + index + "/_delete_by_query?refresh=true",
          JsonUtils.pojoToJson(Map.of("query", Map.of("term", Map.of("parentId", parentId)))));
    }
  }

  private static void assertLegacyChunksGainPolicyMetadata(
      AbstractVectorIndexService source,
      AbstractVectorIndexService upgraded,
      CountingProvider provider) {
    EntityReference owner =
        new EntityReference().withId(UUID.randomUUID()).withType(Entity.USER).withName("owner");
    Table table = table("legacyorders", "revenue ".repeat(1000)).withOwners(List.of(owner));
    List<Map<String, Object>> chunks = VectorDocBuilder.fromEntity(table, provider);
    assertTrue(chunks.size() > 1);
    String index = upgraded.getChunkIndexName();
    createLegacyChunkIndex(source, index, id(table), LAST_VERSION_WITHOUT_ACCESS_FIELDS);
    try {
      seedLegacyChunks(upgraded, table, chunks, LAST_VERSION_WITHOUT_ACCESS_FIELDS);
      int callsBefore = provider.textsEmbedded();
      provider.failing(true);
      restampAndAssertChunks(upgraded, table, chunks);
      // The owner's name and type are part of the embedded text, while the ID is access metadata.
      owner.setId(UUID.randomUUID());
      restampAndAssertChunks(upgraded, table, chunks);
      assertEquals(callsBefore, provider.textsEmbedded());
      assertEquals(
          VectorDocBuilder.CHUNK_DOC_VERSION,
          chunkIndexMeta(upgraded, index).path("chunkDocVersion").asInt());
    } finally {
      provider.failing(false);
      upgraded.executeGenericRequest("DELETE", "/" + index, null);
    }
  }

  private static void createLegacyChunkIndex(
      AbstractVectorIndexService source, String index, String parentId, int version) {
    source.writeEntityChunks(parentId, List.of(), null);
    ObjectNode mappings =
        (ObjectNode)
            JsonUtils.readTree(
                    source.executeGenericRequest(
                        "GET", "/" + source.getChunkIndexName() + "/_mapping", null))
                .elements()
                .next()
                .path("mappings");
    ((ObjectNode) mappings.path("_meta")).put("chunkDocVersion", version);
    ((ObjectNode) mappings.path("properties"))
        .remove(List.of(VectorDocBuilder.ACCESS_FINGERPRINT_FIELD, "policyTags", "reviewers"));
    Map<String, Object> creation = new HashMap<>(Map.of("mappings", mappings));
    if (source instanceof OpenSearchVectorService) {
      creation.put("settings", Map.of("index.knn", true));
    }
    source.executeGenericRequest("PUT", "/" + index, JsonUtils.pojoToJson(creation));
  }

  private static void seedLegacyChunks(
      AbstractVectorIndexService service,
      Table table,
      List<Map<String, Object>> chunks,
      int version) {
    for (int ordinal = 0; ordinal < chunks.size(); ordinal++) {
      Map<String, Object> legacy = new HashMap<>(chunks.get(ordinal));
      legacy.put("docVersion", version);
      legacy
          .keySet()
          .removeAll(List.of(VectorDocBuilder.ACCESS_FINGERPRINT_FIELD, "policyTags", "reviewers"));
      service.executeGenericRequest(
          "PUT", chunkPath(service, table, ordinal), JsonUtils.pojoToJson(legacy));
    }
  }

  private static void restampAndAssertChunks(
      AbstractVectorIndexService service, Table table, List<Map<String, Object>> chunks) {
    assertEquals(
        chunks.getFirst().get("fingerprint"), VectorDocBuilder.computeFingerprintForEntity(table));
    assertTrue(
        service.backfillEntityChunks(table, null), "The chunk set must retain its embeddings");
    EntityReference owner = table.getOwners().getFirst();
    for (int ordinal = 0; ordinal < chunks.size(); ordinal++) {
      JsonNode chunk =
          JsonUtils.readTree(
                  service.executeGenericRequest(
                      "GET",
                      chunkPath(service, table, ordinal)
                          + "?_source_includes=embedding,docVersion,accessFingerprint,owners",
                      null))
              .path("_source");
      assertEquals(VectorDocBuilder.CHUNK_DOC_VERSION, chunk.path("docVersion").asInt());
      assertEquals(
          VectorDocBuilder.computeAccessFingerprint(table),
          chunk.path(VectorDocBuilder.ACCESS_FINGERPRINT_FIELD).asText());
      assertEquals(owner.getId().toString(), chunk.at("/owners/0/id").asText());
      assertEquals(
          JsonUtils.readTree(JsonUtils.pojoToJson(chunks.get(ordinal).get("embedding"))),
          chunk.path("embedding"));
    }
  }

  private static String chunkPath(AbstractVectorIndexService service, Table table, int ordinal) {
    return "/" + service.getChunkIndexName() + "/_doc/" + id(table) + "_" + ordinal;
  }

  private static void writeVersionedChunk(
      AbstractVectorIndexService service,
      String index,
      String chunkId,
      String parentId,
      float[] vector,
      int ordinal,
      int version) {
    service.executeGenericRequest(
        "PUT",
        "/" + index + "/_doc/" + chunkId,
        JsonUtils.pojoToJson(
            Map.of(
                "parentId",
                parentId,
                "entityType",
                Entity.TABLE,
                "deleted",
                false,
                "embedding",
                vector,
                "docVersion",
                version,
                "chunkIndex",
                ordinal,
                "chunkCount",
                3,
                "textToLLMContext",
                chunkId)));
  }

  private static Set<String> matchingChunkIds(
      AbstractVectorIndexService service,
      String index,
      float[] vector,
      VectorSearchParameters parameters) {
    String clause = service.knnQueryClause(vector, parameters);
    JsonNode hits =
        JsonUtils.readTree(
                service.executeGenericRequest(
                    "POST", "/" + index + "/_search", "{\"query\":" + clause + "}"))
            .at("/hits/hits");
    return hits.valueStream().map(hit -> hit.path("_id").asText()).collect(Collectors.toSet());
  }

  private static Set<String> parentsFound(AbstractVectorIndexService service) {
    VectorSearchParameters anyTen =
        new VectorSearchParameters(QUESTION, Map.of(), 10, 0, 10, 0.0, null, null, null);
    return service.search(anyTen).getHits().stream()
        .map(hit -> (String) hit.get("parentId"))
        .collect(Collectors.toSet());
  }

  private static Set<String> aliasesOf(AbstractVectorIndexService service, String index) {
    JsonNode aliases =
        JsonUtils.readTree(service.executeGenericRequest("GET", "/" + index + "/_alias", null))
            .path(index)
            .path("aliases");
    Set<String> names = new HashSet<>();
    aliases.fieldNames().forEachRemaining(names::add);
    return names;
  }

  private static Table table(String name, String description) {
    return new Table()
        .withId(UUID.randomUUID())
        .withName(name)
        .withFullyQualifiedName("svc.db.schema." + name)
        .withDescription(description)
        .withDeleted(false)
        .withUpdatedAt(1_700_000_000_000L);
  }

  private static String id(Table table) {
    return table.getId().toString();
  }

  private static Set<String> ids(List<Table> tables) {
    return tables.stream().map(VectorChunkIndexIT::id).collect(Collectors.toSet());
  }
}
