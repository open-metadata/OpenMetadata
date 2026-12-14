package org.openmetadata.service.events.consumer.ledger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.service.events.consumer.api.FencedWork;

/**
 * What every {@link AlertStore} does, the in-memory one the unit tests use and the one over the
 * alert tables: rows keyed by alert and key, one delivered row per event, one failure row per key,
 * writes through a transaction kept only when it commits, and every row of an alert removed with
 * it. Extend it with the store under test.
 */
public abstract class AlertStoreContract {
  private static final String POSITION =
      "{\"currentOffset\":1,\"startingOffset\":1,\"timestamp\":5}";

  /** The store under test, empty of this test's alerts. */
  protected abstract AlertStore store();

  /** Runs {@code work} in a fenced transaction of the store's database and commits it. */
  protected abstract <T> T commit(FencedWork<T> work) throws Exception;

  /** The ids of the events the alert delivered. */
  protected abstract List<String> deliveredBy(String alertId);

  /** The alert's failure rows, by key. */
  protected abstract Map<String, AlertStore.Failure> failuresOf(String alertId);

  private final String alertId = UUID.randomUUID().toString();

  @Test
  void aRowWrittenOnItsOwnIsReadBack() {
    store().onTheirOwn().upsert(alertId, LedgerKeys.POSITION, "position", POSITION);

    assertEquals(Map.of(LedgerKeys.POSITION, POSITION), store().onTheirOwn().of(alertId), "rows");
  }

  @Test
  void anInsertLeavesARowAlreadyStoredUnderItsKey() {
    store().onTheirOwn().upsert(alertId, LedgerKeys.COUNTERS, "alertMetrics", "{\"a\":1}");

    store().onTheirOwn().insertIfAbsent(alertId, LedgerKeys.COUNTERS, "alertMetrics", "{\"a\":2}");

    assertEquals("{\"a\":1}", store().onTheirOwn().row(alertId, LedgerKeys.COUNTERS), "the row");
  }

  @Test
  void aReplaceOfARowThatMovedOnWritesNothing() {
    store().onTheirOwn().upsert(alertId, LedgerKeys.COUNTERS, "alertMetrics", "{\"a\":2}");

    store().onTheirOwn().replace(alertId, LedgerKeys.COUNTERS, "{\"a\":3}", "{\"a\":1}");

    assertEquals("{\"a\":2}", store().onTheirOwn().row(alertId, LedgerKeys.COUNTERS), "the row");
  }

  @Test
  void aRowWrittenInACommitThatFailsIsNotStored() {
    assertThrows(
        IllegalStateException.class,
        () ->
            commit(
                tx -> {
                  store().in(tx).upsert(alertId, LedgerKeys.HEALTH, "alertHealth", "{}");
                  throw new IllegalStateException("the position could not be written");
                }));

    assertEquals(Map.of(), store().onTheirOwn().of(alertId), "rows of a failed commit");
  }

  @Test
  void anEventDeliveredTwiceHasOneRow() {
    String eventId = UUID.randomUUID().toString();
    AlertStore.Delivered delivered = new AlertStore.Delivered(eventId, "{}");

    store().onTheirOwn().delivered(alertId, List.of(delivered, delivered), 1L);

    assertEquals(List.of(eventId), deliveredBy(alertId), "delivered rows");
  }

  @Test
  void aFailureKeepsTheLastRowOfItsKey() {
    store()
        .onTheirOwn()
        .failed(
            alertId,
            List.of(
                new AlertStore.Failure("k", "{\"reason\":\"first\"}", "SUBSCRIBER"),
                new AlertStore.Failure("k", "{\"reason\":\"again\"}", "SUBSCRIBER")));

    assertEquals(
        Map.of("k", new AlertStore.Failure("k", "{\"reason\":\"again\"}", "SUBSCRIBER")),
        failuresOf(alertId),
        "failure rows");
  }

  @Test
  void anIdWithALedgerRowIsListedThoughItNamesNoAlert() {
    store().onTheirOwn().upsert(alertId, LedgerKeys.POSITION, "position", POSITION);

    assertTrue(store().idsWithRows().contains(alertId), "ids with rows: " + store().idsWithRows());
  }

  @Test
  void aForgottenAlertHasNoRowsLeft() {
    store().onTheirOwn().upsert(alertId, LedgerKeys.POSITION, "position", POSITION);

    store().forget(UUID.fromString(alertId));

    assertEquals(Map.of(), store().onTheirOwn().of(alertId), "rows after the alert was forgotten");
  }
}
