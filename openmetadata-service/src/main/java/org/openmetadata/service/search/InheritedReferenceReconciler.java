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
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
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
 * service. A change of a nearer ancestor handled by another server keeps that window until that
 * server's reconcile writes, which it does after its own commit.
 *
 * <p>A slot holds one change, which may cover many parents of one type: the parents of a domain
 * move chunk, or those a {@link #batch} collected from a bulk write. A single change whose parent
 * has no descendant to write, such as a table without test suites or test cases, takes no slot.
 * Neither changes the order above: a change is still queued after its parents' commit, and reads
 * their descendants when it runs.
 *
 * <p>A change that cannot be queued, whose reconcile fails at any page, or that a server stop ends
 * goes to the search retry queue through its {@code requeue}, and is counted in {@value
 * #MISSED_METRIC} once per parent. The retry worker replays each parent's propagation, which
 * queues the reconcile again from the first page; pages that already hold the values are no-ops.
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

  /**
   * A change of one or more parents of one type: the {@code fields} of the descendants of each of
   * {@code parentFqns}, leaving the {@code skipped} child aliases alone. {@code requeue} puts the
   * change of every one of those parents on the search retry queue.
   */
  record Reconcile(
      String parentType,
      List<String> parentFqns,
      Set<String> fields,
      Set<String> skipped,
      Runnable requeue) {

    Reconcile(
        final String parentType,
        final String parentFqn,
        final Set<String> fields,
        final Set<String> skipped,
        final Runnable requeue) {
      this(parentType, Stream.ofNullable(parentFqn).toList(), fields, skipped, requeue);
    }

    String describe() {
      return parentFqns.size() == 1
          ? parentFqns.getFirst()
          : parentFqns.size() + " " + parentType + " parents";
    }
  }

  @FunctionalInterface
  interface Work {
    void run(Reconcile reconcile) throws IOException;
  }

  private final Work work;
  private final Executor executor;
  private final Duration stopWait;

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
   */
  void schedule(final Reconcile reconcile, final BooleanSupplier hasDescendants) {
    final List<Batched> batch = BATCH.get();
    if (batch != null) {
      batch.add(new Batched(this, reconcile));
    } else if (hasDescendants.getAsBoolean()) {
      queue(reconcile);
    }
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

  private static Reconcile merge(final List<Reconcile> group) {
    final Reconcile first = group.getFirst();
    return group.size() == 1
        ? first
        : new Reconcile(
            first.parentType(),
            group.stream()
                .flatMap(reconcile -> reconcile.parentFqns().stream())
                .distinct()
                .toList(),
            first.fields(),
            first.skipped(),
            () -> group.forEach(InheritedReferenceReconciler::requeueOne));
  }

  private void queue(final Reconcile reconcile) {
    try {
      executor.execute(new Scheduled(reconcile));
    } catch (RejectedExecutionException full) {
      LOG.warn(
          "Not reconciling the descendants of {} now: the queue of {} changes is full or stopped; "
              + "it goes to the search retry queue",
          reconcile.describe(),
          MAX_QUEUED_CHANGES);
      requeue(reconcile, QUEUE_FULL);
    }
  }

  /**
   * Stops the thread at a server stop. The changes still queued go to the search retry queue; the
   * one in progress stops at its next page and goes there too, on its own thread, which this waits
   * up to {@link #STOP_WAIT} for.
   */
  void close() {
    if (executor instanceof ExecutorService service) {
      service.shutdownNow().stream()
          .filter(Scheduled.class::isInstance)
          .map(Scheduled.class::cast)
          .forEach(queued -> requeue(queued.reconcile(), STOPPED));
      try {
        if (!service.awaitTermination(stopWait.toMillis(), TimeUnit.MILLISECONDS)) {
          LOG.warn(
              "The inherited reference reconcile did not end within {}; the change in progress may "
                  + "not reach the search retry queue",
              stopWait);
        }
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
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

  private void runOrRequeue(final Reconcile reconcile) {
    try {
      work.run(reconcile);
    } catch (IOException | RuntimeException e) {
      final boolean stopped = Thread.currentThread().isInterrupted();
      LOG.warn(
          "The reconcile of the descendants of {} did not finish; it goes to the search retry "
              + "queue: {}",
          reconcile.describe(),
          e.getMessage(),
          e);
      requeue(reconcile, stopped ? STOPPED : FAILED);
    }
  }

  // The retry queue writes to the database, which an interrupted thread may be refused.
  private static void requeue(final Reconcile reconcile, final String reason) {
    Metrics.counter(MISSED_METRIC, "reason", reason)
        .increment(Math.max(1, reconcile.parentFqns().size()));
    final boolean interrupted = Thread.interrupted();
    try {
      requeueOne(reconcile);
    } finally {
      if (interrupted) {
        Thread.currentThread().interrupt();
      }
    }
  }

  private static void requeueOne(final Reconcile reconcile) {
    try {
      reconcile.requeue().run();
    } catch (RuntimeException e) {
      LOG.warn(
          "Could not queue a retry of the reconcile of the descendants of {}: {}",
          reconcile.describe(),
          e.getMessage());
    }
  }
}
