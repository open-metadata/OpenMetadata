/*
 *  Copyright 2024 Collate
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

package org.openmetadata.service.apps.bundles.searchIndex.distributed;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.system.EventPublisherJob;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.apps.bundles.searchIndex.ReindexingConfiguration;
import org.openmetadata.service.apps.bundles.searchIndex.SearchIndexEntityTypes;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.SearchReindexDAOs.SearchIndexJobDAO;
import org.openmetadata.service.jdbi3.SearchReindexDAOs.SearchIndexJobDAO.SearchIndexJobRecord;
import org.openmetadata.service.jdbi3.SearchReindexDAOs.SearchIndexPartitionDAO;
import org.openmetadata.service.jdbi3.SearchReindexDAOs.SearchIndexPartitionDAO.AggregatedStatsRecord;
import org.openmetadata.service.jdbi3.SearchReindexDAOs.SearchIndexPartitionDAO.EntityStatsRecord;
import org.openmetadata.service.jdbi3.SearchReindexDAOs.SearchIndexPartitionDAO.SearchIndexPartitionRecord;
import org.openmetadata.service.jdbi3.SearchReindexDAOs.SearchIndexPartitionDAO.ServerStatsRecord;
import org.openmetadata.service.jdbi3.SearchReindexDAOs.SearchReindexLockDAO;

/**
 * Coordinates distributed search index jobs across multiple OpenMetadata server instances.
 *
 * <p>This coordinator handles: - Creating and initializing distributed indexing jobs - Partition
 * creation and assignment - Progress tracking and aggregation - Job lifecycle management
 *
 * <p>Uses database-backed coordination with optimistic locking for partition claiming to ensure
 * exactly-once processing semantics. Partition claiming is atomic using FOR UPDATE SKIP LOCKED,
 * which naturally load-balances work across servers (faster servers claim more partitions).
 */
@Slf4j
public class DistributedSearchIndexCoordinator {
  // Re-reads before giving up when another writer changes the job between a read and a write.
  private static final int STATUS_WRITE_ATTEMPTS = 3;

  /** Lock key for exclusive reindexing operations */
  private static final String REINDEX_LOCK_KEY = "SEARCH_REINDEX_LOCK";

  /** Lock timeout in milliseconds (5 minutes) */
  private static final long LOCK_TIMEOUT_MS = TimeUnit.MINUTES.toMillis(5);

  /** Partition claim timeout - how long before an unresponsive partition can be reclaimed */
  private static final long PARTITION_CLAIM_TIMEOUT_MS = TimeUnit.MINUTES.toMillis(3);

  /**
   * Percentage of partitions to make immediately claimable (50%).
   * Increased from 20% to give single-server deployments faster startup.
   */
  private static final double IMMEDIATE_CLAIMABLE_PERCENT = 0.50;

  /**
   * Time window over which to stagger partition release (5 seconds).
   * Reduced from 30 seconds - the MAX_IN_FLIGHT limit provides the primary fairness mechanism,
   * while this short window gives late-joining servers a brief opportunity to claim fresh work.
   * 5 seconds is enough for Redis notification latency but short enough for single-server.
   */
  private static final long PARTITION_RELEASE_WINDOW_MS = TimeUnit.SECONDS.toMillis(5);

  /** Maximum number of retries for a failed partition */
  private static final int MAX_PARTITION_RETRIES = 3;

  /**
   * Maximum in-flight partitions per server. Prevents one server from hoarding too many partitions
   * while processing. Once a server finishes processing, it can claim more partitions.
   * This is the primary mechanism for fair work distribution across servers.
   */
  private static final int MAX_IN_FLIGHT_PARTITIONS_PER_SERVER = 5;

  /** Throttle interval for touching job.updatedAt from partition completions */
  private static final long JOB_TOUCH_INTERVAL_MS = TimeUnit.MINUTES.toMillis(2);

  private final CollectionDAO collectionDAO;
  private final PartitionCalculator partitionCalculator;
  private final String serverId;
  private EntityCompletionTracker entityTracker;
  private final AtomicLong lastJobTouchTime = new AtomicLong(0);

  /** Monotonic counter to guarantee unique claimedAt values across concurrent worker threads. */
  private final AtomicLong claimCounter = new AtomicLong(0);

  /**
   * Per-job, per-entity precomputed partition-boundary cursors. Replaces the per-
   * PartitionWorker call to {@code EntityRepository.getCursorAtOffset(filter,
   * partitionStart)} which underneath uses SQL {@code OFFSET partitionStart} —
   * O(partitionStart) per worker, total O(N²) across all partitions. We now walk each
   * entity table's keys once at job start, recording the cursor at every partition
   * boundary. Workers read in O(1) from this map.
   *
   * <p>Key: jobId. Value: map of entityType → (rangeStart → encoded keyset cursor).
   * Scoped by jobId so cursors precomputed for an earlier job on this server cannot
   * falsely match a later job that was initialized on another server (which would skip
   * or duplicate rows).
   */
  private final ConcurrentHashMap<UUID, Map<String, Map<Long, String>>> partitionStartCursors =
      new ConcurrentHashMap<>();

  public DistributedSearchIndexCoordinator(CollectionDAO collectionDAO) {
    this.collectionDAO = collectionDAO;
    this.partitionCalculator = new PartitionCalculator();
    this.serverId = ServerIdentityResolver.getInstance().getServerId();
  }

  public DistributedSearchIndexCoordinator(
      CollectionDAO collectionDAO, PartitionCalculator partitionCalculator) {
    this.collectionDAO = collectionDAO;
    this.partitionCalculator = partitionCalculator;
    this.serverId = ServerIdentityResolver.getInstance().getServerId();
  }

  public CollectionDAO getCollectionDAO() {
    return collectionDAO;
  }

  /**
   * Set the entity completion tracker for per-entity index promotion.
   *
   * @param tracker The entity completion tracker
   */
  public void setEntityCompletionTracker(EntityCompletionTracker tracker) {
    this.entityTracker = tracker;
  }

  /**
   * Create a new distributed indexing job.
   *
   * @param entities Set of entity types to index
   * @param jobConfiguration The job configuration
   * @param createdBy User who initiated the job
   * @return The created job
   */
  public SearchIndexJob createJob(
      Set<String> entities, EventPublisherJob jobConfiguration, String createdBy) {
    return createJob(entities, jobConfiguration, createdBy, null);
  }

  public SearchIndexJob createJob(
      Set<String> entities,
      EventPublisherJob jobConfiguration,
      String createdBy,
      ReindexingConfiguration reindexConfig) {

    UUID jobId = UUID.randomUUID();
    long now = System.currentTimeMillis();

    // Calculate entity statistics (with time-series date filtering if config is provided)
    Map<String, Long> entityCounts = partitionCalculator.getEntityCounts(entities, reindexConfig);
    long totalRecords = entityCounts.values().stream().mapToLong(Long::longValue).sum();

    // Build entity stats map
    Map<String, SearchIndexJob.EntityTypeStats> entityStats = new HashMap<>();
    for (String entityType : entities) {
      long count = entityCounts.getOrDefault(entityType, 0L);
      entityStats.put(
          entityType,
          SearchIndexJob.EntityTypeStats.builder()
              .entityType(entityType)
              .totalRecords(count)
              .processedRecords(0)
              .successRecords(0)
              .failedRecords(0)
              .totalPartitions(0)
              .completedPartitions(0)
              .failedPartitions(0)
              .build());
    }

    SearchIndexJob job =
        SearchIndexJob.builder()
            .id(jobId)
            .status(IndexJobStatus.INITIALIZING)
            .jobConfiguration(jobConfiguration)
            .targetIndexPrefix(generateTargetIndexPrefix())
            .totalRecords(totalRecords)
            .processedRecords(0)
            .successRecords(0)
            .failedRecords(0)
            .entityStats(entityStats)
            .createdBy(createdBy)
            .createdAt(now)
            .updatedAt(now)
            .build();

    // Persist job
    SearchIndexJobDAO jobDAO = collectionDAO.searchIndexJobDAO();
    insertJob(jobDAO, job);

    LOG.info(
        "Created distributed indexing job {} with {} entities ({} total records)",
        jobId,
        entities.size(),
        totalRecords);

    return job;
  }

