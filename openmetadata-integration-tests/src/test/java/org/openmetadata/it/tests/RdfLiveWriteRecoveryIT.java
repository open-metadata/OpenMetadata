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
package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.ConnectException;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.ModelFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.it.bootstrap.FusekiTestImage;
import org.openmetadata.it.util.MutableClock;
import org.openmetadata.schema.api.configuration.rdf.RdfConfiguration;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.rdf.RdfLiveWriteStore;
import org.openmetadata.service.rdf.RdfStoreUnavailableException;
import org.openmetadata.service.rdf.rebuild.RdfMutation;
import org.openmetadata.service.rdf.rebuild.ReleaseGraphs;
import org.openmetadata.service.rdf.storage.JenaFusekiStorage;
import org.openmetadata.service.rdf.storage.RdfStorageInterface;
import org.openmetadata.service.rdf.storage.RdfStorageUnsupportedException;
import org.testcontainers.containers.GenericContainer;

/** Durable delivery through real MySQL/PostgreSQL transactions and HTTP/TDB2 writes. */
@Tag("rdf")
@EnabledIfSystemProperty(named = "enableRdf", matches = "true")
@Execution(ExecutionMode.SAME_THREAD)
public class RdfLiveWriteRecoveryIT {
  private static final ReleaseGraphs NO_RELEASES =
      release -> {
        throw new IllegalStateException("No ontology release is journaled here");
      };
  private static final String BASE = "https://open-metadata.org/";
  private static final String GRAPH = BASE + "graph/knowledge";
  private static final String NAME = BASE + "ontology/name";
  private static final Map<RdfTestDatabase.Backend, RdfTestDatabase> DATABASES =
      new EnumMap<>(RdfTestDatabase.Backend.class);
  private static GenericContainer<?> fuseki;
  private static String endpoint;

  @ParameterizedTest
  @MethodSource("org.openmetadata.it.tests.RdfTestDatabase#backends")
  void callerTransactionCommitsOrRollsBackItsOutboxAndWatermark(
      final RdfTestDatabase.Backend backend) {
    try (Fixture fixture = new Fixture(backend)) {
      final long previous = fixture.primary.enqueuedWatermark();
      assertThrows(
          IllegalStateException.class,
          () ->
              fixture
                  .database
                  .jdbi()
                  .useTransaction(
                      handle -> {
                        fixture.primary.enqueue(handle, insert(0));
                        assertEquals(
                            0, CompletableFuture.supplyAsync(fixture.other::pendingWrites).join());
                        throw new IllegalStateException("metadata mutation failed");
                      }));
      assertEquals(0, fixture.other.pendingWrites());
      assertEquals(previous, fixture.other.enqueuedWatermark());
      fixture
          .database
          .jdbi()
          .useHandle(
              handle ->
                  assertThrows(
                      IllegalStateException.class,
                      () -> fixture.primary.enqueue(handle, insert(0))));
      fixture.database.jdbi().useTransaction(handle -> fixture.primary.enqueue(handle, insert(0)));
      assertEquals(1, fixture.other.pendingWrites());
      assertTrue(fixture.other.processNext(fixture::apply));
      assertEquals(0, fixture.primary.pendingWrites());
      assertEquals(1, fixture.storage.getTripleCount(GRAPH));
    }
  }

  @BeforeAll
  static void startServices() {
    endpoint = System.getProperty("rdfRebuildFusekiEndpoint");
    if (endpoint == null) {
      fuseki = FusekiTestImage.forOpenMetadata("-Xms512m -Xmx1g");
      fuseki.start();
      endpoint = FusekiTestImage.serverUrl(fuseki);
    }
    for (RdfTestDatabase.Backend backend : RdfTestDatabase.backends().toList()) {
      DATABASES.put(backend, new RdfTestDatabase(backend));
    }
  }

  @AfterAll
  static void stopServices() {
    DATABASES.values().forEach(RdfTestDatabase::close);
    DATABASES.clear();
    if (fuseki != null) {
      fuseki.close();
    }
  }

  @ParameterizedTest
  @MethodSource("org.openmetadata.it.tests.RdfTestDatabase#backends")
  void backlogBeyondTheOldMemoryLimitSurvivesRestart(final RdfTestDatabase.Backend backend) {
    try (Fixture fixture = new Fixture(backend)) {
      final int writes = 1005;
      for (int index = 0; index < writes; index++) {
        fixture.primary.enqueue(insert(index));
      }
      assertEquals(writes, fixture.other.pendingWrites());
      fixture.clock.advance(30_000);
      assertTrue(fixture.other.isDegraded());

      final RdfLiveWriteStore restarted = fixture.newStore();
      int delivered = 0;
      while (restarted.processNext(fixture::apply)) {
        delivered++;
      }

      assertEquals(writes, delivered);
      assertEquals(0, fixture.primary.pendingWrites());
      assertFalse(fixture.primary.isDegraded());
      final String count =
          fixture.storage.executeSparqlQuery(
              "SELECT (COUNT(*) AS ?count) WHERE { GRAPH <" + GRAPH + "> { ?s ?p ?o } }", "json");
      assertEquals(
          writes,
          JsonUtils.readTree(count)
              .path("results")
              .path("bindings")
              .get(0)
              .path("count")
              .path("value")
              .asInt());
    }
  }

