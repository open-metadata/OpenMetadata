/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
package org.openmetadata.service.rdf.storage;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.ModelFactory;
import org.apache.jena.vocabulary.RDFS;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.openmetadata.schema.api.configuration.rdf.RdfConfiguration;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.service.exception.CatalogGenericExceptionMapper;
import org.openmetadata.service.rdf.RdfWriteMode;
import org.openmetadata.service.rdf.inference.InferenceDirtyMarker;
import org.openmetadata.service.security.listaccess.AccessScope;
import org.openmetadata.service.security.policyenforcement.PolicyEnforcement;
import org.openmetadata.service.security.policyenforcement.PolicyEnforcementStubs;
import org.openmetadata.service.security.policyevaluator.SubjectContext;
import org.slf4j.LoggerFactory;

/**
 * Exercises the Fuseki admin surface blue/green rebuilds depend on — dataset existence, readiness,
 * deletion and the Prometheus scrape — against a stub server, so the request shapes and the
 * status-code handling are pinned without a container.
 */
@DisplayName("JenaFusekiStorage dataset administration")
class JenaFusekiDatasetAdminTest {

  private static final String DATASET_PATH = "/openmetadata";
  private static final Pattern PROBE_SUBJECT = Pattern.compile("<urn:uuid:[^>]+>");
  private static final Map<String, String> EXTENSION_HEADERS =
      Map.of(
          FusekiWriteCapabilities.DEADLINE, "50000",
          FusekiWriteCapabilities.LIMIT, "67108864",
          FusekiWriteCapabilities.UNION, "true",
          FusekiWriteCapabilities.QUERY, "50000",
          FusekiWriteCapabilities.UPDATE, "50000");

  private HttpServer server;
  private final List<String> requests = new CopyOnWriteArrayList<>();
  private final List<String> updates = new CopyOnWriteArrayList<>();
  private final Map<String, Integer> statusByPath = new ConcurrentHashMap<>();
  private volatile BiFunction<String, String, String> bodyForPath = (method, path) -> "";
  private volatile Map<String, String> optionsHeaders = EXTENSION_HEADERS;
  private volatile boolean askAnswer = true;

  @BeforeEach
  void startStub() throws Exception {
    server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
    server.createContext("/", this::handle);
    server.start();
  }

  private void handle(HttpExchange exchange) throws java.io.IOException {
    String request = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
    String method = exchange.getRequestMethod();
    String path = exchange.getRequestURI().getPath();
    requests.add(method + " " + path);
    if (hasHeader(exchange, "Content-Type", "application/sparql-update")) {
      updates.add(request);
    }
    int status =
        statusByPath.getOrDefault(method + " " + path, statusByPath.getOrDefault(path, 200));
    byte[] body = bodyForPath.apply(method, path).getBytes(StandardCharsets.UTF_8);
    if (hasHeader(exchange, "Accept", "sparql-results")) {
      final String query =
          URLDecoder.decode(
              request + " " + exchange.getRequestURI().getRawQuery(), StandardCharsets.UTF_8);
      final String answer =
          query.toUpperCase(Locale.ROOT).contains("SELECT")
              ? "{\"head\":{\"vars\":[]},\"results\":{\"bindings\":[]}}"
              : "{\"head\":{},\"boolean\":" + askAnswer + "}";
      body = answer.getBytes(StandardCharsets.UTF_8);
      exchange.getResponseHeaders().set("Content-Type", "application/sparql-results+json");
    }
    if (method.equals("OPTIONS")) {
      optionsHeaders.forEach(exchange.getResponseHeaders()::set);
    }
    exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
    if (body.length > 0) {
      exchange.getResponseBody().write(body);
    }
    exchange.close();
  }

  private static boolean hasHeader(HttpExchange exchange, String name, String fragment) {
    String value = exchange.getRequestHeaders().getFirst(name);
    return value != null && value.contains(fragment);
  }

  @AfterEach
  void stopStub() {
    server.stop(0);
  }

  private JenaFusekiStorage storage() {
    RdfConfiguration config =
        new RdfConfiguration()
            .withEnabled(true)
            .withBaseUri(URI.create("https://open-metadata.org/"))
            .withRemoteEndpoint(
                URI.create("http://localhost:" + server.getAddress().getPort() + DATASET_PATH))
            .withWriteMaxRetries(0);
    return new JenaFusekiStorage(config, delayMs -> {});
  }