  /**
   * Look up the precomputed keyset cursor at a partition's start. Returns null when the
   * cache has not been populated for this jobId+entityType (e.g., this server picked up
   * a partition created by another server, or precomputation failed) — callers fall back
   * to the slower OFFSET-based EntityRepository.getCursorAtOffset path.
   */
  public String getPartitionStartCursor(UUID jobId, String entityType, long rangeStart) {
    if (rangeStart <= 0 || jobId == null) {
      return null;
    }
    Map<String, Map<Long, String>> jobCache = partitionStartCursors.get(jobId);
    if (jobCache == null) {
      return null;
    }
    Map<Long, String> entityCursors = jobCache.get(entityType);
    if (entityCursors == null) {
      return null;
    }
    return entityCursors.get(rangeStart);
  }

  /**
   * Walk each entity type's keys once, recording the cursor at every partition's
   * rangeStart. Time-series entities are skipped — their PartitionWorker
   * uses a synthetic offset cursor that doesn't require a real keyset lookup.
   */
  private void precomputePartitionStartCursors(UUID jobId, List<SearchIndexPartition> partitions) {
    Map<String, List<SearchIndexPartition>> byEntity =
        partitions.stream()
            .filter(p -> p.getEntityType() != null)
            .filter(p -> !SearchIndexEntityTypes.isTimeSeriesEntity(p.getEntityType()))
            .collect(Collectors.groupingBy(SearchIndexPartition::getEntityType));

    Map<String, Map<Long, String>> jobCache = new HashMap<>();
    for (Map.Entry<String, List<SearchIndexPartition>> e : byEntity.entrySet()) {
      try {
        jobCache.put(e.getKey(), walkBoundaries(e.getKey(), e.getValue()));
      } catch (Exception ex) {
        // Workers fall back to OFFSET path; don't block job initialization.
        LOG.warn(
            "Failed to precompute partition start cursors for entity {}; workers will fall back to OFFSET path",
            e.getKey(),
            ex);
      }
    }
    partitionStartCursors.put(jobId, jobCache);
  }

  private Map<Long, String> walkBoundaries(
      String entityType, List<SearchIndexPartition> entityPartitions) {
    List<Integer> cursorOffsets = cursorOffsets(entityPartitions);
    Map<Long, String> cursorsByRangeStart =
        cursorOffsets.isEmpty() ? Map.of() : readCursors(entityType, cursorOffsets);
    LOG.debug(
        "Precomputed {} boundary cursors for entity {}", cursorsByRangeStart.size(), entityType);
    return cursorsByRangeStart;
  }

  /**
   * A partition starting at row N resumes after the row at offset N - 1, the same cursor {@link
   * PartitionWorker} falls back to reading on its own.
   */
  private static List<Integer> cursorOffsets(List<SearchIndexPartition> partitions) {
    return partitions.stream()
        .map(SearchIndexPartition::getRangeStart)
        .filter(rangeStart -> rangeStart > 0)
        .map(rangeStart -> Math.toIntExact(rangeStart - 1))
        .distinct()
        .toList();
  }

  private static Map<Long, String> readCursors(String entityType, List<Integer> cursorOffsets) {
    EntityRepository<?> repository = Entity.getEntityRepository(entityType);
    Map<Long, String> cursorsByRangeStart = new HashMap<>();
    repository
        .getCursorsAtOffsets(repository.getReindexFilter(), cursorOffsets)
        .forEach((offset, cursor) -> cursorsByRangeStart.put(offset + 1L, cursor));
    return cursorsByRangeStart;
  }

  /**
   * Initialize partitions for a job.
   *
   * @param jobId The job ID
   * @return Updated job with partition information
   */
  public SearchIndexJob initializePartitions(UUID jobId) {
    return initializePartitions(jobId, null);
  }

  public SearchIndexJob initializePartitions(UUID jobId, ReindexingConfiguration reindexConfig) {
    SearchIndexJobDAO jobDAO = collectionDAO.searchIndexJobDAO();
    SearchIndexPartitionDAO partitionDAO = collectionDAO.searchIndexPartitionDAO();

    SearchIndexJob job = getJobById(jobDAO, jobId);

    if (job.getStatus() != IndexJobStatus.INITIALIZING) {
      throw new IllegalStateException(
          "Job must be in INITIALIZING state to create partitions. Current: " + job.getStatus());
    }

    // Get entity types from job configuration
    Set<String> entityTypes = Set.copyOf(job.getJobConfiguration().getEntities());

    // Calculate partitions (with date filtering for time series if config provided)
    List<SearchIndexPartition> partitions =
        partitionCalculator.calculatePartitions(jobId, entityTypes, reindexConfig);

    if (partitions.isEmpty()) {
      LOG.warn(
          "No partitions created for job {} - this may indicate no entities to index for types: {}",
          jobId,
          entityTypes);
    } else {
      LOG.info(
          "Calculated {} partitions for job {} across {} entity types",
          partitions.size(),
          jobId,
          entityTypes.size());

      // Precompute keyset cursors at every partition boundary in a single keyset walk per
      // entity type. Replaces per-worker EntityRepository.getCursorAtOffset(SQL OFFSET) calls
      // — O(N²) total scan cost across all partitions — with one O(N) keyset traversal here.
      precomputePartitionStartCursors(jobId, partitions);
    }

    // Calculate staggered claimableAt timestamps for partitions
    // 50% immediately claimable, remaining 50% staggered over 5 seconds
    // This balances single-server performance with multi-server fairness
    long now = System.currentTimeMillis();
    int totalPartitions = partitions.size();
    int immediateCount = Math.max(1, (int) (totalPartitions * IMMEDIATE_CLAIMABLE_PERCENT));

    for (int i = 0; i < partitions.size(); i++) {
      SearchIndexPartition partition = partitions.get(i);

      long claimableAt;
      if (i < immediateCount) {
        claimableAt = now; // Immediately claimable
      } else {
        // Distribute remaining partitions evenly over the release window
        int remainingIndex = i - immediateCount;
        int remainingCount = totalPartitions - immediateCount;
        long delayMs = (remainingIndex * PARTITION_RELEASE_WINDOW_MS) / Math.max(1, remainingCount);
        claimableAt = now + delayMs;
      }

      SearchIndexPartition partitionWithClaimable =
          partition.toBuilder().claimableAt(claimableAt).build();
      insertPartition(partitionDAO, partitionWithClaimable);
    }

    LOG.info(
        "Initialized {} partitions for job {} ({} immediately claimable, {} staggered over {}s)",
        partitions.size(),
        jobId,
        immediateCount,
        totalPartitions - immediateCount,
        PARTITION_RELEASE_WINDOW_MS / 1000);

    // Update entity stats with partition counts
    Map<String, SearchIndexJob.EntityTypeStats> updatedStats = new HashMap<>(job.getEntityStats());
    for (String entityType : entityTypes) {
      long partitionCount =
          partitions.stream().filter(p -> p.getEntityType().equals(entityType)).count();

      SearchIndexJob.EntityTypeStats stats = updatedStats.get(entityType);
      if (stats != null) {
        updatedStats.put(
            entityType,
            SearchIndexJob.EntityTypeStats.builder()
                .entityType(stats.getEntityType())
                .totalRecords(stats.getTotalRecords())
                .processedRecords(stats.getProcessedRecords())
                .successRecords(stats.getSuccessRecords())
                .failedRecords(stats.getFailedRecords())
                .totalPartitions((int) partitionCount)
                .completedPartitions(stats.getCompletedPartitions())
                .failedPartitions(stats.getFailedPartitions())
                .build());
      }
    }

    // Reconcile totalRecords from actual partitions (accounts for time-series filtering)
    long actualTotalRecords =
        partitions.stream().mapToLong(SearchIndexPartition::getEstimatedCount).sum();
    if (actualTotalRecords != job.getTotalRecords()) {
      LOG.info(
          "Reconciled totalRecords for job {}: {} → {} (after partition calculation)",
          jobId,
          job.getTotalRecords(),
          actualTotalRecords);
    }

    // Update job status
    SearchIndexJob updatedJob =
        job.toBuilder()
            .status(IndexJobStatus.READY)
            .totalRecords(actualTotalRecords)
            .entityStats(updatedStats)
            .updatedAt(System.currentTimeMillis())
            .build();

    markJobReady(jobDAO, updatedJob);

    return updatedJob;
  }

