package org.openmetadata.service.events.consumer.ledger;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.openmetadata.service.events.consumer.api.TurnTransaction;

/**
 * Where an alert keeps what its turns leave: rows by alert id and key, the events it delivered and
 * the events that failed. A turn writes them through its fenced transaction, so they are written
 * with its position or not at all; a turn that lost its lease writes its delivered and failure
 * rows on their own. The reconciler reads which alerts and rows exist, and removes the rows of an
 * alert that is gone.
 */
public interface AlertStore {
  /** The rows as the fenced transaction {@code tx} reads and writes them. */
  Rows in(TurnTransaction tx);

  /** The rows outside any turn's transaction: each write commits on its own. */
  Rows onTheirOwn();

  /** The database's clock, which every server reads the same. */
  long databaseTimeMillis();

  /** The id of every stored alert, as stored. */
  List<String> alertIds();

  /** Every id with rows under the ledger's keys, as stored, including any that names no alert. */
  List<String> idsWithRows();

  /** Whether the alert's own row is stored. */
  boolean alertExists(UUID alertId);

  /** Removes every row of an alert that is gone: its claim first, so no turn of it can commit. */
  void forget(UUID alertId);

  /** An event the alert delivered, as its row stores it. */
  record Delivered(String eventId, String json) {}

  /** A failure row of the alert: its key within the alert, the failure, and the side it is on. */
  record Failure(String key, String json, String source) {}

  /** An alert's rows, as one transaction sees them or on their own. */
  interface Rows {
    /** Every row of the alert, by key. */
    Map<String, String> of(String alertId);

    /** The alert's row under {@code key}, or null when there is none. */
    String row(String alertId, String key);

    /** Writes the row unless one is stored under its key; false when one was. */
    boolean insertIfAbsent(String alertId, String key, String schema, String json);

    /** Replaces the row while it still holds {@code expected}; false when it does not. */
    boolean replace(String alertId, String key, String json, String expected);

    /** Writes the row, replacing any stored under its key. */
    void upsert(String alertId, String key, String schema, String json);

    /** Records the events as delivered at {@code at}, one row per event, the last of each. */
    void delivered(String alertId, List<Delivered> events, long at);

    /** Records the failures, one row per key, the last of each. */
    void failed(String alertId, List<Failure> failures);
  }
}