  @Test
  void productionDecoratorPreservesDatasetCapabilities() {
    JenaFusekiStorage storage = storage();
    try {
      RdfStorageInterface wrapped =
          new InferenceInvalidatingRdfStorage(storage, InferenceDirtyMarker.NO_OP);

      assertTrue(wrapped.supportsDatasetManagement());
      assertEquals("openmetadata", wrapped.currentDatasetName());
      wrapped.repointToDataset("openmetadata_a");
      assertEquals("openmetadata_a", wrapped.currentDatasetName());
      assertTrue(wrapped.datasetExists("openmetadata_a"));
      wrapped.createDatasetIfMissing("openmetadata_a");
      wrapped.deleteDataset("openmetadata_b");
      assertTrue(requests.contains("DELETE /$/datasets/openmetadata_b"));
    } finally {
      storage.close();
    }
  }

  @Test
  void productionDecoratorExposesServerHeap() {
    bodyForPath =
        (method, path) ->
            path.equals("/$/metrics")
                ? "jvm_memory_max_bytes{area=\"heap\",id=\"G1 Old Gen\",} 4.294967296E9\n"
                : "";
    JenaFusekiStorage storage = storage();
    try {
      RdfStorageInterface wrapped =
          new InferenceInvalidatingRdfStorage(storage, InferenceDirtyMarker.NO_OP);

      assertEquals(OptionalLong.of(4L << 30), wrapped.fetchServerMaxHeapBytes());
    } finally {
      storage.close();
    }
  }

  @Test
  @DisplayName("dataset existence maps 200 to present and 404 to absent")
  void datasetExistenceFollowsStatusCode() {
    JenaFusekiStorage storage = storage();

    statusByPath.put("/$/datasets/build_a", 200);
    assertTrue(storage.datasetExists("build_a"));

    statusByPath.put("/$/datasets/build_a", 404);
    assertFalse(storage.datasetExists("build_a"));
  }

  @Test
  void missingDatasetRequiresEquivalentAssemblerConfiguration() {
    try (JenaFusekiStorage storage = storage()) {
      statusByPath.put("OPTIONS /build_b/data", 404);
      requests.clear();
      assertThrows(IllegalStateException.class, () -> storage.createDatasetIfMissing("build_b"));
      assertFalse(requests.contains("POST /$/datasets"));
    }
  }

  @Test
  @DisplayName("a dataset on Fuseki without the OpenMetadata extension is refused before any write")
  void datasetWithoutTheExtensionIsRefusedBeforeAnyWrite() {
    optionsHeaders = Map.of(FusekiWriteCapabilities.REQUEST_ID, "1");
    try (JenaFusekiStorage storage = storage()) {
      requests.clear();
      IllegalStateException failure =
          assertThrows(
              IllegalStateException.class, () -> storage.createDatasetIfMissing("build_a"));
      assertTrue(
          failure.getMessage().contains("does not run the OpenMetadata Graph Store extension"),
          failure.getMessage());
      assertTrue(
          failure.getMessage().contains("OPENMETADATA_EXTENSION_ENABLED=true"),
          failure.getMessage());
      assertTrue(updates.isEmpty(), updates.toString());
      assertEquals(List.of("OPTIONS /build_a/data"), requests);
    }
  }

  @Test
  @DisplayName("each ontology graph write asks the store, not what readiness saw earlier")
  void everyOntologyGraphWriteAsksTheStoreAgain() {
    final Model release = ModelFactory.createDefaultModel();
    try (JenaFusekiStorage storage = storage()) {
      assertDoesNotThrow(storage::ensureStorageReady);
      optionsHeaders = Map.of(FusekiWriteCapabilities.REQUEST_ID, "1");
      requests.clear();
      assertThrows(
          RdfStorageUnsupportedException.class,
          () ->
              storage.replaceGraph(
                  "https://open-metadata.org/graph/ontology/" + UUID.randomUUID(),
                  UUID.randomUUID(),
                  release));
      assertTrue(
          requests.stream().noneMatch(sent -> sent.startsWith("PUT ") || sent.startsWith("POST ")),
          requests.toString());
    } finally {
      release.close();
    }
  }

