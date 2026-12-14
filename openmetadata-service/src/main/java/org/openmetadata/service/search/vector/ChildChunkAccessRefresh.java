package org.openmetadata.service.search.vector;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.Entity;
import org.openmetadata.service.events.lifecycle.EntityLifecycleEventDispatcher;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.search.vector.utils.EmbeddedEntityTypes;
import org.openmetadata.service.util.EntityUtil.Fields;
import org.openmetadata.service.workflows.searchIndex.ReindexingUtil;

/**
 * Carries a parent's owner, domain or tag change to the vector chunks of its children. The change
 * reaches the children's entity documents through a background update-by-query, but chunks keep
 * their own copy of the access fields, which the vector search filter matches on; the copy has no
 * mark telling an inherited value from a child's own, so it cannot be patched by the same script.
 * Instead each child is read again from the database, where its inherited values are resolved, and
 * its chunks get those values (see {@link VectorIndexService#refreshChunkAccess}). A child with a
 * value of its own keeps it, because the entity does.
 *
 * <p>The children are listed from the entity indices by the same parent match the update-by-query
 * uses, a page at a time, one parent at a time on a background thread. Each page is handed to the
 * lifecycle lanes, so a child's refresh runs after every update already queued for that child and
 * cannot be overwritten by an older one. A lane part that fails, or that a full lane sheds, goes to
 * the search retry queue for each of its children, whose retry refreshes their chunks too.
 */
@Slf4j
public final class ChildChunkAccessRefresh {
  static final Set<String> ACCESS_FIELDS =
      Set.of(Entity.FIELD_OWNERS, Entity.FIELD_DOMAINS, Entity.FIELD_TAGS);
  static final int PAGE_SIZE = 500;
  static final Duration PAGE_WAIT = Duration.ofMinutes(10);
  static final int MAX_QUEUED_PARENTS = 1_000;
  static final String OPERATION = "refreshChildChunkAccess";
  private static final List<String> LOADED_ACCESS_FIELDS =
      List.of(
          Entity.FIELD_OWNERS,
          Entity.FIELD_DOMAINS,
          Entity.FIELD_TAGS,
          Entity.FIELD_REVIEWERS,
          Entity.FIELD_CERTIFICATION);

  /** The children of one parent: entity documents in {@code indices} whose {@code field} is it. */
  public record Children(List<String> indices, String field, String parentId) {}

  /** Lists the children a page at a time. */
  @FunctionalInterface
  interface ChildPages {
    void forEachPage(Children children, int pageSize, Consumer<List<EntityReference>> page);
  }

  /** Runs {@code work} on the lifecycle lanes, after what is queued for each entity. */
  @FunctionalInterface
  interface Lanes {
    CompletableFuture<Void> submit(
        List<EntityReference> entities, String operation, Consumer<List<EntityReference>> work);
  }

  /** Reads entities of one type with their inherited fields resolved. */
  @FunctionalInterface
  interface EntityLoader {
    List<? extends EntityInterface<?>> load(String entityType, List<UUID> ids);
  }

  private final Supplier<VectorIndexService> vectorService;
  private final ChildPages childPages;
  private final Lanes lanes;
  private final EntityLoader loader;
  private final Executor executor;

  ChildChunkAccessRefresh(
      Supplier<VectorIndexService> vectorService,
      ChildPages childPages,
      Lanes lanes,
      EntityLoader loader,
      Executor executor) {
    this.vectorService = vectorService;
    this.childPages = childPages;
    this.lanes = lanes;
    this.loader = loader;
    this.executor = executor;
  }

  /**
   * The server's refresh: children listed from the cluster, refreshed on the lifecycle lanes, one
   * parent at a time on a daemon thread with room for {@value #MAX_QUEUED_PARENTS} parents queued.
   */
  public static ChildChunkAccessRefresh forServer(Supplier<VectorIndexService> vectorService) {
    ThreadPoolExecutor executor =
        new ThreadPoolExecutor(
            1,
            1,
            0L,
            TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(MAX_QUEUED_PARENTS),
            Thread.ofPlatform().name("child-chunk-access-refresh").daemon().factory());
    return new ChildChunkAccessRefresh(
        vectorService,
        new ScrolledChildPages(vectorService),
        (entities, operation, work) ->
            EntityLifecycleEventDispatcher.getInstance()
                .submitInEntityOrder(entities, operation, work),
        ChildChunkAccessRefresh::loadWithInheritedFields,
        executor);
  }