  @ParameterizedTest
  @MethodSource("org.openmetadata.it.tests.RdfTestDatabase#backends")
  void failureIsSharedAndRecoversIncrementallyInOrder(final RdfTestDatabase.Backend backend) {
    try (Fixture fixture = new Fixture(backend)) {
      final UUID entityId = UUID.randomUUID();
      fixture.primary.enqueue(entity(entityId, "old"));
      fixture.other.enqueue(entity(entityId, "latest"));
      assertFalse(
          fixture.primary.processNext(
              payload -> {
                throw new IllegalStateException("Fuseki temporarily unavailable");
              }));
      assertTrue(fixture.other.isDegraded());
      assertEquals(2, fixture.other.pendingWrites());
      assertFalse(fixture.other.processNext(fixture::apply));
      assertTrue(fixture.lastError().contains("Fuseki temporarily unavailable"));

      final RdfLiveWriteStore restarted = fixture.newStore();
      fixture.clock.advance(1000);
      assertTrue(restarted.processNext(fixture::apply));
      assertTrue(restarted.processNext(fixture::apply));
      assertFalse(restarted.processNext(fixture::apply));

      fixture.assertName(entityId, "latest");
      assertFalse(fixture.primary.isDegraded());
      assertFalse(fixture.other.isDegraded());
    }
  }

  @ParameterizedTest
  @MethodSource("org.openmetadata.it.tests.RdfTestDatabase#backends")
  void onlyOneServerDrainsButProducersDoNotWaitForFuseki(final RdfTestDatabase.Backend backend)
      throws Exception {
    try (Fixture fixture = new Fixture(backend);
        var executor = Executors.newFixedThreadPool(2)) {
      final CountDownLatch started = new CountDownLatch(1);
      final CountDownLatch release = new CountDownLatch(1);
      fixture.primary.enqueue(insert(1));
      final var running =
          executor.submit(
              () ->
                  fixture.primary.processNext(
                      payload -> {
                        started.countDown();
                        await(release);
                        fixture.apply(payload);
                      }));
      try {
        assertTrue(started.await(5, TimeUnit.SECONDS));
        assertFalse(
            executor
                .submit(() -> fixture.other.processNext(fixture::apply))
                .get(2, TimeUnit.SECONDS));
        executor.submit(() -> fixture.other.enqueue(insert(2))).get(2, TimeUnit.SECONDS);
      } finally {
        release.countDown();
      }
      assertTrue(running.get(5, TimeUnit.SECONDS));
      assertTrue(fixture.other.processNext(fixture::apply));
      assertEquals(0, fixture.primary.pendingWrites());
    }
  }

  @ParameterizedTest
  @MethodSource("org.openmetadata.it.tests.RdfTestDatabase#backends")
  void crashAfterFusekiCommitReplaysWithoutResurrectingDeletedEntity(
      final RdfTestDatabase.Backend backend) {
    try (Fixture fixture = new Fixture(backend)) {
      final UUID id = UUID.randomUUID();
      fixture.primary.enqueue(entity(id, "before-delete"));
      fixture.primary.enqueue(JsonUtils.pojoToJson(new RdfMutation.EntityDelete("table", id)));
      assertThrows(
          SimulatedProcessCrash.class,
          () ->
              fixture.primary.processNext(
                  payload -> {
                    fixture.apply(payload);
                    throw new SimulatedProcessCrash();
                  }));
      assertEquals(2, fixture.other.pendingWrites());

      final RdfLiveWriteStore restarted = fixture.newStore();
      assertTrue(restarted.processNext(fixture::apply));
      assertTrue(restarted.processNext(fixture::apply));
      assertEquals(0, fixture.other.pendingWrites());
      fixture.assertEntityDeleted(id);
    }
  }

