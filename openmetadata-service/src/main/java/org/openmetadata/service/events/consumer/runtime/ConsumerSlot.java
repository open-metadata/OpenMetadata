package org.openmetadata.service.events.consumer.runtime;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.openmetadata.service.events.consumer.api.ChangeEventConsumer;
import org.openmetadata.service.events.consumer.api.ConsumerKey;
import org.openmetadata.service.events.consumer.api.Priority;

/**
 * One consumer's local state on this server. Transitions are compare-and-set, from the scanner and
 * the workers; a consumer is queued at most once on a server, and the lease keeps two servers from
 * running it at once.
 */
final class ConsumerSlot {
  enum State {
    IDLE,
    QUEUED,
    RUNNING,
    PARKED,
    BACKING_OFF
  }

  private final ConsumerKey key;
  private final AtomicReference<ChangeEventConsumer> consumer;
  private final AtomicReference<State> state = new AtomicReference<>(State.IDLE);
  private final AtomicBoolean workSeenWhileRunning = new AtomicBoolean();
  private volatile long waitUntilNanos;
  private volatile int failures;
  private volatile long queuedAtNanos;
  private volatile long behindSinceNanos;

  ConsumerSlot(ChangeEventConsumer consumer) {
    this.key = consumer.key();
    this.consumer = new AtomicReference<>(consumer);
  }

  ConsumerKey key() {
    return key;
  }

  ChangeEventConsumer consumer() {
    return consumer.get();
  }

  void replace(ChangeEventConsumer rebuilt) {
    consumer.set(rebuilt);
  }

  boolean system() {
    return consumer().priority() == Priority.SYSTEM;
  }

  /**
   * Queues the consumer when it is idle, or when its park or backoff is over. Found with work while
   * running, it is noted, so the turn's end queues it again instead of leaving it idle.
   */
  boolean queueIfIdle(long nowNanos) {
    State current = state.get();
    boolean waitOver =
        (current == State.PARKED || current == State.BACKING_OFF) && nowNanos >= waitUntilNanos;
    boolean queued =
        (current == State.IDLE || waitOver) && state.compareAndSet(current, State.QUEUED);
    if (current == State.RUNNING) {
      workSeenWhileRunning.set(true);
    }
    if (queued) {
      queuedAtNanos = nowNanos;
      behindSinceNanos = behindSinceNanos == 0 ? nowNanos : behindSinceNanos;
    }
    return queued;
  }

  /** Whether a park or a backoff is over and the consumer should be queued again. */
  boolean waitIsOver(long nowNanos) {
    State current = state.get();
    return (current == State.PARKED || current == State.BACKING_OFF) && nowNanos >= waitUntilNanos;
  }

  boolean start() {
    workSeenWhileRunning.set(false);
    return state.compareAndSet(State.QUEUED, State.RUNNING);
  }

  long queuedAtNanos() {
    return queuedAtNanos;
  }

  /** The turn ended caught up: idle, or queued again when work arrived while it ran. */
  boolean caughtUp(long nowNanos) {
    failures = 0;
    boolean again = workSeenWhileRunning.getAndSet(false);
    behindSinceNanos = again ? nowNanos : 0;
    state.set(again ? State.QUEUED : State.IDLE);
    queuedAtNanos = nowNanos;
    return again;
  }

  /** The turn ended with work left: back in a queue. */
  void moreWork(long nowNanos) {
    failures = 0;
    queuedAtNanos = nowNanos;
    state.set(State.QUEUED);
  }

  void park(long untilNanos) {
    failures = 0;
    waitUntilNanos = untilNanos;
    state.set(State.PARKED);
  }

  void backOff(long untilNanos) {
    failures++;
    waitUntilNanos = untilNanos;
    state.set(State.BACKING_OFF);
  }

  int failures() {
    return failures;
  }

  /** How long the consumer has had work it has not caught up with. */
  Duration behindFor(long nowNanos) {
    long since = behindSinceNanos;
    return since == 0 ? Duration.ZERO : Duration.ofNanos(nowNanos - since);
  }

  void idle() {
    state.set(State.IDLE);
  }
}
