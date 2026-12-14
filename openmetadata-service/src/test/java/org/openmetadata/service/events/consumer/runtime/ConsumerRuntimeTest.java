package org.openmetadata.service.events.consumer.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.service.events.consumer.api.ChangeEventConsumer;
import org.openmetadata.service.events.consumer.api.ConsumerDefinition;
import org.openmetadata.service.events.consumer.api.ConsumerDirectory.ConsumerView;
import org.openmetadata.service.events.consumer.api.ConsumerKey;
import org.openmetadata.service.events.consumer.api.ConsumerSource;
import org.openmetadata.service.events.consumer.api.ConsumerStates.LastTurn;
import org.openmetadata.service.events.consumer.api.Interest;
import org.openmetadata.service.events.consumer.api.Interest.Authors;
import org.openmetadata.service.events.consumer.api.Priority;
import org.openmetadata.service.events.consumer.api.TurnResult;
import org.openmetadata.service.events.consumer.runtime.fake.FakeDatabase;
import org.openmetadata.service.events.consumer.runtime.fake.InMemoryClaimStore;
import org.openmetadata.service.events.consumer.runtime.fake.InMemoryLogReader;
import org.openmetadata.service.events.consumer.runtime.fake.InMemoryPositionStore;
import org.openmetadata.service.events.consumer.runtime.metrics.MicrometerRuntimeEvents;
import org.openmetadata.service.events.consumer.runtime.port.ClaimRow;
import org.openmetadata.service.events.consumer.runtime.port.ClaimStore;
import org.openmetadata.service.events.consumer.runtime.port.OldScheduler;
import org.openmetadata.service.events.consumer.runtime.port.OldScheduler.CheckIn;
import org.openmetadata.service.events.consumer.runtime.port.TurnClaim;

/**
 * The runtime driven one scan round and one turn at a time, on in-memory stores and a clock the
 * test moves: no database, no threads, no sleeps. The fake database's first event is at offset 1
 * and its clock starts at 1,000,000 ms.
 */
class ConsumerRuntimeTest {
  private static final Duration LEASE = Duration.ofSeconds(30);
  private static final Interest TABLES = new Interest.Types(Set.of("table"), Authors.ANYONE);
  private static final Instant DATABASE_START = Instant.ofEpochMilli(1_000_000);

  private final FakeDatabase database = new FakeDatabase();
  private final InMemoryClaimStore claims = new InMemoryClaimStore(database, LEASE);
  private final FlakyClaims flaky = new FlakyClaims(claims);
  private final InMemoryPositionStore positions = new InMemoryPositionStore(database);
  private final InMemoryLogReader reader = new InMemoryLogReader(database);
  private final FakeClock clock = new FakeClock();
  private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
  private final RuntimeEvents events = new MicrometerRuntimeEvents(registry);
  private final List<ChangeEventConsumer> consumers = new ArrayList<>();
  private final List<ConsumerSource> moreSources = new ArrayList<>();
  private volatile String version = "1";
  private final List<CheckIn> oldCheckIns = new CopyOnWriteArrayList<>();
  private final ThreadLocal<String> threadCache = new ThreadLocal<>();
  private ConsumerRuntime runtime;
  private RunQueues queues;
  private RecordingConsumer tables;

  @BeforeEach
  void start() {
    database.append("table", "entityCreated", "alice", "{}");
    tables = new RecordingConsumer("tables", TABLES, Priority.STANDARD);
    consumers.add(tables);
    runtime = runtime(100_000);
    runtime.round();
  }

  @AfterEach
  void clearThreadCache() {
    threadCache.remove();
  }

  @Test
  void aConsumerWithEventsWaitingReadsThemInOrderAndCommits() {
    long first = append("table");
    long second = append("table");
    runtime.round();
    runAll();
    assertEquals(List.of(first, second), tables.handled);
    assertEquals(second, positionOf(tables));
  }

