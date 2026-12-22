package org.openmetadata.mcp;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.Tags;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import org.openmetadata.mcp.tools.DefaultToolContext;
import org.openmetadata.schema.entity.app.mcp.McpToolCallUsage;
import org.openmetadata.service.monitoring.MetricUtils;

/**
 * Prometheus metrics for MCP tool calls, on the global registry the Prometheus endpoint reads. The
 * tool tag only takes registered names, because the SDK rejects an unknown tool before any handler
 * runs. ADR:2026-12-17-mcp-tool-call-metrics-carry-no-user-tag
 */
final class McpToolMetrics {
  static final String CALLS = "mcp.tool.calls";
  static final String DURATION = "mcp.tool.duration";
  static final String TOOL_TAG = "tool";
  static final String OUTCOME_TAG = "outcome";
  static final String ERROR_CATEGORY_TAG = "error_category";
  static final String SUCCESS = "success";
  static final String ERROR = "error";
  static final String NO_CATEGORY = "none";

  private McpToolMetrics() {}

  /** Counts every call. A call that threw has no outcome and counts as an error. */
  static void count(String toolName, DefaultToolContext.CallToolOutcome outcome) {
    Counter.builder(CALLS)
        .description("MCP tool calls")
        .tags(tagsFor(toolName, outcome))
        .register(Metrics.globalRegistry)
        .increment();
  }

  /**
   * Times a call that reached its tool. A refusal (read-only mode, a disabled tool, the rate limit)
   * answers in no time, so timing it would pull the latency down while a client loops.
   */
  static DefaultToolContext.CallToolOutcome timed(
      String toolName, DefaultToolContext.CallToolOutcome outcome) {
    Timer.builder(DURATION)
        .description("MCP tool call duration")
        .tags(tagsFor(toolName, outcome))
        .serviceLevelObjectives(MetricUtils.LATENCY_SLA_BUCKETS)
        .register(Metrics.globalRegistry)
        .record(Duration.ofMillis(outcome.latencyMs()));
    return outcome;
  }

  private static Tags tagsFor(String toolName, DefaultToolContext.CallToolOutcome outcome) {
    boolean success = outcome != null && !Boolean.TRUE.equals(outcome.result().isError());
    McpToolCallUsage.ErrorCategory category = outcome != null ? outcome.errorCategory() : null;
    return Tags.of(
        TOOL_TAG,
        toolName,
        OUTCOME_TAG,
        success ? SUCCESS : ERROR,
        ERROR_CATEGORY_TAG,
        category != null ? category.value() : NO_CATEGORY);
  }
}
