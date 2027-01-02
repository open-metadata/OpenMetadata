package org.openmetadata.service.search.vector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;
import org.mockito.stubbing.Answer;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.data.StoredProcedure;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.service.Entity;
import org.openmetadata.service.search.vector.ChildChunkAccessRefresh.Children;
import org.openmetadata.service.search.vector.ChildChunkAccessRefresh.Refresh;
import org.openmetadata.service.search.vector.VectorIndexService.ChunkAccessRefresh;

class ChildChunkAccessRefreshTest {
  private static final Children SCHEMA_CHILDREN =
      new Children(
          List.of("table_search_index"), List.of(Entity.TABLE), "databaseSchema.id", "schema-1");
  private static final Children DATABASE_CHILDREN =
      new Children(List.of("table_search_index"), List.of(Entity.TABLE), "database.id", "db-1");
  private static final Executor INLINE = Runnable::run;

  /** The vector service a refresh writes to: records what it is handed. */
  private final List<List<String>> refreshed = new ArrayList<>();

  private final VectorIndexService vectorService = recordingVectorService();
  private final AtomicInteger requeued = new AtomicInteger();
  private final AtomicInteger completed = new AtomicInteger();
  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();

  @BeforeEach
  void countDrops() {
    Metrics.addRegistry(meters);
  }

  @AfterEach
  void stopCountingDrops() {
    Metrics.removeRegistry(meters);
  }

  @ParameterizedTest(name = "a parent change of {0} reaches the children's chunks")
  @ValueSource(strings = {Entity.FIELD_OWNERS, Entity.FIELD_DOMAINS, Entity.FIELD_TAGS})
  void aChangeOfAnInheritedAccessFieldReachesTheChunks(String field) {
    assertTrue(ChildChunkAccessRefresh.changesChunkAccess(added(field)));
    assertTrue(ChildChunkAccessRefresh.changesChunkAccess(updated(field)));
    assertTrue(ChildChunkAccessRefresh.changesChunkAccess(deleted(field)));
  }

  @ParameterizedTest(name = "a parent change of {0} leaves the children's chunks")
  @ValueSource(strings = {Entity.FIELD_DESCRIPTION, Entity.FIELD_DISPLAY_NAME, "disabled"})
  void aChangeOfAnotherFieldLeavesTheChunks(String field) {
    assertFalse(ChildChunkAccessRefresh.changesChunkAccess(updated(field)));
    assertFalse(ChildChunkAccessRefresh.changesChunkAccess(null));
    assertFalse(ChildChunkAccessRefresh.changesChunkAccess(new ChangeDescription()));
  }

  @ParameterizedTest(name = "a table change of {0} reaches the chunks of the column's test cases")
  @ValueSource(strings = {"columns.id.tags", "columns.\"order.id\".tags", "columns.a.b.tags"})
  void aColumnTagChangeIsAChangeOfTheColumnsTestCases(String field) {
    assertTrue(ChildChunkAccessRefresh.changesColumnTags(added(field)));
    assertTrue(ChildChunkAccessRefresh.changesColumnTags(updated(field)));
    assertTrue(ChildChunkAccessRefresh.changesColumnTags(deleted(field)));
    assertFalse(ChildChunkAccessRefresh.changesChunkAccess(updated(field)));
  }

  @ParameterizedTest(name = "a table change of {0} leaves the test cases' chunks")
  @ValueSource(strings = {"columns.id.description", Entity.FIELD_TAGS, "tags.columns"})
  void otherTableChangesAreNotColumnTagChanges(String field) {
    assertFalse(ChildChunkAccessRefresh.changesColumnTags(updated(field)));
    assertFalse(ChildChunkAccessRefresh.changesColumnTags(null));
  }

  /**
   * A column whose type changes is recorded as deleted and added again under {@code columns}, or
   * under {@code columns.<parent>} when it is nested, and a dropped column as deleted; neither has a
   * {@code .tags} entry, yet the tags its test cases inherit change.
   */
  @ParameterizedTest(name = "an added or deleted {0} is a change of the columns' tags")
  @ValueSource(strings = {"columns", "columns.address", "columns.\"order.id\""})
  void aReplacedOrDroppedColumnIsAChangeOfTheColumnsTags(String field) {
    assertTrue(ChildChunkAccessRefresh.changesColumnTags(added(field)));
    assertTrue(ChildChunkAccessRefresh.changesColumnTags(deleted(field)));
    assertFalse(ChildChunkAccessRefresh.changesColumnTags(updated(field)));
  }

  @Test
  void aReviewerChangeIsTheOnlyChangeOfASuitesReviewers() {
    assertTrue(ChildChunkAccessRefresh.changesReviewers(added(Entity.FIELD_REVIEWERS)));
    assertTrue(ChildChunkAccessRefresh.changesReviewers(deleted(Entity.FIELD_REVIEWERS)));
    assertFalse(ChildChunkAccessRefresh.changesReviewers(updated(Entity.FIELD_OWNERS)));
    assertFalse(ChildChunkAccessRefresh.changesReviewers(null));
  }