  // What the operator endpoint shows of a log consumer: its position, its lag by its own types as
  // the last scan saw it, and its claim row.
  @Test
  void theDirectoryShowsALogConsumersPositionLagAndClaim() {
    append("table");
    append("table");
    append("topic");
    runtime.round();
    claims.setPaused(tables.key(), true);

    assertEquals(
        Optional.of(
            new ConsumerView(
                tables.key(),
                Priority.STANDARD,
                false,
                OptionalLong.of(1),
                2,
                Duration.ZERO,
                false,
                true,
                Optional.empty(),
                true)),
        runtime.consumer(tables.key()));
  }

  @Test
  void theDirectoryShowsATimedConsumerWithNeitherPositionNorLag() {
    CountingTimedConsumer timed = new CountingTimedConsumer("timed", Duration.ofMinutes(15));
    consumers.add(timed);
    runtime = runtime(100_000);
    runtime.round();
    runAll();

    assertEquals(
        Optional.of(
            new ConsumerView(
                timed.key(),
                Priority.STANDARD,
                true,
                OptionalLong.empty(),
                0,
                Duration.ZERO,
                false,
                false,
                Optional.of(new LastTurn(DATABASE_START, "server-a")),
                true)),
        runtime.consumer(timed.key()));
  }

  // A server of the previous release may still be sending the same events: nothing runs beside it.
  @Test
  void noTurnRunsWhileAServerOfThePreviousReleaseChecksIn() {
    long first = append("table");
    oldCheckIns.add(new CheckIn("old", 1));
    runtime.round();
    runAll();
    assertEquals(List.of(), tables.handled, "read while the old server checks in");

    oldCheckIns.clear();
    runtime.round();
    runAll();
    assertEquals(List.of(first), tables.handled);
  }

  // Worker threads are shared and never pass the request filter that clears per-request caches, so
  // every turn starts and ends with them cleared.
  @Test
  void aTurnStartsWithClearedThreadCaches() {
    runtime = runtime(100_000, threadCache::remove);
    runtime.round();
    List<Optional<String>> seen = new ArrayList<>();
    tables.duringTurn = turn -> seen.add(Optional.ofNullable(threadCache.get()));
    append("table");
    runtime.round();
    threadCache.set("left by the thread's last request");

    runAll();

    assertEquals(List.of(Optional.empty()), seen, "the cache the turn found");
  }

  @Test
  void aTurnEndsWithClearedThreadCaches() {
    runtime = runtime(100_000, threadCache::remove);
    runtime.round();
    tables.duringTurn = turn -> threadCache.set("written during the turn");
    append("table");
    runtime.round();

    runAll();

    assertNull(threadCache.get(), "the cache the turn left");
  }

  @Test
  void aConsumerWithNothingOfItsTypesIsNotQueued() {
    append("topic");
    append("topic");
    runtime.round();
    assertEquals(List.of(), queuedKeys());
  }

  @Test
  void aConsumerFarBehindTheHeadTakesATurnToFollowIt() {
    runtime = runtime(3);
    runtime.round();
    append("topic");
    append("topic");
    long last = append("topic");
    runtime.round();
    runAll();
    assertEquals(List.of(), tables.handled, "it read events of another type");
    assertEquals(last, positionOf(tables), "its position follows the head");
  }

  @Test
  void aConsumerFoundWithWorkWhileItsTurnEndsIsQueuedAgain() {
    append("table");
    runtime.round();
    tables.duringTurn =
        turn -> {
          append("table");
          runtime.round();
        };
    runOne();
    tables.duringTurn = turn -> {};
    assertEquals(List.of(tables.key()), queuedKeys(), "queued again, not left idle");
  }

  // Skipped, not failed: it is taken at the next round, with no backoff to wait out.
  @Test
  void aConsumerLeasedByAnotherServerIsSkippedWithoutBackingOff() {
    TurnClaim elsewhere = claims.take(tables.key()).orElseThrow();
    long event = append("table");
    runtime.round();
    runAll();
    elsewhere.close();

    runtime.round();
    runAll();

    assertEquals(List.of(event), tables.handled, "handled at the round after the lease was free");
  }