  @ParameterizedTest
  @MethodSource("org.openmetadata.it.tests.RdfTestDatabase#backends")
  void rebuildCannotEraseConcurrentFailuresOrPendingRetries(final RdfTestDatabase.Backend backend) {
    try (Fixture fixture = new Fixture(backend)) {
      fixture.primary.markDegraded("first failure");
      final long startedAtVersion = fixture.primary.failureVersion();
      fixture.other.markDegraded("failure after rebuild started");
      fixture.primary.markRebuilt(startedAtVersion);
      assertTrue(fixture.newStore().isDegraded());
      fixture.primary.markRebuilt(fixture.primary.failureVersion());
      assertFalse(fixture.other.isDegraded());

      fixture.primary.enqueue(insert(1));
      fixture.primary.processNext(
          payload -> {
            throw new IllegalStateException("offline");
          });
      fixture.primary.markRebuilt(fixture.primary.failureVersion());
      assertTrue(fixture.other.isDegraded());
      fixture.clock.advance(1000);
      assertTrue(fixture.other.processNext(fixture::apply));
      assertFalse(fixture.primary.isDegraded());
    }
  }

  @ParameterizedTest
  @MethodSource("org.openmetadata.it.tests.RdfTestDatabase#backends")
  void retryingOneWriteDoesNotClearAnUnrecoverableFailure(final RdfTestDatabase.Backend backend) {
    try (Fixture fixture = new Fixture(backend)) {
      fixture.primary.markDegraded("failure outside the queue");
      fixture.primary.enqueue(insert(1));
      assertTrue(fixture.other.processNext(fixture::apply));
      assertTrue(fixture.newStore().isDegraded());
    }
  }

  @ParameterizedTest
  @MethodSource("org.openmetadata.it.tests.RdfTestDatabase#backends")
  void anRdfOffMarkWrittenAfterARebuildStartedKeepsTheProjectionDegradedUntilALaterRebuild(
      final RdfTestDatabase.Backend backend) {
    try (Fixture fixture = new Fixture(backend)) {
      assertFalse(fixture.primary.isDegraded());

      fixture.primary.recordRdfDisabled();
      assertTrue(fixture.other.isDegraded());

      final long rebuildStarted = fixture.primary.failureVersion();
      fixture.other.recordRdfDisabled();
      fixture.primary.markRebuilt(rebuildStarted);
      assertTrue(fixture.primary.isDegraded());

      fixture.primary.markRebuilt(fixture.primary.failureVersion());
      assertFalse(fixture.other.isDegraded());
    }
  }

  @ParameterizedTest
  @MethodSource("org.openmetadata.it.tests.RdfTestDatabase#backends")
  void migrationReapplicationPreservesFailuresAndPendingWrites(
      final RdfTestDatabase.Backend backend) {
    try (Fixture fixture = new Fixture(backend)) {
      fixture.primary.markDegraded("persisted failure");
      fixture.primary.enqueue(insert(1));
      fixture.database.applyReleaseMigration();
      assertTrue(fixture.newStore().isDegraded());
      assertEquals(1, fixture.other.pendingWrites());
      assertTrue(fixture.other.processNext(fixture::apply));
    }
  }

  @ParameterizedTest
  @MethodSource("org.openmetadata.it.tests.RdfTestDatabase#backends")
  void malformedCommandIsRetainedWithAnInspectableFailure(final RdfTestDatabase.Backend backend) {
    try (Fixture fixture = new Fixture(backend)) {
      fixture.primary.enqueue("malformed");
      fixture.primary.enqueue(insert(1));
      assertFalse(fixture.primary.processNext(fixture::apply));
      assertEquals(2, fixture.other.pendingWrites());
      assertTrue(fixture.lastError().contains("JsonParsingException"));
      assertTrue(fixture.other.isDegraded());
    }
  }

  @ParameterizedTest
  @MethodSource("org.openmetadata.it.tests.RdfTestDatabase#backends")
  void aStoreThatCannotServeTheWriteDeadLettersItAtOnceAndDeliversTheNext(
      final RdfTestDatabase.Backend backend) {
    try (Fixture fixture = new Fixture(backend)) {
      fixture.primary.enqueue("refused");
      fixture.primary.enqueue(insert(1));
      assertTrue(
          fixture.primary.processNext(
              payload -> {
                if ("refused".equals(payload)) {
                  throw new RdfStorageUnsupportedException("no Graph Store extension");
                }
                fixture.apply(payload);
              }),
          "A write the store can never accept must not hold the queue");
      assertEquals(1, fixture.deadLetters());
      assertTrue(fixture.other.isDegraded());
      assertTrue(fixture.primary.processNext(fixture::apply));
      assertEquals(0, fixture.primary.pendingWrites());
      assertTrue(
          fixture
              .storage
              .executeSparqlQuery(
                  "ASK { GRAPH <" + GRAPH + "> { <urn:queued:1> <" + NAME + "> \"value\" } }",
                  "json")
              .contains("true"));
    }
  }

