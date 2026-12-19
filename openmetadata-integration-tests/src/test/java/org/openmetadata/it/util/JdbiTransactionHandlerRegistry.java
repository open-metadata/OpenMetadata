package org.openmetadata.it.util;

import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.WeakHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.core.transaction.DelegatingTransactionHandler;
import org.jdbi.v3.core.transaction.TransactionHandler;

/**
 * Thread-safe registry that multiplexes test transaction listeners on a shared {@link Jdbi}
 * instance so concurrent tests never corrupt each other's {@link TransactionHandler} chain on
 * interleaved close.
 */
public final class JdbiTransactionHandlerRegistry {

  private static final Object LOCK = new Object();
  // Keyed weakly by Jdbi so short-lived test instances are garbage-collected once closed.
  private static final Map<Jdbi, MultiplexingTransactionHandler> REGISTRATIONS =
      new WeakHashMap<>();

  private JdbiTransactionHandlerRegistry() {}

  public interface TransactionListener {
    default void onCommit() {}

    default void onRollback() {}
  }

  public static Registration register(final Jdbi jdbi, final TransactionListener listener) {
    Objects.requireNonNull(jdbi, "jdbi");
    Objects.requireNonNull(listener, "listener");
    final MultiplexingTransactionHandler multiplexer;
    synchronized (LOCK) {
      multiplexer =
          REGISTRATIONS.computeIfAbsent(
              jdbi,
              target -> {
                final TransactionHandler original = target.getTransactionHandler();
                final MultiplexingTransactionHandler installed =
                    new MultiplexingTransactionHandler(original);
                target.setTransactionHandler(installed);
                return installed;
              });
      multiplexer.add(listener);
    }
    return new Registration(jdbi, multiplexer, listener);
  }

  private static void unregister(
      final Jdbi jdbi,
      final MultiplexingTransactionHandler multiplexer,
      final TransactionListener listener) {
    synchronized (LOCK) {
      multiplexer.remove(listener);
      if (multiplexer.isEmpty() && REGISTRATIONS.get(jdbi) == multiplexer) {
        REGISTRATIONS.remove(jdbi);
        jdbi.setTransactionHandler(multiplexer.original());
      }
    }
  }

  public static final class Registration implements AutoCloseable {
    private final Jdbi jdbi;
    private final MultiplexingTransactionHandler multiplexer;
    private final TransactionListener listener;
    private final AtomicBoolean closed = new AtomicBoolean();

    private Registration(
        final Jdbi jdbi,
        final MultiplexingTransactionHandler multiplexer,
        final TransactionListener listener) {
      this.jdbi = jdbi;
      this.multiplexer = multiplexer;
      this.listener = listener;
    }

    @Override
    public void close() {
      if (closed.compareAndSet(false, true)) {
        unregister(jdbi, multiplexer, listener);
      }
    }
  }

  private static final class MultiplexingTransactionHandler extends DelegatingTransactionHandler {
    private final List<TransactionListener> listeners = new CopyOnWriteArrayList<>();

    private MultiplexingTransactionHandler(final TransactionHandler delegate) {
      super(delegate);
    }

    private void add(final TransactionListener listener) {
      listeners.add(listener);
    }

    private void remove(final TransactionListener listener) {
      listeners.remove(listener);
    }

    private boolean isEmpty() {
      return listeners.isEmpty();
    }

    private TransactionHandler original() {
      return getDelegate();
    }

    @Override
    public TransactionHandler specialize(final Handle handle) throws SQLException {
      return new DelegatingTransactionHandler(getDelegate().specialize(handle)) {
        @Override
        public void commit(final Handle committed) {
          super.commit(committed);
          for (final TransactionListener listener : listeners) {
            listener.onCommit();
          }
        }

        @Override
        public void rollback(final Handle rolledBack) {
          super.rollback(rolledBack);
          for (final TransactionListener listener : listeners) {
            listener.onRollback();
          }
        }
      };
    }
  }
}