  @Test
  void aFailingConsumerDoesNotRunAgainBeforeItsBackoffIsOver() {
    long bad = append("table");
    tables.failAt = bad;
    runtime.round();
    runAll();
    tables.failAt = -1;

    runtime.round();
    runAll();

    assertEquals(List.of(), tables.handled, "handled before its backoff was over");
  }

  @Test
  void aFailingConsumerRunsAgainOnceItsBackoffIsOver() {
    long bad = append("table");
    tables.failAt = bad;
    runtime.round();
    runAll();
    tables.failAt = -1;
    clock.advance(Duration.ofSeconds(2));

    runtime.round();
    runAll();

    assertEquals(List.of(bad), tables.handled);
  }

  // A database error while taking the lease is a failed turn: the consumer backs off and runs
  // again, instead of staying marked running and never being queued on this server again.
  @Test
  void aFailureToTakeTheLeaseBacksTheConsumerOffAndItRunsAgain() {
    long event = append("table");
    runtime.round();
    flaky.failNextTake = true;
    runAll();
    clock.advance(Duration.ofSeconds(2));
    runtime.round();
    runAll();
    assertEquals(List.of(event), tables.handled);
  }

  // A consumer whose claim row could not be written is not kept as a slot no turn can take: the
  // next refresh registers it again.
  @Test
  void aConsumerWhoseClaimCouldNotBeWrittenIsRegisteredByTheNextRefresh() {
    RecordingConsumer views = new RecordingConsumer("views", TABLES, Priority.STANDARD);
    consumers.add(views);
    flaky.failNextEnsure = true;
    runtime = runtime(100_000);
    runtime.round();
    roundsUntilTheCatalogRefreshes();
    long event = append("table");
    runtime.round();
    runAll();
    assertEquals(List.of(event), views.handled);
  }

  @Test
  void afterThreeInterruptedTurnsTheTurnCommitsAfterEveryEvent() {
    long bad = append("table");
    append("table");
    tables.failAt = bad;
    failTurns(3);
    tables.failAt = -1;
    tables.batchSizes.clear();
    runAgain();
    assertEquals(List.of(1, 1), tables.batchSizes);
  }

  @Test
  void afterSixInterruptedTurnsTheFirstEventIsSetAside() {
    long bad = append("table");
    long good = append("table");
    tables.failAt = bad;
    failTurns(6);
    runAgain();
    assertEquals(List.of(bad), tables.setAside);
    assertEquals(List.of(good), tables.handled);
    assertEquals(good, positionOf(tables));
  }

  @Test
  void aPositionOlderThanRetentionMovesToTheOldestEventKept() {
    long lost = append("table");
    long kept = append("table");
    database.advance(Duration.ofDays(8));
    database.deleteUpTo(lost);
    runtime.round();
    runAll();
    assertEquals(List.of(kept), tables.handled);
  }

  // The consumer was at offset 1 and retention deleted offsets 1 and 2: it lost offset 2.
  @Test
  void theEventsAConsumerLostToRetentionAreCounted() {
    long lost = append("table");
    append("table");
    database.advance(Duration.ofDays(8));
    database.deleteUpTo(lost);
    runtime.round();
    runAll();
    assertEquals(
        1.0,
        registry.counter("consumer.events.lost.to.retention", "consumer", "tables").count(),
        "events lost to retention");
  }

  @Test
  void aParkedConsumerIsNotQueuedBeforeItsTime() {
    parkForAMinute();
    append("table");
    runtime.round();
    assertEquals(List.of(), queuedKeys(), "queued while parked");
  }

  @Test
  void aParkedConsumerIsQueuedOnceItsTimeHasCome() {
    parkForAMinute();
    append("table");
    clock.advance(Duration.ofSeconds(61));
    runtime.round();
    assertEquals(List.of(tables.key()), queuedKeys());
  }

  @Test
  void aWakeQueuesAnIdleConsumerOnce() {
    runtime.wake(tables.key());
    runtime.wake(tables.key());
    assertEquals(List.of(tables.key()), queuedKeys());
  }

