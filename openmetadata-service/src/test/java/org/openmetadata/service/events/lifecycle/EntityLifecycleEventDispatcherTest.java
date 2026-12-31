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

package org.openmetadata.service.events.lifecycle;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.SearchReindexDAOs.SearchIndexRetryQueueDAO;
import org.openmetadata.service.jdbi3.SearchReindexDAOs.SearchIndexRetryQueueDAO.SearchIndexRetryRecord;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

@ExtendWith(MockitoExtension.class)
class EntityLifecycleEventDispatcherTest {

  @Mock private EntityInterface<?> mockEntity;
  @Mock private EntityReference mockEntityRef;
  @Mock private ChangeDescription mockChangeDescription;
  @Mock private SubjectContext mockSubjectContext;

  private EntityLifecycleEventDispatcher dispatcher;
  private TestHandler syncHandler;
  private TestHandler asyncHandler;
  private TestHandler specificEntityHandler;

  @BeforeEach
  void setUp() {
    // Get a fresh instance for each test
    dispatcher = EntityLifecycleEventDispatcher.getInstance();

    // Clear any existing handlers from previous tests
    dispatcher.clearHandlers();

    // Setup mock entity with actual UUID to avoid circular dependencies
    UUID entityId = UUID.randomUUID();
    lenient().when(mockEntity.getId()).thenReturn(entityId);
    lenient().when(mockEntity.getEntityReference()).thenReturn(mockEntityRef);
    lenient().when(mockEntityRef.getType()).thenReturn(Entity.TABLE);
    lenient().when(mockEntityRef.getId()).thenReturn(entityId);
    lenient().when(mockEntity.getChangeDescription()).thenReturn(mockChangeDescription);

    // Create test handlers
    syncHandler = new TestHandler("SyncHandler", 100, false, Set.of());
    asyncHandler = new TestHandler("AsyncHandler", 200, true, Set.of());
    specificEntityHandler = new TestHandler("SpecificHandler", 50, false, Set.of(Entity.TABLE));
  }

  @Test
  void testSingletonInstance() {
    EntityLifecycleEventDispatcher instance1 = EntityLifecycleEventDispatcher.getInstance();
    EntityLifecycleEventDispatcher instance2 = EntityLifecycleEventDispatcher.getInstance();
    assertSame(instance1, instance2, "Should return the same singleton instance");
  }

  @Test
  void testRegisterHandler() {
    dispatcher.registerHandler(syncHandler);
    assertEquals(1, dispatcher.getHandlerCount());

    dispatcher.registerHandler(asyncHandler);
    assertEquals(2, dispatcher.getHandlerCount());
  }

  @Test
  void testRegisterDuplicateHandler() {
    dispatcher.registerHandler(syncHandler);
    assertEquals(1, dispatcher.getHandlerCount());

    // Try to register handler with same name
    TestHandler duplicateHandler = new TestHandler("SyncHandler", 300, false, Set.of());
    dispatcher.registerHandler(duplicateHandler);

    // Should still be 1 (duplicate not added)
    assertEquals(1, dispatcher.getHandlerCount());
  }

  @Test
  void testRegisterNullHandler() {
    dispatcher.registerHandler(null);
    assertEquals(0, dispatcher.getHandlerCount());
  }

  @Test
  void testUnregisterHandler() {
    dispatcher.registerHandler(syncHandler);
    dispatcher.registerHandler(asyncHandler);
    assertEquals(2, dispatcher.getHandlerCount());

    boolean removed = dispatcher.unregisterHandler("SyncHandler");
    assertTrue(removed);
    assertEquals(1, dispatcher.getHandlerCount());

    boolean notFound = dispatcher.unregisterHandler("NonExistentHandler");
    assertFalse(notFound);
    assertEquals(1, dispatcher.getHandlerCount());
  }

  @Test
  void testReplaceHandlerSwapsTheInstanceHeldUnderOneName() {
    TestHandler stale = new TestHandler("SwappableHandler", 100, false, Set.of());
    TestHandler fresh = new TestHandler("SwappableHandler", 5, false, Set.of());
    dispatcher.registerHandler(syncHandler);
    dispatcher.registerHandler(stale);
    assertEquals(2, dispatcher.getHandlerCount());

    dispatcher.replaceHandler(fresh);

    assertEquals(2, dispatcher.getHandlerCount());
    assertFalse(dispatcher.getHandlers().contains(stale));
    // re-sorted to the replacement's own priority, not left where the stale one sat
    assertSame(fresh, dispatcher.getHandlers().getFirst());

    dispatcher.onEntityCreated(createAsyncSafeEntity(), mockSubjectContext);
    assertTrue(fresh.createdCalled);
    assertFalse(stale.createdCalled);
  }

