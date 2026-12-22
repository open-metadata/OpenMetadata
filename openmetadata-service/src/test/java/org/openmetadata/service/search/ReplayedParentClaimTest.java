package org.openmetadata.service.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.service.configuration.elasticsearch.ElasticSearchConfiguration;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.type.Include;
import org.openmetadata.search.IndexMapping;
import org.openmetadata.search.IndexMappingLoader;
import org.openmetadata.service.Entity;
import org.openmetadata.service.events.lifecycle.EntityLifecycleEventDispatcher;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.EntityDAO;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.SearchReindexDAOs.SearchIndexRetryQueueDAO;
import org.openmetadata.service.jdbi3.SearchReindexDAOs.SearchIndexRetryQueueDAO.SearchIndexRetryRecord;
import org.openmetadata.service.jobs.JobDAO;
import org.openmetadata.service.search.vector.ChildChunkAccessRefresh;
import org.openmetadata.service.search.vector.InlineChildChunkAccessRefresh;

class ReplayedParentClaimTest {
  private static final IndexMapping TABLE_MAPPING =
      IndexMapping.builder()
          .indexName("table_search_index")
          .alias("table")
          .childAliases(List.of(Entity.TABLE_COLUMN))
          .indexMappingFile("/elasticsearch/%s/table_index_mapping.json")
          .build();

  private static final IndexMapping DATABASE_SERVICE_MAPPING =
      IndexMapping.builder()
          .indexName("database_service_search_index")
          .alias("databaseService")
          .childAliases(List.of(Entity.DATABASE))
          .indexMappingFile("/elasticsearch/%s/database_service_index_mapping.json")
          .build();

  private static final IndexMapping DATABASE_MAPPING =
      IndexMapping.builder()
          .indexName("database_search_index")
          .alias("database")
          .childAliases(List.of())
          .indexMappingFile("/elasticsearch/%s/database_index_mapping.json")
          .build();

  private static final String CLUSTER = "cluster";
  private static final List<String> MOCK_ENTITY_TYPES =
      List.of(Entity.TABLE, Entity.GLOSSARY_TERM, Entity.DATABASE_SERVICE, Entity.DATABASE);

  private SearchClient searchClient;
  private SearchIndexFactory searchIndexFactory;

  @BeforeEach
  void setUp() throws Exception {
    searchClient = mock(SearchClient.class);
    when(searchClient.isClientAvailable()).thenReturn(true);
    when(searchClient.searchEngine()).thenReturn(mock(SearchEngine.class));
    searchIndexFactory = mock(SearchIndexFactory.class);
    final SearchRepository repository =
        newRepository(
            Map.of(
                Entity.TABLE,
                TABLE_MAPPING,
                Entity.DATABASE_SERVICE,
                DATABASE_SERVICE_MAPPING,
                Entity.GLOSSARY_TERM,
                TABLE_MAPPING),
            CLUSTER);
    Entity.setSearchRepository(repository);
    Entity.setJobDAO(mock(JobDAO.class));
    registerMockEntityRepositories();
  }

  @AfterEach
  void tearDown() throws Exception {
    Entity.setSearchRepository(null);
    Entity.setJobDAO(null);
    final Field repoMapField = Entity.class.getDeclaredField("ENTITY_REPOSITORY_MAP");
    repoMapField.setAccessible(true);
    @SuppressWarnings("unchecked")
    final Map<String, Object> repoMap = (Map<String, Object>) repoMapField.get(null);
    MOCK_ENTITY_TYPES.forEach(repoMap::remove);
    org.openmetadata.service.search.capability.EntityIndexCapabilityRegistry.clear();
  }

  @SuppressWarnings("unchecked")
  private void registerMockEntityRepositories() throws Exception {
    final Field repoMapField = Entity.class.getDeclaredField("ENTITY_REPOSITORY_MAP");
    repoMapField.setAccessible(true);
    final Map<String, Object> repoMap = (Map<String, Object>) repoMapField.get(null);
    for (final String entityType : MOCK_ENTITY_TYPES) {
      final EntityRepository<?> mockRepo = mock(EntityRepository.class);
      doReturn(
              List.of(
                  new PropagationDescriptor(
                      "owners", PropagationDescriptor.PropagationType.ENTITY_REFERENCE_LIST, null)))
          .when(mockRepo)
          .getSearchPropagationDescriptors();
      doReturn(mock(EntityDAO.class)).when(mockRepo).getDao();
      doReturn(true).when(mockRepo).isSearchIndexable(any());
      repoMap.put(entityType, mockRepo);
      org.openmetadata.service.search.capability.EntityIndexCapabilityRegistry.register(
          org.openmetadata.service.search.capability.EntityIndexCapability.forEntity(entityType));
    }
  }