  @Test
  void aTimedConsumerDoesNotRunAgainWithinItsInterval() {
    CountingTimedConsumer timed = timedEveryFifteenMinutes();
    runtime.round();
    runAll();
    assertEquals(1, timed.runs.get(), "runs within its interval");
  }

  @Test
  void aTimedConsumerRunsAgainOnceItsIntervalHasPassed() {
    CountingTimedConsumer timed = timedEveryFifteenMinutes();
    database.advance(Duration.ofMinutes(16));
    runtime.round();
    runAll();
    assertEquals(2, timed.runs.get(), "runs after its interval passed");
  }

  // A timed consumer's first run has no previous run; its next is given when the first ended.
  @Test
  void aTimedConsumerIsGivenTheEndOfItsPreviousRun() {
    CountingTimedConsumer timed = timedEveryFifteenMinutes();
    database.advance(Duration.ofMinutes(16));
    runtime.round();
    runAll();
    assertEquals(List.of(Optional.empty(), Optional.of(DATABASE_START)), timed.previousRuns);
  }

  @Test
  void aRecentEventLostByTheDatabaseIsCountedAsAFailover() {
    long last = append("table");
    runtime.round();
    database.lose(last);
    runtime.round();
    assertEquals(1.0, registry.counter("consumer.failovers").count(), "failovers counted");
  }

  // A failover may have lost events the turn already read: the turn stops before handling them,
  // and its position stays where it was, at offset 1.
  @Test
  void aFailoverEndsARunningTurnWithoutMovingItsPosition() {
    append("table");
    long lost = append("table");
    runtime.round();
    tables.duringTurn =
        turn -> {
          database.lose(lost);
          runtime.round();
        };
    runOne();
    assertEquals(1, positionOf(tables), "the position after the turn the failover ended");
  }

  // A server that starts while a lower offset's insert has not committed reads nothing past it: its
  // scan starts at the consumer's position, offset 1, and waits at the gap.
  @Test
  void aServerStartingWhileAnEarlierInsertIsUncommittedHandlesItOnceItCommits() {
    long inFlight = database.reserveOffset();
    long after = append("table");
    runtime = runtime(100_000);
    runtime.round();
    runAll();

    database.commit(inFlight, "table");
    runtime.round();
    runAll();

    assertEquals(List.of(inFlight, after), tables.handled, "the events handled, in order");
  }

  // After the failover the scan starts again at the consumer's position, offset 1, not at the head,
  // so the insert still in flight is handled once it commits and the lost event's gap is passed.
  @Test
  void afterAFailoverAnInsertStillUncommittedIsHandledOnceItCommits() {
    long lost = append("table");
    runtime.round();
    long inFlight = database.reserveOffset();
    long after = append("table");
    database.lose(lost);
    runtime.round();
    runtime.round();
    runAll();

    database.commit(inFlight, "table");
    clock.advance(Duration.ofSeconds(31));
    runtime.round();
    runAll();

    assertEquals(List.of(inFlight, after), tables.handled, "the events handled, in order");
  }

  // A consumer paused 2,500 events behind takes no turn, so the scan does not start at its
  // position and walk its backlog first: the consumer at the head reads its new event at once.
  @Test
  void aConsumerPausedFarBehindDoesNotHoldBackAConsumerAtTheHead() {
    claims.setPaused(tables.key(), true);
    appendTopics(2500);
    RecordingConsumer topics =
        new RecordingConsumer(
            "topics", new Interest.Types(Set.of("topic"), Authors.ANYONE), Priority.STANDARD);
    consumers.add(topics);
    runtime = runtime(100_000);
    runtime.round();

    long event = append("topic");
    runtime.round();
    runAll();

    assertEquals(List.of(event), topics.handled, "the events the consumer at the head read");
  }

