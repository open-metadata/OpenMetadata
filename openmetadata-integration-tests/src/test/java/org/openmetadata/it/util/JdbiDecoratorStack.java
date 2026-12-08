package org.openmetadata.it.util;

import java.sql.SQLException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.core.statement.SqlLogger;
import org.jdbi.v3.core.statement.SqlStatements;
import org.jdbi.v3.core.statement.StatementContext;
import org.jdbi.v3.core.transaction.DelegatingTransactionHandler;
import org.jdbi.v3.core.transaction.TransactionHandler;

/**
 * The one SQL logger and the one transaction handler that tests install on a {@link Jdbi}. A test
 * decorator joins them and leaves by closing its {@link Registration}, so any number of decorators
 * can overlap, from any thread, and close in any order without dropping or leaking one another.
 *
 * <p>The stack replaces the Jdbi's logger or handler once, wrapping whatever the server had, and
 * never puts it back. A decorator that swapped the logger itself and restored the one it captured
 * would drop every decorator installed in between, so tests never call {@code setSqlLogger} or
 * {@code setTransactionHandler} on the server's Jdbi.
 *
 * <p>A handle snapshots both at open, so a statement on a handle opened before the first decorator
 * of the run reaches no decorator.
 */
public final class JdbiDecoratorStack {
  private JdbiDecoratorStack() {}

  /** Told about every commit and rollback of a transaction on the Jdbi, whatever its thread. */
  public interface TransactionListener {
    void committed();

    void rolledBack();
  }

  /** Removes the decorator it was returned for. */
  public interface Registration extends AutoCloseable {
    @Override
    void close();
  }

  /** Adds a logger that sees every statement after the server's own logger has. */
  public static Registration addSqlLogger(final Jdbi jdbi, final SqlLogger logger) {
    return register(sqlLoggers(jdbi).loggers, logger);
  }

  /** Adds a listener told about every commit and rollback after it has happened. */
  public static Registration addTransactionListener(
      final Jdbi jdbi, final TransactionListener listener) {
    return register(transactions(jdbi).listeners, listener);
  }

  private static <T> Registration register(final List<T> members, final T member) {
    members.add(member);
    return () -> members.remove(member);
  }

  private static synchronized SqlLoggerStack sqlLoggers(final Jdbi jdbi) {
    final SqlLogger current = jdbi.getConfig(SqlStatements.class).getSqlLogger();
    final SqlLoggerStack stack =
        current instanceof SqlLoggerStack installed ? installed : new SqlLoggerStack(current);
    jdbi.setSqlLogger(stack);
    return stack;
  }

  private static synchronized TransactionStack transactions(final Jdbi jdbi) {
    final TransactionHandler current = jdbi.getTransactionHandler();
    final TransactionStack stack =
        current instanceof TransactionStack installed ? installed : new TransactionStack(current);
    jdbi.setTransactionHandler(stack);
    return stack;
  }

  /**
   * Calls the server's logger, then every decorator. A decorator that throws, such as a failure
   * probe, does not hide the statement from the decorators after it; the first failure is rethrown
   * once all of them have seen the statement.
   */
  private static final class SqlLoggerStack implements SqlLogger {
    private final SqlLogger base;
    private final List<SqlLogger> loggers = new CopyOnWriteArrayList<>();

    SqlLoggerStack(final SqlLogger base) {
      this.base = base;
    }

    @Override
    public void logBeforeExecution(final StatementContext context) {
      tellEach(logger -> logger.logBeforeExecution(context));
    }

    @Override
    public void logAfterExecution(final StatementContext context) {
      tellEach(logger -> logger.logAfterExecution(context));
    }

    @Override
    public void logException(final StatementContext context, final SQLException exception) {
      tellEach(logger -> logger.logException(context, exception));
    }

    private void tellEach(final Consumer<SqlLogger> event) {
      RuntimeException failure = tell(base, event, null);
      for (final SqlLogger logger : loggers) {
        failure = tell(logger, event, failure);
      }
      if (failure != null) {
        throw failure;
      }
    }

    private static RuntimeException tell(
        final SqlLogger logger, final Consumer<SqlLogger> event, final RuntimeException earlier) {
      RuntimeException failure = earlier;
      try {
        event.accept(logger);
      } catch (final RuntimeException thrown) {
        if (earlier == null) {
          failure = thrown;
        } else {
          earlier.addSuppressed(thrown);
        }
      }
      return failure;
    }
  }

  private static final class TransactionStack extends DelegatingTransactionHandler {
    private final List<TransactionListener> listeners = new CopyOnWriteArrayList<>();

    TransactionStack(final TransactionHandler base) {
      super(base);
    }

    @Override
    public TransactionHandler specialize(final Handle handle) throws SQLException {
      return new DelegatingTransactionHandler(getDelegate().specialize(handle)) {
        @Override
        public void commit(final Handle committed) {
          super.commit(committed);
          listeners.forEach(TransactionListener::committed);
        }

        @Override
        public void rollback(final Handle rolledBack) {
          super.rollback(rolledBack);
          listeners.forEach(TransactionListener::rolledBack);
        }
      };
    }
  }
}
