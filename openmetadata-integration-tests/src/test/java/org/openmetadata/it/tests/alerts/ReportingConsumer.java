package org.openmetadata.it.tests.alerts;

import java.time.Duration;
import java.time.Instant;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.service.alerting.consumer.AlertConsumerFactory;
import org.openmetadata.service.alerting.consumer.AlertConsumerKind;
import org.openmetadata.service.alerting.consumer.AlertTurn;

/**
 * A consumer that makes its own work, as a timed one does, named through the alert's className.
 * Every run reports two deliveries and one failure; it runs once per the alert's poll interval.
 */
public class ReportingConsumer implements AlertConsumerFactory {
  public static final String ID = "test.reporting";

  private static final int DELIVERED = 2;
  private static final int FAILED = 1;

  @Override
  public String id() {
    return ID;
  }

  @Override
  public AlertConsumerKind kind() {
    return AlertConsumerKind.TIMED;
  }

  @Override
  public Duration interval(EventSubscription alert) {
    return Duration.ofSeconds(alert.getPollInterval());
  }

  @Override
  public void run(AlertTurn turn, Instant from, Instant to) {
    turn.recordDelivery(DELIVERED, FAILED);
    turn.recordFailure("the fixture failed " + FAILED);
  }
}