  @Test
  @DisplayName("an activation that cannot reach Fuseki counts toward the circuit breaker")
  void unreachableActivationOpensTheCircuitBreaker() throws Exception {
    final int closedPort;
    try (ServerSocket socket = new ServerSocket(0)) {
      closedPort = socket.getLocalPort();
    }
    final RdfConfiguration config =
        new RdfConfiguration()
            .withEnabled(true)
            .withBaseUri(URI.create("https://open-metadata.org/"))
            .withRemoteEndpoint(URI.create("http://localhost:" + closedPort + DATASET_PATH))
            .withWriteMaxRetries(0);
    try (JenaFusekiStorage storage = new JenaFusekiStorage(config, delayMs -> {})) {
      final RuntimeException last = failActivationsUntilTheCircuitOpens(storage);
      assertInstanceOf(RdfStorageCircuitOpenException.class, last, String.valueOf(last));
    }
  }

  @Test
  @DisplayName(
      "a gateway answering the activation probe with 503 counts toward the circuit breaker")
  void unavailableActivationProbeOpensTheCircuitBreaker() {
    try (JenaFusekiStorage storage = storage()) {
      statusByPath.put("OPTIONS " + DATASET_PATH + "/data", 503);
      requests.clear();
      final RuntimeException last = failActivationsUntilTheCircuitOpens(storage);
      assertInstanceOf(RdfStorageCircuitOpenException.class, last, String.valueOf(last));
      assertTrue(
          requests.stream().noneMatch(sent -> sent.startsWith("PUT ") || sent.startsWith("POST ")),
          requests.toString());
    }
  }

  @Test
  @DisplayName("a guarantee readiness reported missing is not logged again on every graph write")
  void ontologyGraphWritesDoNotRepeatTheReadinessWarning() {
    optionsHeaders =
        Map.of(
            FusekiWriteCapabilities.DEADLINE, "50000",
            FusekiWriteCapabilities.LIMIT, "67108864",
            FusekiWriteCapabilities.UNION, "true",
            FusekiWriteCapabilities.UPDATE, "50000");
    final Logger logger = (Logger) LoggerFactory.getLogger(JenaFusekiStorage.class);
    final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    final Model release = ModelFactory.createDefaultModel();
    try (JenaFusekiStorage storage = storage()) {
      appender.start();
      logger.addAppender(appender);
      storage.ensureStorageReady();
      for (int write = 0; write < 2; write++) {
        storage.replaceGraph(
            "https://open-metadata.org/graph/ontology/" + UUID.randomUUID(),
            UUID.randomUUID(),
            release);
      }
      assertEquals(
          1,
          appender.list.stream()
              .map(ILoggingEvent::getFormattedMessage)
              .filter(message -> message.contains("lacks guarantees"))
              .filter(message -> message.contains(":" + server.getAddress().getPort() + "/"))
              .count(),
          appender.list.toString());
    } finally {
      logger.detachAppender(appender);
      appender.stop();
      release.close();
    }
  }

  @Test
  void startupReportsMissingPolicyFilterOnceAndAdminReadsStillWork() {
    final Logger logger = (Logger) LoggerFactory.getLogger(JenaFusekiStorage.class);
    final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.start();
    logger.addAppender(appender);
    try (JenaFusekiStorage storage = storage()) {
      storage.ensureStorageReady();
      storage.executeSparqlQuery("SELECT * WHERE { ?s ?p ?o }", "json");
      storage.executeSparqlQuery("SELECT * WHERE { ?s ?p ?o }", "json");
      assertEquals(
          1,
          appender.list.stream()
              .map(ILoggingEvent::getFormattedMessage)
              .filter(message -> message.contains(FusekiWriteCapabilities.POLICY_AST))
              .filter(message -> message.contains(":" + server.getAddress().getPort() + "/"))
              .count());
    } finally {
      logger.detachAppender(appender);
      appender.stop();
    }
  }

  @Test
  void theFirstCapabilityProbeReportsAMissingPolicyFilterOnce() {
    final Logger logger = (Logger) LoggerFactory.getLogger(JenaFusekiStorage.class);
    final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.start();
    logger.addAppender(appender);
    try (JenaFusekiStorage storage = storage()) {
      assertFalse(storage.supportsPolicyAst());
      assertFalse(storage.supportsPolicyAst());
      assertEquals(
          1,
          appender.list.stream()
              .filter(event -> event.getLevel() == Level.WARN)
              .map(ILoggingEvent::getFormattedMessage)
              .filter(message -> message.contains(FusekiWriteCapabilities.POLICY_AST))
              .count());
    } finally {
      logger.detachAppender(appender);
      appender.stop();
    }
  }

