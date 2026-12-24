package org.openmetadata.service.lineage.analysis;

import static java.util.stream.Collectors.joining;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.api.lineage.LineageStep;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.service.lineage.metrics.LineageMetrics;

/** Notes how long each step of one answer took, for whoever asks why it is slow. */
@Slf4j
final class StepTimer {
  private static final int ROOTS_NAMED = 5;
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

  /** Nobody can ask for the steps of an answer that is over, so a slow one leaves them in the log. */
  void logIfSlow(final List<EntityReference> roots) {
    final double millis = steps.stream().mapToDouble(LineageStep::getMillis).sum();
    if (LineageMetrics.isSlowRead(Duration.ofNanos((long) (millis * NANOS_PER_MILLI)))) {
      LOG.warn(
          "Slow lineage answer for {}: {}",
          roots.stream().map(EntityReference::getFullyQualifiedName).limit(ROOTS_NAMED).toList(),
          steps.stream()
              .map(step -> "%s %.0f ms".formatted(step.getName(), step.getMillis()))
              .collect(joining(", ")));
    }
  }

  List<LineageStep> steps() {
    return steps;
  }
}
