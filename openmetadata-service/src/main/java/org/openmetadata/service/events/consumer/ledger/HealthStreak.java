package org.openmetadata.service.events.consumer.ledger;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.openmetadata.schema.entity.events.DestinationHealth;
import org.openmetadata.schema.entity.events.SubscriptionStatus;

/**
 * Counts, per destination, the turns in a row that failed and since when. A turn that delivered,
 * or in which the destination was not attempted, ends the run: not being attempted is not failing.
 */
public final class HealthStreak {

  private HealthStreak() {}

  public static DestinationHealth after(
      DestinationHealth previous, DestinationOutcome outcomeOfThisTurn) {
    SubscriptionStatus statusOfThisTurn = outcomeOfThisTurn.status();
    DestinationHealth result = new DestinationHealth().withStatus(statusOfThisTurn);
    if (outcomeOfThisTurn.kind() == DestinationOutcome.Kind.FAILED) {
      result
          .withConsecutiveFailedTicks(failedTurnsBefore(previous) + 1)
          .withFailingSince(failingSince(previous, statusOfThisTurn));
      sayForHowLong(result);
    } else {
      result.withConsecutiveFailedTicks(0);
    }
    return result;
  }

  // The status is the last turn's, as its shape expects, so an endpoint that fails every turn
  // would read like one that failed once. The reason says for how long it has been failing.
  private static void sayForHowLong(DestinationHealth failing) {
    boolean notTheFirstTurn = failing.getConsecutiveFailedTicks() > 1;
    if (notTheFirstTurn && failing.getFailingSince() != null) {
      String since =
          Instant.ofEpochMilli(failing.getFailingSince())
              .truncatedTo(ChronoUnit.MINUTES)
              .toString();
      SubscriptionStatus status = failing.getStatus();
      status.withLastFailedReason(
          String.format(
              "%s, failed %d times in a row since %s",
              status.getLastFailedReason(), failing.getConsecutiveFailedTicks(), since));
    }
  }

  private static int failedTurnsBefore(DestinationHealth previous) {
    boolean wasFailing = previous != null && previous.getConsecutiveFailedTicks() != null;
    return wasFailing ? previous.getConsecutiveFailedTicks() : 0;
  }

  private static Long failingSince(DestinationHealth previous, SubscriptionStatus status) {
    boolean alreadyFailing = previous != null && previous.getFailingSince() != null;
    return alreadyFailing ? previous.getFailingSince() : status.getTimestamp();
  }
}
