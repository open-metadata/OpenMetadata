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
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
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
 * <p>A change that cannot be queued, whose reconcile fails at any page, or that a server stop ends
 * goes to the search retry queue through its {@code requeue}, and is counted in {@value
 * #MISSED_METRIC}. The retry worker replays the parent's propagation, which queues the reconcile
 * again from the first page; pages that already hold the values are no-ops.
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
   * One parent's change: the {@code fields} of the descendants of {@code parentFqn}, leaving the
   * {@code skipped} child aliases alone. {@code requeue} puts the change on the search retry queue.
   */
  record Reconcile(
      String parentType,
      String parentFqn,
      Set<String> fields,
      Set<String> skipped,
      Runnable requeue) {}

  @FunctionalInterface
  interface Work {
    void run(Reconcile reconcile) throws IOException;
  }

  private final Work work;
  private final Executor executor;
  private final Duration stopWait;

  InheritedReferenceReconciler(Work work, Executor executor, Duration stopWait) {
    this.work = work;
    this.executor = executor;
    this.stopWait = stopWait;
  }

  static InheritedReferenceReconciler forServer(Work work) {
    ThreadPoolExecutor executor =
        new ThreadPoolExecutor(
            1,
            1,
            0L,
            TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(MAX_QUEUED_CHANGES),
            Thread.ofPlatform().name("inherited-reference-reconcile").daemon().factory());
    return new InheritedReferenceReconciler(work, executor, STOP_WAIT);
  }

  /** Queues the reconcile; one the queue has no room for goes to the search retry queue. */
  void schedule(Reconcile reconcile) {
    try {
      executor.execute(new Scheduled(reconcile));
    } catch (RejectedExecutionException full) {
      LOG.warn(
          "Not reconciling the descendants of {} now: the queue of {} changes is full or stopped; "
              + "it goes to the search retry queue",
          reconcile.parentFqn(),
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

    Scheduled(Reconcile reconcile) {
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

  private void runOrRequeue(Reconcile reconcile) {
    try {
      work.run(reconcile);
    } catch (IOException | RuntimeException e) {
      boolean stopped = Thread.currentThread().isInterrupted();
      LOG.warn(
          "The reconcile of the descendants of {} did not finish; it goes to the search retry "
              + "queue: {}",
          reconcile.parentFqn(),
          e.getMessage(),
          e);
      requeue(reconcile, stopped ? STOPPED : FAILED);
    }
  }

  // The retry queue writes to the database, which an interrupted thread may be refused.
  private static void requeue(Reconcile reconcile, String reason) {
    Metrics.counter(MISSED_METRIC, "reason", reason).increment();
    boolean interrupted = Thread.interrupted();
    try {
      reconcile.requeue().run();
    } catch (RuntimeException e) {
      LOG.warn(
          "Could not queue a retry of the reconcile of the descendants of {}: {}",
          reconcile.parentFqn(),
          e.getMessage());
    } finally {
      if (interrupted) {
        Thread.currentThread().interrupt();
      }
    }
  }
}
