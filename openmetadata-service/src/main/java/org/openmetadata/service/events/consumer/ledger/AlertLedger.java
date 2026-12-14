package org.openmetadata.service.events.consumer.ledger;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.entity.events.AlertHealth;
import org.openmetadata.schema.entity.events.AlertMetrics;
import org.openmetadata.schema.entity.events.DestinationHealth;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.entity.events.EventSubscriptionOffset;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.events.consumer.AlertTelemetry;
import org.openmetadata.service.events.consumer.api.TurnTransaction;

/**
 * The alert's own records of one turn: the counters, the delivered and failure rows and the
 * destinations' health. The turn reports to it while it sends, and it writes once, in the turn's
 * fenced commit with the position the runtime writes, so all of it is written with the position or
 * not at all.
 *
 * <p>Not thread-safe: a turn of one alert runs on one thread.
 */
@Slf4j
public final class AlertLedger {
  private final String alertId;
  private final AlertStore store;
  private final EventSubscriptionOffset position;
  private final AlertHealth health;
  // The health before this turn, which each commit of the turn counts from: a turn that commits
  // several batches is one turn of a failure streak, not one per commit.
  private final Map<String, DestinationHealth> healthBeforeThisTurn;

  private int totalEvents;
  private int successEvents;
  private int failedEvents;
  private final Map<String, DestinationOutcome> outcomeThisTurn = new LinkedHashMap<>();
  private final List<ChangeEvent> delivered = new ArrayList<>();
  private final List<AlertStore.Failure> failures = new ArrayList<>();

  /** The ledger of {@code alert} as its {@code rows} in {@code store} hold it. */
  public AlertLedger(EventSubscription alert, Map<String, String> rows, AlertStore store) {
    this.alertId = alert.getId().toString();
    this.store = store;
    this.position =
        JsonUtils.readValue(rows.get(LedgerKeys.POSITION), EventSubscriptionOffset.class);
    AlertHealth stored = read(rows, LedgerKeys.HEALTH, AlertHealth.class);
    this.health = stored != null ? stored : AlertRecord.initialHealth(System.currentTimeMillis());
    this.healthBeforeThisTurn = new LinkedHashMap<>(health.getDestinations());
  }

  /** The time the alert started from: it sends nothing that happened before. */
  public Long watermark() {
    return position.getStartingTimestamp();
  }

  /** What this turn has reported so far and not yet written. */
  public record Pending(
      int totalEvents, int successEvents, int failedEvents, List<ChangeEvent> delivered) {}

  public Pending pending() {
    return new Pending(totalEvents, successEvents, failedEvents, List.copyOf(delivered));
  }

  public Map<String, DestinationHealth> health() {
    return health.getDestinations();
  }

  public void eventsRead(int count) {
    totalEvents += count;
  }

  public void channelOutcomes(int succeeded, int failed) {
    successEvents += succeeded;
    failedEvents += failed;
    AlertTelemetry.channelOutcomes(succeeded, failed);
  }

  public void delivered(ChangeEvent event) {
    delivered.add(event);
  }

  /** Written at commit with the other rows, so a turn that outlives its alert leaves nothing. */
  public void failure(String key, String json, String source) {
    failures.add(new AlertStore.Failure(key, json, source));
  }

  /** A delivery a consumer made on its own, with no change event behind it. */
  public void selfReportedDelivery(int succeeded, int failed) {
    totalEvents += succeeded + failed;
    channelOutcomes(succeeded, failed);
  }

  /** What the turn came to for a destination, summed by the turn, which reports each once. */
  public void destinationOutcome(UUID destinationId, DestinationOutcome outcome) {
    outcomeThisTurn.put(destinationId.toString(), outcome);
  }

  private boolean addToCounters(AlertStore.Rows rows) {
    String stored = rows.row(alertId, LedgerKeys.COUNTERS);
    AlertMetrics before = AlertRecord.countersIn(stored);
    String after =
        JsonUtils.pojoToJson(
            new AlertMetrics()
                .withTotalEvents(before.getTotalEvents() + totalEvents)
                .withSuccessEvents(before.getSuccessEvents() + successEvents)
                .withFailedEvents(before.getFailedEvents() + failedEvents)
                .withTimestamp(System.currentTimeMillis()));
    return stored == null
        ? rows.insertIfAbsent(alertId, LedgerKeys.COUNTERS, LedgerKeys.COUNTERS_SCHEMA, after)
        : rows.replace(alertId, LedgerKeys.COUNTERS, after, stored);
  }

  private void attempt(String what, Runnable write) {
    try {
      write.run();
    } catch (RuntimeException e) {
      LOG.error("Alert {} could not record its {}", alertId, what, e);
      AlertTelemetry.absorbed(AlertTelemetry.DIAGNOSTIC_WRITE_FAILED);
    }
  }

  private void writeDelivered(AlertStore.Rows rows) {
    if (!delivered.isEmpty()) {
      rows.delivered(
          alertId,
          delivered.stream()
              .map(e -> new AlertStore.Delivered(e.getId().toString(), JsonUtils.pojoToJson(e)))
              .toList(),
          System.currentTimeMillis());
    }
  }

  private void writeFailures(AlertStore.Rows rows) {
    if (!failures.isEmpty()) {
      rows.failed(alertId, List.copyOf(failures));
    }
  }

  private void writeHealth(AlertStore.Rows rows) {
    if (!outcomeThisTurn.isEmpty()) {
      outcomeThisTurn.forEach(
          (destinationId, outcome) ->
              health
                  .getDestinations()
                  .put(
                      destinationId,
                      HealthStreak.after(healthBeforeThisTurn.get(destinationId), outcome)));
      health.withTimestamp(System.currentTimeMillis());
      rows.upsert(
          alertId, LedgerKeys.HEALTH, LedgerKeys.HEALTH_SCHEMA, JsonUtils.pojoToJson(health));
    }
  }

  /** Writes the turn's records through its fenced transaction, with the runtime's position. */
  public void write(TurnTransaction tx) {
    AlertStore.Rows fenced = store.in(tx);
    if (totalEvents + successEvents + failedEvents > 0 && !addToCounters(fenced)) {
      throw new IllegalStateException(
          "Alert " + alertId + " counters moved inside a fenced commit");
    }
    writeDelivered(fenced);
    writeFailures(fenced);
    writeHealth(fenced);
    forgetWhatWasWritten();
  }

  /**
   * After a turn lost its lease: its sends happened, so their delivered and failure rows are written
   * anyway; the counters and health belong to whoever holds the alert now.
   */
  public void writeAfterLostLease() {
    attempt("delivered rows", () -> writeDelivered(store.onTheirOwn()));
    attempt("failure rows", () -> writeFailures(store.onTheirOwn()));
    forgetWhatWasWritten();
  }

  private void forgetWhatWasWritten() {
    totalEvents = 0;
    successEvents = 0;
    failedEvents = 0;
    outcomeThisTurn.clear();
    delivered.clear();
    failures.clear();
  }

  private static <T> T read(Map<String, String> rows, String key, Class<T> type) {
    String json = rows.get(key);
    return json == null ? null : JsonUtils.readValue(json, type);
  }
}
