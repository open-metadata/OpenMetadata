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
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.service.Entity;
import org.openmetadata.service.search.InheritedReferenceReconciler.Parent;
import org.openmetadata.service.search.InheritedReferenceReconciler.Reconcile;

class InheritedReferenceReconcilerTest {
  private static final String FAILING_PARENT = "svc.db.s.b";
  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
  private final AtomicInteger requeued = new AtomicInteger();

  @BeforeEach
  void addMeters() {
    Metrics.addRegistry(meters);
  }

  @AfterEach
  void removeMeters() {
    Metrics.removeRegistry(meters);
  }

  @Test
  void theCallerReturnsBeforeTheReconcileRunsAndTheReconcileCompletes() throws Exception {
    final CountDownLatch release = new CountDownLatch(1);
    final CountDownLatch done = new CountDownLatch(1);
    final AtomicReference<Thread> ranOn = new AtomicReference<>();
    final InheritedReferenceReconciler reconciler =
        InheritedReferenceReconciler.forServer(
            reconcile -> {
              ranOn.set(Thread.currentThread());
              awaitOrStop(release);
              done.countDown();
            });
    try {
      reconciler.schedule(change("svc.db"));

      assertEquals(1, done.getCount());
      release.countDown();
      assertTrue(done.await(10, TimeUnit.SECONDS));
      assertNotSame(Thread.currentThread(), ranOn.get());
      assertEquals(0, requeued.get());
    } finally {
      reconciler.close();
    }
  }

  @Test
  void changesRunOneAtATimeInTheOrderTheyWereQueued() throws Exception {
    final List<String> ran = new CopyOnWriteArrayList<>();
    final CountDownLatch done = new CountDownLatch(3);
    final InheritedReferenceReconciler reconciler =
        InheritedReferenceReconciler.forServer(
            reconcile -> {
              ran.add(reconcile.parentFqns().getFirst());
              done.countDown();
            });
    try {
      reconciler.schedule(change("svc"));
      reconciler.schedule(change("svc.db"));
      reconciler.schedule(change("svc.db.schema"));

      assertTrue(done.await(10, TimeUnit.SECONDS));
      assertEquals(List.of("svc", "svc.db", "svc.db.schema"), ran);
    } finally {
      reconciler.close();
    }
  }

  @Test
  void aFailedPageGoesToTheRetryQueueAndIsCounted() {
    final InheritedReferenceReconciler reconciler =
        new InheritedReferenceReconciler(
            reconcile -> {
              throw new IOException("version conflicts left after retries");
            },
            Runnable::run,
            Duration.ZERO);

    reconciler.schedule(change("svc.db"));

    assertEquals(1, requeued.get());
    assertEquals(1.0, missed(InheritedReferenceReconciler.FAILED));
  }

  @Test
  void aChangeTheQueueCannotHoldGoesToTheRetryQueueAndIsCounted() {
    final InheritedReferenceReconciler reconciler =
        new InheritedReferenceReconciler(
            reconcile -> {},
            task -> {
              throw new RejectedExecutionException("full");
            },
            Duration.ZERO);

    reconciler.schedule(change("svc.db"));

    assertEquals(1, requeued.get());
    assertEquals(1.0, missed(InheritedReferenceReconciler.QUEUE_FULL));
  }

