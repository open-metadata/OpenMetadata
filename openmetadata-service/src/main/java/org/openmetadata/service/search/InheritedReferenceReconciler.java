/*
 *  Copyright 2026 Collate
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

import io.micrometer.core.instrument.Metrics;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;

/**
 * Runs the reconcile of {@link InheritedReferenceListPropagation} off the request thread. A change
 * of a service or a database reaches every descendant a page at a time, which on a large catalog is
 * minutes of catalog reads and search round trips; the parent's update returns once the change is
 * queued here.
 *
 * <p>The changes run one at a time, in the order they were queued, on one daemon thread with room
 * for {@value #MAX_QUEUED_CHANGES} changes. Each page reads its descendants from the database when
 * it runs, so it writes their values as of that read, and its script leaves a document whose own
 * {@code updatedAt} is newer alone. An ancestor change that commits between a page's read and its
 * write queues its own reconcile behind this one on the same server, which rewrites those
 * descendants from a later read. That holds for a change at every level that can hold an owner or a
 * domain for its children, such as a table, an API collection or a spreadsheet, as it does for a
 * service. A change that leaves the entity's {@code updatedAt}, such as a domain move, is queued
 * for the entity's own document too (see {@link Parent}). Across servers nothing orders the pages:
 * a page of another server that read the descendants before a nearer ancestor's change and writes
 * after this server's reconcile of that change leaves the farther ancestor's value on those
 * documents until the next change of either or a reindex, and nothing counts or retries it. A
 * follow-up will stamp each document with the catalog read behind it, so that an older page skips
 * it.
 *
 * <p>A slot holds one change, which may cover many parents of one type: the parents of a domain
 * move chunk, or those a {@link #batch} collected from a bulk write. A single change whose parent
 * has no descendant to write, such as a table without test suites or test cases, takes no slot,
 * unless it carries an id to write its own document and columns.
 * Neither changes the order above: a change is still queued after its parents' commit, and reads
 * their descendants when it runs.
 *
 * <p>A change runs its parents one after the other. A change that cannot be queued goes to the
 * search retry queue through each parent's {@code requeue}; one whose reconcile fails at any page,
 * or that a server stop ends, goes there for the parent in progress and those after it, not for
 * the parents it finished. Each parent sent there is counted in {@value #MISSED_METRIC}. The retry
 * worker replays each parent's propagation, which queues the reconcile again from the first page;
 * pages that already hold the values are no-ops. A replayed parent goes back to the retry row it
 * was replayed from instead (see {@link ReplayClaim}), and a parent that finishes is reported to
 * it; that row stays claimed until its reconcile and every chunk refresh of the replay have
 * reported. A failed nested chunk refresh counts against the replay's retry budget, even if it
 * reports after the reconcile has ended; one that was not run, because its queue was full or the
 * server stopped, does not.
 */
@Slf4j
final class InheritedReferenceReconciler {
  static final int MAX_QUEUED_CHANGES = 1_000;
  static final Duration STOP_WAIT = Duration.ofSeconds(30);
  static final String MISSED_METRIC = "search.propagation.reconcile.missed";
  static final String REQUEUE_REASON =
      "reconcileInheritedReferences: the reconcile of the descendants did not finish";
  static final String QUEUE_FULL = "queue_full";
  static final String FAILED = "failed";
  static final String STOPPED = "stopped";
  private static final Runnable NOTHING_TO_REPORT = () -> {};

  /**
   * The search retry row a replayed change was read from. The row stays claimed until the
   * reconcile the replay queued and every chunk refresh of the replay have reported: {@link
   * #finished} and {@link #missed} report the reconcile, and each chunk refresh reports to the
   * {@link ChunkRefreshReport} that {@link #chunkRefresh} counts for it before it is scheduled.
   */
  interface ReplayClaim {
    void finished();

    void missed(String reason);

    ChunkRefreshReport chunkRefresh();
  }

