package org.openmetadata.service.events.consumer.runtime.port;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.service.events.consumer.api.ConsumerKey;
import org.openmetadata.service.events.consumer.api.LeaseLost;
import org.openmetadata.service.events.consumer.api.TurnTransaction;

/**
 * What every {@link PositionStore} promises: a position is written only in a fenced commit, never
 * moves backwards, a consumer that has one keeps it, and the opening note counts the turns that
 * opened at one position and never came back.
 */
public abstract class PositionStoreContract {
  protected ConsumerKey key;

  protected abstract ClaimStore claims();

  protected abstract PositionStore positions();

  @BeforeEach
  void newConsumer() {
    key = new ConsumerKey("c" + UUID.randomUUID().toString().replace("-", ""));
    claims().ensure(List.of(key));
  }

  @Test
  void aConsumerKeepsThePositionItHas() {
    positions().startAt(key, 10);
    positions().startAt(key, 99);
    assertEquals(10, positionOf(key));
  }

  @Test
  void aConsumerWithoutAPositionHasNone() {
    assertEquals(Optional.empty(), positions().position(key));
  }

  @Test
  void aPositionNeverMovesBackwards() throws LeaseLost {
    positions().startAt(key, 10);
    try (TurnClaim claim = taken()) {
      claim.commit(tx -> commit(tx, 20));
      claim.commit(tx -> commit(tx, 15));
    }
    assertEquals(20, positionOf(key));
  }

  @Test
  void aRolledBackCommitMovesNothing() {
    positions().startAt(key, 10);
    try (TurnClaim claim = taken()) {
      assertThrows(
          IllegalStateException.class,
          () ->
              claim.commit(
                  tx -> {
                    commit(tx, 30);
                    throw new IllegalStateException("the work failed after writing the position");
                  }));
    }
    assertEquals(10, positionOf(key), "the position the failed work wrote was rolled back");
  }

  @Test
  void turnsThatOpenedAtOnePositionAndNeverCameBackAreCounted() throws LeaseLost {
    positions().startAt(key, 10);
    try (TurnClaim claim = taken()) {
      claim.commit(tx -> note(tx, 10));
      claim.commit(tx -> note(tx, 10));
    }
    assertEquals(2, positions().interruptedAttempts(key));
  }

  @Test
  void aTurnThatMovesThePositionClearsTheCount() throws LeaseLost {
    positions().startAt(key, 10);
    try (TurnClaim claim = taken()) {
      claim.commit(tx -> note(tx, 10));
      claim.commit(tx -> commit(tx, 11));
    }
    assertEquals(0, positions().interruptedAttempts(key), "a note at another position counted");
  }

  @Test
  void aClearedNoteCountsNothing() throws LeaseLost {
    positions().startAt(key, 10);
    try (TurnClaim claim = taken()) {
      claim.commit(tx -> note(tx, 10));
      claim.commit(
          tx -> {
            positions().clearOpening(tx, key);
            return null;
          });
    }
    assertEquals(0, positions().interruptedAttempts(key));
  }

  @Test
  void aConsumerThatNeverRanHasNoPreviousRun() {
    assertEquals(Optional.empty(), positions().previousRun(key));
  }

  @Test
  void theEndOfATurnIsItsPreviousRun() throws LeaseLost {
    try (TurnClaim claim = taken()) {
      claim.commit(
          tx -> {
            positions().recordTurnEnd(tx, key, "server-a");
            return null;
          });
    }
    assertTrue(positions().previousRun(key).isPresent(), "no previous run after a turn ended");
  }

  private Void commit(TurnTransaction tx, long offset) {
    positions().commit(tx, key, offset);
    return null;
  }

  private Void note(TurnTransaction tx, long offset) {
    positions().noteOpening(tx, key, offset);
    return null;
  }

  protected long positionOf(ConsumerKey consumer) {
    return positions().readAll().stream()
        .filter(position -> position.key().equals(consumer))
        .findFirst()
        .orElseThrow()
        .offset();
  }

  private TurnClaim taken() {
    return claims().take(key).orElseThrow(() -> new AssertionError(key + " was not taken"));
  }
}