  /**
   * Building partitions can take minutes. If the job was failed in the meantime (its lock was lost,
   * or a server without the INITIALIZING lock handoff swept it), it stays failed instead of being
   * brought back to READY and run.
   */
  private void markJobReady(SearchIndexJobDAO jobDAO, SearchIndexJob readyJob) {
    String statsJson =
        readyJob.getEntityStats() != null ? JsonUtils.pojoToJson(readyJob.getEntityStats()) : null;
    int updated =
        jobDAO.markReadyIfInitializing(
            readyJob.getId().toString(), statsJson, readyJob.getUpdatedAt());
    if (updated == 0) {
      throw new IllegalStateException(
          String.format(
              "Job %s stopped being INITIALIZING while its partitions were built; not marking it READY",
              readyJob.getId()));
    }
  }

  /**
   * Claim the next available partition for processing.
   *
   * <p>Uses an atomic UPDATE with FOR UPDATE SKIP LOCKED to avoid race conditions where two
   * servers could claim the same partition. This ensures exactly-once claiming semantics and
   * naturally load-balances work across servers (faster servers claim more partitions).
   *
   * <p>The only limit enforced is the in-flight limit: each server can have at most
   * MAX_IN_FLIGHT_PARTITIONS_PER_SERVER partitions in PROCESSING state at once. This prevents one
   * server from hoarding partitions while processing.
   *
   * @param jobId The job ID
   * @return The claimed partition, or empty if no partitions available or in-flight limit reached
   */
  public Optional<SearchIndexPartition> claimNextPartition(UUID jobId) {
    SearchIndexPartitionDAO partitionDAO = collectionDAO.searchIndexPartitionDAO();

    // Get in-flight count for this server
    int inFlightCount = partitionDAO.countInFlightPartitions(jobId.toString(), serverId);

    // Check if this server already has too many in-flight partitions
    if (inFlightCount >= MAX_IN_FLIGHT_PARTITIONS_PER_SERVER) {
      LOG.debug(
          "Server {} has {} in-flight partitions (max {}), waiting for some to complete",
          serverId,
          inFlightCount,
          MAX_IN_FLIGHT_PARTITIONS_PER_SERVER);
      return Optional.empty();
    }

    // Ensure unique claimTime per call so concurrent claims on the same server are distinguishable.
    // The counter suffix keeps values within normal epoch-millis range while preventing collisions.
    long claimTime = uniqueClaimTime();

    // Atomically claim a partition - FOR UPDATE SKIP LOCKED ensures no race condition
    int claimed = partitionDAO.claimNextPartitionAtomic(jobId.toString(), serverId, claimTime);
    if (claimed == 0) {
      LOG.debug("No partitions available to claim for server {} on job {}", serverId, jobId);
      return Optional.empty();
    }

    // Fetch the partition we just claimed using the unique claimTime
    SearchIndexPartitionRecord record =
        partitionDAO.findLatestClaimedPartition(jobId.toString(), serverId, claimTime);
    if (record == null) {
      LOG.warn("Claimed partition but couldn't find it - this shouldn't happen");
      return Optional.empty();
    }

    SearchIndexPartition partition = recordToPartition(record);

    LOG.debug(
        "Server {} claimed partition {} for entity type {} (in-flight: {}/{})",
        serverId,
        partition.getId(),
        partition.getEntityType(),
        inFlightCount + 1,
        MAX_IN_FLIGHT_PARTITIONS_PER_SERVER);

    return Optional.of(partition);
  }

  /**
   * Generates a unique claimedAt timestamp that stays close to real wall-clock time but never
   * repeats, even when called concurrently from multiple worker threads. The counter suffix is
   * added in the sub-millisecond range so stale-detection logic (which compares against
   * System.currentTimeMillis()) continues to work correctly.
   */
  private long uniqueClaimTime() {
    long millis = System.currentTimeMillis();
    long seq = claimCounter.incrementAndGet() % 1000;
    return millis + seq;
  }

  /**
   * Update partition progress.
   *
   * @param partition The partition with updated progress
   */
  public void updatePartitionProgress(SearchIndexPartition partition) {
    SearchIndexPartitionDAO partitionDAO = collectionDAO.searchIndexPartitionDAO();

    long now = System.currentTimeMillis();
    partitionDAO.updateProgress(
        partition.getId().toString(),
        partition.getCursor(),
        partition.getProcessedCount(),
        partition.getSuccessCount(),
        partition.getFailedCount(),
        now);

    LOG.debug(
        "Updated progress for partition {}: cursor={}, processed={}, success={}, failed={}",
        partition.getId(),
        partition.getCursor(),
        partition.getProcessedCount(),
        partition.getSuccessCount(),
        partition.getFailedCount());
  }

  /**
   * Mark a partition as completed.
   *
   * @param partitionId The partition ID
   * @param successCount Number of successfully indexed entities
   * @param failedCount Number of failed entities
   */
  public void completePartition(UUID partitionId, long successCount, long failedCount) {
    completePartition(partitionId, successCount, failedCount, 0);
  }

  /**
   * Mark a partition as completed.
   *
   * @param partitionId The partition ID
   * @param successCount Number of successfully indexed entities
   * @param failedCount Number of failed entities
   * @param warningCount Number of skipped warning entities
   */
  public void completePartition(
      UUID partitionId, long successCount, long failedCount, long warningCount) {
    SearchIndexPartitionDAO partitionDAO = collectionDAO.searchIndexPartitionDAO();

    SearchIndexPartitionRecord record = partitionDAO.findById(partitionId.toString());
    if (record == null) {
      LOG.warn("Partition not found for completion: {}", partitionId);
      return;
    }

    long now = System.currentTimeMillis();
    // Status-guarded write: a worker on another server might be the one calling this
    // moments after requestStop already wrote CANCELLED via cancelInFlightPartitions.
    // updateIfProcessing returns 0 when the row is no longer PROCESSING, leaving the
    // CANCELLED state authoritative.
    int updated =
        partitionDAO.updateIfProcessing(
            partitionId.toString(),
            PartitionStatus.COMPLETED.name(),
            record.rangeEnd(),
            successCount + failedCount + warningCount,
            successCount,
            failedCount,
            record.assignedServer(),
            record.claimedAt(),
            record.startedAt(),
            now,
            now,
            record.lastError(),
            record.retryCount());

    if (updated == 0) {
      LOG.info(
          "Skipped completion of partition {} (entity {}) — row no longer PROCESSING (likely "
              + "cancelled by Stop); leaving authoritative state intact.",
          partitionId,
          record.entityType());
      return;
    }

    LOG.info(
        "Completed partition {} for entity type {} (success: {}, failed: {}, warnings: {})",
        partitionId,
        record.entityType(),
        successCount,
        failedCount,
        warningCount);

    // Keep job.updatedAt fresh so OrphanJobMonitor doesn't mark it as orphaned.
    // This is especially important after recovery when no coordinator lock-refresh loop is running.
    // Throttled to avoid excessive DB writes — ABANDONED_LOCK_THRESHOLD is 10 min, so every 2 min
    // is safe.
    touchJobThrottled(record.jobId(), now);

    // Record partition completion for per-entity index promotion
    if (entityTracker != null) {
      LOG.debug(
          "Recording partition completion for entity '{}' (failed={}) in tracker",
          record.entityType(),
          failedCount > 0);
      entityTracker.recordPartitionComplete(record.entityType(), failedCount > 0);
    } else {
      LOG.debug("Entity tracker is null, skipping per-entity completion tracking");
    }

    // Check if job should be marked as complete
    checkAndUpdateJobCompletion(UUID.fromString(record.jobId()));
  }

