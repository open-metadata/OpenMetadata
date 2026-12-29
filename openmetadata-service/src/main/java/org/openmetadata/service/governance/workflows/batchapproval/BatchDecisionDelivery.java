package org.openmetadata.service.governance.workflows.batchapproval;

import java.util.Collection;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.service.governance.workflows.WorkflowHandler;

/**
 * Wakes the batches whose entities are all decided, off the request that decided them. Delivery is
 * a nudge, not the guarantee: a batch also rechecks its items on a timer, so a message lost to a
 * restart or a full queue only delays it.
 */
@Slf4j
final class BatchDecisionDelivery {
  private static final int QUEUE_SIZE = 10_000;
  private static final ExecutorService DELIVERY =
      new ThreadPoolExecutor(
          1,
          1,
          0L,
          TimeUnit.MILLISECONDS,
          new LinkedBlockingQueue<>(QUEUE_SIZE),
          runnable -> {
            Thread thread = new Thread(runnable, "batch-approval-delivery");
            thread.setDaemon(true);
            return thread;
          },
          (runnable, executor) ->
              LOG.warn("Batch approval delivery queue is full; batches wake on their recheck"));

  private BatchDecisionDelivery() {}

  static void wake(Collection<String> batchProcessInstanceIds) {
    batchProcessInstanceIds.forEach(batch -> DELIVERY.execute(() -> deliver(batch)));
  }

  private static void deliver(String batchProcessInstanceId) {
    try {
      WorkflowHandler.getInstance().deliverBatchDecision(batchProcessInstanceId);
    } catch (RuntimeException e) {
      LOG.warn(
          "Batch {} was not woken; it resumes on its recheck: {}",
          batchProcessInstanceId,
          e.getMessage());
    }
  }
}
