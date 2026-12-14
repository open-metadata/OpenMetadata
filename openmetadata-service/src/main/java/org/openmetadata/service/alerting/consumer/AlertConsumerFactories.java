package org.openmetadata.service.alerting.consumer;

import com.google.common.annotations.VisibleForTesting;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.function.Function;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.service.events.consumer.bootstrap.ServerContext;

/**
 * Every consumer this server can run for an alert, by id and by alias. Consumers are registered,
 * never guessed: an alert naming a consumer nothing here answers to is not run by another instead.
 */
public final class AlertConsumerFactories {
  /** The consumer of an alert that names none: it sends the alert's notifications. */
  public static final String DEFAULT = "alert";

  private static final Map<String, AlertConsumerFactory> REGISTERED =
      index(ServiceLoader.load(AlertConsumerFactory.class));

  private AlertConsumerFactories() {}

  /** Every id and alias this server answers to. */
  public static Set<String> names() {
    return REGISTERED.keySet();
  }

  /** The factory an alert's {@code className} names; an alert naming none gets the default. */
  public static Optional<AlertConsumerFactory> find(String idOrAlias) {
    return Optional.ofNullable(REGISTERED.get(idOrAlias == null ? DEFAULT : idOrAlias));
  }

  /**
   * The factory an alert's {@code className} names, as {@code server} runs it: each registered
   * factory is given the server once, here.
   */
  public static Function<String, Optional<AlertConsumerFactory>> on(ServerContext server) {
    Map<AlertConsumerFactory, AlertConsumerFactory> onTheServer = new IdentityHashMap<>();
    REGISTERED.values().forEach(factory -> onTheServer.computeIfAbsent(factory, f -> f.on(server)));
    return idOrAlias -> find(idOrAlias).map(onTheServer::get);
  }

  /**
   * Whether the alert's consumer reads change events; a timed one makes its own work. An alert
   * naming no registered consumer is counted as one that reads them, as it always was.
   */
  public static boolean readsChangeEvents(EventSubscription alert) {
    return find(alert.getClassName())
        .map(factory -> factory.kind() != AlertConsumerKind.TIMED)
        .orElse(true);
  }

  /** The id of the consumer an id or alias names, as an alert stores it. */
  public static Optional<String> idOf(String idOrAlias) {
    return find(idOrAlias).map(AlertConsumerFactory::id);
  }

  /** Every id and alias to its factory; two factories answering to one name are refused. */
  @VisibleForTesting
  static Map<String, AlertConsumerFactory> index(Iterable<AlertConsumerFactory> factories) {
    Map<String, AlertConsumerFactory> byName = new LinkedHashMap<>();
    for (AlertConsumerFactory factory : factories) {
      register(byName, factory.id(), factory);
      factory.aliases().forEach(alias -> register(byName, alias, factory));
    }
    return Map.copyOf(byName);
  }

  private static void register(
      Map<String, AlertConsumerFactory> byName, String name, AlertConsumerFactory factory) {
    AlertConsumerFactory other = byName.putIfAbsent(name, factory);
    if (other != null) {
      throw new IllegalStateException(
          "Two alert consumers answer to %s: %s and %s"
              .formatted(name, other.getClass().getName(), factory.getClass().getName()));
    }
  }
}
