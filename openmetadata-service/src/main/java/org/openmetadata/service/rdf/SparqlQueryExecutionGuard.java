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

import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/**
 * Runtime deadline and cancellation guard for SPARQL queries
 * (ADR:2026-12-27-sparql-execution-guard-enforces-deadlines-without-concurrency-caps).
 */
public final class SparqlQueryExecutionGuard {
  private static final ExecutorService EXECUTOR =
      Executors.newThreadPerTaskExecutor(
          Thread.ofVirtual().name("sparql-user-query-", 0).factory());
  private static final SparqlQueryExecutionGuard INSTANCE =
      new SparqlQueryExecutionGuard(SparqlQueryLimits.TIMEOUT_MILLIS, EXECUTOR);

  private final long timeoutMillis;
  private final ExecutorService executor;

  SparqlQueryExecutionGuard(final long timeoutMillis, final ExecutorService executor) {
    this.timeoutMillis = timeoutMillis;
    this.executor = Objects.requireNonNull(executor);
  }

  public static SparqlQueryExecutionGuard shared() {
    return INSTANCE;
  }

  public <T> T execute(final String principal, final Supplier<T> query) {
    Objects.requireNonNull(principal);
    final Future<T> future = executor.submit(query::get);
    return await(future);
  }

  private <T> T await(final Future<T> future) {
    try {
      return future.get(timeoutMillis, TimeUnit.MILLISECONDS);
    } catch (final TimeoutException exception) {
      future.cancel(true);
      throw new QueryTimeoutException(timeoutMillis, exception);
    } catch (final InterruptedException exception) {
      future.cancel(true);
      Thread.currentThread().interrupt();
      throw new QueryTimeoutException(timeoutMillis, exception);
    } catch (final ExecutionException exception) {
      throw propagate(exception);
    }
  }

  /**
   * Re-surfaces a failure from the worker thread without disguising it.
   *
   * <p>{@link Error} is rethrown untouched. Wrapping it in {@code IllegalStateException("SPARQL
   * query execution failed")} turned a {@code NoClassDefFoundError} for a missing jena-shacl class
   * into a generic query failure, and the category table then mapped that message to a 404 - so a
   * broken classpath was reported as a missing resource and the real cause never reached the caller.
   * An {@code Error} is also not a query problem and must not be swallowed by a query-level handler.
   */
  private static RuntimeException propagate(final ExecutionException exception) {
    final Throwable cause = exception.getCause();
    if (cause instanceof Error error) {
      throw error;
    }
    if (cause instanceof RuntimeException runtimeException) {
      return runtimeException;
    }
    return new IllegalStateException("SPARQL query execution failed", cause);
  }

  public static final class QueryCapacityException extends RuntimeException {
    public QueryCapacityException(final String message) {
      super(message);
    }
  }

  public static final class QueryTimeoutException extends RuntimeException {
    public QueryTimeoutException(final long timeoutMillis, final Throwable cause) {
      super("SPARQL query timed out after %d ms".formatted(timeoutMillis), cause);
    }
  }
}