  // A consumer 2,500 offsets behind puts two old gaps, left by rolled-back inserts, in the range a
  // starting server walks. Both were taken before the start, so the walk waits once, for the gap
  // wait since the start, not 30 seconds at each: the consumer at the head reads its new event in
  // the rounds after one wait.
  @Test
  void oldGapsInTheRangeAStartingServerWalksAreWaitedOnOnceInAll() {
    appendTopics(1000);
    database.skipOffset();
    appendTopics(1000);
    database.skipOffset();
    appendTopics(500);
    RecordingConsumer topics =
        new RecordingConsumer(
            "topics", new Interest.Types(Set.of("topic"), Authors.ANYONE), Priority.STANDARD);
    consumers.add(topics);
    runtime = runtime(100_000);
    rounds(2);
    clock.advance(Duration.ofSeconds(31));
    rounds(3);

    long event = append("topic");
    runtime.round();
    runAll();

    assertEquals(List.of(event), topics.handled, "the events the consumer at the head read");
  }

  @Test
  void aConsumerThisServerCannotBuildIsCountedAsNotRunnable() {
    moreSources.add(new Unbuildable(new ConsumerKey("unbuildable")));
    runtime = runtime(100_000);
    runtime.round();
    assertEquals(
        1.0,
        registry.get("consumer.not.runnable").gauge().value(),
        "consumers this server cannot run");
  }

  @Test
  void aConsumerThisServerCannotBuildIsListedAsNotRunnable() {
    ConsumerKey unbuildable = new ConsumerKey("unbuildable");
    moreSources.add(new Unbuildable(unbuildable));
    runtime = runtime(100_000);
    runtime.round();
    assertEquals(
        Optional.of(
            new ConsumerView(
                unbuildable,
                Priority.STANDARD,
                false,
                OptionalLong.empty(),
                0,
                Duration.ZERO,
                false,
                false,
                Optional.empty(),
                false)),
        runtime.consumer(unbuildable));
  }

  // Forgetting a deleted alert deletes its claim row; if the alert lives on, the next version of
  // its definition registers the consumer again, so its turns can take the lease.
  @Test
  void aConsumerWhoseClaimRowWasDeletedTakesTurnsAgainOnceItsDefinitionChanges() {
    claims.delete(tables.key());
    version = "2";
    roundsUntilTheCatalogRefreshes();
    long event = append("table");
    runtime.round();
    runAll();
    assertEquals(List.of(event), tables.handled);
  }

  private void parkForAMinute() {
    tables.result = new TurnResult.ParkedUntil(Instant.now().plusSeconds(60));
    append("table");
    runtime.round();
    runAll();
    tables.result = null;
  }

  // The runtime with a timed consumer added, after the first run of that consumer.
  private CountingTimedConsumer timedEveryFifteenMinutes() {
    CountingTimedConsumer timed = new CountingTimedConsumer("timed", Duration.ofMinutes(15));
    consumers.add(timed);
    runtime = runtime(100_000);
    runtime.round();
    runAll();
    return timed;
  }

  // The catalog is read again every fifth scan round.
  private void roundsUntilTheCatalogRefreshes() {
    for (int round = 0; round < 5; round++) {
      runtime.round();
    }
  }

  private void failTurns(int count) {
    for (int i = 0; i < count; i++) {
      runAgain();
    }
  }

  private void runAgain() {
    clock.advance(Duration.ofMinutes(10));
    runtime.round();
    runAll();
  }

  private void runOne() {
    take().ifPresent(runtime::turn);
  }

  private void runAll() {
    for (Optional<RunQueues.Pick> pick = take(); pick.isPresent(); pick = take()) {
      runtime.turn(pick.get());
    }
  }

  // Takes every queued consumer off the queues without running it.
  private List<ConsumerKey> queuedKeys() {
    List<ConsumerKey> keys = new ArrayList<>();
    for (Optional<RunQueues.Pick> pick = take(); pick.isPresent(); pick = take()) {
      keys.add(pick.get().slot().key());
    }
    return keys;
  }

