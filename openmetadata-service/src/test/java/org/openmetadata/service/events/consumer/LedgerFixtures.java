package org.openmetadata.service.events.consumer;

import java.util.Map;
import java.util.UUID;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.service.events.consumer.ledger.AlertLedger;
import org.openmetadata.service.events.consumer.ledger.AlertStore;
import org.openmetadata.service.events.consumer.ledger.InMemoryAlertStore;
import org.openmetadata.service.events.consumer.ledger.LedgerKeys;

/** Ledgers for unit tests: opened from rows held in memory, so no database is needed to open. */
public final class LedgerFixtures {
  public static final String POSITION_JSON =
      "{\"currentOffset\":7,\"startingOffset\":7,\"timestamp\":1}";

  private LedgerFixtures() {}

  /** A ledger of a new alert over a store of its own, for a test that reads none of its rows. */
  public static AlertLedger fresh() {
    return fresh(UUID.randomUUID());
  }

  /** A ledger of the alert over a store of its own, for a test that reads none of its rows. */
  public static AlertLedger fresh(UUID alertId) {
    return fresh(alertId, new InMemoryAlertStore());
  }

  /** A ledger of the alert that writes its rows to {@code store}. */
  public static AlertLedger fresh(UUID alertId, AlertStore store) {
    EventSubscription alert = new EventSubscription().withId(alertId);
    return new AlertLedger(alert, Map.of(LedgerKeys.POSITION, POSITION_JSON), store);
  }
}
