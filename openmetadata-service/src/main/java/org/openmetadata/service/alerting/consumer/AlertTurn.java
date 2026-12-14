package org.openmetadata.service.alerting.consumer;

import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.service.alerting.channel.ChannelDelivery;

/**
 * What a consumer of an alert is given for one turn: the alert as stored when the turn started, its
 * channels, where it records what it did, and whether it still holds the alert.
 */
public interface AlertTurn {
  EventSubscription alert();

  /** The alert's channels for this turn. */
  ChannelDelivery channels();

  /** Counts deliveries a consumer made of its own work. */
  void recordDelivery(int succeeded, int failed);

  /** Records a delivery failure with no change event behind it; the newest one is kept. */
  void recordFailure(String reason);

  /** False once another server may run the alert: make no further send. */
  boolean held();
}