  @Test
  void aFusekiWithoutTheExtensionReportsTheMissingPolicyFilterOnceNotOnEveryProbe() {
    optionsHeaders = Map.of(FusekiWriteCapabilities.REQUEST_ID, "1");
    final Logger logger = (Logger) LoggerFactory.getLogger(JenaFusekiStorage.class);
    final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.start();
    logger.addAppender(appender);
    try (JenaFusekiStorage storage = storage()) {
      assertFalse(storage.supportsPolicyAst());
      assertFalse(storage.supportsPolicyAst());
      assertFalse(storage.refreshPolicyAstSupport());
      final List<String> warnings =
          appender.list.stream()
              .filter(event -> event.getLevel() == Level.WARN)
              .map(ILoggingEvent::getFormattedMessage)
              .filter(
                  message -> message.contains(RdfPolicyFilterUnavailableException.FUSEKI_MESSAGE))
              .toList();
      assertEquals(1, warnings.size(), warnings.toString());
      assertTrue(warnings.get(0).contains(":" + server.getAddress().getPort() + "/"));
    } finally {
      logger.detachAppender(appender);
      appender.stop();
    }
  }

  /**
   * With Knowledge Graph enforcement on and no policy filter, every non-admin caller is refused
   * before a query reaches the store, with a message that does not describe the deployment; an
   * administrator's reads are not filtered and still run.
   */
  @Test
  void scopedReadsFailClosedWithoutThePolicyFilterForUsersBotsAndImpersonatedUsers() {
    final Map<String, SubjectContext> callers =
        Map.of(
            "ordinary user", subject("alice", false, false, null),
            "bot", subject("ingestion-bot", false, true, null),
            "impersonated user", subject("alice", false, false, "ingestion-bot"));
    try (JenaFusekiStorage storage = storage();
        MockedStatic<PolicyEnforcement> enforcement =
            PolicyEnforcementStubs.enforcing(PolicyEnforcement.Surface.KNOWLEDGE_GRAPH)) {
      callers.forEach(
          (name, caller) -> {
            requests.clear();
            final RdfPolicyFilterUnavailableException refusal =
                assertThrows(
                    RdfPolicyFilterUnavailableException.class,
                    () ->
                        storage.executeSparqlQuery(SELECT_ALL, "json", AccessScope.forUser(caller)),
                    name);
            assertEquals(RdfPolicyFilterUnavailableException.CALLER_MESSAGE, refusal.getMessage());
            assertFalse(refusal.getMessage().contains(FusekiWriteCapabilities.POLICY_AST), name);
            assertFalse(refusal.getMessage().contains("openmetadata/fuseki"), name);
            assertEquals(
                503, new CatalogGenericExceptionMapper().toResponse(refusal).getStatus(), name);
            assertTrue(
                requests.stream().allMatch(request -> request.startsWith("OPTIONS ")),
                name + " sent " + requests);
          });

      assertDoesNotThrow(
          () ->
              storage.executeSparqlQuery(
                  SELECT_ALL, "json", AccessScope.forUser(subject("admin", true, false, null))));
    }
  }

  private static final String SELECT_ALL = "SELECT * WHERE { ?s ?p ?o }";

  private static SubjectContext subject(
      final String name, final boolean admin, final boolean bot, final String impersonatedBy) {
    return new SubjectContext(
        new User().withName(name).withIsAdmin(admin).withIsBot(bot), impersonatedBy);
  }

  @Test
  void policyFilterProbeWorksWithoutWriteExtensionsAndCanRefreshAfterAnUpgrade() {
    optionsHeaders = Map.of(FusekiWriteCapabilities.REQUEST_ID, "1");
    try (JenaFusekiStorage storage = storage()) {
      assertFalse(storage.supportsPolicyAst());

      optionsHeaders = Map.of(FusekiWriteCapabilities.POLICY_AST, "1");
      assertTrue(storage.refreshPolicyAstSupport());
      assertTrue(storage.supportsPolicyAst());
    }
  }

