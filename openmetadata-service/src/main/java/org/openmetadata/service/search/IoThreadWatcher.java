package org.openmetadata.service.search;

import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import lombok.extern.slf4j.Slf4j;

/**
 * Thread factory for a search client's HTTP I/O threads that remembers when one of them dies.
 *
 * <p>The HTTP client never replaces a dead I/O thread. After one dies (e.g. an {@link
 * OutOfMemoryError} on that thread), the first new connection assigned to it shuts the whole client
 * down, and every search fails until the server restarts. The client's own status changes only at
 * that point, not when the thread dies. A thread that ends normally, on close, is not a death. See
 * ADR:2026-12-11-liveness-fails-when-the-search-client-io-thread-dies.
 */
@Slf4j
public final class IoThreadWatcher {
  private final String threadNamePrefix;
  private final AtomicInteger threadCount = new AtomicInteger();
  private final AtomicBoolean hasDeadThread = new AtomicBoolean();

  public IoThreadWatcher(final String threadNamePrefix) {
    this.threadNamePrefix = threadNamePrefix;
  }

  public ThreadFactory threadFactory() {
    return task -> newDaemonThread(reportingDeath(task));
  }

  public boolean hasDeadThread() {
    return hasDeadThread.get();
  }

  private Thread newDaemonThread(final Runnable task) {
    final Thread thread = new Thread(task, threadNamePrefix + "-" + threadCount.incrementAndGet());
    thread.setDaemon(true);
    return thread;
  }

  private Runnable reportingDeath(final Runnable task) {
    return () -> {
      try {
        task.run();
      } catch (Throwable failure) {
        recordDeath(failure);
        throw failure;
      }
    };
  }

  private void recordDeath(final Throwable failure) {
    // Set before logging: logging allocates and can fail again while the heap is exhausted.
    hasDeadThread.set(true);
    LOG.error(
        "Search client I/O thread {} died; searches fail until the server restarts",
        Thread.currentThread().getName(),
        failure);
  }
}
