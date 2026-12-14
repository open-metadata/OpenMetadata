package org.openmetadata.service.alerting.delivery;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/** The buckets of every paced target, by channel type, on a clock the test moves. */
class TargetRatesTest {
  private static final Map<String, Double> SLACK_ONE_A_SECOND = Map.of("slack", 1.0);

  private final AtomicLong nanos = new AtomicLong();
  private final TargetRates rates =
      new TargetRates(type -> Optional.ofNullable(SLACK_ONE_A_SECOND.get(type)), nanos::get);
  private final TargetRates unpaced = new TargetRates(type -> Optional.empty(), nanos::get);
  private final TargetRates.Paced slack = new TargetRates.Paced("slack", "https://hooks/a");
  private final TargetRates.Paced webhook = new TargetRates.Paced("webhook", "https://example/b");
  private final TargetRates.Paced otherWebhook =
      new TargetRates.Paced("webhook", "https://example/c");

  @Test
  void theWaitOfSeveralTargetsIsTheWaitOfTheSlowest() {
    rates.take(List.of(slack, webhook));

    assertEquals(Duration.ofSeconds(1), rates.longestWait(List.of(slack, webhook)));
  }

  @Test
  void aTargetOfAChannelTypeWithNoRateNeverWaits() {
    rates.take(List.of(webhook));

    assertEquals(Duration.ZERO, rates.longestWait(List.of(webhook)));
  }

  @Test
  void aRefusalHalvesAPacedTargetsRate() {
    rates.take(List.of(slack));
    rates.refused(slack);

    assertEquals(
        Duration.ofSeconds(2), rates.longestWait(List.of(slack)), "half of one send a second");
  }

  @Test
  void anUnpacedTargetThatRefusesIsPacedAtHalfOfOneSendASecond() {
    unpaced.refused(webhook);
    unpaced.take(List.of(webhook));

    assertTrue(unpaced.slows("webhook"), "its channel type may wait now");
    assertEquals(
        Duration.ofSeconds(2), unpaced.longestWait(List.of(webhook)), "half a send a second");
  }

  @Test
  void onlyTheUnpacedTargetThatRefusedIsPaced() {
    unpaced.refused(webhook);
    unpaced.take(List.of(webhook, otherWebhook));

    assertEquals(Duration.ZERO, unpaced.longestWait(List.of(otherWebhook)));
  }

  @Test
  void anUnpacedTargetThatGrewBackToOneSendASecondIsNotPacedAnyMore() {
    unpaced.refused(webhook);
    unpaced.take(List.of(webhook));

    nanos.addAndGet(Duration.ofMinutes(1).toNanos());

    assertFalse(unpaced.slows("webhook"), "back to one a second, it is not paced any more");
    assertEquals(Duration.ZERO, unpaced.longestWait(List.of(webhook)));
  }
}
