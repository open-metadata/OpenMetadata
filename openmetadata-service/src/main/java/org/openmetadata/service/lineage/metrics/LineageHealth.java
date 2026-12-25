package org.openmetadata.service.lineage.metrics;

import java.time.Duration;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import org.openmetadata.schema.type.LineageDetails;
import org.openmetadata.service.config.LineageConfiguration;
import org.openmetadata.service.lineage.metrics.RequestWindow.Totals;

/**
 * Whether lineage works well on this server, from what it did in the last minutes. It is worked out
 * when somebody asks, so nothing runs in between
 * (ADR:2026-12-24-lineage-flags-are-worked-out-when-asked-for).
 */
public final class LineageHealth {
  static final int FAILING_MINUTES = 5;
  static final int SLOW_MINUTES = 10;
  static final int CUT_SHORT_MINUTES = 30;
  static final int HOUR = 60;

  // The 95th percentile is over a limit exactly when more than 5% of requests are.
  private static final double SMALL_SHARE = 0.05;
  private static final double REJECTED_SHARE = 0.1;

  /** Fewer lookups than this in an hour do not say whether the cache is large enough. */
  private static final int ENOUGH_LOOKUPS = 10_000;

  private static final int MANY_EDGES = 100;

  /** The edges one source stated, and those it took back. */
  private record EdgeWindows(RequestWindow reported, RequestWindow removed) {}

  private final LineageConfiguration settings;
  private final LongSupplier clock;
  private final RequestWindow reads;
  private final RequestWindow writes;
  private final RequestWindow walks;
  private final RequestWindow lookups;
  private final RequestWindow failedCopies;
  private final Map<LineageDetails.Source, EdgeWindows> edges =
      new EnumMap<>(LineageDetails.Source.class);
  private volatile boolean cacheIsFull;
  private volatile long mismatchedAt;
  private volatile long mismatchedBefore;

  LineageHealth(final LineageConfiguration settings, final LongSupplier clock) {
    this.settings = settings;
    this.clock = clock;
    this.reads = new RequestWindow(clock, SLOW_MINUTES);
    this.writes = new RequestWindow(clock, SLOW_MINUTES);
    this.walks = new RequestWindow(clock, CUT_SHORT_MINUTES);
    this.lookups = new RequestWindow(clock, HOUR);
    this.failedCopies = new RequestWindow(clock, SLOW_MINUTES);
    for (final LineageDetails.Source source : LineageDetails.Source.values()) {
      edges.put(
          source, new EdgeWindows(new RequestWindow(clock, HOUR), new RequestWindow(clock, HOUR)));
    }
  }

  void recordRead(final boolean failed, final Duration took) {
    reads.record(failed, isSlowRead(took));
  }

  boolean isSlowRead(final Duration took) {
    return took.toMillis() > settings.getSlowReadMillis();
  }

  /** A batch is slow when its edges are: a large one takes long however fast each edge is. */
  void recordWrite(final boolean failed, final Duration took, final int edges) {
    writes.record(failed, took.dividedBy(edges).toMillis() > settings.getSlowWriteMillis());
  }

  void recordWalk(final boolean cutShort) {
    walks.record(cutShort, false);
  }

  void recordLookups(final int found, final int missing, final boolean full) {
    lookups.record(new Totals((long) found + missing, missing, 0));
    cacheIsFull = full;
  }

  void recordReported(final LineageDetails.Source source, final boolean rejected) {
    edges.get(source).reported().record(rejected, false);
  }

  void recordRemoved(final LineageDetails.Source source) {
    edges.get(source).removed().record(false, false);
  }

  void recordFailedCopy() {
    failedCopies.record(true, false);
  }

  void recordMismatch() {
    mismatchedBefore = mismatchedAt;
    mismatchedAt = clock.getAsLong();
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
    final Totals totals = window.all();
    return isEnough(totals) && (double) totals.slow() / totals.requests() > SMALL_SHARE;
  }

  boolean areAnswersCutShort() {
    final Totals totals = walks.all();
    return isEnough(totals) && share(totals) > SMALL_SHARE;
  }

  // A cache with room left misses what nobody asked for before, which more memory does not change.
  boolean isCacheTooSmall() {
    final Totals totals = lookups.all();
    return cacheIsFull && totals.requests() >= ENOUGH_LOOKUPS && share(totals) > 0.5;
  }

  boolean areEdgesRejected() {
    return edges.values().stream()
        .map(source -> source.reported().all())
        .anyMatch(totals -> isEnough(totals) && share(totals) > REJECTED_SHARE);
  }

  /** A copy that failed once is made again; copies that kept failing for minutes need a look. */
  boolean doCopiesKeepFailing() {
    final long lately = failedCopies.last(FAILING_MINUTES).failed();
    return lately > 0 && failedCopies.all().failed() > lately;
  }

  boolean cacheWasWrong() {
    return isWithin(mismatchedAt, TimeUnit.DAYS.toMillis(1));
  }

  boolean cacheWasWrongTwice() {
    return cacheWasWrong() && mismatchedAt - mismatchedBefore < TimeUnit.DAYS.toMillis(1);
  }

  /** A connector that loses access takes back what it reported before and reports little instead. */
  boolean isLineageVanishing() {
    return edges.values().stream()
        .anyMatch(
            source -> {
              final long removed = source.removed().all().requests();
              return removed >= MANY_EDGES && removed > source.reported().all().requests();
            });
  }

  private boolean isWithin(final long time, final long millis) {
    return time > 0 && clock.getAsLong() - time < millis;
  }

  private static double share(final Totals totals) {
    return (double) totals.failed() / totals.requests();
  }

  // One failure of two requests says little.
  private boolean isEnough(final Totals totals) {
    return totals.requests() >= settings.getFlagAfterRequests();
  }
}