  /**
   * Where one chunk refresh reports how it ended: {@code completed} once every child was listed,
   * {@code failed} when it could not be carried, {@code released} when it was not run because its
   * queue was full or the server stopped.
   */
  record ChunkRefreshReport(Runnable completed, Runnable failed, Runnable released) {}

  /**
   * One parent of a change, by name, and how to put its change on the search retry queue. The
   * {@code requeue} it is built with holds what the retry needs, such as the parent's reference and
   * change, rather than the parent entity, since a queued change keeps it until it runs.
   *
   * <p>The {@code id} is set for a parent whose own document the change also writes: an asset that
   * a move re-homed, a reconciled entity replayed from the retry queue, or a table whose owner or
   * domain change did not write its column documents. A move changes the asset's relationships and its search document but leaves
   * its {@code updatedAt}, so a page of an ancestor that read the asset before the move would write
   * the earlier value over it; the change writes the asset again from a read after that page, with
   * the other parents' own documents of the change, a page of them at a time, before it walks any
   * parent's descendants.
   *
   * <p>{@code finished} runs once the parent's descendants are written; a parent that does not
   * finish reports {@code missed} instead. {@code chunkRefresh} gives where a chunk refresh of the
   * change reports: a replayed parent's claim, which counts it until it reports, or, for another
   * parent, the search retry queue when it failed or was not run.
   */
  record Parent(
      String fqn,
      UUID id,
      Runnable finished,
      Consumer<String> missed,
      Supplier<ChunkRefreshReport> chunkRefresh) {
    Parent {
      Objects.requireNonNull(fqn, "fqn");
      Objects.requireNonNull(finished, "finished");
      Objects.requireNonNull(missed, "missed");
      Objects.requireNonNull(chunkRefresh, "chunkRefresh");
    }

    Parent(final String fqn, final UUID id, final Runnable requeue) {
      this(fqn, id, NOTHING_TO_REPORT, missedBy(requeue), requeuedBy(requeue));
    }

    /** A parent whose descendants only are written. */
    Parent(final String fqn, final Runnable requeue) {
      this(fqn, null, requeue);
    }

    /** A parent replayed from the search retry queue, which reports to the row it came from. */
    static Parent replayed(final String fqn, final ReplayClaim claim) {
      return replayed(fqn, null, claim);
    }

    /** As above, writing its own document too when it has an {@code id}. */
    static Parent replayed(final String fqn, final UUID id, final ReplayClaim claim) {
      return new Parent(fqn, id, claim::finished, claim::missed, claim::chunkRefresh);
    }

    boolean writesItself() {
      return id != null;
    }

    private static Consumer<String> missedBy(final Runnable requeue) {
      Objects.requireNonNull(requeue, "requeue");
      return reason -> requeue.run();
    }

    private static Supplier<ChunkRefreshReport> requeuedBy(final Runnable requeue) {
      Objects.requireNonNull(requeue, "requeue");
      final ChunkRefreshReport report = new ChunkRefreshReport(NOTHING_TO_REPORT, requeue, requeue);
      return () -> report;
    }
  }

