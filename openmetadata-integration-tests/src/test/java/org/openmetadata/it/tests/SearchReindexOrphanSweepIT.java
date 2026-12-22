/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.openmetadata.it.util.SharedResourceLocks;
import org.openmetadata.schema.system.EventPublisherJob;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.apps.bundles.searchIndex.ReindexStopSignal;
import org.openmetadata.service.apps.bundles.searchIndex.ReindexingConfiguration;
import org.openmetadata.service.apps.bundles.searchIndex.distributed.DistributedSearchIndexExecutor;
import org.openmetadata.service.apps.bundles.searchIndex.distributed.IndexJobStatus;
import org.openmetadata.service.apps.bundles.searchIndex.distributed.JobRecoveryManager;
import org.openmetadata.service.apps.bundles.searchIndex.distributed.LocalReindexRegistry;
import org.openmetadata.service.apps.bundles.searchIndex.distributed.PartitionStatus;
import org.openmetadata.service.apps.bundles.searchIndex.distributed.ReindexControlPlane;
import org.openmetadata.service.apps.bundles.searchIndex.distributed.SearchIndexJob;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.SearchReindexDAOs.SearchIndexJobDAO.JobSnapshot;
import org.openmetadata.service.jdbi3.SearchReindexDAOs.SearchIndexJobDAO.RecordCounts;
import org.openmetadata.service.jdbi3.SearchReindexDAOs.SearchIndexJobDAO.SearchIndexJobRecord;

/**
 * The search reindex orphan sweep against the real search_index_job and search_reindex_lock tables
 * on MySQL and Postgres. It holds the cluster-wide reindex lock that every search reindex needs and
 * sweeps every job row, so it shares {@link SharedResourceLocks#SEARCH_INDEX_APP} with the classes
 * that run a reindex.
 */
@ResourceLock(value = SharedResourceLocks.SEARCH_INDEX_APP, mode = ResourceAccessMode.READ_WRITE)
@Execution(ExecutionMode.SAME_THREAD)
public class SearchReindexOrphanSweepIT {
  private static final String REINDEX_LOCK_KEY = "SEARCH_REINDEX_LOCK";
  private static final String TEST_NAME = "SearchReindexOrphanSweepIT";
  private static final long STALE_FOR_MS = TimeUnit.MINUTES.toMillis(15);
  private static final long LOCK_TTL_MS = TimeUnit.MINUTES.toMillis(5);

  private final List<String> jobIds = new ArrayList<>();
  private final List<String> lockHolders = new ArrayList<>();
  private CollectionDAO dao;

  @BeforeEach
  void connect() {
    dao = Entity.getCollectionDAO();
  }

  @AfterEach
  void removeRows() {
    lockHolders.forEach(holder -> dao.searchReindexLockDAO().releaseLock(REINDEX_LOCK_KEY, holder));
    jobIds.forEach(
        jobId -> {
          dao.searchIndexPartitionDAO().deleteByJobId(jobId);
          dao.searchIndexJobDAO().delete(jobId);
        });
  }

  /**
   * #38016: the sweep failed orphans without taking the reindex lock. While another server's sweep
   * or a running reindex holds it, the orphan is left for a later sweep.
   */
  @Test
  void sweepLeavesAnOrphanForALaterSweepWhileTheReindexLockIsHeld() {
    final long now = System.currentTimeMillis();
    final String jobId = insertJob(IndexJobStatus.INITIALIZING, now - STALE_FOR_MS);
    holdLock(UUID.randomUUID().toString(), now + LOCK_TTL_MS);

    new JobRecoveryManager(dao).performStartupRecovery();

    assertEquals(IndexJobStatus.INITIALIZING.name(), job(jobId).status());
  }

  /**
   * With its updatedAt stale and the lock expired, nothing shows the job is alive, so it is failed.
   * A live coordinator keeps both fresh while it builds partitions (see
   * DistributedSearchIndexExecutorTest#createJobRenewsTheJobsOwnLockWhileItsPartitionsAreBuilt).
   */
  @Test
  void sweepFailsAStaleJobOnceTheLockHasExpired() {
    final long now = System.currentTimeMillis();
    final String jobId = insertJob(IndexJobStatus.INITIALIZING, now - STALE_FOR_MS);
    holdLock(UUID.randomUUID().toString(), now - TimeUnit.MINUTES.toMillis(1));

    new JobRecoveryManager(dao).performStartupRecovery();

    final SearchIndexJobRecord job = job(jobId);
    assertEquals(IndexJobStatus.FAILED.name(), job.status());
    assertTrue(
        job.errorMessage().startsWith("Job abandoned: no heartbeat for 15 min"),
        job.errorMessage());
  }

