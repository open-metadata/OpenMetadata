package org.openmetadata.service.governance.workflows.trigger;

import java.util.function.Consumer;
import org.openmetadata.service.events.consumer.api.TurnTransaction;

class InMemoryPendingStartsTest extends PendingStartsContract {
  private final InMemoryPendingStarts pending = new InMemoryPendingStarts();

  @Override
  protected PendingStarts pending() {
    return pending;
  }

  // The fake stores at once a start added outside a transaction of the fake database.
  @Override
  protected void inTransaction(Consumer<TurnTransaction> work) {
    work.accept(InMemoryPendingStartsTest::noDao);
  }

  private static <D> D noDao(Class<D> daoType) {
    throw new UnsupportedOperationException("the in-memory store attaches no " + daoType);
  }
}
