package org.openmetadata.service.alerting;

import static org.openmetadata.service.alerting.matching.AlertMatching.getFilteredEvents;

import com.google.common.annotations.VisibleForTesting;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.tuple.Pair;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.entity.events.FailedEvent;
import org.openmetadata.schema.entity.events.SubscriptionDestination;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.alerting.channel.ChannelDelivery;
import org.openmetadata.service.alerting.channel.Delivery;
import org.openmetadata.service.alerting.channel.Destination;
import org.openmetadata.service.alerting.delivery.AlertFactory;
import org.openmetadata.service.alerting.delivery.Sleeper;
import org.openmetadata.service.alerting.delivery.TargetRates;
import org.openmetadata.service.alerting.delivery.TurnChannels;
import org.openmetadata.service.alerting.delivery.TurnHealth;
import org.openmetadata.service.events.consumer.AlertTelemetry;
import org.openmetadata.service.events.consumer.EventPublisherException;
import org.openmetadata.service.events.consumer.ledger.AlertLedger;

/**
 * What an alert does with the events it reads, whatever drives it: matches each against the alert's
 * rules, renders and sends it through the alert's channels, and records the outcome in the alert's
 * ledger. An event it cannot handle is recorded as a failure and passed. Before each event's sends
 * it asks whether its driver still holds the alert, and sends nothing once it does not. One
 * dispatch serves one turn: {@link #reportHealth} before the commit, {@link #close} after.
 */
@Slf4j
public final class AlertDispatch {
  /** The ledger key prefix of a failed event. */
  public static final String FAILED_EVENT_EXTENSION = "eventSubscription.failedEvent";

  private static final int MAX_FAILURE_REASON_LENGTH = 2000;

  private final EventSubscription alert;
  private final Supplier<AlertLedger> ledger;
  private final BooleanSupplier held;
  private final Failures failures;
  private final Map<UUID, Destination<ChangeEvent>> destinations;
  private final TurnHealth health;
  private final TurnChannels channels;
  private final boolean parks;

  /**
   * How far a dispatch got: whether its driver still held the alert, and, when a target's next
   * send is not due yet, how long until it is. Nothing of that event was sent.
   */
  public record Result(boolean held, Optional<Duration> parkFor) {
    static final Result DONE = new Result(true, Optional.empty());

    public boolean finished() {
      return held && parkFor.isEmpty();
    }
  }

  /**
   * How sends are paced: the rates every send takes from, whether an event whose target is not due
   * parks the dispatch, and how a send waits out a short Retry-After.
   */
  public record Pacing(TargetRates rates, boolean parks, Sleeper sleeper) {
    public static final Pacing TURN = new Pacing(TargetRates.shared(), true, Sleeper.THREAD);
  }

  /** Where a dispatch records an event that failed, towards the subscriber or the publisher. */
  @FunctionalInterface
  public interface Failures {
    void failed(EventPublisherException failure, boolean towardsSubscriber);
  }

  /** Which side of a delivery a failure belongs to. */
  public enum FailureTowards {
    SUBSCRIBER,
    PUBLISHER
  }

  @VisibleForTesting
  AlertDispatch(
      EventSubscription alert,
      Supplier<AlertLedger> ledger,
      Map<UUID, Destination<ChangeEvent>> destinations,
      BooleanSupplier held,
      Failures failures,
      Pacing pacing) {
    this.alert = alert;
    this.ledger = ledger;
    this.held = held;
    this.failures = failures;
    this.destinations = destinations;
    this.health = new TurnHealth();
    this.channels = new TurnChannels(alert, destinations, health, pacing.rates(), pacing.sleeper());
    this.parks = pacing.parks();
  }

  /** A dispatch over the alert's own destinations, paced as {@code pacing} says. */
  public static AlertDispatch open(
      EventSubscription alert,
      Supplier<AlertLedger> ledger,
      BooleanSupplier held,
      Failures failures,
      Pacing pacing) {
    AlertDispatch dispatch =
        new AlertDispatch(alert, ledger, destinationsOf(alert), held, failures, pacing);
    return dispatch;
  }

  /**
   * Sends the events the alert's rules let through, in the order they were read, each to every
   * destination. It stops before an event's sends once its driver no longer holds the alert, or,
   * when the driver parks, once one of the event's targets is not due yet.
   */
  public Result dispatch(List<ChangeEvent> events) {
    Map<ChangeEvent, Set<UUID>> filtered =
        getFilteredEvents(alert, withReceivers(events), ledger.get().watermark(), this::deadLetter);
    int succeeded = 0;
    int failed = 0;
    Result result = Result.DONE;
    for (Map.Entry<ChangeEvent, Set<UUID>> event : filtered.entrySet()) {
      result = result.finished() ? beforeSends(event.getKey(), event.getValue()) : result;
      if (result.finished()) {
        Delivery delivery = deliver(event.getKey(), event.getValue());
        succeeded += delivery.delivered();
        failed += delivery.failures().size();
      }
    }
    ledger.get().channelOutcomes(succeeded, failed);
    return result;
  }

  // Before an event's sends: the alert must still be held and, when the driver parks, every one
  // of the event's targets must be due.
  private Result beforeSends(ChangeEvent event, Set<UUID> destinationIds) {
    Optional<Duration> wait =
        parks
            ? Optional.of(channels.waitFor(event, destinationIds)).filter(Duration::isPositive)
            : Optional.empty();
    return new Result(held.getAsBoolean(), wait);
  }

