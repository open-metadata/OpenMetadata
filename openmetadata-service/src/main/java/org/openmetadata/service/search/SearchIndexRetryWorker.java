package org.openmetadata.service.search;

import static org.openmetadata.service.search.SearchIndexRetryQueue.STATUS_FAILED;
import static org.openmetadata.service.search.SearchIndexRetryQueue.STATUS_PENDING_RETRY_1;
import static org.openmetadata.service.search.SearchIndexRetryQueue.STATUS_PENDING_RETRY_2;
import static org.openmetadata.service.search.SearchIndexRetryQueue.normalize;

import es.co.elastic.clients.elasticsearch._types.ElasticsearchException;
import io.dropwizard.lifecycle.Managed;
import io.micrometer.core.instrument.Metrics;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.tests.TestSuite;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.search.IndexMapping;
import org.openmetadata.service.Entity;
import org.openmetadata.service.apps.bundles.searchIndex.BulkSink;
import org.openmetadata.service.cache.CacheBundle;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.SearchReindexDAOs.SearchIndexRetryQueueDAO.SearchIndexRetryRecord;
import org.openmetadata.service.jdbi3.TestCaseRepository;
import org.openmetadata.service.jdbi3.TestSuiteRepository;
import org.openmetadata.service.search.vector.ChildChunkAccessRefresh;
import org.openmetadata.service.search.vector.VectorIndexService;
import org.openmetadata.service.search.vector.utils.EmbeddedEntityTypes;
import org.openmetadata.service.util.PerRequestContextCleaner;
import org.openmetadata.service.workflows.searchIndex.ReindexingUtil;
import os.org.opensearch.client.opensearch._types.OpenSearchException;

/**
 * Background worker that continuously retries failed live-indexing writes from {@code
 * search_index_retry_queue}.
 *
 * <p>Resilience behaviour:
 *
 * <ul>
 *   <li>Pre-check: skips claiming when the search client is unreachable, with exponential backoff.
 *   <li>Error classification: uses HTTP status codes from ES/OS exceptions to distinguish
 *       non-retryable client errors (4xx except 429) from retryable server/network errors.
 *   <li>Stale recovery: reclaims records stuck IN_PROGRESS for longer than the stale threshold.
 * </ul>
 */
@Slf4j
public class SearchIndexRetryWorker implements Managed {

  private static final int CONSUMER_THREADS = 4;
  private static final int POLL_INTERVAL_SECONDS = 5;
  private static final int CLAIM_BATCH_SIZE = 25;
  private static final int MAX_CASCADE_REINDEX = 5000;
  private static final int CASCADE_BATCH_SIZE = 200;
  private static final int MAX_BACKOFF_SECONDS = 60;
  private static final int FIRST_RETRY_BACKOFF_SECONDS = 10;
  private static final int SECOND_RETRY_BACKOFF_SECONDS = 20;
  private static final int MAX_PROCESSING_ATTEMPTS = 3;
  private static final int CANDIDATE_TYPES_REFRESH_INTERVAL_MS = 60000;
  private static final long STALE_RECOVERY_INTERVAL_MS = 60_000;
  private static final long STALE_THRESHOLD_MS = 10 * 60 * 1000;

  /**
   * How long a claim handed to the chunk refresh thread is renewed, counted from the hand-off, so
   * time spent waiting in the refresh thread's queue counts. A holder listing takes up to
   * {@code PAGE_WAIT} (10 minutes) a page and the refresh thread works one change at a time; a
   * refresh not finished by this limit is taken to have stopped making progress, and its claim is
   * failed as one attempt.
   */
  static final long MAX_HELD_CLAIM_MS = 2 * 60 * 60 * 1000;

  private final CollectionDAO collectionDAO;
  private final SearchRepository searchRepository;
  private final AtomicBoolean running = new AtomicBoolean(false);
  private final List<Thread> workerThreads = new ArrayList<>();
  private final Object candidateTypesLock = new Object();
  private final Object staleRecoveryLock = new Object();

  private final long renewalIntervalMillis;
  private final LongSupplier clock;
  private volatile ScheduledExecutorService claimRenewal;
  private volatile long lastStaleRecoveryAt;
  private volatile long candidateTypesLastRefreshAt;
  private volatile List<String> cachedCandidateEntityTypes = Collections.emptyList();
  private final AtomicInteger consecutiveUnavailableCount = new AtomicInteger();
  // Claims kept while the reconcile or chunk refresh a replay queued runs, renewed independently
  // of the consumers. Each leaves the set when its work reports, its claim is gone, or it expires,
  // so the set holds at most the queued changes and the ones in progress.
  private final Set<HeldClaim> heldClaims = ConcurrentHashMap.newKeySet();

  public SearchIndexRetryWorker(CollectionDAO collectionDAO, SearchRepository searchRepository) {
    this(collectionDAO, searchRepository, STALE_RECOVERY_INTERVAL_MS, System::currentTimeMillis);
  }

  SearchIndexRetryWorker(
      CollectionDAO collectionDAO, SearchRepository searchRepository, long renewalIntervalMillis) {
    this(collectionDAO, searchRepository, renewalIntervalMillis, System::currentTimeMillis);
  }

  SearchIndexRetryWorker(
      CollectionDAO collectionDAO, SearchRepository searchRepository, LongSupplier clock) {
    this(collectionDAO, searchRepository, STALE_RECOVERY_INTERVAL_MS, clock);
  }

  private SearchIndexRetryWorker(
      CollectionDAO collectionDAO,
      SearchRepository searchRepository,
      long renewalIntervalMillis,
      LongSupplier clock) {
    this.collectionDAO = collectionDAO;
    this.searchRepository = searchRepository;
    this.renewalIntervalMillis = renewalIntervalMillis;
    this.clock = clock;
  }

  // ---------------------------------------------------------------------------
  // Lifecycle
  // ---------------------------------------------------------------------------