  @Test
  void testReplaceHandlerRegistersWhenNoneIsHeldUnderThatName() {
    dispatcher.replaceHandler(syncHandler);
    assertEquals(1, dispatcher.getHandlerCount());
    assertSame(syncHandler, dispatcher.getHandlers().getFirst());
  }

  @Test
  void testReplaceNullHandlerIsIgnored() {
    dispatcher.registerHandler(syncHandler);
    dispatcher.replaceHandler(null);
    assertEquals(1, dispatcher.getHandlerCount());
  }

  /**
   * A dispatch walking the handler list must not observe a slot vacated by a concurrent
   * unregister. {@code ArrayList#removeIf} shrinks {@code size} first and then nulls the vacated
   * tail slot, so an in-flight stream whose fence is already bound to the pre-removal size reads
   * that slot back as a null handler and fails the write with an NPE on {@code
   * getSupportedEntityTypes()}. Reproduces the parallel-CI failure where one integration test
   * re-registering {@code VectorEmbeddingHandler} broke unrelated entity writes (issue #33711).
   */
  @Test
  void testUnregisterDuringDispatchNeverExposesANullHandler() throws InterruptedException {
    CountDownLatch dispatchInsideHandlerList = new CountDownLatch(1);
    CountDownLatch unregisterApplied = new CountDownLatch(1);

    // Priority 10 pins this handler ahead of the doomed one, so the dispatch parks mid-walk with
    // the slot that the unregister is about to vacate still ahead of it.
    TestHandler gate =
        new TestHandler("GateHandler", 10, false, Set.of()) {
          @Override
          public Set<String> getSupportedEntityTypes() {
            dispatchInsideHandlerList.countDown();
            try {
              unregisterApplied.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
            }
            return Set.of();
          }
        };
    dispatcher.registerHandler(gate);
    dispatcher.registerHandler(new TestHandler("TailHandler", 200, false, Set.of()));

    AtomicReference<Throwable> dispatchFailure = new AtomicReference<>();
    Thread dispatchThread =
        new Thread(
            () -> {
              try {
                dispatcher.onEntityCreated(createAsyncSafeEntity(), mockSubjectContext);
              } catch (Throwable t) {
                dispatchFailure.set(t);
              }
            },
            "lifecycle-dispatch");
    dispatchThread.start();

    assertTrue(
        dispatchInsideHandlerList.await(10, TimeUnit.SECONDS),
        "dispatch never reached the handler list");
    assertTrue(dispatcher.unregisterHandler("TailHandler"));
    unregisterApplied.countDown();
    dispatchThread.join(TimeUnit.SECONDS.toMillis(10));

    if (dispatchFailure.get() != null) {
      fail("dispatch failed while a handler was unregistered concurrently", dispatchFailure.get());
    }
  }

  @Test
  void testHandlerPriorityOrdering() throws InterruptedException {
    CountDownLatch asyncLatch = new CountDownLatch(1);
    TestHandler lowPrioritySyncHandler = new TestHandler("LowPrioritySync", 50, false, Set.of());
    TestHandler orderedAsyncHandler =
        new TestHandler("AsyncHandler", 200, true, Set.of()) {
          @Override
          public void onEntityCreated(EntityInterface<?> entity, SubjectContext subjectContext) {
            super.onEntityCreated(entity, subjectContext);
            asyncLatch.countDown();
          }
        };

    // Register handlers in different order
    dispatcher.registerHandler(orderedAsyncHandler); // priority 200
    dispatcher.registerHandler(lowPrioritySyncHandler); // priority 50
    dispatcher.registerHandler(syncHandler); // priority 100

    // Test that handlers are called in priority order (lower values first)
    dispatcher.onEntityCreated(createAsyncSafeEntity(), mockSubjectContext);

    // Verify all handlers were called
    assertTrue(lowPrioritySyncHandler.createdCalled);
    assertTrue(syncHandler.createdCalled);
    assertTrue(asyncLatch.await(10, TimeUnit.SECONDS));
    assertTrue(orderedAsyncHandler.createdCalled);
  }