  /**
   * A domain's sub-domains at every level are listed a page at a time, and the children of each
   * listed sub-domain right after its page: nothing but the current page is held.
   */
  @Test
  void aListingRefreshesEachPageAndThenTheChildrenBelowEachOfItsEntities() {
    Table sub = table();
    Table subSub = table();
    Table product = table();
    Map<UUID, EntityInterface<?>> database = byId(sub, subSub, product);
    List<String> listed = new ArrayList<>();
    ChildChunkAccessRefresh children =
        refresh(
            (parent, size, page) -> {
              listed.add(parent.parentId());
              page.accept(
                  parent.parentId().equals(sub.getId().toString()) ? refs(product) : List.of());
            },
            (type, ids) -> ids.stream().map(database::get).toList(),
            INLINE);
    ChildChunkAccessRefresh.Listing subDomains =
        new ChildChunkAccessRefresh.Listing(
            "the sub-domains of top",
            (size, page) -> {
              page.accept(refs(sub));
              page.accept(refs(subSub));
            },
            entity -> List.of(childrenNamed(entity.getId())));

    children.schedule(Refresh.ofListed(List.of(), List.of(subDomains), requeued::incrementAndGet));

    assertEquals(List.of(sub.getId().toString(), subSub.getId().toString()), listed);
    assertEquals(
        List.of(
            List.of(sub.getId().toString()),
            List.of(product.getId().toString()),
            List.of(subSub.getId().toString())),
        refreshed);
    assertEquals(0, requeued.get());
  }

  /** Ids are read a page after the last id of the page before, until a short or empty page. */
  @Test
  void aListingOfIdsReadsEachPageAfterTheLastIdOfThePageBefore() {
    List<String> ids =
        List.of(
            "00000000-0000-0000-0000-000000000001",
            "00000000-0000-0000-0000-000000000002",
            "00000000-0000-0000-0000-000000000003");
    List<String> askedAfter = new ArrayList<>();
    ChildChunkAccessRefresh.Listing listing =
        ChildChunkAccessRefresh.Listing.ofIds(
            "the test cases of a suite",
            Entity.TEST_CASE,
            (afterId, limit) -> {
              askedAfter.add(afterId);
              return ids.stream().filter(id -> id.compareTo(afterId) > 0).limit(limit).toList();
            },
            entity -> List.of());
    List<List<String>> pages = new ArrayList<>();

    listing
        .pages()
        .forEachPage(
            2,
            page -> {
              assertTrue(page.stream().allMatch(ref -> Entity.TEST_CASE.equals(ref.getType())));
              pages.add(page.stream().map(ref -> ref.getId().toString()).toList());
            });

    assertEquals(List.of(ids.subList(0, 2), ids.subList(2, 3)), pages);
    assertEquals(List.of("", ids.get(1)), askedAfter, "a short page is the last one");
  }

  @Test
  void aListingThatFailsBelowAnEntityGoesToTheRetryQueue() {
    Table sub = table();
    ChildChunkAccessRefresh children =
        refresh(
            (parent, size, page) -> {
              throw new IllegalStateException("the engine is unavailable");
            },
            (type, ids) -> List.of(),
            INLINE);

    children.schedule(
        Refresh.ofListed(
            List.of(),
            List.of(
                new ChildChunkAccessRefresh.Listing(
                    "the sub-domains of top",
                    (size, page) -> page.accept(refs(sub)),
                    entity -> List.of(childrenNamed(entity.getId())))),
            requeued::incrementAndGet));

    assertEquals(1, requeued.get(), "the change goes to the durable retry queue");
    assertEquals(1, missed("listing_failed"));
  }

  /**
   * After a rename only the chunks still hold the old name: the entities they belong to are listed
   * from the chunk index and refreshed from the database, which holds the new name.
   */
  @Test
  void theEntitiesWhoseChunksHoldARenamedNameAreRefreshed() {
    Table tagged = table();
    Map<UUID, EntityInterface<?>> database = byId(tagged);
    List<ChildChunkAccessRefresh.HeldName> asked = new ArrayList<>();
    ChildChunkAccessRefresh children =
        refresh(
            new ChildChunkAccessRefresh.ChildPages() {
              @Override
              public void forEachPage(
                  Children parent, int size, Consumer<List<EntityReference>> page) {
                throw new AssertionError("a rename lists no children");
              }

              @Override
              public void forEachHolderPage(
                  ChildChunkAccessRefresh.HeldName heldName,
                  int size,
                  Consumer<List<EntityReference>> page) {
                asked.add(heldName);
                page.accept(refs(tagged));
              }
            },
            (type, ids) -> ids.stream().map(database::get).toList(),
            INLINE);
    ChildChunkAccessRefresh.HeldName renamed =
        new ChildChunkAccessRefresh.HeldName(List.of("tags.tagFQN", "policyTags"), "Cls.old");

    children.schedule(Refresh.ofHeldNames(List.of(renamed), requeued::incrementAndGet));

    assertEquals(List.of(renamed), asked);
    assertEquals(List.of(List.of(tagged.getId().toString())), refreshed);
    assertEquals(0, requeued.get());
  }

  @Test
  void aRenameWhoseHoldersCannotBeListedGoesToTheRetryQueue() {
    ChildChunkAccessRefresh children =
        refresh(
            (parent, size, page) -> {
              throw new AssertionError("a rename lists no children");
            },
            (type, ids) -> List.of(),
            INLINE);

    children.schedule(
        Refresh.ofHeldNames(
            List.of(
                new ChildChunkAccessRefresh.HeldName(
                    List.of("domains.fullyQualifiedName"), "Sales")),
            requeued::incrementAndGet));

    assertEquals(1, requeued.get(), "the change goes to the durable retry queue");
    assertEquals(1, missed("listing_failed"));
  }