  /**
   * A reindex 99.8% done was failed as "Job abandoned" by the sweep on the server running it: its
   * heartbeat writes were stuck behind a saturated database, so its updatedAt went stale and its
   * lock expired. The sweep must not fail a job this server is still running; once that run ends,
   * the same stale job is an orphan again.
   */
  @Test
  void sweepSparesAJobThisServerIsStillRunningDespiteItsStaleHeartbeat() {
    final long now = System.currentTimeMillis();
    final String jobId = insertJob(IndexJobStatus.RUNNING, now - STALE_FOR_MS);
    holdLock(jobId, now - TimeUnit.MINUTES.toMillis(1));

    try (LocalReindexRegistry.Registration running =
        LocalReindexRegistry.register(
            UUID.fromString(jobId), LocalReindexRegistry.Role.COORDINATOR)) {
      new JobRecoveryManager(dao).performStartupRecovery();

      assertEquals(IndexJobStatus.RUNNING.name(), job(jobId).status());
    }

    new JobRecoveryManager(dao).performStartupRecovery();

    assertEquals(IndexJobStatus.FAILED.name(), job(jobId).status());
  }

  /**
   * The lock renewal and the job and partition heartbeats run on the reindex's own connection pool,
   * built at startup with its own SQL locator, so the reindex's reads on the request pool cannot
   * hold them up.
   */
  @Test
  void theControlPlanePoolRenewsTheLockAndHeartbeatsTheJob() {
    assertTrue(
        ReindexControlPlane.usesDedicatedPool(),
        "the server should build the reindex control-plane pool at startup");
    final long now = System.currentTimeMillis();
    final String jobId = insertJob(IndexJobStatus.RUNNING, now - STALE_FOR_MS);
    holdLock(jobId, now + TimeUnit.SECONDS.toMillis(30));
    final ReindexControlPlane controlPlane = ReindexControlPlane.of(dao);

    assertTrue(
        controlPlane
            .lockDAO()
            .refreshLock(REINDEX_LOCK_KEY, jobId, TEST_NAME, now, now + LOCK_TTL_MS));
    controlPlane.jobDAO().touchJob(jobId, now);

    assertEquals(
        now + LOCK_TTL_MS, dao.searchReindexLockDAO().getLockInfo(REINDEX_LOCK_KEY).expiresAt());
    assertEquals(now, job(jobId).updatedAt());
    assertEquals(IndexJobStatus.RUNNING.name(), controlPlane.jobDAO().findById(jobId).status());
    assertTrue(
        controlPlane
            .partitionDAO()
            .findByJobIdAndStatus(jobId, PartitionStatus.PROCESSING.name())
            .isEmpty());
  }

  @Test
  void failingAJobMissesOnceItWasWrittenAfterItWasRead() {
    final long readAt = System.currentTimeMillis();
    final String jobId = insertJob(IndexJobStatus.RUNNING, readAt);
    dao.searchIndexJobDAO().touchJob(jobId, readAt + 1);

    assertEquals(0, failIfUnchanged(jobId, IndexJobStatus.RUNNING, readAt));
    assertEquals(IndexJobStatus.RUNNING.name(), job(jobId).status());

    assertEquals(1, failIfUnchanged(jobId, IndexJobStatus.RUNNING, readAt + 1));
    assertEquals(IndexJobStatus.FAILED.name(), job(jobId).status());
  }

  @Test
  void anInitializingJobIsMarkedReady() {
    final long now = System.currentTimeMillis();
    final String jobId = insertJob(IndexJobStatus.INITIALIZING, now);

    assertEquals(1, dao.searchIndexJobDAO().markReadyIfInitializing(jobId, "{}", now + 1));

    final SearchIndexJobRecord job = job(jobId);
    assertEquals(IndexJobStatus.READY.name(), job.status());
    assertEquals(now + 1, job.updatedAt());
  }

  @Test
  void aJobFailedWhileItsPartitionsWereBuiltIsNotMarkedReady() {
    final long now = System.currentTimeMillis();
    final String jobId = insertJob(IndexJobStatus.INITIALIZING, now);
    assertEquals(1, failIfUnchanged(jobId, IndexJobStatus.INITIALIZING, now));

    assertEquals(0, dao.searchIndexJobDAO().markReadyIfInitializing(jobId, "{}", now + 1));
    assertEquals(IndexJobStatus.FAILED.name(), job(jobId).status());
  }