  @ParameterizedTest
  @MethodSource("org.openmetadata.it.tests.RdfTestDatabase#backends")
  void exhaustedCommandDoesNotBlockLaterWritesAndRequiresReconciliation(
      final RdfTestDatabase.Backend backend) {
    try (Fixture fixture = new Fixture(backend)) {
      final long rebuildStarted = fixture.primary.failureVersion();
      fixture.primary.enqueue("malformed");
      fixture.primary.enqueue(insert(1));
      for (int attempt = 1; attempt < 10; attempt++) {
        assertFalse(fixture.primary.processNext(fixture::apply));
        fixture.clock.advance(60_000);
      }
      assertTrue(fixture.primary.processNext(fixture::apply), "An exhausted head must advance");
      assertEquals(1, fixture.other.pendingWrites());
      assertEquals(1, fixture.deadLetters());
      fixture.assertMalformedDeadLetter();
      fixture.database.applyReleaseMigration();
      assertEquals(1, fixture.deadLetters());
      assertTrue(fixture.newStore().isDegraded());
      assertTrue(fixture.other.processNext(fixture::apply));
      assertEquals(0, fixture.primary.pendingWrites());
      assertTrue(
          fixture
              .storage
              .executeSparqlQuery(
                  "ASK { GRAPH <" + GRAPH + "> { <urn:queued:1> <" + NAME + "> \"value\" } }",
                  "json")
              .contains("true"));
      fixture.primary.markRebuilt(rebuildStarted);
      assertTrue(fixture.other.isDegraded());
      assertEquals(1, fixture.deadLetters());
      fixture.primary.markRebuilt(fixture.primary.failureVersion());
      assertFalse(fixture.newStore().isDegraded());
      assertEquals(0, fixture.deadLetters());
    }
  }

  @ParameterizedTest
  @MethodSource("org.openmetadata.it.tests.RdfTestDatabase#backends")
  void aRefreshQueuedAgainLaterIsRetiredWithoutBeingApplied(final RdfTestDatabase.Backend backend) {
    try (Fixture fixture = new Fixture(backend)) {
      final String refresh = insert(1);
      fixture.primary.enqueue(refresh);
      fixture.primary.enqueue(insert(2));
      fixture.primary.enqueue(refresh);
      final long last = fixture.primary.enqueuedWatermark();
      final List<String> applied = new ArrayList<>();

      while (fixture.other.processNext(applied::add, refresh::equals)) {
        // drain
      }

      assertEquals(List.of(insert(2), refresh), applied);
      assertEquals(0, fixture.primary.pendingWrites());
      assertEquals(last, fixture.newStore().acknowledgedWatermark());
      fixture.primary.enqueue(refresh);
      assertTrue(fixture.other.processNext(applied::add, refresh::equals));
      assertEquals(List.of(insert(2), refresh, refresh), applied, "a lone refresh is applied");
    }
  }

  @ParameterizedTest
  @MethodSource("org.openmetadata.it.tests.RdfTestDatabase#backends")
  void anOldRefreshIsAppliedEvenWhenAnotherCopyIsPending(final RdfTestDatabase.Backend backend) {
    try (Fixture fixture = new Fixture(backend)) {
      final String refresh = insert(1);
      fixture.primary.enqueue(refresh);
      fixture.clock.advance(61_000);
      fixture.primary.enqueue(refresh);
      final List<String> applied = new ArrayList<>();

      assertTrue(fixture.other.processNext(applied::add, refresh::equals));

      assertEquals(List.of(refresh), applied);
      assertEquals(1, fixture.primary.pendingWrites());
    }
  }

  @ParameterizedTest
  @MethodSource("org.openmetadata.it.tests.RdfTestDatabase#backends")
  void aCopyOutsideTheNextHundredRowsDoesNotRetireTheHead(final RdfTestDatabase.Backend backend) {
    try (Fixture fixture = new Fixture(backend)) {
      final String refresh = insert(1);
      final List<String> queued = new ArrayList<>();
      queued.add(refresh);
      for (int index = 2; index <= 101; index++) {
        queued.add(insert(index));
      }
      queued.add(refresh);
      fixture.primary.enqueueAll(queued);
      final List<String> applied = new ArrayList<>();

      assertTrue(fixture.other.processNext(applied::add, refresh::equals));

      assertEquals(List.of(refresh), applied);
      assertEquals(101, fixture.primary.pendingWrites());
    }
  }