  private SearchRepository newRepository(
      final Map<String, IndexMapping> entityIndexMap, final String clusterAlias) {
    final ElasticSearchConfiguration config = new ElasticSearchConfiguration();
    config.setClusterAlias(clusterAlias);
    config.setSearchType(ElasticSearchConfiguration.SearchType.ELASTICSEARCH);
    final IndexMappingLoader mappingLoader = mock(IndexMappingLoader.class);
    when(mappingLoader.getIndexMapping()).thenReturn(entityIndexMap);
    final EntityLifecycleEventDispatcher dispatcher = mock(EntityLifecycleEventDispatcher.class);
    SearchRepositoryBehaviorTest.TestSearchRepository.overrideSearchClient(searchClient);
    SearchRepositoryBehaviorTest.TestSearchRepository.overrideSearchIndexFactory(
        searchIndexFactory);
    try (var loaderMock = mockStatic(IndexMappingLoader.class);
        var dispatcherMock = mockStatic(EntityLifecycleEventDispatcher.class)) {
      loaderMock.when(IndexMappingLoader::getInstance).thenReturn(mappingLoader);
      dispatcherMock.when(EntityLifecycleEventDispatcher::getInstance).thenReturn(dispatcher);
      return new SearchRepositoryBehaviorTest.TestSearchRepository(
          config, 4, SearchRepositoryBehaviorTest.TestSearchRepository.repositories());
    } finally {
      SearchRepositoryBehaviorTest.TestSearchRepository.clearOverrides();
    }
  }

  private EntityInterface<?> mockEntity(String entityType, UUID id, String name) {
    EntityInterface<?> entity = mock(EntityInterface.class);
    EntityReference entityReference =
        new EntityReference().withId(id).withType(entityType).withName(name);
    when(entity.getEntityReference()).thenReturn(entityReference);
    when(entity.getId()).thenReturn(id);
    when(entity.getName()).thenReturn(name);
    when(entity.getFullyQualifiedName()).thenReturn("svc.db.schema." + name);
    when(entity.getVersion()).thenReturn(1.0);
    return entity;
  }

  private ChangeDescription ownersAdded() {
    EntityReference owner = new EntityReference().withId(UUID.randomUUID()).withType(Entity.USER);
    return new ChangeDescription()
        .withFieldsAdded(
            List.of(new FieldChange().withName(Entity.FIELD_OWNERS).withNewValue(List.of(owner))))
        .withFieldsUpdated(List.of())
        .withFieldsDeleted(List.of());
  }

  private Object invokePrivateMethod(
      Object target, String methodName, Class<?>[] parameterTypes, Object... args)
      throws Exception {
    Method method = SearchRepository.class.getDeclaredMethod(methodName, parameterTypes);
    method.setAccessible(true);
    return method.invoke(target, args);
  }

  private void setPrivateField(Object target, String fieldName, Object value) throws Exception {
    Field field = SearchRepository.class.getDeclaredField(fieldName);
    field.setAccessible(true);
    field.set(target, value);
  }

  /** A replay's chunk refresh that fails, at once or later, counts one attempt on the held row. */
  @ParameterizedTest
  @CsvSource({"true,true", "true,false", "false,true", "false,false"})
  void aReplayChunkFailureRetainsItsAttemptBudget(
      final boolean reconciled, final boolean inlineRefresh) throws Exception {
    try (ReplayedRow row =
        new ReplayedRow(reconciled, InlineChildChunkAccessRefresh::failingListing, inlineRefresh)) {
      row.replay();
      row.runRefreshes();

      verify(row.queue)
          .updateFailureAndRetryCount(
              eq(row.record.getEntityId()),
              eq(row.record.getEntityFqn()),
              anyString(),
              eq(SearchIndexRetryQueue.STATUS_FAILED),
              eq(row.record.getClaimToken()));
      verify(row.queue, never()).deleteClaimed(any(), any(), any());
      verify(row.queue, never()).enqueueRetry(any(), any(), any());
      verify(row.queue, never()).enqueue(any(), any(), any(), any());
      // The own document of the database is written by one run, its descendants by another.
      assertEquals(reconciled ? 2 : 0, row.reconciles.get());
    }
  }

