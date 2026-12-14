/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.openmetadata.service.alerting.delivery;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.tuple.Pair;
import org.openmetadata.schema.SubscriptionAction;
import org.openmetadata.schema.entity.events.SubscriptionDestination;
import org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionCategory;
import org.openmetadata.schema.entity.events.SubscriptionStatus;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.service.alerting.audience.RecipientResolver;
import org.openmetadata.service.alerting.audience.Recipients;
import org.openmetadata.service.alerting.channel.Channel;
import org.openmetadata.service.alerting.channel.Destination;
import org.openmetadata.service.alerting.channel.DestinationSecrets;
import org.openmetadata.service.alerting.channel.IsolatedSends;
import org.openmetadata.service.alerting.channel.Refusal;
import org.openmetadata.service.alerting.channel.SendFailed;
import org.openmetadata.service.alerting.channel.Transport;
import org.openmetadata.service.alerting.content.EventContent;
import org.openmetadata.service.events.consumer.EventPublisherException;
import org.openmetadata.service.events.consumer.ledger.DestinationOutcome.Cause;
import org.openmetadata.service.exception.CatalogExceptionMessage;

/**
 * Sends one event through one channel. The channel's destinations become targets, what is sent
 * is made once, and each target is sent to once, through the destination that produced it first.
 * Every outcome is shared by all the destinations that produced that target, which is what lets
 * each destination report its own health.
 */
@Slf4j
final class ChannelDispatch {
  private static final String NO_FILE = "the file it carries could not be produced";
  // A target that asks for a longer wait is a failure now; the next turn tries it again.
  private static final Duration LONGEST_RETRY_AFTER = Duration.ofSeconds(30);

  private final Channel channel;
  private final Map<UUID, Destination<ChangeEvent>> publishers = new LinkedHashMap<>();
  private final RecipientResolver recipients;
  private final TurnHealth health;
  private final TargetRates rates;
  private final Sleeper sleeper;

  ChannelDispatch(
      Channel channel,
      List<Destination<ChangeEvent>> ofOneChannel,
      RecipientResolver recipients,
      TurnHealth health,
      TargetRates rates,
      Sleeper sleeper) {
    this.rates = rates;
    this.sleeper = sleeper;
    this.channel = channel;
    ofOneChannel.forEach(
        publisher -> publishers.put(publisher.getSubscriptionDestination().getId(), publisher));
    this.recipients = recipients;
    this.health = health;
  }

  /**
   * Delivered, or the one failure recorded for the channel. A channel that cannot try fails the
   * event with its reason, and its destinations read not attempted.
   */
  ChannelResult send(ChangeEvent event, EventContent content) throws EventPublisherException {
    Optional<NotAttempted> notAttempted = whyNotAttempted(content);
    notAttempted.ifPresent(this::notAttemptedByAll);
    return notAttempted.isEmpty()
        ? sendToTargets(event, content)
        : ChannelResult.Failed.notAttempted(firstDestination(), notAttempted.get().why());
  }

  /**
   * The targets the event goes to through this channel whose sends may wait: none when its type is
   * not paced and no target of it refused a send.
   */
  List<TargetRates.Paced> pacedTargets(ChangeEvent event) {
    boolean paced = rates.slows(channelType()) && channel.unavailableBecause().isEmpty();
    return paced
        ? resolve(event, publishers.values().iterator().next()).targets().stream()
            .map(this::paced)
            .toList()
        : List.of();
  }

  private TargetRates.Paced paced(Target target) {
    return new TargetRates.Paced(channelType(), target.identity());
  }

  private String channelType() {
    return firstDestination().getType().value();
  }

  private record NotAttempted(Cause cause, String why) {}

  // Asked before anything is looked up or rendered: whether the channel can send, and, for one
  // that carries files, whether the file this event needs could be produced.
  private Optional<NotAttempted> whyNotAttempted(EventContent content) {
    return channel
        .unavailableBecause()
        .map(why -> new NotAttempted(Cause.CHANNEL_UNAVAILABLE, why))
        .or(() -> fileMissing(content));
  }

  private Optional<NotAttempted> fileMissing(EventContent content) {
    boolean missing = channel.acceptsFiles() && content.requiredFileMissing();
    return missing ? Optional.of(new NotAttempted(Cause.FILE_MISSING, NO_FILE)) : Optional.empty();
  }

