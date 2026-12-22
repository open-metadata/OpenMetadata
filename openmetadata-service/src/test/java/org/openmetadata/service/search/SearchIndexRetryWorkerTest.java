/*
 *  Copyright 2021 Collate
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
package org.openmetadata.service.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Answers.CALLS_REAL_METHODS;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.openmetadata.service.search.SearchIndexRetryQueue.STATUS_FAILED;
import static org.openmetadata.service.search.SearchIndexRetryQueue.STATUS_IN_PROGRESS;
import static org.openmetadata.service.search.SearchIndexRetryQueue.STATUS_PENDING;
import static org.openmetadata.service.search.SearchIndexRetryQueue.STATUS_PENDING_RETRY_1;
import static org.openmetadata.service.search.SearchIndexRetryQueue.STATUS_PENDING_RETRY_2;

import es.co.elastic.clients.elasticsearch._types.ElasticsearchException;
import java.io.IOException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.tests.TestSuite;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.type.Include;
import org.openmetadata.search.IndexMapping;
import org.openmetadata.service.Entity;
import org.openmetadata.service.apps.bundles.searchIndex.BulkSink;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.SearchReindexDAOs.SearchIndexRetryQueueDAO;
import org.openmetadata.service.jdbi3.SearchReindexDAOs.SearchIndexRetryQueueDAO.SearchIndexRetryRecord;
import org.openmetadata.service.search.vector.ChildChunkAccessRefresh;
import org.openmetadata.service.search.vector.VectorIndexService;
import org.openmetadata.service.workflows.searchIndex.ReindexingUtil;

class SearchIndexRetryWorkerTest {

  private final SearchIndexRetryWorker worker =
      new SearchIndexRetryWorker(mock(CollectionDAO.class), mock(SearchRepository.class));

  @Test
  void retryableNextStatus_escalatesThenCapsAtFailed() {
    assertEquals(STATUS_PENDING_RETRY_1, worker.retryableNextStatus(0));
    assertEquals(
        STATUS_PENDING_RETRY_2,
        worker.retryableNextStatus(1),
        "the second failure schedules the final retry");
    assertEquals(
        STATUS_FAILED,
        worker.retryableNextStatus(2),
        "the third failure exhausts the three-attempt budget");
    assertEquals(STATUS_FAILED, worker.retryableNextStatus(Integer.MAX_VALUE));
  }

  @Test
  void isRetryable_transientAndUnknownRetry_fourXxDoesNot() {
    assertTrue(worker.isRetryable(new IOException("connection reset")), "network errors retry");
    assertTrue(
        worker.isRetryable(new RuntimeException("no status code")),
        "unknown errors default to retryable (conservative)");

    ElasticsearchException badRequest = mock(ElasticsearchException.class);
    when(badRequest.status()).thenReturn(400);
    assertFalse(worker.isRetryable(badRequest), "4xx is a permanent document error");

    ElasticsearchException serverError = mock(ElasticsearchException.class);
    when(serverError.status()).thenReturn(503);
    assertTrue(worker.isRetryable(serverError), "5xx is a transient cluster error");
  }

  @Test
  void claimPendingReturnsTheClaimTokenThatOwnsTheRow() {
    SearchIndexRetryQueueDAO retryQueueDAO =
        mock(SearchIndexRetryQueueDAO.class, CALLS_REAL_METHODS);
    String entityId = UUID.randomUUID().toString();
    String entityFqn = "service.database.table";
    SearchIndexRetryRecord candidate =
        new SearchIndexRetryRecord(
            entityId, entityFqn, "bulk failure", STATUS_PENDING, "table", 0, null);
    when(retryQueueDAO.findRetryCandidates(10, 20, 5)).thenReturn(List.of(candidate));
    when(retryQueueDAO.claimRecord(eq(entityId), eq(entityFqn), eq(STATUS_PENDING), anyString()))
        .thenReturn(1);

    List<SearchIndexRetryRecord> claimed = retryQueueDAO.claimPending(1, 10, 20);

    assertEquals(1, claimed.size());
    SearchIndexRetryRecord claimedRecord = claimed.getFirst();
    assertEquals(STATUS_IN_PROGRESS, claimedRecord.getStatus());
    assertNotNull(claimedRecord.getClaimToken());
    assertFalse(claimedRecord.getClaimToken().isBlank());
    verify(retryQueueDAO)
        .claimRecord(entityId, entityFqn, STATUS_PENDING, claimedRecord.getClaimToken());
  }

  @Test
  void completedStaleClaimDoesNotDeleteNewerQueueWork() {
    CollectionDAO collectionDAO = mock(CollectionDAO.class);
    SearchIndexRetryQueueDAO retryQueueDAO = mock(SearchIndexRetryQueueDAO.class);
    when(collectionDAO.searchIndexRetryQueueDAO()).thenReturn(retryQueueDAO);
    SearchIndexRetryWorker retryWorker =
        new SearchIndexRetryWorker(collectionDAO, mock(SearchRepository.class));
    SearchIndexRetryRecord staleClaim = retryRecordWithClaimToken("stale-claim-token");
    when(retryQueueDAO.deleteClaimed(
            staleClaim.getEntityId(), staleClaim.getEntityFqn(), staleClaim.getClaimToken()))
        .thenReturn(0);

    assertFalse(retryWorker.completeClaim(staleClaim));

    verify(retryQueueDAO)
        .deleteClaimed(staleClaim.getEntityId(), staleClaim.getEntityFqn(), "stale-claim-token");
  }

  @Test
  void failedStaleClaimDoesNotOverwriteNewerQueueWork() {
    CollectionDAO collectionDAO = mock(CollectionDAO.class);
    SearchIndexRetryQueueDAO retryQueueDAO = mock(SearchIndexRetryQueueDAO.class);
    when(collectionDAO.searchIndexRetryQueueDAO()).thenReturn(retryQueueDAO);
    SearchIndexRetryWorker retryWorker =
        new SearchIndexRetryWorker(collectionDAO, mock(SearchRepository.class));
    SearchIndexRetryRecord staleClaim = retryRecordWithClaimToken("stale-claim-token");
    when(retryQueueDAO.updateFailureAndRetryCount(
            staleClaim.getEntityId(),
            staleClaim.getEntityFqn(),
            "retry failed",
            STATUS_PENDING_RETRY_1,
            staleClaim.getClaimToken()))
        .thenReturn(0);

    assertFalse(retryWorker.recordRetryFailure(staleClaim, "retry failed", STATUS_PENDING_RETRY_1));

    verify(retryQueueDAO)
        .updateFailureAndRetryCount(
            staleClaim.getEntityId(),
            staleClaim.getEntityFqn(),
            "retry failed",
            STATUS_PENDING_RETRY_1,
            "stale-claim-token");
  }

  @Test
  void transientEntityLoadFailureKeepsTheRetryClaim() {
    CollectionDAO collectionDAO = mock(CollectionDAO.class);
    SearchRepository searchRepository = mock(SearchRepository.class);
    SearchIndexRetryWorker retryWorker =
        new SearchIndexRetryWorker(collectionDAO, searchRepository);
    EntityReference root = new EntityReference().withId(UUID.randomUUID()).withType(Entity.TOPIC);
    when(searchRepository.checkIfIndexingIsSupported(Entity.TOPIC)).thenReturn(true);

    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
      entityMock
          .when(() -> Entity.getEntity(eq(root), anyString(), eq(Include.ALL)))
          .thenThrow(new RuntimeException("database unavailable"));

      RuntimeException failure =
          assertThrows(RuntimeException.class, () -> retryWorker.reindexEntityCascade(root));

      assertEquals("database unavailable", failure.getMessage());
    }
  }

  @Test
  void staleDeleteReachesCurrentAndStagedIndexes() throws Exception {
    CollectionDAO collectionDAO = mock(CollectionDAO.class);
    SearchRepository searchRepository = mock(SearchRepository.class);
    SearchClient searchClient = mock(SearchClient.class);
    IndexMapping indexMapping = mock(IndexMapping.class);
    SearchIndexRetryWorker retryWorker =
        new SearchIndexRetryWorker(collectionDAO, searchRepository);
    String entityId = UUID.randomUUID().toString();
    when(searchRepository.getIndexMapping(Entity.TOPIC)).thenReturn(indexMapping);
    when(searchRepository.getClusterAlias()).thenReturn("openmetadata");
    when(indexMapping.getIndexName("openmetadata")).thenReturn("openmetadata_topic_search_index");
    when(searchRepository.getWriteFanoutTargets("openmetadata_topic_search_index"))
        .thenReturn(List.of("openmetadata_topic_search_index", "topic_search_index_staged"));
    when(searchRepository.getSearchClient()).thenReturn(searchClient);

    retryWorker.removeStaleEntityById(entityId, Entity.TOPIC);

    verify(searchClient).deleteEntity("openmetadata_topic_search_index", entityId);
    verify(searchClient).deleteEntity("topic_search_index_staged", entityId);
  }

  @Test
  void aWorkerKeepsPollingAfterAnOutOfMemoryError() throws InterruptedException {
    final CollectionDAO collectionDAO = mock(CollectionDAO.class);
    final SearchIndexRetryQueueDAO retryQueueDAO = mock(SearchIndexRetryQueueDAO.class);
    when(collectionDAO.searchIndexRetryQueueDAO()).thenReturn(retryQueueDAO);
    final SearchRepository searchRepository = mock(SearchRepository.class);
    final SearchClient searchClient = mock(SearchClient.class);
    when(searchRepository.getSearchClient()).thenReturn(searchClient);
    when(searchClient.isClientAvailable()).thenReturn(true);
    final AtomicReference<Thread> failedThread = new AtomicReference<>();
    final CountDownLatch polledAgain = new CountDownLatch(1);
    when(retryQueueDAO.claimPending(anyInt(), anyInt(), anyInt()))
        .thenAnswer(
            ignored -> {
              if (failedThread.compareAndSet(null, Thread.currentThread())) {
                throw new OutOfMemoryError("Java heap space");
              }
              if (failedThread.get() == Thread.currentThread()) {
                polledAgain.countDown();
              }
              return List.of();
            });
    final SearchIndexRetryWorker retryWorker =
        new SearchIndexRetryWorker(collectionDAO, searchRepository);

    retryWorker.start();
    try {
      assertTrue(
          polledAgain.await(20, TimeUnit.SECONDS), "the worker that hit the error must poll again");
    } finally {
      retryWorker.stop();
    }
  }

  /**
   * A delete whose chunk refresh could not run is queued in a row of its own under the deleted
   * entity; the retry replays the refresh from that row's queued change, under the entity's name,
   * and keeps the row's claim until the refresh ends.
   */
  @Test
  void aRetryOfAQueuedDeleteReplaysTheChunkRefreshItQueued() {
    final SearchRepository searchRepository = mock(SearchRepository.class);
    final CollectionDAO collectionDAO = mock(CollectionDAO.class);
    final SearchIndexRetryQueueDAO queue = mock(SearchIndexRetryQueueDAO.class);
    when(collectionDAO.searchIndexRetryQueueDAO()).thenReturn(queue);
    final SearchIndexRetryWorker retryWorker =
        new SearchIndexRetryWorker(collectionDAO, searchRepository);
    final UUID domainId = UUID.randomUUID();
    final String queuedUnder = "Sales" + SearchRepository.QUEUED_DELETE_SUFFIX;

    retryWorker.replayQueuedChunkRefresh(queuedDelete(domainId, queuedUnder, 0));
    // A row that names no queued change has nothing to replay and is completed at once.
    retryWorker.replayQueuedChunkRefresh(
        new SearchIndexRetryRecord(
            domainId.toString(),
            queuedUnder,
            "bulk failure",
            STATUS_PENDING,
            Entity.DOMAIN,
            0,
            null));

    final ArgumentCaptor<ChangeDescription> replayed =
        ArgumentCaptor.forClass(ChangeDescription.class);
    verify(searchRepository)
        .replayQueuedChunkRefresh(
            eq(new SearchRepository.QueuedUnder(Entity.DOMAIN, domainId, "Sales")),
            replayed.capture(),
            any(SearchRepository.ReplayClaim.class));
    assertEquals("Sales", replayed.getValue().getFieldsDeleted().getFirst().getOldValue());
    verify(queue, never()).deleteClaimed(domainId.toString(), queuedUnder, "claim");
    verify(queue).deleteClaimed(domainId.toString(), queuedUnder, null);
  }

  /**
   * The row is completed when the refresh it handed to the refresh thread has carried every child,
   * not when it was handed over.
   */
  @Test
  void aQueuedChunkRefreshKeepsItsClaimUntilTheRefreshCompletes() {
    final SearchRepository searchRepository = mock(SearchRepository.class);
    final CollectionDAO collectionDAO = mock(CollectionDAO.class);
    final SearchIndexRetryQueueDAO queue = mock(SearchIndexRetryQueueDAO.class);
    when(collectionDAO.searchIndexRetryQueueDAO()).thenReturn(queue);
    when(queue.deleteClaimed(anyString(), anyString(), anyString())).thenReturn(1);
    final SearchIndexRetryWorker retryWorker =
        new SearchIndexRetryWorker(collectionDAO, searchRepository);
    final SearchIndexRetryRecord row =
        queuedDelete(UUID.randomUUID(), "Sales" + SearchRepository.QUEUED_DELETE_SUFFIX, 0);

    final SearchRepository.ReplayClaim claim = replayedClaim(retryWorker, searchRepository, row);

    verify(queue, never()).deleteClaimed(anyString(), anyString(), anyString());
    claim.completed().run();
    verify(queue).deleteClaimed(row.getEntityId(), row.getEntityFqn(), "claim");
  }

  /** A refresh that fails after it was scheduled is a failed attempt on the same claim. */
  @Test
  void aChunkRefreshThatFailsAfterItWasScheduledRecordsAnAttemptOnTheSameClaim() {
    final SearchRepository searchRepository = mock(SearchRepository.class);
    final CollectionDAO collectionDAO = mock(CollectionDAO.class);
    final SearchIndexRetryQueueDAO queue = mock(SearchIndexRetryQueueDAO.class);
    when(collectionDAO.searchIndexRetryQueueDAO()).thenReturn(queue);
    when(queue.updateFailureAndRetryCount(
            anyString(), anyString(), anyString(), anyString(), anyString()))
        .thenReturn(1);
    final SearchIndexRetryWorker retryWorker =
        new SearchIndexRetryWorker(collectionDAO, searchRepository);
    final SearchIndexRetryRecord row =
        queuedDelete(UUID.randomUUID(), "Sales" + SearchRepository.QUEUED_DELETE_SUFFIX, 0);

    replayedClaim(retryWorker, searchRepository, row).failed().run();

    verify(queue)
        .updateFailureAndRetryCount(
            eq(row.getEntityId()),
            eq(row.getEntityFqn()),
            anyString(),
            eq(STATUS_PENDING_RETRY_1),
            eq("claim"));
    verify(queue, never()).deleteClaimed(row.getEntityId(), row.getEntityFqn(), "claim");
  }

  /** The attempts are counted across failures, so a refresh that keeps failing is dead-lettered. */
  @Test
  void aChunkRefreshThatKeepsFailingIsDeadLetteredAfterTheMaximumAttempts() {
    final SearchRepository searchRepository = mock(SearchRepository.class);
    final CollectionDAO collectionDAO = mock(CollectionDAO.class);
    final SearchIndexRetryQueueDAO queue = mock(SearchIndexRetryQueueDAO.class);
    when(collectionDAO.searchIndexRetryQueueDAO()).thenReturn(queue);
    when(queue.updateFailureAndRetryCount(
            anyString(), anyString(), anyString(), anyString(), anyString()))
        .thenReturn(1);
    final SearchIndexRetryWorker retryWorker =
        new SearchIndexRetryWorker(collectionDAO, searchRepository);
    final String queuedUnder = "Sales" + SearchRepository.QUEUED_DELETE_SUFFIX;
    final UUID domainId = UUID.randomUUID();
    for (int attempts = 0; attempts < 3; attempts++) {
      final SearchIndexRetryRecord row = queuedDelete(domainId, queuedUnder, attempts);
      replayedClaim(retryWorker, searchRepository, row).failed().run();
    }

    final ArgumentCaptor<String> status = ArgumentCaptor.forClass(String.class);
    verify(queue, times(3))
        .updateFailureAndRetryCount(
            anyString(), anyString(), anyString(), status.capture(), anyString());
    assertEquals(
        List.of(STATUS_PENDING_RETRY_1, STATUS_PENDING_RETRY_2, STATUS_FAILED),
        status.getAllValues());
  }

  /** A refresh the queue had no room for, or a stop cut short, did not fail: no attempt is spent. */
  @Test
  void aChunkRefreshThatWasNotRunIsReleasedWithoutSpendingAnAttempt() {
    final SearchRepository searchRepository = mock(SearchRepository.class);
    final CollectionDAO collectionDAO = mock(CollectionDAO.class);
    final SearchIndexRetryQueueDAO queue = mock(SearchIndexRetryQueueDAO.class);
    when(collectionDAO.searchIndexRetryQueueDAO()).thenReturn(queue);
    when(queue.releaseClaim(anyString(), anyString(), anyString(), anyString())).thenReturn(1);
    final SearchIndexRetryWorker retryWorker =
        new SearchIndexRetryWorker(collectionDAO, searchRepository);
    final SearchIndexRetryRecord row =
        queuedDelete(UUID.randomUUID(), "Sales" + SearchRepository.QUEUED_DELETE_SUFFIX, 1);

    replayedClaim(retryWorker, searchRepository, row).released().run();

    verify(queue)
        .releaseClaim(row.getEntityId(), row.getEntityFqn(), STATUS_PENDING_RETRY_2, "claim");
    verify(queue, never())
        .updateFailureAndRetryCount(
            anyString(), anyString(), anyString(), anyString(), anyString());
    verify(queue, never()).deleteClaimed(row.getEntityId(), row.getEntityFqn(), "claim");
  }

  /**
   * The lease of the claim a refresh holds: the stale recovery returns a claim that was not
   * renewed within the threshold to the queue, as the database does.
   */
  private static final class Lease {
    final AtomicLong now = new AtomicLong(1_000_000_000L);
    final AtomicLong claimedAt = new AtomicLong(now.get());
    final AtomicBoolean claimed = new AtomicBoolean(true);
    final SearchRepository searchRepository = mock(SearchRepository.class);
    final SearchIndexRetryQueueDAO queue = mock(SearchIndexRetryQueueDAO.class);
    final SearchIndexRetryWorker worker;

    Lease() {
      final CollectionDAO collectionDAO = mock(CollectionDAO.class);
      when(collectionDAO.searchIndexRetryQueueDAO()).thenReturn(queue);
      when(queue.renewClaim(anyString(), anyString(), anyString()))
          .thenAnswer(
              call -> {
                final boolean held = claimed.get();
                if (held) {
                  claimedAt.set(now.get());
                }
                return held ? 1 : 0;
              });
      when(queue.recoverStaleInProgress(any()))
          .thenAnswer(
              call -> {
                final long cutoff = call.<java.sql.Timestamp>getArgument(0).getTime();
                return claimed.get() && claimedAt.get() < cutoff && claimed.getAndSet(false)
                    ? 1
                    : 0;
              });
      when(queue.deleteClaimed(anyString(), anyString(), anyString()))
          .thenAnswer(call -> claimed.getAndSet(false) ? 1 : 0);
      when(queue.updateFailureAndRetryCount(
              anyString(), anyString(), anyString(), anyString(), anyString()))
          .thenAnswer(call -> claimed.getAndSet(false) ? 1 : 0);
      worker = new SearchIndexRetryWorker(collectionDAO, searchRepository, now::get);
    }

    void tick(int minutes) {
      for (int minute = 0; minute < minutes; minute++) {
        now.addAndGet(60_000);
        worker.recoverStaleInProgressIfNeeded();
      }
    }
  }

  @Test
  void aChunkRefreshThatOutlastsTheStaleThresholdKeepsItsClaimWhileItRuns() {
    final Lease lease = new Lease();
    final SearchIndexRetryRecord row =
        queuedDelete(UUID.randomUUID(), "Sales" + SearchRepository.QUEUED_DELETE_SUFFIX, 0);
    final SearchRepository.ReplayClaim claim =
        replayedClaim(lease.worker, lease.searchRepository, row);

    lease.tick(45);

    assertTrue(lease.claimed.get(), "renewed on every tick, never returned to the queue");
    claim.completed().run();
    verify(lease.queue).deleteClaimed(row.getEntityId(), row.getEntityFqn(), "claim");
    assertFalse(lease.claimed.get());
    lease.tick(2);
    verify(lease.queue, times(45)).renewClaim(row.getEntityId(), row.getEntityFqn(), "claim");
  }

  @Test
  void aChunkRefreshThatNeverEndsStopsBeingRenewedAtTheCapAndCountsOneFailedAttempt() {
    final Lease lease = new Lease();
    final SearchIndexRetryRecord row =
        queuedDelete(UUID.randomUUID(), "Sales" + SearchRepository.QUEUED_DELETE_SUFFIX, 0);
    replayedClaim(lease.worker, lease.searchRepository, row);
    final int renewals = (int) (SearchIndexRetryWorker.MAX_HELD_CLAIM_MS / 60_000);

    lease.tick(renewals + 20);

    verify(lease.queue, times(renewals)).renewClaim(row.getEntityId(), row.getEntityFqn(), "claim");
    verify(lease.queue, times(1))
        .updateFailureAndRetryCount(
            eq(row.getEntityId()),
            eq(row.getEntityFqn()),
            anyString(),
            eq(STATUS_PENDING_RETRY_1),
            eq("claim"));
  }

  @Test
  void aCrashedWorkerThatRenewsNothingIsStillRecoveredByTheStaleRecovery() {
    final Lease lease = new Lease();

    lease.tick(9);
    assertTrue(lease.claimed.get(), "within the stale threshold");
    lease.tick(3);

    assertFalse(lease.claimed.get(), "returned to the queue once the threshold passed");
    verify(lease.queue, never()).renewClaim(anyString(), anyString(), anyString());
  }

  @Test
  void aClaimThatWasTakenOverOrReleasedStopsBeingRenewed() {
    final Lease lease = new Lease();
    final SearchIndexRetryRecord row =
        queuedDelete(UUID.randomUUID(), "Sales" + SearchRepository.QUEUED_DELETE_SUFFIX, 0);
    replayedClaim(lease.worker, lease.searchRepository, row);
    lease.tick(1);
    lease.claimed.set(false);

    lease.tick(3);

    verify(lease.queue, times(2)).renewClaim(row.getEntityId(), row.getEntityFqn(), "claim");
  }

  private SearchRepository.ReplayClaim replayedClaim(
      SearchIndexRetryWorker retryWorker,
      SearchRepository searchRepository,
      SearchIndexRetryRecord row) {
    reset(searchRepository);
    retryWorker.replayQueuedChunkRefresh(row);
    final ArgumentCaptor<SearchRepository.ReplayClaim> claim =
        ArgumentCaptor.forClass(SearchRepository.ReplayClaim.class);
    verify(searchRepository).replayQueuedChunkRefresh(any(), any(), claim.capture());
    return claim.getValue();
  }

  private static SearchIndexRetryRecord queuedDelete(UUID domainId, String queuedUnder, int tries) {
    final ChangeDescription removed =
        new ChangeDescription()
            .withFieldsDeleted(
                List.of(
                    new FieldChange()
                        .withName(SearchRepository.DELETED_CHUNK_VALUE)
                        .withOldValue("Sales")
                        .withNewValue(Entity.DOMAIN)));
    return new SearchIndexRetryRecord(
        domainId.toString(),
        queuedUnder,
        SearchIndexRetryQueue.withPropagationContext(
            ChildChunkAccessRefresh.REQUEUE_REASON, removed),
        STATUS_IN_PROGRESS,
        Entity.DOMAIN,
        tries,
        null,
        "claim");
  }

  /**
   * Only a row whose name has the queued-refresh suffix and whose change names a rename or a deleted
   * value is a queued chunk refresh; any other row under such a name is an ordinary retry row.
   */
  @Test
  void aRowIsAQueuedChunkRefreshOnlyWhenItsChangeNamesARenameOrADeletedValue() {
    final SearchIndexRetryWorker retryWorker =
        new SearchIndexRetryWorker(mock(CollectionDAO.class), mock(SearchRepository.class));
    final String id = UUID.randomUUID().toString();
    final String queuedUnder = "Daily" + SearchRepository.QUEUED_DELETE_SUFFIX;
    final ChangeDescription removed =
        new ChangeDescription()
            .withFieldsDeleted(
                List.of(
                    new FieldChange()
                        .withName(SearchRepository.DELETED_CHUNK_VALUE)
                        .withOldValue("Daily")
                        .withNewValue(Entity.TEST_SUITE)));
    final ChangeDescription reviewersChanged =
        new ChangeDescription().withFieldsUpdated(List.of(new FieldChange().withName("reviewers")));

    assertTrue(
        retryWorker.isQueuedChunkRefresh(
            queuedRow(id, queuedUnder, ChildChunkAccessRefresh.REQUEUE_REASON, removed)));
    assertFalse(
        retryWorker.isQueuedChunkRefresh(
            queuedRow(id, queuedUnder, ChildChunkAccessRefresh.REQUEUE_REASON, reviewersChanged)));
    assertFalse(
        retryWorker.isQueuedChunkRefresh(
            new SearchIndexRetryRecord(
                id, queuedUnder, "bulk failure", STATUS_PENDING, Entity.TEST_SUITE, 0, null)));
    assertFalse(
        retryWorker.isQueuedChunkRefresh(
            queuedRow(id, "Daily", ChildChunkAccessRefresh.REQUEUE_REASON, removed)));
  }

  private static SearchIndexRetryRecord queuedRow(
      String id, String fqn, String reason, ChangeDescription change) {
    return new SearchIndexRetryRecord(
        id,
        fqn,
        SearchIndexRetryQueue.withPropagationContext(reason, change),
        STATUS_PENDING,
        Entity.TEST_SUITE,
        0,
        null);
  }

  /** A live chunk delete the cluster refused reaches the queue, and the retry replays it. */
  @Test
  void aRetryOfAnEntityThatIsGoneRemovesItsChunks() throws Exception {
    SearchRepository searchRepository = mock(SearchRepository.class);
    VectorIndexService vectorService = mock(VectorIndexService.class);
    when(searchRepository.getVectorIndexService()).thenReturn(vectorService);
    when(searchRepository.getSearchEntities()).thenReturn(Set.of());
    SearchIndexRetryWorker retryWorker =
        new SearchIndexRetryWorker(mock(CollectionDAO.class), searchRepository);
    String table = UUID.randomUUID().toString();
    String user = UUID.randomUUID().toString();

    retryWorker.removeStaleEntityById(table, Entity.TABLE);
    retryWorker.removeStaleEntityById(user, Entity.USER);

    verify(vectorService).deleteEntityChunks(table);
    verify(vectorService, never()).deleteEntityChunks(user);
  }

  @Test
  void aRetryRemovesTheChunksOfAnEntityThatIsNoLongerEmbedded() {
    SearchRepository searchRepository = mock(SearchRepository.class);
    VectorIndexService vectorService = mock(VectorIndexService.class);
    when(searchRepository.getVectorIndexService()).thenReturn(vectorService);
    SearchIndexRetryWorker retryWorker =
        new SearchIndexRetryWorker(mock(CollectionDAO.class), searchRepository);
    EntityInterface<?> softDeleted = entity(true);
    EntityInterface<?> optedOut = entity(false);
    EntityInterface<?> embedded = entity(false);
    String replaced = UUID.randomUUID().toString();

    try (MockedStatic<Entity> entities = mockStatic(Entity.class)) {
      entities.when(() -> Entity.isVectorEmbeddable(optedOut)).thenReturn(false);
      entities.when(() -> Entity.isVectorEmbeddable(embedded)).thenReturn(true);
      for (EntityInterface<?> entity : List.of(softDeleted, optedOut, embedded)) {
        retryWorker.removeChunksUnlessEmbedded(entity.getId().toString(), Entity.TABLE, entity);
      }
      retryWorker.removeChunksUnlessEmbedded(replaced, Entity.TABLE, embedded);
    }

    verify(vectorService).deleteEntityChunks(softDeleted.getId().toString());
    verify(vectorService).deleteEntityChunks(optedOut.getId().toString());
    verify(vectorService).deleteEntityChunks(replaced);
    verify(vectorService, never()).deleteEntityChunks(embedded.getId().toString());
  }

  /** The queue's worker removes the chunks of a retried entity only when it is not embedded. */
  @Test
  void processingARetryRemovesTheChunksOfAnEntityOnlyWhenItIsNotEmbedded() throws Exception {
    CollectionDAO collectionDAO = mock(CollectionDAO.class);
    SearchIndexRetryQueueDAO queue = mock(SearchIndexRetryQueueDAO.class);
    when(collectionDAO.searchIndexRetryQueueDAO()).thenReturn(queue);
    when(queue.deleteClaimed(anyString(), anyString(), anyString())).thenReturn(1);
    SearchRepository searchRepository = mock(SearchRepository.class);
    VectorIndexService vectorService = mock(VectorIndexService.class);
    when(searchRepository.getVectorIndexService()).thenReturn(vectorService);
    SearchIndexRetryWorker retryWorker =
        spy(new SearchIndexRetryWorker(collectionDAO, searchRepository));
    doNothing().when(retryWorker).propagateAfterRetry(any(), any());
    EntityInterface<?> softDeleted = entity(true);
    EntityInterface<?> embedded = entity(false);
    Method processRecord =
        SearchIndexRetryWorker.class.getDeclaredMethod(
            "processRecord", SearchIndexRetryRecord.class);
    processRecord.setAccessible(true);

    try (MockedStatic<Entity> entities = mockStatic(Entity.class)) {
      entities.when(() -> Entity.isVectorEmbeddable(embedded)).thenReturn(true);
      for (EntityInterface<?> entity : List.of(softDeleted, embedded)) {
        EntityReference reference =
            new EntityReference().withId(entity.getId()).withType(Entity.TABLE);
        entities
            .when(() -> Entity.getEntityReferenceById(Entity.TABLE, entity.getId(), Include.ALL))
            .thenReturn(reference);
        doReturn(entity).when(retryWorker).reindexEntityCascade(reference);
        processRecord.invoke(retryWorker, retryRecordOf(entity));
      }
    }

    verify(vectorService).deleteEntityChunks(softDeleted.getId().toString());
    verify(vectorService, never()).deleteEntityChunks(embedded.getId().toString());
    verify(queue, times(2)).deleteClaimed(anyString(), anyString(), eq("claim"));
  }

  private static SearchIndexRetryRecord retryRecordOf(EntityInterface<?> entity) {
    return new SearchIndexRetryRecord(
        entity.getId().toString(),
        "service.database.orders",
        "chunk delete refused",
        STATUS_IN_PROGRESS,
        Entity.TABLE,
        0,
        null,
        "claim");
  }

  /** A retried entity's chunks get its current access fields, read with its inherited values. */
  @Test
  void aRetryRewritesTheChunkAccessFieldsOfAnEmbeddedEntityOnly() {
    SearchRepository searchRepository = mock(SearchRepository.class);
    VectorIndexService vectorService = mock(VectorIndexService.class);
    when(searchRepository.getVectorIndexService()).thenReturn(vectorService);
    when(searchRepository.isVectorEmbeddingEnabled()).thenReturn(true);
    SearchIndexRetryWorker retryWorker =
        new SearchIndexRetryWorker(mock(CollectionDAO.class), searchRepository);
    EntityInterface<?> embedded = table(false);
    EntityInterface<?> softDeleted = table(true);
    Table loaded = new Table().withId(embedded.getId()).withName("orders");

    List<Object> rewritten = new ArrayList<>();
    when(vectorService.refreshChunkAccess(anyList(), any(Function.class)))
        .thenAnswer(
            call -> {
              Function<List<UUID>, List<?>> read = call.getArgument(1);
              rewritten.addAll(read.apply(call.getArgument(0)));
              return VectorIndexService.ChunkAccessRefresh.NONE;
            });
    try (MockedStatic<ChildChunkAccessRefresh> loads =
            mockStatic(ChildChunkAccessRefresh.class, CALLS_REAL_METHODS);
        MockedStatic<Entity> entities = mockStatic(Entity.class, CALLS_REAL_METHODS)) {
      entities.when(() -> Entity.isVectorEmbeddable(any())).thenReturn(true);
      loads
          .when(
              () ->
                  ChildChunkAccessRefresh.loadWithInheritedFields(
                      Entity.TABLE, List.of(embedded.getId())))
          .thenAnswer(call -> List.of(loaded));

      retryWorker.refreshChunkAccess(embedded);
      retryWorker.refreshChunkAccess(softDeleted);
      retryWorker.refreshChunkAccess(null);
    }

    assertEquals(List.of(loaded), rewritten);
    verify(vectorService, times(1)).refreshChunkAccess(anyList(), any(Function.class));
  }

  @Test
  void aRetryLeavesChunksAloneWhileVectorSearchIsOff() {
    SearchRepository searchRepository = mock(SearchRepository.class);
    VectorIndexService vectorService = mock(VectorIndexService.class);
    when(searchRepository.getVectorIndexService()).thenReturn(vectorService);
    when(searchRepository.isVectorEmbeddingEnabled()).thenReturn(false);
    SearchIndexRetryWorker retryWorker =
        new SearchIndexRetryWorker(mock(CollectionDAO.class), searchRepository);

    retryWorker.refreshChunkAccess(table(false));

    verify(vectorService, never()).refreshChunkAccess(anyList(), any(Function.class));
  }

  private static EntityInterface<?> table(boolean deleted) {
    EntityInterface<?> table = entity(deleted);
    EntityReference reference = new EntityReference().withId(table.getId()).withType(Entity.TABLE);
    when(table.getEntityReference()).thenReturn(reference);
    return table;
  }

  private static EntityInterface<?> entity(boolean deleted) {
    EntityInterface<?> entity = mock(EntityInterface.class);
    when(entity.getId()).thenReturn(UUID.randomUUID());
    when(entity.getDeleted()).thenReturn(deleted);
    return entity;
  }

  @Test
  void testCaseRetryPreservesThenFencesRelationshipFields() throws Exception {
    SearchRepository searchRepository = mock(SearchRepository.class);
    BulkSink bulkSink = mock(BulkSink.class);
    when(searchRepository.createBulkSink(
            200, 5, SearchClusterMetrics.DEFAULT_BULK_PAYLOAD_SIZE_BYTES))
        .thenReturn(bulkSink);
    when(bulkSink.flushAndAwait(60)).thenReturn(true);
    SearchIndexRetryWorker retryWorker =
        new SearchIndexRetryWorker(mock(CollectionDAO.class), searchRepository);
    UUID testCaseId = UUID.randomUUID();
    EntityInterface<?> testCase = mock(EntityInterface.class);
    when(testCase.getId()).thenReturn(testCaseId);
    when(testCase.getEntityReference())
        .thenReturn(
            new EntityReference().withId(testCaseId).withType(Entity.TEST_CASE).withName("test"));
    Method upsertEntities =
        SearchIndexRetryWorker.class.getDeclaredMethod(
            "upsertEntitiesInBulk", List.class, Map.class);
    upsertEntities.setAccessible(true);

    try (MockedStatic<ReindexingUtil> reindexingUtil = mockStatic(ReindexingUtil.class)) {
      upsertEntities.invoke(retryWorker, List.of(testCase), Map.of(testCaseId, 17L));
    }

    @SuppressWarnings("unchecked")
    ArgumentCaptor<Map<String, Object>> contextCaptor = ArgumentCaptor.forClass(Map.class);
    verify(bulkSink, times(2)).write(eq(List.of(testCase)), contextCaptor.capture());
    Map<String, Object> documentContext = contextCaptor.getAllValues().get(0);
    Map<String, Object> relationshipContext = contextCaptor.getAllValues().get(1);
    assertEquals(
        Map.of(testCaseId, 17L), documentContext.get(BulkSink.RELATIONSHIP_REVISIONS_CONTEXT_KEY));
    assertFalse(documentContext.containsKey(BulkSink.SCRIPTED_PARTIAL_UPDATES_CONTEXT_KEY));
    assertTrue((Boolean) relationshipContext.get(BulkSink.SCRIPTED_PARTIAL_UPDATES_CONTEXT_KEY));
    assertEquals(
        Map.of(testCaseId, 17L),
        relationshipContext.get(BulkSink.RELATIONSHIP_REVISIONS_CONTEXT_KEY));
    verify(bulkSink).flushAndAwait(60);
    verify(bulkSink).close();
  }

  @Test
  void logicalTestSuiteRetryPreservesThenFencesRelationshipFields() throws Exception {
    SearchRepository searchRepository = mock(SearchRepository.class);
    BulkSink bulkSink = mock(BulkSink.class);
    when(searchRepository.createBulkSink(
            200, 5, SearchClusterMetrics.DEFAULT_BULK_PAYLOAD_SIZE_BYTES))
        .thenReturn(bulkSink);
    when(bulkSink.flushAndAwait(60)).thenReturn(true);
    SearchIndexRetryWorker retryWorker =
        new SearchIndexRetryWorker(mock(CollectionDAO.class), searchRepository);
    UUID testSuiteId = UUID.randomUUID();
    TestSuite testSuite = mock(TestSuite.class);
    when(testSuite.getId()).thenReturn(testSuiteId);
    when(testSuite.getBasic()).thenReturn(false);
    when(testSuite.getEntityReference())
        .thenReturn(
            new EntityReference()
                .withId(testSuiteId)
                .withType(Entity.TEST_SUITE)
                .withName("logicalSuite"));
    Method upsertEntities =
        SearchIndexRetryWorker.class.getDeclaredMethod(
            "upsertEntitiesInBulk", List.class, Map.class);
    upsertEntities.setAccessible(true);

    try (MockedStatic<ReindexingUtil> reindexingUtil = mockStatic(ReindexingUtil.class)) {
      upsertEntities.invoke(retryWorker, List.of(testSuite), Map.of(testSuiteId, 23L));
    }

    @SuppressWarnings("unchecked")
    ArgumentCaptor<Map<String, Object>> contextCaptor = ArgumentCaptor.forClass(Map.class);
    verify(bulkSink, times(2)).write(eq(List.of(testSuite)), contextCaptor.capture());
    Map<String, Object> documentContext = contextCaptor.getAllValues().get(0);
    Map<String, Object> relationshipContext = contextCaptor.getAllValues().get(1);
    assertEquals(Entity.TEST_SUITE, documentContext.get(ReindexingUtil.ENTITY_TYPE_KEY));
    assertEquals(
        Map.of(testSuiteId, 23L), documentContext.get(BulkSink.RELATIONSHIP_REVISIONS_CONTEXT_KEY));
    assertFalse(documentContext.containsKey(BulkSink.SCRIPTED_PARTIAL_UPDATES_CONTEXT_KEY));
    assertTrue((Boolean) relationshipContext.get(BulkSink.SCRIPTED_PARTIAL_UPDATES_CONTEXT_KEY));
    assertEquals(
        Map.of(testSuiteId, 23L),
        relationshipContext.get(BulkSink.RELATIONSHIP_REVISIONS_CONTEXT_KEY));
    verify(bulkSink).flushAndAwait(60);
    verify(bulkSink).close();
  }

  @Test
  void successfulRetryReplaysDurablePropagationContext() throws Exception {
    SearchRepository searchRepository = mock(SearchRepository.class);
    SearchIndexRetryWorker retryWorker =
        new SearchIndexRetryWorker(mock(CollectionDAO.class), searchRepository);
    EntityInterface<?> entity = mock(EntityInterface.class);
    ChangeDescription changeDescription =
        new ChangeDescription()
            .withPreviousVersion(1.0)
            .withFieldsAdded(List.of())
            .withFieldsUpdated(
                List.of(
                    new FieldChange()
                        .withName(Entity.FIELD_DISPLAY_NAME)
                        .withOldValue("Old Service")
                        .withNewValue("New Service")))
            .withFieldsDeleted(List.of());
    String failureReason =
        SearchIndexRetryQueue.withPropagationContext("bulk flush timed out", changeDescription);

    retryWorker.propagateAfterRetry(entity, failureReason);

    ArgumentCaptor<ChangeDescription> changeCaptor =
        ArgumentCaptor.forClass(ChangeDescription.class);
    verify(searchRepository).propagateEntityAfterRetry(eq(entity), changeCaptor.capture());
    assertEquals(
        Entity.FIELD_DISPLAY_NAME, changeCaptor.getValue().getFieldsUpdated().getFirst().getName());
    assertEquals(
        "Old Service", changeCaptor.getValue().getFieldsUpdated().getFirst().getOldValue());
    assertEquals(
        "New Service", changeCaptor.getValue().getFieldsUpdated().getFirst().getNewValue());
  }

  private SearchIndexRetryRecord retryRecordWithClaimToken(String claimToken) {
    return new SearchIndexRetryRecord(
        UUID.randomUUID().toString(),
        "service.database.table",
        "original failure",
        STATUS_IN_PROGRESS,
        "table",
        0,
        null,
        claimToken);
  }
}