  @ParameterizedTest
  @MethodSource("org.openmetadata.it.tests.RdfTestDatabase#backends")
  void theWatermarkPassesAWriteOnlyOnceItIsApplied(final RdfTestDatabase.Backend backend) {
    try (Fixture fixture = new Fixture(backend)) {
      fixture.primary.enqueue(insert(1));
      final long first = fixture.primary.enqueuedWatermark();
      fixture.other.enqueue(insert(2));
      final long second = fixture.other.enqueuedWatermark();
      assertTrue(first < second);

      assertFalse(
          fixture.primary.processNext(
              payload -> {
                throw new IllegalStateException("Fuseki temporarily unavailable");
              }));
      assertTrue(fixture.other.acknowledgedWatermark() < first);

      fixture.clock.advance(1000);
      assertTrue(fixture.other.processNext(fixture::apply));
      final long afterFirst = fixture.primary.acknowledgedWatermark();
      assertTrue(first <= afterFirst && afterFirst < second);

      assertTrue(fixture.primary.processNext(fixture::apply));
      assertEquals(second, fixture.newStore().acknowledgedWatermark());
    }
  }

  @ParameterizedTest
  @MethodSource("org.openmetadata.it.tests.RdfTestDatabase#backends")
  void aWriteOutsideTheQueueTakesTheNextIdWithoutAnythingToDeliver(
      final RdfTestDatabase.Backend backend) {
    try (Fixture fixture = new Fixture(backend)) {
      fixture.primary.enqueue(insert(1));
      final long queued = fixture.primary.enqueuedWatermark();

      final long untracked = fixture.other.recordUntrackedWrite();

      assertTrue(untracked > queued);
      assertEquals(untracked, fixture.primary.enqueuedWatermark());
      assertEquals(1, fixture.primary.pendingWrites());
      assertTrue(fixture.primary.acknowledgedWatermark() < queued);
      assertTrue(fixture.primary.processNext(fixture::apply));
      assertFalse(fixture.primary.processNext(fixture::apply));
      assertEquals(untracked, fixture.other.acknowledgedWatermark());
    }
  }

  @ParameterizedTest
  @MethodSource("org.openmetadata.it.tests.RdfTestDatabase#backends")
  void aDeadLetteredWriteMovesTheWatermarkOnAndLeavesTheGraphDegraded(
      final RdfTestDatabase.Backend backend) {
    try (Fixture fixture = new Fixture(backend)) {
      fixture.primary.enqueue("malformed");
      final long malformed = fixture.primary.enqueuedWatermark();
      fixture.primary.enqueue(insert(1));
      for (int attempt = 1; attempt < 10; attempt++) {
        assertFalse(fixture.primary.processNext(fixture::apply));
        fixture.clock.advance(60_000);
      }

      assertTrue(fixture.primary.processNext(fixture::apply));

      assertTrue(fixture.other.acknowledgedWatermark() >= malformed);
      assertTrue(fixture.other.isDegraded());
    }
  }

  @ParameterizedTest
  @MethodSource("org.openmetadata.it.tests.RdfTestDatabase#backends")
  void aDeliveredWriteFromAnOlderServerStaysInTheEnqueuedWatermark(
      final RdfTestDatabase.Backend backend) {
    try (Fixture fixture = new Fixture(backend)) {
      final long legacy = fixture.enqueueWithoutRecordingTheWatermark(insert(1));
      assertEquals(legacy, fixture.other.enqueuedWatermark());

      assertTrue(fixture.primary.processNext(fixture::apply));

      assertEquals(0, fixture.other.pendingWrites());
      assertEquals(legacy, fixture.other.enqueuedWatermark());
    }
  }

  @ParameterizedTest
  @MethodSource("org.openmetadata.it.tests.RdfTestDatabase#backends")
  void aDeadLetteredWriteFromAnOlderServerStaysInTheEnqueuedWatermark(
      final RdfTestDatabase.Backend backend) {
    try (Fixture fixture = new Fixture(backend)) {
      final long legacy = fixture.enqueueWithoutRecordingTheWatermark("malformed");
      for (int attempt = 1; attempt < 10; attempt++) {
        assertFalse(fixture.primary.processNext(fixture::apply));
        fixture.clock.advance(60_000);
      }

      assertTrue(fixture.primary.processNext(fixture::apply));

      assertEquals(1, fixture.deadLetters());
      assertEquals(legacy, fixture.other.enqueuedWatermark());
    }
  }