  /**
   * A change of one or more parents of one type: the {@code fields} of the descendants of each of
   * {@code parents}, leaving the {@code skipped} child aliases alone. Its components are checked
   * where it is built, so merging the changes of a batch cannot fail on them.
   */
  record Reconcile(
      String parentType,
      List<Parent> parents,
      Set<String> fields,
      Set<String> skipped,
      boolean ownDocumentsOnly) {
    Reconcile {
      Objects.requireNonNull(parentType, "parentType");
      parents = List.copyOf(parents);
      fields = Set.copyOf(fields);
      skipped = Set.copyOf(skipped);
    }

    /** The change of the parents, to write their descendants and, for some, their own document. */
    Reconcile(
        final String parentType,
        final List<Parent> parents,
        final Set<String> fields,
        final Set<String> skipped) {
      this(parentType, parents, fields, skipped, false);
    }

    /** The change of one parent, or of none when it has no name. */
    Reconcile(
        final String parentType,
        final String parentFqn,
        final Set<String> fields,
        final Set<String> skipped,
        final Runnable requeue) {
      this(
          parentType,
          Stream.ofNullable(parentFqn).map(fqn -> new Parent(fqn, requeue)).toList(),
          fields,
          skipped);
    }

    List<String> parentFqns() {
      return parents.stream().map(Parent::fqn).toList();
    }

    /** Where a chunk refresh of the change reports: to each of its parents. */
    ChunkRefreshReport chunkRefresh() {
      final List<Map.Entry<Parent, ChunkRefreshReport>> reports =
          parents.stream().map(parent -> Map.entry(parent, parent.chunkRefresh().get())).toList();
      return new ChunkRefreshReport(
          () -> reportEach(reports, ChunkRefreshReport::completed),
          () -> reportEach(reports, ChunkRefreshReport::failed),
          () -> reportEach(reports, ChunkRefreshReport::released));
    }

    private static void reportEach(
        final List<Map.Entry<Parent, ChunkRefreshReport>> reports,
        final Function<ChunkRefreshReport, Runnable> outcome) {
      reports.forEach(report -> requeueOne(report.getKey(), outcome.apply(report.getValue())));
    }

    private Reconcile withParents(final List<Parent> others) {
      return new Reconcile(parentType, others, fields, skipped, ownDocumentsOnly);
    }

    // The parents that write themselves, to have only their own documents written, together.
    private Reconcile ownDocuments() {
      return new Reconcile(
          parentType,
          parents.stream().filter(Parent::writesItself).toList(),
          fields,
          skipped,
          true);
    }

    String describe() {
      return parents.size() == 1
          ? parents.getFirst().fqn()
          : parents.size() + " " + parentType + " parents";
    }
  }

  @FunctionalInterface
  interface Work {
    void run(Reconcile reconcile) throws IOException;
  }

  private final Work work;
  private final Executor executor;
  private final Duration stopWait;
  // The change on the reconcile thread, which a stop that outlasts its wait requeues.
  private final AtomicReference<Running> running = new AtomicReference<>();

  // The changes held back by a batch running on this thread, with the reconciler each was given to.
  private static final ThreadLocal<List<Batched>> BATCH = new ThreadLocal<>();

  private record Batched(InheritedReferenceReconciler reconciler, Reconcile reconcile) {}

  InheritedReferenceReconciler(final Work work, final Executor executor, final Duration stopWait) {
    this.work = work;
    this.executor = executor;
    this.stopWait = stopWait;
  }

  static InheritedReferenceReconciler forServer(final Work work) {
    final ThreadPoolExecutor executor =
        new ThreadPoolExecutor(
            1,
            1,
            0L,
            TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(MAX_QUEUED_CHANGES),
            Thread.ofPlatform().name("inherited-reference-reconcile").daemon().factory());
    return new InheritedReferenceReconciler(work, executor, STOP_WAIT);
  }

  /**
   * Queues the reconcile; one the queue has no room for goes to the search retry queue. Inside a
   * {@link #batch} on this thread it joins the batch instead.
   */
  void schedule(final Reconcile reconcile) {
    schedule(reconcile, () -> true);
  }

  /**
   * As above, but outside a batch only when {@code hasDescendants} finds a descendant to write, so
   * a change with nothing to write takes no slot. Inside a batch the change is not checked: the
   * merged change's own first listing is that check, and it runs on the reconcile thread.
   *
   * @return whether the change was taken, so that each of its parents will be reported as finished
   *     or requeued; false when it had nothing to write
   */
  boolean schedule(final Reconcile reconcile, final BooleanSupplier hasDescendants) {
    final List<Batched> batch = BATCH.get();
    final boolean taken = batch != null || hasDescendants.getAsBoolean();
    if (batch != null) {
      batch.add(new Batched(this, reconcile));
    } else if (taken) {
      queue(reconcile);
    }
    return taken;
  }

