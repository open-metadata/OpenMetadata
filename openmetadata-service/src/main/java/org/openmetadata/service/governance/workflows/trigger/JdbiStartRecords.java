package org.openmetadata.service.governance.workflows.trigger;

import java.util.List;
import java.util.function.BooleanSupplier;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.Jdbi;

/**
 * {@link StartRecords} in {@code workflow_start}. The row is inserted in a transaction that stays
 * open while the run starts: a second starter's insert of the same run id waits for it, and finds
 * the row once it commits, or inserts it once a failed start rolled it back. The transaction is on a
 * handle of its own, not bound to the thread, so what the run writes while it starts, such as its
 * first task or the close of a task it supersedes, commits on its own as soon as it is written.
 */
public final class JdbiStartRecords implements StartRecords {
  private final Jdbi jdbi;

  public JdbiStartRecords(Jdbi jdbi) {
    this.jdbi = jdbi;
  }

  @Override
  public boolean startOnce(WorkflowStart start, BooleanSupplier alreadyRun, Runnable startRun) {
    boolean starts;
    try (Handle handle = jdbi.open()) {
      handle.begin();
      try {
        starts = claim(handle, start) && !alreadyRun.getAsBoolean();
        if (starts) {
          startRun.run();
        }
        handle.commit();
      } catch (RuntimeException failed) {
        handle.rollback();
        throw failed;
      }
    }
    return starts;
  }

  private static boolean claim(Handle handle, WorkflowStart start) {
    return handle
            .attach(StartsDao.class)
            .insertStart(
                start.runId().toString(), start.workflowKey(), String.valueOf(start.entityId()))
        == 1;
  }

  @Override
  public int deleteRuns(List<String> runIds) {
    return runIds.isEmpty()
        ? 0
        : jdbi.withExtension(StartsDao.class, dao -> dao.deleteStarts(runIds));
  }
}
