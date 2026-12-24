package org.openmetadata.service.lineage.metrics;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.function.LongSupplier;
import org.openmetadata.service.config.LineageConfiguration;
import org.openmetadata.service.lineage.metrics.RequestWindow.Totals;

/**
 * Whether lineage works well on this server, from the requests it answered in the last minutes. It
 * is worked out when somebody asks, so nothing runs in between
 * (ADR:2026-12-24-lineage-flags-are-worked-out-when-asked-for).
 */
public final class LineageHealth {
  static final int FAILING_MINUTES = 5;

  // The 95th percentile is over a limit exactly when more than 5% of requests are.
  private static final double SLOW_SHARE = 0.05;

  private final LineageConfiguration settings;
  private final RequestWindow reads;
  private final RequestWindow writes;

  LineageHealth(final LineageConfiguration settings, final LongSupplier clock) {
    this.settings = settings;
    this.reads = new RequestWindow(clock);
    this.writes = new RequestWindow(clock);
  }

  void recordRead(final boolean failed, final Duration took) {
    reads.record(failed, took.toMillis() > settings.getSlowReadMillis());
  }

  /** A batch is slow when its edges are: a large one takes long however fast each edge is. */
  void recordWrite(final boolean failed, final Duration took, final int edges) {
    writes.record(failed, took.dividedBy(edges).toMillis() > settings.getSlowWriteMillis());
  }

  public List<LineageFlag> raised() {
    return Arrays.stream(LineageFlag.values()).filter(flag -> flag.isRaised(this)).toList();
  }

  RequestWindow reads() {
    return reads;
  }

  RequestWindow writes() {
    return writes;
  }

  boolean isFailing(final RequestWindow window) {
    final Totals totals = window.last(FAILING_MINUTES);
    return isEnough(totals)
        && totals.failed() * 100.0 / totals.requests() > settings.getFailingPercent();
  }

  boolean isSlow(final RequestWindow window) {
    final Totals totals = window.last(RequestWindow.MINUTES);
    return isEnough(totals) && (double) totals.slow() / totals.requests() > SLOW_SHARE;
  }

  // One failure of two requests says little.
  private boolean isEnough(final Totals totals) {
    return totals.requests() >= settings.getFlagAfterRequests();
  }
}