  /** A replay's row is completed only once its chunk refresh has carried every child. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aReplaysRowIsCompletedOnlyOnceItsChunkRefreshEnds(final boolean reconciled)
      throws Exception {
    try (ReplayedRow row =
        new ReplayedRow(reconciled, InlineChildChunkAccessRefresh::listingNothing, false)) {
      row.replay();
      verify(row.queue, never()).deleteClaimed(any(), any(), any());

      row.runRefreshes();
      verify(row.queue)
          .deleteClaimed(
              row.record.getEntityId(), row.record.getEntityFqn(), row.record.getClaimToken());
      verify(row.queue, never()).updateFailureAndRetryCount(any(), any(), any(), any(), any());
    }
  }

  /**
   * A chunk refresh that the replay's reconcile schedules for nested glossary terms keeps the row
   * claimed after the reconcile reported, until every refresh of the replay, that one included, ran.
   */
  @Test
  void aReplaysRowWaitsForTheNestedGlossaryRefreshItsReconcileScheduled() throws Exception {
    try (ReplayedRow row =
        new ReplayedRow(true, InlineChildChunkAccessRefresh::listingNothing, false)) {
      row.schedulesNestedGlossaryRefresh = true;
      row.replay();
      final List<Runnable> queued = row.queuedRefreshes();
      assertTrue(queued.size() >= 2, "the replay's refresh and the nested refresh are both queued");
      verify(row.queue, never()).deleteClaimed(any(), any(), any());

      queued.subList(0, queued.size() - 1).forEach(Runnable::run);
      verify(row.queue, never()).deleteClaimed(any(), any(), any());
      queued.getLast().run();
      verify(row.queue)
          .deleteClaimed(
              row.record.getEntityId(), row.record.getEntityFqn(), row.record.getClaimToken());
    }
  }

  /** A stop that cuts short a replay's queued chunk refresh gives its row back without an attempt. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aStopThatCutsAReplaysChunkRefreshGivesItsRowBackWithoutAnAttempt(final boolean reconciled)
      throws Exception {
    try (ReplayedRow row =
        new ReplayedRow(reconciled, InlineChildChunkAccessRefresh::listingNothing, false)) {
      row.replay();
      row.stopRefreshes();

      verify(row.queue)
          .releaseClaim(
              row.record.getEntityId(),
              row.record.getEntityFqn(),
              SearchIndexRetryQueue.STATUS_PENDING_RETRY_2,
              row.record.getClaimToken());
      verify(row.queue, never()).deleteClaimed(any(), any(), any());
      verify(row.queue, never()).updateFailureAndRetryCount(any(), any(), any(), any(), any());
    }
  }

  /** A replay's claim is renewed while its chunk refresh waits, and no longer once it ended. */
  @Test
  void aReplaysClaimIsRenewedWhileItsChunkRefreshWaits() throws Exception {
    try (ReplayedRow row =
        new ReplayedRow(false, InlineChildChunkAccessRefresh::listingNothing, false)) {
      row.replay();
      row.worker.renewHeldClaims();
      row.runRefreshes();
      row.worker.renewHeldClaims();

      verify(row.queue, times(1))
          .renewClaim(
              row.record.getEntityId(), row.record.getEntityFqn(), row.record.getClaimToken());
    }
  }

  /**
   * The retry row of a database, which its service's level reconciles, so its replay queues a
   * reconcile (run at once), or of a database service, a root whose replay queues none. A real
   * worker replays it; its chunk refreshes run at once, or wait until the test runs or stops them.
   */
  private final class ReplayedRow implements AutoCloseable {
    // A pool whose thread factory makes no thread queues every change and runs none.
    private final ThreadPoolExecutor waiting =
        new ThreadPoolExecutor(
            1, 1, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(10), noThread -> null);
    private final SearchIndexRetryQueueDAO queue = mock(SearchIndexRetryQueueDAO.class);
    private final AtomicInteger reconciles = new AtomicInteger();
    private final SearchRepository repo;
    private boolean schedulesNestedGlossaryRefresh;
    private final ChildChunkAccessRefresh chunkAccess;
    private final EntityInterface<?> parent;
    private final SearchIndexRetryRecord record;
    private final SearchIndexRetryWorker worker;
    private final MockedStatic<Entity> entities;

