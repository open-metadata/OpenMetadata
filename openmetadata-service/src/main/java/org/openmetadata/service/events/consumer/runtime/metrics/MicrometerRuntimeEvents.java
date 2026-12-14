package org.openmetadata.service.events.consumer.runtime.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.openmetadata.service.events.consumer.api.ConsumerKey;
import org.openmetadata.service.events.consumer.runtime.RuntimeEvents;

/**
 * Publishes what the runtime reports as metrics, tagged with the consumer's key where one applies.
 * A forgotten consumer's series are removed with it.
 */
public final class MicrometerRuntimeEvents implements RuntimeEvents {
  private static final String CONSUMER = "consumer";
  private final MeterRegistry registry;
  private final Map<ConsumerKey, AtomicLong[]> lag = new ConcurrentHashMap<>();
  private final Timer pickup;
  private final Timer renew;
  private final Counter gaps;
  private final Counter failovers;
  private final Counter scans;
  private final Counter oldSchedulerCheckIns;
  private final AtomicLong notRunnable = new AtomicLong();

  public MicrometerRuntimeEvents(MeterRegistry registry) {
    this.registry = registry;
    this.pickup =
        Timer.builder("consumer.pickup")
            .description("Time from a change event being stored to a consumer reading it")
            .publishPercentileHistogram()
            .register(registry);
    this.renew = Timer.builder("consumer.renew").register(registry);
    this.gaps = Counter.builder("consumer.offset.gaps").register(registry);
    this.failovers = Counter.builder("consumer.failovers").register(registry);
    this.scans = Counter.builder("consumer.scans").register(registry);
    this.oldSchedulerCheckIns =
        Counter.builder("consumer.old.scheduler.checkins")
            .description("Check-ins of the previous release's alert scheduler seen by this server")
            .register(registry);
    Gauge.builder("consumer.not.runnable", notRunnable, AtomicLong::get)
        .description("Consumers a source lists that this server cannot build")
        .register(registry);
  }

  @Override
  public void scanned() {
    scans.increment();
  }

  @Override
  public void turnEnded(ConsumerKey key, String result, Duration took) {
    Timer.builder("consumer.turn")
        .tags(CONSUMER, key.value(), "result", result)
        .register(registry)
        .record(took);
  }

  @Override
  public void queueWaited(ConsumerKey key, String queue, Duration waited) {
    Timer.builder("consumer.queue.wait").tags("queue", queue).register(registry).record(waited);
  }

  @Override
  public void skipped(ConsumerKey key) {
    Counter.builder("consumer.turns.skipped")
        .tags(CONSUMER, key.value())
        .register(registry)
        .increment();
  }

  @Override
  public void lost(ConsumerKey key, String reason) {
    Counter.builder("consumer.turns.lost")
        .tags(CONSUMER, key.value(), "reason", reason)
        .register(registry)
        .increment();
  }

  @Override
  public void renewed(Duration took) {
    renew.record(took);
  }

  @Override
  public void setAside(ConsumerKey key) {
    Counter.builder("consumer.events.set.aside")
        .tags(CONSUMER, key.value())
        .register(registry)
        .increment();
  }

  @Override
  public void lostToRetention(ConsumerKey key, long events) {
    Counter.builder("consumer.events.lost.to.retention")
        .tags(CONSUMER, key.value())
        .register(registry)
        .increment(events);
  }

  @Override
  public void lag(ConsumerKey key, long events, Duration age) {
    AtomicLong[] gauges = lag.computeIfAbsent(key, this::registerLag);
    gauges[0].set(events);
    gauges[1].set(age.toSeconds());
  }

  @Override
  public void pickedUp(Duration age) {
    pickup.record(age);
  }

  @Override
  public void offsetGapSteppedOver() {
    gaps.increment();
  }

  @Override
  public void failover() {
    failovers.increment();
  }

  @Override
  public void consumersNotRunnable(int count) {
    notRunnable.set(count);
  }

  @Override
  public void oldSchedulerCheckedIn() {
    oldSchedulerCheckIns.increment();
  }

  @Override
  public void forgotten(ConsumerKey key) {
    lag.remove(key);
    registry.getMeters().stream()
        .filter(meter -> key.value().equals(meter.getId().getTag(CONSUMER)))
        .toList()
        .forEach(registry::remove);
  }

  private AtomicLong[] registerLag(ConsumerKey key) {
    AtomicLong events = new AtomicLong();
    AtomicLong seconds = new AtomicLong();
    Tags tags = Tags.of(CONSUMER, key.value());
    Gauge.builder("consumer.lag.events", events, AtomicLong::get).tags(tags).register(registry);
    Gauge.builder("consumer.lag.seconds", seconds, AtomicLong::get).tags(tags).register(registry);
    return new AtomicLong[] {events, seconds};
  }
}
