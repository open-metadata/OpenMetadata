package org.openmetadata.service.alerting.delivery;

import java.time.Duration;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import org.openmetadata.schema.configuration.AlertDeliverySettings;
import org.openmetadata.schema.configuration.MessagesPerSecond;

/**
 * The rate of each channel type from the alert delivery settings, read again at most once every
 * {@code every}, not on every pacing check: an unset setting is not cached by the settings cache,
 * so each check would read the database. An admin's change applies within {@code every}.
 */
final class ConfiguredRates implements Function<String, Optional<Double>> {
  private final long everyNanos;
  private final Supplier<AlertDeliverySettings> read;
  private final LongSupplier nanos;
  private volatile AlertDeliverySettings settings;
  private volatile long readAt;

  ConfiguredRates(Duration every, Supplier<AlertDeliverySettings> read, LongSupplier nanos) {
    this.everyNanos = every.toNanos();
    this.read = read;
    this.nanos = nanos;
  }

  // A rate of zero or below, stored before the settings were checked on write, would pace its
  // channel type to one message, ever: such a channel type is not paced.
  @Override
  public Optional<Double> apply(String channelType) {
    MessagesPerSecond rates = current().getMessagesPerSecond();
    return Optional.ofNullable(
            rates == null ? null : rates.getAdditionalProperties().get(channelType))
        .filter(rate -> rate > 0);
  }

  // Two checks racing past the expiry both read; either answer is current.
  private AlertDeliverySettings current() {
    long now = nanos.getAsLong();
    AlertDeliverySettings known = settings;
    if (known == null || now - readAt >= everyNanos) {
      known = read.get();
      settings = known;
      readAt = now;
    }
    return known;
  }
}
