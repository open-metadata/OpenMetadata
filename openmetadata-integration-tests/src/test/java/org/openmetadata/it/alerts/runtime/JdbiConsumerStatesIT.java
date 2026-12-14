package org.openmetadata.it.alerts.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.Test;
import org.openmetadata.it.util.ScratchSchema;
import org.openmetadata.service.events.consumer.api.ConsumerKey;
import org.openmetadata.service.events.consumer.api.LeaseLost;
import org.openmetadata.service.events.consumer.runtime.port.TurnClaim;
import org.openmetadata.service.events.consumer.runtime.store.JdbiClaimStore;
import org.openmetadata.service.events.consumer.runtime.store.JdbiConsumerStates;

/**
 * Forgetting a consumer deletes its claim in the transaction that removes its other rows, so a turn
 * that held the claim can no longer commit anything after them.
 */
class JdbiConsumerStatesIT {
  @AutoClose private final ScratchSchema copy = RuntimeScratch.open();
  private final JdbiClaimStore claims = new JdbiClaimStore(copy.jdbi(), Duration.ofSeconds(30));
  private final JdbiConsumerStates states = new JdbiConsumerStates(copy.jdbi());

  @Test
  void aTurnRunningForAForgottenConsumerCanNoLongerCommit() throws Exception {
    ConsumerKey key = new ConsumerKey("forgotten-" + UUID.randomUUID().toString().substring(0, 8));
    claims.ensure(List.of(key));
    TurnClaim turn = claims.take(key).orElseThrow();
    AtomicInteger alsoRan = new AtomicInteger();

    states.forget(key, tx -> alsoRan.incrementAndGet());

    assertEquals(1, alsoRan.get(), "the caller's work ran in the same transaction");
    assertThrows(LeaseLost.class, () -> turn.commit(tx -> null));
    assertTrue(states.lastTurn(key).isEmpty());
  }
}
