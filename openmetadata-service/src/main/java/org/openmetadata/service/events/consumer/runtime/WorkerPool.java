package org.openmetadata.service.events.consumer.runtime;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import lombok.extern.slf4j.Slf4j;

/**
 * Platform threads that run turns. The first {@code reserved} of them take only system consumers,
 * so governance and auditing never wait behind user alerts; system consumers may use the others
 * too. A worker survives anything a turn throws.
 */
@Slf4j
final class WorkerPool {
  private static final Duration PATIENCE = Duration.ofMillis(500);

  private final List<Thread> threads = new ArrayList<>();
  private final RunQueues queues;
  private volatile boolean running = true;

  WorkerPool(RunQueues queues, int workers, int reserved, Consumer<RunQueues.Pick> turn) {
    this.queues = queues;
    for (int i = 0; i < workers; i++) {
      boolean systemOnly = i < reserved;
      Thread thread =
          Thread.ofPlatform()
              .name("change-event-consumer-" + i)
              .daemon(true)
              .unstarted(() -> work(systemOnly, turn));
      threads.add(thread);
    }
  }

  void start() {
    threads.forEach(Thread::start);
  }

  /** Stops taking turns and waits for the running ones, at most {@code grace}. */
  void stop(Duration grace) throws InterruptedException {
    running = false;
    long deadline = System.nanoTime() + grace.toNanos();
    for (Thread thread : threads) {
      thread.join(Math.max(1, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())));
    }
  }

  private void work(boolean systemOnly, Consumer<RunQueues.Pick> turn) {
    while (running) {
      try {
        Optional<RunQueues.Pick> pick = queues.take(systemOnly, PATIENCE);
        pick.ifPresent(turn);
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        running = false;
      } catch (Throwable failed) {
        LOG.error("A change event consumer worker caught a failure and goes on", failed);
      }
    }
  }
}
