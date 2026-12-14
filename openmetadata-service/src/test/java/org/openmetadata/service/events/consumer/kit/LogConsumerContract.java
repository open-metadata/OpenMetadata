package org.openmetadata.service.events.consumer.kit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.service.events.consumer.api.LogConsumer;
import org.openmetadata.service.events.consumer.api.TurnResult;
import org.openmetadata.service.events.consumer.runtime.fake.FakeDatabase;
import org.openmetadata.service.events.consumer.runtime.fake.InMemoryClaimStore;
import org.openmetadata.service.events.consumer.runtime.fake.InMemoryLogReader;
import org.openmetadata.service.events.consumer.runtime.port.TurnClaim;

/**
 * What every {@link LogConsumer} must do, whatever it is for: commit what it is handed, forward
 * and never past it, stop reading once its turn asks it to, check its lease before any effect
 * outside the database, and write the same rows when its events are handed out again after a lost
 * lease. Extend it with the consumer under test; it drives the consumer on in-memory stores.
 */
public abstract class LogConsumerContract {
  protected FakeDatabase database;
  protected InMemoryClaimStore claims;
  protected InMemoryLogReader reader;

  /** A new consumer under test. */
  protected abstract LogConsumer newConsumer();

  /** Stores the events the consumer handles, through the fake database. */
  protected abstract void writeEvents(FakeDatabase database);

  /** How many effects outside the database the consumer has made so far, such as sends. */
  protected abstract int outsideEffects();

  /** The rows the consumer wrote, to compare after its events are handed out again. */
  protected abstract Object rows();

  /** Registers the fake data access objects the consumer's fenced work attaches. */
  protected void registerDaos(InMemoryClaimStore store) {}

  @BeforeEach
  void freshDatabase() {
    database = new FakeDatabase();
    claims = new InMemoryClaimStore(database, Duration.ofSeconds(30));
    reader = new InMemoryLogReader(database);
    registerDaos(claims);
    writeEvents(database);
  }

  @Test
  void itCommitsTheEventsItIsHanded() throws Exception {
    KitTurn turn = run(newConsumer(), KitTurn.Settings.holdingTheLease());
    assertFalse(turn.commits.isEmpty(), "a consumer handed events committed none of them");
  }

  @Test
  void itNeverCommitsBackwardsOrPastWhatItWasHanded() throws Exception {
    KitTurn turn = run(newConsumer(), KitTurn.Settings.holdingTheLease());
    assertEquals(List.of(), turn.refusedCommits, "commits backwards or past what it was handed");
  }

  @Test
  void itStopsReadingOnceItsTurnAsksIt() throws Exception {
    KitTurn turn = run(newConsumer(), new KitTurn.Settings(0, 1, Integer.MAX_VALUE, false));
    assertEquals(List.of(), turn.readsAfterStop, "reads made after shouldStop turned true");
  }

  // The lease goes right after the first read returns, between the read and what the consumer
  // does with its events.
  @Test
  void itChecksItsLeaseBeforeAnyEffectOutsideTheDatabase() throws Exception {
    int before = outsideEffects();
    run(newConsumer(), new KitTurn.Settings(0, Integer.MAX_VALUE, 1, false));
    assertEquals(before, outsideEffects(), "effects outside the database after the lease was lost");
  }

  // A consumer with nothing to commit never reaches the commit that loses the lease, so the loss
  // is allowed, not required.
  @Test
  void itWritesTheSameRowsWhenItsEventsAreHandedOutAgain() throws Exception {
    LogConsumer consumer = newConsumer();
    run(consumer, new KitTurn.Settings(0, Integer.MAX_VALUE, Integer.MAX_VALUE, true));
    run(consumer, KitTurn.Settings.holdingTheLease());
    Object afterReplay = rows();
    run(consumer, KitTurn.Settings.holdingTheLease());
    assertEquals(afterReplay, rows(), "handing the same events out again wrote other rows");
  }

  /** Drains the consumer in one turn that holds its lease, and returns what it committed. */
  protected List<Long> drainOnce(LogConsumer consumer) throws Exception {
    return run(consumer, KitTurn.Settings.holdingTheLease()).commits;
  }

  /** What one turn that holds its lease and reads up to the head came to. */
  protected TurnResult resultOfATurnToTheHead(LogConsumer consumer) throws Exception {
    return run(consumer, KitTurn.Settings.holdingTheLease()).result.orElseThrow();
  }

  /** What one turn that asks the consumer to stop after its first read came to. */
  protected TurnResult resultOfATurnStoppedAfterOneRead(LogConsumer consumer) throws Exception {
    return run(consumer, new KitTurn.Settings(0, 1, Integer.MAX_VALUE, false)).result.orElseThrow();
  }

  private KitTurn run(LogConsumer consumer, KitTurn.Settings settings) throws Exception {
    TurnClaim claim = KitTurn.claimFor(claims, consumer.key());
    try (claim) {
      KitTurn turn = new KitTurn(reader, claim, consumer.interest(), settings);
      turn.drainedBy(consumer);
      return turn;
    }
  }
}