  private static Refresh childrenOnly(List<Children> children, Runnable requeue) {
    return new Refresh(List.of(), children, requeue);
  }

  private static Children childrenNamed(UUID parentId) {
    return new Children(
        List.of("domain_search_index"), List.of(Entity.TABLE), "parent.id", parentId.toString());
  }

  @Test
  void eachPageOfChildrenIsReadAgainAndItsChunksRewrittenByType() {
    Table orders = table();
    Table ledger = table();
    StoredProcedure refresh = procedure();
    Map<UUID, EntityInterface<?>> database = byId(orders, ledger, refresh);
    List<String> loads = new ArrayList<>();
    ChildChunkAccessRefresh children =
        refresh(
            pages(List.of(refs(orders, refresh), refs(ledger))),
            (type, ids) -> {
              loads.add(type + ids);
              return ids.stream().map(database::get).toList();
            },
            INLINE);

    children.schedule(ofSchemaChildren());

    assertEquals(
        List.of(
            Entity.TABLE + List.of(orders.getId()),
            Entity.STORED_PROCEDURE + List.of(refresh.getId()),
            Entity.TABLE + List.of(ledger.getId())),
        loads);
    assertEquals(
        List.of(
            List.of(orders.getId().toString()),
            List.of(refresh.getId().toString()),
            List.of(ledger.getId().toString())),
        refreshed);
  }

  @Test
  void childrenOfATypeThatHasNoChunksAreNotRead() {
    List<String> loads = new ArrayList<>();
    EntityReference column =
        new EntityReference().withId(UUID.randomUUID()).withType(Entity.TABLE_COLUMN);
    ChildChunkAccessRefresh children =
        refresh(
            pages(List.of(List.of(column))),
            (type, ids) -> {
              loads.add(type);
              return List.of();
            },
            INLINE);

    children.schedule(ofSchemaChildren());

    assertEquals(List.of(), loads);
    assertEquals(List.of(), refreshed);
  }

  @Test
  void nothingIsListedWhileVectorSearchIsOff() {
    List<Children> listed = new ArrayList<>();
    ChildChunkAccessRefresh children =
        new ChildChunkAccessRefresh(
            () -> null,
            (parent, size, page) -> listed.add(parent),
            inlineLanes(),
            (type, ids) -> List.of(),
            INLINE);

    children.schedule(ofSchemaChildren());

    assertEquals(List.of(), listed);
  }

  @Test
  void aParentWhoseChildrenCannotBeListedDoesNotStopTheNext() {
    Table orders = table();
    Children other = DATABASE_CHILDREN;
    ChildChunkAccessRefresh children =
        refresh(
            (parent, size, page) -> {
              if (parent.equals(SCHEMA_CHILDREN)) {
                throw new IllegalStateException("cluster refused the scroll");
              }
              page.accept(refs(orders));
            },
            (type, ids) -> List.of(orders),
            INLINE);

    children.schedule(childrenOnly(List.of(SCHEMA_CHILDREN, other), requeued::incrementAndGet));

    assertEquals(List.of(List.of(orders.getId().toString())), refreshed);
    assertEquals(1, requeued.get(), "the change goes to the durable retry queue");
    assertEquals(1, missed("listing_failed"));
  }

  /** The lanes put each child of a failed part on the search retry queue, so the failure surfaces. */
  @Test
  void aRewriteThatFailsFailsItsLanePart() {
    Table orders = table();
    VectorIndexService failing = Mockito.mock(VectorIndexService.class);
    Mockito.when(failing.refreshChunkAccess(Mockito.anyList(), Mockito.any(Function.class)))
        .thenThrow(new IllegalStateException("bulk refused"));
    ChildChunkAccessRefresh children =
        new ChildChunkAccessRefresh(
            () -> failing, pages(List.of()), inlineLanes(), (type, ids) -> List.of(orders), INLINE);

    assertThrows(IllegalStateException.class, () -> children.refreshLane(refs(orders)));
  }

  @Test
  void anInterruptStopsTheRefreshAndKeepsTheFlag() {
    List<Children> listed = new ArrayList<>();
    Children other = DATABASE_CHILDREN;
    ChildChunkAccessRefresh children =
        new ChildChunkAccessRefresh(
            () -> vectorService,
            (parent, size, page) -> {
              listed.add(parent);
              page.accept(refs(table()));
            },
            (entities, operation, work) -> {
              Thread.currentThread().interrupt();
              return new CompletableFuture<>();
            },
            (type, ids) -> List.of(),
            INLINE);

    try {
      assertThrows(
          ChildChunkAccessRefresh.RefreshInterrupted.class,
          () -> children.refresh(childrenOnly(List.of(SCHEMA_CHILDREN, other), () -> {})));
      assertTrue(Thread.currentThread().isInterrupted(), "the flag is kept");
    } finally {
      Thread.interrupted();
    }
    assertEquals(List.of(SCHEMA_CHILDREN), listed, "the next parent is not listed");
  }