  /**
   * The children as the reindex reads them, plus every field their chunks are filtered on, so the
   * access fingerprint compares like for like with the one their chunks were written with.
   */
  public static List<? extends EntityInterface<?>> loadWithInheritedFields(
      String entityType, List<UUID> ids) {
    EntityRepository<? extends EntityInterface<?>> repository =
        Entity.getEntityRepository(entityType);
    List<String> fields = new ArrayList<>(ReindexingUtil.getSearchIndexFields(entityType));
    Fields loaded =
        fields.contains("*")
            ? repository.getFields("*")
            : repository.getOnlySupportedFields(
                String.join(
                    ",",
                    Stream.concat(fields.stream(), LOADED_ACCESS_FIELDS.stream())
                        .distinct()
                        .toList()));
    return repository.get(null, ids, loaded, Include.NON_DELETED);
  }

  /** Whether {@code change} touches a field a child inherits and its chunks are filtered on. */
  public static boolean changesChunkAccess(ChangeDescription change) {
    return change != null
        && Stream.of(change.getFieldsAdded(), change.getFieldsUpdated(), change.getFieldsDeleted())
            .flatMap(fields -> listOrEmpty(fields).stream())
            .map(FieldChange::getName)
            .anyMatch(ACCESS_FIELDS::contains);
  }

  /**
   * Queues the refresh of the children's chunks. A refresh the queue has no room for is logged and
   * dropped: those chunks keep the old values until each child's next update or a reindex.
   */
  public void schedule(List<Children> children) {
    if (vectorService.get() != null && !children.isEmpty()) {
      try {
        executor.execute(() -> refresh(children));
      } catch (RejectedExecutionException full) {
        LOG.warn(
            "Not refreshing the chunk access fields of the children of {}: {} parents are queued",
            children.getFirst().parentId(),
            MAX_QUEUED_PARENTS);
      }
    }
  }

  /** Stops at an interrupt: the queued lane parts still run, the pages not yet listed do not. */
  void refresh(List<Children> children) {
    for (Children parent : children) {
      try {
        childPages.forEachPage(parent, PAGE_SIZE, this::refreshPage);
      } catch (RefreshInterrupted e) {
        throw e;
      } catch (RuntimeException e) {
        LOG.warn(
            "Could not list the children of {} in {}; their chunks keep their access fields: {}",
            parent.parentId(),
            parent.indices(),
            e.getMessage());
      }
    }
  }

  /** Waits for the page's lanes, so one parent with many children cannot fill them. */
  private void refreshPage(List<EntityReference> page) {
    List<EntityReference> embedded =
        page.stream().filter(child -> EmbeddedEntityTypes.isDataAsset(child.getType())).toList();
    if (!embedded.isEmpty()) {
      try {
        lanes
            .submit(embedded, OPERATION, this::refreshLane)
            .get(PAGE_WAIT.toMillis(), TimeUnit.MILLISECONDS);
      } catch (TimeoutException | ExecutionException e) {
        LOG.warn(
            "A page of {} chunk access refreshes did not finish: {}",
            embedded.size(),
            e.getMessage());
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new RefreshInterrupted(e);
      }
    }
  }

  /** Ends the refresh of every parent still to list when its thread is interrupted. */
  static final class RefreshInterrupted extends RuntimeException {
    RefreshInterrupted(InterruptedException cause) {
      super("Interrupted while waiting for a page of chunk access refreshes", cause);
    }
  }

  /** Runs on a lane; a failure is retried by the lanes for each of the children. */
  void refreshLane(List<EntityReference> lane) {
    VectorIndexService service = vectorService.get();
    if (service != null) {
      byType(lane).forEach((type, ids) -> service.refreshChunkAccess(loader.load(type, ids)));
    }
  }

  private static Map<String, List<UUID>> byType(List<EntityReference> entities) {
    return entities.stream()
        .collect(
            Collectors.groupingBy(
                EntityReference::getType,
                LinkedHashMap::new,
                Collectors.mapping(EntityReference::getId, Collectors.toList())));
  }
}
