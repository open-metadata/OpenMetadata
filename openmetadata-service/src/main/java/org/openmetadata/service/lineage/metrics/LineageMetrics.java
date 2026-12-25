package org.openmetadata.service.lineage.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.IntSupplier;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.openmetadata.schema.api.lineage.LineageTruncation;
import org.openmetadata.schema.type.LineageDetails;
import org.openmetadata.service.config.LineageConfiguration;
import org.openmetadata.service.lineage.store.LineageStoreType;
import org.openmetadata.service.monitoring.MetricUtils;

/**
 * The only class that knows the names of the lineage metrics. Every label comes from a short fixed
 * list: an asset, user or connector name goes to the log, never here.
 */
public final class LineageMetrics {

  /** Who asked: a bot is a connector; an admin's reads skip the checks on each asset. */
  public enum Caller {
    CONNECTOR,
    ADMIN,
    PERSON
  }

  /** {@code REFUSED} is the caller's mistake or lack of access, so it is not a failure. */
  public enum Outcome {
    SUCCESS,
    REFUSED,
    FAILED;

    static Outcome ofStatus(final int status) {
      final Outcome answered = status >= 400 ? REFUSED : SUCCESS;
      return status >= 500 ? FAILED : answered;
    }
  }

  public enum EdgeResult {
    ADDED,
    UPDATED,
    UNCHANGED,
    REMOVED
  }

  /** A hop often takes less than the 10 ms the shared buckets start at. */
  private static final Duration[] STEP_BUCKETS =
      Stream.of(100, 500, 1_000, 5_000, 10_000, 50_000, 100_000, 500_000, 1_000_000)
          .map(micros -> Duration.ofNanos(micros * 1_000L))
          .toArray(Duration[]::new);

  private static final double[] WALK_BUCKETS = {10, 100, 1_000, 5_000, 10_000, 50_000};
  private static final double[] HOP_BUCKETS = {1, 2, 3, 5, 10, 50, 100, 1_000};

  /** The goals for a lineage read name 200 ms, which the shared buckets do not have. */
  private static final Duration[] READ_BUCKETS =
      Stream.concat(
              Arrays.stream(MetricUtils.LATENCY_SLA_BUCKETS), Stream.of(Duration.ofMillis(200)))
          .sorted()
          .toArray(Duration[]::new);

  private static volatile LineageMetrics instance;

  private final MeterRegistry registry;
  private final LineageHealth health;

  private LineageMetrics(final MeterRegistry registry, final LineageHealth health) {
    this.registry = registry;
    this.health = health;
    for (final LineageFlag flag : LineageFlag.values()) {
      Gauge.builder("lineage_flag_level", health, flag::levelIn)
          .description("0 when fine, 1 for a warning, 2 when critical")
          .tag("flag", label(flag))
          .register(registry);
    }
  }

  public static synchronized void initialize(
      final MeterRegistry registry, final LineageConfiguration settings) {
    if (instance == null) {
      instance =
          new LineageMetrics(registry, new LineageHealth(settings, System::currentTimeMillis));
    }
  }

  /** {@code endpoint} is the name of the resource method that answered. */
  public static void recordRead(
      final String endpoint, final Caller caller, final int status, final Duration took) {
    final LineageMetrics metrics = instance;
    if (metrics != null) {
      final Outcome outcome = Outcome.ofStatus(status);
      metrics.health.recordRead(outcome == Outcome.FAILED, took);
      Timer.builder("lineage_read_seconds")
          .tags("endpoint", endpoint, "caller", label(caller), "outcome", label(outcome))
          .serviceLevelObjectives(READ_BUCKETS)
          .register(metrics.registry)
          .record(took);
    }
  }

  /** {@code edges} is how many edges the request wrote, at least 1. */
  public static void recordWrite(
      final String operation,
      final Caller caller,
      final int status,
      final Duration took,
      final int edges) {
    final LineageMetrics metrics = instance;
    if (metrics != null) {
      final Outcome outcome = Outcome.ofStatus(status);
      metrics.health.recordWrite(outcome == Outcome.FAILED, took, edges);
      Timer.builder("lineage_write_seconds")
          .tags("operation", operation, "caller", label(caller), "outcome", label(outcome))
          .serviceLevelObjectives(MetricUtils.LATENCY_SLA_BUCKETS)
          .register(metrics.registry)
          .record(took);
    }
  }

  public static void countEdge(final LineageDetails.Source source, final EdgeResult result) {
    final LineageMetrics metrics = instance;
    if (metrics != null) {
      if (result == EdgeResult.REMOVED) {
        metrics.health.recordRemoved(named(source));
      } else {
        metrics.health.recordReported(named(source), false);
      }
      metrics
          .registry
          .counter(
              "lineage_write_edges_total", "source", named(source).value(), "result", label(result))
          .increment();
    }
  }

  private static LineageDetails.Source named(final LineageDetails.Source source) {
    return source == null ? LineageDetails.Source.MANUAL : source;
  }

  /** An edge of a batch was refused with this HTTP status. */
  public static void countRejected(final LineageDetails.Source source, final int status) {
    final LineageMetrics metrics = instance;
    if (metrics != null) {
      metrics.health.recordReported(named(source), true);
      metrics
          .registry
          .counter("lineage_write_rejected_total", "status", String.valueOf(status))
          .increment();
    }
  }

  /** A write ran again because it met a deadlock. */
  public static void countRetry() {
    final LineageMetrics metrics = instance;
    if (metrics != null) {
      metrics.registry.counter("lineage_write_retries_total").increment();
    }
  }

