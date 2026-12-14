package org.openmetadata.service.alerting;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.TimeGauge;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/**
 * What the reconciler reports about its rounds. Every series exists from the start, so a round that
 * fails or never comes is visible: the last finished round's time stops moving. A gauge holds only
 * a weak reference to what it reads, so the reconciler keeps this object for as long as it runs.
 */
final class ReconcilerMetrics {
  static final String ROUNDS = "alert_reconciler_rounds";
  static final String LAST_FINISHED = "alert_reconciler_last_finished_round_timestamp";
  static final String FOREIGN_KEYS = "alert_reconciler_foreign_keys";
  static final String REPAIRS = "alert_reconciler_repairs";
  static final String FAILED = "failed";

  private final MeterRegistry registry;
  private final LongSupplier millis;
  private final AtomicLong lastFinishedAt;
  private final Map<String, AtomicInteger> foreign = new LinkedHashMap<>();

  /** Series in {@code registry}, with times read from {@code millis}, the epoch milliseconds now. */
  ReconcilerMetrics(MeterRegistry registry, LongSupplier millis) {
    this.registry = registry;
    this.millis = millis;
    this.lastFinishedAt = new AtomicLong(millis.getAsLong());
    TimeGauge.builder(LAST_FINISHED, lastFinishedAt, TimeUnit.MILLISECONDS, AtomicLong::get)
        .register(registry);
    for (String store : ReconcileRound.STORES) {
      AtomicInteger count = new AtomicInteger();
      foreign.put(store, count);
      Gauge.builder(FOREIGN_KEYS, count, AtomicInteger::get).tag("store", store).register(registry);
    }
    for (ReconcileRound.Outcome outcome : ReconcileRound.Outcome.values()) {
      rounds(outcome.tag());
    }
    rounds(FAILED);
  }

  /** The reconciler started: no round is late before its first one could have finished. */
  void started() {
    lastFinishedAt.set(millis.getAsLong());
  }

  void finished(ReconcileRound round) {
    rounds(round.outcome().tag()).increment();
    lastFinishedAt.set(millis.getAsLong());
    round.foreignKeys().forEach((store, keys) -> foreign.get(store).set(keys.size()));
  }

  void failed() {
    rounds(FAILED).increment();
  }

  void repaired(String reason) {
    registry.counter(REPAIRS, "reason", reason).increment();
  }

  private Counter rounds(String outcome) {
    return registry.counter(ROUNDS, "outcome", outcome);
  }
}
