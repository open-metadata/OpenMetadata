package org.openmetadata.service.search.vector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.data.StoredProcedure;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.service.Entity;
import org.openmetadata.service.search.vector.ChildChunkAccessRefresh.Children;
import org.openmetadata.service.search.vector.VectorIndexService.ChunkAccessRefresh;

class ChildChunkAccessRefreshTest {
  private static final Children SCHEMA_CHILDREN =
      new Children(List.of("table_search_index"), "databaseSchema.id", "schema-1");
  private static final Executor INLINE = Runnable::run;

  /** The vector service a refresh writes to: records what it is handed. */
  private final List<List<String>> refreshed = new ArrayList<>();

  private final VectorIndexService vectorService = recordingVectorService();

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

    children.schedule(List.of(SCHEMA_CHILDREN));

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

    children.schedule(List.of(SCHEMA_CHILDREN));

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

    children.schedule(List.of(SCHEMA_CHILDREN));

    assertEquals(List.of(), listed);
  }

  @Test
  void aParentWhoseChildrenCannotBeListedDoesNotStopTheNext() {
    Table orders = table();
    Children other = new Children(List.of("table_search_index"), "database.id", "database-1");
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

    children.schedule(List.of(SCHEMA_CHILDREN, other));

    assertEquals(List.of(List.of(orders.getId().toString())), refreshed);
  }

  /** The lanes put each child of a failed part on the search retry queue, so the failure surfaces. */
  @Test
  void aRewriteThatFailsFailsItsLanePart() {
    Table orders = table();
    VectorIndexService failing = Mockito.mock(VectorIndexService.class);
    Mockito.when(failing.refreshChunkAccess(Mockito.anyList()))
        .thenThrow(new IllegalStateException("bulk refused"));
    ChildChunkAccessRefresh children =
        new ChildChunkAccessRefresh(
            () -> failing, pages(List.of()), inlineLanes(), (type, ids) -> List.of(orders), INLINE);

    assertThrows(IllegalStateException.class, () -> children.refreshLane(refs(orders)));
  }

  @Test
  void anInterruptStopsTheRefreshAndKeepsTheFlag() {
    List<Children> listed = new ArrayList<>();
    Children other = new Children(List.of("table_search_index"), "database.id", "database-1");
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
          () -> children.refresh(List.of(SCHEMA_CHILDREN, other)));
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

    children.schedule(List.of(SCHEMA_CHILDREN));

    assertEquals(List.of(), refreshed);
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

    children.schedule(List.of(SCHEMA_CHILDREN));

    assertEquals(
        List.of(
            "page 1 listed",
            "lanes ran " + orders.getId(),
            "page 2 listed",
            "lanes ran " + ledger.getId()),
        events);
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

  private VectorIndexService recordingVectorService() {
    VectorIndexService service = Mockito.mock(VectorIndexService.class);
    Mockito.when(service.refreshChunkAccess(Mockito.anyList()))
        .thenAnswer(
            call -> {
              List<? extends EntityInterface<?>> entities = call.getArgument(0);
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
