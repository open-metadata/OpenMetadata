package org.openmetadata.service.apps.bundles.dataRetention;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.openmetadata.service.jdbi3.WorkflowDocStoreDAOs.WorkflowInstanceTimeSeriesDAO.ExpiredRun;

/** Workflow-run retention deletes each expired run with what belongs to it. */
class WorkflowRunRetentionTest {
  private static final int PAGE = 10;

  // A start record left behind only marks a run of an event retention removed, but nothing else
  // ever deletes it.
  @Test
  void theStartRecordsOfThePagesRunsAreDeletedWithThem() {
    FakeWorkflowRunStore store =
        FakeWorkflowRunStore.expiring(
            List.of(new ExpiredRun("run-1", 1L), new ExpiredRun("run-2", 2L)));

    new WorkflowRunRetention(store, 0L, PAGE).deleteNextPage();

    assertEquals(List.of("run-1", "run-2"), store.deletedStarts, "start records deleted");
  }
}
