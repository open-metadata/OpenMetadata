package org.openmetadata.service.alerting.consumer;

import java.util.function.BooleanSupplier;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.entity.events.FailedEvent;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.alerting.AlertDispatch;
import org.openmetadata.service.alerting.channel.ChannelDelivery;
import org.openmetadata.service.events.consumer.ledger.AlertLedger;

/** One turn of an alert, over its ledger and its dispatch. */
final class TurnOfAlert implements AlertTurn {
  private final EventSubscription alert;
  private final AlertLedger ledger;
  private final AlertDispatch dispatch;
  private final BooleanSupplier held;

  TurnOfAlert(EventSubscription alert, AlertLedger ledger, AlertParts parts, BooleanSupplier held) {
    this.alert = alert;
    this.ledger = ledger;
    this.held = held;
    this.dispatch =
        parts
            .dispatch()
            .open(
                alert,
                () -> ledger,
                held,
                (failure, towardsSubscriber) ->
                    AlertDispatch.recordFailure(alert, ledger, failure, towardsSubscriber));
  }

  AlertDispatch dispatch() {
    return dispatch;
  }

  AlertLedger ledger() {
    return ledger;
  }

  @Override
  public EventSubscription alert() {
    return alert;
  }

  @Override
  public ChannelDelivery channels() {
    return dispatch.channels();
  }

  @Override
  public void recordDelivery(int succeeded, int failed) {
    ledger.selfReportedDelivery(succeeded, failed);
  }

  // Keyed by the alert alone, so it holds the newest such failure rather than growing.
  @Override
  public void recordFailure(String reason) {
    ledger.failure(
        AlertDispatch.FAILED_EVENT_EXTENSION + "-self",
        JsonUtils.pojoToJson(
            new FailedEvent()
                .withFailingSubscriptionId(alert.getId())
                .withReason(reason)
                .withRetriesLeft(0)
                .withTimestamp(System.currentTimeMillis())),
        AlertDispatch.FailureTowards.SUBSCRIBER.toString());
  }

  @Override
  public boolean held() {
    return held.getAsBoolean();
  }
}
