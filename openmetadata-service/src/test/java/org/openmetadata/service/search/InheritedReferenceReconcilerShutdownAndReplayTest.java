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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.Test;
import org.openmetadata.service.Entity;
import org.openmetadata.service.search.InheritedReferenceReconciler.Parent;
import org.openmetadata.service.search.InheritedReferenceReconciler.Reconcile;

@Slf4j
class InheritedReferenceReconcilerShutdownAndReplayTest
    extends InheritedReferenceReconcilerTestFixture {
  private static final long STOP_WAIT_MILLIS = 100;

  @Test
  void aStopRequeuesTheQueuedChangesAndTheOneInProgress() throws Exception {
    final CountDownLatch started = new CountDownLatch(1);
    final ThreadPoolExecutor executor = newExecutor();
    final InheritedReferenceReconciler reconciler =
        new InheritedReferenceReconciler(
            reconcile -> {
              started.countDown();
              awaitOrStop(new CountDownLatch(1));
            },
            executor,
            Duration.ofSeconds(10));
    reconciler.schedule(change("svc.db"));
    reconciler.schedule(change("svc.other"));
    assertTrue(started.await(10, TimeUnit.SECONDS));

    reconciler.close();

    assertEquals(2, requeued.get());
    assertEquals(2.0, missed(InheritedReferenceReconciler.STOPPED));
  }

  @Test
  void aStopDefersWorkWhoseClientClearsTheInterrupt() throws Exception {
    final CountDownLatch started = new CountDownLatch(1);
    final InheritedReferenceReconciler reconciler =
        InheritedReferenceReconciler.forServer(
            reconcile -> {
              started.countDown();
              try {
                new CountDownLatch(1).await();
              } catch (InterruptedException interrupted) {
                throw new IOException("the request was interrupted", interrupted);
              }
            });
    try {
      reconciler.schedule(change("svc.db"));
      assertTrue(started.await(10, TimeUnit.SECONDS));
    } finally {
      reconciler.close();
    }
    assertEquals(1, requeued.get());
    assertEquals(1.0, missed(InheritedReferenceReconciler.STOPPED));
    assertEquals(0.0, missed(InheritedReferenceReconciler.FAILED));
  }

  /**
   * A change in progress that does not reach its next page within the stop wait, such as a page
   * of many tables under load, still goes to the retry queue, from the stop, and only once.
   */
  @Test
  void aStopThatOutlastsItsWaitRequeuesTheChangeInProgressOnce() throws Exception {
    final CountDownLatch started = new CountDownLatch(1);
    final CountDownLatch release = new CountDownLatch(1);
    final ThreadPoolExecutor executor = newExecutor();
    final InheritedReferenceReconciler reconciler =
        new InheritedReferenceReconciler(
            reconcile -> {
              started.countDown();
              awaitIgnoringInterrupts(release);
              throw new IOException("the page failed after the stop");
            },
            executor,
            Duration.ofMillis(STOP_WAIT_MILLIS));
    reconciler.schedule(change("svc.db"));
    assertTrue(started.await(10, TimeUnit.SECONDS));

    reconciler.close();
    assertEquals(1, requeued.get(), "requeued by the stop");
    release.countDown();
    executor.awaitTermination(10, TimeUnit.SECONDS);

    assertEquals(1, requeued.get(), "not requeued again when the page ends");
    assertEquals(1.0, missed(InheritedReferenceReconciler.STOPPED));
  }

  /**
   * A replayed parent reports to its retry row when its descendants are written, and a merged
   * change that fails at a later parent reports the earlier one finished and requeues the rest.
   */
  @Test
  void eachParentIsReportedFinishedOrRequeuedOnce() {
    final List<String> finished = new CopyOnWriteArrayList<>();
    final List<String> missed = new CopyOnWriteArrayList<>();
    final InheritedReferenceReconciler reconciler =
        new InheritedReferenceReconciler(
            reconcile -> {
              if (reconcile.parentFqns().contains(FAILING_PARENT)) {
                throw new IOException("a page failed");
              }
            },
            Runnable::run,
            Duration.ZERO);

    reconciler.schedule(
        new Reconcile(
            Entity.DATABASE,
            List.of(
                replayed("svc.db.s.a", finished, missed),
                replayed(FAILING_PARENT, finished, missed)),
            Set.of(Entity.FIELD_OWNERS),
            Set.of()));

    assertEquals(List.of("svc.db.s.a"), finished);
    assertEquals(List.of(FAILING_PARENT), missed);
  }

  /** The caller learns whether the parents of its change will be reported at all. */
  @Test
  void scheduleSaysWhetherTheChangeWasTaken() {
    final InheritedReferenceReconciler reconciler =
        new InheritedReferenceReconciler(reconcile -> {}, Runnable::run, Duration.ZERO);

    assertFalse(reconciler.schedule(change("svc.db.s.empty"), () -> false));
    assertTrue(reconciler.schedule(change("svc.db.s.full"), () -> true));
  }

  @Test
  void aChangeScheduledAfterAStopIsCountedAsStopped() {
    final InheritedReferenceReconciler reconciler =
        InheritedReferenceReconciler.forServer(reconcile -> {});
    reconciler.close();

    reconciler.schedule(change("svc.db"));

    assertEquals(1, requeued.get());
    assertEquals(1.0, missed(InheritedReferenceReconciler.STOPPED));
    assertEquals(0.0, missed(InheritedReferenceReconciler.QUEUE_FULL));
  }

  private static Parent replayed(
      final String fqn, final List<String> finished, final List<String> missed) {
    return Parent.replayed(
        fqn,
        new InheritedReferenceReconciler.ReplayClaim() {
          @Override
          public void finished() {
            finished.add(fqn);
          }

          @Override
          public void missed(String reason) {
            missed.add(fqn);
          }

          @Override
          public InheritedReferenceReconciler.ChunkRefreshReport chunkRefresh() {
            return new InheritedReferenceReconciler.ChunkRefreshReport(
                () -> {},
                () -> {
                  throw new AssertionError("Unexpected chunk retry");
                },
                () -> {
                  throw new AssertionError("Unexpected chunk release");
                });
          }
        });
  }

  private static ThreadPoolExecutor newExecutor() {
    return new ThreadPoolExecutor(
        1,
        1,
        0L,
        TimeUnit.MILLISECONDS,
        new ArrayBlockingQueue<>(10),
        Thread.ofPlatform().daemon().factory());
  }

  private static void awaitIgnoringInterrupts(final CountDownLatch latch) {
    boolean released = false;
    while (!released) {
      try {
        released = latch.await(10, TimeUnit.SECONDS);
      } catch (InterruptedException ignoredByAPageInFlight) {
        // A page blocked in a search request does not see the stop's interrupt.
        LOG.debug(
            "Ignoring the interrupt: a page in flight does not see the stop",
            ignoredByAPageInFlight);
      }
    }
  }
}
