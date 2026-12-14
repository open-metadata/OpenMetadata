package org.openmetadata.service.governance.workflows.trigger;

import io.micrometer.core.instrument.MeterRegistry;

/**
 * What the workflow dispatcher judged and started: the workflows each event could start, the ones
 * their trigger filter rejected, and how each start ended.
 */
final class WorkflowTriggerMetrics {
  private static final String RESULT = "result";

  private final MeterRegistry registry;

  WorkflowTriggerMetrics(MeterRegistry registry) {
    this.registry = registry;
  }

  /** An event's candidate workflows, and how many of them its filters let through. */
  void judged(int candidates, int passed) {
    registry.counter("workflow.trigger.candidates").increment(candidates);
    registry.counter("workflow.trigger.filtered").increment((double) candidates - passed);
  }

  void started(WorkflowStarter.Outcome outcome) {
    registry.counter("workflow.starts", RESULT, outcome.name()).increment();
  }

  /**
   * A start that waits, behind an earlier one or after its quick retries failed, or an event set
   * aside that starts nothing.
   */
  void kept(String why) {
    registry.counter("workflow.starts", RESULT, why).increment();
  }
}
