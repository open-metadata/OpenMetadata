package org.openmetadata.service.events.consumer.runtime;

import java.time.Duration;
import org.openmetadata.service.events.consumer.api.ConsumerKey;

/** What the runtime tells the outside. Every method has a default that does nothing. */
public interface RuntimeEvents {
  RuntimeEvents NONE = new RuntimeEvents() {};

  /** One scan round ran: the idle cost of the runtime is these rounds and what they read. */
  default void scanned() {}

  default void turnEnded(ConsumerKey key, String result, Duration took) {}

  default void queueWaited(ConsumerKey key, String queue, Duration waited) {}

  /** Another server held the consumer's lease. */
  default void skipped(ConsumerKey key) {}

  /** A turn lost its lease: a refused commit or a failed renewal. */
  default void lost(ConsumerKey key, String reason) {}

  default void renewed(Duration took) {}

  default void setAside(ConsumerKey key) {}

  default void lostToRetention(ConsumerKey key, long events) {}

  default void lag(ConsumerKey key, long events, Duration age) {}

  default void pickedUp(Duration age) {}

  default void offsetGapSteppedOver() {}

  default void failover() {}

  /** Consumers a source lists that this server cannot build: none of their turns runs here. */
  default void consumersNotRunnable(int count) {}

  /** A consumer's series are no longer published: it was deleted. */
  default void forgotten(ConsumerKey key) {}

  /** A new check-in of the previous release's alert scheduler was seen. */
  default void oldSchedulerCheckedIn() {}
}