  private void touchJobThrottled(String jobId, long now) {
    final long last = lastJobTouchTime.get();
    if (now - last >= JOB_TOUCH_INTERVAL_MS && lastJobTouchTime.compareAndSet(last, now)) {
      try {
        ReindexControlPlane.of(collectionDAO).jobDAO().touchJob(jobId, now);
      } catch (RuntimeException e) {
        // Best effort: a failed touch must not fail the partition write around it, but it is what
        // other servers' orphan sweeps read, so it must be visible.
        LOG.warn("Failed to touch job updatedAt for {}: {}", jobId, e.getMessage());
      }
    }
  }

  /**
   * Mark a partition as failed. It is queued for a retry until it has used its retries.
   *
   * @param partitionId The partition ID
   * @param errorMessage Error message describing the failure
   */
  public void failPartition(UUID partitionId, String errorMessage) {
    SearchIndexPartitionRecord record =
        collectionDAO.searchIndexPartitionDAO().findById(partitionId.toString());
    if (record == null) {
      LOG.warn("Partition not found for failure: {}", partitionId);
    } else if (record.retryCount() < MAX_PARTITION_RETRIES) {
      requeuePartition(record, errorMessage);
    } else {
      failPartitionForGood(record, errorMessage);
    }
  }

  // Status-guarded write: if requestStop already moved this row to CANCELLED, updateIfProcessing
  // returns 0 and the cancellation stays authoritative instead of the row being resurrected.
  private void requeuePartition(SearchIndexPartitionRecord record, String errorMessage) {
    int updated =
        collectionDAO
            .searchIndexPartitionDAO()
            .updateIfProcessing(
                record.id(),
                PartitionStatus.PENDING.name(),
                record.cursor(),
                record.processedCount(),
                record.successCount(),
                record.failedCount(),
                null,
                null,
                null,
                null,
                System.currentTimeMillis(),
                errorMessage,
                record.retryCount() + 1);
    if (updated == 0) {
      LOG.info(
          "Skipped retry-requeue of partition {} (entity {}) — row no longer PROCESSING "
              + "(likely cancelled by Stop); leaving authoritative state intact.",
          record.id(),
          record.entityType());
    } else {
      LOG.warn(
          "Partition {} failed, queued for retry ({}/{}): {}",
          record.id(),
          record.retryCount() + 1,
          MAX_PARTITION_RETRIES,
          errorMessage);
    }
  }

  private void failPartitionForGood(SearchIndexPartitionRecord record, String errorMessage) {
    long now = System.currentTimeMillis();
    int updated =
        collectionDAO
            .searchIndexPartitionDAO()
            .updateIfProcessing(
                record.id(),
                PartitionStatus.FAILED.name(),
                record.cursor(),
                record.processedCount(),
                record.successCount(),
                record.failedCount(),
                record.assignedServer(),
                record.claimedAt(),
                record.startedAt(),
                now,
                now,
                errorMessage,
                record.retryCount());
    if (updated == 0) {
      LOG.info(
          "Skipped terminal-failure of partition {} (entity {}) — row no longer PROCESSING "
              + "(likely cancelled by Stop); leaving authoritative state intact.",
          record.id(),
          record.entityType());
    } else {
      LOG.error(
          "Partition {} permanently failed after {} retries: {}",
          record.id(),
          record.retryCount(),
          errorMessage);
      // Record partition completion (with failure) for per-entity index promotion
      if (entityTracker != null) {
        entityTracker.recordPartitionComplete(record.entityType(), true);
      }
      checkAndUpdateJobCompletion(UUID.fromString(record.jobId()));
    }
  }

  /**
   * Start a job that is in READY state.
   *
   * @param jobId The job ID
   */
  public void startJob(UUID jobId) {
    SearchIndexJobDAO jobDAO = collectionDAO.searchIndexJobDAO();

    SearchIndexJob job = getJobById(jobDAO, jobId);

    if (job.getStatus() != IndexJobStatus.READY) {
      throw new IllegalStateException(
          "Job must be in READY state to start. Current: " + job.getStatus());
    }

    SearchIndexJob started =
        job.toBuilder()
            .status(IndexJobStatus.RUNNING)
            .startedAt(System.currentTimeMillis())
            .updatedAt(System.currentTimeMillis())
            .build();

    updateJob(jobDAO, started);
    LOG.info("Started job {}", jobId);
  }

  /**
   * Get all participating servers for a job (derived from partition assignments).
   *
   * @param jobId The job ID
   * @return List of server IDs that have claimed partitions
   */
  public List<String> getParticipatingServers(UUID jobId) {
    SearchIndexPartitionDAO partitionDAO = collectionDAO.searchIndexPartitionDAO();
    return partitionDAO.getAssignedServers(jobId.toString());
  }

  /**
   * Request to stop a running job.
   *
   * @param jobId The job ID
   */
  public void requestStop(UUID jobId) {
    SearchIndexJobDAO jobDAO = collectionDAO.searchIndexJobDAO();

    SearchIndexJob job = getJobById(jobDAO, jobId);

    if (job.isTerminal()) {
      LOG.warn("Cannot stop job {} - already in terminal state: {}", jobId, job.getStatus());
      return;
    }

    long now = System.currentTimeMillis();
    SearchIndexJob stopping =
        job.toBuilder().status(IndexJobStatus.STOPPING).updatedAt(now).build();

    updateJob(jobDAO, stopping);

    // Cancel both PENDING and PROCESSING partitions. The previous cancelPendingPartitions
    // left PROCESSING rows orphaned: workerExecutor.shutdownNow() killed the worker threads
    // but did not update partition status, so checkAndUpdateJobCompletion (which requires
    // processing.isEmpty()) never flipped STOPPING → STOPPED. The strategy's monitor loop
    // kept polling forever and the UI showed "Running" with a ticking timer.
    SearchIndexPartitionDAO partitionDAO = collectionDAO.searchIndexPartitionDAO();
    int cancelled = partitionDAO.cancelInFlightPartitions(jobId.toString(), now);
    LOG.info("Requested stop for job {} ({} in-flight partitions cancelled)", jobId, cancelled);

    // Drive STOPPING → STOPPED immediately so monitorDistributedJob exits without
    // waiting for the next poll tick.
    checkAndUpdateJobCompletion(jobId);
  }

