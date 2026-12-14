package org.openmetadata.service.alerting.delivery;

import java.time.Duration;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.LongSupplier;
import org.openmetadata.service.resources.settings.SettingsCache;

/**
 * The buckets of every paced target this server sends to, by target identity, in a cache of
 * bounded size: the least recently used target is forgotten first, and starts again at its full
 * rate. A target whose channel type has no rate is not paced until it refuses a send: it is then
 * paced from one send a second, halved, until it has grown back to that.
 */
public final class TargetRates {
  static final int MOST_TARGETS = 10_000;
  static final double AFTER_REFUSAL = 1.0;
  static final Duration SETTINGS_READ_EVERY = Duration.ofSeconds(10);
  private static final TargetRates SHARED =
      new TargetRates(
          new ConfiguredRates(
              SETTINGS_READ_EVERY, SettingsCache::alertDeliverySettings, System::nanoTime),
          System::nanoTime);

  private final Function<String, Optional<Double>> ratePerChannelType;
  private final LongSupplier nanos;
  private final Map<Object, TargetBucket> buckets = boundedBuckets();
  private final Map<Paced, TargetBucket> slowed = boundedBuckets();

  public TargetRates(Function<String, Optional<Double>> ratePerChannelType, LongSupplier nanos) {
    this.ratePerChannelType = ratePerChannelType;
    this.nanos = nanos;
  }

  /** This server's buckets, at the rates the alert delivery settings give each channel type. */
  public static TargetRates shared() {
    return SHARED;
  }

  /** Whether sends of this channel type are paced. */
  public boolean paces(String channelType) {
    return ratePerChannelType.apply(channelType).isPresent();
  }

  /** Whether any send of this channel type may have to wait: it is paced, or a target refused. */
  public synchronized boolean slows(String channelType) {
    slowed.entrySet().removeIf(entry -> entry.getValue().recovered());
    return paces(channelType)
        || slowed.keySet().stream().anyMatch(target -> target.channelType().equals(channelType));
  }

  /** A paced target: its channel type and its identity. */
  public record Paced(String channelType, Object identity) {}

  /** The longest any of the targets would wait for its next send; zero when all can go now. */
  public Duration longestWait(Collection<Paced> targets) {
    return targets.stream()
        .map(this::bucket)
        .flatMap(Optional::stream)
        .map(TargetBucket::waitFor)
        .max(Duration::compareTo)
        .orElse(Duration.ZERO);
  }

  /** Takes one permit of each target, for a send that goes now. */
  public void take(Collection<Paced> targets) {
    targets.stream().map(this::bucket).flatMap(Optional::stream).forEach(TargetBucket::take);
  }

  /** The target refused a send: its rate halves, from one a second when it was not paced. */
  public synchronized void refused(Paced target) {
    bucket(target)
        .orElseGet(() -> slowed.computeIfAbsent(target, ignored -> newBucket(AFTER_REFUSAL)))
        .refused();
  }

  private synchronized Optional<TargetBucket> bucket(Paced target) {
    Optional<Double> rate = ratePerChannelType.apply(target.channelType());
    return rate.isPresent() ? Optional.of(configured(target, rate.get())) : slowedBy(target);
  }

  // A bucket made for another rate than the one configured now starts again at the new rate.
  private TargetBucket configured(Paced target, double rate) {
    TargetBucket bucket = buckets.get(target);
    if (bucket == null || bucket.configured() != rate) {
      bucket = newBucket(rate);
      buckets.put(target, bucket);
    }
    return bucket;
  }

  // An unpaced target that refused is paced until it has grown back to one send a second.
  private Optional<TargetBucket> slowedBy(Paced target) {
    Optional<TargetBucket> bucket = Optional.ofNullable(slowed.get(target));
    if (bucket.isPresent() && bucket.get().recovered()) {
      slowed.remove(target);
      bucket = Optional.empty();
    }
    return bucket;
  }

  private TargetBucket newBucket(double rate) {
    return new TargetBucket(rate, nanos);
  }

  private static <K> Map<K, TargetBucket> boundedBuckets() {
    return new LinkedHashMap<>(16, 0.75f, true) {
      @Override
      protected boolean removeEldestEntry(Map.Entry<K, TargetBucket> eldest) {
        return size() > MOST_TARGETS;
      }
    };
  }
}
