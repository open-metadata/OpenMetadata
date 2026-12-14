package org.openmetadata.service.alerting;

import com.google.common.annotations.VisibleForTesting;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.entity.events.EventSubscriptionOffset;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.events.consumer.ledger.AlertStore;
import org.openmetadata.service.events.consumer.ledger.LedgerKeys;
import org.openmetadata.service.util.PerRequestContextCleaner;

/**
 * Removes the rows a deleted alert left behind when its delete could not: a delete path that
 * skipped the cleanup, or rows written by an older release. It runs inside each server on its own
 * thread. Every repair is idempotent and counted: a reconciler that repairs the same thing every
 * round is hiding a fault somewhere else.
 *
 * <p>It acts only on keys that name an alert. Any other key in the stores it reads is reported and
 * left alone, and one it cannot read never costs the rest of the round. Every round is counted by
 * outcome, so a round that fails, or stops coming, is visible.
 */
@Slf4j
public final class AlertReconciler {

  static final long PERIOD_SECONDS = 600;
  // A row younger than this may belong to a create another server has not finished.
  static final long ORPHAN_MIN_AGE_MS = TimeUnit.MINUTES.toMillis(5);
  private static final int KEYS_SHOWN_PER_STORE = 20;
  private static final int PRINTABLE_LENGTH = 64;

  private final AlertStore store;
  private final ReconcilerMetrics metrics;
  // Only touched inside a round, and rounds hold this object's lock.
  private int repairsThisRound;
  private int failuresThisRound;
  private final ScheduledExecutorService executor =
      Executors.newSingleThreadScheduledExecutor(
          runnable -> {
            Thread thread = new Thread(runnable, "alert-reconciler");
            thread.setDaemon(true);
            return thread;
          });

  AlertReconciler(AlertStore store, ReconcilerMetrics metrics) {
    this.store = store;
    this.metrics = metrics;
  }

  // Each server starts at a random offset, so a cluster does not reconcile in step.
  public void start() {
    metrics.started();
    long firstRun = ThreadLocalRandom.current().nextLong(PERIOD_SECONDS);
    executor.scheduleWithFixedDelay(
        this::runScheduledRound, firstRun, PERIOD_SECONDS, TimeUnit.SECONDS);
  }

  public void stop() {
    executor.shutdownNow();
  }

  // An executor never runs a periodic task again once it throws, so nothing may leave a round.
  void runScheduledRound() {
    try {
      reconcileOnCleanThread();
    } catch (Throwable failure) { // NOSONAR: see above
      roundFailed(failure);
    }
  }

  private void reconcileOnCleanThread() {
    PerRequestContextCleaner.clear();
    try {
      reconcile();
    } finally {
      PerRequestContextCleaner.clear();
    }
  }

  // A round cut short by stop() is not a failure of the reconciler.
  private void roundFailed(Throwable failure) {
    if (!executor.isShutdown()) {
      metrics.failed();
      LOG.warn("Alert reconcile round failed", failure);
    }
  }

  public synchronized ReconcileRound reconcile() {
    long now = store.databaseTimeMillis();
    Inventory inventory = inventory();
    repairsThisRound = 0;
    failuresThisRound = 0;
    for (UUID id : inventory.ids) {
      reconcileQuietly(id, now);
    }
    ReconcileRound round = inventory.round(repairsThisRound, failuresThisRound);
    metrics.finished(round);
    logRound(round);
    return round;
  }

  private Inventory inventory() {
    Inventory inventory = new Inventory();
    store.alertIds().forEach(id -> inventory.add(ReconcileRound.ALERTS, id, alertIdOf(id)));
    store.idsWithRows().forEach(id -> inventory.add(ReconcileRound.LEDGER, id, alertIdOf(id)));
    return inventory;
  }

  // One alert that cannot be repaired must not cost the rest of the round.
  private void reconcileQuietly(UUID id, long now) {
    try {
      reconcileOne(id, now);
    } catch (RuntimeException e) {
      failuresThisRound++;
      LOG.warn("Alert {} not reconciled this round", id, e);
    }
  }