  @Override
  public void start() {
    if (!running.compareAndSet(false, true)) {
      return;
    }

    claimRenewal =
        Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("search-index-retry-claim-renewal").factory());
    claimRenewal.scheduleWithFixedDelay(
        this::renewHeldClaims, 0, renewalIntervalMillis, TimeUnit.MILLISECONDS);
    for (int i = 0; i < CONSUMER_THREADS; i++) {
      final int workerId = i;
      Thread thread = new Thread(() -> runLoop(workerId), "search-index-retry-worker-" + workerId);
      thread.setDaemon(true);
      workerThreads.add(thread);
      thread.start();
    }

    LOG.info("Started search index retry worker with {} consumer threads", CONSUMER_THREADS);
  }

  @Override
  public void stop() {
    if (!running.compareAndSet(true, false)) {
      return;
    }

    claimRenewal.shutdownNow();
    for (Thread thread : workerThreads) {
      if (thread != null) {
        thread.interrupt();
      }
    }

    for (Thread thread : workerThreads) {
      if (thread == null) {
        continue;
      }
      try {
        thread.join(10_000);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
    }
    workerThreads.clear();
    LOG.info("Stopped search index retry worker");
  }

  // ---------------------------------------------------------------------------
  // Main loop
  // ---------------------------------------------------------------------------

  private void runLoop(int workerId) {
    while (running.get()) {
      try {
        recoverStaleInProgressIfNeeded();

        if (!waitForClientAvailability(workerId)) {
          continue;
        }

        List<SearchIndexRetryRecord> claimed =
            collectionDAO
                .searchIndexRetryQueueDAO()
                .claimPending(
                    CLAIM_BATCH_SIZE, FIRST_RETRY_BACKOFF_SECONDS, SECOND_RETRY_BACKOFF_SECONDS);
        if (claimed.isEmpty()) {
          sleep(POLL_INTERVAL_SECONDS);
          continue;
        }

        for (SearchIndexRetryRecord record : claimed) {
          if (!running.get()) {
            return;
          }
          PerRequestContextCleaner.runInCleanContext(() -> processRecord(record));
        }
      } catch (Throwable failure) {
        // Nothing restarts this thread, so an Error (an OutOfMemoryError, say) must not end it.
        logLoopFailure(workerId, failure);
        sleep(POLL_INTERVAL_SECONDS);
      }
    }
  }

  private static void logLoopFailure(final int workerId, final Throwable failure) {
    try {
      LOG.error("Unexpected error in search index retry worker {}", workerId, failure);
    } catch (Throwable loggingFailure) {
      // Logging allocates and can fail again while the heap is exhausted. Dropping this line is
      // better than letting the error end the worker.
    }
  }

  // ---------------------------------------------------------------------------
  // Record processing
  // ---------------------------------------------------------------------------

  private void processRecord(SearchIndexRetryRecord record) {
    try {
      final var type = normalize(record.getEntityType());
      final var id = normalize(record.getEntityId());
      if (OntologyTermSearch.isTerm(type) && !id.isEmpty()) {
        searchRepository.reindexOntologyTerm(
            new EntityReference().withType(type).withId(UUID.fromString(id)));
        completeClaim(record);
      } else if (isQueuedChunkRefresh(record)) {
        replayQueuedChunkRefresh(record);
      } else {
        processEntityRecord(record);
      }
    } catch (Exception e) {
      handleProcessingError(record, e);
    }
  }

  private void processEntityRecord(SearchIndexRetryRecord record) throws Exception {
    final EntityReference root = resolveEntityReference(record);
    final String entityId = normalize(record.getEntityId());
    if (root != null) {
      EntityInterface<?> rootEntity = reindexEntityCascade(root);
      removeChunksUnlessEmbedded(entityId, root.getType(), rootEntity);
      refreshChunkAccess(rootEntity);
      if (!propagateAfterRetry(rootEntity, record)) {
        completeClaim(record);
      }
    } else if (!entityId.isEmpty()) {
      removeStaleEntityById(entityId, record.getEntityType());
      completeClaim(record);
    } else {
      recordRetryFailure(
          record,
          "Unable to resolve entity for retry from entityId/entityFqn",
          nextRetryStatus(record.getRetryCount()));
    }
  }

  private void handleProcessingError(SearchIndexRetryRecord record, Exception e) {
    String reason = SearchIndexRetryQueue.failureReason("retryFailed", e);
    if (isRetryable(e)) {
      String nextStatus = retryableNextStatus(record.getRetryCount());
      if (!recordRetryFailure(record, reason, nextStatus)) {
        return;
      }
      if (STATUS_FAILED.equals(nextStatus)) {
        reportExhausted(record, e.getMessage());
      } else {
        LOG.debug(
            "Retry failed for entityId={} entityFqn={} nextStatus={}: {}",
            record.getEntityId(),
            record.getEntityFqn(),
            nextStatus,
            e.getMessage());
      }
    } else {
      if (!recordRetryFailure(record, reason, STATUS_FAILED)) {
        return;
      }
      Metrics.counter("search.retry.processed", "result", "non_retryable").increment();
      LOG.warn(
          "Non-retryable error for entityId={} entityFqn={}, marking as FAILED: {}",
          record.getEntityId(),
          record.getEntityFqn(),
          e.getMessage());
    }
  }

  private static void reportExhausted(final SearchIndexRetryRecord record, final String detail) {
    Metrics.counter("search.retry.processed", "result", "exhausted").increment();
    LOG.warn(
        "Retryable failures hit the {}-attempt ceiling for entityId={} entityFqn={}; "
            + "dead-lettering to FAILED: {}",
        MAX_PROCESSING_ATTEMPTS,
        record.getEntityId(),
        record.getEntityFqn(),
        detail);
  }

  void recordReconcileMissed(final SearchIndexRetryRecord record, final String reason) {
    if (InheritedReferenceReconciler.FAILED.equals(reason)) {
      recordCountedFailure(record, InheritedReferenceReconciler.REQUEUE_REASON);
    } else {
      releaseClaim(record);
    }
  }

  private void recordCountedFailure(SearchIndexRetryRecord record, String reason) {
    final String nextStatus = retryableNextStatus(record.getRetryCount());
    if (recordRetryFailure(record, reason, nextStatus) && STATUS_FAILED.equals(nextStatus)) {
      reportExhausted(record, reason);
    }
  }

  boolean recordRetryFailure(SearchIndexRetryRecord record, String reason, String status) {
    String retainedReason =
        SearchIndexRetryQueue.preservePropagationContext(record.getFailureReason(), reason);
    int updated =
        collectionDAO
            .searchIndexRetryQueueDAO()
            .updateFailureAndRetryCount(
                record.getEntityId(),
                record.getEntityFqn(),
                retainedReason,
                status,
                record.getClaimToken());
    if (updated == 0) {
      releaseRequeuedClaim(record);
      return false;
    }
    Metrics.counter("search.retry.processed", "result", "failure").increment();
    return true;
  }

  boolean completeClaim(SearchIndexRetryRecord record) {
    int deleted =
        collectionDAO
            .searchIndexRetryQueueDAO()
            .deleteClaimed(record.getEntityId(), record.getEntityFqn(), record.getClaimToken());
    if (deleted == 0) {
      releaseRequeuedClaim(record);
      return false;
    }
    Metrics.counter("search.retry.processed", "result", "success").increment();
    return true;
  }

  private void releaseRequeuedClaim(SearchIndexRetryRecord record) {
    // The active replay used a snapshot taken before this enqueue. Keep the joined payload
    // pending for the next replay regardless of how this one ended.
    int released =
        collectionDAO
            .searchIndexRetryQueueDAO()
            .releaseRequeuedClaim(
                record.getEntityId(), record.getEntityFqn(), record.getClaimToken());
    if (released == 0) {
      recordSuperseded(record);
    }
  }

  private void recordSuperseded(SearchIndexRetryRecord record) {
    Metrics.counter("search.retry.processed", "result", "superseded").increment();
    LOG.debug(
        "Search retry claim was superseded for entityId={} entityFqn={}",
        record.getEntityId(),
        record.getEntityFqn());
  }

  // ---------------------------------------------------------------------------
  // Entity resolution
  // ---------------------------------------------------------------------------

  private EntityReference resolveEntityReference(SearchIndexRetryRecord record) {
    String entityId = normalize(record.getEntityId());
    String entityFqn = normalize(record.getEntityFqn());
    String entityType = normalize(record.getEntityType());

    if (!entityId.isEmpty()) {
      try {
        UUID uuid = UUID.fromString(entityId);
        EntityReference byHint = resolveByIdWithHint(uuid, entityType);
        if (byHint != null) {
          return byHint;
        }
        EntityReference byId = resolveById(uuid);
        if (byId != null) {
          return byId;
        }
      } catch (IllegalArgumentException ignored) {
        LOG.debug("Invalid entityId {} in retry queue", entityId);
      }
    }

    if (!entityFqn.isEmpty()) {
      EntityReference byHint = resolveByFqnWithHint(entityFqn, entityType);
      if (byHint != null) {
        return byHint;
      }
      return resolveByFqn(entityFqn);
    }
    return null;
  }

  private EntityReference resolveByIdWithHint(UUID id, String entityType) {
    if (entityType.isEmpty()) {
      return null;
    }
    try {
      EntityReference ref = Entity.getEntityReferenceById(entityType, id, Include.ALL);
      if (ref != null && ref.getId() != null) {
        return ref;
      }
    } catch (EntityNotFoundException ignored) {
      // Not found with hint, fall through.
    }
    return null;
  }

  private EntityReference resolveByFqnWithHint(String fqn, String entityType) {
    if (entityType.isEmpty()) {
      return null;
    }
    try {
      EntityReference ref = Entity.getEntityReferenceByName(entityType, fqn, Include.ALL);
      if (ref != null && ref.getId() != null) {
        return ref;
      }
    } catch (EntityNotFoundException ignored) {
      // Not found with hint, fall through.
    }
    return null;
  }

  private EntityReference resolveById(UUID id) {
    List<String> typesToTry = candidateEntityTypes();
    for (String entityType : typesToTry) {
      try {
        EntityReference ref = Entity.getEntityReferenceById(entityType, id, Include.ALL);
        if (ref != null && ref.getId() != null) {
          return ref;
        }
      } catch (EntityNotFoundException ignored) {
        // Entity not found for this type, continue trying others.
      }
    }
    return null;
  }

  private EntityReference resolveByFqn(String fqn) {
    List<String> typesToTry = candidateEntityTypes();
    for (String entityType : typesToTry) {
      try {
        EntityReference ref = Entity.getEntityReferenceByName(entityType, fqn, Include.ALL);
        if (ref != null && ref.getId() != null) {
          return ref;
        }
      } catch (EntityNotFoundException ignored) {
        // Entity not found for this type, continue trying others.
      }
    }
    return null;
  }

  private List<String> candidateEntityTypes() {
    long now = System.currentTimeMillis();
    if (now - candidateTypesLastRefreshAt < CANDIDATE_TYPES_REFRESH_INTERVAL_MS
        && !cachedCandidateEntityTypes.isEmpty()) {
      return cachedCandidateEntityTypes;
    }

    synchronized (candidateTypesLock) {
      long currentTime = System.currentTimeMillis();
      if (currentTime - candidateTypesLastRefreshAt < CANDIDATE_TYPES_REFRESH_INTERVAL_MS
          && !cachedCandidateEntityTypes.isEmpty()) {
        return cachedCandidateEntityTypes;
      }

      Set<String> indexedTypes = searchRepository.getSearchEntities();
      List<String> resolved = new ArrayList<>();
      for (String entityType : Entity.getEntityList()) {
        if (!indexedTypes.contains(entityType)) {
          continue;
        }
        try {
          EntityRepository<?> repository = Entity.getEntityRepository(entityType);
          if (repository != null) {
            resolved.add(entityType);
          }
        } catch (Exception ignored) {
          // Skip non-entity index mappings.
        }
      }

      cachedCandidateEntityTypes = List.copyOf(resolved);
      candidateTypesLastRefreshAt = currentTime;
      return cachedCandidateEntityTypes;
    }
  }

  // ---------------------------------------------------------------------------
  // Reindexing
  // ---------------------------------------------------------------------------

  EntityInterface<?> reindexEntityCascade(EntityReference root) throws Exception {
    ArrayDeque<EntityReference> queue = new ArrayDeque<>();
    Set<String> visited = new HashSet<>();
    List<EntityInterface<?>> entitiesToIndex = new ArrayList<>();
    Map<UUID, Long> relationshipRevisions = new HashMap<>();
    queue.add(root);
    int processed = 0;
    EntityInterface<?> rootEntity = null;

    while (!queue.isEmpty() && processed < MAX_CASCADE_REINDEX) {
      EntityReference current = queue.poll();
      if (current == null || current.getId() == null || current.getType() == null) {
        continue;
      }

      String visitKey = current.getType() + ":" + current.getId();
      if (!visited.add(visitKey)) {
        continue;
      }

      if (!searchRepository.checkIfIndexingIsSupported(current.getType())) {
        continue;
      }

      StableEntitySnapshot snapshot;
      try {
        snapshot = loadStableEntitySnapshot(current);
      } catch (EntityNotFoundException ex) {
        removeStaleEntityById(current.getId().toString(), current.getType());
        continue;
      } catch (Exception ex) {
        throw ex;
      }

      EntityInterface<?> entity = snapshot.entity();
      if (entity == null) {
        throw new IllegalStateException(
            "Loaded an empty entity while processing search retry for " + current.getId());
      }
      if (root.getId().equals(current.getId()) && root.getType().equals(current.getType())) {
        rootEntity = entity;
      }

      entitiesToIndex.add(entity);
      if (snapshot.relationshipRevision() != null) {
        relationshipRevisions.put(entity.getId(), snapshot.relationshipRevision());
      }
      processed++;

      if (entitiesToIndex.size() >= CASCADE_BATCH_SIZE) {
        upsertEntitiesInBulk(entitiesToIndex, relationshipRevisions);
        entitiesToIndex.clear();
        relationshipRevisions.clear();
      }

      addChildrenByRelation(
          queue,
          entity.getId(),
          entity.getEntityReference().getType(),
          Relationship.CONTAINS.ordinal());

      if (Entity.DOMAIN.equals(entity.getEntityReference().getType())
          || Entity.DATA_PRODUCT.equals(entity.getEntityReference().getType())) {
        addChildrenByRelation(
            queue,
            entity.getId(),
            entity.getEntityReference().getType(),
            Relationship.HAS.ordinal());
      }
    }

    if (processed >= MAX_CASCADE_REINDEX) {
      LOG.warn(
          "Stopped retry cascade early after reaching max cascade limit for root {}:{}",
          root.getType(),
          root.getId());
    }

    if (!entitiesToIndex.isEmpty()) {
      upsertEntitiesInBulk(entitiesToIndex, relationshipRevisions);
    }
    return rootEntity;
  }

  /**
   * Replays the record's propagation context and leaves the record claimed until the work the
   * replay handed off has reported: the reconcile of inherited owners and domains it queued, if
   * any, and every chunk refresh it or that reconcile scheduled. The claim is then completed when
   * all of it finished, records one failed attempt when any of it failed, and gives the row back
   * without counting an attempt when any of it was not run, because its queue was full or the
   * server stopped, and none failed. Until then the claim is renewed periodically. A server that
   * dies leaves the claim to go stale, and another worker replays it.
   *
   * @return whether the propagation replay owns completion of the record; otherwise the caller
   *     completes it
   */
  boolean propagateAfterRetry(
      final EntityInterface<?> rootEntity, final SearchIndexRetryRecord record) throws IOException {
    final ChangeDescription propagationChangeDescription =
        SearchIndexRetryQueue.getPropagationContext(record.getFailureReason());
    boolean replayed = false;
    if (rootEntity != null && propagationChangeDescription != null) {
      final HeldClaim held = HeldClaim.untilReported(record, clock.getAsLong());
      final ReconcileClaim claim = new ReconcileClaim(held);
      heldClaims.add(held);
      try {
        claim.handedOff(
            searchRepository.propagateEntityAfterRetry(
                rootEntity, propagationChangeDescription, claim));
        replayed = true;
      } finally {
        if (!replayed) {
          heldClaims.remove(held);
        }
      }
    }
    return replayed;
  }

  private enum ChunkOutcome {
    COMPLETED,
    FAILED,
    NOT_RUN
  }

  /**
   * A record that waits for the work its replay handed off. It counts the chunk refreshes still to
   * report and whether a queued reconcile is, and ends once the replay has returned and none is
   * left. A chunk refresh scheduled after it ended, by a reconcile that a stop took over and that
   * kept running, reports to the retry queue on its own.
   */
  private final class ReconcileClaim implements InheritedReferenceReconciler.ReplayClaim {
    private final HeldClaim held;
    private final SearchIndexRetryRecord record;
    private boolean handedOff;
    private boolean awaitingReconcile;
    private boolean reconcileReported;
    private String reconcileMissed;
    private int pendingChunkRefreshes;
    private boolean ended;
    private boolean chunkFailed;
    private boolean chunkNotRun;
    private boolean failureCounted;
    private boolean deferred;

    ReconcileClaim(final HeldClaim held) {
      this.held = held;
      this.record = held.record();
    }

    synchronized void handedOff(final boolean reconcileQueued) {
      handedOff = true;
      awaitingReconcile = reconcileQueued && !reconcileReported;
      endOnceReported();
    }

    @Override
    public synchronized void finished() {
      reconcileReported(null);
    }

    @Override
    public synchronized void missed(final String reason) {
      reconcileReported(reason);
    }

    private void reconcileReported(final String missedReason) {
      if (!reconcileReported) {
        reconcileReported = true;
        awaitingReconcile = false;
        reconcileMissed = missedReason;
        endOnceReported();
      }
    }

    @Override
    public synchronized InheritedReferenceReconciler.ChunkRefreshReport chunkRefresh() {
      final InheritedReferenceReconciler.ChunkRefreshReport report;
      if (ended) {
        report =
            new InheritedReferenceReconciler.ChunkRefreshReport(
                () -> {}, this::failedAfterTheEnd, this::notRunAfterTheEnd);
      } else {
        pendingChunkRefreshes++;
        final AtomicBoolean reported = new AtomicBoolean();
        report =
            new InheritedReferenceReconciler.ChunkRefreshReport(
                () -> chunkReported(reported, ChunkOutcome.COMPLETED),
                () -> chunkReported(reported, ChunkOutcome.FAILED),
                () -> chunkReported(reported, ChunkOutcome.NOT_RUN));
      }
      return report;
    }

    // A refresh reports once: a completion callback that throws is followed by a failure report.
    private synchronized void chunkReported(
        final AtomicBoolean reported, final ChunkOutcome outcome) {
      if (reported.compareAndSet(false, true)) {
        pendingChunkRefreshes--;
        chunkFailed |= outcome == ChunkOutcome.FAILED;
        chunkNotRun |= outcome == ChunkOutcome.NOT_RUN;
        endOnceReported();
      }
    }

    private void endOnceReported() {
      if (!ended && handedOff && !awaitingReconcile && pendingChunkRefreshes == 0) {
        ended = true;
        // Released before the row is updated: if recording the outcome throws, the claim must stop
        // being renewed so it goes stale and another worker replays the row.
        heldClaims.remove(held);
        recordOutcome();
      }
    }

    // A failed chunk refresh counts whatever the reconcile reported.
    private void recordOutcome() {
      if (chunkFailed) {
        failureCounted = true;
        recordCountedFailure(record, ChildChunkAccessRefresh.REQUEUE_REASON);
      } else if (reconcileMissed != null) {
        failureCounted = InheritedReferenceReconciler.FAILED.equals(reconcileMissed);
        deferred = !failureCounted;
        recordReconcileMissed(record, reconcileMissed);
      } else if (chunkNotRun) {
        deferred = true;
        releaseClaim(record);
      } else {
        completeClaim(record);
      }
    }

    private synchronized void failedAfterTheEnd() {
      if (!failureCounted) {
        failureCounted = true;
        final String status = retryableNextStatus(record.getRetryCount());
        if (SearchIndexRetryQueue.enqueueRetry(
                collectionDAO, record, status, ChildChunkAccessRefresh.REQUEUE_REASON)
            && STATUS_FAILED.equals(status)) {
          reportExhausted(record, ChildChunkAccessRefresh.REQUEUE_REASON);
        }
      }
    }

    // A refresh not run after the claim ended goes back on the row with the attempts it had.
    private synchronized void notRunAfterTheEnd() {
      if (!failureCounted && !deferred) {
        deferred = true;
        final String status =
            record.getRetryCount() >= MAX_PROCESSING_ATTEMPTS - 1
                ? STATUS_PENDING_RETRY_2
                : STATUS_PENDING_RETRY_1;
        SearchIndexRetryQueue.enqueueDeferred(collectionDAO, record, status);
      }
    }
  }

  private StableEntitySnapshot loadStableEntitySnapshot(EntityReference reference) {
    String fields = String.join(",", ReindexingUtil.getSearchIndexFields(reference.getType()));
    if (!isRelationshipRevisionEntityType(reference.getType())) {
      return new StableEntitySnapshot(Entity.getEntity(reference, fields, Include.ALL), null);
    }

    for (int attempt = 0; attempt < 3; attempt++) {
      long revisionBefore = getRelationshipRevision(reference);
      var cachedReadBundle = CacheBundle.getCachedReadBundle();
      if (cachedReadBundle != null) {
        cachedReadBundle.invalidate(reference.getType(), reference.getId());
      }
      EntityInterface<?> entity = Entity.getEntity(reference, fields, Include.ALL);
      if (entity instanceof TestSuite testSuite && !Boolean.FALSE.equals(testSuite.getBasic())) {
        return new StableEntitySnapshot(entity, null);
      }
      long revisionAfter = getRelationshipRevision(reference);
      if (revisionBefore == revisionAfter) {
        return new StableEntitySnapshot(entity, revisionAfter);
      }
    }
    throw new IllegalStateException(
        "Relationships kept changing while preparing search retry for " + reference.getId());
  }

  private boolean isRelationshipRevisionEntityType(String entityType) {
    return Entity.TEST_CASE.equals(entityType) || Entity.TEST_SUITE.equals(entityType);
  }

  private long getRelationshipRevision(EntityReference reference) {
    Map<UUID, Long> revisions =
        Entity.TEST_CASE.equals(reference.getType())
            ? TestCaseRepository.getTestSuiteRelationshipRevisions(List.of(reference.getId()))
            : TestSuiteRepository.getTestsRelationshipRevisions(List.of(reference.getId()));
    return revisions.getOrDefault(reference.getId(), 0L);
  }

  private void upsertEntitiesInBulk(
      List<EntityInterface<?>> entitiesToIndex, Map<UUID, Long> relationshipRevisions)
      throws Exception {
    if (entitiesToIndex.size() == 1 && relationshipRevisions.isEmpty()) {
      upsertEntityDirect(entitiesToIndex.getFirst());
      return;
    }

    Map<String, List<EntityInterface<?>>> entitiesByType = new HashMap<>();
    for (EntityInterface<?> entity : entitiesToIndex) {
      if (entity == null || entity.getEntityReference() == null) {
        continue;
      }
      String entityType = SearchIndexRetryQueue.normalize(entity.getEntityReference().getType());
      if (entityType.isEmpty()) {
        continue;
      }
      entitiesByType.computeIfAbsent(entityType, ignored -> new ArrayList<>()).add(entity);
    }

    if (entitiesByType.isEmpty()) {
      return;
    }

    Set<String> failedEntityIds = ConcurrentHashMap.newKeySet();
    AtomicReference<String> firstFailureDetail = new AtomicReference<>();
    BulkSink bulkSink =
        searchRepository.createBulkSink(
            200, 5, SearchClusterMetrics.DEFAULT_BULK_PAYLOAD_SIZE_BYTES);
    bulkSink.setFailureCallback(
        (entityType, entityId, entityFqn, errorMessage, stage) -> {
          if (entityId != null && !entityId.isEmpty()) {
            failedEntityIds.add(entityId);
          }
          firstFailureDetail.compareAndSet(null, errorMessage);
        });

    try {
      for (Map.Entry<String, List<EntityInterface<?>>> entry : entitiesByType.entrySet()) {
        Map<String, Object> context = new HashMap<>();
        context.put(ReindexingUtil.ENTITY_TYPE_KEY, entry.getKey());
        Map<UUID, Long> typeRelationshipRevisions =
            relationshipRevisionsFor(entry.getValue(), relationshipRevisions);
        if (!typeRelationshipRevisions.isEmpty()) {
          context.put(BulkSink.RELATIONSHIP_REVISIONS_CONTEXT_KEY, typeRelationshipRevisions);
        }
        ReindexingUtil.populateDocBuildContext(context, entry.getKey(), entry.getValue());
        bulkSink.write(entry.getValue(), context);
      }

      if (!relationshipRevisions.isEmpty()) {
        for (Map.Entry<String, List<EntityInterface<?>>> entry : entitiesByType.entrySet()) {
          List<EntityInterface<?>> relationshipEntities =
              entry.getValue().stream()
                  .filter(entity -> relationshipRevisions.containsKey(entity.getId()))
                  .toList();
          if (relationshipEntities.isEmpty()) {
            continue;
          }
          Map<UUID, Long> typeRelationshipRevisions =
              relationshipRevisionsFor(relationshipEntities, relationshipRevisions);
          Map<String, Object> relationshipContext = new HashMap<>();
          relationshipContext.put(ReindexingUtil.ENTITY_TYPE_KEY, entry.getKey());
          relationshipContext.put(BulkSink.SCRIPTED_PARTIAL_UPDATES_CONTEXT_KEY, true);
          relationshipContext.put(
              BulkSink.RELATIONSHIP_REVISIONS_CONTEXT_KEY, typeRelationshipRevisions);
          ReindexingUtil.populateDocBuildContext(
              relationshipContext, entry.getKey(), relationshipEntities);
          bulkSink.write(relationshipEntities, relationshipContext);
        }
      }

      boolean flushComplete = bulkSink.flushAndAwait(60);
      if (!flushComplete) {
        throw new RuntimeException("Retry bulk flush timed out");
      }
    } finally {
      try {
        bulkSink.close();
      } catch (Exception e) {
        LOG.warn("Failed to close retry bulk sink cleanly", e);
      }
    }

    if (!failedEntityIds.isEmpty()) {
      String detail = firstFailureDetail.get();
      throw new RuntimeException(
          "Retry bulk indexing failed for "
              + failedEntityIds.size()
              + " entities"
              + (detail != null ? ": " + detail : ""));
    }
  }

  private Map<UUID, Long> relationshipRevisionsFor(
      List<EntityInterface<?>> entities, Map<UUID, Long> relationshipRevisions) {
    Map<UUID, Long> revisions = new HashMap<>();
    for (EntityInterface<?> entity : entities) {
      Long revision = relationshipRevisions.get(entity.getId());
      if (revision != null) {
        revisions.put(entity.getId(), revision);
      }
    }
    return revisions;
  }

  private void upsertEntityDirect(EntityInterface<?> entity) throws Exception {
    if (entity == null || entity.getEntityReference() == null || entity.getId() == null) {
      return;
    }
    String entityType = entity.getEntityReference().getType();
    if (OntologyTermSearch.isTerm(entityType)) {
      searchRepository.reindexOntologyTerm(entity.getEntityReference());
      return;
    }
    IndexMapping indexMapping = searchRepository.getIndexMapping(entityType);
    if (indexMapping == null) {
      return;
    }
    Object doc =
        searchRepository
            .getSearchIndexFactory()
            .buildIndex(entityType, entity)
            .buildSearchIndexDoc();
    String docJson = JsonUtils.pojoToJson(doc);
    for (String indexName : searchRepository.getWriteIndexNames(indexMapping)) {
      searchRepository
          .getSearchClient()
          .createEntity(indexName, entity.getId().toString(), docJson);
    }
  }

  private void addChildrenByRelation(
      ArrayDeque<EntityReference> queue, UUID fromId, String fromEntityType, int relation) {
    List<CollectionDAO.EntityRelationshipRecord> children =
        collectionDAO.relationshipDAO().findTo(fromId, fromEntityType, relation);
    for (CollectionDAO.EntityRelationshipRecord child : children) {
      if (child == null || child.getId() == null || child.getType() == null) {
        continue;
      }
      if (!searchRepository.checkIfIndexingIsSupported(child.getType())) {
        continue;
      }
      queue.add(new EntityReference().withId(child.getId()).withType(child.getType()));
    }
  }

  void removeStaleEntityById(String entityId, String entityTypeHint) throws Exception {
    String normalizedEntityType = normalize(entityTypeHint);
    Set<String> entityTypes =
        normalizedEntityType.isEmpty()
                || searchRepository.getIndexMapping(normalizedEntityType) == null
            ? searchRepository.getSearchEntities()
            : Set.of(normalizedEntityType);
    for (String entityType : entityTypes) {
      IndexMapping indexMapping = searchRepository.getIndexMapping(entityType);
      if (indexMapping == null) {
        continue;
      }
      String canonicalIndex = indexMapping.getIndexName(searchRepository.getClusterAlias());
      for (String targetIndex : searchRepository.getWriteFanoutTargets(canonicalIndex)) {
        try {
          searchRepository.getSearchClient().deleteEntity(targetIndex, entityId);
        } catch (ElasticsearchException e) {
          if (e.status() != 404) {
            throw e;
          }
        } catch (OpenSearchException e) {
          if (e.status() != 404) {
            throw e;
          }
        }
      }
    }
    removeChunksOf(entityId, normalizedEntityType);
  }

  /**
   * A rename or delete whose chunk refresh could not run is queued under a row of its own, which
   * names no entity. The refresh is replayed from the queued change alone, without resolving the
   * row: the entity may have been deleted since, or its name taken by another entity.
   */
  boolean isQueuedChunkRefresh(SearchIndexRetryRecord record) {
    return SearchRepository.hasQueuedChunkRefreshName(record.getEntityFqn())
        && SearchRepository.carriesChunkRefresh(
            SearchIndexRetryQueue.getPropagationContext(record.getFailureReason()));
  }

  /**
   * Hands the refresh to the chunk refresh thread and keeps the row's claim until it ends: the
   * claim is completed when it has carried every child, and a failed attempt is recorded on it
   * when it could not, so the row dead-letters after {@value #MAX_PROCESSING_ATTEMPTS} attempts and
   * a crash leaves it claimed for the stale recovery to replay.
   */
  void replayQueuedChunkRefresh(SearchIndexRetryRecord record) {
    final String entityId = normalize(record.getEntityId());
    final ChangeDescription queued =
        SearchIndexRetryQueue.getPropagationContext(record.getFailureReason());
    if (queued != null && SearchIndexRetryQueue.isUuid(entityId)) {
      final HeldClaim held = HeldClaim.untilExpiry(record, clock.getAsLong());
      heldClaims.add(held);
      try {
        searchRepository.replayQueuedChunkRefresh(
            SearchRepository.QueuedUnder.ofQueuedRow(
                normalize(record.getEntityType()),
                UUID.fromString(entityId),
                normalize(record.getEntityFqn())),
            queued,
            new SearchRepository.ReplayClaim(
                () -> endHold(held, () -> completeClaim(record)),
                () ->
                    endHold(
                        held,
                        () -> recordCountedFailure(record, ChildChunkAccessRefresh.REQUEUE_REASON)),
                () -> endHold(held, () -> releaseClaim(record))));
      } catch (RuntimeException e) {
        heldClaims.remove(held);
        throw e;
      }
    } else {
      completeClaim(record);
    }
  }

  private void endHold(HeldClaim held, Runnable end) {
    heldClaims.remove(held);
    end.run();
  }

  /**
   * Gives the row back for another replay, delayed by the longer retry backoff, without counting an
   * attempt: the reconcile or chunk refresh did not run (its queue was full or the server stopped),
   * which is not a failure of the work.
   */
  boolean releaseClaim(SearchIndexRetryRecord record) {
    int released =
        collectionDAO
            .searchIndexRetryQueueDAO()
            .releaseClaim(
                record.getEntityId(),
                record.getEntityFqn(),
                STATUS_PENDING_RETRY_2,
                record.getClaimToken());
    if (released == 0) {
      recordSuperseded(record);
    }
    return released > 0;
  }

  /**
   * Keeps the held claims from going stale while the reconcile or chunk refresh they wait for runs,
   * on a thread of its own so that consumers busy with long replays do not delay it. A claim that is
   * gone (completed, failed or taken over) stops being renewed, and the claim of a queued rename or
   * delete refresh held past {@value #MAX_HELD_CLAIM_MS} ms is failed as one attempt.
   */
  void renewHeldClaims() {
    final long now = clock.getAsLong();
    heldClaims.forEach(held -> renewOrExpire(held, now));
  }

  private void renewOrExpire(HeldClaim held, long now) {
    try {
      if (held.expiredAt(now)) {
        if (heldClaims.remove(held)) {
          LOG.warn(
              "The chunk refresh of entityId={} entityFqn={} has run longer than {} ms; failing "
                  + "its claim as one attempt",
              held.record().getEntityId(),
              held.record().getEntityFqn(),
              MAX_HELD_CLAIM_MS);
          recordCountedFailure(held.record(), ChildChunkAccessRefresh.REQUEUE_REASON);
        }
      } else if (renewClaim(held.record()) == 0) {
        heldClaims.remove(held);
      }
    } catch (RuntimeException e) {
      LOG.warn("Failed to renew a held retry claim: {}", e.getMessage());
    }
  }

  private int renewClaim(SearchIndexRetryRecord record) {
    return collectionDAO
        .searchIndexRetryQueueDAO()
        .renewClaim(record.getEntityId(), record.getEntityFqn(), record.getClaimToken());
  }

  /**
   * A claim kept for work a replay handed off. A queued rename or delete refresh expires after
   * {@value #MAX_HELD_CLAIM_MS} ms; a reconcile's claim is kept until the reconcile reports, since
   * it waits behind the other queued reconciles for as long as they take.
   */
  private record HeldClaim(SearchIndexRetryRecord record, long heldSince, boolean expires) {
    static HeldClaim untilExpiry(SearchIndexRetryRecord record, long heldSince) {
      return new HeldClaim(record, heldSince, true);
    }

    static HeldClaim untilReported(SearchIndexRetryRecord record, long heldSince) {
      return new HeldClaim(record, heldSince, false);
    }

    boolean expiredAt(long now) {
      return expires && now - heldSince > MAX_HELD_CLAIM_MS;
    }

    // Compared by identity: two holds of equal rows are two refreshes.
    @Override
    public boolean equals(Object other) {
      return this == other;
    }

    @Override
    public int hashCode() {
      return System.identityHashCode(this);
    }
  }

  /**
   * Chunk documents belong only to a live entity that is still embedded. A retry removes those of
   * an entity that is soft-deleted, no longer embeddable, or replaced under its name by another
   * one, so a live chunk delete the cluster refused is replayed here.
   */
  void removeChunksUnlessEmbedded(String entityId, String entityType, EntityInterface<?> resolved) {
    boolean embedded =
        resolved != null
            && entityId.equals(resolved.getId().toString())
            && !Boolean.TRUE.equals(resolved.getDeleted())
            && Entity.isVectorEmbeddable(resolved);
    if (!entityId.isEmpty() && !embedded) {
      removeChunksOf(entityId, entityType);
    }
  }

  /**
   * A retried entity can hold chunks whose access fields are older than the entity, such as when
   * the refresh that follows a parent's owner, domain or tag change failed or was shed for it. They
   * are rewritten from the entity read again, not from {@code entity}: the reindex read it without
   * some of the fields its chunks are filtered on, and an entity whose chunk 0 another writer
   * changed meanwhile has to be read again to be compared. Chunks already current are left alone.
   */
  void refreshChunkAccess(EntityInterface<?> entity) {
    VectorIndexService vectorService = searchRepository.getVectorIndexService();
    if (vectorService != null
        && searchRepository.isVectorEmbeddingEnabled()
        && holdsChunks(entity)) {
      ChildChunkAccessRefresh.rewriteFromDatabase(
          vectorService, entity.getEntityReference().getType(), List.of(entity.getId()));
    }
  }

  private static boolean holdsChunks(EntityInterface<?> entity) {
    return entity != null
        && EmbeddedEntityTypes.isDataAsset(entity.getEntityReference().getType())
        && !Boolean.TRUE.equals(entity.getDeleted())
        && Entity.isVectorEmbeddable(entity);
  }

  private void removeChunksOf(String entityId, String entityType) {
    VectorIndexService vectorService = searchRepository.getVectorIndexService();
    boolean embeddedType = entityType.isEmpty() || EmbeddedEntityTypes.isEmbedded(entityType);
    if (vectorService != null && embeddedType) {
      vectorService.deleteEntityChunks(entityId);
    }
  }

  private record StableEntitySnapshot(EntityInterface<?> entity, Long relationshipRevision) {}

  // ---------------------------------------------------------------------------
  // Resilience: client availability, backoff, and error classification
  // ---------------------------------------------------------------------------

  /**
   * Returns {@code true} if the search client is reachable. When unreachable, backs off
   * exponentially (5 s → 10 s → 20 s → … → 60 s cap) so the worker does not burn retries while
   * the search cluster is down.
   */
  private boolean waitForClientAvailability(int workerId) {
    if (searchRepository.getSearchClient().isClientAvailable()) {
      consecutiveUnavailableCount.set(0);
      return true;
    }
    int attempt = consecutiveUnavailableCount.incrementAndGet();
    int backoffSeconds =
        Math.min(POLL_INTERVAL_SECONDS * (1 << Math.min(attempt, 4)), MAX_BACKOFF_SECONDS);
    Metrics.counter("search.retry.client.unavailable").increment();
    LOG.warn(
        "Search client unavailable, worker {} backing off for {}s (attempt {})",
        workerId,
        backoffSeconds,
        attempt);
    sleep(backoffSeconds);
    return false;
  }

  /**
   * Classifies an exception as retryable or not by inspecting the cause chain for ES/OS exceptions
   * that carry an HTTP status code. Classification rules:
   *
   * <ul>
   *   <li>{@link IOException} (connection refused, timeout) → always retryable
   *   <li>4xx (except 429) → non-retryable (bad mapping, field limit, version conflict, …)
   *   <li>429 / 5xx → retryable (rate-limited, server error, cluster overload)
   *   <li>No status code found → defaults to retryable (conservative)
   * </ul>
   */
  boolean isRetryable(Throwable t) {
    if (t instanceof IOException) {
      return true;
    }
    int status = extractSearchStatusCode(t);
    if (status > 0) {
      return SearchIndexRetryQueue.isRetryableStatusCode(status);
    }
    return true;
  }

  private int extractSearchStatusCode(Throwable t) {
    Throwable current = t;
    while (current != null) {
      if (current instanceof ElasticsearchException esEx) {
        return esEx.status();
      }
      if (current instanceof OpenSearchException osEx) {
        return osEx.status();
      }
      Throwable cause = current.getCause();
      if (cause == current) {
        break;
      }
      current = cause;
    }
    return -1;
  }

  // ---------------------------------------------------------------------------
  // Scheduling
  // ---------------------------------------------------------------------------

  void recoverStaleInProgressIfNeeded() {
    long now = clock.getAsLong();
    if (now - lastStaleRecoveryAt < STALE_RECOVERY_INTERVAL_MS) {
      return;
    }

    synchronized (staleRecoveryLock) {
      long currentTime = clock.getAsLong();
      if (currentTime - lastStaleRecoveryAt < STALE_RECOVERY_INTERVAL_MS) {
        return;
      }
      lastStaleRecoveryAt = currentTime;

      try {
        java.sql.Timestamp cutoff = new java.sql.Timestamp(currentTime - STALE_THRESHOLD_MS);
        int recovered = collectionDAO.searchIndexRetryQueueDAO().recoverStaleInProgress(cutoff);
        if (recovered > 0) {
          Metrics.counter("search.retry.stale.recovered").increment(recovered);
          LOG.info("Recovered {} stale IN_PROGRESS retry queue records", recovered);
        }
      } catch (Exception e) {
        LOG.warn("Failed to recover stale IN_PROGRESS records: {}", e.getMessage());
      }
    }
  }

  // ---------------------------------------------------------------------------
  // Utilities
  // ---------------------------------------------------------------------------

  private void sleep(int seconds) {
    try {
      Thread.sleep(seconds * 1000L);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  private String nextRetryStatus(int retryCount) {
    return switch (retryCount) {
      case 0 -> STATUS_PENDING_RETRY_1;
      case 1 -> STATUS_PENDING_RETRY_2;
      default -> STATUS_FAILED;
    };
  }

  /**
   * Next status for a transient failure, capped at three processing attempts. Retry claims are
   * delayed by the queue DAO before the second and third attempts.
   */
  String retryableNextStatus(int retryCount) {
    String status;
    if (retryCount == 0) {
      status = STATUS_PENDING_RETRY_1;
    } else if (retryCount < MAX_PROCESSING_ATTEMPTS - 1) {
      status = STATUS_PENDING_RETRY_2;
    } else {
      status = STATUS_FAILED;
    }
    return status;
  }
}
