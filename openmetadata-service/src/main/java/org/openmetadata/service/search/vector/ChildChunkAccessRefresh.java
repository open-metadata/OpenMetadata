package org.openmetadata.service.search.vector;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import io.micrometer.core.instrument.Metrics;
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
 * uses, a page at a time, one change at a time on a background thread. Each page is handed to the
 * lifecycle lanes, so a child's refresh runs after every update already queued for that child. A
 * child update whose request read the parent's old value before the parent's change committed, and
 * whose lane task is queued after the refresh, still writes the old value back; the entity-document
 * propagation has the same window. A lane part that fails, or that a full lane sheds, goes to the
 * search retry queue for each of its children, whose retry refreshes their chunks too. A change that
 * cannot be queued, or whose children cannot be listed, goes to the retry queue itself, and its
 * replay schedules the refresh again; both are counted in {@value #MISSED_METRIC}.
 */
@Slf4j
public final class ChildChunkAccessRefresh {
  static final Set<String> ACCESS_FIELDS =
      Set.of(Entity.FIELD_OWNERS, Entity.FIELD_DOMAINS, Entity.FIELD_TAGS);
  static final int PAGE_SIZE = 500;
  static final Duration PAGE_WAIT = Duration.ofMinutes(10);
  static final int MAX_QUEUED_PARENTS = 1_000;
  static final String OPERATION = "refreshChildChunkAccess";
  static final String MISSED_METRIC = "search.vector.chunk_access_refresh.missed";
  static final int REWRITE_ATTEMPTS = 3;
  public static final String REQUEUE_REASON =
      "refreshChildChunkAccess: the refresh of the children's chunks could not run";
  private static final String QUEUE_FULL = "queue_full";
  private static final String LISTING_FAILED = "listing_failed";
  private static final String PAGE_TIMEOUT = "page_timeout";
  private static final List<String> LOADED_ACCESS_FIELDS =
      List.of(
          Entity.FIELD_OWNERS,
          Entity.FIELD_DOMAINS,
          Entity.FIELD_TAGS,
          Entity.FIELD_REVIEWERS,
          Entity.FIELD_CERTIFICATION);

  /**
   * The children of one parent: entity documents of {@code entityTypes} in {@code indices} whose
   * {@code field} is it. The types narrow the indices, whose aliases also cover documents that are
   * not children with chunks, such as the columns and test results behind {@code table}.
   */
  public record Children(
      List<String> indices, List<String> entityTypes, String field, String parentId) {}

  /**
   * One change to carry to chunks: {@code entities} are refreshed themselves, the {@code children}
   * are listed and refreshed. {@code requeue} puts the change on the durable search retry queue when
   * it cannot be carried now; replaying it schedules the refresh again.
   */
  public record Refresh(List<EntityReference> entities, List<Children> children, Runnable requeue) {
    public static Refresh ofChildren(List<Children> children, Runnable requeue) {
      return new Refresh(List.of(), children, requeue);
    }

    boolean isEmpty() {
      return entities.isEmpty() && children.isEmpty();
    }

    String subject() {
      return children.isEmpty()
          ? entities.size() + " entities from " + entities.getFirst().getId()
          : "the children of " + children.getFirst().parentId();
    }
  }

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
  private final Duration pageWait;

  ChildChunkAccessRefresh(
      Supplier<VectorIndexService> vectorService,
      ChildPages childPages,
      Lanes lanes,
      EntityLoader loader,
      Executor executor) {
    this(vectorService, childPages, lanes, loader, executor, PAGE_WAIT);
  }

  ChildChunkAccessRefresh(
      Supplier<VectorIndexService> vectorService,
      ChildPages childPages,
      Lanes lanes,
      EntityLoader loader,
      Executor executor,
      Duration pageWait) {
    this.vectorService = vectorService;
    this.childPages = childPages;
    this.lanes = lanes;
    this.loader = loader;
    this.executor = executor;
    this.pageWait = pageWait;
  }

  /**
   * The server's refresh: children listed from the cluster, refreshed on the lifecycle lanes, one
   * change at a time on a daemon thread with room for {@value #MAX_QUEUED_PARENTS} changes queued.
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
   * Queues the refresh. One the queue has no room for goes to the search retry queue instead, so
   * the parent's write never waits for it or fails because of it.
   */
  public void schedule(Refresh refresh) {
    if (vectorService.get() != null && !refresh.isEmpty()) {
      try {
        executor.execute(() -> refresh(refresh));
      } catch (RejectedExecutionException full) {
        LOG.warn(
            "Not refreshing the chunk access fields of {} now: {} changes are queued; it goes to "
                + "the search retry queue",
            refresh.subject(),
            MAX_QUEUED_PARENTS);
        requeue(refresh, QUEUE_FULL);
      }
    }
  }

  /** Stops at an interrupt: the queued lane parts still run, the pages not yet listed do not. */
  void refresh(Refresh refresh) {
    List<EntityReference> entities = refresh.entities();
    for (int start = 0; start < entities.size(); start += PAGE_SIZE) {
      refreshPage(entities.subList(start, Math.min(start + PAGE_SIZE, entities.size())));
    }
    boolean everyChildListed = true;
    for (Children parent : refresh.children()) {
      everyChildListed &= listAndRefresh(parent);
    }
    if (!everyChildListed) {
      requeue(refresh, LISTING_FAILED);
    }
  }

  private boolean listAndRefresh(Children parent) {
    boolean listed = true;
    try {
      childPages.forEachPage(parent, PAGE_SIZE, this::refreshPage);
    } catch (RefreshInterrupted e) {
      throw e;
    } catch (RuntimeException e) {
      LOG.warn(
          "Could not list the children of {} in {}; the change goes to the search retry queue: {}",
          parent.parentId(),
          parent.indices(),
          e.getMessage());
      listed = false;
    }
    return listed;
  }

  private static void requeue(Refresh refresh, String reason) {
    Metrics.counter(MISSED_METRIC, "reason", reason).increment();
    try {
      refresh.requeue().run();
    } catch (RuntimeException e) {
      LOG.warn(
          "Could not queue a retry of the chunk access refresh of {}: {}",
          refresh.subject(),
          e.getMessage());
    }
  }

  /**
   * Waits for the page's lanes, so one change with many children cannot fill them. A page still
   * queued past the wait keeps running; the next page is listed meanwhile.
   */
  private void refreshPage(List<EntityReference> page) {
    List<EntityReference> embedded =
        page.stream().filter(child -> EmbeddedEntityTypes.isDataAsset(child.getType())).toList();
    if (!embedded.isEmpty()) {
      try {
        lanes
            .submit(embedded, OPERATION, this::refreshLane)
            .get(pageWait.toMillis(), TimeUnit.MILLISECONDS);
      } catch (TimeoutException e) {
        Metrics.counter(MISSED_METRIC, "reason", PAGE_TIMEOUT).increment();
        LOG.warn(
            "A page of {} chunk access refreshes is still queued after {}; listing the next page",
            embedded.size(),
            pageWait);
      } catch (ExecutionException e) {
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
      byType(lane).forEach((type, ids) -> rewriteFromDatabase(service, loader, type, ids));
    }
  }

  /** Rewrites the chunk access fields of {@code ids} from the entities as the database reads them. */
  public static void rewriteFromDatabase(
      VectorIndexService service, String entityType, List<UUID> ids) {
    rewriteFromDatabase(service, ChildChunkAccessRefresh::loadWithInheritedFields, entityType, ids);
  }

  /**
   * An entity whose chunk 0 another writer changed after it was read is read again and compared
   * with what that writer left, so an older read never overwrites a newer write. Its other chunks
   * may by then hold the older values, though, so on the pass after a conflict every chunk is written
   * again whatever the header says. One that keeps changing throws, and its caller's retry reads it
   * later.
   */
  static void rewriteFromDatabase(
      VectorIndexService service, EntityLoader loader, String entityType, List<UUID> ids) {
    List<UUID> pending = ids;
    Set<UUID> conflicted = Set.of();
    for (int attempt = 0; attempt < REWRITE_ATTEMPTS && !pending.isEmpty(); attempt++) {
      pending =
          service
              .refreshChunkAccess(loader.load(entityType, pending), conflicted)
              .changedMeanwhile();
      conflicted = Set.copyOf(pending);
    }
    if (!pending.isEmpty()) {
      throw new IllegalStateException(
          String.format(
              "Chunk 0 of %d %s entities changed under each of %d access rewrites, first %s",
              pending.size(), entityType, REWRITE_ATTEMPTS, pending.getFirst()));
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
