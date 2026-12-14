package org.openmetadata.service.events.consumer.api;

import java.time.Instant;
import java.util.Optional;

/** A turn of a {@link TimedConsumer}. */
public interface TimedTurn extends Turn {
  /** When the previous run ended, on the database's clock; empty on the first run. */
  Optional<Instant> previousRun();
}
