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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Answers.CALLS_REAL_METHODS;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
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
  private static final String REPLAY_CLAIM = "replay-claim";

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
    when(retryQueueDAO.readLockedRecord(entityId, entityFqn))
        .thenReturn(
            new SearchIndexRetryRecord(
                entityId,
                entityFqn,
                "updated failure",
                STATUS_IN_PROGRESS,
                "table",
                0,
                null,
                "claimed-token"));

    List<SearchIndexRetryRecord> claimed = retryQueueDAO.claimPending(1, 10, 20);

    assertEquals(1, claimed.size());
    SearchIndexRetryRecord claimedRecord = claimed.getFirst();
    assertEquals(STATUS_IN_PROGRESS, claimedRecord.getStatus());
    assertEquals("claimed-token", claimedRecord.getClaimToken());
    assertEquals("updated failure", claimedRecord.getFailureReason());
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
    doReturn(false).when(retryWorker).propagateAfterRetry(any(), any());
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
    final CollectionDAO collectionDAO = mock(CollectionDAO.class);
    final SearchIndexRetryQueueDAO queue = mock(SearchIndexRetryQueueDAO.class);
    when(collectionDAO.searchIndexRetryQueueDAO()).thenReturn(queue);
    when(queue.deleteClaimed(anyString(), anyString(), anyString())).thenReturn(1);
    SearchIndexRetryWorker retryWorker =
        new SearchIndexRetryWorker(collectionDAO, searchRepository);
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

    final SearchIndexRetryRecord record = recordWithReason(failureReason);
    assertTrue(retryWorker.propagateAfterRetry(entity, record));
    verify(queue)
        .deleteClaimed(record.getEntityId(), record.getEntityFqn(), record.getClaimToken());

    ArgumentCaptor<ChangeDescription> changeCaptor =
        ArgumentCaptor.forClass(ChangeDescription.class);
    verify(searchRepository).propagateEntityAfterRetry(eq(entity), changeCaptor.capture(), any());
    assertEquals(
        Entity.FIELD_DISPLAY_NAME, changeCaptor.getValue().getFieldsUpdated().getFirst().getName());
    assertEquals(
        "Old Service", changeCaptor.getValue().getFieldsUpdated().getFirst().getOldValue());
    assertEquals(
        "New Service", changeCaptor.getValue().getFieldsUpdated().getFirst().getNewValue());
  }

  /**
   * A replay that queues a reconcile of inherited owners and domains leaves its row claimed, and
   * renewed against the stale recovery, until the reconcile ends; the reconcile then completes it.
   */
  @Test
  void aReplayKeepsItsRowClaimedUntilTheReconcileItQueuedFinishes() throws Exception {
    final CollectionDAO collectionDAO = mock(CollectionDAO.class);
    final SearchIndexRetryQueueDAO queue = mock(SearchIndexRetryQueueDAO.class);
    when(collectionDAO.searchIndexRetryQueueDAO()).thenReturn(queue);
    when(queue.deleteClaimed(anyString(), anyString(), anyString())).thenReturn(1);
    final SearchRepository searchRepository = mock(SearchRepository.class);
    final AtomicReference<InheritedReferenceReconciler.ReplayClaim> claim = new AtomicReference<>();
    when(searchRepository.propagateEntityAfterRetry(any(), any(), any()))
        .thenAnswer(
            invocation -> {
              claim.set(invocation.getArgument(2));
              return true;
            });
    final SearchIndexRetryWorker retryWorker =
        new SearchIndexRetryWorker(collectionDAO, searchRepository);
    final SearchIndexRetryRecord record = replayRecord(0);

    assertTrue(retryWorker.propagateAfterRetry(entity(false), record));
    verify(queue, never()).deleteClaimed(anyString(), anyString(), anyString());
    retryWorker.renewHeldClaims();
    verify(queue).renewClaims(List.of(REPLAY_CLAIM));

    claim.get().finished();
    verify(queue).deleteClaimed(record.getEntityId(), record.getEntityFqn(), REPLAY_CLAIM);
    retryWorker.renewHeldClaims();
    verify(queue, times(1)).renewClaims(anyList());
  }

  /**
   * A reconcile that a replay queued and that did not finish counts a failed attempt on the row it
   * was replayed from, rather than queueing a new row with no attempts, so a change whose reconcile
   * keeps failing ends FAILED at the attempt cap.
   */
  @Test
  void aReplayedReconcileThatDoesNotFinishCountsAnAttemptOnItsRow() throws Exception {
    final CollectionDAO collectionDAO = mock(CollectionDAO.class);
    final SearchIndexRetryQueueDAO queue = mock(SearchIndexRetryQueueDAO.class);
    when(collectionDAO.searchIndexRetryQueueDAO()).thenReturn(queue);
    when(queue.updateFailureAndRetryCount(
            anyString(), anyString(), any(), anyString(), anyString()))
        .thenReturn(1);
    final SearchRepository searchRepository = mock(SearchRepository.class);
    final List<InheritedReferenceReconciler.ReplayClaim> claims = new ArrayList<>();
    when(searchRepository.propagateEntityAfterRetry(any(), any(), any()))
        .thenAnswer(
            invocation -> {
              claims.add(invocation.getArgument(2));
              return true;
            });
    final SearchIndexRetryWorker retryWorker =
        new SearchIndexRetryWorker(collectionDAO, searchRepository);

    for (final int attempts : List.of(0, 2)) {
      retryWorker.propagateAfterRetry(entity(false), replayRecord(attempts));
    }
    claims.forEach(claim -> claim.missed(InheritedReferenceReconciler.FAILED));

    final ArgumentCaptor<String> statuses = ArgumentCaptor.forClass(String.class);
    verify(queue, times(2))
        .updateFailureAndRetryCount(
            anyString(), anyString(), any(), statuses.capture(), eq(REPLAY_CLAIM));
    assertEquals(List.of(STATUS_PENDING_RETRY_1, STATUS_FAILED), statuses.getAllValues());
    verify(queue, never()).upsert(any(), any(), any(), any(), any());
  }

  @Test
  void aHeldClaimIsRenewedWhileAllConsumersAreBusy() throws Exception {
    final CollectionDAO collectionDAO = mock(CollectionDAO.class);
    final SearchIndexRetryQueueDAO queue = mock(SearchIndexRetryQueueDAO.class);
    final SearchRepository repository = mock(SearchRepository.class);
    final SearchClient client = mock(SearchClient.class);
    when(collectionDAO.searchIndexRetryQueueDAO()).thenReturn(queue);
    when(repository.getSearchClient()).thenReturn(client);
    when(client.isClientAvailable()).thenReturn(true);
    when(repository.propagateEntityAfterRetry(any(), any(), any())).thenReturn(true);
    final CountDownLatch consumersBusy = new CountDownLatch(4);
    final CountDownLatch release = new CountDownLatch(1);
    final CountDownLatch renewed = new CountDownLatch(1);
    when(queue.claimPending(anyInt(), anyInt(), anyInt()))
        .thenAnswer(
            ignored -> {
              consumersBusy.countDown();
              release.await(10, TimeUnit.SECONDS);
              return List.of();
            });
    when(queue.renewClaims(List.of(REPLAY_CLAIM)))
        .thenAnswer(
            ignored -> {
              renewed.countDown();
              return 1;
            });
    final SearchIndexRetryWorker retryWorker =
        new SearchIndexRetryWorker(collectionDAO, repository, 10);
    retryWorker.start();
    try {
      assertTrue(consumersBusy.await(10, TimeUnit.SECONDS));
      assertTrue(retryWorker.propagateAfterRetry(entity(false), replayRecord(0)));
      assertTrue(renewed.await(5, TimeUnit.SECONDS));
    } finally {
      release.countDown();
      retryWorker.stop();
    }
  }

  @Test
  void queueFullAndStopDeferAReplayWithoutConsumingAttempts() throws Exception {
    final CollectionDAO collectionDAO = mock(CollectionDAO.class);
    final SearchIndexRetryQueueDAO queue = mock(SearchIndexRetryQueueDAO.class);
    when(collectionDAO.searchIndexRetryQueueDAO()).thenReturn(queue);
    when(queue.deferClaim(anyString(), anyString(), anyString())).thenReturn(1);
    final SearchRepository repository = mock(SearchRepository.class);
    final AtomicReference<InheritedReferenceReconciler.ReplayClaim> claim = new AtomicReference<>();
    when(repository.propagateEntityAfterRetry(any(), any(), any()))
        .thenAnswer(
            invocation -> {
              claim.set(invocation.getArgument(2));
              return true;
            });
    final SearchIndexRetryWorker retryWorker =
        new SearchIndexRetryWorker(collectionDAO, repository);
    final SearchIndexRetryRecord record = replayRecord(2);
    for (final String reason :
        List.of(
            InheritedReferenceReconciler.QUEUE_FULL,
            InheritedReferenceReconciler.QUEUE_FULL,
            InheritedReferenceReconciler.QUEUE_FULL,
            InheritedReferenceReconciler.STOPPED)) {
      retryWorker.propagateAfterRetry(entity(false), record);
      claim.get().missed(reason);
    }
    verify(queue, times(4)).deferClaim(record.getEntityId(), record.getEntityFqn(), REPLAY_CLAIM);
    verify(queue, never()).updateFailureAndRetryCount(any(), any(), any(), any(), any());
  }

  @Test
  void threeChunkRefreshFailuresExhaustTheReplayAttempts() throws Exception {
    final CollectionDAO collectionDAO = mock(CollectionDAO.class);
    final SearchIndexRetryQueueDAO queue = mock(SearchIndexRetryQueueDAO.class);
    when(collectionDAO.searchIndexRetryQueueDAO()).thenReturn(queue);
    when(queue.updateFailureAndRetryCount(any(), any(), any(), any(), any())).thenReturn(1);
    final SearchRepository repository = mock(SearchRepository.class);
    final AtomicReference<InheritedReferenceReconciler.ReplayClaim> claim = new AtomicReference<>();
    when(repository.propagateEntityAfterRetry(any(), any(), any()))
        .thenAnswer(
            invocation -> {
              claim.set(invocation.getArgument(2));
              return true;
            });
    final SearchIndexRetryWorker retryWorker =
        new SearchIndexRetryWorker(collectionDAO, repository);
    final SearchIndexRetryRecord initial = replayRecord(0);
    for (final int count : List.of(0, 1, 2)) {
      final SearchIndexRetryRecord record =
          new SearchIndexRetryRecord(
              initial.getEntityId(),
              initial.getEntityFqn(),
              initial.getFailureReason(),
              STATUS_IN_PROGRESS,
              initial.getEntityType(),
              count,
              null,
              REPLAY_CLAIM);
      retryWorker.propagateAfterRetry(entity(false), record);
      final InheritedReferenceReconciler.Parent parent =
          InheritedReferenceReconciler.Parent.replayed(record.getEntityFqn(), claim.get());
      final InheritedReferenceReconciler.Reconcile reconcile =
          new InheritedReferenceReconciler.Reconcile(
              Entity.GLOSSARY_TERM, List.of(parent), Set.of(Entity.FIELD_DOMAINS), Set.of());
      reconcile.requeue();
      reconcile.requeue();
      verify(queue, times(count)).updateFailureAndRetryCount(any(), any(), any(), any(), any());
      retryWorker.renewHeldClaims();
      claim.get().finished();
      reconcile.requeue();
    }
    final ArgumentCaptor<String> statuses = ArgumentCaptor.forClass(String.class);
    verify(queue, times(3))
        .updateFailureAndRetryCount(
            eq(initial.getEntityId()),
            eq(initial.getEntityFqn()),
            any(),
            statuses.capture(),
            eq(REPLAY_CLAIM));
    assertEquals(
        List.of(STATUS_PENDING_RETRY_1, STATUS_PENDING_RETRY_2, STATUS_FAILED),
        statuses.getAllValues());
    verify(queue, times(3)).renewClaims(List.of(REPLAY_CLAIM));
    verify(queue, never()).deleteClaimed(any(), any(), any());
    verify(queue, never()).enqueue(any(), any(), any(), any());
  }

  @Test
  void aLateChunkRefreshFailureEnqueuesTheCountedAttemptOnlyOnce() throws Exception {
    final CollectionDAO collectionDAO = mock(CollectionDAO.class);
    final SearchIndexRetryQueueDAO queue = mock(SearchIndexRetryQueueDAO.class);
    when(collectionDAO.searchIndexRetryQueueDAO()).thenReturn(queue);
    when(queue.deleteClaimed(anyString(), anyString(), anyString())).thenReturn(1);
    final SearchRepository repository = mock(SearchRepository.class);
    final AtomicReference<InheritedReferenceReconciler.ReplayClaim> claim = new AtomicReference<>();
    when(repository.propagateEntityAfterRetry(any(), any(), any()))
        .thenAnswer(
            invocation -> {
              claim.set(invocation.getArgument(2));
              return true;
            });
    final SearchIndexRetryWorker retryWorker =
        new SearchIndexRetryWorker(collectionDAO, repository);
    final SearchIndexRetryRecord record = replayRecord(2);
    retryWorker.propagateAfterRetry(entity(false), record);
    claim.get().finished();
    claim.get().requeue();
    claim.get().requeue();
    verify(queue).deleteClaimed(record.getEntityId(), record.getEntityFqn(), REPLAY_CLAIM);
    verify(queue).enqueueRetry(eq(record), eq(STATUS_FAILED), any());
    verify(queue, never()).updateFailureAndRetryCount(any(), any(), any(), any(), any());
    verify(queue, never()).enqueue(any(), any(), any(), any());
  }

  @Test
  void aStopPreservesTheAttemptOfACompletedReplayWithQueuedRefresh() throws Exception {
    final CollectionDAO collectionDAO = mock(CollectionDAO.class);
    final SearchIndexRetryQueueDAO queue = mock(SearchIndexRetryQueueDAO.class, CALLS_REAL_METHODS);
    when(collectionDAO.searchIndexRetryQueueDAO()).thenReturn(queue);
    when(queue.deleteClaimed(anyString(), anyString(), anyString())).thenReturn(1);
    final SearchRepository repository = mock(SearchRepository.class);
    final AtomicReference<InheritedReferenceReconciler.ReplayClaim> claim = new AtomicReference<>();
    when(repository.propagateEntityAfterRetry(any(), any(), any()))
        .thenAnswer(
            invocation -> {
              claim.set(invocation.getArgument(2));
              return true;
            });
    final SearchIndexRetryWorker retryWorker =
        new SearchIndexRetryWorker(collectionDAO, repository);
    final SearchIndexRetryRecord record = replayRecord(2);
    final AtomicReference<SearchIndexRetryRecord> recreated = new AtomicReference<>();
    doAnswer(
            invocation -> {
              recreated.set(
                  new SearchIndexRetryRecord(
                      record.getEntityId(),
                      record.getEntityFqn(),
                      null,
                      invocation.getArgument(3),
                      record.getEntityType(),
                      invocation.getArgument(4),
                      null));
              return null;
            })
        .when(queue)
        .lockOrCreate(anyString(), anyString(), anyString(), anyString(), anyInt());
    when(queue.readLockedRecord(record.getEntityId(), record.getEntityFqn()))
        .thenAnswer(invocation -> recreated.get());
    final VectorIndexService vector = mock(VectorIndexService.class);
    final CountDownLatch started = new CountDownLatch(1);
    when(vector.executeGenericRequest(anyString(), anyString(), anyString()))
        .thenAnswer(
            invocation -> {
              started.countDown();
              try {
                new CountDownLatch(1).await();
              } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
              }
              return "{}";
            });
    final ChildChunkAccessRefresh refresh = ChildChunkAccessRefresh.forServer(() -> vector);
    final List<ChildChunkAccessRefresh.Children> children =
        List.of(
            new ChildChunkAccessRefresh.Children(
                List.of("table_search_index"),
                List.of(Entity.TABLE),
                "database.id",
                record.getEntityId()));
    try {
      refresh.schedule(ChildChunkAccessRefresh.Refresh.ofChildren(children, () -> {}));
      assertTrue(started.await(10, TimeUnit.SECONDS));
      retryWorker.propagateAfterRetry(entity(false), record);
      claim.get().finished();
      refresh.schedule(ChildChunkAccessRefresh.Refresh.ofChildren(children, claim.get()::requeue));
      refresh.schedule(ChildChunkAccessRefresh.Refresh.ofChildren(children, claim.get()::requeue));
    } finally {
      refresh.close();
    }
    verify(queue)
        .lockOrCreate(
            record.getEntityId(),
            record.getEntityFqn(),
            record.getEntityType(),
            STATUS_PENDING_RETRY_2,
            2);
    verify(queue)
        .saveRetriedReason(
            record.getEntityId(),
            record.getEntityFqn(),
            record.getFailureReason(),
            STATUS_PENDING_RETRY_2,
            2);
  }

  /**
   * A server stop defers a replay without consuming an attempt, and the chunk refreshes its pages
   * queued are dropped by the same stop; the deferred replay schedules them again, so dropping them
   * consumes no attempt either.
   */
  @Test
  void aChunkRefreshDroppedByTheStopThatDeferredItsReplayConsumesNoAttempt() throws Exception {
    final CollectionDAO collectionDAO = mock(CollectionDAO.class);
    final SearchIndexRetryQueueDAO queue = mock(SearchIndexRetryQueueDAO.class);
    when(collectionDAO.searchIndexRetryQueueDAO()).thenReturn(queue);
    when(queue.deferClaim(anyString(), anyString(), anyString())).thenReturn(1);
    final SearchRepository repository = mock(SearchRepository.class);
    final AtomicReference<InheritedReferenceReconciler.ReplayClaim> claim = new AtomicReference<>();
    when(repository.propagateEntityAfterRetry(any(), any(), any()))
        .thenAnswer(
            invocation -> {
              claim.set(invocation.getArgument(2));
              return true;
            });
    final SearchIndexRetryWorker retryWorker =
        new SearchIndexRetryWorker(collectionDAO, repository);
    final SearchIndexRetryRecord record = replayRecord(2);
    retryWorker.propagateAfterRetry(entity(false), record);
    claim.get().missed(InheritedReferenceReconciler.STOPPED);
    try (MockedStatic<ChildChunkAccessRefresh> refresh =
        mockStatic(ChildChunkAccessRefresh.class)) {
      refresh.when(ChildChunkAccessRefresh::requeuingDroppedAtStop).thenReturn(true);
      claim.get().requeue();
    }
    verify(queue).deferClaim(record.getEntityId(), record.getEntityFqn(), REPLAY_CLAIM);
    verify(queue, never()).enqueueRetry(any(), any(), any());
    verify(queue, never()).updateFailureAndRetryCount(any(), any(), any(), any(), any());
  }

  /** A chunk refresh that fails after a stop deferred its replay still counts the attempt. */
  @Test
  void aChunkRefreshFailingAfterAStopDeferredItsReplayCountsTheAttempt() throws Exception {
    final CollectionDAO collectionDAO = mock(CollectionDAO.class);
    final SearchIndexRetryQueueDAO queue = mock(SearchIndexRetryQueueDAO.class);
    when(collectionDAO.searchIndexRetryQueueDAO()).thenReturn(queue);
    when(queue.deferClaim(anyString(), anyString(), anyString())).thenReturn(1);
    final SearchRepository repository = mock(SearchRepository.class);
    final AtomicReference<InheritedReferenceReconciler.ReplayClaim> claim = new AtomicReference<>();
    when(repository.propagateEntityAfterRetry(any(), any(), any()))
        .thenAnswer(
            invocation -> {
              claim.set(invocation.getArgument(2));
              return true;
            });
    final SearchIndexRetryWorker retryWorker =
        new SearchIndexRetryWorker(collectionDAO, repository);
    final SearchIndexRetryRecord record = replayRecord(1);
    retryWorker.propagateAfterRetry(entity(false), record);
    claim.get().missed(InheritedReferenceReconciler.STOPPED);
    claim.get().requeue();
    claim.get().requeue();
    verify(queue).enqueueRetry(eq(record), eq(STATUS_PENDING_RETRY_2), any());
    verify(queue, never()).updateFailureAndRetryCount(any(), any(), any(), any(), any());
  }

  private static SearchIndexRetryRecord replayRecord(final int retryCount) {
    return new SearchIndexRetryRecord(
        UUID.randomUUID().toString(),
        "service.database",
        SearchIndexRetryQueue.withPropagationContext(
            InheritedReferenceReconciler.REQUEUE_REASON,
            new ChangeDescription()
                .withFieldsUpdated(List.of(new FieldChange().withName(Entity.FIELD_DOMAINS)))),
        STATUS_IN_PROGRESS,
        Entity.DATABASE,
        retryCount,
        null,
        REPLAY_CLAIM);
  }

  private static SearchIndexRetryRecord recordWithReason(final String failureReason) {
    return new SearchIndexRetryRecord(
        UUID.randomUUID().toString(),
        "service",
        failureReason,
        STATUS_IN_PROGRESS,
        Entity.DATABASE_SERVICE,
        0,
        null,
        REPLAY_CLAIM);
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
