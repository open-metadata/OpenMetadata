package org.openmetadata.it.tests.alerts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.events.AlertHealth;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.entity.events.EventSubscriptionOffset;
import org.openmetadata.schema.entity.events.SubscriptionDestination;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.events.consumer.ledger.AlertLedger;
import org.openmetadata.service.events.consumer.ledger.AlertRecord;
import org.openmetadata.service.events.consumer.ledger.LedgerKeys;
import org.openmetadata.service.jdbi3.EventSubscriptionDAOs.EventSubscriptionDAO;

/** An alert's rows when it starts, against a real database, because its guarantees are the database's. */
class AlertLedgerIT {

  @Test
  void newRowsInsertOnMySqlAndPostgres() {
    EventSubscription alert = alertWithOneDestination(true);

    AlertRecord.start(alert);

    EventSubscriptionOffset position =
        stored(alert, LedgerKeys.POSITION, EventSubscriptionOffset.class);
    AlertHealth health = stored(alert, LedgerKeys.HEALTH, AlertHealth.class);
    assertNotNull(position.getStartingTimestamp(), "the watermark is written with the position");
    assertEquals(position.getStartingOffset(), position.getCurrentOffset());
    assertTrue(health.getDestinations().isEmpty(), "health holds only what turns report");
  }

  @Test
  void aStartWritesTheWatermark() {
    EventSubscription alert = alertWithOneDestination(true);
    long before = System.currentTimeMillis();
    long latestOffset = Entity.getCollectionDAO().changeEventDAO().getLatestOffset();

    AlertRecord.start(alert);

    AlertLedger ledger = AlertRecord.open(alert).orElseThrow();
    assertTrue(ledger.watermark() >= before, "events older than the alert are never its business");
    assertTrue(
        stored(alert, LedgerKeys.POSITION, EventSubscriptionOffset.class).getCurrentOffset()
            >= latestOffset,
        "and it starts after what was already there");
  }

  @Test
  void startNeverOverwritesAnExistingPosition() {
    EventSubscription alert = alertWithOneDestination(true);
    AlertRecord.start(alert);
    EventSubscriptionOffset moved =
        stored(alert, LedgerKeys.POSITION, EventSubscriptionOffset.class)
            .withCurrentOffset(Long.MAX_VALUE - 1);
    dao()
        .upsertSubscriberExtension(
            alert.getId().toString(),
            LedgerKeys.POSITION,
            "eventSubscriptionOffset",
            JsonUtils.pojoToJson(moved));

    AlertRecord.start(alert);

    assertEquals(
        Long.MAX_VALUE - 1,
        stored(alert, LedgerKeys.POSITION, EventSubscriptionOffset.class).getCurrentOffset());
  }

  private static EventSubscription alertWithOneDestination(boolean enabled) {
    SubscriptionDestination destination =
        new SubscriptionDestination()
            .withId(UUID.randomUUID())
            .withType(SubscriptionDestination.SubscriptionType.WEBHOOK)
            .withCategory(SubscriptionDestination.SubscriptionCategory.EXTERNAL)
            .withEnabled(enabled);
    return new EventSubscription()
        .withId(UUID.randomUUID())
        .withName("ledger-" + UUID.randomUUID())
        .withDestinations(List.of(destination));
  }

  private static <T> T stored(EventSubscription alert, String key, Class<T> type) {
    String json = dao().getSubscriberExtension(alert.getId().toString(), key);
    assertNotNull(json, key);
    return JsonUtils.readValue(json, type);
  }

  private static EventSubscriptionDAO dao() {
    return Entity.getCollectionDAO().eventSubscriptionDAO();
  }
}
