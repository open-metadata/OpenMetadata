package org.openmetadata.service.search;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.openmetadata.schema.jobs.BackgroundJob;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jobs.BackgroundJobException;
import org.openmetadata.service.jobs.BackgroundJobTypes;
import org.openmetadata.service.jobs.Interruptions;
import org.openmetadata.service.jobs.JobHandler;

/** Reconciles historical result scopes with the current database state in the managed worker. */
public final class TestCaseResultScopeRefreshJob implements JobHandler {
  private static final int MAX_ATTEMPTS = 3;
  private static final Duration RETRY_DELAY = Duration.ofSeconds(10);

  private record Args(List<EntityReference> sources, int attempt) {}

  private record FailedSource(EntityReference source, Exception cause) {}

  static void enqueue(List<EntityReference> sources) {
    enqueue(new Args(sources, 1), null);
  }

  private static void enqueue(Args args, Long runAt) {
    if (Entity.getJobDAO() == null) {
      throw new IllegalStateException("The background job queue is unavailable");
    }
    Entity.getJobDAO()
        .insertJob(
            BackgroundJobTypes.TEST_RESULT_SCOPE_REFRESH,
            new TestCaseResultScopeRefreshJob(),
            JsonUtils.pojoToJson(args),
            "system",
            runAt);
  }

  @Override
  public void runJob(BackgroundJob job) {
    final Args args = JsonUtils.convertValue(job.getJobArgs(), Args.class);
    final List<FailedSource> failures = refreshSources(job, args.sources());
    if (!failures.isEmpty()) {
      final BackgroundJobException failure =
          new BackgroundJobException(
              job.getId(),
              "Could not refresh test result scopes for " + failures.size() + " sources",
              failures.getFirst().cause());
      if (args.attempt() < MAX_ATTEMPTS) {
        try {
          enqueue(
              new Args(failures.stream().map(FailedSource::source).toList(), args.attempt() + 1),
              System.currentTimeMillis() + RETRY_DELAY.toMillis());
        } catch (RuntimeException retryFailure) {
          failure.addSuppressed(retryFailure);
        }
      }
      throw failure;
    }
  }

  private static List<FailedSource> refreshSources(
      BackgroundJob job, List<EntityReference> sources) {
    final SearchRepository search = Entity.getSearchRepository();
    final List<FailedSource> failures = new ArrayList<>();
    for (final EntityReference source : sources) {
      try {
        TestCaseResultDomains.refresh(search, source);
      } catch (IOException | RuntimeException e) {
        if (Interruptions.isStopInterruption(e)) {
          throw new BackgroundJobException(job.getId(), "Stopped refreshing test result scopes", e);
        }
        failures.add(new FailedSource(source, e));
      }
    }
    return failures;
  }

  @Override
  public boolean sendStatusToWebSocket() {
    return false;
  }
}