  @Test
  void aFullQueueDropsTheRefreshWithoutFailingTheParentsWrite() {
    ChildChunkAccessRefresh children =
        refresh(
            pages(List.of(refs(table()))),
            (type, ids) -> List.of(),
            command -> {
              throw new RejectedExecutionException("queue full");
            });

    children.schedule(ofSchemaChildren());

    assertEquals(List.of(), refreshed);
    assertEquals(1, requeued.get(), "the change goes to the durable retry queue");
    assertEquals(1, missed("queue_full"));
  }

  /**
   * A page whose lane parts are still queued past the wait is counted; the parts still run, so the
   * next page is listed instead of waiting on.
   */
  @Test
  void aPageWhoseLanesDoNotFinishInTimeIsCountedAndTheNextIsListed() {
    List<String> listed = new ArrayList<>();
    ChildChunkAccessRefresh children =
        new ChildChunkAccessRefresh(
            () -> vectorService,
            (parent, size, page) -> {
              listed.add("page 1");
              page.accept(refs(table()));
              listed.add("page 2");
            },
            (entities, operation, work) -> new CompletableFuture<>(),
            (type, ids) -> List.of(),
            INLINE,
            Duration.ofMillis(10));

    children.schedule(ofSchemaChildren());

    assertEquals(List.of("page 1", "page 2"), listed);
    assertEquals(1, missed("page_timeout"));
    assertEquals(0, requeued.get(), "the queued parts still run");
  }

  /** The entities a change touched directly are refreshed themselves, before their children. */
  @Test
  void theEntitiesOfARefreshAreRewrittenThemselvesAndThenTheirChildren() {
    Table moved = table();
    Table child = table();
    Map<UUID, EntityInterface<?>> database = byId(moved, child);
    ChildChunkAccessRefresh children =
        refresh(
            pages(List.of(refs(child))),
            (type, ids) -> ids.stream().map(database::get).toList(),
            INLINE);

    children.schedule(
        new Refresh(refs(moved), List.of(SCHEMA_CHILDREN), requeued::incrementAndGet));

    assertEquals(
        List.of(List.of(moved.getId().toString()), List.of(child.getId().toString())), refreshed);
  }

  /**
   * A child whose chunk 0 another writer changed after it was read is read again from the database
   * and compared with what that writer left, rather than overwritten with the older read.
   */
  @Test
  void aChildWhoseChunkHeaderChangedMeanwhileIsReadAgain() {
    Table orders = table();
    List<List<UUID>> loads = new ArrayList<>();
    VectorIndexService changedOnce = Mockito.mock(VectorIndexService.class);
    Mockito.when(changedOnce.refreshChunkAccess(Mockito.anyList(), Mockito.any(Function.class)))
        .thenAnswer(readingThenAnswering(new ChunkAccessRefresh(1, 0, List.of(orders.getId()))))
        .thenAnswer(readingThenAnswering(new ChunkAccessRefresh(1, 1)));

    ChildChunkAccessRefresh.rewriteFromDatabase(
        changedOnce,
        (type, ids) -> {
          loads.add(ids);
          return List.of(orders);
        },
        Entity.TABLE,
        List.of(orders.getId()));

    assertEquals(List.of(List.of(orders.getId()), List.of(orders.getId())), loads);
  }

  @Test
  void aChildWhoseChunkHeaderKeepsChangingFailsItsLanePart() {
    Table orders = table();
    VectorIndexService alwaysChanged = Mockito.mock(VectorIndexService.class);
    Mockito.when(alwaysChanged.refreshChunkAccess(Mockito.anyList(), Mockito.any(Function.class)))
        .thenReturn(new ChunkAccessRefresh(1, 0, List.of(orders.getId())));

    assertThrows(
        IllegalStateException.class,
        () ->
            ChildChunkAccessRefresh.rewriteFromDatabase(
                alwaysChanged,
                (type, ids) -> List.of(orders),
                Entity.TABLE,
                List.of(orders.getId())));
    Mockito.verify(alwaysChanged, Mockito.times(ChildChunkAccessRefresh.REWRITE_ATTEMPTS))
        .refreshChunkAccess(Mockito.anyList(), Mockito.any(Function.class));
  }

  @Test
  void eachPageWaitsForItsLanesBeforeTheNextIsListed() {
    Table orders = table();
    Table ledger = table();
    List<String> events = new ArrayList<>();
    ChildChunkAccessRefresh children =
        new ChildChunkAccessRefresh(
            () -> vectorService,
            (parent, size, page) -> {
              events.add("page 1 listed");
              page.accept(refs(orders));
              events.add("page 2 listed");
              page.accept(refs(ledger));
            },
            (entities, operation, work) ->
                CompletableFuture.runAsync(
                    () -> {
                      work.accept(entities);
                      events.add("lanes ran " + entities.getFirst().getId());
                    }),
            (type, ids) -> ids.stream().map(id -> (EntityInterface<?>) table(id)).toList(),
            INLINE);

    children.schedule(ofSchemaChildren());

    assertEquals(
        List.of(
            "page 1 listed",
            "lanes ran " + orders.getId(),
            "page 2 listed",
            "lanes ran " + ledger.getId()),
        events);
  }