  private Optional<RunQueues.Pick> take() {
    try {
      return queues.take(false, Duration.ZERO);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  private void rounds(int count) {
    IntStream.range(0, count).forEach(round -> runtime.round());
  }

  private void appendTopics(int count) {
    IntStream.range(0, count).forEach(event -> append("topic"));
  }

  private long append(String type) {
    return database.append(type, "entityUpdated", "alice", "{}");
  }

  private long positionOf(ChangeEventConsumer consumer) {
    return positions.position(consumer.key()).orElseThrow();
  }

  private ConsumerRuntime runtime(long idleFollowOffsets) {
    return runtime(idleFollowOffsets, () -> {});
  }

  private ConsumerRuntime runtime(long idleFollowOffsets, Runnable threadCleaner) {
    RuntimeSettings settings =
        new RuntimeSettings(
            2,
            1,
            Duration.ofSeconds(5),
            Duration.ofMillis(500),
            LEASE,
            Duration.ofSeconds(5),
            4,
            1000,
            1000,
            RuntimeSettings.MOST_BYTES_PER_READ,
            Duration.ofSeconds(30),
            Duration.ofDays(7),
            idleFollowOffsets,
            "server-a");
    queues = new RunQueues(settings.backlogShare());
    return new ConsumerRuntime(
        new ConsumerRuntime.Stores(flaky, positions, reader, new OldCheckIns(oldCheckIns)),
        Stream.concat(
                Stream.of(new ListOf(List.copyOf(consumers), () -> version)), moreSources.stream())
            .toList(),
        new ConsumerRuntime.Wiring(settings, queues, events, clock, threadCleaner, () -> false));
  }

  /** A source listing one consumer it cannot build, as an alert naming a consumer nothing has. */
  private record Unbuildable(ConsumerKey key) implements ConsumerSource {
    @Override
    public List<ConsumerDefinition> list() {
      return List.of(new ConsumerDefinition(key, "1", Priority.STANDARD));
    }

    @Override
    public ChangeEventConsumer build(ConsumerDefinition definition) {
      throw new IllegalStateException("No alert consumer is registered as missing");
    }
  }

  /** The claim store, failing its next take or ensure as a database error would. */
  private static final class FlakyClaims implements ClaimStore {
    private final ClaimStore store;
    private boolean failNextTake;
    private boolean failNextEnsure;

    FlakyClaims(ClaimStore store) {
      this.store = store;
    }

    @Override
    public void ensure(Collection<ConsumerKey> keys) {
      boolean fail = failNextEnsure;
      failNextEnsure = false;
      if (fail) {
        throw new IllegalStateException("the connection pool timed out");
      }
      store.ensure(keys);
    }

    @Override
    public void delete(ConsumerKey key) {
      store.delete(key);
    }

    @Override
    public Optional<TurnClaim> take(ConsumerKey key) {
      boolean fail = failNextTake;
      failNextTake = false;
      if (fail) {
        throw new IllegalStateException("the connection pool timed out");
      }
      return store.take(key);
    }

    @Override
    public List<ConsumerKey> dueTimed(Map<ConsumerKey, Duration> intervals) {
      return store.dueTimed(intervals);
    }

    @Override
    public void setPaused(ConsumerKey key, boolean paused) {
      store.setPaused(key, paused);
    }

    @Override
    public List<ClaimRow> readAll() {
      return store.readAll();
    }
  }

  /** The previous release's alert scheduler, checking in while the test says so. */
  private record OldCheckIns(List<CheckIn> young) implements OldScheduler {
    @Override
    public List<CheckIn> checkInsWithin(Duration age) {
      return List.copyOf(young);
    }

    @Override
    public int deleteLeftovers() {
      return 0;
    }
  }

  /** A source that lists fixed consumers, all at the version the test sets. */
  private record ListOf(List<ChangeEventConsumer> consumers, Supplier<String> version)
      implements ConsumerSource {
    @Override
    public List<ConsumerDefinition> list() {
      return consumers.stream()
          .map(c -> new ConsumerDefinition(c.key(), version.get(), c.priority()))
          .toList();
    }

    @Override
    public ChangeEventConsumer build(ConsumerDefinition definition) {
      return consumers.stream()
          .filter(c -> c.key().equals(definition.key()))
          .findFirst()
          .orElseThrow();
    }
  }
}
