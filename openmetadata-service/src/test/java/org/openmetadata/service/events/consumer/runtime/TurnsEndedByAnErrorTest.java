package org.openmetadata.service.events.consumer.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.service.events.consumer.api.ChangeEventConsumer;
import org.openmetadata.service.events.consumer.api.ConsumerDefinition;
import org.openmetadata.service.events.consumer.api.ConsumerKey;
import org.openmetadata.service.events.consumer.api.ConsumerSource;
import org.openmetadata.service.events.consumer.api.Interest;
import org.openmetadata.service.events.consumer.api.Interest.Authors;
import org.openmetadata.service.events.consumer.api.LeaseLost;
import org.openmetadata.service.events.consumer.api.LogConsumer;
import org.openmetadata.service.events.consumer.api.LogEvent;
import org.openmetadata.service.events.consumer.api.LogTurn;
import org.openmetadata.service.events.consumer.api.Priority;
import org.openmetadata.service.events.consumer.api.TurnResult;
import org.openmetadata.service.events.consumer.api.TurnTransaction;
import org.openmetadata.service.events.consumer.runtime.fake.FakeDatabase;
import org.openmetadata.service.events.consumer.runtime.fake.InMemoryClaimStore;
import org.openmetadata.service.events.consumer.runtime.fake.InMemoryLogReader;
import org.openmetadata.service.events.consumer.runtime.fake.InMemoryPositionStore;
import org.openmetadata.service.events.consumer.runtime.metrics.MicrometerRuntimeEvents;

/**
 * A turn that dies of an Error, as a stack overflow or an out-of-memory does, escapes the runtime
 * as a turn that never came back does: its opening note stays and its position does not move, so
 * the events it was handed are read again, and after six such turns at one position the first of
 * them is set aside. The runtime is driven one scan round and one turn at a time on in-memory
 * stores and a clock the test moves. A stack overflow stands for every Error: JUnit ends the whole
 * run on an out-of-memory.
 */
class TurnsEndedByAnErrorTest {
  private static final Duration LEASE = Duration.ofSeconds(30);
  private static final Duration PAST_ANY_BACKOFF = Duration.ofMinutes(10);

  private final FakeDatabase database = new FakeDatabase();
  private final InMemoryPositionStore positions = new InMemoryPositionStore(database);
  private final FakeClock clock = new FakeClock();
  private final DyingConsumer tables = new DyingConsumer();
  private RunQueues queues;
  private ConsumerRuntime runtime;

  @BeforeEach
  void start() {
    database.append("table", "entityCreated", "alice", "{}");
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
    queues = new RunQueues(settings.backlogShare());
    runtime =
        new ConsumerRuntime(
            new ConsumerRuntime.Stores(
                new InMemoryClaimStore(database, LEASE),
                positions,
                new InMemoryLogReader(database)),
            List.of(new OnlyThe(tables)),
            new ConsumerRuntime.Wiring(
                settings,
                queues,
                new MicrometerRuntimeEvents(new SimpleMeterRegistry()),
                clock,
                () -> {},
                () -> false));
    runtime.round();
    runOne();
  }

  @Test
  void aTurnThatDiesOfAnErrorLeavesTheEventsItWasHandedToTheNextTurn() {
    long first = append();
    long second = append();
    tables.poisoned = first;
    runtime.round();
    assertThrows(StackOverflowError.class, this::runOne, "the turn dies of an Error");
    tables.poisoned = -1;

    runAgain();

    assertEquals(List.of(first, second), tables.handled, "no event the dead turn read is skipped");
  }

  @Test
  void anEventWhoseTurnsDieOfAnErrorSixTimesIsSetAsideAndTheNextIsHandled() {
    long bad = append();
    long good = append();
    tables.poisoned = bad;
    turnsDieOfAnError(6);

    runAgain();

    assertEquals(List.of(bad), tables.setAside, "the event six turns died on is set aside");
    assertEquals(List.of(good), tables.handled, "the event after it is handled");
    assertEquals(good, positions.position(tables.key()).orElseThrow(), "the position moves on");
  }

  private void turnsDieOfAnError(int turns) {
    for (int turn = 1; turn <= turns; turn++) {
      clock.advance(PAST_ANY_BACKOFF);
      runtime.round();
      assertThrows(StackOverflowError.class, this::runOne, "turn " + turn + " dies of an Error");
    }
  }

  private void runAgain() {
    clock.advance(PAST_ANY_BACKOFF);
    runtime.round();
    runOne();
  }

  private void runOne() {
    take().ifPresent(runtime::turn);
  }

  private Optional<RunQueues.Pick> take() {
    try {
      return queues.take(false, Duration.ZERO);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  private long append() {
    return database.append("table", "entityUpdated", "alice", "{}");
  }

  /**
   * Handles table events a batch at a time and commits after each; a turn whose batch holds the
   * poisoned offset dies of an Error before handling any of it.
   */
  private static final class DyingConsumer implements LogConsumer {
    private static final Interest TABLES = new Interest.Types(Set.of("table"), Authors.ANYONE);
    final List<Long> handled = new CopyOnWriteArrayList<>();
    final List<Long> setAside = new CopyOnWriteArrayList<>();
    volatile long poisoned = -1;

    @Override
    public ConsumerKey key() {
      return new ConsumerKey("tables");
    }

    @Override
    public Priority priority() {
      return Priority.STANDARD;
    }

    @Override
    public Interest interest() {
      return TABLES;
    }

    @Override
    public TurnResult drain(LogTurn turn) throws LeaseLost {
      List<LogEvent> batch = turn.read(100);
      while (!batch.isEmpty()) {
        if (batch.stream().anyMatch(event -> event.offset() == poisoned)) {
          throw new StackOverflowError("the batch ran out of stack");
        }
        batch.forEach(event -> handled.add(event.offset()));
        turn.commit(batch.getLast().offset());
        batch = turn.read(100);
      }
      return new TurnResult.CaughtUp(Duration.ZERO);
    }

    @Override
    public void setAside(LogEvent event, TurnTransaction tx) {
      setAside.add(event.offset());
    }
  }

  /** A source that lists one consumer at version 1. */
  private record OnlyThe(ChangeEventConsumer consumer) implements ConsumerSource {
    @Override
    public List<ConsumerDefinition> list() {
      return List.of(new ConsumerDefinition(consumer.key(), "1", consumer.priority()));
    }

    @Override
    public ChangeEventConsumer build(ConsumerDefinition definition) {
      return consumer;
    }
  }
}
