package org.openmetadata.service.alerting.delivery;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionType;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.service.alerting.audience.RecipientResolver;
import org.openmetadata.service.alerting.channel.FakeChannel;
import org.openmetadata.service.alerting.channel.FakeDestination;
import org.openmetadata.service.alerting.channel.FakeDestination.Answer;
import org.openmetadata.service.alerting.content.EventContent;

/**
 * R8 at one target: a refusal halves the target's rate; a short Retry-After is waited out once and
 * tried again; a longer one, none, or a second refusal is a failure. A server every target shares
 * that does not answer is waited on once per event.
 *
 * <p>The rates run on a clock that stands still, so a target's next wait shows its rate: at one
 * send a second a target that sent waits one second, at half that two. A wait is recorded, never
 * slept. The destinations are their own targets, so the real resolver looks nobody up.
 */
class TargetPacingTest {
  private static final ChangeEvent EVENT = new ChangeEvent().withId(UUID.randomUUID());
  private static final EventContent CONTENT = new EventContent(EVENT, new EventSubscription());
  private static final long STANDING_STILL = 0L;

  private final TargetRates rates = new TargetRates(type -> Optional.of(1.0), () -> STANDING_STILL);
  private final List<Duration> waits = new ArrayList<>();
  private final FakeChannel channel = new FakeChannel();

  @Test
  void aShortRetryAfterIsWaitedOutForAsLongAsItAsks() throws Exception {
    FakeDestination webhook = webhook(Answer.refused(429, "3"), Answer.ok());

    dispatch(rates, webhook).send(EVENT, CONTENT);

    assertEquals(List.of(Duration.ofSeconds(3)), waits, "the waits before trying again");
  }

  @Test
  void aShortRetryAfterIsTriedOnceMoreAndGoesThrough() throws Exception {
    FakeDestination webhook = webhook(Answer.refused(429, "0"), Answer.ok());

    ChannelResult result = dispatch(rates, webhook).send(EVENT, CONTENT);

    assertEquals(ChannelResult.DELIVERED, result);
  }

  @Test
  void aRefusalHalvesTheTargetsRate() throws Exception {
    FakeDestination webhook = webhook(Answer.refused(429, "0"), Answer.ok());

    dispatch(rates, webhook).send(EVENT, CONTENT);

    assertEquals(Duration.ofSeconds(2), nextWaitOf(webhook, rates), "half of one send a second");
  }

  @Test
  void aLongRetryAfterIsAFailureWithoutAnotherTry() throws Exception {
    FakeDestination webhook = webhook(Answer.refused(429, "60"), Answer.ok());

    ChannelResult result = dispatch(rates, webhook).send(EVENT, CONTENT);

    assertEquals(
        List.of(ChannelResult.Failed.class, 1),
        List.of(result.getClass(), webhook.attempts()),
        "failed, after one send");
  }

  @Test
  void aSecondRefusalHalvesTheRateAgain() throws Exception {
    FakeDestination webhook = webhook(Answer.refused(503, "0"), Answer.refused(503, "0"));

    dispatch(rates, webhook).send(EVENT, CONTENT);

    assertEquals(
        Duration.ofSeconds(4), nextWaitOf(webhook, rates), "a quarter of one send a second");
  }

  @Test
  void aSecondRefusalIsAFailure() throws Exception {
    FakeDestination webhook = webhook(Answer.refused(503, "0"), Answer.refused(503, "0"));

    assertInstanceOf(ChannelResult.Failed.class, dispatch(rates, webhook).send(EVENT, CONTENT));
  }

  @Test
  void aRefusalWithoutRetryAfterIsAFailureWithoutAnotherTry() throws Exception {
    FakeDestination webhook = webhook(Answer.refused(503, null), Answer.ok());

    ChannelResult result = dispatch(rates, webhook).send(EVENT, CONTENT);

    assertEquals(
        List.of(ChannelResult.Failed.class, 1),
        List.of(result.getClass(), webhook.attempts()),
        "failed, after one send");
  }

