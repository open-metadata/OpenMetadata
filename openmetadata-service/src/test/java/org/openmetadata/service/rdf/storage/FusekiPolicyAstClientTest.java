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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpHeaders;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.openmetadata.schema.api.configuration.rdf.RdfConfiguration;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.service.rdf.inference.InferenceDirtyMarker;
import org.openmetadata.service.security.listaccess.AccessScope;
import org.openmetadata.service.security.listaccess.FusekiPolicyAstRenderer;
import org.openmetadata.service.security.listaccess.ListAccess;
import org.openmetadata.service.security.listaccess.PolicyPushdown;
import org.openmetadata.service.security.listaccess.PushdownPlan;
import org.openmetadata.service.security.listaccess.RowPredicate;
import org.openmetadata.service.security.policyenforcement.PolicyEnforcement;
import org.openmetadata.service.security.policyenforcement.PolicyEnforcementStubs;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

class FusekiPolicyAstClientTest {
  private MockedStatic<PolicyEnforcement> policyEnforcement;

  @BeforeEach
  void enforceKnowledgeGraphPolicies() {
    policyEnforcement = PolicyEnforcementStubs.enforcing(PolicyEnforcement.Surface.KNOWLEDGE_GRAPH);
  }

  @AfterEach
  void restorePolicyEnforcement() {
    policyEnforcement.close();
  }

  private static final String EMPTY_SPARQL_JSON =
      "{\"head\":{\"vars\":[\"s\"]},\"results\":{\"bindings\":[]}}";

  @Test
  void capabilitiesNegotiatesPolicyAstHeader() {
    HttpHeaders withPolicyAst =
        HttpHeaders.of(
            Map.of(
                FusekiWriteCapabilities.DEADLINE, List.of("50000"),
                FusekiWriteCapabilities.LIMIT, List.of("67108864"),
                FusekiWriteCapabilities.QUERY, List.of("50000"),
                FusekiWriteCapabilities.UPDATE, List.of("50000"),
                FusekiWriteCapabilities.POLICY_AST, List.of("1")),
            (a, b) -> true);
    FusekiWriteCapabilities supported =
        FusekiWriteCapabilities.negotiate(200, withPolicyAst, "http://fuseki:3030", "om");
    assertTrue(supported.policyAstSupported());

    HttpHeaders withoutPolicyAst =
        HttpHeaders.of(
            Map.of(
                FusekiWriteCapabilities.DEADLINE, List.of("50000"),
                FusekiWriteCapabilities.LIMIT, List.of("67108864"),
                FusekiWriteCapabilities.QUERY, List.of("50000"),
                FusekiWriteCapabilities.UPDATE, List.of("50000")),
            (a, b) -> true);
    FusekiWriteCapabilities legacy =
        FusekiWriteCapabilities.negotiate(200, withoutPolicyAst, "http://fuseki:3030", "om");
    assertFalse(legacy.policyAstSupported());
  }

  @Test
  void defaultRdfStorageInterfaceFailsClosedForNonAdminUserScope() {
    RdfStorageInterface stub =
        (RdfStorageInterface)
            java.lang.reflect.Proxy.newProxyInstance(
                RdfStorageInterface.class.getClassLoader(),
                new Class<?>[] {RdfStorageInterface.class},
                (proxy, method, args) -> {
                  if (method.isDefault()) {
                    return java.lang.reflect.InvocationHandler.invokeDefault(proxy, method, args);
                  }
                  return EMPTY_SPARQL_JSON;
                });

    SubjectContext nonAdmin =
        new SubjectContext(
            new User().withId(UUID.randomUUID()).withName("reader").withIsAdmin(false), null);
    assertThrows(
        NullPointerException.class,
        () -> stub.executeSparqlQuery("SELECT ?s WHERE { ?s ?p ?o }", "json", null));
    assertThrows(
        RdfStorageUnsupportedException.class,
        () ->
            stub.executeSparqlQuery(
                "SELECT ?s WHERE { ?s ?p ?o }", "json", AccessScope.forUser(nonAdmin)));
    assertEquals(
        EMPTY_SPARQL_JSON,
        stub.executeSparqlQuery(
            "SELECT ?s WHERE { ?s ?p ?o }",
            "json",
            AccessScope.system(AccessScope.SystemReason.UNIT_TEST)));
  }

