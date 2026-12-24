package org.openmetadata.service.lineage.metrics;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;
import org.openmetadata.schema.type.LineageDetails;
import org.openmetadata.service.config.LineageConfiguration;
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
      final LineageDetails.Source named = source == null ? LineageDetails.Source.MANUAL : source;
      metrics
          .registry
          .counter("lineage_write_edges_total", "source", named.value(), "result", label(result))
          .increment();
    }
  }

  /** An edge of a batch was refused with this HTTP status. */
  public static void countRejected(final int status) {
    final LineageMetrics metrics = instance;
    if (metrics != null) {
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

  /** What is wrong with lineage on this server, or nothing. */
  public static List<LineageFlag> raisedFlags() {
    final LineageMetrics metrics = instance;
    return metrics == null ? List.of() : metrics.health.raised();
  }

  private static String label(final Enum<?> value) {
    return value.name().toLowerCase(Locale.ROOT);
  }
}
