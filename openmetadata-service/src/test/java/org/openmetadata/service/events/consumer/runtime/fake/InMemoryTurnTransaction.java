package org.openmetadata.service.events.consumer.runtime.fake;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.openmetadata.service.events.consumer.api.TurnTransaction;

/**
 * A fenced transaction over the fake database: writes are staged and applied only when the work
 * returns, as a rolled-back transaction leaves nothing behind. {@link #attach} opens the fake data
 * access objects a test registered, by type, over this transaction, so their writes are staged too.
 */
public final class InMemoryTurnTransaction implements TurnTransaction {
  private final List<Runnable> staged = new ArrayList<>();
  private final Map<Class<?>, Function<InMemoryTurnTransaction, ?>> daos;

  InMemoryTurnTransaction(Map<Class<?>, Function<InMemoryTurnTransaction, ?>> daos) {
    this.daos = daos;
  }

  /** Stages a write, applied with the transaction's commit. */
  public void stage(Runnable write) {
    staged.add(write);
  }

  void apply() {
    staged.forEach(Runnable::run);
  }

  @Override
  public <D> D attach(Class<D> daoType) {
    Function<InMemoryTurnTransaction, ?> openedIn = daos.get(daoType);
    if (openedIn == null) {
      throw new IllegalArgumentException("No fake registered for " + daoType.getName());
    }
    return daoType.cast(openedIn.apply(this));
  }

  /** The fake transaction behind {@code tx}, for a fake that stages its writes in it. */
  public static InMemoryTurnTransaction of(TurnTransaction tx) {
    if (tx instanceof InMemoryTurnTransaction inMemory) {
      return inMemory;
    }
    throw new IllegalArgumentException("Not a transaction of the fake database: " + tx);
  }
}
