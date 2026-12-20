/*
 *  Copyright 2024 Collate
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

package org.openmetadata.service.events.lifecycle;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.service.Entity;
import org.openmetadata.service.events.lifecycle.OrderedLaneExecutor.OrderedTask;
import org.openmetadata.service.security.ImpersonationContext;
import org.openmetadata.service.util.RequestEntityCache;

/**
 * Unit coverage for the ordered-lane async substrate: per-entity FIFO ordering (the lane-FIFO
 * regression guard), backpressure with no rejection/OOM under burst, durable failure routing, and
 * graceful shutdown draining. These need no running application.
 */
class OrderedLaneExecutorTest {

  private static List<Integer> sequence(int count) {
    List<Integer> expected = new ArrayList<>(count);
    for (int i = 0; i < count; i++) {
      expected.add(i);
    }
    return expected;
  }

  @Test
  void sameEntityTasksRunInSubmissionOrder() throws InterruptedException {
    try (OrderedLaneExecutor executor = new OrderedLaneExecutor((task, failure) -> {})) {
      UUID entityId = UUID.randomUUID();
      int taskCount = 500;
      List<Integer> executionOrder = new ArrayList<>();
      CountDownLatch done = new CountDownLatch(taskCount);

      for (int i = 0; i < taskCount; i++) {
        int seq = i;
        executor.submit(
            entityId,
            () -> {
              synchronized (executionOrder) {
                executionOrder.add(seq);
              }
              done.countDown();
            });
      }

      assertTrue(done.await(30, TimeUnit.SECONDS));
      assertEquals(
          sequence(taskCount), executionOrder, "Same-entity tasks must apply in submission order");
    }
  }

  @Test
  void theBarrierWaitsForTasksQueuedBeforeItExceptOnTheSkippedLane() throws InterruptedException {
    try (OrderedLaneExecutor executor = new OrderedLaneExecutor((task, failure) -> {})) {
      final UUID blocked = UUID.randomUUID();
      final CountDownLatch running = new CountDownLatch(1);
      final CountDownLatch release = new CountDownLatch(1);
      executor.submit(
          blocked,
          () -> {
            running.countDown();
            release.await();
          });
      assertTrue(running.await(10, TimeUnit.SECONDS));

      assertFalse(executor.awaitQueuedTasks(Duration.ofMillis(200)));
      assertTrue(
          executor.awaitQueuedTasks(Duration.ofSeconds(10), executor.laneFor(blocked)),
          "a task on the skipped lane has already seen that lane's earlier tasks");

      release.countDown();
      assertTrue(executor.awaitQueuedTasks(Duration.ofSeconds(10)));
    }
  }

  @Test
  void aBarrierOnStoppedLanesPassesOnceTheyHaveDrained() throws InterruptedException {
    final OrderedLaneExecutor executor = new OrderedLaneExecutor((task, failure) -> {});
    executor.close();

    assertTrue(
        executor.awaitQueuedTasks(Duration.ofSeconds(10)),
        "a stopped lane takes no marker but has run everything it accepted");
  }

  @Test
  void sameLaneTasksDoNotShareRequestContext() throws InterruptedException {
    final UUID entityId = UUID.randomUUID();
    final Table table = new Table().withId(entityId).withName("orders");
    final AtomicReference<Table> cachedTable = new AtomicReference<>();
    final AtomicReference<String> impersonatedBy = new AtomicReference<>();
    final CountDownLatch firstDone = new CountDownLatch(1);
    final CountDownLatch secondDone = new CountDownLatch(1);

    try (OrderedLaneExecutor executor = new OrderedLaneExecutor((task, failure) -> {})) {
      executor.submit(
          entityId,
          () -> {
            RequestEntityCache.putById(
                Entity.TABLE, entityId, null, null, true, table, Table.class);
            ImpersonationContext.setImpersonatedBy("lane-bot");
            firstDone.countDown();
          });
      assertTrue(firstDone.await(10, TimeUnit.SECONDS));

      executor.submit(
          entityId,
          () -> {
            cachedTable.set(
                RequestEntityCache.getById(Entity.TABLE, entityId, null, null, true, Table.class));
            impersonatedBy.set(ImpersonationContext.getImpersonatedBy());
            secondDone.countDown();
          });
      assertTrue(secondDone.await(10, TimeUnit.SECONDS));
    }

    assertAll(
        () -> assertNull(cachedTable.get(), "The previous task's cache entry must be cleared"),
        () ->
            assertNull(impersonatedBy.get(), "The previous task's impersonation must be cleared"));
  }