  @ParameterizedTest
  @MethodSource("org.openmetadata.it.tests.RdfTestDatabase#backends")
  void anExhaustedWriteCannotBeReplayedAfterALaterDelete(final RdfTestDatabase.Backend backend) {
    try (Fixture fixture = new Fixture(backend)) {
      final UUID id = UUID.randomUUID();
      fixture.primary.enqueue(entity(id, "before-delete"));
      fixture.primary.enqueue(JsonUtils.pojoToJson(new RdfMutation.EntityDelete("table", id)));
      for (int attempt = 1; attempt <= 10; attempt++) {
        final boolean advanced =
            fixture.primary.processNext(
                payload -> {
                  fixture.apply(payload);
                  throw new IllegalStateException("Cannot acknowledge this entity write");
                });
        assertEquals(attempt == 10, advanced);
        fixture.clock.advance(60_000);
      }
      assertTrue(fixture.other.processNext(fixture::apply));
      fixture.primary.markRebuilt(fixture.primary.failureVersion());
      assertFalse(fixture.newStore().processNext(fixture::apply));
      fixture.assertEntityDeleted(id);
    }
  }

  @ParameterizedTest
  @MethodSource("org.openmetadata.it.tests.RdfTestDatabase#backends")
  void failureToPersistDeadLetterRollsBackTheQueueAndHealth(final RdfTestDatabase.Backend backend) {
    try (Fixture fixture = new Fixture(backend)) {
      fixture.primary.enqueue("malformed");
      for (int attempt = 1; attempt < 10; attempt++) {
        assertFalse(fixture.primary.processNext(fixture::apply));
        fixture.clock.advance(60_000);
      }
      final long failureVersion = fixture.primary.failureVersion();
      fixture
          .database
          .jdbi()
          .useHandle(handle -> handle.execute("DROP TABLE rdf_live_write_dead_letter"));
      try {
        assertThrows(RuntimeException.class, () -> fixture.primary.processNext(fixture::apply));
        assertEquals(1, fixture.other.pendingWrites());
        assertEquals(failureVersion, fixture.other.failureVersion());
      } finally {
        fixture.database.applyReleaseMigration();
      }
      assertTrue(fixture.other.processNext(fixture::apply));
      assertEquals(0, fixture.primary.pendingWrites());
      assertEquals(1, fixture.deadLetters());
    }
  }

  @ParameterizedTest
  @MethodSource("org.openmetadata.it.tests.RdfTestDatabase#backends")
  void aWriteWaitsForAnUnreachableStoreWithoutSpendingAttempts(
      final RdfTestDatabase.Backend backend) {
    try (Fixture fixture = new Fixture(backend)) {
      fixture.primary.enqueue(insert(1));
      for (int probe = 0; probe < 20; probe++) {
        assertFalse(
            fixture.primary.processNext(
                payload -> {
                  throw new RdfStoreUnavailableException(new ConnectException("down"));
                }));
        fixture.clock.advance(10_000);
      }

      assertEquals(0, fixture.deadLetters(), "an outage must not dead-letter queued writes");
      assertEquals(0, fixture.headAttempts());
      assertTrue(
          fixture.primary.isDegraded(), "a write waiting on the store degrades the projection");
      assertTrue(fixture.primary.processNext(fixture::apply));
      assertEquals(0, fixture.primary.pendingWrites());
    }
  }

  @ParameterizedTest
  @MethodSource("org.openmetadata.it.tests.RdfTestDatabase#backends")
  void deadLettersAreReplayedInTheBackgroundAndHealthRecovers(
      final RdfTestDatabase.Backend backend) {
    try (Fixture fixture = new Fixture(backend)) {
      fixture.deadLetter(insert(1));
      assertTrue(fixture.newStore().isDegraded());

      assertEquals(1, fixture.other.replayDeadLetters(10, fixture::apply));

      assertEquals(0, fixture.deadLetters());
      assertFalse(fixture.newStore().isDegraded());
      assertTrue(
          fixture
              .storage
              .executeSparqlQuery(
                  "ASK { GRAPH <" + GRAPH + "> { <urn:queued:1> <" + NAME + "> \"value\" } }",
                  "json")
              .contains("true"));
    }
  }

  @ParameterizedTest
  @MethodSource("org.openmetadata.it.tests.RdfTestDatabase#backends")
  void aReplayMakesReasoningReadBeforeItStale(final RdfTestDatabase.Backend backend) {
    try (Fixture fixture = new Fixture(backend)) {
      fixture.deadLetter(insert(1));
      final long reasonedAt = fixture.primary.enqueuedWatermark();

      assertEquals(1, fixture.other.replayDeadLetters(10, fixture::apply));

      assertTrue(fixture.newStore().enqueuedWatermark() > reasonedAt);
    }
  }

