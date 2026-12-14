package org.openmetadata.service.apps.bundles.dataRetention;

import java.util.ArrayList;
import java.util.List;
import org.openmetadata.service.jdbi3.WorkflowDocStoreDAOs.WorkflowInstanceTimeSeriesDAO.ExpiredRun;
import org.openmetadata.service.jdbi3.WorkflowDocStoreDAOs.WorkflowInstanceTimeSeriesDAO.ExpiredRunPage;

/**
 * Workflow runs in memory: the expired runs it is given, served one page at a time, and the runs
 * and start records its deletes removed. A store made with a failure throws it on every read.
 */
final class FakeWorkflowRunStore implements WorkflowRunStore {
  final List<String> deletedRuns = new ArrayList<>();
  final List<String> deletedStarts = new ArrayList<>();
  private final List<ExpiredRun> expired;
  private final RuntimeException failure;

  private FakeWorkflowRunStore(List<ExpiredRun> expired, RuntimeException failure) {
    this.expired = new ArrayList<>(expired);
    this.failure = failure;
  }

  static FakeWorkflowRunStore expiring(List<ExpiredRun> expired) {
    return new FakeWorkflowRunStore(expired, null);
  }

  static FakeWorkflowRunStore failing(RuntimeException failure) {
    return new FakeWorkflowRunStore(List.of(), failure);
  }

  @Override
  public List<ExpiredRun> expiredRuns(ExpiredRunPage page, List<String> endedStatuses) {
    if (failure != null) {
      throw failure;
    }
    return expired.stream()
        .filter(run -> !deletedRuns.contains(run.id()))
        .limit(page.limit())
        .toList();
  }

  @Override
  public int deleteStates(List<String> runIds) {
    return runIds.size();
  }

  @Override
  public int deleteRuns(List<String> runIds) {
    deletedRuns.addAll(runIds);
    return runIds.size();
  }

  @Override
  public int deleteStarts(List<String> runIds) {
    deletedStarts.addAll(runIds);
    return runIds.size();
  }
}