  @Test
  void distinctEntitiesUseDistinctLanes() {
    try (OrderedLaneExecutor executor = new OrderedLaneExecutor((task, failure) -> {})) {
      Set<Integer> lanes = new HashSet<>();
      for (int i = 0; i < executor.getLaneCount() * 4; i++) {
        lanes.add(executor.laneFor(UUID.randomUUID()));
      }
      assertTrue(lanes.size() > 1, "Distinct entities should spread across more than one lane");
    }
  }

  @Test
  void burstWithinLaneCapacityRunsAllInOrderWithNoRejection() throws InterruptedException {
    try (OrderedLaneExecutor executor = new OrderedLaneExecutor((task, failure) -> {})) {
      UUID entityId = UUID.randomUUID();
      int burst = 1500;
      ConcurrentLinkedQueue<Integer> order = new ConcurrentLinkedQueue<>();
      CountDownLatch done = new CountDownLatch(burst);
      AtomicInteger rejections = new AtomicInteger();

      for (int i = 0; i < burst; i++) {
        int seq = i;
        try {
          executor.submit(
              entityId,
              () -> {
                order.add(seq);
                done.countDown();
              });
        } catch (RuntimeException rejected) {
          rejections.incrementAndGet();
        }
      }

      assertTrue(done.await(60, TimeUnit.SECONDS));
      assertEquals(0, rejections.get(), "Submit must never throw onto the request thread");
      assertEquals(burst, order.size(), "Every task within capacity must run");
      assertEquals(
          sequence(burst),
          new ArrayList<>(order),
          "Same-entity ordering must hold within capacity");
    }
  }