  @ParameterizedTest
  @MethodSource("org.openmetadata.it.tests.RdfTestDatabase#backends")
  void aReplayWhoseWatermarkCannotBeRecordedStaysPending(final RdfTestDatabase.Backend backend) {
    try (Fixture fixture = new Fixture(backend)) {
      fixture.deadLetter(insert(1));
      try {
        assertThrows(
            RuntimeException.class,
            () ->
                fixture.other.replayDeadLetters(
                    10,
                    payload -> {
                      fixture.apply(payload);
                      fixture.renameTable("rdf_live_write_queue", "rdf_live_write_queue_away");
                    }));
      } finally {
        // PostgreSQL rolled the rename back with the replay's transaction; MySQL committed it.
        if (fixture.hasTable("rdf_live_write_queue_away")) {
          fixture.renameTable("rdf_live_write_queue_away", "rdf_live_write_queue");
        }
      }

      assertTrue(
          fixture.newStore().hasDeadLettersToReplay(),
          "a replay that leaves older reasoning passing for current must not count as done");
      assertTrue(fixture.newStore().isDegraded());
    }
  }

  @ParameterizedTest
  @MethodSource("org.openmetadata.it.tests.RdfTestDatabase#backends")
  void aFailureThatLeftNoDeadLetterStillNeedsARebuild(final RdfTestDatabase.Backend backend) {
    try (Fixture fixture = new Fixture(backend)) {
      fixture.deadLetter(insert(1));
      fixture.primary.markDegraded("failed outside the live queue");

      assertEquals(1, fixture.other.replayDeadLetters(10, fixture::apply));

      assertTrue(fixture.newStore().isDegraded(), "only a rebuild covers the unqueued failure");
      fixture.primary.markRebuilt(fixture.primary.failureVersion());
      assertFalse(fixture.newStore().isDegraded());
      assertEquals(0, fixture.deadLetters());
    }
  }

  @ParameterizedTest
  @MethodSource("org.openmetadata.it.tests.RdfTestDatabase#backends")
  void onlyChangesNoReplayRestoresAskForARebuild(final RdfTestDatabase.Backend backend) {
    final Duration window = Duration.ofDays(1);
    try (Fixture fixture = new Fixture(backend)) {
      assertFalse(fixture.primary.needsRebuild(window));

      fixture.deadLetter(insert(1));
      assertFalse(fixture.primary.needsRebuild(window), "a replay may still restore the write");
      fixture.clock.advance(window.toMillis());
      assertTrue(fixture.primary.needsRebuild(window), "replays had a day and did not restore it");

      fixture.primary.markRebuilt(fixture.primary.failureVersion());
      assertFalse(fixture.primary.needsRebuild(window));

      fixture.primary.recordRdfDisabled();
      assertTrue(fixture.primary.needsRebuild(window), "nothing records what RDF off missed");
    }
  }

  @ParameterizedTest
  @MethodSource("org.openmetadata.it.tests.RdfTestDatabase#backends")
  void aDeadLetterThatStillFailsIsKeptForTheNextReplay(final RdfTestDatabase.Backend backend) {
    try (Fixture fixture = new Fixture(backend)) {
      fixture.deadLetter("malformed");

      assertEquals(0, fixture.other.replayDeadLetters(10, fixture::apply));

      assertEquals(1, fixture.deadLetters());
      assertTrue(fixture.other.hasDeadLettersToReplay());
      assertTrue(fixture.newStore().isDegraded());
    }
  }

