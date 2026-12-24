package org.openmetadata.service.lineage.analysis;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.openmetadata.schema.api.lineage.LineageStep;
import org.openmetadata.service.lineage.metrics.LineageMetrics;

/** Notes how long each step of one answer took, for whoever asks why it is slow. */
final class StepTimer {
  private static final double NANOS_PER_MILLI = 1_000_000.0;

  /** A step, which may read from search. */
  @FunctionalInterface
  interface Step<T> {
    T run() throws IOException;
  }

  private final List<LineageStep> steps = new ArrayList<>();

  <T> T time(final String name, final int items, final Step<T> step) throws IOException {
    final long started = System.nanoTime();
    final T result = step.run();
    final long nanos = System.nanoTime() - started;
    LineageMetrics.recordStep(name, Duration.ofNanos(nanos));
    steps.add(
        new LineageStep().withName(name).withMillis(nanos / NANOS_PER_MILLI).withItems(items));
    return result;
  }

  List<LineageStep> steps() {
    return steps;
  }
}