  @Test
  void overflowShedsLocatorTasksToOutboxWithoutBlockingTheRequestThread()
      throws InterruptedException {
    ConcurrentLinkedQueue<String> shed = new ConcurrentLinkedQueue<>();
    int capacity = 4;
    try (OrderedLaneExecutor executor =
        new OrderedLaneExecutor(
            (task, failure) -> {
              if (task instanceof OrderedLaneTask locator) {
                shed.add(locator.operation());
              }
            },
            capacity,
            5L)) {
      UUID entityId = UUID.randomUUID();
      CountDownLatch release = new CountDownLatch(1);
      CountDownLatch firstStarted = new CountDownLatch(1);

      // Block the single lane consumer so nothing drains while we overflow the bounded queue.
      executor.submit(
          entityId,
          () -> {
            firstStarted.countDown();
            release.await();
          });
      assertTrue(firstStarted.await(10, TimeUnit.SECONDS));

      // The request thread must NEVER block here even though the queue saturates: overflow sheds.
      int overflow = capacity + 50;
      long startNanos = System.nanoTime();
      for (int i = 0; i < overflow; i++) {
        executor.submit(
            entityId,
            new OrderedLaneTask(() -> {}, "shed-" + i, entityId.toString(), "svc.db.t", "table"));
      }
      long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);

      assertTrue(
          elapsedMillis < 4000,
          "Submitting past lane capacity must not block the request thread (took "
              + elapsedMillis
              + "ms)");
      Awaitility.await()
          .atMost(Duration.ofSeconds(10))
          .untilAsserted(
              () -> assertTrue(shed.size() >= overflow - capacity, "Overflow must shed to outbox"));
      release.countDown();
    }
  }

  /**
   * A batch for many entities runs as one task per lane, each with the entities that lane holds,
   * and only after the tasks already queued for them.
   */
  @Test
  void aBatchRunsOnceOnEachLaneAfterTheTasksQueuedForItsEntities() throws InterruptedException {
    try (OrderedLaneExecutor executor = new OrderedLaneExecutor((task, failure) -> {})) {
      List<UUID> entities = new ArrayList<>();
      for (int i = 0; i < executor.getLaneCount() * 4; i++) {
        entities.add(UUID.randomUUID());
      }
      UUID updated = entities.getFirst();
      ConcurrentLinkedQueue<String> ran = new ConcurrentLinkedQueue<>();
      CountDownLatch release = new CountDownLatch(1);
      executor.submit(
          updated,
          () -> {
            release.await();
            ran.add("update " + updated);
          });
      Set<Integer> lanes = new HashSet<>();
      entities.forEach(entity -> lanes.add(executor.laneFor(entity)));
      ConcurrentLinkedQueue<List<UUID>> batches = new ConcurrentLinkedQueue<>();

      executor.submitPerLane(
          entities,
          laneIds ->
              () -> {
                batches.add(laneIds);
                ran.add("batch " + laneIds.contains(updated));
              });
      release.countDown();

      Awaitility.await().atMost(Duration.ofSeconds(10)).until(() -> batches.size() == lanes.size());
      Set<UUID> deleted = new HashSet<>();
      batches.forEach(
          batch -> {
            assertEquals(1, batch.stream().map(executor::laneFor).distinct().count());
            deleted.addAll(batch);
          });
      assertEquals(Set.copyOf(entities), deleted, "every entity is in exactly one batch");
      List<String> order = new ArrayList<>(ran);
      assertTrue(
          order.indexOf("update " + updated) < order.indexOf("batch true"),
          "the batch holding the entity runs after the task queued for it: " + order);
    }
  }

  @Test
  void aShedBatchReachesTheFailureHandlerWithEveryEntity() throws InterruptedException {
    ConcurrentLinkedQueue<OrderedLaneBatchTask> shed = new ConcurrentLinkedQueue<>();
    try (OrderedLaneExecutor executor =
        new OrderedLaneExecutor(
            (task, failure) -> {
              if (task instanceof OrderedLaneBatchTask batch) {
                shed.add(batch);
              }
            },
            1,
            5L)) {
      UUID entityId = UUID.randomUUID();
      CountDownLatch release = new CountDownLatch(1);
      CountDownLatch started = new CountDownLatch(1);
      executor.submit(
          entityId,
          () -> {
            started.countDown();
            release.await();
          });
      assertTrue(started.await(10, TimeUnit.SECONDS));
      executor.submit(entityId, () -> {});
      List<EntityReference> entities =
          List.of(new EntityReference().withId(entityId).withType("table"));

      executor.submitPerLane(
          List.of(entityId), ids -> new OrderedLaneBatchTask(() -> {}, "deleteChunks", entities));

      assertEquals(1, shed.size(), "the lane is full, so the batch is shed at once");
      assertEquals(entities, shed.peek().entities());
      release.countDown();
    }
  }

  @Test
  void taskFailureRoutesToFailureHandlerAndLaneSurvives() throws InterruptedException {
    ConcurrentHashMap<String, Throwable> failures = new ConcurrentHashMap<>();
    try (OrderedLaneExecutor executor =
        new OrderedLaneExecutor(
            (task, failure) -> {
              if (task instanceof OrderedLaneTask locator) {
                failures.put(locator.operation(), failure);
              }
            })) {
      UUID entityId = UUID.randomUUID();
      CountDownLatch nextRan = new CountDownLatch(1);

      executor.submit(
          entityId,
          new OrderedLaneTask(
              () -> {
                throw new IllegalStateException("boom");
              },
              "failing-op",
              entityId.toString(),
              "svc.db.t",
              "table"));
      executor.submit(entityId, nextRan::countDown);

      assertTrue(nextRan.await(30, TimeUnit.SECONDS), "Lane must survive a failed task");
      Awaitility.await()
          .atMost(Duration.ofSeconds(10))
          .untilAsserted(() -> assertTrue(failures.containsKey("failing-op")));
    }
  }

  @Test
  void closeDrainsInflightAndQueuedWhenWithinTimeout() throws InterruptedException {
    AtomicInteger completed = new AtomicInteger();
    try (OrderedLaneExecutor executor = new OrderedLaneExecutor((task, failure) -> {})) {
      UUID entityId = UUID.randomUUID();
      CountDownLatch firstStarted = new CountDownLatch(1);
      CountDownLatch release = new CountDownLatch(1);

      executor.submit(
          entityId,
          () -> {
            firstStarted.countDown();
            release.await();
            completed.incrementAndGet();
          });
      for (int i = 0; i < 5; i++) {
        executor.submit(entityId, completed::incrementAndGet);
      }

      assertTrue(firstStarted.await(10, TimeUnit.SECONDS));
      release.countDown();
      executor.close();
    }
    assertEquals(6, completed.get(), "In-flight + queued work must drain on a clean close");
  }

  @Test
  void closeFlushesQueuedTasksToOutboxWhenDrainTimesOut() throws InterruptedException {
    ConcurrentLinkedQueue<String> flushed = new ConcurrentLinkedQueue<>();
    UUID entityId = UUID.randomUUID();
    CountDownLatch firstStarted = new CountDownLatch(1);
    CountDownLatch neverReleased = new CountDownLatch(1);

    OrderedLaneExecutor executor =
        new OrderedLaneExecutor(
            (task, failure) -> {
              if (task instanceof OrderedLaneTask locator) {
                flushed.add(locator.operation());
              }
            },
            2000,
            1L);
    try {
      // Pin the lane consumer past the (short) shutdown timeout so queued tasks cannot drain and
      // are forcibly dropped by shutdownNow(), exercising flushDroppedToOutbox.
      executor.submit(
          entityId,
          () -> {
            firstStarted.countDown();
            neverReleased.await(10, TimeUnit.SECONDS);
          });
      assertTrue(firstStarted.await(10, TimeUnit.SECONDS));
      for (int i = 0; i < 5; i++) {
        executor.submit(
            entityId,
            new OrderedLaneTask(
                () -> {}, "dropped-" + i, entityId.toString(), "svc.db.t", "table"));
      }
      executor.close();
    } finally {
      neverReleased.countDown();
    }
    assertEquals(5, flushed.size(), "Tasks dropped on hard-stop must be flushed to the outbox");
  }

  /**
   * A caller waiting on a batch it handed to the lanes is told when the batch will not run, so it
   * does not wait for work that went to the retry queue.
   */
  @Test
  void aShedBatchIsToldItWasShedAndOneThatRunsIsNot() throws InterruptedException {
    AtomicInteger told = new AtomicInteger();
    try (OrderedLaneExecutor executor = new OrderedLaneExecutor((task, failure) -> {}, 1, 5L)) {
      UUID entityId = UUID.randomUUID();
      List<EntityReference> entities =
          List.of(new EntityReference().withId(entityId).withType("table"));
      CountDownLatch release = new CountDownLatch(1);
      CountDownLatch started = new CountDownLatch(1);
      CountDownLatch ranQueued = new CountDownLatch(1);
      executor.submit(
          entityId,
          () -> {
            started.countDown();
            release.await();
          });
      assertTrue(started.await(10, TimeUnit.SECONDS));
      executor.submitPerLane(
          List.of(entityId),
          ids ->
              new OrderedLaneBatchTask(
                  ranQueued::countDown,
                  "refreshChildChunkAccess",
                  entities,
                  told::incrementAndGet));

      executor.submitPerLane(
          List.of(entityId),
          ids ->
              new OrderedLaneBatchTask(
                  () -> {}, "refreshChildChunkAccess", entities, told::incrementAndGet));

      assertEquals(1, told.get(), "the lane is full, so the second batch is shed and told so");
      release.countDown();
      assertTrue(ranQueued.await(10, TimeUnit.SECONDS));
      assertEquals(1, told.get(), "the queued batch ran and was not told it was shed");
    }
  }

  @Test
  void aBatchDroppedAtShutdownIsToldItWasShed() throws InterruptedException {
    AtomicInteger told = new AtomicInteger();
    UUID entityId = UUID.randomUUID();
    List<EntityReference> entities =
        List.of(new EntityReference().withId(entityId).withType("table"));
    CountDownLatch started = new CountDownLatch(1);
    CountDownLatch neverReleased = new CountDownLatch(1);
    OrderedLaneExecutor executor = new OrderedLaneExecutor((task, failure) -> {}, 2000, 1L);
    try {
      executor.submit(
          entityId,
          () -> {
            started.countDown();
            neverReleased.await(10, TimeUnit.SECONDS);
          });
      assertTrue(started.await(10, TimeUnit.SECONDS));
      executor.submitPerLane(
          List.of(entityId),
          ids ->
              new OrderedLaneBatchTask(
                  () -> {}, "refreshChildChunkAccess", entities, told::incrementAndGet));
      executor.close();
    } finally {
      neverReleased.countDown();
    }
    assertEquals(1, told.get());
  }

  @Test
  void aBatchStillQueuedAtShutdownGoesToTheFailureHandlerInsteadOfRunning()
      throws InterruptedException {
    ConcurrentLinkedQueue<OrderedLaneBatchTask> flushed = new ConcurrentLinkedQueue<>();
    AtomicInteger ran = new AtomicInteger();
    UUID entityId = UUID.randomUUID();
    List<EntityReference> entities =
        List.of(new EntityReference().withId(entityId).withType("table"));
    CountDownLatch firstStarted = new CountDownLatch(1);
    CountDownLatch neverReleased = new CountDownLatch(1);
    OrderedLaneExecutor executor =
        new OrderedLaneExecutor(
            (task, failure) -> {
              if (task instanceof OrderedLaneBatchTask batch) {
                flushed.add(batch);
              }
            },
            2000,
            1L);
    try {
      executor.submit(
          entityId,
          () -> {
            firstStarted.countDown();
            neverReleased.await(10, TimeUnit.SECONDS);
          });
      assertTrue(firstStarted.await(10, TimeUnit.SECONDS));
      executor.submitPerLane(
          List.of(entityId),
          ids -> new OrderedLaneBatchTask(ran::incrementAndGet, "deleteChunks", entities));
      executor.close();
    } finally {
      neverReleased.countDown();
    }
    assertEquals(0, ran.get(), "a batch dropped at shutdown does not run on a stopping server");
    assertEquals(1, flushed.size(), "the dropped batch goes to the durable retry outbox");
    assertEquals(entities, flushed.peek().entities());
  }

  @Test
  void nullEntityKeyRunsInline() {
    AtomicInteger ran = new AtomicInteger();
    try (OrderedLaneExecutor executor = new OrderedLaneExecutor((task, failure) -> {})) {
      executor.submit(null, ran::incrementAndGet);
    }
    assertEquals(1, ran.get(), "A null lane key must run the task inline, never drop it");
  }

  @Test
  void nullEntityKeyPreservesCallerRequestContext() {
    final UUID entityId = UUID.randomUUID();
    final Table table = new Table().withId(entityId).withName("orders");
    final AtomicReference<Thread> taskThread = new AtomicReference<>();

    try (OrderedLaneExecutor executor = new OrderedLaneExecutor((task, failure) -> {})) {
      RequestEntityCache.putById(Entity.TABLE, entityId, null, null, true, table, Table.class);
      ImpersonationContext.setImpersonatedBy("caller-bot");

      executor.submit(null, () -> taskThread.set(Thread.currentThread()));

      assertSame(Thread.currentThread(), taskThread.get());
      assertEquals("caller-bot", ImpersonationContext.getImpersonatedBy());
      assertEquals(
          table, RequestEntityCache.getById(Entity.TABLE, entityId, null, null, true, Table.class));
    } finally {
      ImpersonationContext.clear();
      RequestEntityCache.clear();
    }
  }

  @Test
  void failureHandlerExceptionDoesNotKillLane() throws InterruptedException {
    try (OrderedLaneExecutor executor =
        new OrderedLaneExecutor(
            (task, failure) -> {
              throw new RuntimeException("handler also throws");
            })) {
      UUID entityId = UUID.randomUUID();
      CountDownLatch nextRan = new CountDownLatch(1);
      OrderedTask throwing =
          () -> {
            throw new IllegalStateException("boom");
          };
      executor.submit(entityId, throwing);
      executor.submit(entityId, nextRan::countDown);
      assertTrue(
          nextRan.await(30, TimeUnit.SECONDS), "Lane must survive a throwing failure handler");
    }
  }
}