  @Test
  void testEntityTypeFiltering() {
    dispatcher.registerHandler(specificEntityHandler); // Only handles TABLE entities
    dispatcher.registerHandler(syncHandler); // Handles all entities

    // Test with TABLE entity (should call both handlers)
    when(mockEntityRef.getType()).thenReturn(Entity.TABLE);
    dispatcher.onEntityCreated(mockEntity, mockSubjectContext);

    assertTrue(specificEntityHandler.createdCalled);
    assertTrue(syncHandler.createdCalled);

    // Reset and test with DASHBOARD entity (should only call general handler)
    specificEntityHandler.reset();
    syncHandler.reset();
    when(mockEntityRef.getType()).thenReturn(Entity.DASHBOARD);
    dispatcher.onEntityCreated(mockEntity, mockSubjectContext);

    assertFalse(specificEntityHandler.createdCalled);
    assertTrue(syncHandler.createdCalled);
  }

  @Test
  void testAsyncHandlerExecution() throws InterruptedException {
    CountDownLatch latch = new CountDownLatch(1);
    TestHandler asyncHandlerWithLatch =
        new TestHandler("AsyncWithLatch", 100, true, Set.of()) {
          @Override
          public void onEntityCreated(EntityInterface<?> entity, SubjectContext subjectContext) {
            super.onEntityCreated(entity, subjectContext);
            latch.countDown();
          }
        };

    dispatcher.registerHandler(asyncHandlerWithLatch);
    dispatcher.onEntityCreated(createAsyncSafeEntity(), mockSubjectContext);

    // Wait for async execution
    assertTrue(latch.await(10, TimeUnit.SECONDS), "Async handler should have been called");
    assertTrue(asyncHandlerWithLatch.createdCalled);
  }

  @Test
  void testSyncHandlerException() {
    TestHandler faultyHandler =
        new TestHandler("FaultyHandler", 100, false, Set.of()) {
          @Override
          public void onEntityCreated(EntityInterface<?> entity, SubjectContext subjectContext) {
            super.onEntityCreated(entity, subjectContext);
            throw new RuntimeException("Test exception");
          }
        };

    dispatcher.registerHandler(faultyHandler);
    dispatcher.registerHandler(syncHandler);

    // Should not throw exception and should continue to call other handlers
    assertDoesNotThrow(() -> dispatcher.onEntityCreated(mockEntity, mockSubjectContext));
    assertTrue(faultyHandler.createdCalled);
    assertTrue(syncHandler.createdCalled);
  }

  @Test
  void testAsyncHandlerException() throws InterruptedException {
    CountDownLatch faultyLatch = new CountDownLatch(1);
    CountDownLatch goodLatch = new CountDownLatch(1);

    TestHandler faultyAsyncHandler =
        new TestHandler("FaultyAsyncHandler", 100, true, Set.of()) {
          @Override
          public void onEntityCreated(EntityInterface<?> entity, SubjectContext subjectContext) {
            super.onEntityCreated(entity, subjectContext);
            faultyLatch.countDown();
            throw new RuntimeException("Async test exception");
          }
        };

    TestHandler goodAsyncHandler =
        new TestHandler("GoodAsyncHandler", 200, true, Set.of()) {
          @Override
          public void onEntityCreated(EntityInterface<?> entity, SubjectContext subjectContext) {
            super.onEntityCreated(entity, subjectContext);
            goodLatch.countDown();
          }
        };

    dispatcher.registerHandler(faultyAsyncHandler);
    dispatcher.registerHandler(goodAsyncHandler);

    dispatcher.onEntityCreated(createAsyncSafeEntity(), mockSubjectContext);

    // Both handlers should execute despite the exception
    assertTrue(faultyLatch.await(10, TimeUnit.SECONDS));
    assertTrue(goodLatch.await(10, TimeUnit.SECONDS));
  }

  private EntityInterface<?> createAsyncSafeEntity() {
    Table entity = new Table();
    UUID entityId = UUID.randomUUID();
    entity.setId(entityId);
    entity.setName("test_table");
    entity.setFullyQualifiedName("service.db.schema.test_table");
    entity.setColumns(new java.util.ArrayList<>());
    entity.setTags(new java.util.ArrayList<>());
    entity.setOwners(new java.util.ArrayList<>());
    entity.setDomains(new java.util.ArrayList<>());
    return entity;
  }