  private void notAttemptedByAll(NotAttempted notAttempted) {
    publishers
        .keySet()
        .forEach(
            id -> health.notAttempted(id, channel.id(), notAttempted.cause(), notAttempted.why()));
  }

  private ChannelResult sendToTargets(ChangeEvent event, EventContent content)
      throws EventPublisherException {
    Destination<ChangeEvent> first = publishers.values().iterator().next();
    TargetResolver.Resolved resolved = resolve(event, first);
    resolved.failedLookups().forEach(health::lookupFailed);
    tellWhoReachedNobody(resolved);
    boolean nobodyToSendTo = resolved.targets().isEmpty() && resolved.failedLookups().isEmpty();
    return nobodyToSendTo
        ? ChannelResult.Failed.notAttempted(firstDestination(), nobodyAmong(destinations()))
        : sendToEachTarget(event, content, first, resolved);
  }

  private ChannelResult sendToEachTarget(
      ChangeEvent event,
      EventContent content,
      Destination<ChangeEvent> first,
      TargetResolver.Resolved resolved)
      throws EventPublisherException {
    Failures failures = new Failures();
    resolved.failedLookups().forEach(failures::add);
    if (!resolved.targets().isEmpty()) {
      Object prepared = first.prepare(event, content);
      sendToEach(resolved.targets(), prepared).forEach(outcome -> record(outcome, failures));
    }
    return failures
        .asOneFailure(event, first, resolved.targets().size())
        .<ChannelResult>map(ChannelResult.Failed::of)
        .orElse(ChannelResult.DELIVERED);
  }

  // A destination that produced no target for this event reached nobody with it. One whose lookup
  // failed says so instead.
  private void tellWhoReachedNobody(TargetResolver.Resolved resolved) {
    Set<UUID> reachedSomeone =
        resolved.targets().stream()
            .flatMap(target -> target.origins().stream())
            .collect(Collectors.toSet());
    destinations().stream()
        .filter(destination -> !reachedSomeone.contains(destination.getId()))
        .filter(destination -> !resolved.failedLookups().containsKey(destination.getId()))
        .forEach(
            destination ->
                health.nobodyToSendTo(destination.getId(), nobodyAmong(List.of(destination))));
  }

  // The lookup leaves out anyone the channel has no address for, so this reads true both when the
  // event has nobody in those categories and when none of them can be reached on this channel.
  private static String nobodyAmong(List<SubscriptionDestination> destinations) {
    String who =
        destinations.stream()
            .map(ChannelDispatch::audienceOf)
            .distinct()
            .collect(Collectors.joining(" or "));
    String type = destinations.getFirst().getType().value();
    return String.format("no %s with %s %s address", who, articleFor(type), type);
  }

  private static String audienceOf(SubscriptionDestination destination) {
    SubscriptionCategory category = destination.getCategory();
    return category == null || category == SubscriptionCategory.EXTERNAL
        ? "recipients"
        : category.value();
  }

  private static String articleFor(String word) {
    return "AEIOU".indexOf(Character.toUpperCase(word.charAt(0))) >= 0 ? "an" : "a";
  }

  private List<SubscriptionDestination> destinations() {
    return publishers.values().stream().map(Destination::getSubscriptionDestination).toList();
  }

  private SubscriptionDestination firstDestination() {
    return destinations().getFirst();
  }

  private TargetResolver.Resolved resolve(ChangeEvent event, Destination<ChangeEvent> first) {
    return first.requiresRecipients()
        ? new TargetResolver(this::recipientsOf).resolve(event, destinations())
        : TargetResolver.themselves(destinations());
  }

  // Reached where this channel reaches people, among what the destination's configuration names.
  private Recipients recipientsOf(ChangeEvent event, SubscriptionDestination destination) {
    return recipients.recipientsOf(
        event, destination, channel.directory(), receiversOf(destination));
  }

  private SubscriptionAction receiversOf(SubscriptionDestination destination) {
    Object config = destination.getConfig();
    SubscriptionAction receivers = null;
    if (config instanceof SubscriptionAction action) {
      receivers = action;
    } else if (config != null) {
      receivers = channel.configRules().receiversOf(DestinationSecrets.decrypted(destination));
    }
    return receivers;
  }

  /** What one send came to: its failure, if any, the status it left, and its target's refusal. */
  private record Outcome(
      Target target, Exception failure, SubscriptionStatus left, Optional<Refusal> refusal) {
    static Outcome of(Target target, Optional<Exception> failure) {
      Optional<SendFailed> answered =
          failure.filter(SendFailed.class::isInstance).map(SendFailed.class::cast);
      return new Outcome(
          target,
          failure.orElse(null),
          answered.map(SendFailed::left).orElse(null),
          answered.flatMap(SendFailed::refusal));
    }
  }

