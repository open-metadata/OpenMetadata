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

package org.openmetadata.service.jdbi3;

import io.dropwizard.db.ManagedDataSource;
import java.io.PrintWriter;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.logging.Logger;
import javax.sql.DataSource;

/**
 * Chooses the pool each OpenMetadata connection comes from: the request pool, or the workflow
 * engine's pool for the threads the engine starts.
 *
 * <p>Threads started through {@link #routedToEnginePool} (the engine's job executor, batch helpers)
 * open every JDBI handle on the engine's pool, so engine jobs and timers never take a connection API
 * requests need, and a {@link UnitOfWork} on such a thread gets the engine's budget. Every other
 * thread, and every thread while no engine pool is registered (the migration CLI, unit tests), uses
 * the request pool.
 */
public final class WorkflowConnections {
  private static final ThreadLocal<Boolean> ON_ENGINE_POOL = new ThreadLocal<>();
  private static volatile DataSource enginePool;

  private WorkflowConnections() {}

  /** {@code task}, run with every connection its thread opens taken from the engine's pool. */
  public static Runnable routedToEnginePool(final Runnable task) {
    return () ->
        onEnginePool(
            () -> {
              task.run();
              return null;
            });
  }

  /** Threads named {@code prefix} and a number, each routed to the engine's pool for its life. */
  public static ThreadFactory enginePoolThreads(final String prefix) {
    final AtomicInteger number = new AtomicInteger();
    return task -> new Thread(routedToEnginePool(task), prefix + number.incrementAndGet());
  }

  /** Whether connections this thread opens now come from the engine's pool. */
  public static boolean isOnEnginePool() {
    return Boolean.TRUE.equals(ON_ENGINE_POOL.get()) && enginePool != null;
  }

  public static synchronized void register(final DataSource pool) {
    enginePool = pool;
  }

  /** Forgets {@code pool} if it is still the registered one; a newer registration is kept. */
  public static synchronized void unregister(final DataSource pool) {
    if (enginePool == pool) {
      enginePool = null;
    }
  }

  /** The data source OpenMetadata's JDBI is built on: {@code requestPool}, routed per thread. */
  public static ManagedDataSource route(final ManagedDataSource requestPool) {
    return new Router(requestPool);
  }

  /** Runs {@code work} with every connection this thread opens taken from the engine's pool. */
  public static <R> R onEnginePool(final Supplier<R> work) {
    final Boolean previous = ON_ENGINE_POOL.get();
    ON_ENGINE_POOL.set(Boolean.TRUE);
    try {
      return work.get();
    } finally {
      restore(previous);
    }
  }

  private static void restore(final Boolean previous) {
    if (previous == null) {
      ON_ENGINE_POOL.remove();
    } else {
      ON_ENGINE_POOL.set(previous);
    }
  }

  /** Delegates everything to the request pool except where a new connection comes from. */
  private record Router(ManagedDataSource requestPool) implements ManagedDataSource {
    @Override
    public Connection getConnection() throws SQLException {
      final DataSource engine = enginePool;
      return Boolean.TRUE.equals(ON_ENGINE_POOL.get()) && engine != null
          ? engine.getConnection()
          : requestPool.getConnection();
    }

    @Override
    public Connection getConnection(final String username, final String password)
        throws SQLException {
      return requestPool.getConnection(username, password);
    }

    @Override
    public void start() throws Exception {
      requestPool.start();
    }

    @Override
    public void stop() throws Exception {
      requestPool.stop();
    }

    @Override
    public PrintWriter getLogWriter() throws SQLException {
      return requestPool.getLogWriter();
    }

    @Override
    public void setLogWriter(final PrintWriter out) throws SQLException {
      requestPool.setLogWriter(out);
    }

    @Override
    public void setLoginTimeout(final int seconds) throws SQLException {
      requestPool.setLoginTimeout(seconds);
    }

    @Override
    public int getLoginTimeout() throws SQLException {
      return requestPool.getLoginTimeout();
    }

    @Override
    public Logger getParentLogger() throws SQLFeatureNotSupportedException {
      return requestPool.getParentLogger();
    }

    @Override
    public <T> T unwrap(final Class<T> type) throws SQLException {
      return requestPool.unwrap(type);
    }

    @Override
    public boolean isWrapperFor(final Class<?> type) throws SQLException {
      return requestPool.isWrapperFor(type);
    }
  }
}
