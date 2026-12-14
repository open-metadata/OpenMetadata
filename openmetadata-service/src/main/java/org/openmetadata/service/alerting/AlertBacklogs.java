package org.openmetadata.service.alerting;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.alerting.consumer.AlertConsumerFactories;
import org.openmetadata.service.events.consumer.ledger.AlertProgress;
import org.openmetadata.service.events.consumer.ledger.AlertRecord;

/**
 * The backlogs an upgrade should look at before alerts move to the consumer runtime: an enabled
 * alert there delivers every change it has not read as fast as its destinations take them, so one
 * far behind would send its whole backlog at once. Skipping a backlog moves the alert to the
 * newest change, as editing it to skip does.
 */
public final class AlertBacklogs {
  /** The backlog above which an alert is listed unless the operator says otherwise. */
  public static final long DEFAULT_THRESHOLD = 10_000;

  /** An enabled alert and how many change events it has not read. */
  public record Backlog(UUID alertId, String name, long unread) {}

  private AlertBacklogs() {}

  /** Every enabled alert with more than {@code threshold} unread change events, largest first. */
  public static List<Backlog> above(long threshold) {
    List<Backlog> backlogs = new ArrayList<>();
    for (String json :
        Entity.getCollectionDAO().eventSubscriptionDAO().listAllEventsSubscriptions()) {
      EventSubscription alert = JsonUtils.readValue(json, EventSubscription.class);
      long unread =
          Boolean.FALSE.equals(alert.getEnabled())
              ? 0
              : AlertProgress.of(alert, AlertConsumerFactories.readsChangeEvents(alert)).unread();
      if (unread > threshold) {
        backlogs.add(new Backlog(alert.getId(), alert.getName(), unread));
      }
    }
    backlogs.sort(Comparator.comparingLong(Backlog::unread).reversed());
    return backlogs;
  }

  /** Moves each listed alert to the newest change event, so it starts from now. */
  public static void skip(List<Backlog> backlogs) {
    backlogs.forEach(backlog -> AlertRecord.skipBacklog(backlog.alertId()));
  }
}
