package org.openmetadata.service.events.consumer;

import io.micrometer.core.instrument.Metrics;
import java.util.Locale;
import org.openmetadata.service.events.consumer.ledger.DestinationOutcome;

/**
 * What alert delivery counts about itself. A best-effort write absorbs its failure quietly, which is
 * right for delivery and wrong for operations, so each one counts what it absorbs. These are server
 * metrics; nothing is stored.
 */
public final class AlertTelemetry {

  public static final String DIAGNOSTIC_WRITE_FAILED = "diagnostic write failed";

  private static final String ABSORBED = "alert_absorbed";
  private static final String CHANNEL_OUTCOMES = "alert_channel_outcomes";
  private static final String DESTINATION_OUTCOMES = "alert_destination_outcomes";

  private AlertTelemetry() {}

  /** A best-effort write that failed and was absorbed, by what it was writing. */
  public static void absorbed(String what) {
    Metrics.counter(ABSORBED, "what", what).increment();
  }

  /** One per destination and turn: delivered, failed, or not attempted and why. */
  public static void destinationOutcome(DestinationOutcome outcome) {
    Metrics.counter(
            DESTINATION_OUTCOMES,
            "kind",
            outcome.kind().name().toLowerCase(Locale.ROOT),
            "cause",
            outcome.cause().name().toLowerCase(Locale.ROOT))
        .increment();
  }

  public static void channelOutcomes(int succeeded, int failed) {
    Metrics.counter(CHANNEL_OUTCOMES, "outcome", "success").increment(succeeded);
    Metrics.counter(CHANNEL_OUTCOMES, "outcome", "failed").increment(failed);
  }
}
