package org.openmetadata.service.governance.workflows.trigger;

/** Starts a workflow run once per run id, however many times it is asked to. */
public interface WorkflowStarter {
  /** How a start ended. */
  enum Outcome {
    STARTED,
    /** The run id already has a run: an earlier attempt or another starter made it. */
    ALREADY_STARTED,
    /** The workflow takes no start now: it is suspended. */
    SUSPENDED,
    /** No deployed trigger listens to the signal. */
    NOT_LISTENING
  }

  Outcome start(WorkflowStart start);
}
