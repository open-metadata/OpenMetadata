package org.openmetadata.service.governance.workflows.trigger;

import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * The {@code workflow_start} rows: one per run id. A start inserts its row first and holds it,
 * uncommitted, while it starts the run, so a second starter of the same run waits for the first and
 * then finds the row. A start that fails leaves no row. A run that was started but whose row was not
 * kept, as when a server dies between the two commits, is found by {@code alreadyRun}.
 */
public interface StartRecords {
  /**
   * Runs {@code start} once per run id: returns false without running it when the row exists or
   * {@code alreadyRun} says the run exists.
   */
  boolean startOnce(WorkflowStart start, BooleanSupplier alreadyRun, Runnable startRun);

  /** Removes the rows of runs that retention removed. */
  int deleteRuns(List<String> runIds);
}
