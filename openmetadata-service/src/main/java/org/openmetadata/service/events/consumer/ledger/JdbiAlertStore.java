package org.openmetadata.service.events.consumer.ledger;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.openmetadata.service.Entity;
import org.openmetadata.service.events.consumer.AlertRows;
import org.openmetadata.service.events.consumer.api.TurnTransaction;
import org.openmetadata.service.jdbi3.EventSubscriptionDAOs.EventSubscriptionDAO;
import org.openmetadata.service.jdbi3.EventSubscriptionDAOs.EventSubscriptionDAO.FailedEventRow;
import org.openmetadata.service.jdbi3.EventSubscriptionDAOs.EventSubscriptionDAO.SubscriberExtension;

/**
 * {@link AlertStore} in the alert tables, through the alert data access object: the rows in
 * {@code change_event_consumers}, the delivered events in {@code successful_sent_change_events} and
 * the failures in {@code consumers_dlq}. It runs no statement of its own.
 */
public final class JdbiAlertStore implements AlertStore {

  @Override
  public Rows in(TurnTransaction tx) {
    return new DaoRows(tx.attach(EventSubscriptionDAO.class));
  }

  @Override
  public Rows onTheirOwn() {
    return new DaoRows(dao());
  }

  @Override
  public long databaseTimeMillis() {
    return dao().databaseTimeMillis();
  }

  @Override
  public List<String> alertIds() {
    return dao().listAllIds();
  }

  @Override
  public List<String> idsWithRows() {
    return dao().listIdsHavingExtensions(LedgerKeys.all());
  }

  @Override
  public boolean alertExists(UUID alertId) {
    return AlertRows.readOrNull(alertId) != null;
  }

  @Override
  public void forget(UUID alertId) {
    AlertRecord.forget(alertId);
  }

  private static EventSubscriptionDAO dao() {
    return Entity.getCollectionDAO().eventSubscriptionDAO();
  }

  private record DaoRows(EventSubscriptionDAO dao) implements Rows {
    @Override
    public Map<String, String> of(String alertId) {
      Map<String, String> rows = new LinkedHashMap<>();
      for (SubscriberExtension row : dao.listSubscriberExtensions(alertId)) {
        rows.put(row.extension(), row.json());
      }
      return rows;
    }

    @Override
    public String row(String alertId, String key) {
      return dao.getSubscriberExtension(alertId, key);
    }

    @Override
    public boolean insertIfAbsent(String alertId, String key, String schema, String json) {
      return dao.insertSubscriberExtensionIfAbsent(alertId, key, schema, json) == 1;
    }

    @Override
    public boolean replace(String alertId, String key, String json, String expected) {
      return dao.compareAndSetSubscriberExtension(alertId, key, json, expected) == 1;
    }

    @Override
    public void upsert(String alertId, String key, String schema, String json) {
      dao.upsertSubscriberExtension(alertId, key, schema, json);
    }

    @Override
    public void delivered(String alertId, List<Delivered> events, long at) {
      dao.batchUpsertSuccessfulChangeEvents(
          events.stream().map(Delivered::eventId).toList(),
          events.stream().map(event -> alertId).toList(),
          events.stream().map(Delivered::json).toList(),
          events.stream().map(event -> at).toList());
    }

    @Override
    public void failed(String alertId, List<Failure> failures) {
      dao.batchUpsertFailedEvents(
          alertId,
          failures.stream()
              .map(failure -> new FailedEventRow(failure.key(), failure.json(), failure.source()))
              .toList());
    }
  }
}
