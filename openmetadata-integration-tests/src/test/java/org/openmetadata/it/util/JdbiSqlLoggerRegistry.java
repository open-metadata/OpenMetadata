package org.openmetadata.it.util;

import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.WeakHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.core.statement.SqlLogger;
import org.jdbi.v3.core.statement.SqlStatements;
import org.jdbi.v3.core.statement.StatementContext;

/**
 * Thread-safe registry that multiplexes test {@link SqlLogger} listeners on a shared {@link Jdbi}
 * instance so concurrent tests never overwrite each other's logger chain on interleaved close.
 */
public final class JdbiSqlLoggerRegistry {

  private static final Object LOCK = new Object();
  // Keyed weakly by Jdbi so short-lived test instances are garbage-collected once closed.
  private static final Map<Jdbi, MultiplexingSqlLogger> REGISTRATIONS = new WeakHashMap<>();

  private JdbiSqlLoggerRegistry() {}

  public static Registration register(final Jdbi jdbi, final SqlLogger listener) {
    Objects.requireNonNull(jdbi, "jdbi");
    Objects.requireNonNull(listener, "listener");
    final MultiplexingSqlLogger multiplexer;
    synchronized (LOCK) {
      multiplexer =
          REGISTRATIONS.computeIfAbsent(
              jdbi,
              target -> {
                final SqlLogger original = target.getConfig(SqlStatements.class).getSqlLogger();
                final MultiplexingSqlLogger installed = new MultiplexingSqlLogger(original);
                target.setSqlLogger(installed);
                return installed;
              });
      multiplexer.add(listener);
    }
    return new Registration(jdbi, multiplexer, listener);
  }

  private static void unregister(
      final Jdbi jdbi, final MultiplexingSqlLogger multiplexer, final SqlLogger listener) {
    synchronized (LOCK) {
      multiplexer.remove(listener);
      if (multiplexer.isEmpty() && REGISTRATIONS.get(jdbi) == multiplexer) {
        REGISTRATIONS.remove(jdbi);
        jdbi.setSqlLogger(multiplexer.original());
      }
    }
  }

  public static final class Registration implements AutoCloseable {
    private final Jdbi jdbi;
    private final MultiplexingSqlLogger multiplexer;
    private final SqlLogger listener;
    private final AtomicBoolean closed = new AtomicBoolean();

    private Registration(
        final Jdbi jdbi, final MultiplexingSqlLogger multiplexer, final SqlLogger listener) {
      this.jdbi = jdbi;
      this.multiplexer = multiplexer;
      this.listener = listener;
    }

    /** Reports {@code failure} to the server's logger and every listener, as the driver would. */
    public void reportException(final StatementContext context, final SQLException failure) {
      multiplexer.logException(context, failure);
    }

    @Override
    public void close() {
      if (closed.compareAndSet(false, true)) {
        unregister(jdbi, multiplexer, listener);
      }
    }
  }

  private static final class MultiplexingSqlLogger implements SqlLogger {
    private final SqlLogger original;
    private final List<SqlLogger> listeners = new CopyOnWriteArrayList<>();

    private MultiplexingSqlLogger(final SqlLogger original) {
      this.original = original;
    }

    private void add(final SqlLogger listener) {
      listeners.add(listener);
    }

    private void remove(final SqlLogger listener) {
      listeners.remove(listener);
    }

    private boolean isEmpty() {
      return listeners.isEmpty();
    }

    private SqlLogger original() {
      return original;
    }

    @Override
    public void logBeforeExecution(final StatementContext context) {
      for (final SqlLogger listener : listeners) {
        listener.logBeforeExecution(context);
      }
      original.logBeforeExecution(context);
    }

    @Override
    public void logAfterExecution(final StatementContext context) {
      original.logAfterExecution(context);
      for (final SqlLogger listener : listeners) {
        listener.logAfterExecution(context);
      }
    }

    @Override
    public void logException(final StatementContext context, final SQLException ex) {
      original.logException(context, ex);
      for (final SqlLogger listener : listeners) {
        listener.logException(context, ex);
      }
    }
  }
}