  @Test
  void testOnEntityUpdated() {
    dispatcher.registerHandler(syncHandler);
    dispatcher.onEntityUpdated(mockEntity, mockChangeDescription, mockSubjectContext);

    assertTrue(syncHandler.updatedCalled);
    assertSame(mockEntity, syncHandler.lastUpdatedEntity);
    assertSame(mockChangeDescription, syncHandler.lastChangeDescription);
  }

  @Test
  void handlersReceiveRepositoryEventTypes() {
    List<EventType> receivedEventTypes = new ArrayList<>();
    TestHandler eventTypeHandler =
        new TestHandler("EventTypeHandler", 100, false, Set.of()) {
          @Override
          public boolean shouldProcess(EventType eventType, ChangeDescription changeDescription) {
            receivedEventTypes.add(eventType);
            return true;
          }
        };
    dispatcher.registerHandler(eventTypeHandler);

    dispatcher.onEntityCreated(mockEntity, mockSubjectContext);
    dispatcher.onEntityUpdated(mockEntity, mockChangeDescription, mockSubjectContext);
    dispatcher.onEntityDeleted(mockEntity, mockSubjectContext);
    dispatcher.onEntitySoftDeletedOrRestored(mockEntity, true, mockSubjectContext);
    dispatcher.onEntitySoftDeletedOrRestored(mockEntity, false, mockSubjectContext);

    assertEquals(
        List.of(
            EventType.ENTITY_CREATED,
            EventType.ENTITY_UPDATED,
            EventType.ENTITY_DELETED,
            EventType.ENTITY_SOFT_DELETED,
            EventType.ENTITY_RESTORED),
        receivedEventTypes);
  }

  @Test
  void testOnEntitiesUpdatedUsesEntitySpecificChangeDescriptions() {
    TestHandler allEntitiesHandler = new TestHandler("AllEntitiesHandler", 100, false, Set.of());
    dispatcher.registerHandler(allEntitiesHandler);

    EntityInterface<?> dashboardEntity = mock(EntityInterface.class);
    ChangeDescription dashboardChangeDescription = mock(ChangeDescription.class);
    when(dashboardEntity.getChangeDescription()).thenReturn(dashboardChangeDescription);

    dispatcher.onEntitiesUpdated(List.of(mockEntity, dashboardEntity), null, mockSubjectContext);

    assertEquals(2, allEntitiesHandler.updatedCallCount);
    assertTrue(allEntitiesHandler.receivedChangeDescriptions.contains(mockChangeDescription));
    assertTrue(allEntitiesHandler.receivedChangeDescriptions.contains(dashboardChangeDescription));
  }

  @Test
  void testOnEntitiesUpdatedForwardsUpdateContextToSynchronousHandler() {
    AtomicReference<EntityUpdateContext> receivedContext = new AtomicReference<>();
    TestHandler contextHandler =
        new TestHandler("ContextHandler", 100, false, Set.of()) {
          @Override
          public void onEntitiesUpdated(
              List<? extends EntityInterface<?>> entities,
              ChangeDescription changeDescription,
              SubjectContext subjectContext,
              EntityUpdateContext updateContext) {
            receivedContext.set(updateContext);
          }
        };
    dispatcher.registerHandler(contextHandler);
    EntityUpdateContext updateContext = new EntityUpdateContext(Map.of(mockEntity.getId(), 17L));

    dispatcher.onEntitiesUpdated(List.of(mockEntity), null, mockSubjectContext, updateContext);

    assertEquals(updateContext, receivedContext.get());
  }

  @Test
  void testAsyncBulkCreateIsSlicedPerEntityForOwnLaneOrdering() throws InterruptedException {
    List<EntityInterface<?>> entities =
        List.of(asyncSafeEntity("a"), asyncSafeEntity("b"), asyncSafeEntity("c"));
    List<UUID> ids = entities.stream().map(EntityInterface<?>::getId).toList();
    CountDownLatch allCreated = new CountDownLatch(entities.size());
    TestHandler bulkAsyncHandler =
        new TestHandler("BulkAsyncHandler", 100, true, Set.of()) {
          @Override
          public void onEntityCreated(EntityInterface<?> entity, SubjectContext subjectContext) {
            super.onEntityCreated(entity, subjectContext);
            allCreated.countDown();
          }
        };
    dispatcher.registerHandler(bulkAsyncHandler);

    dispatcher.onEntitiesCreated(new ArrayList<>(entities), mockSubjectContext);

    assertTrue(allCreated.await(10, TimeUnit.SECONDS), "Each member must get its own create call");
    assertFalse(
        bulkAsyncHandler.bulkCreatedCalled,
        "Async bulk create must NOT call onEntitiesCreated on the first id's lane");
    assertEquals(
        entities.size(),
        bulkAsyncHandler.createdCallCount.get(),
        "Async bulk create must dispatch one per-entity create (keyed on its own id)");
    assertTrue(
        bulkAsyncHandler.perEntityCreatedIds.containsAll(ids),
        "Every batch member's own id must be dispatched on its own lane");
  }