  /**
   * Fails a job that has not ended, recording {@code reason}, and cancels its unfinished partitions
   * so no server goes on claiming them. Returns false when the job had already ended, so the first
   * recorded cause stands.
   */
  public boolean failJob(UUID jobId, String reason) {
    final SearchIndexJobDAO jobDAO = collectionDAO.searchIndexJobDAO();
    boolean failed = false;
    int attempts = 0;
    Optional<SearchIndexJob> unfinished = unfinishedJob(jobDAO, jobId);
    while (unfinished.isPresent() && !failed && attempts < STATUS_WRITE_ATTEMPTS) {
      attempts++;
      failed =
          writeJobStatusIfUnchanged(
              jobDAO,
              unfinished.get().toBuilder().errorMessage(reason).build(),
              IndexJobStatus.FAILED,
              true);
      if (!failed) {
        unfinished = unfinishedJob(jobDAO, jobId);
      }
    }
    if (failed) {
      final int cancelled =
          collectionDAO
              .searchIndexPartitionDAO()
              .cancelInFlightPartitions(jobId.toString(), System.currentTimeMillis());
      LOG.error("Job {} failed, {} unfinished partitions cancelled: {}", jobId, cancelled, reason);
    } else {
      LOG.warn("Job {} had already ended; not failing it again: {}", jobId, reason);
    }
    return failed;
  }

  private Optional<SearchIndexJob> unfinishedJob(SearchIndexJobDAO jobDAO, UUID jobId) {
    return Optional.ofNullable(jobDAO.findById(jobId.toString()))
        .map(this::recordToJob)
        .filter(job -> !job.isTerminal());
  }

  /**
   * Get the current state of a job.
   *
   * @param jobId The job ID
   * @return The job, or empty if not found
   */
  public Optional<SearchIndexJob> getJob(UUID jobId) {
    SearchIndexJobRecord record = collectionDAO.searchIndexJobDAO().findById(jobId.toString());
    if (record == null) {
      return Optional.empty();
    }
    return Optional.of(recordToJob(record));
  }

  /**
   * Get aggregated statistics for a job by querying the database.
   *
   * @param jobId The job ID
   * @return Updated job with aggregated statistics
   */
  public SearchIndexJob getJobWithAggregatedStats(UUID jobId) {
    SearchIndexJobDAO jobDAO = collectionDAO.searchIndexJobDAO();
    SearchIndexPartitionDAO partitionDAO = collectionDAO.searchIndexPartitionDAO();

    SearchIndexJob job = getJobById(jobDAO, jobId);

    // Get aggregated stats from database
    AggregatedStatsRecord stats = partitionDAO.getAggregatedStats(jobId.toString());

    // Get per-entity stats
    List<EntityStatsRecord> entityStatsList = partitionDAO.getEntityStats(jobId.toString());

    // Per-entity timing comes from search_index_server_stats (the per-stage tracker), keyed
    // by entityType. Lookup once into a map to avoid an O(N*M) match in the loop below.
    Map<String, CollectionDAO.SearchIndexServerStatsDAO.EntityStats> entityTimingByType =
        new HashMap<>();
    for (CollectionDAO.SearchIndexServerStatsDAO.EntityStats e :
        collectionDAO.searchIndexServerStatsDAO().getStatsByEntityType(jobId.toString())) {
      entityTimingByType.put(e.entityType(), e);
    }

    Map<String, SearchIndexJob.EntityTypeStats> entityStatsMap = new HashMap<>();
    // Calculate totals from entity stats for consistency (entity stats are always accurate)
    long totalProcessed = 0;
    long totalSuccess = 0;
    long totalFailed = 0;

    for (EntityStatsRecord es : entityStatsList) {
      CollectionDAO.SearchIndexServerStatsDAO.EntityStats timing =
          entityTimingByType.get(es.entityType());
      long partitionWarnings =
          Math.max(0, es.processedRecords() - es.successRecords() - es.failedRecords());
      long timingWarnings = timing != null ? timing.readerWarnings() : 0;
      long maxWarnings = Math.max(0, es.totalRecords() - es.successRecords() - es.failedRecords());
      long entityWarnings = Math.min(Math.max(partitionWarnings, timingWarnings), maxWarnings);
      long entityProcessed =
          Math.max(
              es.processedRecords(), es.successRecords() + es.failedRecords() + entityWarnings);
      entityProcessed = Math.min(es.totalRecords(), entityProcessed);
      entityStatsMap.put(
          es.entityType(),
          SearchIndexJob.EntityTypeStats.builder()
              .entityType(es.entityType())
              .totalRecords(es.totalRecords())
              .processedRecords(entityProcessed)
              .successRecords(es.successRecords())
              .failedRecords(es.failedRecords())
              .warningRecords(entityWarnings)
              .totalPartitions(es.totalPartitions())
              .completedPartitions(es.completedPartitions())
              .failedPartitions(es.failedPartitions())
              .readerTimeMs(timing != null ? timing.readerTimeMs() : 0)
              .processTimeMs(timing != null ? timing.processTimeMs() : 0)
              .sinkTimeMs(timing != null ? timing.sinkTimeMs() : 0)
              .vectorTimeMs(timing != null ? timing.vectorTimeMs() : 0)
              .build());
      totalProcessed += entityProcessed;
      totalSuccess += es.successRecords();
      totalFailed += es.failedRecords();
    }

    // Per-server timing comes from search_index_server_stats grouped by serverId.
    Map<String, CollectionDAO.SearchIndexServerStatsDAO.ServerTimingStats> serverTimingById =
        new HashMap<>();
    for (CollectionDAO.SearchIndexServerStatsDAO.ServerTimingStats s :
        collectionDAO.searchIndexServerStatsDAO().getStatsByServer(jobId.toString())) {
      serverTimingById.put(s.serverId(), s);
    }

    // Get per-server stats for distributed visibility
    List<ServerStatsRecord> serverStatsList = partitionDAO.getServerStats(jobId.toString());
    LOG.debug("Fetched server stats for job {}: {} records from DB", jobId, serverStatsList.size());
    Map<String, SearchIndexJob.ServerStats> serverStatsMap = new HashMap<>();
    for (ServerStatsRecord ss : serverStatsList) {
      LOG.debug(
          "Server stats record: server={}, processed={}, success={}, failed={}",
          ss.serverId(),
          ss.processedRecords(),
          ss.successRecords(),
          ss.failedRecords());
      CollectionDAO.SearchIndexServerStatsDAO.ServerTimingStats timing =
          serverTimingById.get(ss.serverId());
      serverStatsMap.put(
          ss.serverId(),
          SearchIndexJob.ServerStats.builder()
              .serverId(ss.serverId())
              .processedRecords(ss.processedRecords())
              .successRecords(ss.successRecords())
              .failedRecords(ss.failedRecords())
              .totalPartitions(ss.totalPartitions())
              .completedPartitions(ss.completedPartitions())
              .processingPartitions(ss.processingPartitions())
              .readerTimeMs(timing != null ? timing.readerTimeMs() : 0)
              .processTimeMs(timing != null ? timing.processTimeMs() : 0)
              .sinkTimeMs(timing != null ? timing.sinkTimeMs() : 0)
              .vectorTimeMs(timing != null ? timing.vectorTimeMs() : 0)
              .build());
    }

    // Use entity stats sum for job-level stats (more reliable than single aggregation query)
    return job.toBuilder()
        .processedRecords(totalProcessed)
        .successRecords(totalSuccess)
        .failedRecords(totalFailed)
        .entityStats(entityStatsMap)
        .serverStats(serverStatsMap)
        .build();
  }

  /**
   * Get partitions for a job, optionally filtered by status.
   *
   * @param jobId The job ID
   * @param status Optional status filter
   * @return List of partitions
   */
  public List<SearchIndexPartition> getPartitions(UUID jobId, PartitionStatus status) {
    SearchIndexPartitionDAO partitionDAO = collectionDAO.searchIndexPartitionDAO();

    List<SearchIndexPartitionRecord> records;
    if (status != null) {
      records = partitionDAO.findByJobIdAndStatus(jobId.toString(), status.name());
    } else {
      records = partitionDAO.findByJobId(jobId.toString());
    }

    return records.stream().map(this::recordToPartition).collect(Collectors.toList());
  }