  private static RuntimeException failActivationsUntilTheCircuitOpens(
      final JenaFusekiStorage storage) {
    final Model release = ModelFactory.createDefaultModel();
    try {
      RuntimeException last = null;
      for (int attempt = 0;
          attempt < 10 && !(last instanceof RdfStorageCircuitOpenException);
          attempt++) {
        last =
            assertThrows(
                RuntimeException.class,
                () ->
                    storage.replaceGraph(
                        "https://open-metadata.org/graph/ontology/" + UUID.randomUUID(),
                        UUID.randomUUID(),
                        release));
      }
      return last;
    } finally {
      release.close();
    }
  }

  @Test
  @DisplayName("a path answered without a Fuseki request id names the dataset that was probed")
  void pathWithoutADatasetIsReportedAsMissing() {
    optionsHeaders = Map.of();
    try (JenaFusekiStorage storage = storage()) {
      IllegalStateException failure =
          assertThrows(
              IllegalStateException.class, () -> storage.createDatasetIfMissing("build_a"));
      assertTrue(failure.getMessage().contains("'build_a' does not exist"), failure.getMessage());
    }
  }

  @Test
  @DisplayName(
      "readiness writes a probe into a named graph, sees it without GRAPH, then removes it")
  void readinessProbesTheUnionDefaultGraphAndRemovesTheProbe() {
    try (JenaFusekiStorage storage = storage()) {
      assertDoesNotThrow(storage::ensureStorageReady);

      assertProbeWrittenThenRemoved();
    }
  }

  @Test
  @DisplayName("a build dataset whose default graph hides named graphs fails and is left clean")
  void buildDatasetWithoutUnionDefaultGraphFailsAndIsLeftClean() {
    try (JenaFusekiStorage storage = storage()) {
      askAnswer = false;
      requests.clear();

      IllegalStateException failure =
          assertThrows(
              IllegalStateException.class, () -> storage.createDatasetIfMissing("build_a"));

      assertTrue(failure.getMessage().contains("tdb2:unionDefaultGraph"), failure.getMessage());
      assertTrue(failure.getMessage().contains("'build_a'"), failure.getMessage());
      assertTrue(requests.contains("POST /build_a"), requests.toString());
      assertProbeWrittenThenRemoved();
    }
  }

  @Test
  @DisplayName("a dataset that rejects SPARQL updates fails readiness naming the status")
  void datasetRejectingUpdatesFailsNamingTheStatus() {
    try (JenaFusekiStorage storage = storage()) {
      statusByPath.put("POST /build_a", 400);

      IllegalStateException failure =
          assertThrows(
              IllegalStateException.class, () -> storage.createDatasetIfMissing("build_a"));

      assertTrue(
          failure.getMessage().contains("did not accept a SPARQL update (HTTP 400)"),
          failure.getMessage());
      assertTrue(failure.getMessage().contains("'build_a'"), failure.getMessage());
    }
  }

  @Test
  @DisplayName("a dataset whose disk guard refuses writes is reachable, so readiness does not fail")
  void aDatasetBelowItsFreeSpaceReserveIsStillReady() {
    try (JenaFusekiStorage storage = storage()) {
      statusByPath.put("POST /build_a", 507);

      assertDoesNotThrow(() -> storage.createDatasetIfMissing("build_a"));
    }
  }

  @Test
  @DisplayName("a reconcile batch the disk guard refuses reaches the caller as a low-disk refusal")
  void aReconcileBatchTheGuardRefusesIsALowDiskRefusal() {
    try (JenaFusekiStorage storage = storage()) {
      statusByPath.put("POST " + DATASET_PATH, 507);
      final Model model = ModelFactory.createDefaultModel();
      model.add(model.createResource("urn:test:table"), RDFS.label, "table");
      final List<RdfStorageInterface.EntityWriteRequest> batch =
          List.of(new RdfStorageInterface.EntityWriteRequest("table", UUID.randomUUID(), model));

      assertThrows(
          RdfStorageLowDiskException.class,
          () -> storage.bulkStoreEntities(batch, RdfWriteMode.RECONCILE));
    }
  }

