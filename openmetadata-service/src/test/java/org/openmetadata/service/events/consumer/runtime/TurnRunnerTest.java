package org.openmetadata.service.events.consumer.runtime;

import static org.junit.jupiter.api.Assertions.assertNull;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.openmetadata.service.events.consumer.api.ConsumerKey;
import org.openmetadata.service.events.consumer.api.FencedWork;
import org.openmetadata.service.events.consumer.api.Interest;
import org.openmetadata.service.events.consumer.api.Interest.Authors;
import org.openmetadata.service.events.consumer.api.LeaseLost;
import org.openmetadata.service.events.consumer.api.Priority;
import org.openmetadata.service.events.consumer.runtime.fake.FakeDatabase;
import org.openmetadata.service.events.consumer.runtime.fake.InMemoryClaimStore;
import org.openmetadata.service.events.consumer.runtime.fake.InMemoryLogReader;
import org.openmetadata.service.events.consumer.runtime.fake.InMemoryPositionStore;
import org.openmetadata.service.events.consumer.runtime.metrics.MicrometerRuntimeEvents;
import org.openmetadata.service.events.consumer.runtime.port.ClaimRow;
import org.openmetadata.service.events.consumer.runtime.port.ClaimStore;
import org.openmetadata.service.events.consumer.runtime.port.TurnClaim;

/**
 * One turn run on in-memory stores, with the renewer's round run at the moment the turn's claim
 * gives its token back, as the renewer's own thread can.
 */
class TurnRunnerTest {
  private static final Duration LEASE = Duration.ofSeconds(30);

  private final FakeDatabase database = new FakeDatabase();
  private final InMemoryPositionStore positions = new InMemoryPositionStore(database);
  private final FakeClock clock = new FakeClock();
  private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
  private final RuntimeEvents events = new MicrometerRuntimeEvents(registry);
  private final LeaseRenewer renewer = new LeaseRenewer(clock, events);
  private final ClaimStore claims =
      new RenewedAsReleased(new InMemoryClaimStore(database, LEASE), renewer);
  private final RecordingConsumer tables =
      new RecordingConsumer(
          "tables", new Interest.Types(Set.of("table"), Authors.ANYONE), Priority.STANDARD);

  @Test
  void aTurnThatEndsNormallyIsNotCountedAsLost() {
    claims.ensure(List.of(tables.key()));
    positions.startAt(tables.key(), 0);
    long event = database.append("table", "entityCreated", "alice", "{}");

    runner().run(new ConsumerSlot(tables), event);

    assertNull(
        registry.find("consumer.turns.lost").counter(),
        "a lost lease counted for a turn that ended normally");
  }

  private TurnRunner runner() {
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
            100_000,
            "server-a");
    return new TurnRunner(
        new TurnRunner.Ports(claims, positions, new InMemoryLogReader(database)),
        new TurnRunner.Parts(renewer, new Backoff(() -> 0.5), clock, events, () -> {}),
        settings,
        () -> false,
        () -> 0L);
  }

  /** The claim store, running a renewal round right after each claim gives its token back. */
  private record RenewedAsReleased(ClaimStore store, LeaseRenewer renewer) implements ClaimStore {
    @Override
    public void ensure(Collection<ConsumerKey> keys) {
      store.ensure(keys);
    }

    @Override
    public void delete(ConsumerKey key) {
      store.delete(key);
    }

    @Override
    public Optional<TurnClaim> take(ConsumerKey key) {
      return store.take(key).map(claim -> new ReleasedThenRenewed(claim, renewer));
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

  private record ReleasedThenRenewed(TurnClaim claim, LeaseRenewer renewer) implements TurnClaim {
    @Override
    public ConsumerKey key() {
      return claim.key();
    }

    @Override
    public <T> T commit(FencedWork<T> work) throws LeaseLost {
      return claim.commit(work);
    }

    @Override
    public void commitFinal(FencedWork<Void> work, String server) throws LeaseLost {
      claim.commitFinal(work, server);
    }

    @Override
    public void renew() throws LeaseLost {
      claim.renew();
    }

    @Override
    public boolean lost() {
      return claim.lost();
    }

    @Override
    public void close() {
      claim.close();
      renewer.renewAll();
    }
  }
}
