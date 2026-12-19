/*
 *  Copyright 2025 Collate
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
package org.openmetadata.service.rdf;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.rdf.storage.RdfStorageCircuitOpenException;
import org.openmetadata.service.util.RequestEntityCache;

class RdfLiveWriterTest {
  private final Queue<String> persisted = new ArrayDeque<>();
  private final List<RdfLiveWrite> applied = new ArrayList<>();
  private final AtomicReference<Runnable> pendingTask = new AtomicReference<>();
  private final AtomicInteger dispatched = new AtomicInteger();
  private final AtomicBoolean reject = new AtomicBoolean();
  private final RdfLiveWriter writer =
      new RdfLiveWriter(
          store(),
          new RdfLiveWriter.Target(applied::add, applied::add, () -> true),
          task -> {
            if (reject.get()) {
              throw new RejectedExecutionException("executor full");
            }
            dispatched.incrementAndGet();
            assertTrue(pendingTask.compareAndSet(null, task));
          });

  @Test
  void dispatchMemoryIsBoundedAndEachDrainHasABudget() {
    for (int index = 0; index < 105; index++) {
      writer.enqueue(new RdfLiveWrite.EntityDelete("table", UUID.randomUUID()));
    }
    assertEquals(1, dispatched.get());
    assertEquals(105, persisted.size());
    runPending();
    assertEquals(100, applied.size());
    assertEquals(5, persisted.size());
    writer.wake();
    runPending();
    assertEquals(105, applied.size());
    assertTrue(persisted.isEmpty());
  }

  @Test
  void executorRejectionDoesNotLoseThePersistedCommand() {
    reject.set(true);
    final RdfLiveWrite command = new RdfLiveWrite.EntityDelete("table", UUID.randomUUID());
    writer.enqueue(command);
    assertEquals(1, persisted.size());
    assertTrue(applied.isEmpty());
    reject.set(false);
    writer.wake();
    runPending();
    assertEquals(List.of(command), applied);
    assertTrue(persisted.isEmpty());
  }

  @Test
  void closingTheWriterLeavesUndeliveredWorkForAnotherServer() {
    writer.enqueue(new RdfLiveWrite.EntityDelete("table", UUID.randomUUID()));
    writer.close();
    runPending();
    writer.wake();
    assertTrue(applied.isEmpty());
    assertFalse(persisted.isEmpty());
    assertEquals(1, dispatched.get());
  }

  @Test
  void retriesHaveABoundedExponentialBackoff() {
    assertEquals(1000, RdfLiveWriteStore.retryDelayMillis(1));
    assertEquals(2000, RdfLiveWriteStore.retryDelayMillis(2));
    assertEquals(32_000, RdfLiveWriteStore.retryDelayMillis(6));
    assertEquals(60_000, RdfLiveWriteStore.retryDelayMillis(Integer.MAX_VALUE));
    assertEquals(
        8192,
        RdfLiveWriteStore.failureReason(new IllegalStateException("x".repeat(9000))).length());
  }

  @Test
  void eachQueuedWriteStartsFromAFreshRequestContext() {
    final UUID tableId = UUID.randomUUID();
    final List<Table> cachedAtStart = new ArrayList<>();
    final RdfLiveWriter cachingWriter =
        new RdfLiveWriter(
            store(),
            new RdfLiveWriter.Target(
                command -> {
                  cachedAtStart.add(cachedTable(tableId));
                  RequestEntityCache.putById(
                      Entity.TABLE,
                      tableId,
                      null,
                      null,
                      false,
                      new Table().withId(tableId).withName("stale"),
                      Table.class);
                },
                applied::add,
                () -> true),
            task -> assertTrue(pendingTask.compareAndSet(null, task)));
    try {
      cachingWriter.enqueue(new RdfLiveWrite.EntityUpdate(Entity.TABLE, tableId));
      cachingWriter.enqueue(new RdfLiveWrite.EntityUpdate(Entity.TABLE, tableId));
      runPending();
      assertEquals(2, cachedAtStart.size());
      assertNull(cachedAtStart.get(1), "second write in the drain saw the first write's read");
      assertNull(cachedTable(tableId), "the drain left request-scoped state on its thread");
    } finally {
      RequestEntityCache.clear();
    }
  }

  @Test
  void aWriteThatFailsWhileTheStoreIsUnreachableWaitsForTheStore() {
    final RuntimeException failure =
        failureOfOneWrite(new RdfStorageCircuitOpenException("write"), false);

    assertTrue(failure instanceof RdfStoreUnavailableException, failure.toString());
  }

  @Test
  void aWriteThatFailsWhileTheStoreAnswersKeepsItsOwnFailure() {
    final RuntimeException failure =
        failureOfOneWrite(new RdfStorageCircuitOpenException("write"), true);

    assertTrue(failure instanceof RdfStorageCircuitOpenException, failure.toString());
  }

  @Test
  void aRejectedWriteNeverAsksTheStoreAndKeepsItsOwnFailure() {
    final AtomicInteger probes = new AtomicInteger();
    final RuntimeException failure =
        failureOfOneWrite(
            new IllegalArgumentException("malformed literal"), () -> probes.incrementAndGet() < 0);

    assertTrue(failure instanceof IllegalArgumentException, failure.toString());
    assertEquals(0, probes.get(), "only availability failures probe the store");
  }

  @Test
  void anIdleWriterReplaysDeadLettersThroughReplayNotLiveDelivery() {
    final List<RdfLiveWrite> replayed = new ArrayList<>();
    final RdfLiveWrite deadLetter = new RdfLiveWrite.EntityUpdate(Entity.TABLE, UUID.randomUUID());
    final RdfLiveWriteStore idleStore = mock(RdfLiveWriteStore.class);
    when(idleStore.processNext(any(), any())).thenReturn(false);
    when(idleStore.hasDeadLettersToReplay()).thenReturn(true);
    when(idleStore.replayDeadLetters(anyInt(), any()))
        .thenAnswer(
            call -> {
              final Consumer<String> replay = call.getArgument(1);
              replay.accept(JsonUtils.pojoToJson(deadLetter));
              return 1;
            });
    final RdfLiveWriter idleWriter =
        new RdfLiveWriter(
            idleStore,
            new RdfLiveWriter.Target(applied::add, replayed::add, () -> true),
            task -> assertTrue(pendingTask.compareAndSet(null, task)));

    idleWriter.wake();
    runPending();

    assertEquals(List.of(deadLetter), replayed);
    assertTrue(applied.isEmpty(), "a dead letter goes through replay, not live delivery");
  }

  private RuntimeException failureOfOneWrite(final RuntimeException thrown, final boolean up) {
    return failureOfOneWrite(thrown, () -> up);
  }

  private RuntimeException failureOfOneWrite(
      final RuntimeException thrown, final BooleanSupplier reachable) {
    final AtomicReference<RuntimeException> failure = new AtomicReference<>();
    final RdfLiveWriteStore failingStore = mock(RdfLiveWriteStore.class);
    when(failingStore.processNext(any(), any()))
        .thenAnswer(
            call -> {
              final Consumer<String> apply = call.getArgument(0);
              try {
                apply.accept(
                    JsonUtils.pojoToJson(
                        new RdfLiveWrite.EntityUpdate(Entity.TABLE, UUID.randomUUID())));
              } catch (RuntimeException delivered) {
                failure.set(delivered);
              }
              return false;
            });
    final RdfLiveWriter failingWriter =
        new RdfLiveWriter(
            failingStore,
            new RdfLiveWriter.Target(
                command -> {
                  throw thrown;
                },
                applied::add,
                reachable),
            task -> assertTrue(pendingTask.compareAndSet(null, task)));
    failingWriter.wake();
    runPending();
    return failure.get();
  }

  @Test
  void onlyAnEntityRefreshCanBeSupersededByALaterCopyOfItself() {
    final UUID tableId = UUID.randomUUID();

    assertTrue(
        RdfLiveWriter.isEntityRefresh(
            JsonUtils.pojoToJson(new RdfLiveWrite.EntityUpdate(Entity.TABLE, tableId))));
    assertFalse(
        RdfLiveWriter.isEntityRefresh(
            JsonUtils.pojoToJson(new RdfLiveWrite.EntityDelete(Entity.TABLE, tableId))));
    assertFalse(RdfLiveWriter.isEntityRefresh("malformed"));
  }

  private static Table cachedTable(final UUID tableId) {
    return RequestEntityCache.getById(Entity.TABLE, tableId, null, null, false, Table.class);
  }

  private void runPending() {
    pendingTask.getAndSet(null).run();
  }

  private RdfLiveWriteStore store() {
    final RdfLiveWriteStore store = mock(RdfLiveWriteStore.class);
    doAnswer(call -> persisted.add(call.getArgument(0))).when(store).enqueue(anyString());
    when(store.pendingWrites()).thenAnswer(call -> (long) persisted.size());
    when(store.processNext(any(), any()))
        .thenAnswer(
            call -> {
              if (persisted.isEmpty()) {
                return false;
              }
              final Consumer<String> apply = call.getArgument(0);
              apply.accept(persisted.remove());
              return true;
            });
    return store;
  }
}
