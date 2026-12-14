package org.openmetadata.service.events.consumer.ledger;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import org.openmetadata.service.events.consumer.api.TurnTransaction;
import org.openmetadata.service.events.consumer.runtime.fake.InMemoryTurnTransaction;

/**
 * {@link AlertStore} in memory. Writes through a turn's transaction are staged in the fake
 * transaction and applied with its commit, so a work that throws leaves none of them; writes on
 * their own apply at once. Upserts keep one row per key, the last, as the tables' keys do.
 */
public final class InMemoryAlertStore implements AlertStore {
  private final LongSupplier databaseClock;
  private final Set<String> alerts = new LinkedHashSet<>();
  private final Map<String, Map<String, String>> rows = new LinkedHashMap<>();
  private final Map<String, Map<String, String>> delivered = new LinkedHashMap<>();
  private final Map<String, Map<String, Failure>> failures = new LinkedHashMap<>();

  /** A store whose database reads its time from {@code databaseClock}. */
  public InMemoryAlertStore(LongSupplier databaseClock) {
    this.databaseClock = databaseClock;
  }

  public InMemoryAlertStore() {
    this(() -> 0L);
  }

  /** Stores an alert's own row, under its id as stored, which may name no alert. */
  public synchronized void storeAlert(String id) {
    alerts.add(id);
  }

  /** Stores one of an alert's rows, as an earlier turn or an older release left it. */
  public synchronized void storeRow(String alertId, String key, String json) {
    rows.computeIfAbsent(alertId, id -> new LinkedHashMap<>()).put(key, json);
  }

  /** The alert's rows, by key. */
  public synchronized Map<String, String> rowsOf(String alertId) {
    return Map.copyOf(rows.getOrDefault(alertId, Map.of()));
  }

  /** The ids of the events the alert delivered, in the order they were first written. */
  public synchronized List<String> deliveredBy(String alertId) {
    return List.copyOf(delivered.getOrDefault(alertId, Map.of()).keySet());
  }

  /** The alert's failure rows, by key. */
  public synchronized Map<String, Failure> failuresOf(String alertId) {
    return Map.copyOf(failures.getOrDefault(alertId, Map.of()));
  }

  @Override
  public Rows in(TurnTransaction tx) {
    InMemoryTurnTransaction fenced = InMemoryTurnTransaction.of(tx);
    return new StoreRows(write -> fenced.stage(() -> apply(write)));
  }

  @Override
  public Rows onTheirOwn() {
    return new StoreRows(this::apply);
  }

  @Override
  public long databaseTimeMillis() {
    return databaseClock.getAsLong();
  }

  @Override
  public synchronized List<String> alertIds() {
    return List.copyOf(alerts);
  }

  @Override
  public synchronized List<String> idsWithRows() {
    return rows.entrySet().stream()
        .filter(alert -> alert.getValue().keySet().stream().anyMatch(LedgerKeys.all()::contains))
        .map(Map.Entry::getKey)
        .toList();
  }

  @Override
  public synchronized boolean alertExists(UUID alertId) {
    return alerts.contains(alertId.toString());
  }

  @Override
  public synchronized void forget(UUID alertId) {
    String id = alertId.toString();
    rows.remove(id);
    delivered.remove(id);
    failures.remove(id);
  }

  private synchronized void apply(Runnable write) {
    write.run();
  }

  private synchronized String read(String alertId, String key) {
    return rows.getOrDefault(alertId, Map.of()).get(key);
  }

  /** The alert's rows, writing through {@code writes}: staged in a transaction, or at once. */
  private final class StoreRows implements Rows {
    private final Consumer<Runnable> writes;

    private StoreRows(Consumer<Runnable> writes) {
      this.writes = writes;
    }

    @Override
    public Map<String, String> of(String alertId) {
      return rowsOf(alertId);
    }

    @Override
    public String row(String alertId, String key) {
      return read(alertId, key);
    }

    @Override
    public boolean insertIfAbsent(String alertId, String key, String schema, String json) {
      boolean absent = read(alertId, key) == null;
      if (absent) {
        writes.accept(() -> storeRow(alertId, key, json));
      }
      return absent;
    }

    @Override
    public boolean replace(String alertId, String key, String json, String expected) {
      boolean holdsExpected = expected.equals(read(alertId, key));
      if (holdsExpected) {
        writes.accept(() -> storeRow(alertId, key, json));
      }
      return holdsExpected;
    }

    @Override
    public void upsert(String alertId, String key, String schema, String json) {
      writes.accept(() -> storeRow(alertId, key, json));
    }

    @Override
    public void delivered(String alertId, List<Delivered> events, long at) {
      List<Delivered> written = new ArrayList<>(events);
      writes.accept(
          () ->
              written.forEach(
                  event ->
                      delivered
                          .computeIfAbsent(alertId, id -> new LinkedHashMap<>())
                          .put(event.eventId(), event.json())));
    }

    @Override
    public void failed(String alertId, List<Failure> written) {
      List<Failure> copy = new ArrayList<>(written);
      writes.accept(
          () ->
              copy.forEach(
                  failure ->
                      failures
                          .computeIfAbsent(alertId, id -> new LinkedHashMap<>())
                          .put(failure.key(), failure)));
    }
  }
}