  /**
   * Check if a job should be marked as complete and update its status. This method is idempotent —
   * if the job is already in a terminal state, it returns immediately.
   *
   * @param jobId The job ID
   */
  public void checkAndUpdateJobCompletion(UUID jobId) {
    SearchIndexJobDAO jobDAO = collectionDAO.searchIndexJobDAO();
    SearchIndexPartitionDAO partitionDAO = collectionDAO.searchIndexPartitionDAO();

    SearchIndexJobRecord jobRecord = jobDAO.findById(jobId.toString());
    if (jobRecord == null) {
      return;
    }
    SearchIndexJob job = recordToJob(jobRecord);
    if (job.isTerminal()) {
      return;
    }

    // Count partitions by status
    List<SearchIndexPartitionRecord> pending =
        partitionDAO.findByJobIdAndStatus(jobId.toString(), PartitionStatus.PENDING.name());
    List<SearchIndexPartitionRecord> processing =
        partitionDAO.findByJobIdAndStatus(jobId.toString(), PartitionStatus.PROCESSING.name());
    if (pending.isEmpty() && processing.isEmpty()) {
      // All partitions finished. A stop request terminates immediately; every other job hands off
      // to
      // the promotion phase instead of completing. PROMOTING is non-terminal, so the coordinator
      // and
      // its pod stay alive until markPromotionComplete() runs after every staged index is promoted.
      // This closes the race where the pod was torn down on COMPLETED mid-promotion, leaving the
      // tail
      // of entities on stale pre-reindex indexes (fielddata/nested mapping errors after an
      // upgrade).
      boolean stopping = job.getStatus() == IndexJobStatus.STOPPING;
      IndexJobStatus newStatus = stopping ? IndexJobStatus.STOPPED : IndexJobStatus.PROMOTING;

      // Conditional: a write-block failure recorded after the read above must not be overwritten.
      writeJobStatusIfUnchanged(jobDAO, job, newStatus, stopping);

      // Partitions are all terminal now, so the precomputed cursor cache can never be re-claimed;
      // drop it to avoid leaking ~one entry per reindex run for the process lifetime.
      partitionStartCursors.remove(jobId);

      LOG.info("Job {} finished processing, status -> {}", jobId, newStatus);
    }
  }

  /**
   * Flip a job from PROMOTING to its terminal status once the strategy has finished promoting every
   * staged index: COMPLETED when everything promoted cleanly, COMPLETED_WITH_ERRORS when a partition
   * failed/was cancelled or some staged index could not be promoted. No-op unless the job is still
   * PROMOTING, so it is idempotent and safe if another server already terminalized the job.
   */
  public void markPromotionComplete(UUID jobId, boolean allPromoted) {
    markPromotionComplete(jobId, allPromoted, Set.of());
  }

  /**
   * Records the run's outcome once promotion is done. Entities whose staged index could not be
   * promoted are named in the job's error, since they still serve their pre-reindex index.
   *
   * <p>Also records the outcome over a FAILED status the orphan sweep wrote while this coordinator
   * was still promoting: the sweep judged the job by its database heartbeat, which can stall while
   * this server works, so its "abandoned" was wrong.
   */
  public void markPromotionComplete(
      UUID jobId, boolean allPromoted, Set<String> unpromotedEntities) {
    final SearchIndexJobDAO jobDAO = collectionDAO.searchIndexJobDAO();
    Optional.ofNullable(jobDAO.findById(jobId.toString()))
        .map(this::recordToJob)
        .filter(job -> job.getStatus() == IndexJobStatus.PROMOTING || isWronglyAbandoned(job))
        .ifPresent(job -> recordPromotionOutcome(jobDAO, job, allPromoted, unpromotedEntities));
  }

  /** A peer's sweep failed the job as abandoned while this server was still promoting it. */
  private static boolean isWronglyAbandoned(SearchIndexJob job) {
    return job.getStatus() == IndexJobStatus.FAILED
        && JobRecoveryManager.isAbandonment(job.getErrorMessage());
  }

  private void recordPromotionOutcome(
      SearchIndexJobDAO jobDAO,
      SearchIndexJob job,
      boolean allPromoted,
      Set<String> unpromotedEntities) {
    final boolean wronglyAbandoned = isWronglyAbandoned(job);
    final IndexJobStatus finalStatus =
        allPromoted && unpromotedEntities.isEmpty() && !hasFailedOrCancelledPartitions(job.getId())
            ? IndexJobStatus.COMPLETED
            : IndexJobStatus.COMPLETED_WITH_ERRORS;
    writeJobStatusIfUnchanged(
        jobDAO,
        job.toBuilder()
            .errorMessage(promotionError(job, wronglyAbandoned, unpromotedEntities))
            .build(),
        finalStatus,
        true);
    if (wronglyAbandoned) {
      LOG.warn(
          "Job {} was marked abandoned while this server was still promoting it; recording its "
              + "real outcome {}",
          job.getId(),
          finalStatus);
    }
    LOG.info(
        "Job {} promotion finished, status -> {} (allPromoted={}, unpromoted={})",
        job.getId(),
        finalStatus,
        allPromoted,
        unpromotedEntities);
  }

  private static String promotionError(
      SearchIndexJob job, boolean wronglyAbandoned, Set<String> unpromotedEntities) {
    final String kept = wronglyAbandoned ? null : job.getErrorMessage();
    return unpromotedEntities.isEmpty()
        ? kept
        : String.format(
            "Promotion failed for %s; these entities still serve their pre-reindex index",
            new TreeSet<>(unpromotedEntities));
  }

  /**
   * Terminalize a finished-but-orphaned job (RUNNING with all partitions terminal, or stuck
   * PROMOTING) as COMPLETED_WITH_ERRORS: it processed its data, but a cold recovery cannot confirm
   * its staged indexes were promoted, so the run is not treated as a clean rebuild. No-op if the job
   * is already terminal.
   */
  public void markOrphanedJobCompletedWithErrors(UUID jobId) {
    SearchIndexJobDAO jobDAO = collectionDAO.searchIndexJobDAO();
    SearchIndexJobRecord jobRecord = jobDAO.findById(jobId.toString());
    if (jobRecord == null || recordToJob(jobRecord).isTerminal()) {
      return;
    }
    writeJobStatusWithStats(
        jobDAO, recordToJob(jobRecord), IndexJobStatus.COMPLETED_WITH_ERRORS, true);
    partitionStartCursors.remove(jobId);
    LOG.info(
        "Job {} terminalized as COMPLETED_WITH_ERRORS (orphaned before promotion was confirmed)",
        jobId);
  }

  private boolean hasFailedOrCancelledPartitions(UUID jobId) {
    SearchIndexPartitionDAO partitionDAO = collectionDAO.searchIndexPartitionDAO();
    return !partitionDAO
            .findByJobIdAndStatus(jobId.toString(), PartitionStatus.FAILED.name())
            .isEmpty()
        || !partitionDAO
            .findByJobIdAndStatus(jobId.toString(), PartitionStatus.CANCELLED.name())
            .isEmpty();
  }

  /**
   * Writes {@code status} with the partitions' aggregated counts only while the job still has the
   * status it was read with ({@code job}); returns whether it did.
   */
  private boolean writeJobStatusIfUnchanged(
      SearchIndexJobDAO jobDAO, SearchIndexJob job, IndexJobStatus status, boolean terminal) {
    final AggregatedStatsRecord stats =
        collectionDAO.searchIndexPartitionDAO().getAggregatedStats(job.getId().toString());
    final long now = System.currentTimeMillis();
    final String statsJson =
        job.getEntityStats() != null ? JsonUtils.pojoToJson(job.getEntityStats()) : null;
    return jobDAO.updateIfStatus(
            job.getId().toString(),
            job.getStatus().name(),
            status.name(),
            stats != null ? stats.processedRecords() : 0,
            stats != null ? stats.successRecords() : 0,
            stats != null ? stats.failedRecords() : 0,
            statsJson,
            job.getStartedAt(),
            terminal ? now : null,
            now,
            job.getErrorMessage())
        > 0;
  }

