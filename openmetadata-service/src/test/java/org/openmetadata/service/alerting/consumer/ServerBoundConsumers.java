package org.openmetadata.service.alerting.consumer;

import java.time.Duration;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.service.events.consumer.bootstrap.ServerContext;

/**
 * A consumer another distribution adds, found with {@code ServiceLoader} as its are, whose work
 * needs the server it runs on: the one the server gave it, or none before.
 */
public final class ServerBoundConsumers implements AlertConsumerFactory {
  static final String ID = "test.serverBound";

  private final ServerContext server;

  public ServerBoundConsumers() {
    this(null);
  }

  private ServerBoundConsumers(ServerContext server) {
    this.server = server;
  }

  ServerContext server() {
    return server;
  }

  @Override
  public String id() {
    return ID;
  }

  @Override
  public AlertConsumerKind kind() {
    return AlertConsumerKind.TIMED;
  }

  @Override
  public Duration interval(EventSubscription alert) {
    return Duration.ofMinutes(1);
  }

  @Override
  public AlertConsumerFactory on(ServerContext server) {
    return new ServerBoundConsumers(server);
  }
}