  @Test
  void aStopRequeuesTheQueuedChangesAndTheOneInProgress() throws Exception {
    final CountDownLatch started = new CountDownLatch(1);
    final ThreadPoolExecutor executor =
        new ThreadPoolExecutor(
            1,
            1,
            0L,
            TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(10),
            Thread.ofPlatform().daemon().factory());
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
  void aBatchQueuesOneChangePerParentTypeAndFieldsThatCoversEveryParent() {
    final List<Runnable> queued = new CopyOnWriteArrayList<>();
    final List<String> ran = new CopyOnWriteArrayList<>();
    final InheritedReferenceReconciler reconciler =
        new InheritedReferenceReconciler(
            reconcile -> ran.addAll(reconcile.parentFqns()), queued::add, Duration.ZERO);

    InheritedReferenceReconciler.batch(
        () -> {
          reconciler.schedule(change("svc.db.s.a"));
          reconciler.schedule(change("svc.db.s.b"));
          reconciler.schedule(
              new Reconcile(
                  Entity.DATABASE,
                  "svc.db.s.c",
                  Set.of(Entity.FIELD_DOMAINS),
                  Set.of(),
                  requeued::incrementAndGet));
          reconciler.schedule(change("svc.db.s.d"));
          assertEquals(List.of(), queued, "nothing is queued before the batch ends");
        });
    queued.forEach(Runnable::run);

    assertEquals(2, queued.size(), "one slot per parent type and fields");
    assertEquals(List.of("svc.db.s.a", "svc.db.s.b", "svc.db.s.d", "svc.db.s.c"), ran);
  }

  @Test
  void aParentThatWritesItselfIsKeptWhenAnotherChangeNamesItToo() {
    final List<Parent> ran = new CopyOnWriteArrayList<>();
    final List<Runnable> queued = new CopyOnWriteArrayList<>();
    final InheritedReferenceReconciler reconciler =
        new InheritedReferenceReconciler(
            reconcile -> {
              if (reconcile.ownDocumentsOnly()) {
                ran.addAll(reconcile.parents());
              }
            },
            queued::add,
            Duration.ZERO);
    final UUID id = UUID.randomUUID();
    InheritedReferenceReconciler.batch(
        () -> {
          reconciler.schedule(change("svc.db.s.a"));
          reconciler.schedule(
              new Reconcile(
                  Entity.DATABASE,
                  List.of(new Parent("svc.db.s.a", id, () -> {})),
                  Set.of(Entity.FIELD_OWNERS),
                  Set.of()));
        });
    queued.forEach(Runnable::run);

    assertEquals(1, ran.size());
    assertEquals(id, ran.getFirst().id());
  }

  /**
   * The parents that write themselves have their own documents written together, once, before the
   * descendants of any parent are walked, one parent at a time.
   */
  @Test
  void theOwnDocumentsOfAChangeAreWrittenTogetherBeforeItsDescendants() {
    final List<String> ran = new CopyOnWriteArrayList<>();
    final InheritedReferenceReconciler reconciler =
        new InheritedReferenceReconciler(
            reconcile ->
                ran.add(
                    (reconcile.ownDocumentsOnly() ? "own " : "descendants ")
                        + String.join(",", reconcile.parentFqns())),
            Runnable::run,
            Duration.ZERO);

    reconciler.schedule(
        new Reconcile(
            Entity.TABLE,
            List.of(
                new Parent("svc.db.s.a", UUID.randomUUID(), () -> {}),
                new Parent("svc.db.s.b", () -> {}),
                new Parent("svc.db.s.c", UUID.randomUUID(), () -> {})),
            Set.of(Entity.FIELD_DOMAINS),
            Set.of()));

    assertEquals(
        List.of(
            "own svc.db.s.a,svc.db.s.c",
            "descendants svc.db.s.a",
            "descendants svc.db.s.b",
            "descendants svc.db.s.c"),
        ran);
  }

  /** A change whose parents write none of themselves has no step for their own documents. */
  @Test
  void aChangeWhoseParentsDoNotWriteThemselvesRunsNoStepForOwnDocuments() {
    final List<Boolean> ownDocumentsOnly = new CopyOnWriteArrayList<>();
    final InheritedReferenceReconciler reconciler =
        new InheritedReferenceReconciler(
            reconcile -> ownDocumentsOnly.add(reconcile.ownDocumentsOnly()),
            Runnable::run,
            Duration.ZERO);

    reconciler.schedule(change("svc.db.s.a"));

    assertEquals(List.of(false), ownDocumentsOnly);
  }

  /** When the own documents cannot be written, none of the parents is finished: all are requeued. */
  @Test
  void aFailureWritingTheOwnDocumentsRequeuesEveryParent() {
    final List<String> requeuedParents = new CopyOnWriteArrayList<>();
    final InheritedReferenceReconciler reconciler =
        new InheritedReferenceReconciler(
            reconcile -> {
              throw new IOException("version conflicts left after retries");
            },
            Runnable::run,
            Duration.ZERO);

    reconciler.schedule(
        new Reconcile(
            Entity.TABLE,
            List.of(
                new Parent("svc.db.s.a", UUID.randomUUID(), () -> requeuedParents.add("a")),
                new Parent("svc.db.s.b", () -> requeuedParents.add("b"))),
            Set.of(Entity.FIELD_DOMAINS),
            Set.of()));

    assertEquals(List.of("a", "b"), requeuedParents);
  }

  /** A parent named twice, by changes that neither write it, is requeued with the first change. */
  @Test
  void aParentNamedTwiceIsRequeuedWithTheChangeThatNamedItFirst() {
    final List<String> requeuedWith = new CopyOnWriteArrayList<>();
    final InheritedReferenceReconciler reconciler =
        new InheritedReferenceReconciler(
            reconcile -> {
              throw new IOException("version conflicts left after retries");
            },
            Runnable::run,
            Duration.ZERO);

    InheritedReferenceReconciler.batch(
        () -> {
          reconciler.schedule(namedBy("svc.db.s.a", "first", requeuedWith));
          reconciler.schedule(namedBy("svc.db.s.a", "second", requeuedWith));
        });

    assertEquals(List.of("first"), requeuedWith);
  }

  @Test
  void aParentThatOnlyTheLaterChangeWritesIsRequeuedWithTheLaterChange() {
    final List<String> requeuedWith = new CopyOnWriteArrayList<>();
    final InheritedReferenceReconciler reconciler =
        new InheritedReferenceReconciler(
            reconcile -> {
              throw new IOException("version conflicts left after retries");
            },
            Runnable::run,
            Duration.ZERO);

    InheritedReferenceReconciler.batch(
        () -> {
          reconciler.schedule(namedBy("svc.db.s.a", "first", requeuedWith));
          reconciler.schedule(
              new Reconcile(
                  Entity.DATABASE,
                  List.of(
                      new Parent(
                          "svc.db.s.a", UUID.randomUUID(), () -> requeuedWith.add("second"))),
                  Set.of(Entity.FIELD_OWNERS),
                  Set.of()));
        });

    assertEquals(List.of("second"), requeuedWith);
  }

  @Test
  void aMergedChangeThatFailsRequeuesEachOfItsParents() {
    final InheritedReferenceReconciler reconciler =
        new InheritedReferenceReconciler(
            reconcile -> {
              throw new IOException("version conflicts left after retries");
            },
            Runnable::run,
            Duration.ZERO);

    InheritedReferenceReconciler.batch(
        () -> {
          reconciler.schedule(change("svc.db.s.a"));
          reconciler.schedule(change("svc.db.s.b"));
          reconciler.schedule(change("svc.db.s.c"));
        });

    assertEquals(3, requeued.get());
    assertEquals(3.0, missed(InheritedReferenceReconciler.FAILED));
  }

  /**
   * A merged change runs its parents one after the other. When one fails, the parents it already
   * finished are not replayed: only that parent and the ones after it go to the retry queue.
   */
  @Test
  void aMergedChangeThatFailsRequeuesOnlyTheParentsItHasNotFinished() {
    final List<String> requeuedParents = new CopyOnWriteArrayList<>();
    final InheritedReferenceReconciler reconciler =
        new InheritedReferenceReconciler(
            reconcile -> {
              if (reconcile.parentFqns().contains(FAILING_PARENT)) {
                throw new IOException("version conflicts left after retries");
              }
            },
            Runnable::run,
            Duration.ZERO);

    InheritedReferenceReconciler.batch(
        () ->
            List.of("svc.db.s.a", FAILING_PARENT, "svc.db.s.c")
                .forEach(
                    fqn ->
                        reconciler.schedule(
                            new Reconcile(
                                Entity.DATABASE,
                                fqn,
                                Set.of(Entity.FIELD_OWNERS),
                                Set.of(),
                                () -> requeuedParents.add(fqn)))));

    assertEquals(List.of(FAILING_PARENT, "svc.db.s.c"), requeuedParents);
    assertEquals(2.0, missed(InheritedReferenceReconciler.FAILED));
  }

  /**
   * A change missing its fields is refused where it is built, so merging the changes of a batch
   * cannot fail on it.
   */
  @Test
  void aChangeWithoutItsFieldsIsRefusedWhereItIsBuilt() {
    assertThrows(
        NullPointerException.class,
        () -> new Reconcile(Entity.DATABASE, "svc.db", null, Set.of(), requeued::incrementAndGet));
  }

  @Test
  void aChangeWithNoDescendantsTakesNoSlotOutsideABatch() {
    final List<Reconcile> ran = new CopyOnWriteArrayList<>();
    final InheritedReferenceReconciler reconciler =
        new InheritedReferenceReconciler(ran::add, Runnable::run, Duration.ZERO);

    reconciler.schedule(change("svc.db.s.empty"), () -> false);
    reconciler.schedule(change("svc.db.s.full"), () -> true);

    assertEquals(
        List.of(List.of("svc.db.s.full")), ran.stream().map(Reconcile::parentFqns).toList());
  }

  private static Reconcile namedBy(
      final String fqn, final String change, final List<String> requeuedWith) {
    return new Reconcile(
        Entity.DATABASE,
        fqn,
        Set.of(Entity.FIELD_OWNERS),
        Set.of(),
        () -> requeuedWith.add(change));
  }

  private Reconcile change(final String fqn) {
    return new Reconcile(
        Entity.DATABASE, fqn, Set.of(Entity.FIELD_OWNERS), Set.of(), requeued::incrementAndGet);
  }

  private static void awaitOrStop(final CountDownLatch latch) throws IOException {
    try {
      latch.await();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new InterruptedIOException("stopped");
    }
  }

  private double missed(final String reason) {
    return meters.counter(InheritedReferenceReconciler.MISSED_METRIC, "reason", reason).count();
  }
}
