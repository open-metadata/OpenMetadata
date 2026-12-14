package org.openmetadata.service.alerting.consumer;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.tuple.Pair;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.ProviderType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.alerting.AlertDispatch;
import org.openmetadata.service.alerting.matching.AlertInterest;
import org.openmetadata.service.events.consumer.EventPublisherException;
import org.openmetadata.service.events.consumer.api.ConsumerFailure;
import org.openmetadata.service.events.consumer.api.ConsumerKey;
import org.openmetadata.service.events.consumer.api.Interest;
import org.openmetadata.service.events.consumer.api.LeaseLost;
import org.openmetadata.service.events.consumer.api.LogConsumer;
import org.openmetadata.service.events.consumer.api.LogEvent;
import org.openmetadata.service.events.consumer.api.LogTurn;
import org.openmetadata.service.events.consumer.api.Priority;
import org.openmetadata.service.events.consumer.api.TurnResult;
import org.openmetadata.service.events.consumer.api.TurnTransaction;
import org.openmetadata.service.events.consumer.ledger.AlertLedger;

/**
 * An alert that reads the log: each turn reads the alert's row once and reads, matches and commits
 * with the interest of that definition only: a turn whose consumer was built from an older version
 * of the alert reads nothing, so no position moves past events the edited alert wants. Each turn
 * sends its events in batches of the alert's size, one by one or a batch at a time as its consumer kind says, and commits each
 * batch with the alert's records in the same fenced transaction as its position. A turn that lost
 * its lease still writes the delivered and failure rows of the sends it made.
 */
@Slf4j
public final class AlertLogConsumer implements LogConsumer {
  private static final int DEFAULT_BATCH = 100;
  private static final Duration UNTIL_REBUILT = Duration.ofSeconds(1);

  private final ConsumerKey key;
  private final EventSubscription built;
  private final AlertConsumerFactory factory;
  private final AlertParts parts;
  private final Interest interest;

  public AlertLogConsumer(EventSubscription alert, AlertConsumerFactory factory, AlertParts parts) {
    this.key = new ConsumerKey(alert.getId().toString());
    this.built = alert;
    this.factory = factory;
    this.parts = parts;
    this.interest = AlertInterest.of(alert.getFilteringRules());
  }

  @Override
  public ConsumerKey key() {
    return key;
  }

  /** System alerts, such as the activity feed, may also use the reserved worker. */
  @Override
  public Priority priority() {
    return ProviderType.SYSTEM.equals(built.getProvider()) ? Priority.SYSTEM : Priority.STANDARD;
  }

  /**
   * The interest of the alert as built, worked out once: the catalog that decides when to wake the
   * alert and the turn that reads its events ask the same consumer, and an edit builds it again.
   */
  @Override
  public Interest interest() {
    return interest;
  }

  @Override
  public TurnResult drain(LogTurn turn) throws ConsumerFailure, LeaseLost {
    EventSubscription alert = parts.alertOrNull().apply(UUID.fromString(key.value()));
    // A turn whose consumer was built from an older alert would read with that alert's interest:
    // it reads nothing, and runs again once the edited alert is built.
    boolean builtFromAnOlderAlert = alert != null && !sameVersion(alert, built);
    // A disabled alert sends nothing, even before the runtime drops its consumer.
    boolean sends = alert != null && !Boolean.FALSE.equals(alert.getEnabled());
    TurnResult result =
        builtFromAnOlderAlert
            ? new TurnResult.ParkedUntil(parts.clock().instant().plus(UNTIL_REBUILT))
            : new TurnResult.CaughtUp(Duration.ZERO);
    if (sends && !builtFromAnOlderAlert) {
      TurnOfAlert alertTurn =
          new TurnOfAlert(alert, parts.ledger().apply(alert), parts, turn.lease()::held);
      try {
        result = sendBatches(turn, alertTurn);
      } catch (LeaseLost lost) {
        writeIfStillStored(alertTurn);
        throw lost;
      } finally {
        alertTurn.dispatch().close();
      }
    }
    return result;
  }

  // A lease is lost to another server, whose turn goes on with the alert: the sends this turn made
  // are recorded. Or it is lost because the alert was deleted, which takes the claim row first: the
  // rows would outlive the alert, so none is written. A delete that lands after this read leaves
  // those rows until data retention removes them with the rest of their age.
  private void writeIfStillStored(TurnOfAlert alertTurn) {
    if (parts.alertOrNull().apply(UUID.fromString(key.value())) != null) {
      alertTurn.ledger().writeAfterLostLease();
    }
  }

