package org.openmetadata.service.events.consumer.runtime;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Iterator;
import java.util.Optional;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Two first-in-first-out queues: fresh, for consumers that had caught up and found new work, and
 * backlog, for consumers whose last turn used its whole time. A reserved worker takes only system
 * consumers; the others take by the {@link TurnOrder}.
 */
public final class RunQueues {
  enum Queue {
    FRESH,
    BACKLOG
  }

  record Pick(ConsumerSlot slot, Queue queue) {}

  private final ReentrantLock lock = new ReentrantLock();
  private final Condition waiting = lock.newCondition();
  private final Deque<ConsumerSlot> fresh = new ArrayDeque<>();
  private final Deque<ConsumerSlot> backlog = new ArrayDeque<>();
  private final TurnOrder order;
  private long picks;

  /** Fresh work first, except one pick in {@code backlogShare} goes to the backlog while it waits. */
  public RunQueues(int backlogShare) {
    this.order = TurnOrder.oneIn(backlogShare);
  }

  void add(ConsumerSlot slot, Queue queue) {
    lock.lock();
    try {
      (queue == Queue.FRESH ? fresh : backlog).addLast(slot);
      waiting.signalAll();
    } finally {
      lock.unlock();
    }
  }

  /** The next consumer for a worker, waiting at most {@code patience}; empty if none came. */
  Optional<Pick> take(boolean systemOnly, Duration patience) throws InterruptedException {
    lock.lock();
    try {
      Optional<Pick> pick = next(systemOnly);
      long left = patience.toNanos();
      while (pick.isEmpty() && left > 0) {
        left = waiting.awaitNanos(left);
        pick = next(systemOnly);
      }
      return pick;
    } finally {
      lock.unlock();
    }
  }

  private Optional<Pick> next(boolean systemOnly) {
    return systemOnly ? firstSystem() : byOrder();
  }

  private Optional<Pick> byOrder() {
    Optional<Pick> pick = Optional.empty();
    if (!fresh.isEmpty() || !backlog.isEmpty()) {
      boolean fromBacklog = order.fromBacklog(picks++, !fresh.isEmpty(), !backlog.isEmpty());
      pick =
          fromBacklog
              ? Optional.of(new Pick(backlog.pollFirst(), Queue.BACKLOG))
              : Optional.of(new Pick(fresh.pollFirst(), Queue.FRESH));
    }
    return pick;
  }

  private Optional<Pick> firstSystem() {
    Optional<Pick> pick = removeFirstSystem(fresh).map(slot -> new Pick(slot, Queue.FRESH));
    return pick.isPresent()
        ? pick
        : removeFirstSystem(backlog).map(slot -> new Pick(slot, Queue.BACKLOG));
  }

  private static Optional<ConsumerSlot> removeFirstSystem(Deque<ConsumerSlot> queue) {
    Optional<ConsumerSlot> found = Optional.empty();
    Iterator<ConsumerSlot> slots = queue.iterator();
    while (found.isEmpty() && slots.hasNext()) {
      ConsumerSlot slot = slots.next();
      if (slot.system()) {
        slots.remove();
        found = Optional.of(slot);
      }
    }
    return found;
  }
}