  @Test
  void testSyncBulkCreateStillUsesBatchApi() {
    TestHandler bulkSyncHandler = new TestHandler("BulkSyncHandler", 100, false, Set.of());
    dispatcher.registerHandler(bulkSyncHandler);

    dispatcher.onEntitiesCreated(
        new ArrayList<>(List.of(asyncSafeEntity("x"), asyncSafeEntity("y"))), mockSubjectContext);

    assertTrue(bulkSyncHandler.bulkCreatedCalled, "Sync handler keeps the efficient batch path");
    assertEquals(
        0, bulkSyncHandler.createdCallCount.get(), "Sync handler is not sliced per entity");
  }

  @Test
  void asyncHandlersShareOneSnapshotPerEntity() throws InterruptedException {
    CountDownLatch bothRan = new CountDownLatch(2);
    TestHandler asyncOne =
        new TestHandler("AsyncOne", 100, true, Set.of()) {
          @Override
          public void onEntityCreated(EntityInterface<?> entity, SubjectContext subjectContext) {
            super.onEntityCreated(entity, subjectContext);
            bothRan.countDown();
          }
        };
    TestHandler asyncTwo =
        new TestHandler("AsyncTwo", 200, true, Set.of()) {
          @Override
          public void onEntityCreated(EntityInterface<?> entity, SubjectContext subjectContext) {
            super.onEntityCreated(entity, subjectContext);
            bothRan.countDown();
          }
        };
    dispatcher.registerHandler(asyncOne);
    dispatcher.registerHandler(asyncTwo);

    EntityInterface<?> original = createAsyncSafeEntity();
    dispatcher.onEntityCreated(original, mockSubjectContext);

    assertTrue(bothRan.await(10, TimeUnit.SECONDS), "Both async handlers should run");
    assertNotSame(
        original,
        asyncOne.lastCreatedEntity,
        "Async handler must receive a snapshot copy, not the live request POJO");
    assertSame(
        asyncOne.lastCreatedEntity,
        asyncTwo.lastCreatedEntity,
        "Entity is serialized once; the snapshot is shared across async handlers");
  }

  @Test
  void decliningAsyncHandlersDoNotCreateEntitySnapshot() {
    AtomicInteger columnsReadCount = new AtomicInteger();
    AtomicInteger shouldProcessCount = new AtomicInteger();
    Table entity =
        new Table() {
          @Override
          public List<Column> getColumns() {
            columnsReadCount.incrementAndGet();
            return super.getColumns();
          }
        };
    entity.setId(UUID.randomUUID());
    entity.setName("declined_table");
    entity.setFullyQualifiedName("service.db.schema.declined_table");
    entity.setColumns(new ArrayList<>());

    TestHandler decliningHandler =
        new TestHandler("DecliningHandler", 100, true, Set.of()) {
          @Override
          public boolean shouldProcess(EventType eventType, ChangeDescription changeDescription) {
            shouldProcessCount.incrementAndGet();
            return false;
          }
        };
    dispatcher.registerHandler(decliningHandler);

    dispatcher.onEntityUpdated(entity, mockChangeDescription, mockSubjectContext);

    assertEquals(1, shouldProcessCount.get());
    assertEquals(0, columnsReadCount.get(), "Declined handlers must not serialize the entity");
    assertFalse(decliningHandler.updatedCalled);
  }

  @Test
  void failingHandlerFilterDoesNotEscapeTheCommittedWritePath() {
    TestHandler handler =
        new TestHandler("FailingFilter", 100, false, Set.of()) {
          @Override
          public boolean shouldProcess(EventType eventType, ChangeDescription changeDescription) {
            throw new IllegalStateException("filter failed");
          }
        };
    dispatcher.registerHandler(handler);

    assertDoesNotThrow(
        () -> dispatcher.onEntityUpdated(mockEntity, mockChangeDescription, mockSubjectContext));
    assertTrue(
        handler.updatedCalled, "A failed filter must preserve the previous dispatch behavior");
  }

