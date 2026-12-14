package org.openmetadata.service.alerting;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.openmetadata.service.events.consumer.ledger.InMemoryAlertStore;
import org.openmetadata.service.events.consumer.ledger.LedgerKeys;

/** A scheduled round can fail in any way without the reconciler going quiet. */
class AlertReconcilerTest {
  private static final long NOW = 1_800_000_000_000L;
  private static final long AN_HOUR_AGO = NOW - 3_600_000L;

  private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
  private final ReconcilerMetrics metrics = new ReconcilerMetrics(registry, () -> NOW);

  // An executor never runs a periodic task again once it throws.
  @Test
  void anErrorNeitherEscapesNorStopsTheLoop() {
    AlertReconciler reconciler =
        new AlertReconciler(
            new InMemoryAlertStore(
                () -> {
                  throw new StackOverflowError();
                }),
            metrics);

    reconciler.runScheduledRound();
    reconciler.runScheduledRound();

    assertEquals(2.0, failedRounds(), "failed rounds counted");
  }

  @Test
  void aRoundCutShortByStopIsNotAFailure() {
    AlertReconciler reconciler =
        new AlertReconciler(
            new InMemoryAlertStore(
                () -> {
                  throw new IllegalStateException("the executor was shut down");
                }),
            metrics);
    reconciler.stop();

    reconciler.runScheduledRound();

    assertEquals(0.0, failedRounds(), "failed rounds counted");
  }

  // No alert row: the alert was deleted, and only its ledger rows are left.
  @Test
  void rowsLeftByADeletedAlertAreRemovedOnceTheyAreOld() {
    InMemoryAlertStore store = new InMemoryAlertStore(() -> NOW);
    UUID deleted = leftBehind(store, AN_HOUR_AGO);

    new AlertReconciler(store, metrics).reconcile();

    assertEquals(Map.of(), store.rowsOf(deleted.toString()), "rows of the deleted alert");
  }

  // A create another server has not finished may look like rows without an alert for a moment.
  @Test
  void rowsWrittenAMomentAgoAreSpared() {
    InMemoryAlertStore store = new InMemoryAlertStore(() -> NOW);
    UUID young = leftBehind(store, NOW);

    new AlertReconciler(store, metrics).reconcile();

    assertEquals(
        Map.of(LedgerKeys.POSITION, positionAt(NOW)),
        store.rowsOf(young.toString()),
        "rows written a moment ago");
  }

  @Test
  void rowsOfAnAlertThatExistsAreKept() {
    InMemoryAlertStore store = new InMemoryAlertStore(() -> NOW);
    UUID alive = leftBehind(store, AN_HOUR_AGO);
    store.storeAlert(alive.toString());

    new AlertReconciler(store, metrics).reconcile();

    assertEquals(
        Map.of(LedgerKeys.POSITION, positionAt(AN_HOUR_AGO)),
        store.rowsOf(alive.toString()),
        "rows of a stored alert");
  }

  @Test
  void aRoundCountsWhatItRepaired() {
    InMemoryAlertStore store = new InMemoryAlertStore(() -> NOW);
    leftBehind(store, AN_HOUR_AGO);
    leftBehind(store, NOW);

    ReconcileRound round = new AlertReconciler(store, metrics).reconcile();

    assertEquals(1, round.repaired(), "repairs this round");
  }

  @Test
  void aKeyThatNamesNoAlertIsReportedByTheStoreItWasReadFrom() {
    InMemoryAlertStore store = new InMemoryAlertStore(() -> NOW);
    store.storeRow("stray", LedgerKeys.POSITION, positionAt(AN_HOUR_AGO));

    ReconcileRound round = new AlertReconciler(store, metrics).reconcile();

    assertEquals(
        Map.of(ReconcileRound.ALERTS, List.of(), ReconcileRound.LEDGER, List.of("stray")),
        round.foreignKeys(),
        "keys that name no alert, by store");
  }

  @Test
  void theCanonicalTextOfAnIdNamesAnAlert() {
    UUID alertId = UUID.randomUUID();

    assertEquals(Optional.of(alertId), AlertReconciler.alertIdOf(alertId.toString()));
  }

  @ParameterizedTest(name = "\"{0}\"")
  @MethodSource("keysThatNameNoAlert")
  @NullSource
  void anyOtherTextNamesNoAlert(String key) {
    assertEquals(Optional.empty(), AlertReconciler.alertIdOf(key), key + " names no alert");
  }

  static Stream<String> keysThatNameNoAlert() {
    String canonical = "0b6f1c9e-3a7d-4f2b-9c1e-5d8a2b7c4e10";
    return Stream.of(canonical.toUpperCase(Locale.ROOT), " " + canonical, "1-2-3-4-5", "stray", "");
  }

  @Test
  void aKeyInALogLineCannotStartALine() {
    assertEquals("stray?line", AlertReconciler.printable("stray\nline"));
  }

  @Test
  void aKeyInALogLineIsCutToSixtyFourCharacters() {
    assertEquals("x".repeat(64) + "...", AlertReconciler.printable("x".repeat(190)));
  }

  // The position row of an alert whose own row is gone, written at {@code writtenAt}.
  private static UUID leftBehind(InMemoryAlertStore store, long writtenAt) {
    UUID alertId = UUID.randomUUID();
    store.storeRow(alertId.toString(), LedgerKeys.POSITION, positionAt(writtenAt));
    return alertId;
  }

  private static String positionAt(long writtenAt) {
    return "{\"currentOffset\":1,\"startingOffset\":1,\"timestamp\":" + writtenAt + "}";
  }

  private double failedRounds() {
    return registry
        .get(ReconcilerMetrics.ROUNDS)
        .tag("outcome", ReconcilerMetrics.FAILED)
        .counter()
        .count();
  }
}
