package org.openmetadata.service.events.consumer.ledger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.service.events.consumer.LedgerFixtures;
import org.openmetadata.service.events.consumer.runtime.fake.FakeCommits;

/** The alert's own records of a turn, written through the turn's fenced transaction. */
class AlertLedgerTest {
  private final UUID alertId = UUID.randomUUID();
  private final InMemoryAlertStore store = new InMemoryAlertStore();
  private final AlertLedger ledger = LedgerFixtures.fresh(alertId, store);

  @Test
  void everyFailureOfATurnIsWrittenUnderItsKey() throws Exception {
    List.of("a", "b", "c").forEach(key -> ledger.failure(key, "{}", "SUBSCRIBER"));

    FakeCommits.commit(
        tx -> {
          ledger.write(tx);
          return null;
        });

    assertEquals(
        Map.of(
            "a", new AlertStore.Failure("a", "{}", "SUBSCRIBER"),
            "b", new AlertStore.Failure("b", "{}", "SUBSCRIBER"),
            "c", new AlertStore.Failure("c", "{}", "SUBSCRIBER")),
        store.failuresOf(alertId.toString()),
        "the failure rows the turn wrote");
  }

  // The records go with the position: a commit that fails after them leaves none behind.
  @Test
  void aCommitThatFailsWritesNoneOfTheTurnsRecords() {
    ledger.failure("a", "{}", "SUBSCRIBER");

    assertThrows(
        IllegalStateException.class,
        () ->
            FakeCommits.commit(
                tx -> {
                  ledger.write(tx);
                  throw new IllegalStateException("the position could not be written");
                }));

    assertEquals(Map.of(), store.failuresOf(alertId.toString()), "failure rows of a failed commit");
  }
}