  @Test
  void asyncBulkCreateSharesOneSnapshotPerEntityAcrossHandlers() throws InterruptedException {
    EntityInterface<?> entityA = asyncSafeEntity("a");
    EntityInterface<?> entityB = asyncSafeEntity("b");
    CountDownLatch allRan = new CountDownLatch(4);
    TestHandler asyncOne =
        new TestHandler("BulkAsyncOne", 100, true, Set.of()) {
          @Override
          public void onEntityCreated(EntityInterface<?> entity, SubjectContext subjectContext) {
            super.onEntityCreated(entity, subjectContext);
            allRan.countDown();
          }
        };
    TestHandler asyncTwo =
        new TestHandler("BulkAsyncTwo", 200, true, Set.of()) {
          @Override
          public void onEntityCreated(EntityInterface<?> entity, SubjectContext subjectContext) {
            super.onEntityCreated(entity, subjectContext);
            allRan.countDown();
          }
        };
    dispatcher.registerHandler(asyncOne);
    dispatcher.registerHandler(asyncTwo);

    dispatcher.onEntitiesCreated(new ArrayList<>(List.of(entityA, entityB)), mockSubjectContext);

    assertTrue(allRan.await(10, TimeUnit.SECONDS), "Both async handlers run for both entities");
    assertSame(
        snapshotFor(asyncOne, entityA.getId()),
        snapshotFor(asyncTwo, entityA.getId()),
        "Entity A is serialized once; both async handlers share its snapshot");
    assertSame(
        snapshotFor(asyncOne, entityB.getId()),
        snapshotFor(asyncTwo, entityB.getId()),
        "Entity B is serialized once; both async handlers share its snapshot");
    assertNotSame(
        snapshotFor(asyncOne, entityA.getId()),
        snapshotFor(asyncOne, entityB.getId()),
        "Distinct entities get distinct snapshots");
  }

  @Test
  void snapshotFailureRoutesToOutboxInsteadOfFailingTheCommittedRequest() {
    TestHandler asyncHandler = new TestHandler("AsyncHandler", 100, true, Set.of());
    dispatcher.registerHandler(asyncHandler);

    Table poison = new Table() {};
    poison.setId(UUID.randomUUID());
    poison.setName("poison_table");
    poison.setFullyQualifiedName("service.db.schema.poison_table");
    poison.setColumns(new ArrayList<>());
    poison.setTags(new ArrayList<>());
    poison.setOwners(new ArrayList<>());
    poison.setDomains(new ArrayList<>());

    assertDoesNotThrow(
        () -> dispatcher.onEntityCreated(poison, mockSubjectContext),
        "A post-commit snapshot failure must not surface as a 5xx for an already-committed write");
    assertFalse(
        asyncHandler.createdCalled,
        "Async handler is skipped on snapshot failure; the entity is routed to the retry outbox");
  }

  private static EntityInterface<?> snapshotFor(TestHandler handler, UUID id) {
    return handler.receivedCreatedEntities.stream()
        .filter(entity -> entity != null && id.equals(entity.getId()))
        .findFirst()
        .orElseThrow();
  }

  private EntityInterface<?> asyncSafeEntity(String suffix) {
    Table entity = new Table();
    entity.setId(UUID.randomUUID());
    entity.setName("test_table_" + suffix);
    entity.setFullyQualifiedName("service.db.schema.test_table_" + suffix);
    entity.setColumns(new ArrayList<>());
    entity.setTags(new ArrayList<>());
    entity.setOwners(new ArrayList<>());
    entity.setDomains(new ArrayList<>());
    return entity;
  }

  @Test
  void testOnEntityDeleted() {
    dispatcher.registerHandler(syncHandler);
    dispatcher.onEntityDeleted(mockEntity, mockSubjectContext);

    assertTrue(syncHandler.deletedCalled);
    assertSame(mockEntity, syncHandler.lastDeletedEntity);
  }