  private void writeJobStatusWithStats(
      SearchIndexJobDAO jobDAO, SearchIndexJob job, IndexJobStatus status, boolean terminal) {
    AggregatedStatsRecord stats =
        collectionDAO.searchIndexPartitionDAO().getAggregatedStats(job.getId().toString());
    SearchIndexJob updated =
        job.toBuilder()
            .status(status)
            .processedRecords(stats != null ? stats.processedRecords() : 0)
            .successRecords(stats != null ? stats.successRecords() : 0)
            .failedRecords(stats != null ? stats.failedRecords() : 0)
            .completedAt(terminal ? System.currentTimeMillis() : null)
            .updatedAt(System.currentTimeMillis())
            .build();
    updateJob(jobDAO, updated);
  }

  /**
   * Force-complete any partitions still in PROCESSING state. Called during shutdown/stop to ensure
   * partitions don't stay stuck and block the job from reaching a terminal state.
   */
  public void forceCompleteProcessingPartitions(UUID jobId) {
    SearchIndexPartitionDAO partitionDAO = collectionDAO.searchIndexPartitionDAO();
    List<SearchIndexPartitionRecord> processing =
        partitionDAO.findByJobIdAndStatus(jobId.toString(), PartitionStatus.PROCESSING.name());

    if (!processing.isEmpty()) {
      long now = System.currentTimeMillis();
      for (SearchIndexPartitionRecord p : processing) {
        LOG.warn(
            "Force-cancelling partition {} (entity={}, processed={}, success={}, failed={}) during job stop",
            p.id(),
            p.entityType(),
            p.processedCount(),
            p.successCount(),
            p.failedCount());
        partitionDAO.update(
            p.id(),
            PartitionStatus.CANCELLED.name(),
            p.cursor(),
            p.processedCount(),
            p.successCount(),
            p.failedCount(),
            p.assignedServer(),
            p.claimedAt(),
            p.startedAt(),
            now,
            now,
            "Force-cancelled during job stop",
            p.retryCount());
      }
      LOG.info(
          "Force-cancelled {} processing partitions for stopping job {}", processing.size(), jobId);
    }
  }

  /**
   * Reclaim stale partitions that have not been updated within the timeout period.
   *
   * <p>Partitions that can still be retried are reset to PENDING. Partitions that have exceeded
   * the max retry limit are marked as FAILED to prevent infinite retry loops.
   *
   * @param jobId The job ID
   * @return Number of partitions reclaimed for retry
   */
  public int reclaimStalePartitions(UUID jobId) {
    SearchIndexPartitionDAO partitionDAO = collectionDAO.searchIndexPartitionDAO();

    long staleThreshold = System.currentTimeMillis() - PARTITION_CLAIM_TIMEOUT_MS;
    long now = System.currentTimeMillis();

    // First, fail partitions that have exceeded max retries
    int failed =
        partitionDAO.failStalePartitionsExceedingRetries(
            jobId.toString(), staleThreshold, MAX_PARTITION_RETRIES, now);
    if (failed > 0) {
      LOG.warn(
          "Marked {} stale partitions as FAILED for job {} (exceeded {} retries)",
          failed,
          jobId,
          MAX_PARTITION_RETRIES);
      checkAndUpdateJobCompletion(jobId);
    }

    // Then, reclaim partitions that can still be retried
    int reclaimed =
        partitionDAO.reclaimStalePartitionsForRetry(
            jobId.toString(), staleThreshold, MAX_PARTITION_RETRIES);

    if (reclaimed > 0) {
      LOG.info("Reclaimed {} stale partitions for job {}", reclaimed, jobId);
    }

    return reclaimed;
  }

  /**
   * Try to acquire the global reindex lock.
   *
   * @param jobId The job ID requesting the lock
   * @return true if lock was acquired
   */
  /**
   * Takes the reindex lock for {@code holder} if no live holder has it. Unlike {@link
   * #tryAcquireReindexLock}, a database that cannot be asked throws instead of reading as "taken".
   */
  public boolean acquireReindexLockIfFree(UUID holder) {
    final long now = System.currentTimeMillis();
    return collectionDAO
        .searchReindexLockDAO()
        .tryAcquireLock(REINDEX_LOCK_KEY, holder.toString(), serverId, now, now + LOCK_TIMEOUT_MS);
  }

  public boolean tryAcquireReindexLock(UUID jobId) {
    SearchReindexLockDAO lockDAO = collectionDAO.searchReindexLockDAO();

    long now = System.currentTimeMillis();
    long expiresAt = now + LOCK_TIMEOUT_MS;

    try {
      return lockDAO.tryAcquireLock(REINDEX_LOCK_KEY, jobId.toString(), serverId, now, expiresAt);
    } catch (Exception e) {
      LOG.debug("Failed to acquire reindex lock: {}", e.getMessage());
      return false;
    }
  }

  /**
   * Release the global reindex lock.
   *
   * @param jobId The job ID holding the lock
   */
  public void releaseReindexLock(UUID jobId) {
    SearchReindexLockDAO lockDAO = collectionDAO.searchReindexLockDAO();
    lockDAO.releaseLock(REINDEX_LOCK_KEY, jobId.toString());
    LOG.debug("Released reindex lock for job {}", jobId);
  }

  /**
   * Refresh the reindex lock to prevent expiration.
   *
   * @param jobId The job ID holding the lock
   * @return true if lock was refreshed
   */
  public boolean refreshReindexLock(UUID jobId) {
    SearchReindexLockDAO lockDAO = ReindexControlPlane.of(collectionDAO).lockDAO();

    long now = System.currentTimeMillis();
    long expiresAt = now + LOCK_TIMEOUT_MS;

    return lockDAO.refreshLock(REINDEX_LOCK_KEY, jobId.toString(), serverId, now, expiresAt);
  }

  /**
   * Atomically transfer the reindex lock from one job ID to another.
   *
   * @param fromJobId The current job ID holding the lock
   * @param toJobId The new job ID to transfer the lock to
   * @return true if transfer succeeded, false if lock was lost
   */
  public boolean transferReindexLock(UUID fromJobId, UUID toJobId) {
    SearchReindexLockDAO lockDAO = collectionDAO.searchReindexLockDAO();

    long now = System.currentTimeMillis();
    long expiresAt = now + LOCK_TIMEOUT_MS;

    boolean transferred =
        lockDAO.transferLock(
            REINDEX_LOCK_KEY, fromJobId.toString(), toJobId.toString(), serverId, now, expiresAt);

    if (!transferred) {
      LOG.error(
          "Failed to transfer reindex lock from {} to {} - lock was lost to another server",
          fromJobId,
          toJobId);
    } else {
      LOG.debug("Transferred reindex lock from {} to {}", fromJobId, toJobId);
    }
    return transferred;
  }

  /**
   * Generate a unique prefix for staged indices during recreation.
   *
   * @return The target index prefix
   */
  private String generateTargetIndexPrefix() {
    return "staged_" + System.currentTimeMillis() + "_";
  }

  /**
   * Get recent jobs, optionally filtered by status.
   *
   * @param statuses Optional list of statuses to filter by
   * @param limit Maximum number of jobs to return
   * @return List of recent jobs
   */
  public List<SearchIndexJob> getRecentJobs(List<IndexJobStatus> statuses, int limit) {
    SearchIndexJobDAO jobDAO = collectionDAO.searchIndexJobDAO();

    List<SearchIndexJobRecord> records;
    if (statuses != null && !statuses.isEmpty()) {
      List<String> statusNames = statuses.stream().map(Enum::name).toList();
      records = jobDAO.findByStatusesWithLimit(statusNames, limit);
    } else {
      records = jobDAO.listRecent(limit);
    }

    return records.stream().map(this::recordToJob).collect(Collectors.toList());
  }