  // The key AlertConsumerSource rebuilds on: an edit moves the alert's update time. Comparing
  // anything the source does not list could park a consumer that is never rebuilt.
  private static boolean sameVersion(EventSubscription read, EventSubscription built) {
    return Objects.equals(read.getUpdatedAt(), built.getUpdatedAt());
  }

  @Override
  public void setAside(LogEvent event, TurnTransaction tx) {
    EventSubscription alert = parts.alertOrNull().apply(UUID.fromString(key.value()));
    if (alert != null) {
      AlertLedger ledger = parts.ledger().apply(alert);
      ledger.eventsRead(1);
      AlertDispatch.recordFailure(
          alert,
          ledger,
          new EventPublisherException(
              "Interrupted repeatedly while processing this event",
              Pair.of(alert.getId(), changeOf(event))),
          false);
      ledger.write(tx);
    }
  }

  // A batch is committed as far as it was sent. A target that is not due parks the alert until it
  // is, freeing the worker: no worker waits on a rate.
  private TurnResult sendBatches(LogTurn turn, TurnOfAlert alertTurn)
      throws ConsumerFailure, LeaseLost {
    TurnResult result = new TurnResult.CaughtUp(Duration.ZERO);
    boolean stop = turn.shouldStop();
    while (!stop) {
      List<LogEvent> events = turn.read(batchSize(alertTurn.alert()));
      Sent sent = send(turn, alertTurn, events);
      if (sent.count() > 0) {
        commit(turn, alertTurn, events.get(sent.count() - 1).offset());
      }
      result = resultOf(events, sent);
      stop = events.isEmpty() || sent.count() < events.size() || turn.shouldStop();
    }
    return result;
  }

  // A turn that stops after a read that handed it events may have left work behind: it says so,
  // and the runtime puts it in the backlog queue rather than among alerts with fresh events.
  private TurnResult resultOf(List<LogEvent> events, Sent sent) {
    TurnResult unparked =
        events.isEmpty()
            ? new TurnResult.CaughtUp(Duration.ZERO)
            : new TurnResult.MoreWork(Duration.ZERO);
    return sent.parkFor().<TurnResult>map(this::parked).orElse(unparked);
  }

  /** How many events of a batch were handled, and how long to park when a target was not due. */
  private record Sent(int count, Optional<Duration> parkFor) {}

  private TurnResult parked(Duration wait) {
    return new TurnResult.ParkedUntil(parts.clock().instant().plus(wait));
  }

  private Sent send(LogTurn turn, TurnOfAlert alertTurn, List<LogEvent> events)
      throws ConsumerFailure {
    List<ChangeEvent> changes = events.stream().map(AlertLogConsumer::changeOf).toList();
    Sent sent = new Sent(0, Optional.empty());
    if (!changes.isEmpty() && factory.kind() == AlertConsumerKind.BATCHES) {
      alertTurn.ledger().eventsRead(changes.size());
      handleBatch(alertTurn, changes);
      sent = new Sent(changes.size(), Optional.empty());
    } else {
      sent = sendOneByOne(turn, alertTurn, changes);
    }
    return sent;
  }

  // A turn that should stop ends between two events and commits what it sent; at least one event
  // is sent, so every turn moves on.
  private static Sent sendOneByOne(LogTurn turn, TurnOfAlert alertTurn, List<ChangeEvent> changes) {
    int count = 0;
    AlertDispatch.Result result = new AlertDispatch.Result(alertTurn.held(), Optional.empty());
    while (count < changes.size() && result.finished() && (count == 0 || !turn.shouldStop())) {
      result = alertTurn.dispatch().dispatchIsolated(changes.get(count));
      if (result.finished()) {
        alertTurn.ledger().eventsRead(1);
        count++;
      }
    }
    return new Sent(count, result.parkFor());
  }

  private void handleBatch(TurnOfAlert alertTurn, List<ChangeEvent> changes)
      throws ConsumerFailure {
    try {
      factory.handle(alertTurn, changes);
    } catch (RuntimeException failed) {
      throw new ConsumerFailure("Alert " + key.value() + " could not handle its batch", failed);
    }
  }

  private static void commit(LogTurn turn, TurnOfAlert alertTurn, long offset) throws LeaseLost {
    turn.commit(
        offset,
        tx -> {
          alertTurn.dispatch().reportHealth();
          alertTurn.ledger().write(tx);
          return null;
        });
  }

  private static int batchSize(EventSubscription alert) {
    Integer size = alert.getBatchSize();
    return size == null || size < 1 ? DEFAULT_BATCH : size;
  }

  private static ChangeEvent changeOf(LogEvent event) {
    return JsonUtils.readValue(event.json(), ChangeEvent.class);
  }
}