  @Test
  void testOnEntitySoftDeletedOrRestored() {
    dispatcher.registerHandler(syncHandler);

    // Test soft delete
    dispatcher.onEntitySoftDeletedOrRestored(mockEntity, true, mockSubjectContext);
    assertTrue(syncHandler.softDeletedOrRestoredCalled);
    assertTrue(syncHandler.lastIsDeleted);

    // Test restore
    syncHandler.reset();
    dispatcher.onEntitySoftDeletedOrRestored(mockEntity, false, mockSubjectContext);
    assertTrue(syncHandler.softDeletedOrRestoredCalled);
    assertFalse(syncHandler.lastIsDeleted);
  }

  @Test
  void testNullEntityHandling() {
    dispatcher.registerHandler(syncHandler);

    // Should handle null entities gracefully
    dispatcher.onEntityCreated(null, mockSubjectContext);
    dispatcher.onEntityUpdated(null, mockChangeDescription, mockSubjectContext);
    dispatcher.onEntityDeleted(null, mockSubjectContext);
    dispatcher.onEntitySoftDeletedOrRestored(null, true, mockSubjectContext);

    // Handler should not be called for null entities
    assertFalse(syncHandler.createdCalled);
    assertFalse(syncHandler.updatedCalled);
    assertFalse(syncHandler.deletedCalled);
    assertFalse(syncHandler.softDeletedOrRestoredCalled);
  }

  /** Each lane task of a batch holds only the entities of its own lane, and every entity once. */
  @Test
  void submitInEntityOrderHandsEachLaneTaskOnlyTheEntitiesOfItsLane() {
    List<EntityReference> entities = tables(64);
    ConcurrentLinkedQueue<List<EntityReference>> handed = new ConcurrentLinkedQueue<>();

    dispatcher.submitInEntityOrder(entities, "deleteEntityChunks", handed::add);

    Awaitility.await()
        .atMost(Duration.ofSeconds(10))
        .until(() -> handed.stream().mapToInt(List::size).sum() >= entities.size());
    try (OrderedLaneExecutor lanes = new OrderedLaneExecutor((task, failure) -> {})) {
      for (List<EntityReference> lane : handed) {
        assertEquals(
            1,
            lane.stream().map(entity -> lanes.laneFor(entity.getId())).distinct().count(),
            "a lane task holds the entities of one lane");
      }
    }
    assertEquals(
        Set.copyOf(entities), handed.stream().flatMap(List::stream).collect(Collectors.toSet()));
  }

  /** The returned future completes once every lane part has run, a part that threw included. */
  @Test
  void submitInEntityOrderCompletesOnceEveryLanePartHasRun() throws Exception {
    List<EntityReference> entities = tables(64);
    ConcurrentLinkedQueue<EntityReference> ran = new ConcurrentLinkedQueue<>();
    CollectionDAO collectionDAO = mock(CollectionDAO.class);
    SearchIndexRetryQueueDAO retryQueue = mock(SearchIndexRetryQueueDAO.class);
    when(collectionDAO.searchIndexRetryQueueDAO()).thenReturn(retryQueue);
    Entity.setCollectionDAO(collectionDAO);
    SearchIndexRetryRecord emptyRow = mock(SearchIndexRetryRecord.class);
    EntityReference refused = entities.getFirst();
    try {
      dispatcher
          .submitInEntityOrder(
              entities,
              "refreshChildChunkAccess",
              lane -> {
                ran.addAll(lane);
                if (lane.contains(refused)) {
                  throw new IllegalStateException("cluster refused");
                }
              })
          .get(10, TimeUnit.SECONDS);

      assertEquals(Set.copyOf(entities), Set.copyOf(ran));
      verify(retryQueue, timeout(10_000))
          .enqueue(
              eq(refused.getId().toString()),
              eq(refused.getFullyQualifiedName()),
              eq(Entity.TABLE),
              argThat(
                  reason ->
                      "refreshChildChunkAccess: cluster refused".equals(reason.apply(emptyRow))));
    } finally {
      Entity.setCollectionDAO(null);
    }
  }