  @Test
  void jenaFusekiStorageSendsPolicyAstHeaderAndFailsClosedWhenServerLacksCapability()
      throws Exception {
    AtomicReference<String> advertisedVersion = new AtomicReference<>("1");
    AtomicReference<String> receivedPolicyAstHeader = new AtomicReference<>();

    HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/om/data",
        exchange -> {
          exchange.getResponseHeaders().add(FusekiWriteCapabilities.DEADLINE, "50000");
          exchange.getResponseHeaders().add(FusekiWriteCapabilities.LIMIT, "67108864");
          exchange.getResponseHeaders().add(FusekiWriteCapabilities.QUERY, "50000");
          exchange.getResponseHeaders().add(FusekiWriteCapabilities.UPDATE, "50000");
          if (advertisedVersion.get() != null) {
            exchange
                .getResponseHeaders()
                .add(FusekiWriteCapabilities.POLICY_AST, advertisedVersion.get());
          }
          exchange.sendResponseHeaders(200, -1);
          exchange.close();
        });
    com.sun.net.httpserver.HttpHandler sparqlHandler =
        exchange -> {
          receivedPolicyAstHeader.set(
              exchange.getRequestHeaders().getFirst(FusekiWriteCapabilities.POLICY_AST));
          byte[] body = EMPTY_SPARQL_JSON.getBytes(StandardCharsets.UTF_8);
          exchange.getResponseHeaders().add("Content-Type", "application/sparql-results+json");
          exchange.sendResponseHeaders(200, body.length);
          exchange.getResponseBody().write(body);
          exchange.close();
        };
    server.createContext("/om/sparql", sparqlHandler);
    server.createContext("/om/query", sparqlHandler);
    server.createContext("/om", sparqlHandler);
    server.start();

