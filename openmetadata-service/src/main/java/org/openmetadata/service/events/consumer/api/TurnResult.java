package org.openmetadata.service.events.consumer.api;

import java.time.Duration;
import java.time.Instant;

/** How a turn ended. */
public sealed interface TurnResult {
  /** Nothing left to read; {@code blockedOutside} is time spent waiting on destinations. */
  record CaughtUp(Duration blockedOutside) implements TurnResult {}

  /** Work remains; the consumer goes to the back of the backlog queue. */
  record MoreWork(Duration blockedOutside) implements TurnResult {}

  /** Nothing to do before this time: a rate limit or a retry time. The worker is given back. */
  record ParkedUntil(Instant when) implements TurnResult {}
}