  @Test
  @DisplayName("a probe write with an unknown outcome is still removed, since it may land later")
  void probeWriteWithAnUnknownOutcomeIsStillRemoved() {
    try (JenaFusekiStorage storage = storage()) {
      statusByPath.put("POST /build_a", 503);

      IllegalStateException failure =
          assertThrows(
              IllegalStateException.class, () -> storage.createDatasetIfMissing("build_a"));

      assertTrue(
          failure.getMessage().contains("did not accept a SPARQL update (HTTP 503)"),
          failure.getMessage());
      assertProbeWrittenThenRemoved();
    }
  }

  private void assertProbeWrittenThenRemoved() {
    assertEquals(2, updates.size(), updates.toString());
    assertTrue(updates.getFirst().contains("INSERT DATA"), updates.getFirst());
    assertTrue(updates.getLast().contains("DELETE DATA"), updates.getLast());
    assertEquals(probeSubject(updates.getFirst()), probeSubject(updates.getLast()));
  }

  private static String probeSubject(String update) {
    Matcher subject = PROBE_SUBJECT.matcher(update);
    assertTrue(subject.find(), update);
    return subject.group();
  }

  @Test
  @DisplayName("an existing dataset is not re-created")
  void createDatasetIfMissingSkipsWhenPresent() {
    JenaFusekiStorage storage = storage();
    statusByPath.put("/$/datasets/build_a", 200);
    requests.clear();

    storage.createDatasetIfMissing("build_a");

    assertFalse(requests.contains("POST /$/datasets"), "an existing dataset must not be recreated");
  }

  @Test
  @DisplayName("deleting tolerates 404 but surfaces other failures")
  void deleteDatasetTreatsMissingAsDone() {
    JenaFusekiStorage storage = storage();

    statusByPath.put("DELETE /$/datasets/build_a", 404);
    storage.deleteDataset("build_a");

    statusByPath.put("DELETE /$/datasets/build_a", 500);
    IllegalStateException failure =
        assertThrows(IllegalStateException.class, () -> storage.deleteDataset("build_a"));
    assertTrue(failure.getMessage().contains("build_a"));
  }

  @Test
  @DisplayName("server heap is read from the Prometheus endpoint, and absent metrics are empty")
  void serverHeapComesFromMetricsEndpoint() {
    JenaFusekiStorage storage = storage();
    bodyForPath =
        (method, path) ->
            path.equals("/$/metrics")
                ? "jvm_memory_max_bytes{area=\"heap\",id=\"G1 Old Gen\",} 4.294967296E9\n"
                : "";

    OptionalLong heap = storage.fetchServerMaxHeapBytes();
    assertTrue(heap.isPresent());
    assertEquals(4L << 30, heap.getAsLong());

    statusByPath.put("/$/metrics", 401);
    assertTrue(
        storage.fetchServerMaxHeapBytes().isEmpty(),
        "an unauthorized scrape must fall back to defaults rather than fail the run");
  }

  @Test
  @DisplayName("the storage report is read where the openmetadata/fuseki image serves it")
  void storageReportIsReadFromTheImage() {
    JenaFusekiStorage storage = storage();
    bodyForPath =
        (method, path) ->
            path.equals(JenaFusekiStorage.STORAGE_REPORT_PATH)
                ? "{\"totalBytes\":1000,\"usableBytes\":80,\"reserveBytes\":100,"
                    + "\"lowOnSpace\":true}"
                : "";

    StorageFacts facts = storage.storageFacts().orElseThrow();

    assertEquals(1000, facts.totalBytes());
    assertEquals(80, facts.usableBytes());
    assertTrue(facts.lowOnSpace());
    assertTrue(requests.contains("GET " + JenaFusekiStorage.STORAGE_REPORT_PATH));
  }

  @Test
  @DisplayName("an image without the storage report, or one the account cannot read, has no facts")
  void missingStorageReportMeansScheduleOnly() {
    JenaFusekiStorage storage = storage();

    statusByPath.put(JenaFusekiStorage.STORAGE_REPORT_PATH, 404);
    assertTrue(storage.storageFacts().isEmpty(), "stock Fuseki, or the extension turned off");

    statusByPath.put(JenaFusekiStorage.STORAGE_REPORT_PATH, 401);
    assertTrue(storage.storageFacts().isEmpty(), "a non-admin account");

    statusByPath.remove(JenaFusekiStorage.STORAGE_REPORT_PATH);
    bodyForPath = (method, path) -> "<html>not a report</html>";
    assertTrue(storage.storageFacts().isEmpty(), "something else answering on that path");
  }
}
