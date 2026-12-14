package org.openmetadata.service.alerting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** A round that fails or never comes shows in the reconciler's series. */
class ReconcilerMetricsTest {
  private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
  private final AtomicLong now = new AtomicLong(1_000L);
  private final ReconcilerMetrics metrics = new ReconcilerMetrics(registry, now::get);

  // An alert rule on a series that does not exist yet never fires.
  @ParameterizedTest(name = "outcome {0}")
  @ValueSource(strings = {"completed", "partial", "failed"})
  void everyRoundOutcomeSeriesExistsBeforeTheFirstRound(String outcome) {
    assertNotNull(
        registry.find(ReconcilerMetrics.ROUNDS).tag("outcome", outcome).counter(),
        "no rounds series for outcome " + outcome);
  }

  @ParameterizedTest(name = "store {0}")
  @ValueSource(strings = {"alerts", "ledger"})
  void everyStoresForeignKeySeriesExistsBeforeTheFirstRound(String store) {
    assertNotNull(
        registry.find(ReconcilerMetrics.FOREIGN_KEYS).tag("store", store).gauge(),
        "no foreign keys series for store " + store);
  }

  @Test
  void theLastFinishedSeriesExistsBeforeTheFirstRound() {
    assertNotNull(
        registry.find(ReconcilerMetrics.LAST_FINISHED).timeGauge(), "no last finished series");
  }

  @Test
  void aFailedRoundLeavesTheLastFinishedTime() {
    now.set(5_000L);

    metrics.failed();

    assertEquals(1_000.0, lastFinishedMs(), "the last finished round's time");
  }

  // One alert that cannot be repaired is not a dead loop.
  @Test
  void aPartialRoundMovesTheLastFinishedTime() {
    now.set(5_000L);

    metrics.finished(round(ReconcileRound.Outcome.PARTIAL, List.of()));

    assertEquals(5_000.0, lastFinishedMs(), "the last finished round's time");
  }

  @ParameterizedTest(name = "store {0}: {1}")
  @CsvSource({"ledger, 1.0", "alerts, 0.0"})
  void aFinishedRoundReportsTheKeysThatNameNoAlertByStore(String store, double keys) {
    metrics.finished(round(ReconcileRound.Outcome.COMPLETED, List.of("stray")));

    assertEquals(
        keys,
        registry.get(ReconcilerMetrics.FOREIGN_KEYS).tag("store", store).gauge().value(),
        "keys that name no alert in " + store);
  }

  private static ReconcileRound round(ReconcileRound.Outcome outcome, List<String> foreignRows) {
    return new ReconcileRound(
        outcome,
        1,
        0,
        0,
        Map.of(ReconcileRound.ALERTS, List.of(), ReconcileRound.LEDGER, foreignRows));
  }

  private double lastFinishedMs() {
    return registry.get(ReconcilerMetrics.LAST_FINISHED).timeGauge().value(TimeUnit.MILLISECONDS);
  }
}