  // One target after another: every target of this event is done before this returns, so the
  // next event never starts early, and what each send learned is recorded in target order. On a
  // channel whose targets share one server, a server that timed out is not waited on again for the
  // event's other targets: they fail with its reason.
  private List<Outcome> sendToEach(List<Target> targets, Object prepared) {
    boolean oneServer = channel.transport().map(Transport::oneServerForEveryTarget).orElse(false);
    List<Outcome> outcomes = new ArrayList<>();
    Exception silent = null;
    for (Target target : targets) {
      Outcome outcome =
          silent == null
              ? sendTo(target, prepared)
              : new Outcome(target, silent, null, Optional.empty());
      outcomes.add(outcome);
      boolean noAnswer = outcome.failure() != null && NoAnswer.in(outcome.failure());
      silent = oneServer && noAnswer ? outcome.failure() : silent;
    }
    return outcomes;
  }

  // A send takes its target's permit. A target that refuses is slowed down; one that names a short
  // wait gets one more try after it, and a longer wait or a second refusal is a failure. A target
  // that times out is slowed down too, so its alert parks instead of holding a worker for every
  // event's timeout; one that fails fast, such as a refused connection, is only a failure.
  private Outcome sendTo(Target target, Object prepared) {
    TargetRates.Paced paced = paced(target);
    rates.take(List.of(paced));
    Outcome outcome = sendOnce(target, prepared);
    Optional<Refusal> refusal = outcome.refusal();
    boolean noAnswer = outcome.failure() != null && NoAnswer.in(outcome.failure());
    if (refusal.isPresent() || noAnswer) {
      rates.refused(paced);
    }
    if (refusal.isPresent()) {
      outcome = afterRefusal(target, prepared, refusal.get(), outcome);
    }
    return outcome;
  }

  private Outcome afterRefusal(Target target, Object prepared, Refusal refusal, Outcome refused) {
    Outcome outcome = refused;
    Optional<Duration> wait =
        refusal.retryAfter().filter(asked -> asked.compareTo(LONGEST_RETRY_AFTER) < 0);
    if (wait.isPresent() && waited(wait.get())) {
      outcome = sendOnce(target, prepared);
      outcome.refusal().ifPresent(again -> rates.refused(paced(target)));
    }
    return outcome;
  }

  private boolean waited(Duration wait) {
    boolean waited = true;
    try {
      sleeper.sleep(wait);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      waited = false;
    }
    return waited;
  }

  private Outcome sendOnce(Target target, Object prepared) {
    Destination<ChangeEvent> publisher = publishers.get(target.sentThrough());
    Optional<Exception> failure =
        IsolatedSends.attemptOne(
            target.recipient() == null ? target.identity() : target.recipient(),
            ignored -> publisher.sendTo(prepared, target.recipient()));
    return Outcome.of(target, failure);
  }

  private void record(Outcome outcome, Failures failures) {
    Target target = outcome.target();
    if (outcome.failure() == null) {
      target.origins().forEach(origin -> health.delivered(origin, target.identity()));
    } else {
      String reason = String.valueOf(outcome.failure().getMessage());
      LOG.warn("Send to one recipient failed: {}", reason);
      target
          .origins()
          .forEach(
              origin ->
                  health.failed(origin, target.identity(), target.name(), reason, outcome.left()));
      failures.add(target.sentThrough(), reason);
    }
  }

  private static final class Failures {
    private int count;
    private UUID firstDestination;
    private String firstReason;

    private void add(UUID destinationId, String reason) {
      count++;
      if (firstReason == null) {
        firstDestination = destinationId;
        firstReason = reason;
      }
    }

    private Optional<EventPublisherException> asOneFailure(
        ChangeEvent event, Destination<ChangeEvent> first, int attempted) {
      EventPublisherException failure = null;
      if (firstReason != null) {
        String reason =
            String.format("%d of %d recipients failed: %s", count, attempted, firstReason);
        failure =
            new EventPublisherException(
                CatalogExceptionMessage.eventPublisherFailedToPublish(
                    first.getSubscriptionDestination().getType(), reason),
                Pair.of(firstDestination, event));
      }
      return Optional.ofNullable(failure);
    }
  }
}
