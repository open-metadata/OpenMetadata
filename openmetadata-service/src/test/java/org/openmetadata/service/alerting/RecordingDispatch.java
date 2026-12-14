package org.openmetadata.service.alerting;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.service.alerting.channel.Destination;
import org.openmetadata.service.events.consumer.EventPublisherException;
import org.openmetadata.service.events.consumer.LedgerFixtures;
import org.openmetadata.service.events.consumer.ledger.AlertLedger;

/**
 * The real dispatch of an alert over destinations a test hands it, with its failures kept in
 * memory and its ledger a fresh one, as an alert's turn runs it without the runtime around it.
 */
final class RecordingDispatch {
  // No channel type has a rate and the clock stands still, so nothing waits and nothing parks.
  static final AlertDispatch.Pacing UNPACED = DispatchFixtures.UNPACED;

  final List<EventPublisherException> failures = new ArrayList<>();
  private final EventSubscription alert;
  private AlertLedger ledger = LedgerFixtures.fresh();
  private AlertDispatch dispatch;

  RecordingDispatch() {
    this(new EventSubscription().withId(UUID.randomUUID()).withName("a"));
  }

  RecordingDispatch(EventSubscription alert) {
    this.alert = alert;
  }

  /** Opens the dispatch over these destinations, as a turn opens it before its events. */
  void openTurn(Map<UUID, Destination<ChangeEvent>> destinations) {
    dispatch =
        new AlertDispatch(
            alert,
            () -> ledger,
            destinations,
            () -> true,
            (failure, towardsSubscriber) -> failures.add(failure),
            UNPACED);
  }

  void useLedger(AlertLedger fresh) {
    ledger = fresh;
  }

  void handle(List<ChangeEvent> events) {
    dispatch.dispatch(events);
  }

  /** One event at a time, as a turn sends them: one that cannot be handled is recorded, passed. */
  void handleOneByOne(List<ChangeEvent> events) {
    events.forEach(dispatch::dispatchIsolated);
  }

  AlertLedger ledger() {
    return ledger;
  }

  void close() {
    dispatch.close();
  }
}
