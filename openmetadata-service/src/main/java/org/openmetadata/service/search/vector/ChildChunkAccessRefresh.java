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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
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
 * <p>The children are listed from the entity indices on the parent field the update-by-query uses,
 * matched on the field or its keyword subfield (see {@link ScrolledChildPages}), a page at a time,
 * one change at a time on a background thread. Each page is handed to the
 * lifecycle lanes, so a child's refresh runs after every update already queued for that child. A
 * child update whose request read the parent's old value before the parent's change committed, and
 * whose lane task is queued after the refresh, still writes the old value back; the entity-document
 * propagation has the same window. A lane part that fails, or that a full lane sheds, goes to the
 * search retry queue for each of its children, whose retry refreshes their chunks too. A change that
 * cannot be queued, whose children cannot be listed in full, that throws unexpectedly or that a
 * server stop ends goes to the retry queue itself, and its replay schedules the refresh again; each
 * is counted in {@value #MISSED_METRIC}.
 */
@Slf4j
public final class ChildChunkAccessRefresh {
  static final Set<String> ACCESS_FIELDS =
      Set.of(Entity.FIELD_OWNERS, Entity.FIELD_DOMAINS, Entity.FIELD_TAGS);
  static final int PAGE_SIZE = 500;
  static final Duration PAGE_WAIT = Duration.ofMinutes(10);
  static final Duration STOP_WAIT = Duration.ofSeconds(30);
  static final int MAX_QUEUED_PARENTS = 1_000;
  static final String OPERATION = "refreshChildChunkAccess";
  static final String MISSED_METRIC = "search.vector.chunk_access_refresh.missed";
  static final int REWRITE_ATTEMPTS = 3;
  public static final String REQUEUE_REASON =
      "refreshChildChunkAccess: the refresh of the children's chunks could not run";
  private static final String QUEUE_FULL = "queue_full";
  private static final String LISTING_FAILED = "listing_failed";
  private static final String PAGE_TIMEOUT = "page_timeout";
  private static final String STOPPED = "stopped";
  // A change that was not run, as against one that ran and failed.
  private static final Set<String> NOT_RUN = Set.of(QUEUE_FULL, STOPPED);
  private static final String FAILED = "failed";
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
   * The entities whose chunks hold {@code value} in one of {@code fields}, or, when {@code orBelow},
   * a name below it ({@code value} followed by a dot); of {@code entityTypes} only, when there are
   * any. After a rename or a delete the database no longer holds the value, and only the chunks
   * still do, so they are listed from the chunk index itself. One chunk of each entity is listed,
   * its header.
   */
  public record HeldName(
      List<String> fields, String value, boolean orBelow, List<String> entityTypes) {
    /** A renamed name, or one below it, held by any entity. */
    public HeldName(List<String> fields, String value) {
      this(fields, value, true, List.of());
    }

    /** {@code value} itself, not a name below it, held by an entity of {@code entityTypes}. */
    public static HeldName exactly(List<String> fields, String value, List<String> entityTypes) {
      return new HeldName(fields, value, false, entityTypes);
    }
  }

  /** Lists entities a page at a time. */
  @FunctionalInterface
  public interface PageSource {
    void forEachPage(int pageSize, Consumer<List<EntityReference>> page);
  }

  /**
   * Entities listed a page at a time from {@code pages} rather than from an index, such as from the
   * database, and for each of them the children {@code below} names, listed as soon as its page is
   * refreshed. Only one page and one scroll are held at a time, whatever the number of entities.
   */
  public record Listing(
      String subject, PageSource pages, Function<EntityReference, List<Children>> below) {
    /**
     * The entities of {@code entityType} whose ids {@code idsAfter} reads in id order, a page after
     * the last id of the page before, starting from the empty id.
     */
    public static Listing ofIds(
        String subject,
        String entityType,
        BiFunction<String, Integer, List<String>> idsAfter,
        Function<EntityReference, List<Children>> below) {
      return new Listing(subject, idPages(entityType, idsAfter), below);
    }

    private static PageSource idPages(
        String entityType, BiFunction<String, Integer, List<String>> idsAfter) {
      return (pageSize, page) -> {
        List<String> ids = idsAfter.apply("", pageSize);
        while (!ids.isEmpty()) {
          page.accept(
              ids.stream()
                  .map(id -> new EntityReference().withId(UUID.fromString(id)).withType(entityType))
                  .toList());
          ids = ids.size() < pageSize ? List.of() : idsAfter.apply(ids.getLast(), pageSize);
        }
      };
    }
  }

  /**
   * One change to carry to chunks: {@code entities} are refreshed themselves, the {@code children}
   * and the {@code listings} are listed and refreshed, and so are the entities whose chunks hold one
   * of the {@code heldNames}. {@code requeue} puts the change on the durable search retry queue when
   * it cannot be carried now; replaying it schedules the refresh again. {@code completed} runs once
   * every child was listed, or at once when there is nothing to refresh; a replay of a retry row
   * uses it to complete the row's claim, and {@code requeue} to record a failed attempt on it.
   * {@code released} runs instead of {@code requeue} when the change was only not run, because the
   * queue was full or the server stopped; a replay uses it to give the row back without counting an
   * attempt.
   */
  public record Refresh(
      List<EntityReference> entities,
      List<Children> children,
      List<HeldName> heldNames,
      List<Listing> listings,
      Runnable requeue,
      Runnable completed,
      Runnable released) {
    public Refresh(
        List<EntityReference> entities,
        List<Children> children,
        List<HeldName> heldNames,
        List<Listing> listings,
        Runnable requeue,
        Runnable completed) {
      this(entities, children, heldNames, listings, requeue, completed, requeue);
    }

    public Refresh(
        List<EntityReference> entities,
        List<Children> children,
        List<HeldName> heldNames,
        List<Listing> listings,
        Runnable requeue) {
      this(entities, children, heldNames, listings, requeue, () -> {});
    }

    public Refresh(List<EntityReference> entities, List<Children> children, Runnable requeue) {
      this(entities, children, List.of(), List.of(), requeue);
    }

    /** The children, and the entities the listings name with the children below each of them. */
    public static Refresh ofListed(
        List<Children> children, List<Listing> listings, Runnable requeue) {
      return new Refresh(List.of(), children, List.of(), listings, requeue);
    }

    /**
     * As above, running {@code completed} once every child was listed and handing a change that was
     * not run to {@code released}.
     */
    public static Refresh ofListed(
        List<Children> children,
        List<Listing> listings,
        Runnable requeue,
        Runnable completed,
        Runnable released) {
      return new Refresh(List.of(), children, List.of(), listings, requeue, completed, released);
    }

    /**
     * The entities themselves, running {@code completed} once they were refreshed and handing a
     * change that was not run to {@code released}.
     */
    public static Refresh ofEntities(
        List<EntityReference> entities, Runnable requeue, Runnable completed, Runnable released) {
      return new Refresh(entities, List.of(), List.of(), List.of(), requeue, completed, released);
    }

    public static Refresh ofHeldNames(List<HeldName> heldNames, Runnable requeue) {
      return ofHeldNames(heldNames, requeue, () -> {});
    }

    public static Refresh ofHeldNames(
        List<HeldName> heldNames, Runnable requeue, Runnable completed) {
      return new Refresh(List.of(), List.of(), heldNames, List.of(), requeue, completed);
    }

    public static Refresh ofHeldNames(
        List<HeldName> heldNames, Runnable requeue, Runnable completed, Runnable released) {
      return new Refresh(List.of(), List.of(), heldNames, List.of(), requeue, completed, released);
    }

    boolean isEmpty() {
      return entities.isEmpty() && children.isEmpty() && heldNames.isEmpty() && listings.isEmpty();
    }

    String subject() {
      String subject;
      if (!children.isEmpty()) {
        subject = "the children of " + children.getFirst().parentId();
      } else if (!heldNames.isEmpty()) {
        subject = "the entities whose chunks hold " + heldNames.getFirst().value();
      } else if (!listings.isEmpty()) {
        subject = listings.getFirst().subject();
      } else {
        subject = entities.size() + " entities from " + entities.getFirst().getId();
      }
      return subject;
    }
  }

  /** Lists the children a page at a time. */
  @FunctionalInterface
  interface ChildPages {
    void forEachPage(Children children, int pageSize, Consumer<List<EntityReference>> page);

    /** Lists the entities whose chunks hold {@code heldName}, a page at a time. */
    default void forEachHolderPage(
        HeldName heldName, int pageSize, Consumer<List<EntityReference>> page) {
      throw new UnsupportedOperationException("This listing does not read the chunk index");
    }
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
  private final Duration stopWait;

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
    this(vectorService, childPages, lanes, loader, executor, pageWait, STOP_WAIT);
  }

  ChildChunkAccessRefresh(
      Supplier<VectorIndexService> vectorService,
      ChildPages childPages,
      Lanes lanes,
      EntityLoader loader,
      Executor executor,
      Duration pageWait,
      Duration stopWait) {
    this.vectorService = vectorService;
    this.childPages = childPages;
    this.lanes = lanes;
    this.loader = loader;
    this.executor = executor;
    this.pageWait = pageWait;
    this.stopWait = stopWait;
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
    return changes(change, ACCESS_FIELDS::contains);
  }

  /**
   * Whether {@code change} touches the tags of one of a table's columns ({@code
   * columns.<name>.tags}), which the test cases on that column inherit. A column whose type changes
   * is recorded as deleted and added again under {@code columns} (or {@code columns.<parent>} for a
   * nested one) without a tags change of its own, and a dropped column as deleted; both change the
   * tags its test cases inherit, so an added or deleted column counts too.
   */
  public static boolean changesColumnTags(ChangeDescription change) {
    return change != null
        && (anyName(change.getFieldsAdded(), ChildChunkAccessRefresh::isColumnField)
            || anyName(change.getFieldsDeleted(), ChildChunkAccessRefresh::isColumnField)
            || anyName(change.getFieldsUpdated(), ChildChunkAccessRefresh::isColumnTagsField));
  }

  private static boolean isColumnField(String name) {
    return Entity.FIELD_COLUMNS.equals(name) || name.startsWith(Entity.FIELD_COLUMNS + ".");
  }

  private static boolean isColumnTagsField(String name) {
    return name.startsWith(Entity.FIELD_COLUMNS + ".") && name.endsWith("." + Entity.FIELD_TAGS);
  }

  private static boolean anyName(List<FieldChange> fields, Predicate<String> test) {
    return listOrEmpty(fields).stream()
        .map(FieldChange::getName)
        .anyMatch(name -> name != null && test.test(name));
  }

  /**
   * Whether {@code change} touches the reviewers, which a test suite's test cases and the glossary
   * terms below a glossary or term inherit.
   */
  public static boolean changesReviewers(ChangeDescription change) {
    return changes(change, Entity.FIELD_REVIEWERS::equals);
  }

  private static boolean changes(ChangeDescription change, Predicate<String> field) {
    return change != null
        && Stream.of(change.getFieldsAdded(), change.getFieldsUpdated(), change.getFieldsDeleted())
            .flatMap(fields -> listOrEmpty(fields).stream())
            .map(FieldChange::getName)
            .anyMatch(name -> name != null && field.test(name));
  }

  /**
   * Queues the refresh. One the queue has no room for goes to the search retry queue instead, so
   * the parent's write never waits for it or fails because of it. An error of the executor, such as
   * a refresh thread that cannot be started, is reported as a failure and thrown on.
   */
  public void schedule(Refresh refresh) {
    if (vectorService.get() != null && !refresh.isEmpty()) {
      final ScheduledRefresh scheduled = new ScheduledRefresh(refresh);
      try {
        executeOrRequeue(scheduled);
      } catch (Error e) {
        if (scheduled.take()) {
          reportFailedBestEffort(refresh, e);
        }
        throw e;
      }
    } else {
      refresh.completed().run();
    }
  }

  private void executeOrRequeue(final ScheduledRefresh scheduled) {
    try {
      executor.execute(scheduled);
    } catch (RejectedExecutionException full) {
      LOG.warn(
          "Not refreshing the chunk access fields of {} now: the queue of {} changes is full or "
              + "stopped; it goes to the search retry queue",
          scheduled.refresh().subject(),
          MAX_QUEUED_PARENTS);
      scheduled.requeueUnlessTaken(
          executor instanceof ExecutorService service && service.isShutdown()
              ? STOPPED
              : QUEUE_FULL);
    }
  }

  /**
   * Stops the refresh thread at a server stop. The changes still queued, and the one in progress,
   * which the interrupt ends at its next page, go to the search retry queue, whose replay schedules
   * them again on the next server; a change carried part way is rewritten again, which the
   * fingerprint check makes cheap. The one in progress reaches the retry queue on the refresh
   * thread, so this waits up to {@link #STOP_WAIT} for that thread to finish, which keeps the
   * database open for it. A thread still running after that is logged and left: its change is queued
   * if it ends later and the database is still open. Otherwise a replayed change stays on its retry
   * row, whose claim goes stale and is replayed, and any other change is lost.
   */
  public void close() {
    if (executor instanceof ExecutorService service) {
      service.shutdownNow().stream()
          .filter(ScheduledRefresh.class::isInstance)
          .map(ScheduledRefresh.class::cast)
          .forEach(queued -> queued.requeueUnlessTaken(STOPPED));
      awaitRefreshThread(service);
    }
  }

  private void awaitRefreshThread(ExecutorService service) {
    try {
      if (!service.awaitTermination(stopWait.toMillis(), TimeUnit.MILLISECONDS)) {
        LOG.warn(
            "The chunk access refresh thread did not end within {}; the change in progress may not "
                + "reach the search retry queue",
            stopWait);
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  /**
   * A queued change, kept so that one still queued at a stop can go to the retry queue. Whoever
   * takes it reports it: the refresh thread, a stop, or a schedule whose executor threw, which may
   * still have kept the change.
   */
  private final class ScheduledRefresh implements Runnable {
    private final Refresh refresh;
    private final AtomicBoolean taken = new AtomicBoolean();

    ScheduledRefresh(Refresh refresh) {
      this.refresh = refresh;
    }

    Refresh refresh() {
      return refresh;
    }

    boolean take() {
      return taken.compareAndSet(false, true);
    }

    void requeueUnlessTaken(final String reason) {
      if (take()) {
        requeue(refresh, reason);
      }
    }

    @Override
    public void run() {
      if (take()) {
        refreshOrReportFailed(refresh);
      }
    }
  }

  // An error ends the task wherever it was thrown, also while another failure was handled, but a
  // claim counting this refresh must still hear that it ended.
  private void refreshOrReportFailed(final Refresh refresh) {
    try {
      refreshOrRequeue(refresh);
    } catch (Error e) {
      reportFailedBestEffort(refresh, e);
      throw e;
    }
  }

  /**
   * Whatever ends a change early, an interrupt or anything the refresh did not expect to throw, puts
   * it on the search retry queue instead of losing it with the task.
   */
  private void refreshOrRequeue(Refresh refresh) {
    try {
      refresh(refresh);
    } catch (RefreshInterrupted e) {
      LOG.warn(
          "The chunk access refresh of {} was stopped; it goes to the search retry queue",
          refresh.subject());
      requeueWhileInterrupted(refresh);
    } catch (RuntimeException e) {
      LOG.warn(
          "The chunk access refresh of {} failed; it goes to the search retry queue: {}",
          refresh.subject(),
          e.getMessage(),
          e);
      requeue(refresh, FAILED);
    }
  }

  private static void reportFailedBestEffort(Refresh refresh, Error cause) {
    try {
      requeue(refresh, FAILED);
    } catch (Throwable reportFailure) {
      cause.addSuppressed(reportFailure);
    }
  }

  // The retry queue writes to the database, which an interrupted thread may be refused.
  private static void requeueWhileInterrupted(Refresh refresh) {
    boolean interrupted = Thread.interrupted();
    try {
      requeue(refresh, STOPPED);
    } finally {
      if (interrupted) {
        Thread.currentThread().interrupt();
      }
    }
  }

  /**
   * Stops at an interrupt: the queued lane parts still run, the pages not yet listed do not. The
   * children a {@link Listing} names below an entity are listed right after that entity's page, so
   * nothing but the current page is held, and one scroll is open at a time.
   */
  void refresh(Refresh refresh) {
    final List<EntityReference> entities = refresh.entities();
    for (int start = 0; start < entities.size(); start += PAGE_SIZE) {
      refreshPage(entities.subList(start, Math.min(start + PAGE_SIZE, entities.size())));
    }
    boolean everyChildListed = true;
    for (Children parent : refresh.children()) {
      everyChildListed &= listAndRefresh(subjectOf(parent), () -> listChildren(parent));
    }
    for (Listing listing : refresh.listings()) {
      everyChildListed &=
          listAndRefresh(
              listing.subject(),
              () -> listing.pages().forEachPage(PAGE_SIZE, page -> refreshListed(page, listing)));
    }
    for (HeldName heldName : refresh.heldNames()) {
      everyChildListed &=
          listAndRefresh(
              heldName.value(),
              () -> childPages.forEachHolderPage(heldName, PAGE_SIZE, this::refreshPage));
    }
    if (everyChildListed) {
      refresh.completed().run();
    } else {
      requeue(refresh, LISTING_FAILED);
    }
  }

  private void listChildren(Children parent) {
    childPages.forEachPage(parent, PAGE_SIZE, this::refreshPage);
  }

  // A listing failure below one entity throws, ending the listing, whose change is then requeued.
  private void refreshListed(List<EntityReference> page, Listing listing) {
    refreshPage(page);
    page.forEach(entity -> listing.below().apply(entity).forEach(this::listChildren));
  }

  private static String subjectOf(Children parent) {
    return parent.parentId() + " in " + parent.indices();
  }

  private boolean listAndRefresh(String subject, Runnable listing) {
    boolean listed = true;
    try {
      listing.run();
    } catch (RefreshInterrupted e) {
      throw e;
    } catch (RuntimeException e) {
      LOG.warn(
          "Could not list the entities of {}; the change goes to the search retry queue: {}",
          subject,
          e.getMessage());
      listed = false;
    }
    return listed;
  }

  private static void requeue(Refresh refresh, String reason) {
    final Runnable handBack = NOT_RUN.contains(reason) ? refresh.released() : refresh.requeue();
    try {
      handBack.run();
    } catch (RuntimeException e) {
      LOG.warn(
          "Could not queue a retry of the chunk access refresh of {}: {}",
          refresh.subject(),
          e.getMessage());
    }
    // Counted last: an error while counting must not keep the change from being handed back.
    Metrics.counter(MISSED_METRIC, "reason", reason).increment();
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
   * Each pass reads the chunk headers before the entities, so a write that lands between the two
   * reads is either in the entity read or makes chunk 0's version condition fail. An entity whose
   * chunk 0 another writer changed after it was read has that header's access fingerprint cleared,
   * since its other chunks may hold this pass's values, and is read again and written in full. One
   * that keeps changing throws, and its caller's retry reads it later; its cleared header makes
   * that retry, or any later write of the entity, rewrite every chunk. This holds for the rewrite's
   * own reads. A full chunk write that reads its entity before its header, off this entity's lane
   * (another server's lanes, the reindex), keeps that window for its own write.
   */
  static void rewriteFromDatabase(
      VectorIndexService service, EntityLoader loader, String entityType, List<UUID> ids) {
    List<UUID> pending = ids;
    for (int attempt = 0; attempt < REWRITE_ATTEMPTS && !pending.isEmpty(); attempt++) {
      pending =
          service
              .refreshChunkAccess(pending, toRead -> loader.load(entityType, toRead))
              .changedMeanwhile();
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
