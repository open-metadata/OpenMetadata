package org.openmetadata.service.alerting.consumer;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import org.jdbi.v3.core.Jdbi;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.service.events.consumer.api.ChangeEventConsumer;
import org.openmetadata.service.events.consumer.api.ConsumerDefinition;
import org.openmetadata.service.events.consumer.api.ConsumerKey;
import org.openmetadata.service.events.consumer.api.ConsumerSource;
import org.openmetadata.service.events.consumer.api.Priority;
import org.openmetadata.service.events.consumer.bootstrap.ServerContext;

/**
 * Every enabled alert, by id and version, read from the alert table's generated columns without
 * parsing a row. An alert is built when it appears or its version moves, through the factory its
 * {@code className} names, as this server runs it; one naming a consumer nothing answers to is not
 * built.
 */
public final class AlertConsumerSource implements ConsumerSource {
  private final Jdbi jdbi;
  private final AlertParts parts;
  private final Function<String, Optional<AlertConsumerFactory>> factories;

  public AlertConsumerSource(ServerContext server, AlertParts parts) {
    this.jdbi = server.jdbi();
    this.parts = parts;
    this.factories = AlertConsumerFactories.on(server);
  }

  @Override
  public List<ConsumerDefinition> list() {
    return jdbi.withHandle(
        handle ->
            handle
                .createQuery(
                    "SELECT id, updatedAt FROM event_subscription_entity WHERE enabled = TRUE")
                .map(
                    (rs, ctx) ->
                        new ConsumerDefinition(
                            new ConsumerKey(rs.getString(1)),
                            String.valueOf(rs.getLong(2)),
                            Priority.STANDARD))
                .list());
  }

  @Override
  public ChangeEventConsumer build(ConsumerDefinition definition) {
    EventSubscription alert = parts.alertOrNull().apply(UUID.fromString(definition.key().value()));
    if (alert == null) {
      throw new IllegalStateException("Alert " + definition.key().value() + " is gone");
    }
    AlertConsumerFactory factory =
        factories
            .apply(alert.getClassName())
            .orElseThrow(
                () ->
                    new IllegalStateException(
                        "No alert consumer is registered as " + alert.getClassName()));
    return factory.kind() == AlertConsumerKind.TIMED
        ? new AlertTimedConsumer(alert, factory, parts)
        : new AlertLogConsumer(alert, factory, parts);
  }
}