  /** A listing that misses a shard's children goes to the retry queue, like one that fails. */
  @Test
  void aChildListingAnsweredWithoutEveryShardGoesToTheRetryQueue() {
    VectorIndexService search = Mockito.mock(VectorIndexService.class);
    Table orders = table();
    Mockito.when(
            search.executeGenericRequest(
                Mockito.eq("POST"), Mockito.anyString(), Mockito.anyString()))
        .thenReturn(
            "{\"_scroll_id\":\"s1\",\"_shards\":{\"total\":2,\"successful\":1,\"failed\":1},"
                + "\"hits\":{\"hits\":[{\"_source\":{\"id\":\""
                + orders.getId()
                + "\",\"entityType\":\"table\"}}]}}")
        .thenReturn("{\"_scroll_id\":\"s1\",\"hits\":{\"hits\":[]}}");
    ChildChunkAccessRefresh children =
        refresh(new ScrolledChildPages(() -> search), (type, ids) -> List.of(orders), INLINE);

    children.schedule(ofSchemaChildren());

    assertEquals(1, requeued.get(), "the change goes to the durable retry queue");
    assertEquals(1, missed("listing_failed"));
  }

  /** Anything a refresh throws that it did not expect still leaves the change on the retry queue. */
  @Test
  void aRefreshThatThrowsUnexpectedlyGoesToTheRetryQueue() {
    List<RuntimeException> escaped = new ArrayList<>();
    ChildChunkAccessRefresh children =
        new ChildChunkAccessRefresh(
            () -> vectorService,
            pages(List.of()),
            (entities, operation, work) -> {
              throw new IllegalStateException("the lanes are closed");
            },
            (type, ids) -> List.of(),
            asThePoolThreadRuns(escaped));

    children.schedule(new Refresh(refs(table()), List.of(), requeued::incrementAndGet));

    assertEquals(1, requeued.get(), "the change goes to the durable retry queue");
    assertEquals(1, missed("failed"));
  }

  /**
   * An error that ends a refresh still reports it as failed once, so a claim counting it can end,
   * and the error itself is not swallowed.
   */
  @Test
  void anErrorThatEndsARefreshReportsItFailedAndStillPropagates() {
    final List<String> reported = new ArrayList<>();
    final ChildChunkAccessRefresh children =
        withLanes(
            (entities, operation, work) -> {
              throw new OutOfMemoryError("no room to list the children");
            });

    final OutOfMemoryError thrown =
        assertThrows(OutOfMemoryError.class, () -> children.schedule(reportingTo(reported)));

    assertEquals("no room to list the children", thrown.getMessage());
    assertEquals(List.of("failed"), reported);
    assertEquals(1, missed("failed"));
  }

  /** A report that fails while an error ends a refresh does not replace that error. */
  @Test
  void aReportThatFailsWhileAnErrorEndsARefreshDoesNotMaskTheError() {
    final ChildChunkAccessRefresh children =
        withLanes(
            (entities, operation, work) -> {
              throw new OutOfMemoryError("no room to list the children");
            });
    final Runnable failingReport =
        () -> {
          throw new StackOverflowError("the report itself failed");
        };

    final OutOfMemoryError thrown =
        assertThrows(
            OutOfMemoryError.class,
            () ->
                children.schedule(
                    Refresh.ofEntities(refs(table()), failingReport, () -> {}, () -> {})));

    assertEquals("no room to list the children", thrown.getMessage());
    assertEquals(1, thrown.getSuppressed().length);
    assertEquals("the report itself failed", thrown.getSuppressed()[0].getMessage());
  }

  /** An error while a failure is logged does not keep that failure from being reported. */
  @Test
  void anErrorWhileAFailureIsLoggedStillReportsTheRefreshFailed() {
    final List<String> reported = new ArrayList<>();
    final IllegalStateException unloggable =
        new IllegalStateException() {
          @Override
          public String getMessage() {
            throw new OutOfMemoryError("no room for the log line");
          }
        };
    final ChildChunkAccessRefresh children =
        withLanes(
            (entities, operation, work) -> {
              throw unloggable;
            });

    assertThrows(OutOfMemoryError.class, () -> children.schedule(reportingTo(reported)));

    assertEquals(List.of("failed"), reported);
  }

  /** A pool that cannot start its thread may keep the change, which must not run as well. */
  @Test
  void aChangeWhoseExecutorThrowsAnErrorIsReportedFailedOnce() {
    final List<String> reported = new ArrayList<>();
    final List<Runnable> kept = new ArrayList<>();
    final Executor noThread =
        command -> {
          kept.add(command);
          throw new OutOfMemoryError("unable to create native thread");
        };
    final ChildChunkAccessRefresh children =
        refresh(pages(List.of()), (type, ids) -> List.of(), noThread);

    assertThrows(OutOfMemoryError.class, () -> children.schedule(reportingTo(reported)));
    kept.getFirst().run();

    assertEquals(List.of("failed"), reported);
  }

  private ChildChunkAccessRefresh withLanes(final ChildChunkAccessRefresh.Lanes lanes) {
    return new ChildChunkAccessRefresh(
        () -> vectorService, pages(List.of()), lanes, (type, ids) -> List.of(), INLINE);
  }

  private static Refresh reportingTo(final List<String> reported) {
    return Refresh.ofEntities(
        refs(table()),
        () -> reported.add("failed"),
        () -> reported.add("completed"),
        () -> reported.add("released"));
  }

