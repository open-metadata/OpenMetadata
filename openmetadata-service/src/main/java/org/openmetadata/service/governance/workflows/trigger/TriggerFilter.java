package org.openmetadata.service.governance.workflows.trigger;

/** Whether an event-based trigger starts its workflow for an entity at an event. */
@FunctionalInterface
public interface TriggerFilter {
  boolean passes(EntityAtEvent at);
}
