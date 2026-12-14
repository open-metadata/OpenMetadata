package org.openmetadata.service.events.consumer.runtime.store;

import org.jdbi.v3.core.Handle;
import org.openmetadata.service.events.consumer.api.TurnTransaction;

/** A fenced commit's transaction: data access objects attached here run on its handle. */
final class JdbiTurnTransaction implements TurnTransaction {
  private final Handle handle;

  JdbiTurnTransaction(Handle handle) {
    this.handle = handle;
  }

  @Override
  public <D> D attach(Class<D> daoType) {
    return handle.attach(daoType);
  }
}