  /** A refresh its thread is interrupted in, as at a stop, leaves the change on the retry queue. */
  @Test
  void anInterruptedRefreshGoesToTheRetryQueue() {
    List<RuntimeException> escaped = new ArrayList<>();
    ChildChunkAccessRefresh children =
        new ChildChunkAccessRefresh(
            () -> vectorService,
            pages(List.of(refs(table()))),
            (entities, operation, work) -> {
              Thread.currentThread().interrupt();
              return new CompletableFuture<>();
            },
            (type, ids) -> List.of(),
            asThePoolThreadRuns(escaped));

    try {
      children.schedule(ofSchemaChildren());
    } finally {
      Thread.interrupted();
    }

    assertEquals(1, requeued.get(), "the change goes to the durable retry queue");
    assertEquals(1, missed("stopped"));
  }

  /**
   * A change that failed goes to its {@code requeue}, which counts an attempt on a replayed row; a
   * change a stop cut short goes to its {@code released}, which does not.
   */
  @Test
  void aFailedChangeIsRequeuedAndOneAStopCutShortIsReleased() {
    List<String> handedBack = new ArrayList<>();
    List<RuntimeException> escaped = new ArrayList<>();
    new ChildChunkAccessRefresh(
            () -> vectorService,
            pages(List.of()),
            (entities, operation, work) -> {
              throw new IllegalStateException("the lanes are closed");
            },
            (type, ids) -> List.of(),
            asThePoolThreadRuns(escaped))
        .schedule(reportingTo(handedBack));
    try {
      new ChildChunkAccessRefresh(
              () -> vectorService,
              pages(List.of(refs(table()))),
              (entities, operation, work) -> {
                Thread.currentThread().interrupt();
                return new CompletableFuture<>();
              },
              (type, ids) -> List.of(),
              asThePoolThreadRuns(escaped))
          .schedule(
              Refresh.ofListed(
                  List.of(SCHEMA_CHILDREN),
                  List.of(),
                  () -> handedBack.add("failed"),
                  () -> handedBack.add("completed"),
                  () -> handedBack.add("released")));
    } finally {
      Thread.interrupted();
    }

    assertEquals(List.of("failed", "released"), handedBack);
  }

  /**
   * At a server stop the change in progress and every queued one go to the retry queue, whose
   * replay on the next server schedules them again.
   */
  @Test
  void aStopPutsTheChangeInProgressAndTheQueuedOnesOnTheRetryQueue() throws Exception {
    ThreadPoolExecutor pool =
        new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(10));
    CountDownLatch waiting = new CountDownLatch(1);
    ChildChunkAccessRefresh children =
        new ChildChunkAccessRefresh(
            () -> vectorService,
            pages(List.of(refs(table()))),
            (entities, operation, work) -> {
              waiting.countDown();
              return new CompletableFuture<>();
            },
            (type, ids) -> List.of(),
            pool);
    children.schedule(ofSchemaChildren());
    assertTrue(waiting.await(10, TimeUnit.SECONDS), "the first change waits on its lanes");
    children.schedule(ofSchemaChildren());
    children.schedule(ofSchemaChildren());

    children.close();

    assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS), "the refresh thread ends");
    assertEquals(3, requeued.get(), "every change goes to the durable retry queue");
    assertEquals(3, missed("stopped"));
  }

  /**
   * The retry queue's write is on the refresh thread, after the interrupt. {@code close()} has to
   * wait for it, or the DB pool can close first and the change is lost.
   */
  @Test
  void closeReturnsOnlyOnceTheChangeInProgressIsOnTheRetryQueue() throws Exception {
    ThreadPoolExecutor pool =
        new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(10));
    CountDownLatch waiting = new CountDownLatch(1);
    CountDownLatch neverReleased = new CountDownLatch(1);
    ChildChunkAccessRefresh children =
        new ChildChunkAccessRefresh(
            () -> vectorService,
            pages(List.of(refs(table()))),
            (entities, operation, work) -> {
              waiting.countDown();
              return new CompletableFuture<>();
            },
            (type, ids) -> List.of(),
            pool);
    children.schedule(
        childrenOnly(
            List.of(SCHEMA_CHILDREN),
            () -> {
              awaitQuietly(neverReleased, Duration.ofMillis(300));
              requeued.incrementAndGet();
            }));
    assertTrue(waiting.await(10, TimeUnit.SECONDS), "the change is in progress");

    children.close();

    assertEquals(1, requeued.get(), "the change is on the retry queue when close() returns");
  }

  /** A refresh thread that does not end is waited for a bounded time, not for ever. */
  @Test
  void closeStopsWaitingForARefreshThreadThatDoesNotEnd() throws Exception {
    ThreadPoolExecutor pool =
        new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(10));
    CountDownLatch waiting = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    ChildChunkAccessRefresh children =
        new ChildChunkAccessRefresh(
            () -> vectorService,
            pages(List.of(refs(table()))),
            (entities, operation, work) -> {
              waiting.countDown();
              return new CompletableFuture<>();
            },
            (type, ids) -> List.of(),
            pool,
            ChildChunkAccessRefresh.PAGE_WAIT,
            Duration.ofMillis(50));
    children.schedule(
        childrenOnly(
            List.of(SCHEMA_CHILDREN),
            () -> {
              awaitQuietly(release, Duration.ofSeconds(30));
              requeued.incrementAndGet();
            }));
    assertTrue(waiting.await(10, TimeUnit.SECONDS), "the change is in progress");

    children.close();

    assertEquals(0, requeued.get(), "close() returned before the stuck requeue did");
    release.countDown();
    assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS), "the thread ends once released");
    assertEquals(1, requeued.get());
  }

  private static void awaitQuietly(CountDownLatch latch, Duration timeout) {
    try {
      latch.await(timeout.toMillis(), TimeUnit.MILLISECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  /** After a stop a change is not queued in memory, where nothing would run it. */
  @Test
  void aChangeAfterAStopGoesToTheRetryQueue() {
    ThreadPoolExecutor pool =
        new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(10));
    ChildChunkAccessRefresh children = refresh(pages(List.of()), (type, ids) -> List.of(), pool);
    children.close();

    children.schedule(ofSchemaChildren());

    assertEquals(1, requeued.get(), "the change goes to the durable retry queue");
    assertEquals(1, missed("stopped"));
    assertEquals(0, missed("queue_full"));
  }

  /** Runs a task as a pool thread does: what it throws ends the task, not the caller. */
  private static Executor asThePoolThreadRuns(List<RuntimeException> escaped) {
    return command -> {
      try {
        command.run();
      } catch (RuntimeException e) {
        escaped.add(e);
      }
    };
  }

  /**
   * A refresh a retry row is waiting on is completed once every child was listed, not when it is
   * scheduled, and a failed or refused one is requeued instead, once and at once.
   */
  @Test
  void aRefreshIsCompletedOnlyOnceEveryChildWasListed() {
    final ChildChunkAccessRefresh.HeldName held =
        new ChildChunkAccessRefresh.HeldName(List.of("tags.tagFQN"), "Cls.old");
    final List<Runnable> queued = new ArrayList<>();
    final ChildChunkAccessRefresh children =
        refresh(holders(refs(table())), (type, ids) -> List.of(), queued::add);

    children.schedule(
        Refresh.ofHeldNames(List.of(held), requeued::incrementAndGet, completed::incrementAndGet));

    assertEquals(1, queued.size());
    assertEquals(0, completed.get(), "scheduled, not yet carried");
    queued.getFirst().run();
    assertEquals(1, completed.get());
    assertEquals(0, requeued.get());
  }

  @Test
  void aRefreshWhoseListingFailsIsRequeuedAndNotCompleted() {
    final ChildChunkAccessRefresh children =
        refresh(
            new ChildChunkAccessRefresh.ChildPages() {
              @Override
              public void forEachPage(
                  Children parent, int size, Consumer<List<EntityReference>> page) {
                throw new AssertionError("a rename lists no children");
              }

              @Override
              public void forEachHolderPage(
                  ChildChunkAccessRefresh.HeldName heldName,
                  int size,
                  Consumer<List<EntityReference>> page) {
                throw new IllegalStateException("the engine is unavailable");
              }
            },
            (type, ids) -> List.of(),
            INLINE);

    children.schedule(
        Refresh.ofHeldNames(
            List.of(new ChildChunkAccessRefresh.HeldName(List.of("tags.tagFQN"), "Cls.old")),
            requeued::incrementAndGet,
            completed::incrementAndGet));

    assertEquals(1, requeued.get());
    assertEquals(0, completed.get());
  }

  @Test
  void aRefreshTheQueueHasNoRoomForIsRequeuedOnceAtOnceAndNotCompleted() {
    final ChildChunkAccessRefresh children =
        refresh(
            holders(refs(table())),
            (type, ids) -> List.of(),
            command -> {
              throw new RejectedExecutionException("queue full");
            });

    children.schedule(
        Refresh.ofHeldNames(
            List.of(new ChildChunkAccessRefresh.HeldName(List.of("tags.tagFQN"), "Cls.old")),
            requeued::incrementAndGet,
            completed::incrementAndGet));

    assertEquals(1, requeued.get(), "the failed attempt is recorded by the caller, with backoff");
    assertEquals(0, completed.get());
  }

  /** A change that never ran is handed back without a failure: only `released` runs. */
  @Test
  void aRefreshTheQueueHasNoRoomForIsReleasedAndNotCountedAsAFailure() {
    final ChildChunkAccessRefresh children =
        refresh(
            holders(refs(table())),
            (type, ids) -> List.of(),
            command -> {
              throw new RejectedExecutionException("queue full");
            });
    final AtomicInteger released = new AtomicInteger();

    children.schedule(
        Refresh.ofHeldNames(
            List.of(new ChildChunkAccessRefresh.HeldName(List.of("tags.tagFQN"), "Cls.old")),
            requeued::incrementAndGet,
            completed::incrementAndGet,
            released::incrementAndGet));

    assertEquals(1, released.get());
    assertEquals(0, requeued.get());
    assertEquals(0, completed.get());
  }

  @Test
  void aStopReleasesTheQueuedChangesAndTheOneInProgressWithoutCountingAFailure() throws Exception {
    ThreadPoolExecutor pool =
        new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(10));
    CountDownLatch waiting = new CountDownLatch(1);
    ChildChunkAccessRefresh children =
        new ChildChunkAccessRefresh(
            () -> vectorService,
            holders(refs(table())),
            (entities, operation, work) -> {
              waiting.countDown();
              return new CompletableFuture<>();
            },
            (type, ids) -> List.of(),
            pool);
    final AtomicInteger released = new AtomicInteger();
    final ChildChunkAccessRefresh.HeldName held =
        new ChildChunkAccessRefresh.HeldName(List.of("tags.tagFQN"), "Cls.old");
    for (int change = 0; change < 2; change++) {
      children.schedule(
          Refresh.ofHeldNames(
              List.of(held),
              requeued::incrementAndGet,
              completed::incrementAndGet,
              released::incrementAndGet));
    }
    assertTrue(waiting.await(10, TimeUnit.SECONDS), "the first change waits on its lanes");

    children.close();

    assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS), "the refresh thread ends");
    assertEquals(2, released.get());
    assertEquals(0, requeued.get());
  }

  @Test
  void aRefreshWithNothingToCarryIsCompletedAtOnce() {
    final ChildChunkAccessRefresh children = refresh(holders(), (type, ids) -> List.of(), INLINE);

    children.schedule(
        Refresh.ofHeldNames(List.of(), requeued::incrementAndGet, completed::incrementAndGet));

    assertEquals(1, completed.get());
    assertEquals(0, requeued.get());
  }

  @SafeVarargs
  private static ChildChunkAccessRefresh.ChildPages holders(List<EntityReference>... pages) {
    return new ChildChunkAccessRefresh.ChildPages() {
      @Override
      public void forEachPage(Children parent, int size, Consumer<List<EntityReference>> page) {
        throw new AssertionError("a rename lists no children");
      }

      @Override
      public void forEachHolderPage(
          ChildChunkAccessRefresh.HeldName heldName,
          int size,
          Consumer<List<EntityReference>> page) {
        List.of(pages).forEach(page);
      }
    };
  }

  private Refresh ofSchemaChildren() {
    return childrenOnly(List.of(SCHEMA_CHILDREN), requeued::incrementAndGet);
  }

  private double missed(String reason) {
    return meters.counter(ChildChunkAccessRefresh.MISSED_METRIC, "reason", reason).count();
  }

  private ChildChunkAccessRefresh refresh(
      ChildChunkAccessRefresh.ChildPages pages,
      ChildChunkAccessRefresh.EntityLoader loader,
      Executor executor) {
    return new ChildChunkAccessRefresh(() -> vectorService, pages, inlineLanes(), loader, executor);
  }

  private static ChildChunkAccessRefresh.Lanes inlineLanes() {
    return (entities, operation, work) -> {
      assertEquals(ChildChunkAccessRefresh.OPERATION, operation);
      work.accept(entities);
      return CompletableFuture.completedFuture(null);
    };
  }

  private static ChildChunkAccessRefresh.ChildPages pages(List<List<EntityReference>> pages) {
    return (children, size, page) -> {
      assertEquals(ChildChunkAccessRefresh.PAGE_SIZE, size);
      pages.forEach(page::accept);
    };
  }

  /** Reads the entities as the service does, after their headers, and answers {@code result}. */
  private static Answer<ChunkAccessRefresh> readingThenAnswering(ChunkAccessRefresh result) {
    return call -> {
      Function<List<UUID>, List<? extends EntityInterface<?>>> read = call.getArgument(1);
      read.apply(call.getArgument(0));
      return result;
    };
  }

  private VectorIndexService recordingVectorService() {
    VectorIndexService service = Mockito.mock(VectorIndexService.class);
    Mockito.when(service.refreshChunkAccess(Mockito.anyList(), Mockito.any(Function.class)))
        .thenAnswer(
            call -> {
              Function<List<UUID>, List<? extends EntityInterface<?>>> read = call.getArgument(1);
              List<? extends EntityInterface<?>> entities = read.apply(call.getArgument(0));
              refreshed.add(entities.stream().map(entity -> entity.getId().toString()).toList());
              return new ChunkAccessRefresh(entities.size(), entities.size());
            });
    return service;
  }

  private static List<EntityReference> refs(EntityInterface<?>... entities) {
    return List.of(entities).stream()
        .map(
            entity ->
                new EntityReference()
                    .withId(entity.getId())
                    .withType(entity instanceof Table ? Entity.TABLE : Entity.STORED_PROCEDURE))
        .toList();
  }

  private static Map<UUID, EntityInterface<?>> byId(EntityInterface<?>... entities) {
    Map<UUID, EntityInterface<?>> byId = new LinkedHashMap<>();
    for (EntityInterface<?> entity : entities) {
      byId.put(entity.getId(), entity);
    }
    return byId;
  }

  private static Table table() {
    return table(UUID.randomUUID());
  }

  private static Table table(UUID id) {
    return new Table().withId(id).withName("t" + id).withFullyQualifiedName("s.d.sc.t" + id);
  }

  private static StoredProcedure procedure() {
    UUID id = UUID.randomUUID();
    return new StoredProcedure().withId(id).withName("p" + id).withFullyQualifiedName("s.d.sc.p");
  }

  private static ChangeDescription added(String field) {
    return new ChangeDescription().withFieldsAdded(List.of(new FieldChange().withName(field)));
  }

  private static ChangeDescription updated(String field) {
    return new ChangeDescription().withFieldsUpdated(List.of(new FieldChange().withName(field)));
  }

  private static ChangeDescription deleted(String field) {
    return new ChangeDescription().withFieldsDeleted(List.of(new FieldChange().withName(field)));
  }
}