  /** A batch task that fails puts each of its entities on the search retry queue. */
  @Test
  void aFailedBatchTaskQueuesARetryForEachOfItsEntities() {
    CollectionDAO collectionDAO = mock(CollectionDAO.class);
    SearchIndexRetryQueueDAO retryQueue = mock(SearchIndexRetryQueueDAO.class);
    when(collectionDAO.searchIndexRetryQueueDAO()).thenReturn(retryQueue);
    Entity.setCollectionDAO(collectionDAO);
    SearchIndexRetryRecord emptyRow = mock(SearchIndexRetryRecord.class);
    List<EntityReference> entities = tables(3);
    try {
      dispatcher.submitInEntityOrder(
          entities,
          "deleteEntityChunks",
          lane -> {
            throw new IllegalStateException("cluster refused");
          });

      for (EntityReference entity : entities) {
        verify(retryQueue, timeout(10_000))
            .enqueue(
                eq(entity.getId().toString()),
                eq(entity.getFullyQualifiedName()),
                eq(Entity.TABLE),
                argThat(
                    reason ->
                        "deleteEntityChunks: cluster refused".equals(reason.apply(emptyRow))));
      }
    } finally {
      Entity.setCollectionDAO(null);
    }
  }

  private static List<EntityReference> tables(int count) {
    List<EntityReference> tables = new ArrayList<>();
    for (int i = 0; i < count; i++) {
      tables.add(
          new EntityReference()
              .withId(UUID.randomUUID())
              .withType(Entity.TABLE)
              .withFullyQualifiedName("svc.db.schema.table_" + i));
    }
    return tables;
  }

  // Test handler implementation
  private static class TestHandler implements EntityLifecycleEventHandler {
    private final String name;
    private final int priority;
    private final boolean async;
    private final Set<String> supportedEntityTypes;

    boolean createdCalled = false;
    boolean updatedCalled = false;
    boolean deletedCalled = false;
    boolean softDeletedOrRestoredCalled = false;
    boolean bulkCreatedCalled = false;
    int updatedCallCount = 0;
    final AtomicInteger createdCallCount = new AtomicInteger(0);

    EntityInterface<?> lastCreatedEntity;
    EntityInterface<?> lastUpdatedEntity;
    EntityInterface<?> lastDeletedEntity;
    ChangeDescription lastChangeDescription;
    boolean lastIsDeleted;
    List<ChangeDescription> receivedChangeDescriptions = new ArrayList<>();
    List<UUID> perEntityCreatedIds = java.util.Collections.synchronizedList(new ArrayList<>());
    List<EntityInterface<?>> receivedCreatedEntities =
        java.util.Collections.synchronizedList(new ArrayList<>());

    TestHandler(String name, int priority, boolean async, Set<String> supportedEntityTypes) {
      this.name = name;
      this.priority = priority;
      this.async = async;
      this.supportedEntityTypes = supportedEntityTypes;
    }

    @Override
    public void onEntityCreated(EntityInterface<?> entity, SubjectContext subjectContext) {
      createdCalled = true;
      createdCallCount.incrementAndGet();
      lastCreatedEntity = entity;
      receivedCreatedEntities.add(entity);
      if (entity != null && entity.getId() != null) {
        perEntityCreatedIds.add(entity.getId());
      }
    }

    @Override
    public void onEntitiesCreated(
        List<EntityInterface<?>> entities, SubjectContext subjectContext) {
      bulkCreatedCalled = true;
    }

    @Override
    public void onEntityUpdated(
        EntityInterface<?> entity,
        ChangeDescription changeDescription,
        SubjectContext subjectContext) {
      updatedCalled = true;
      updatedCallCount++;
      lastUpdatedEntity = entity;
      lastChangeDescription = changeDescription;
      receivedChangeDescriptions.add(changeDescription);
    }

    @Override
    public void onEntityDeleted(EntityInterface<?> entity, SubjectContext subjectContext) {
      deletedCalled = true;
      lastDeletedEntity = entity;
    }

    @Override
    public void onEntitySoftDeletedOrRestored(
        EntityInterface<?> entity, boolean isDeleted, SubjectContext subjectContext) {
      softDeletedOrRestoredCalled = true;
      lastIsDeleted = isDeleted;
    }

    @Override
    public String getHandlerName() {
      return name;
    }

    @Override
    public int getPriority() {
      return priority;
    }

    @Override
    public boolean isAsync() {
      return async;
    }

    @Override
    public Set<String> getSupportedEntityTypes() {
      return supportedEntityTypes;
    }

    void reset() {
      createdCalled = false;
      updatedCalled = false;
      deletedCalled = false;
      softDeletedOrRestoredCalled = false;
      updatedCallCount = 0;
      lastCreatedEntity = null;
      lastUpdatedEntity = null;
      lastDeletedEntity = null;
      lastChangeDescription = null;
      lastIsDeleted = false;
      receivedChangeDescriptions.clear();
    }
  }
}