    try {
      String endpoint = "http://127.0.0.1:" + server.getAddress().getPort() + "/om";
      RdfConfiguration config =
          new RdfConfiguration()
              .withEnabled(true)
              .withStorageType(RdfConfiguration.StorageType.FUSEKI)
              .withRemoteEndpoint(URI.create(endpoint));

      SubjectContext nonAdmin =
          new SubjectContext(
              new User().withId(UUID.randomUUID()).withName("alice").withIsAdmin(false), null);
      SubjectContext admin =
          new SubjectContext(
              new User().withId(UUID.randomUUID()).withName("admin").withIsAdmin(true), null);
      String expectedAst = "{\"op\":\"ATTR\",\"family\":\"domainTree\",\"value\":\"Engineering\"}";

      try (JenaFusekiStorage storage = new JenaFusekiStorage(config);
          MockedStatic<ListAccess> listAccessMock = mockStatic(ListAccess.class)) {
        listAccessMock
            .when(() -> ListAccess.forFuseki(any(), any(), eq(false)))
            .thenReturn(new PushdownPlan<>(expectedAst, true));

        // 1. Non-admin user query sends X-OpenMetadata-Policy-Ast header
        String userResult =
            storage.executeSparqlQuery(
                "SELECT ?s WHERE { ?s ?p ?o }", "json", AccessScope.forUser(nonAdmin));
        assertNotNull(userResult);
        assertEquals(expectedAst, receivedPolicyAstHeader.get());

        // 2. Admin and system scopes omit X-OpenMetadata-Policy-Ast header
        receivedPolicyAstHeader.set("sentinel");
        storage.executeSparqlQuery(
            "SELECT ?s WHERE { ?s ?p ?o }", "json", AccessScope.forUser(admin));
        assertNull(receivedPolicyAstHeader.get());

        receivedPolicyAstHeader.set("sentinel");
        storage.executeSparqlQuery(
            "SELECT ?s WHERE { ?s ?p ?o }",
            "json",
            AccessScope.system(AccessScope.SystemReason.UNIT_TEST));
        assertNull(receivedPolicyAstHeader.get());
      }

      // 3. Only a dataset advertising version 2 gets the plan that refers to teams by id
      String ownerInTeamAst =
          "{\"op\":\"OWNER_IN_TEAM\",\"teams\":[\""
              + UUID.randomUUID()
              + "\"],\"members\":\""
              + "0".repeat(64)
              + "\"}";
      advertisedVersion.set("2");
      try (JenaFusekiStorage storage = new JenaFusekiStorage(config);
          MockedStatic<ListAccess> listAccessMock = mockStatic(ListAccess.class)) {
        listAccessMock
            .when(() -> ListAccess.forFuseki(any(), any(), eq(false)))
            .thenReturn(new PushdownPlan<>(expectedAst, true));
        listAccessMock
            .when(() -> ListAccess.forFuseki(any(), any(), eq(true)))
            .thenReturn(new PushdownPlan<>(ownerInTeamAst, true));
        storage.executeSparqlQuery(
            "SELECT ?s WHERE { ?s ?p ?o }", "json", AccessScope.forUser(nonAdmin));
        assertEquals(ownerInTeamAst, receivedPolicyAstHeader.get());
      }

      // 4. When Fuseki does not advertise X-OpenMetadata-Policy-Ast, non-admin queries fail closed
      advertisedVersion.set(null);
      try (JenaFusekiStorage legacyStorage = new JenaFusekiStorage(config)) {
        assertThrows(
            RdfStorageUnsupportedException.class,
            () ->
                legacyStorage.executeSparqlQuery(
                    "SELECT ?s WHERE { ?s ?p ?o }", "json", AccessScope.forUser(nonAdmin)));
      }
    } finally {
      server.stop(0);
    }
  }

  /**
   * Fuseki is rolled back to an image that advertises version 1 while OpenMetadata runs: the old
   * parser refuses the leaf with a 400, OpenMetadata re-probes and retries that read with the
   * version 1 header instead of failing every large-team read until a restart.
   */
  @Test
  void aRefusedLeafReprobesAndRetriesTheReadWithVersionOne() throws Exception {
    VersionedFuseki fuseki = VersionedFuseki.start("2");
    try (JenaFusekiStorage storage = new JenaFusekiStorage(fuseki.config());
        MockedStatic<ListAccess> listAccess = mockVersionedPlans()) {
      storage.executeSparqlQuery(ANY_QUERY, "json", AccessScope.forUser(nonAdmin()));
      assertEquals(OWNER_IN_TEAM_AST, fuseki.lastHeader());

      fuseki.advertise("1");
      String result =
          storage.executeSparqlQuery(ANY_QUERY, "json", AccessScope.forUser(nonAdmin()));

      assertNotNull(result);
      assertEquals(LISTED_AST, fuseki.lastHeader());
      assertEquals(1, fuseki.refusals());
      storage.executeSparqlQuery(ANY_QUERY, "json", AccessScope.forUser(nonAdmin()));
      assertEquals(LISTED_AST, fuseki.lastHeader());
      assertEquals(1, fuseki.refusals());
    } finally {
      fuseki.stop();
    }
  }

  /**
   * A plan that refers to a team by its member digest may select fewer rows than the caller can
   * see, so the read says its access filter was not exact.
   */
  @Test
  void aReadFilteredByTheTeamLeafIsReportedInexact() throws Exception {
    VersionedFuseki fuseki = VersionedFuseki.start("2");
    try (JenaFusekiStorage storage = new JenaFusekiStorage(fuseki.config());
        MockedStatic<ListAccess> listAccess = mockVersionedPlans()) {
      SparqlReadResult read = observedRead(storage, AccessScope.forUser(nonAdmin()));

      assertEquals(OWNER_IN_TEAM_AST, fuseki.lastHeader());
      assertFalse(read.exact());
      assertEquals(EMPTY_SPARQL_JSON, read.body().replaceAll("\\s", ""));
    } finally {
      fuseki.stop();
    }
  }

  @Test
  void aReadFilteredByAnExactMemberListIsReportedExact() throws Exception {
    VersionedFuseki fuseki = VersionedFuseki.start("1");
    try (JenaFusekiStorage storage = new JenaFusekiStorage(fuseki.config());
        MockedStatic<ListAccess> listAccess = mockVersionedPlans()) {
      SparqlReadResult read = observedRead(storage, AccessScope.forUser(nonAdmin()));

      assertEquals(LISTED_AST, fuseki.lastHeader());
      assertTrue(read.exact());
    } finally {
      fuseki.stop();
    }
  }

  /** A read resent with the version 1 header is as exact as the header it was resent with. */
  @Test
  void aReadResentWithVersionOneReportsTheExactnessOfTheResentHeader() throws Exception {
    VersionedFuseki fuseki = VersionedFuseki.start("2");
    try (JenaFusekiStorage storage = new JenaFusekiStorage(fuseki.config());
        MockedStatic<ListAccess> listAccess = mockVersionedPlans()) {
      observedRead(storage, AccessScope.forUser(nonAdmin()));
      fuseki.advertise("1");

      SparqlReadResult resent = observedRead(storage, AccessScope.forUser(nonAdmin()));

      assertEquals(1, fuseki.refusals());
      assertEquals(LISTED_AST, fuseki.lastHeader());
      assertTrue(resent.exact());
    } finally {
      fuseki.stop();
    }
  }

  @Test
  void aReadTheKnowledgeGraphDoesNotFilterIsReportedExact() throws Exception {
    VersionedFuseki fuseki = VersionedFuseki.start("2");
    try (JenaFusekiStorage storage = new JenaFusekiStorage(fuseki.config());
        MockedStatic<ListAccess> listAccess = mockVersionedPlans()) {
      SparqlReadResult read =
          observedRead(storage, AccessScope.system(AccessScope.SystemReason.UNIT_TEST));

      assertNull(fuseki.lastHeader());
      assertTrue(read.exact());
      listAccess.verifyNoInteractions();
    } finally {
      fuseki.stop();
    }
  }

  /** A storage wrapped by the inference and asserted-graph decorators keeps the read's flag. */
  @Test
  void aForwardingStorageKeepsTheExactnessOfItsDelegatesRead() throws Exception {
    VersionedFuseki fuseki = VersionedFuseki.start("2");
    try (JenaFusekiStorage storage = new JenaFusekiStorage(fuseki.config());
        MockedStatic<ListAccess> listAccess = mockVersionedPlans()) {
      RdfStorageInterface forwarding =
          new InferenceInvalidatingRdfStorage(storage, mock(InferenceDirtyMarker.class));

      SparqlReadResult read = observedRead(forwarding, AccessScope.forUser(nonAdmin()));

      assertFalse(read.exact());
    } finally {
      fuseki.stop();
    }
  }

  private static SparqlReadResult observedRead(RdfStorageInterface storage, AccessScope scope) {
    return AccessFilterExactness.observe(
        scope, () -> storage.executeSparqlQuery(ANY_QUERY, "json", scope));
  }

  /** Fuseki is upgraded under a running OpenMetadata: the next probe after the interval sees it. */
  @Test
  void anUpgradedFusekiIsSeenOnceTheCapabilitiesAreRefreshed() throws Exception {
    VersionedFuseki fuseki = VersionedFuseki.start("1");
    AtomicLong now = new AtomicLong();
    try (JenaFusekiStorage storage = new JenaFusekiStorage(fuseki.config());
        MockedStatic<ListAccess> listAccess = mockVersionedPlans()) {
      storage.useNanoClock(now::get);
      storage.executeSparqlQuery(ANY_QUERY, "json", AccessScope.forUser(nonAdmin()));
      assertEquals(LISTED_AST, fuseki.lastHeader());

      fuseki.advertise("2");
      storage.executeSparqlQuery(ANY_QUERY, "json", AccessScope.forUser(nonAdmin()));
      assertEquals(LISTED_AST, fuseki.lastHeader());

      now.addAndGet(JenaFusekiStorage.CAPABILITIES_REFRESH_INTERVAL.toNanos());
      storage.executeSparqlQuery(ANY_QUERY, "json", AccessScope.forUser(nonAdmin()));
      assertEquals(OWNER_IN_TEAM_AST, fuseki.lastHeader());
    } finally {
      fuseki.stop();
    }
  }

  /**
   * A read that loaded the version 2 capabilities before another read's leaf was refused must not
   * store them again over the re-probed version 1: that would send the leaf, and pay a refusal, a
   * probe and a resend, once more.
   */
  @Test
  void aReadStartedBeforeARefusedLeafDoesNotRestoreVersionTwo() throws Exception {
    VersionedFuseki fuseki = VersionedFuseki.start("2");
    ExecutorService earlierReader = Executors.newSingleThreadExecutor();
    try (JenaFusekiStorage storage = new JenaFusekiStorage(fuseki.config());
        MockedStatic<ListAccess> listAccess = mockVersionedPlans()) {
      storage.executeSparqlQuery(ANY_QUERY, "json", AccessScope.forUser(nonAdmin()));
      PausedClock clock = new PausedClock();
      storage.useNanoClock(clock);

      Future<String> earlierRead = earlierReader.submit(() -> clock.readOnPausedThread(storage));
      clock.awaitPaused();
      fuseki.advertise("1");
      storage.executeSparqlQuery(ANY_QUERY, "json", AccessScope.forUser(nonAdmin()));
      assertEquals(1, fuseki.refusals());

      clock.resume();
      assertNotNull(earlierRead.get(30, TimeUnit.SECONDS));
      storage.executeSparqlQuery(ANY_QUERY, "json", AccessScope.forUser(nonAdmin()));

      assertEquals(LISTED_AST, fuseki.lastHeader());
      assertEquals(1, fuseki.refusals());
    } finally {
      earlierReader.shutdownNow();
      fuseki.stop();
    }
  }

  /** When the capabilities expire, one read probes; reads meanwhile keep the last capabilities. */
  @Test
  void onlyOneReadProbesWhenTheCapabilitiesExpire() throws Exception {
    VersionedFuseki fuseki = VersionedFuseki.start("1");
    ExecutorService probingReader = Executors.newSingleThreadExecutor();
    AtomicLong now = new AtomicLong();
    try (JenaFusekiStorage storage = new JenaFusekiStorage(fuseki.config());
        MockedStatic<ListAccess> listAccess = mockVersionedPlans()) {
      storage.useNanoClock(now::get);
      storage.executeSparqlQuery(ANY_QUERY, "json", AccessScope.forUser(nonAdmin()));
      assertEquals(1, fuseki.probes());

      now.addAndGet(JenaFusekiStorage.CAPABILITIES_REFRESH_INTERVAL.toNanos());
      CountDownLatch releaseProbe = fuseki.holdNextProbe();
      Future<String> probingRead = probingReader.submit(() -> readOnThisThread(storage));
      fuseki.awaitHeldProbe();
      storage.executeSparqlQuery(ANY_QUERY, "json", AccessScope.forUser(nonAdmin()));
      releaseProbe.countDown();
      assertNotNull(probingRead.get(30, TimeUnit.SECONDS));

      assertEquals(2, fuseki.probes());
    } finally {
      fuseki.releaseHeldProbe();
      probingReader.shutdownNow();
      fuseki.stop();
    }
  }

  /**
   * A Fuseki that still advertises version 2 but refuses the header with the leaf (one still over
   * its size limit) is re-probed after the first refusal, then at most once per interval, not on
   * every refused read.
   */
  @Test
  void refusalsByAVersionTwoFusekiReprobeAtMostOncePerInterval() throws Exception {
    VersionedFuseki fuseki = VersionedFuseki.start("2");
    AtomicLong now = new AtomicLong();
    try (JenaFusekiStorage storage = new JenaFusekiStorage(fuseki.config());
        MockedStatic<ListAccess> listAccess = mockVersionedPlans()) {
      storage.useNanoClock(now::get);
      fuseki.refuseEveryLeaf();

      assertThrows(RuntimeException.class, () -> readAsNonAdmin(storage));
      assertEquals(2, fuseki.probes());
      assertThrows(RuntimeException.class, () -> readAsNonAdmin(storage));
      now.addAndGet(JenaFusekiStorage.REFUSAL_REPROBE_INTERVAL.toNanos() - 1);
      assertThrows(RuntimeException.class, () -> readAsNonAdmin(storage));
      assertEquals(2, fuseki.probes());

      now.incrementAndGet();
      assertThrows(RuntimeException.class, () -> readAsNonAdmin(storage));
      assertEquals(3, fuseki.probes());
      assertEquals(4, fuseki.refusals());
    } finally {
      fuseki.stop();
    }
  }

  private static String readAsNonAdmin(JenaFusekiStorage storage) {
    return storage.executeSparqlQuery(ANY_QUERY, "json", AccessScope.forUser(nonAdmin()));
  }

  /** Static mocks are per thread, so a read on another thread installs its own. */
  private static String readOnThisThread(JenaFusekiStorage storage) {
    try (MockedStatic<PolicyEnforcement> enforcement =
            PolicyEnforcementStubs.enforcing(PolicyEnforcement.Surface.KNOWLEDGE_GRAPH);
        MockedStatic<ListAccess> listAccess = mockVersionedPlans()) {
      return storage.executeSparqlQuery(ANY_QUERY, "json", AccessScope.forUser(nonAdmin()));
    }
  }

  /**
   * A clock that stops the first read on the thread it is armed for, inside the capability check,
   * between loading the cached capabilities and deciding whether they are fresh.
   */
  private static final class PausedClock implements LongSupplier {
    private final CountDownLatch paused = new CountDownLatch(1);
    private final CountDownLatch resumed = new CountDownLatch(1);
    private final AtomicReference<Thread> pausedThread = new AtomicReference<>();
    private final AtomicBoolean armed = new AtomicBoolean();

    String readOnPausedThread(JenaFusekiStorage storage) {
      pausedThread.set(Thread.currentThread());
      armed.set(true);
      return readOnThisThread(storage);
    }

    @Override
    public long getAsLong() {
      if (Thread.currentThread() == pausedThread.get() && armed.compareAndSet(true, false)) {
        paused.countDown();
        awaitQuietly(resumed);
      }
      return 0L;
    }

    void awaitPaused() throws InterruptedException {
      assertTrue(paused.await(30, TimeUnit.SECONDS), "the earlier read never reached the check");
    }

    void resume() {
      resumed.countDown();
    }
  }

  private static void awaitQuietly(CountDownLatch latch) {
    try {
      assertTrue(latch.await(30, TimeUnit.SECONDS), "never released");
    } catch (InterruptedException exception) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(exception);
    }
  }

  private static final String ANY_QUERY = "SELECT ?s WHERE { ?s ?p ?o }";
  private static final String LISTED_AST =
      "{\"op\":\"ATTR\",\"family\":\"owner\",\"value\":\"" + new UUID(5L, 1L) + "\"}";
  private static final String OWNER_IN_TEAM_AST =
      "{\"op\":\"OWNER_IN_TEAM\",\"teams\":[\""
          + new UUID(5L, 2L)
          + "\"],\"members\":\""
          + "0".repeat(64)
          + "\"}";

  private static MockedStatic<ListAccess> mockVersionedPlans() {
    MockedStatic<ListAccess> listAccess = mockStatic(ListAccess.class);
    listAccess
        .when(() -> ListAccess.forFuseki(any(), any(), eq(false)))
        .thenReturn(new PushdownPlan<>(LISTED_AST, true));
    listAccess
        .when(() -> ListAccess.forFuseki(any(), any(), eq(true)))
        .thenReturn(new PushdownPlan<>(OWNER_IN_TEAM_AST, false));
    return listAccess;
  }

  private static SubjectContext nonAdmin() {
    return new SubjectContext(
        new User().withId(new UUID(5L, 3L)).withName("alice").withIsAdmin(false), null);
  }

  /** A Fuseki whose advertised version can change, refusing the leaf as a version 1 parser does. */
  private record VersionedFuseki(
      HttpServer server,
      ExecutorService handlers,
      AtomicReference<String> version,
      AtomicReference<String> header,
      AtomicInteger refused,
      AtomicInteger probed,
      AtomicReference<ProbeHold> hold,
      AtomicBoolean refusesEveryLeaf) {
    static VersionedFuseki start(String advertised) throws Exception {
      VersionedFuseki fuseki =
          new VersionedFuseki(
              HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0),
              Executors.newCachedThreadPool(),
              new AtomicReference<>(advertised),
              new AtomicReference<>(),
              new AtomicInteger(),
              new AtomicInteger(),
              new AtomicReference<>(),
              new AtomicBoolean());
      fuseki.server.createContext("/om/data", fuseki::options);
      fuseki.server.createContext("/om/sparql", fuseki::query);
      // An unfiltered read goes through the dataset connection, which queries the dataset URL.
      fuseki.server.createContext("/om", fuseki::query);
      fuseki.server.setExecutor(fuseki.handlers);
      fuseki.server.start();
      return fuseki;
    }

    /** The next OPTIONS probe waits until the returned latch is released; later ones do not. */
    CountDownLatch holdNextProbe() {
      ProbeHold probeHold =
          new ProbeHold(new AtomicBoolean(true), new CountDownLatch(1), new CountDownLatch(1));
      hold.set(probeHold);
      return probeHold.release();
    }

    void awaitHeldProbe() throws InterruptedException {
      assertTrue(hold.get().reached().await(30, TimeUnit.SECONDS), "no probe was held");
    }

    void releaseHeldProbe() {
      ProbeHold probeHold = hold.get();
      if (probeHold != null) {
        probeHold.release().countDown();
      }
    }

    int probes() {
      return probed.get();
    }

    private void options(HttpExchange exchange) throws IOException {
      probed.incrementAndGet();
      ProbeHold probeHold = hold.get();
      if (probeHold != null && probeHold.armed().compareAndSet(true, false)) {
        probeHold.reached().countDown();
        awaitQuietly(probeHold.release());
      }
      exchange.getResponseHeaders().add(FusekiWriteCapabilities.DEADLINE, "50000");
      exchange.getResponseHeaders().add(FusekiWriteCapabilities.LIMIT, "67108864");
      exchange.getResponseHeaders().add(FusekiWriteCapabilities.QUERY, "50000");
      exchange.getResponseHeaders().add(FusekiWriteCapabilities.UPDATE, "50000");
      exchange.getResponseHeaders().add(FusekiWriteCapabilities.POLICY_AST, version.get());
      exchange.sendResponseHeaders(200, -1);
      exchange.close();
    }

    private void query(HttpExchange exchange) throws IOException {
      String received = exchange.getRequestHeaders().getFirst(FusekiWriteCapabilities.POLICY_AST);
      header.set(received);
      byte[] body;
      boolean refusesLeaf = refusesEveryLeaf.get() || "1".equals(version.get());
      if (refusesLeaf && received != null && received.contains("OWNER_IN_TEAM")) {
        refused.incrementAndGet();
        body =
            "Invalid X-OpenMetadata-Policy-Ast: Unsupported Policy AST operator"
                .getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(400, body.length);
      } else {
        body = EMPTY_SPARQL_JSON.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/sparql-results+json");
        exchange.sendResponseHeaders(200, body.length);
      }
      exchange.getResponseBody().write(body);
      exchange.close();
    }

    void advertise(String advertised) {
      version.set(advertised);
    }

    /** Refuses the leaf whatever version it advertises, as a header over the size limit is. */
    void refuseEveryLeaf() {
      refusesEveryLeaf.set(true);
    }

    String lastHeader() {
      return header.get();
    }

    int refusals() {
      return refused.get();
    }

    RdfConfiguration config() {
      return new RdfConfiguration()
          .withEnabled(true)
          .withStorageType(RdfConfiguration.StorageType.FUSEKI)
          .withRemoteEndpoint(
              URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/om"));
    }

    void stop() {
      server.stop(0);
      handlers.shutdownNow();
    }
  }

  private record ProbeHold(AtomicBoolean armed, CountDownLatch reached, CountDownLatch release) {}

  @Test
  void unicodePolicyValuesAreJsonEscapedToAsciiAndRoundTripOverHttp() throws Exception {
    AtomicReference<String> receivedPolicyAstHeader = new AtomicReference<>();

    HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/om/data",
        exchange -> {
          exchange.getResponseHeaders().add(FusekiWriteCapabilities.DEADLINE, "50000");
          exchange.getResponseHeaders().add(FusekiWriteCapabilities.LIMIT, "67108864");
          exchange.getResponseHeaders().add(FusekiWriteCapabilities.QUERY, "50000");
          exchange.getResponseHeaders().add(FusekiWriteCapabilities.UPDATE, "50000");
          exchange.getResponseHeaders().add(FusekiWriteCapabilities.POLICY_AST, "1");
          exchange.sendResponseHeaders(200, -1);
          exchange.close();
        });
    server.createContext(
        "/om/sparql",
        exchange -> {
          receivedPolicyAstHeader.set(
              exchange.getRequestHeaders().getFirst(FusekiWriteCapabilities.POLICY_AST));
          byte[] body = EMPTY_SPARQL_JSON.getBytes(StandardCharsets.UTF_8);
          exchange.getResponseHeaders().add("Content-Type", "application/sparql-results+json");
          exchange.sendResponseHeaders(200, body.length);
          exchange.getResponseBody().write(body);
          exchange.close();
        });
    server.start();

    try {
      RowPredicate unicodePredicate =
          RowPredicate.and(
              List.of(
                  new RowPredicate.InDomains(Set.of("工程")),
                  RowPredicate.not(new RowPredicate.TaggedAny(Set.of("PII.Café")))));
      PushdownPlan<String> rendered =
          new FusekiPolicyAstRenderer().render(unicodePredicate, PolicyPushdown.Bound.LOWER_BOUND);

      assertTrue(
          rendered.query().chars().allMatch(ch -> ch <= 0x7F),
          "Rendered Policy AST header must be 7-bit ASCII safe: " + rendered.query());

      String endpoint = "http://127.0.0.1:" + server.getAddress().getPort() + "/om";
      RdfConfiguration config =
          new RdfConfiguration()
              .withEnabled(true)
              .withStorageType(RdfConfiguration.StorageType.FUSEKI)
              .withRemoteEndpoint(URI.create(endpoint));
      SubjectContext nonAdmin =
          new SubjectContext(
              new User().withId(UUID.randomUUID()).withName("alice").withIsAdmin(false), null);

      try (JenaFusekiStorage storage = new JenaFusekiStorage(config);
          MockedStatic<ListAccess> listAccessMock = mockStatic(ListAccess.class)) {
        listAccessMock
            .when(() -> ListAccess.forFuseki(any(), any(), anyBoolean()))
            .thenReturn(rendered);

        String result =
            storage.executeSparqlQuery(
                "SELECT ?s WHERE { ?s ?p ?o }", "json", AccessScope.forUser(nonAdmin));
        assertNotNull(result);
      }

      String wireHeader = receivedPolicyAstHeader.get();
      assertNotNull(wireHeader);
      assertTrue(wireHeader.chars().allMatch(ch -> ch <= 0x7F), wireHeader);
      JsonNode parsed = new ObjectMapper().readTree(wireHeader);
      assertEquals("工程", parsed.at("/children/0/value").asText());
      assertEquals("PII.Café", parsed.at("/children/1/child/value").asText());
    } finally {
      server.stop(0);
    }
  }
}
