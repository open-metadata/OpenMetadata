package org.openmetadata.service.events.consumer.runtime;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.openmetadata.service.events.consumer.api.ConsumerKey;
import org.openmetadata.service.events.consumer.api.TimedConsumer;
import org.openmetadata.service.events.consumer.api.TimedTurn;
import org.openmetadata.service.events.consumer.api.TurnResult;

/** A timed consumer that counts its runs and keeps the previous run each was given. */
final class CountingTimedConsumer implements TimedConsumer {
  final AtomicInteger runs = new AtomicInteger();
  final List<Optional<Instant>> previousRuns = new CopyOnWriteArrayList<>();
  private final ConsumerKey key;
  private final Duration interval;

  CountingTimedConsumer(String key, Duration interval) {
    this.key = new ConsumerKey(key);
    this.interval = interval;
  }

  @Override
  public ConsumerKey key() {
    return key;
  }

  @Override
  public Duration interval() {
    return interval;
  }

  @Override
  public TurnResult run(TimedTurn turn) {
    runs.incrementAndGet();
    previousRuns.add(turn.previousRun());
    return new TurnResult.CaughtUp(Duration.ZERO);
  }
}
