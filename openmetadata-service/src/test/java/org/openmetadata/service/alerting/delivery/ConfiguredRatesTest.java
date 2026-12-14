package org.openmetadata.service.alerting.delivery;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.schema.configuration.AlertDeliverySettings;
import org.openmetadata.schema.configuration.MessagesPerSecond;

/** The delivery settings are read once for every check within 10 seconds, then read again. */
class ConfiguredRatesTest {
  private final AtomicLong nanos = new AtomicLong();
  private final AtomicInteger reads = new AtomicInteger();
  private double slackRate = 1.0;
  private final ConfiguredRates rates =
      new ConfiguredRates(TargetRates.SETTINGS_READ_EVERY, this::read, nanos::get);

  @Test
  void checksWithinTenSecondsReadTheSettingsOnce() {
    rates.apply("Slack");
    nanos.addAndGet(Duration.ofSeconds(9).toNanos());
    rates.apply("Slack");

    assertEquals(1, reads.get());
  }

  @Test
  void anAdminsChangeAppliesOnceTenSecondsHavePassed() {
    assertEquals(Optional.of(1.0), rates.apply("Slack"));
    slackRate = 0.5;
    nanos.addAndGet(Duration.ofSeconds(10).toNanos());

    assertEquals(Optional.of(0.5), rates.apply("Slack"));
    assertEquals(2, reads.get());
  }

  @Test
  void aChannelTypeWithoutARateIsNotPaced() {
    assertEquals(Optional.empty(), rates.apply("Webhook"));
  }

  @ParameterizedTest(name = "a rate of {0}")
  @ValueSource(doubles = {0.0, -1.0})
  void aChannelTypeWhoseRateIsNotAboveZeroIsNotPaced(double stored) {
    slackRate = stored;

    assertEquals(Optional.empty(), rates.apply("Slack"), "a rate not above zero paces nothing");
  }

  private AlertDeliverySettings read() {
    reads.incrementAndGet();
    MessagesPerSecond perType = new MessagesPerSecond();
    perType.setAdditionalProperty("Slack", slackRate);
    return new AlertDeliverySettings().withMessagesPerSecond(perType);
  }
}