  /**
   * Update the staged index mapping for a job. This mapping tells participant servers which staged
   * index to write to for each entity type during index recreation.
   *
   * @param jobId The job ID
   * @param stagedIndexMapping Map of entity type to staged index name
   */
  public void updateStagedIndexMapping(UUID jobId, Map<String, String> stagedIndexMapping) {
    SearchIndexJobDAO jobDAO = collectionDAO.searchIndexJobDAO();
    String mappingJson =
        stagedIndexMapping != null ? JsonUtils.pojoToJson(stagedIndexMapping) : null;
    jobDAO.updateStagedIndexMapping(jobId.toString(), mappingJson, System.currentTimeMillis());
    LOG.info("Updated staged index mapping for job {}: {}", jobId, stagedIndexMapping);
  }

  /**
   * Delete a job and all its partitions.
   *
   * @param jobId The job ID
   */
  public void deleteJob(UUID jobId) {
    SearchIndexJobDAO jobDAO = collectionDAO.searchIndexJobDAO();

    SearchIndexJobRecord record = jobDAO.findById(jobId.toString());
    if (record == null) {
      LOG.warn("Job not found for deletion: {}", jobId);
      return;
    }

    SearchIndexJob job = recordToJob(record);
    if (!job.isTerminal()) {
      throw new IllegalStateException(
          "Cannot delete job in non-terminal state: " + job.getStatus());
    }

    // Partitions are deleted via CASCADE
    jobDAO.delete(jobId.toString());
    // Defensive: checkAndUpdateJobCompletion already evicts on terminal transition,
    // but a job can be inserted, terminate, and then be deleted across server restarts —
    // remove here too so this path is self-sufficient.
    partitionStartCursors.remove(jobId);

    LOG.info("Deleted job {} and its partitions", jobId);
  }

  // ========== Helper methods for record/domain conversion ==========

  private SearchIndexJob getJobById(SearchIndexJobDAO jobDAO, UUID jobId) {
    SearchIndexJobRecord record = jobDAO.findById(jobId.toString());
    if (record == null) {
      throw new IllegalArgumentException("Job not found: " + jobId);
    }
    return recordToJob(record);
  }

  private void insertJob(SearchIndexJobDAO jobDAO, SearchIndexJob job) {
    String jobConfigJson = JsonUtils.pojoToJson(job.getJobConfiguration());
    String statsJson =
        job.getEntityStats() != null ? JsonUtils.pojoToJson(job.getEntityStats()) : null;

    jobDAO.insert(
        job.getId().toString(),
        job.getStatus().name(),
        jobConfigJson,
        job.getTargetIndexPrefix(),
        job.getTotalRecords(),
        job.getProcessedRecords(),
        job.getSuccessRecords(),
        job.getFailedRecords(),
        statsJson,
        job.getCreatedBy(),
        job.getCreatedAt(),
        job.getUpdatedAt(),
        null);
  }

  private void updateJob(SearchIndexJobDAO jobDAO, SearchIndexJob job) {
    String statsJson =
        job.getEntityStats() != null ? JsonUtils.pojoToJson(job.getEntityStats()) : null;

    jobDAO.update(
        job.getId().toString(),
        job.getStatus().name(),
        job.getProcessedRecords(),
        job.getSuccessRecords(),
        job.getFailedRecords(),
        statsJson,
        job.getStartedAt(),
        job.getCompletedAt(),
        job.getUpdatedAt(),
        job.getErrorMessage());
  }

  @SuppressWarnings("unchecked")
  private SearchIndexJob recordToJob(SearchIndexJobRecord record) {
    EventPublisherJob jobConfig =
        JsonUtils.readValue(record.jobConfiguration(), EventPublisherJob.class);

    Map<String, SearchIndexJob.EntityTypeStats> entityStats = null;
    Map<String, String> stagedIndexMapping = null;

    // Parse staged index mapping from dedicated column
    if (record.stagedIndexMapping() != null) {
      stagedIndexMapping = JsonUtils.readValue(record.stagedIndexMapping(), Map.class);
    }

    // Parse entity stats
    if (record.stats() != null) {
      Map<String, Object> statsMap = JsonUtils.readValue(record.stats(), Map.class);
      entityStats = new HashMap<>();

      for (Map.Entry<String, Object> entry : statsMap.entrySet()) {
        Map<String, Object> es = (Map<String, Object>) entry.getValue();
        entityStats.put(
            entry.getKey(),
            SearchIndexJob.EntityTypeStats.builder()
                .entityType((String) es.get("entityType"))
                .totalRecords(((Number) es.getOrDefault("totalRecords", 0)).longValue())
                .processedRecords(((Number) es.getOrDefault("processedRecords", 0)).longValue())
                .successRecords(((Number) es.getOrDefault("successRecords", 0)).longValue())
                .failedRecords(((Number) es.getOrDefault("failedRecords", 0)).longValue())
                .totalPartitions(((Number) es.getOrDefault("totalPartitions", 0)).intValue())
                .completedPartitions(
                    ((Number) es.getOrDefault("completedPartitions", 0)).intValue())
                .failedPartitions(((Number) es.getOrDefault("failedPartitions", 0)).intValue())
                .build());
      }
    }

    return SearchIndexJob.builder()
        .id(UUID.fromString(record.id()))
        .status(IndexJobStatus.valueOf(record.status()))
        .jobConfiguration(jobConfig)
        .targetIndexPrefix(record.targetIndexPrefix())
        .stagedIndexMapping(stagedIndexMapping)
        .totalRecords(record.totalRecords())
        .processedRecords(record.processedRecords())
        .successRecords(record.successRecords())
        .failedRecords(record.failedRecords())
        .entityStats(entityStats)
        .createdBy(record.createdBy())
        .createdAt(record.createdAt())
        .startedAt(record.startedAt())
        .completedAt(record.completedAt())
        .updatedAt(record.updatedAt())
        .errorMessage(record.errorMessage())
        .registrationDeadline(record.registrationDeadline())
        .registeredServerCount(record.registeredServerCount())
        .build();
  }

  private void insertPartition(
      SearchIndexPartitionDAO partitionDAO, SearchIndexPartition partition) {
    partitionDAO.insert(
        partition.getId().toString(),
        partition.getJobId().toString(),
        partition.getEntityType(),
        partition.getPartitionIndex(),
        partition.getRangeStart(),
        partition.getRangeEnd(),
        partition.getEstimatedCount(),
        partition.getWorkUnits(),
        partition.getPriority(),
        partition.getStatus().name(),
        partition.getCursor(),
        partition.getClaimableAt());
  }

  private SearchIndexPartition recordToPartition(SearchIndexPartitionRecord record) {
    return SearchIndexPartition.builder()
        .id(UUID.fromString(record.id()))
        .jobId(UUID.fromString(record.jobId()))
        .entityType(record.entityType())
        .partitionIndex(record.partitionIndex())
        .rangeStart(record.rangeStart())
        .rangeEnd(record.rangeEnd())
        .estimatedCount(record.estimatedCount())
        .workUnits(record.workUnits())
        .priority(record.priority())
        .status(PartitionStatus.valueOf(record.status()))
        .cursor(record.cursor())
        .processedCount(record.processedCount())
        .successCount(record.successCount())
        .failedCount(record.failedCount())
        .assignedServer(record.assignedServer())
        .claimedAt(record.claimedAt())
        .startedAt(record.startedAt())
        .completedAt(record.completedAt())
        .lastUpdateAt(record.lastUpdateAt())
        .lastError(record.lastError())
        .retryCount(record.retryCount())
        .claimableAt(record.claimableAt())
        .build();
  }
}
