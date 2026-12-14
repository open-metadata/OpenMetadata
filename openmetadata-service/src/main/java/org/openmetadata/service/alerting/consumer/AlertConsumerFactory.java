package org.openmetadata.service.alerting.consumer;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.service.events.consumer.bootstrap.ServerContext;

/**
 * The consumer an alert can name in its {@code className}, by an id that never changes once
 * released. Factories are found with {@code ServiceLoader}, so a distribution adds its consumers
 * by listing a factory in its {@code META-INF/services}; a factory's constructor does nothing, and
 * a factory whose work needs the server's parts gets them through {@link #on}.
 *
 * <p>The runtime drives every alert: it reads the alert's events, keeps its position, and gives
 * the consumer one {@link AlertTurn} at a time. An {@link AlertConsumerKind#EVENTS} factory needs
 * nothing more: each event is matched and sent through the alert's channels. A {@link
 * AlertConsumerKind#BATCHES} factory handles each batch itself, and a {@link
 * AlertConsumerKind#TIMED} one makes its own work on an interval.
 */
public interface AlertConsumerFactory {
  /** The id an alert names this consumer by. */
  String id();

  /** Other names an alert may hold for it: the class names it was once stored under. */
  default Set<String> aliases() {
    return Set.of();
  }

  AlertConsumerKind kind();

  /**
   * This factory as {@code server} runs its alerts. The server asks once, when it builds its alert
   * consumers; a factory that needs nothing of the server is itself.
   */
  default AlertConsumerFactory on(ServerContext server) {
    return this;
  }

  /** For {@link AlertConsumerKind#BATCHES}: handles one batch, in the order the events happened. */
  default void handle(AlertTurn turn, List<ChangeEvent> events) {
    throw new UnsupportedOperationException(id() + " does not handle batches");
  }

  /** For {@link AlertConsumerKind#TIMED}: how often the alert runs. */
  default Duration interval(EventSubscription alert) {
    throw new UnsupportedOperationException(id() + " is not timed");
  }

  /**
   * For {@link AlertConsumerKind#TIMED}: the alert's work for the window from {@code from} to
   * {@code to}. The first run, with no run before it, gets one interval back.
   */
  default void run(AlertTurn turn, Instant from, Instant to) {
    throw new UnsupportedOperationException(id() + " is not timed");
  }
}