    ReplayedRow(
        final boolean reconciled,
        final Function<Executor, ChildChunkAccessRefresh> refresh,
        final boolean inlineRefresh)
        throws Exception {
      final String parentType = reconciled ? Entity.DATABASE : Entity.DATABASE_SERVICE;
      final IndexMapping databaseMapping =
          IndexMapping.builder()
              .indexName(DATABASE_MAPPING.getIndexName())
              .alias(Entity.DATABASE)
              .childAliases(List.of(Entity.TABLE))
              .indexMappingFile("/elasticsearch/%s/database_index_mapping.json")
              .build();
      repo =
          newRepository(
              Map.of(
                  Entity.DATABASE_SERVICE,
                  DATABASE_SERVICE_MAPPING,
                  Entity.DATABASE,
                  databaseMapping,
                  Entity.TABLE,
                  TABLE_MAPPING),
              CLUSTER);
      setPrivateField(
          repo,
          "inheritedReferences",
          new InheritedReferenceReconciler(
              reconcile -> {
                reconciles.incrementAndGet();
                if (schedulesNestedGlossaryRefresh) {
                  scheduleNestedGlossaryRefresh(reconcile);
                }
              },
              Runnable::run,
              Duration.ZERO));
      chunkAccess = refresh.apply(inlineRefresh ? Runnable::run : waiting);
      setPrivateField(repo, "childChunkAccess", chunkAccess);
      final UUID parentId = UUID.randomUUID();
      parent = mockEntity(parentType, parentId, "db");
      if (reconciled) {
        when(Entity.getEntityRepository(Entity.TABLE)
                .getDao()
                .listDescendantsAfter(anyString(), nullable(String.class), anyInt(), eq(true)))
            .thenReturn(List.of(new EntityDAO.EntityIdFqnPair(UUID.randomUUID(), "db.s.t", "h.t")));
      }
      record =
          new SearchIndexRetryRecord(
              parentId.toString(),
              parent.getFullyQualifiedName(),
              SearchIndexRetryQueue.withPropagationContext("initial failure", ownersAdded()),
              SearchIndexRetryQueue.STATUS_IN_PROGRESS,
              parentType,
              2,
              null,
              "replay-claim");
      final CollectionDAO collectionDAO = mock(CollectionDAO.class);
      when(collectionDAO.searchIndexRetryQueueDAO()).thenReturn(queue);
      when(queue.updateFailureAndRetryCount(
              anyString(), anyString(), anyString(), anyString(), anyString()))
          .thenReturn(1);
      when(queue.deleteClaimed(anyString(), anyString(), anyString())).thenReturn(1);
      when(queue.releaseClaim(anyString(), anyString(), anyString(), anyString())).thenReturn(1);
      when(queue.renewClaim(anyString(), anyString(), anyString())).thenReturn(1);
      worker = new SearchIndexRetryWorker(collectionDAO, repo);
      entities = mockStatic(Entity.class, Mockito.CALLS_REAL_METHODS);
      entities.when(Entity::getCollectionDAO).thenReturn(collectionDAO);
      entities
          .when(
              () ->
                  Entity.getEntity(
                      eq(parentType), eq(parentId), anyString(), eq(Include.ALL), eq(false)))
          .thenReturn(parent);
    }

    void replay() throws IOException {
      if (!worker.propagateAfterRetry(parent, record)) {
        worker.completeClaim(record);
      }
    }

    /** The chunk refresh the replay's reconcile schedules for the glossary terms it wrote. */
    @SuppressWarnings("unchecked")
    private void scheduleNestedGlossaryRefresh(
        final InheritedReferenceReconciler.Reconcile reconcile) {
      try {
        final Consumer<List<EntityReference>> nested =
            (Consumer<List<EntityReference>>)
                invokePrivateMethod(
                    repo,
                    "nestedChunkRefresh",
                    new Class<?>[] {InheritedReferenceReconciler.Reconcile.class},
                    new InheritedReferenceReconciler.Reconcile(
                        Entity.GLOSSARY_TERM,
                        reconcile.parents(),
                        reconcile.fields(),
                        reconcile.skipped()));
        nested.accept(
            List.of(
                new EntityReference().withId(UUID.randomUUID()).withType(Entity.GLOSSARY_TERM)));
      } catch (Exception e) {
        throw new IllegalStateException(e);
      }
    }

    List<Runnable> queuedRefreshes() {
      final List<Runnable> queued = new ArrayList<>();
      waiting.getQueue().drainTo(queued);
      return queued;
    }

    void runRefreshes() {
      final List<Runnable> queued = new ArrayList<>();
      waiting.getQueue().drainTo(queued);
      queued.forEach(Runnable::run);
    }

    void stopRefreshes() {
      chunkAccess.close();
    }

    @Override
    public void close() {
      entities.close();
      waiting.shutdownNow();
    }
  }
}
