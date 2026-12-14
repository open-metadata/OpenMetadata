package org.openmetadata.service.alerting.consumer;

import java.time.Clock;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Supplier;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.service.alerting.AlertDispatch;
import org.openmetadata.service.events.consumer.AlertRows;
import org.openmetadata.service.events.consumer.ledger.AlertLedger;
import org.openmetadata.service.events.consumer.ledger.AlertRecord;

/**
 * What an alert's consumer reads and opens each turn: the alert's row, its ledger, a dispatch over
 * its channels, and the clock it parks and opens its windows by.
 */
public record AlertParts(
    Function<UUID, EventSubscription> alertOrNull,
    Function<EventSubscription, AlertLedger> ledger,
    DispatchOpener dispatch,
    Clock clock) {

  /** Opens a dispatch for one turn. */
  @FunctionalInterface
  public interface DispatchOpener {
    AlertDispatch open(
        EventSubscription alert,
        Supplier<AlertLedger> ledger,
        BooleanSupplier held,
        AlertDispatch.Failures failures);
  }

  /** The stored alert, its stored ledger, its configured destinations, and the server's clock. */
  public static AlertParts stored() {
    return new AlertParts(
        AlertRows::readOrNull,
        alert ->
            AlertRecord.open(alert)
                .orElseThrow(
                    () -> new IllegalStateException("Alert " + alert.getId() + " has no position")),
        (alert, ledger, held, failures) ->
            AlertDispatch.open(alert, ledger, held, failures, AlertDispatch.Pacing.TURN),
        Clock.systemUTC());
  }
}
