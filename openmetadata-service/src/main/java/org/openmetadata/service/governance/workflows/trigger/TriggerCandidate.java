package org.openmetadata.service.governance.workflows.trigger;

/**
 * A workflow an event could start: the workflow, the trigger process its start subscription
 * belongs to, the signal of that subscription, and the filter that decides.
 */
public record TriggerCandidate(
    String workflowName, String triggerProcessKey, String signal, TriggerFilter filter) {}