  /**
   * Runs {@code body} and holds back the changes it schedules on this thread, then queues them as
   * one change per parent type, fields and skipped aliases, in the order each first appeared. A
   * bulk write of many parents then takes a few slots, not one per parent. A batch inside a batch
   * joins the outer one.
   */
  static void batch(final Runnable body) {
    if (BATCH.get() != null) {
      body.run();
    } else {
      collectAndQueue(body);
    }
  }

  private static void collectAndQueue(final Runnable body) {
    final List<Batched> collected = new ArrayList<>();
    BATCH.set(collected);
    try {
      body.run();
    } finally {
      BATCH.remove();
      queueMerged(collected);
    }
  }

  private static void queueMerged(final List<Batched> collected) {
    byReconciler(collected)
        .forEach((reconciler, reconciles) -> merged(reconciles).forEach(reconciler::queue));
  }

  private static Map<InheritedReferenceReconciler, List<Reconcile>> byReconciler(
      final List<Batched> collected) {
    return collected.stream()
        .collect(
            Collectors.groupingBy(
                Batched::reconciler,
                LinkedHashMap::new,
                Collectors.mapping(Batched::reconcile, Collectors.toList())));
  }

  private static List<Reconcile> merged(final List<Reconcile> reconciles) {
    final Map<List<Object>, List<Reconcile>> groups = new LinkedHashMap<>();
    for (final Reconcile reconcile : reconciles) {
      groups
          .computeIfAbsent(
              List.of(reconcile.parentType(), reconcile.fields(), reconcile.skipped()),
              key -> new ArrayList<>())
          .add(reconcile);
    }
    return groups.values().stream().map(InheritedReferenceReconciler::merge).toList();
  }

  // A parent named twice is reconciled and requeued once, with the change that named it first,
  // unless only a later change writes the parent itself: that one is kept.
  private static Reconcile merge(final List<Reconcile> group) {
    final Reconcile first = group.getFirst();
    return group.size() == 1
        ? first
        : first.withParents(
            List.copyOf(
                group.stream()
                    .flatMap(reconcile -> reconcile.parents().stream())
                    .collect(
                        Collectors.toMap(
                            Parent::fqn,
                            parent -> parent,
                            (kept, other) ->
                                !kept.writesItself() && other.writesItself() ? other : kept,
                            LinkedHashMap::new))
                    .values()));
  }

  private void queue(final Reconcile reconcile) {
    try {
      executor.execute(new Scheduled(reconcile));
    } catch (RejectedExecutionException full) {
      final boolean stopped = isStopped();
      LOG.warn(
          "Not reconciling the descendants of {} now: the queue of {} changes is {}; "
              + "it goes to the search retry queue",
          reconcile.describe(),
          MAX_QUEUED_CHANGES,
          stopped ? STOPPED : "full");
      requeue(reconcile, stopped ? STOPPED : QUEUE_FULL);
    }
  }

  private boolean isStopped() {
    return executor instanceof ExecutorService service && service.isShutdown();
  }

  /**
   * Stops the thread at a server stop. The changes still queued go to the search retry queue; the
   * one in progress stops at its next page and goes there too, on its own thread, which this waits
   * up to {@link #STOP_WAIT} for. A page that outlasts the wait, such as one blocked in a search
   * request, does not see the stop: its change is then sent there from here, from the parent in
   * progress on.
   */
  void close() {
    if (executor instanceof ExecutorService service) {
      service.shutdownNow().stream()
          .filter(Scheduled.class::isInstance)
          .map(Scheduled.class::cast)
          .forEach(queued -> requeue(queued.reconcile(), STOPPED));
      if (!awaitStop(service)) {
        requeueRunning();
      }
    }
  }

