package org.openmetadata.service.alerting.consumer;

import java.util.Set;

/** The consumer of every alert that names none: each event its rules let through is sent. */
public final class NotificationConsumers implements AlertConsumerFactory {
  @Override
  public String id() {
    return AlertConsumerFactories.DEFAULT;
  }

  @Override
  public Set<String> aliases() {
    return Set.of("org.openmetadata.service.apps.bundles.changeEvent.AlertPublisher");
  }

  @Override
  public AlertConsumerKind kind() {
    return AlertConsumerKind.EVENTS;
  }
}
