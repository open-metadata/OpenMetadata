package org.openmetadata.service.governance.workflows.trigger;

import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.Tag;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/** The starts waiting to be retried, by status, as the retrier last read them. */
final class PendingStartGauges {
  private static final Map<String, AtomicLong> PENDING = new ConcurrentHashMap<>();

  private PendingStartGauges() {}

  static void pending(Map<String, Long> byStatus) {
    PENDING.keySet().forEach(status -> gauge(status).set(byStatus.getOrDefault(status, 0L)));
    byStatus.forEach((status, count) -> gauge(status).set(count));
  }

  private static AtomicLong gauge(String status) {
    return PENDING.computeIfAbsent(
        status,
        key ->
            Metrics.gauge(
                "workflow.pending.starts", List.of(Tag.of("status", key)), new AtomicLong()));
  }
}
