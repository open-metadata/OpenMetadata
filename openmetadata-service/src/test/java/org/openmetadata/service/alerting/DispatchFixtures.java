package org.openmetadata.service.alerting;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.service.alerting.channel.Destination;
import org.openmetadata.service.alerting.consumer.AlertParts;
import org.openmetadata.service.alerting.delivery.TargetRates;

/** Dispatches over destinations a test holds, opened for each turn as the alert's own are. */
public final class DispatchFixtures {
  /** No channel type has a rate, the clock stands still and a wait takes no time. */
  public static final AlertDispatch.Pacing UNPACED =
      new AlertDispatch.Pacing(
          new TargetRates(type -> Optional.empty(), () -> 0L), false, wait -> {});

  private DispatchFixtures() {}

  /** Opens a dispatch over {@code destinations}, in this order, paced as {@code pacing} says. */
  public static AlertParts.DispatchOpener over(
      AlertDispatch.Pacing pacing, List<? extends Destination<ChangeEvent>> destinations) {
    Map<UUID, Destination<ChangeEvent>> byId = new LinkedHashMap<>();
    destinations.forEach(
        destination -> byId.put(destination.getSubscriptionDestination().getId(), destination));
    return (alert, ledger, held, failures) ->
        new AlertDispatch(alert, ledger, byId, held, failures, pacing);
  }
}