  private static void await(final CountDownLatch latch) {
    try {
      assertTrue(latch.await(5, TimeUnit.SECONDS));
    } catch (InterruptedException exception) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(exception);
    }
  }

  private static String insert(final int index) {
    return JsonUtils.pojoToJson(
        new RdfMutation.Sparql(
            "INSERT DATA { GRAPH <"
                + GRAPH
                + "> { <urn:queued:"
                + index
                + "> <"
                + NAME
                + "> \"value\" } }"));
  }

  private static String entity(final UUID id, final String name) {
    final Model model = ModelFactory.createDefaultModel();
    try {
      model
          .createResource(BASE + "entity/table/" + id)
          .addProperty(model.createProperty(NAME), name);
      return JsonUtils.pojoToJson(RdfMutation.EntityWrite.capture("table", id, model));
    } finally {
      model.close();
    }
  }

  private static final class Fixture implements AutoCloseable {
    final RdfTestDatabase database;
    final MutableClock clock = new MutableClock();
    final RdfLiveWriteStore primary;
    final RdfLiveWriteStore other;
    final RdfStorageInterface storage;

    Fixture(final RdfTestDatabase.Backend backend) {
      database = DATABASES.get(backend);
      database
          .jdbi()
          .useHandle(
              handle -> {
                handle.execute("DELETE FROM rdf_live_write_queue");
                handle.execute("DELETE FROM rdf_live_write_dead_letter");
                handle.execute(
                    "UPDATE rdf_projection_health SET failureVersion = 0, repairedVersion = 0, lastError = NULL");
              });
      primary = newStore();
      other = newStore();
      storage =
          new JenaFusekiStorage(
              new RdfConfiguration()
                  .withEnabled(true)
                  .withStorageType(RdfConfiguration.StorageType.FUSEKI)
                  .withBaseUri(URI.create(BASE))
                  .withRemoteEndpoint(URI.create(endpoint + "/openmetadata"))
                  .withUsername("admin")
                  .withPassword(FusekiTestImage.ADMIN_PASSWORD)
                  .withWriteMaxRetries(0));
      storage.clearGraph(GRAPH);
    }

    void renameTable(final String from, final String to) {
      database
          .jdbi()
          .useHandle(handle -> handle.execute("ALTER TABLE " + from + " RENAME TO " + to));
    }

    boolean hasTable(final String name) {
      return database
          .jdbi()
          .withHandle(
              handle ->
                  handle
                          .createQuery(
                              "SELECT COUNT(*) FROM information_schema.tables WHERE table_name = :name")
                          .bind("name", name)
                          .mapTo(Integer.class)
                          .one()
                      > 0);
    }

    RdfLiveWriteStore newStore() {
      return new RdfLiveWriteStore(database.jdbi(), clock);
    }

    /** Enqueues as a server that predates rdf_projection_health.enqueuedWatermark does. */
    long enqueueWithoutRecordingTheWatermark(final String payload) {
      return database
          .jdbi()
          .withHandle(
              handle ->
                  handle
                      .createUpdate(
                          "INSERT INTO rdf_live_write_queue (payload, createdAt) "
                              + "VALUES (:payload, :createdAt)")
                      .bind("payload", payload)
                      .bind("createdAt", clock.millis())
                      .executeAndReturnGeneratedKeys("id")
                      .mapTo(Long.class)
                      .one());
    }

    void apply(final String payload) {
      JsonUtils.readValue(payload, RdfMutation.class).apply(storage, NO_RELEASES);
    }

    String lastError() {
      return database
          .jdbi()
          .withHandle(
              handle ->
                  handle
                      .createQuery("SELECT lastError FROM rdf_live_write_queue ORDER BY id LIMIT 1")
                      .mapTo(String.class)
                      .one());
    }

    /** Exhausts the delivery attempts of {@code payload} so it lands in the dead-letter table. */
    void deadLetter(final String payload) {
      primary.enqueue(payload);
      for (int attempt = 1; attempt <= 10; attempt++) {
        primary.processNext(
            ignored -> {
              throw new IllegalStateException("Fuseki rejected this write");
            });
        clock.advance(60_000);
      }
      assertEquals(1, deadLetters());
      assertEquals(0, primary.pendingWrites());
    }

    int headAttempts() {
      return database
          .jdbi()
          .withHandle(
              handle ->
                  handle
                      .createQuery("SELECT attempts FROM rdf_live_write_queue ORDER BY id LIMIT 1")
                      .mapTo(Integer.class)
                      .one());
    }

    long deadLetters() {
      return database
          .jdbi()
          .withHandle(
              handle ->
                  handle
                      .createQuery("SELECT COUNT(*) FROM rdf_live_write_dead_letter")
                      .mapTo(Long.class)
                      .one());
    }

    void assertMalformedDeadLetter() {
      final DeadLetter letter =
          database
              .jdbi()
              .withHandle(
                  handle ->
                      handle
                          .createQuery(
                              "SELECT payload, attempts, lastError, failureVersion FROM rdf_live_write_dead_letter")
                          .map(
                              (result, context) ->
                                  new DeadLetter(
                                      result.getString("payload"), result.getInt("attempts"),
                                      result.getString("lastError"),
                                          result.getLong("failureVersion")))
                          .one());
      assertEquals("malformed", letter.payload());
      assertEquals(10, letter.attempts());
      assertTrue(letter.lastError().contains("JsonParsingException"));
      assertEquals(primary.failureVersion(), letter.failureVersion());
    }

    void assertName(final UUID id, final String expected) {
      final Model model = storage.getEntity("table", id);
      try {
        assertEquals(
            expected,
            model.listObjectsOfProperty(model.createProperty(NAME)).next().asLiteral().getString());
      } finally {
        model.close();
      }
    }

    void assertEntityDeleted(final UUID id) {
      final Model remaining = storage.getEntity("table", id);
      try {
        assertTrue(remaining == null || remaining.isEmpty());
      } finally {
        if (remaining != null) {
          remaining.close();
        }
      }
    }

    @Override
    public void close() {
      storage.close();
    }
  }

  private static final class SimulatedProcessCrash extends Error {}

  private record DeadLetter(String payload, int attempts, String lastError, long failureVersion) {}
}
