package org.openmetadata.service.apps.bundles.searchIndex;

import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import lombok.extern.slf4j.Slf4j;

/**
 * Shared by the bulk processors of one sink. When a cluster write block refuses a write, the latch
 * trips: every later bulk of that sink fails without being sent, and the listener hears about it
 * once. A sink nobody armed never trips, so live indexing keeps sending once the block is lifted.
 */
@Slf4j
final class ClusterWriteBlockLatch {
  private final AtomicReference<String> blockReason = new AtomicReference<>();
  private volatile Consumer<String> listener;

  void arm(Consumer<String> blockListener) {
    this.listener = blockListener;
  }

  /**
   * Records the block. The listener runs on its own virtual thread because the caller is the search
   * client's response thread, and failing a job means database writes and stopping workers.
   */
  void trip(String reason) {
    Consumer<String> current = listener;
    if (current != null && blockReason.compareAndSet(null, reason)) {
      LOG.error("Search cluster refused writes; failing further bulks of this sink: {}", reason);
      Thread.ofVirtual().name("reindex-write-block").start(() -> current.accept(reason));
    }
  }

  /** The block that tripped this latch, or null while bulks may still be sent. */
  String blockedReason() {
    return blockReason.get();
  }
}