  /**
   * Setup that fails between createJob() and the moment execute() owns the lock (preparing the
   * staged indexes, or starting the job on a saturated database) must leave the job failed and the
   * lock free, or every new run is refused until the lock expires.
   */
  @Test
  void aRunWhoseSetupFailedLeavesItsJobFailedAndTheLockFree() {
    final DistributedSearchIndexExecutor executor =
        new DistributedSearchIndexExecutor(dao, 10_000, new ReindexStopSignal());
    final SearchIndexJob created =
        executor.createJob(
            Set.of("table"),
            new EventPublisherJob().withEntities(Set.of("table")),
            TEST_NAME,
            ReindexingConfiguration.builder().entities(Set.of("table")).build());
    jobIds.add(created.getId().toString());

    executor.failIfNotStarted("Reindex setup failed before indexing started: staged index setup");
    executor.finishRun();

    final SearchIndexJobRecord saved = job(created.getId().toString());
    assertEquals(IndexJobStatus.FAILED.name(), saved.status());
    assertEquals(
        "Reindex setup failed before indexing started: staged index setup", saved.errorMessage());
    holdLock(UUID.randomUUID().toString(), System.currentTimeMillis() + LOCK_TTL_MS);
  }

  /** A status decided from an earlier read lands only while the job still has that status. */
  @Test
  void aStatusWriteBasedOnAStaleReadChangesNothing() {
    final long now = System.currentTimeMillis();
    final String jobId = insertJob(IndexJobStatus.RUNNING, now);
    final CollectionDAO.SearchIndexJobDAO jobs = dao.searchIndexJobDAO();

    assertEquals(
        1,
        jobs.updateIfStatus(jobId, "RUNNING", "FAILED", 0, 0, 0, "{}", now, now, now, "blocked"));
    assertEquals(
        0, jobs.updateIfStatus(jobId, "RUNNING", "PROMOTING", 0, 0, 0, "{}", now, null, now, null));
    assertEquals(IndexJobStatus.FAILED.name(), job(jobId).status());
    assertEquals("blocked", job(jobId).errorMessage());
  }

  /** A shutdown hands back only a partition its own server still processes. */
  @Test
  void aPartitionIsHandedBackOnlyWhileItsServerStillProcessesIt() {
    final long now = System.currentTimeMillis();
    final String jobId = insertJob(IndexJobStatus.RUNNING, now);
    final String partitionId = UUID.randomUUID().toString();
    final CollectionDAO.SearchIndexPartitionDAO partitions = dao.searchIndexPartitionDAO();
    partitions.insert(partitionId, jobId, "table", 0, 0, 100, 100, 100, 1, "PROCESSING", 0, now);
    partitions.update(
        partitionId, "PROCESSING", 10, 10, 10, 0, "server-a", now, now, null, now, null, 0);

    assertEquals(0, partitions.releaseIfProcessingBy(partitionId, "server-b", now, "shutdown"));
    assertEquals(1, partitions.releaseIfProcessingBy(partitionId, "server-a", now, "shutdown"));
    assertEquals(PartitionStatus.PENDING.name(), partitions.findById(partitionId).status());
    assertEquals(0, partitions.releaseIfProcessingBy(partitionId, "server-a", now, "shutdown"));
  }

  private String insertJob(final IndexJobStatus status, final long updatedAt) {
    final String jobId = UUID.randomUUID().toString();
    dao.searchIndexJobDAO()
        .insert(
            jobId,
            status.name(),
            JsonUtils.pojoToJson(new EventPublisherJob().withEntities(Set.of("table"))),
            "staged_it_",
            0,
            0,
            0,
            0,
            "{}",
            TEST_NAME,
            updatedAt - TimeUnit.MINUTES.toMillis(1),
            updatedAt,
            null);
    jobIds.add(jobId);
    return jobId;
  }

  private void holdLock(final String holder, final long expiresAt) {
    assertTrue(
        dao.searchReindexLockDAO()
            .tryAcquireLock(
                REINDEX_LOCK_KEY, holder, TEST_NAME, expiresAt - LOCK_TTL_MS, expiresAt),
        "another search reindex holds the lock");
    lockHolders.add(holder);
  }

  private int failIfUnchanged(
      final String jobId, final IndexJobStatus readStatus, final long readUpdatedAt) {
    return dao.searchIndexJobDAO()
        .failIfUnchanged(
            new JobSnapshot(jobId, readStatus.name(), readUpdatedAt),
            new RecordCounts(0, 0, 0),
            System.currentTimeMillis(),
            TEST_NAME);
  }

  private SearchIndexJobRecord job(final String jobId) {
    return dao.searchIndexJobDAO().findById(jobId);
  }
}