  private boolean awaitStop(final ExecutorService service) {
    boolean ended = false;
    try {
      ended = service.awaitTermination(stopWait.toMillis(), TimeUnit.MILLISECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
    return ended;
  }

  private void requeueRunning() {
    final Running run = running.get();
    if (run != null && run.takeOver()) {
      LOG.warn(
          "The inherited reference reconcile did not end within {}; the change in progress goes to "
              + "the search retry queue",
          stopWait);
      requeue(run.unfinished(), STOPPED);
    }
  }

  /**
   * A change on the reconcile thread: how many of its parents finished, and whether it was already
   * sent to the retry queue, by the thread or by a stop, so that it is sent once.
   */
  private static final class Running {
    private final Reconcile reconcile;
    private final AtomicInteger finished = new AtomicInteger();
    private final AtomicBoolean handedOver = new AtomicBoolean();

    Running(final Reconcile reconcile) {
      this.reconcile = reconcile;
    }

    void finish(final Parent parent) {
      finished.incrementAndGet();
      reportFinished(parent);
    }

    boolean takeOver() {
      return handedOver.compareAndSet(false, true);
    }

    Reconcile unfinished() {
      final List<Parent> parents = reconcile.parents();
      return reconcile.withParents(parents.subList(finished.get(), parents.size()));
    }
  }

  private final class Scheduled implements Runnable {
    private final Reconcile reconcile;

    Scheduled(final Reconcile reconcile) {
      this.reconcile = reconcile;
    }

    Reconcile reconcile() {
      return reconcile;
    }

    @Override
    public void run() {
      runOrRequeue(reconcile);
    }
  }

  // The own documents of the parents that write themselves first, in pages, so that a move of many
  // assets does not take a request and a refresh of the index for each; a failure there requeues
  // every parent. The descendants of one parent at a time, so that a failure or a stop sends to the
  // retry queue only the parent in progress and those after it. The requeue is in the finally so
  // that an Error, which is not caught here, does not drop the change either.
  private void runOrRequeue(final Reconcile reconcile) {
    final Running run = new Running(reconcile);
    running.set(run);
    boolean ended = false;
    try {
      writeOwnDocumentsThenDescendants(run);
      ended = true;
    } catch (IOException | RuntimeException e) {
      LOG.warn(
          "The reconcile of the descendants of {} did not finish; it goes to the search retry "
              + "queue: {}",
          run.unfinished().describe(),
          e.getMessage(),
          e);
    } finally {
      running.compareAndSet(run, null);
      if (!ended && run.takeOver()) {
        requeue(
            run.unfinished(),
            Thread.currentThread().isInterrupted() || isStopped() ? STOPPED : FAILED);
      }
    }
  }

  private void writeOwnDocumentsThenDescendants(final Running run) throws IOException {
    final Reconcile own = run.reconcile.ownDocuments();
    if (!own.parents().isEmpty()) {
      work.run(own);
    }
    for (final Parent parent : run.reconcile.parents()) {
      work.run(run.reconcile.withParents(List.of(parent)));
      run.finish(parent);
    }
  }

  // A report that fails leaves its retry row claimed, which the retry worker takes up again once
  // the claim goes stale, so the failure is logged and the change goes on.
  private static void reportFinished(final Parent parent) {
    try {
      parent.finished().run();
    } catch (RuntimeException e) {
      LOG.warn(
          "Could not report the finished reconcile of the descendants of {}: {}",
          parent.fqn(),
          e.getMessage());
    }
  }

  // The retry queue writes to the database, which an interrupted thread may be refused.
  private static void requeue(final Reconcile reconcile, final String reason) {
    Metrics.counter(MISSED_METRIC, "reason", reason).increment(reconcile.parents().size());
    final boolean interrupted = Thread.interrupted();
    try {
      reconcile
          .parents()
          .forEach(parent -> requeueOne(parent, () -> parent.missed().accept(reason)));
    } finally {
      if (interrupted) {
        Thread.currentThread().interrupt();
      }
    }
  }

  private static void requeueOne(final Parent parent, final Runnable callback) {
    try {
      callback.run();
    } catch (RuntimeException e) {
      LOG.warn(
          "Could not queue a retry of the reconcile of the descendants of {}: {}",
          parent.fqn(),
          e.getMessage());
    }
  }
}
