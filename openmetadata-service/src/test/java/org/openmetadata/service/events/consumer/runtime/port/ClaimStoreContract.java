package org.openmetadata.service.events.consumer.runtime.port;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.service.events.consumer.api.ConsumerKey;
import org.openmetadata.service.events.consumer.api.LeaseLost;

/**
 * What every {@link ClaimStore} promises: one turn holds a consumer at a time, a lease expires on
 * the database's clock when its holder stops renewing, a stale token commits nothing, a clean stop
 * hands the consumer over at once, and a delete during a turn neither waits nor deadlocks.
 */
public abstract class ClaimStoreContract {
  protected ConsumerKey key;

  protected abstract ClaimStore claims();

  /** Lets every lease taken so far expire on the database's clock. */
  protected abstract void passTheLease();

  @BeforeEach
  void newConsumer() {
    key = new ConsumerKey("c" + UUID.randomUUID().toString().replace("-", ""));
    claims().ensure(List.of(key));
  }

  @Test
  void aConsumerHeldByOneTurnIsSkippedByAnother() {
    try (TurnClaim first = taken()) {
      assertEquals(Optional.empty(), claims().take(key), "a second turn took a held consumer");
    }
  }

  @Test
  void aTakeByAnotherTurnLeavesTheHolderItsLease() throws LeaseLost {
    try (TurnClaim first = taken()) {
      claims().take(key);
      assertEquals(Boolean.TRUE, first.commit(tx -> Boolean.TRUE), "the holder's commit");
    }
  }

  @Test
  void aCleanStopHandsTheConsumerOverAtOnce() {
    taken().close();
    try (TurnClaim next = taken()) {
      assertFalse(next.lost(), "the turn after a clean stop lost its claim");
    }
  }

  @Test
  void aLeaseItsHolderStoppedRenewingCanBeTaken() {
    TurnClaim frozen = taken();
    passTheLease();
    try (TurnClaim next = taken()) {
      assertFalse(next.lost(), "the turn that took an expired lease lost its claim");
    }
    frozen.close();
  }

  @Test
  void aStaleTokenCommitsNothing() {
    TurnClaim frozen = taken();
    passTheLease();
    try (TurnClaim next = taken()) {
      AtomicBoolean ran = new AtomicBoolean();
      assertThrows(LeaseLost.class, () -> frozen.commit(tx -> ran.getAndSet(true)));
      assertFalse(ran.get(), "fenced work ran with a token that is gone");
    }
  }

  @Test
  void aClaimWhoseCommitFoundItsTokenGoneIsLost() {
    TurnClaim frozen = taken();
    passTheLease();
    try (TurnClaim next = taken()) {
      assertThrows(LeaseLost.class, () -> frozen.commit(tx -> null));
      assertTrue(frozen.lost(), "the claim does not know it lost its lease");
    }
  }

  @Test
  void aStaleCommitLeavesTheNewHolderItsLease() throws LeaseLost {
    TurnClaim frozen = taken();
    passTheLease();
    try (TurnClaim next = taken()) {
      assertThrows(LeaseLost.class, () -> frozen.commit(tx -> null));
      assertEquals(Boolean.TRUE, next.commit(tx -> Boolean.TRUE), "the new holder's commit");
    }
  }

  @Test
  void aRenewalOfALostTurnFails() {
    TurnClaim frozen = taken();
    passTheLease();
    try (TurnClaim next = taken()) {
      assertThrows(LeaseLost.class, frozen::renew);
    }
  }

  @Test
  void aClaimWhoseRenewalFoundItsTokenGoneIsLost() {
    TurnClaim frozen = taken();
    passTheLease();
    try (TurnClaim next = taken()) {
      assertThrows(LeaseLost.class, frozen::renew);
      assertTrue(frozen.lost(), "the claim does not know it lost its lease");
    }
  }

  @Test
  void aRenewedLeaseKeepsTheConsumer() throws LeaseLost {
    try (TurnClaim running = taken()) {
      running.renew();
      assertEquals(Optional.empty(), claims().take(key), "another turn took a renewed lease");
    }
  }

  @Test
  void aRenewedLeaseStillCommits() throws LeaseLost {
    try (TurnClaim running = taken()) {
      running.renew();
      assertEquals(Boolean.TRUE, running.commit(tx -> Boolean.TRUE), "the commit after renewing");
    }
  }

  @Test
  void aDeleteDuringATurnEndsItAtItsNextCommit() {
    try (TurnClaim running = taken()) {
      claims().delete(key);
      assertThrows(LeaseLost.class, () -> running.commit(tx -> null));
    }
    assertEquals(Optional.empty(), claims().take(key), "a deleted consumer was taken");
  }

  @Test
  void aPausedConsumerIsNeverTaken() {
    claims().setPaused(key, true);
    assertEquals(Optional.empty(), claims().take(key), "a paused consumer was taken");
  }

  @Test
  void aResumedConsumerIsTakenAgain() {
    claims().setPaused(key, true);
    claims().setPaused(key, false);
    taken().close();
  }

  @Test
  void ensuringAgainKeepsALeaseInForce() {
    try (TurnClaim running = taken()) {
      claims().ensure(List.of(key));
      assertEquals(Optional.empty(), claims().take(key), "ensuring again let another turn in");
    }
  }

  @Test
  void aTimedConsumerIsDueBeforeItsFirstTurn() {
    assertEquals(List.of(key), claims().dueTimed(Map.of(key, Duration.ofHours(1))));
  }

  @Test
  void aTimedConsumerIsNotDueWithinItsInterval() throws LeaseLost {
    endATurn();
    assertEquals(List.of(), claims().dueTimed(Map.of(key, Duration.ofHours(1))));
  }

  @Test
  void aTimedConsumerIsDueOnceItsIntervalHasPassed() throws LeaseLost {
    endATurn();
    assertEquals(List.of(key), claims().dueTimed(Map.of(key, Duration.ZERO)));
  }

  @Test
  void theFinalCommitRecordsWhereTheTurnEnded() throws LeaseLost {
    endATurn();
    assertEquals(Optional.of("server-a"), rowOf(key).lastTurnBy());
  }

  @Test
  void theFinalCommitRecordsWhenTheTurnEnded() throws LeaseLost {
    endATurn();
    assertTrue(rowOf(key).lastTurnEndedAt().isPresent(), "no end time after the final commit");
  }

  @Test
  void aConsumerIsNotRunningOnceItsTurnEnded() throws LeaseLost {
    endATurn();
    assertFalse(rowOf(key).running(), "still running after the final commit");
  }

  private void endATurn() throws LeaseLost {
    try (TurnClaim running = taken()) {
      running.commitFinal(tx -> null, "server-a");
    }
  }

  private ClaimRow rowOf(ConsumerKey consumer) {
    return claims().readAll().stream()
        .filter(row -> row.key().equals(consumer))
        .findFirst()
        .orElseThrow();
  }

  protected TurnClaim taken() {
    return claims().take(key).orElseThrow(() -> new AssertionError(key + " was not taken"));
  }
}
