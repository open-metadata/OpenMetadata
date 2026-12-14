package org.openmetadata.it.governance.trigger;

import java.util.function.Consumer;
import org.junit.jupiter.api.AutoClose;
import org.openmetadata.it.util.ScratchSchema;
import org.openmetadata.service.events.consumer.api.TurnTransaction;
import org.openmetadata.service.governance.workflows.trigger.JdbiPendingStarts;
import org.openmetadata.service.governance.workflows.trigger.PendingStarts;
import org.openmetadata.service.governance.workflows.trigger.PendingStartsContract;

/**
 * The pending starts' promises on a copy of {@code workflow_pending_start}. The server's own retrier
 * of pending starts never sees the copy, so nothing needs pausing.
 */
class JdbiPendingStartsIT extends PendingStartsContract {
  @AutoClose private final ScratchSchema copy = ScratchSchema.cloning("workflow_pending_start");
  private final JdbiPendingStarts pending = new JdbiPendingStarts(copy.jdbi());

  @Override
  protected PendingStarts pending() {
    return pending;
  }

  @Override
  protected void inTransaction(Consumer<TurnTransaction> work) {
    copy.jdbi().useTransaction(handle -> work.accept(handle::attach));
  }
}