  /**
   * One event on its own: an event that cannot be processed at all is recorded as a failure and
   * passed, or the alert would come back to it every time and never get past.
   */
  public Result dispatchIsolated(ChangeEvent event) {
    Result result = Result.DONE;
    try {
      result = dispatch(List.of(event));
    } catch (RuntimeException e) {
      LOG.error("Alert {} could not process change event {}", alert.getName(), event.getId(), e);
      failed(
          new EventPublisherException(
              String.format("Failed to process the event: %s", e.getMessage()),
              Pair.of(alert.getId(), event)),
          false);
    }
    return result;
  }

  /** Records a failed event, against the subscriber or against the publisher. */
  public void failed(EventPublisherException failure, boolean towardsSubscriber) {
    failures.failed(failure, towardsSubscriber);
  }

  /** Records a failed event of {@code alert} in its ledger. */
  public static void recordFailure(
      EventSubscription alert,
      AlertLedger ledger,
      EventPublisherException failure,
      boolean towardsSubscriber) {
    if (failure.getChangeEventWithSubscription() == null) {
      LOG.error(
          "Change Event with Subscription is null in EventPublisherException: {}",
          failure.getMessage());
    } else {
      UUID failingSubscriptionId = failure.getChangeEventWithSubscription().getLeft();
      ChangeEvent changeEvent = failure.getChangeEventWithSubscription().getRight();
      FailureTowards source =
          towardsSubscriber ? FailureTowards.SUBSCRIBER : FailureTowards.PUBLISHER;
      ledger.failure(
          String.format("%s-%s", FAILED_EVENT_EXTENSION, changeEvent.getId()),
          JsonUtils.pojoToJson(
              new FailedEvent()
                  .withFailingSubscriptionId(failingSubscriptionId)
                  .withChangeEvent(changeEvent)
                  .withRetriesLeft(alert.getRetries())
                  .withReason(failure.getMessage())
                  .withTimestamp(System.currentTimeMillis())),
          source.toString());
    }
  }

  /** The alert's channels, for a consumer that makes its own work to send through them. */
  public ChannelDelivery channels() {
    return channels;
  }

  public Map<UUID, Destination<ChangeEvent>> destinations() {
    return destinations;
  }

  /**
   * Writes each destination's health into the commit. A channel that cannot send, such as a mail
   * server switched off, is said once per dispatch, not once per event and destination.
   */
  public void reportHealth() {
    health.reportTo(
        (destinationId, outcome) -> {
          ledger.get().destinationOutcome(destinationId, outcome);
          AlertTelemetry.destinationOutcome(outcome);
        });
    health
        .notAttemptedChannels()
        .forEach(
            (channelId, why) ->
                LOG.info(
                    "Alert {} did not attempt channel {} in this turn: {}",
                    alert.getName(),
                    channelId,
                    why));
  }

  /** Releases the destinations, however the turn ended. */
  public void close() {
    for (Destination<ChangeEvent> destination : destinations.values()) {
      try {
        destination.close();
      } catch (RuntimeException e) {
        LOG.warn("Failed to close a destination of {}", alert.getName(), e);
      }
    }
  }

  private static Map<UUID, Destination<ChangeEvent>> destinationsOf(EventSubscription alert) {
    // In the order the alert declares them: that order decides which destination sends first and
    // which one supplies the configuration when several share a type.
    Map<UUID, Destination<ChangeEvent>> declared = new LinkedHashMap<>();
    if (alert.getDestinations() != null) {
      for (SubscriptionDestination destination : alert.getDestinations()) {
        destination.setStatusDetails(null);
        declared.put(destination.getId(), AlertFactory.getAlert(alert, destination));
      }
    }
    return declared;
  }

  // Every event goes to every destination, in the order they were read.
  private Map<ChangeEvent, Set<UUID>> withReceivers(List<ChangeEvent> events) {
    Map<ChangeEvent, Set<UUID>> withReceivers = new LinkedHashMap<>();
    for (ChangeEvent event : events) {
      withReceivers.put(event, new LinkedHashSet<>(destinations.keySet()));
    }
    return withReceivers;
  }

  // Recorded once per event and alert: the delivered table has no destination dimension.
  private Delivery deliver(ChangeEvent event, Set<UUID> destinationIds) {
    Delivery delivery = channels.deliver(event, destinationIds);
    recordSendFailures(event, delivery);
    if (delivery.delivered() > 0) {
      ledger.get().delivered(event);
    }
    return delivery;
  }

  /** An event we could not even filter is a publisher-side failure, so record it as one. */
  private void deadLetter(ChangeEvent event, Exception error) {
    LOG.error(
        "Event Subscription: {} could not evaluate filters for change event {}",
        alert.getName(),
        event.getId(),
        error);
    failed(
        new EventPublisherException(
            String.format("Failed to evaluate alert filters: %s", error.getMessage()),
            Pair.of(alert.getId(), event)),
        false);
  }

  // One failure row per event and alert. It names the first failing destination and lists every
  // one, so a second failure on the same event adds detail and never overwrites the first.
  private void recordSendFailures(ChangeEvent event, Delivery delivery) {
    if (delivery.anyFailed()) {
      try {
        failed(
            new EventPublisherException(
                StringUtils.abbreviate(delivery.reasons(), MAX_FAILURE_REASON_LENGTH),
                Pair.of(delivery.failures().getFirst().destinationId(), event)),
            true);
      } catch (RuntimeException recordingError) {
        LOG.error("Failed to record a send failure: {}", delivery.reasons(), recordingError);
      }
    }
  }
}