  // A webhook has no rate of its own; one that stops answering is slowed from one send a second,
  // so its alert parks instead of holding a worker for every event's timeout.
  @Test
  void aTargetThatDoesNotAnswerIsSlowedDownAsOneThatRefuses() throws Exception {
    TargetRates unpaced = new TargetRates(type -> Optional.empty(), () -> STANDING_STILL);
    FakeDestination webhook = webhook(Answer.noAnswer());

    dispatch(unpaced, webhook).send(EVENT, CONTENT);
    unpaced.take(List.of(paced(webhook)));

    assertEquals(Duration.ofSeconds(2), nextWaitOf(webhook, unpaced), "half of one send a second");
  }

  // A refused connection fails at once and held no worker: it fails the event for this target and
  // slows nothing, so a mistyped address never slows its alert's other destinations.
  @Test
  void aTargetThatRefusesTheConnectionIsNotSlowedDown() throws Exception {
    TargetRates unpaced = new TargetRates(type -> Optional.empty(), () -> STANDING_STILL);
    FakeDestination webhook = webhook(Answer.connectionRefused());

    dispatch(unpaced, webhook).send(EVENT, CONTENT);
    unpaced.take(List.of(paced(webhook)));

    assertEquals(Duration.ZERO, nextWaitOf(webhook, unpaced), "its next send goes at once");
  }

  // Every mailbox is reached through the one mail server: once it did not answer, the event's
  // other targets are not waited on again, and fail with its reason.
  @Test
  void aSilentSharedServerIsWaitedOnOncePerEvent() throws Exception {
    FakeDestination silent = webhook(Answer.noAnswer());
    FakeDestination second = webhook(Answer.ok());
    FakeDestination third = webhook(Answer.ok());

    new ChannelDispatch(
            channel.throughOneServer(),
            List.of(silent, second, third),
            new RecipientResolver(),
            new TurnHealth(),
            rates,
            waits::add)
        .send(EVENT, CONTENT);

    assertEquals(
        List.of(1, 0, 0),
        List.of(silent.attempts(), second.attempts(), third.attempts()),
        "sends tried at each target");
  }

  @Test
  void aSilentTargetOfItsOwnServerDoesNotStopTheEventsOtherTargets() throws Exception {
    FakeDestination silent = webhook(Answer.noAnswer());
    FakeDestination second = webhook(Answer.ok());
    FakeDestination third = webhook(Answer.ok());

    new ChannelDispatch(
            channel,
            List.of(silent, second, third),
            new RecipientResolver(),
            new TurnHealth(),
            rates,
            waits::add)
        .send(EVENT, CONTENT);

    assertEquals(
        List.of(1, 1, 1),
        List.of(silent.attempts(), second.attempts(), third.attempts()),
        "sends tried at each target");
  }

  @ParameterizedTest(name = "rate {0}: {1} targets")
  @MethodSource("ratesAndPacedTargets")
  void onlyAPacedChannelNamesTheTargetsWhoseSendsMayWait(Optional<Double> rate, int paced) {
    TargetRates channelRates = new TargetRates(type -> rate, () -> STANDING_STILL);

    assertEquals(
        paced,
        dispatch(channelRates, webhook(Answer.ok())).pacedTargets(EVENT).size(),
        "targets whose sends may wait");
  }

  static Stream<Arguments> ratesAndPacedTargets() {
    return Stream.of(Arguments.of(Optional.of(1.0), 1), Arguments.of(Optional.empty(), 0));
  }

  // The wait the target's next send would take after this one goes.
  private static Duration nextWaitOf(FakeDestination webhook, TargetRates of) {
    return of.longestWait(List.of(paced(webhook)));
  }

  private static TargetRates.Paced paced(FakeDestination webhook) {
    return new TargetRates.Paced("Webhook", webhook.id());
  }

  private ChannelDispatch dispatch(TargetRates with, FakeDestination webhook) {
    return new ChannelDispatch(
        channel, List.of(webhook), new RecipientResolver(), new TurnHealth(), with, waits::add);
  }

  private static FakeDestination webhook(Answer... answers) {
    return FakeDestination.of(SubscriptionType.WEBHOOK).answering(answers);
  }
}
