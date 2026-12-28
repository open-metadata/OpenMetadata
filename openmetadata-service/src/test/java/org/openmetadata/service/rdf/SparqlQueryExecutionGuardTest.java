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

package org.openmetadata.service.rdf;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class SparqlQueryExecutionGuardTest {

  /**
   * An {@link Error} from the worker thread must reach the caller unchanged.
   *
   * <p>It used to be wrapped in {@code IllegalStateException("SPARQL query execution failed")}. A
   * missing jena-shacl class therefore surfaced as a generic query failure that the MCP category
   * table mapped to a 404, so a broken classpath looked like a missing resource and the real
   * {@code NoClassDefFoundError} never reached the caller.
   */
  @Test
  void rethrowsErrorsWithoutWrappingThemAsQueryFailures() {
    try (ExecutorService queryExecutor = Executors.newVirtualThreadPerTaskExecutor()) {
      SparqlQueryExecutionGuard guard = new SparqlQueryExecutionGuard(1_000, queryExecutor);

      NoClassDefFoundError raised =
          assertThrows(
              NoClassDefFoundError.class,
              () ->
                  guard.execute(
                      "principal",
                      () -> {
                        throw new NoClassDefFoundError("org/apache/jena/shacl/ShaclException");
                      }));

      assertEquals("org/apache/jena/shacl/ShaclException", raised.getMessage());
    }
  }

  @Test
  void allowsConcurrentQueriesForTheSamePrincipal() throws Exception {
    final int concurrency = 12;
    try (ExecutorService queryExecutor = Executors.newVirtualThreadPerTaskExecutor();
        ExecutorService callerExecutor = Executors.newVirtualThreadPerTaskExecutor()) {
      SparqlQueryExecutionGuard guard = new SparqlQueryExecutionGuard(5_000, queryExecutor);
      CountDownLatch allStarted = new CountDownLatch(concurrency);
      CountDownLatch release = new CountDownLatch(1);

      List<CompletableFuture<String>> active =
          IntStream.range(0, concurrency)
              .mapToObj(
                  index ->
                      CompletableFuture.supplyAsync(
                          () ->
                              guard.execute(
                                  "alice",
                                  () -> {
                                    allStarted.countDown();
                                    return awaitRelease(new CountDownLatch(0), release);
                                  }),
                          callerExecutor))
              .toList();

      assertTrue(allStarted.await(5, TimeUnit.SECONDS));
      release.countDown();
      for (CompletableFuture<String> future : active) {
        assertEquals("finished", future.get(5, TimeUnit.SECONDS));
      }
    }
  }

  @Test
  void interruptsQueriesAtTheRuntimeDeadline() {
    try (ExecutorService queryExecutor = Executors.newVirtualThreadPerTaskExecutor()) {
      SparqlQueryExecutionGuard guard = new SparqlQueryExecutionGuard(25, queryExecutor);
      CountDownLatch release = new CountDownLatch(1);

      assertThrows(
          SparqlQueryExecutionGuard.QueryTimeoutException.class,
          () -> guard.execute("principal", () -> awaitRelease(new CountDownLatch(0), release)));
    }
  }

  @Test
  void cancellingTheCallerInterruptsTheQuery() throws Exception {
    final CountDownLatch started = new CountDownLatch(1);
    final CountDownLatch release = new CountDownLatch(1);
    final CountDownLatch interrupted = new CountDownLatch(1);
    try (final ExecutorService queryExecutor = Executors.newVirtualThreadPerTaskExecutor()) {
      final var guard = new SparqlQueryExecutionGuard(30_000, queryExecutor);
      final var task =
          new FutureTask<>(
              () ->
                  guard.execute(
                      "principal",
                      () -> {
                        started.countDown();
                        try {
                          release.await();
                        } catch (InterruptedException exception) {
                          interrupted.countDown();
                          Thread.currentThread().interrupt();
                        }
                        return "finished";
                      }));
      final Thread caller = Thread.ofVirtual().start(task);
      try {
        assertTrue(started.await(5, TimeUnit.SECONDS));
        caller.interrupt();
        final var failure =
            assertThrows(ExecutionException.class, () -> task.get(5, TimeUnit.SECONDS));
        assertTrue(failure.getCause() instanceof SparqlQueryExecutionGuard.QueryTimeoutException);
        assertTrue(interrupted.await(5, TimeUnit.SECONDS));
      } finally {
        release.countDown();
        caller.join(5_000);
      }
    }
  }

  @Test
  void propagatesExecutorRejection() {
    try (ExecutorService queryExecutor = Executors.newSingleThreadExecutor()) {
      queryExecutor.shutdown();
      SparqlQueryExecutionGuard guard = new SparqlQueryExecutionGuard(1_000, queryExecutor);

      assertThrows(
          RejectedExecutionException.class, () -> guard.execute("principal", () -> "first"));
    }
  }

  private static String awaitRelease(final CountDownLatch started, final CountDownLatch release) {
    started.countDown();
    try {
      release.await();
    } catch (InterruptedException exception) {
      Thread.currentThread().interrupt();
    }
    return "finished";
  }
}