  /** One step of storing one edge, such as waiting for its lock. */
  public static <T> T timeWriteStep(final String step, final Supplier<T> work) {
    final LineageMetrics metrics = instance;
    return metrics == null
        ? work.get()
        : Timer.builder("lineage_write_step_seconds")
            .tag("step", step)
            .serviceLevelObjectives(STEP_BUCKETS)
            .register(metrics.registry)
            .record(work);
  }

  /** Whether a read that took this long counts as a slow one. */
  public static boolean isSlowRead(final Duration took) {
    final LineageMetrics metrics = instance;
    return metrics != null && metrics.health.isSlowRead(took);
  }

  /** One hop of a walk, read from {@code store}. */
  static <T> T timeHop(final LineageStoreType store, final Supplier<T> hop) {
    final long started = System.nanoTime();
    final T result = hop.get();
    recordStep("hop", store, Duration.ofNanos(System.nanoTime() - started));
    return result;
  }

  /** One step of answering a question, such as filtering or loading the rows of a page. */
  public static void recordStep(final String step, final Duration took) {
    recordStep(step, LineageStoreType.SQL, took);
  }

  private static void recordStep(
      final String step, final LineageStoreType store, final Duration took) {
    final LineageMetrics metrics = instance;
    if (metrics != null) {
      Timer.builder("lineage_read_step_seconds")
          .tags("step", step, "store", label(store))
          .serviceLevelObjectives(STEP_BUCKETS)
          .register(metrics.registry)
          .record(took);
    }
  }

  /** {@code hops} is how far from its start the walk got. */
  public static void recordWalk(
      final LineageStoreType store,
      final int assets,
      final int hops,
      final Optional<LineageTruncation> cutShortBy) {
    final LineageMetrics metrics = instance;
    if (metrics != null) {
      metrics.health.recordWalk(cutShortBy.isPresent());
      metrics.sizes("lineage_walk_nodes", store, WALK_BUCKETS).record(assets);
      metrics.sizes("lineage_walk_hops", store, HOP_BUCKETS).record(hops);
      cutShortBy.ifPresent(
          limit ->
              metrics
                  .registry
                  .counter("lineage_walk_truncated_total", "reason", limit.value())
                  .increment());
    }
  }

  private DistributionSummary sizes(
      final String name, final LineageStoreType store, final double[] buckets) {
    return DistributionSummary.builder(name)
        .tag("store", label(store))
        .serviceLevelObjectives(buckets)
        .register(registry);
  }

  /** Shows how full a cache is, for as long as the server runs. */
  public static void watchCache(
      final String cache, final LongSupplier bytes, final LongSupplier maxBytes) {
    final LineageMetrics metrics = instance;
    if (metrics != null) {
      watch(metrics, "lineage_cache_bytes", cache, bytes);
      watch(metrics, "lineage_cache_max_bytes", cache, maxBytes);
    }
  }

  private static void watch(
      final LineageMetrics metrics,
      final String name,
      final String cache,
      final LongSupplier value) {
    Gauge.builder(name, value, LongSupplier::getAsLong)
        .strongReference(true)
        .tag("cache", cache)
        .register(metrics.registry);
  }

  /** Shows how many changes are known to exist and have not been seen yet. */
  public static void watchGaps(final IntSupplier gaps) {
    final LineageMetrics metrics = instance;
    if (metrics != null) {
      Gauge.builder("lineage_change_gaps", gaps, IntSupplier::getAsInt)
          .strongReference(true)
          .register(metrics.registry);
    }
  }

  /** {@code full} is whether the cache has to drop entries to take new ones. */
  public static void countLookups(
      final String cache, final int found, final int missing, final boolean full) {
    final LineageMetrics metrics = instance;
    if (metrics != null) {
      metrics.health.recordLookups(found, missing, full);
      metrics.lookups(cache, "hit").increment(found);
      metrics.lookups(cache, "miss").increment(missing);
    }
  }

  private Counter lookups(final String cache, final String result) {
    return registry.counter("lineage_cache_requests_total", "cache", cache, "result", result);
  }

  public static void timeCatchUp(final Runnable catchUp) {
    final LineageMetrics metrics = instance;
    if (metrics == null) {
      catchUp.run();
    } else {
      Timer.builder("lineage_catch_up_seconds")
          .serviceLevelObjectives(STEP_BUCKETS)
          .register(metrics.registry)
          .record(catchUp);
    }
  }

  /** An entry of this cache had changed without the cache being told. */
  public static void countMismatch(final String cache) {
    final LineageMetrics metrics = instance;
    if (metrics != null) {
      metrics.health.recordMismatch();
      metrics.registry.counter("lineage_check_mismatch_total", "cache", cache).increment();
    }
  }

  /** Lineage is stored, but search could not be told. RDF has counters of its own. */
  public static void countFailedCopy() {
    final LineageMetrics metrics = instance;
    if (metrics != null) {
      metrics.health.recordFailedCopy();
      metrics
          .registry
          .counter("lineage_projection_failures_total", "projection", "search")
          .increment();
    }
  }

  /** What is wrong with lineage on this server, or nothing. */
  public static List<LineageFlag> raisedFlags() {
    final LineageMetrics metrics = instance;
    return metrics == null ? List.of() : metrics.health.raised();
  }

  private static String label(final Enum<?> value) {
    return value.name().toLowerCase(Locale.ROOT);
  }
}