  private void reconcileOne(UUID id, long now) {
    // Read right before acting: a race with a create is then harmless.
    boolean leftover =
        !store.alertExists(id) && leftBehind(store.onTheirOwn().of(id.toString()), now);
    if (leftover) {
      store.forget(id);
      count("rows without an alert");
    }
  }

  // Rows under the ledger's keys, old enough that no create still on its way can own them.
  private static boolean leftBehind(Map<String, String> rows, long now) {
    boolean any = rows.keySet().stream().anyMatch(LedgerKeys.all()::contains);
    String position = rows.get(LedgerKeys.POSITION);
    Long writtenAt =
        position == null
            ? null
            : JsonUtils.readValue(position, EventSubscriptionOffset.class).getTimestamp();
    return any && now - (writtenAt == null ? 0L : writtenAt) > ORPHAN_MIN_AGE_MS;
  }

  // An alert's id as a key stores it; any other key names no alert.
  @VisibleForTesting
  static Optional<UUID> alertIdOf(String key) {
    Optional<UUID> id = Optional.empty();
    try {
      UUID parsed = UUID.fromString(String.valueOf(key));
      id = parsed.toString().equals(key) ? Optional.of(parsed) : Optional.empty();
    } catch (IllegalArgumentException notAnId) {
      LOG.debug("Key {} names no alert", key);
    }
    return id;
  }

  private void count(String reason) {
    repairsThisRound++;
    LOG.info("Alert reconciler repaired: {}", reason);
    metrics.repaired(reason);
  }

  private static void logRound(ReconcileRound round) {
    if (round.outcome() == ReconcileRound.Outcome.COMPLETED && round.foreignKeyCount() == 0) {
      LOG.info(
          "Alert reconcile completed: {} alerts, {} repaired", round.alerts(), round.repaired());
    } else {
      LOG.warn(
          "Alert reconcile {}: {} alerts, {} repaired, {} not reconciled; keys that name no alert,"
              + " left alone: {}",
          round.outcome().tag(),
          round.alerts(),
          round.repaired(),
          round.failed(),
          shown(round.foreignKeys()));
    }
  }

  private static String shown(Map<String, List<String>> foreignKeys) {
    return foreignKeys.entrySet().stream()
        .map(store -> store.getKey() + " " + store.getValue().size() + listed(store.getValue()))
        .collect(Collectors.joining(", "));
  }

  private static String listed(List<String> keys) {
    return keys.isEmpty()
        ? ""
        : keys.stream()
            .limit(KEYS_SHOWN_PER_STORE)
            .map(AlertReconciler::printable)
            .collect(Collectors.joining(", ", " [", "]"));
  }

  // A key as it is logged: what a store holds may be anything, so it is cut and kept to one line.
  @VisibleForTesting
  static String printable(String key) {
    String bounded =
        key.length() > PRINTABLE_LENGTH ? key.substring(0, PRINTABLE_LENGTH) + "..." : key;
    return bounded.replaceAll("\\p{Cntrl}", "?");
  }

  /** The alert ids a round works through, and the keys it read that name no alert. */
  private static final class Inventory {
    private final Set<UUID> ids = new LinkedHashSet<>();
    private final Map<String, List<String>> foreign = new LinkedHashMap<>();

    Inventory() {
      ReconcileRound.STORES.forEach(store -> foreign.put(store, new ArrayList<>()));
    }

    void add(String store, String key, Optional<UUID> alertId) {
      alertId.ifPresentOrElse(ids::add, () -> foreign.get(store).add(key));
    }

    ReconcileRound round(int repaired, int failed) {
      ReconcileRound.Outcome outcome =
          failed == 0 ? ReconcileRound.Outcome.COMPLETED : ReconcileRound.Outcome.PARTIAL;
      return new ReconcileRound(outcome, ids.size(), repaired, failed, foreign);
    }
  }
}
