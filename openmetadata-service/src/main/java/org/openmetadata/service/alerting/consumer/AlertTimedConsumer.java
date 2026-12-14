package org.openmetadata.service.alerting.consumer;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.service.events.consumer.api.ConsumerFailure;
import org.openmetadata.service.events.consumer.api.ConsumerKey;
import org.openmetadata.service.events.consumer.api.LeaseLost;
import org.openmetadata.service.events.consumer.api.TimedConsumer;
import org.openmetadata.service.events.consumer.api.TimedTurn;
import org.openmetadata.service.events.consumer.api.TurnResult;

/**
 * An alert that makes its own work on an interval, such as a credit usage alert: each turn covers
 * the window since the previous run ended, or one interval back on its first run, and commits the
 * alert's records in one fenced transaction.
 */
public final class AlertTimedConsumer implements TimedConsumer {
  private final ConsumerKey key;
  private final EventSubscription built;
  private final AlertConsumerFactory factory;
  private final AlertParts parts;

  public AlertTimedConsumer(
      EventSubscription alert, AlertConsumerFactory factory, AlertParts parts) {
    this.key = new ConsumerKey(alert.getId().toString());
    this.built = alert;
    this.factory = factory;
    this.parts = parts;
  }

  @Override
  public ConsumerKey key() {
    return key;
  }

  @Override
  public Duration interval() {
    return factory.interval(built);
  }

  @Override
  public TurnResult run(TimedTurn turn) throws ConsumerFailure, LeaseLost {
    EventSubscription alert = parts.alertOrNull().apply(UUID.fromString(key.value()));
    // A disabled alert makes no work, even before the runtime drops its consumer.
    boolean runs = alert != null && !Boolean.FALSE.equals(alert.getEnabled());
    if (runs) {
      TurnOfAlert alertTurn =
          new TurnOfAlert(alert, parts.ledger().apply(alert), parts, turn.lease()::held);
      try {
        Instant now = parts.clock().instant();
        Instant from = turn.previousRun().orElse(now.minus(factory.interval(alert)));
        work(alertTurn, from, now);
        turn.fenced(
            tx -> {
              alertTurn.dispatch().reportHealth();
              alertTurn.ledger().write(tx);
              return null;
            });
      } finally {
        alertTurn.dispatch().close();
      }
    }
    return new TurnResult.CaughtUp(Duration.ZERO);
  }

  private void work(TurnOfAlert alertTurn, Instant from, Instant to) throws ConsumerFailure {
    try {
      factory.run(alertTurn, from, to);
    } catch (RuntimeException failed) {
      throw new ConsumerFailure("Alert " + key.value() + " failed its run", failed);
    }
  }
}
