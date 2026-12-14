package org.openmetadata.service.events.consumer.runtime.fake;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;
import org.openmetadata.service.events.consumer.api.ConsumerKey;
import org.openmetadata.service.events.consumer.api.LogEvent;

/**
 * The runtime's tables in memory, with a database clock the test moves. Every store over it takes
 * the same lock for each statement, as the database serializes the statements on one row.
 */
public final class FakeDatabase {
  final ReentrantLock lock = new ReentrantLock();
  final Map<ConsumerKey, ClaimRowState> claims = new HashMap<>();
  final Map<ConsumerKey, Long> positions = new HashMap<>();
  final Map<ConsumerKey, long[]> openingNotes = new HashMap<>();
  final List<LogEvent> log = new ArrayList<>();
  final Set<String> bots = new HashSet<>();
  private long nowMillis = 1_000_000L;
  private long nextOffset = 1;

  /** The database's clock, in milliseconds. */
  public long now() {
    lock.lock();
    try {
      return nowMillis;
    } finally {
      lock.unlock();
    }
  }

  public void advance(Duration duration) {
    lock.lock();
    try {
      nowMillis += duration.toMillis();
    } finally {
      lock.unlock();
    }
  }

  /** Stores an event at the next offset and returns that offset. */
  public long append(String entityType, String eventType, String author, String json) {
    lock.lock();
    try {
      long offset = nextOffset++;
      log.add(
          new LogEvent(
              offset, entityType, eventType, author, Instant.ofEpochMilli(nowMillis), json));
      return offset;
    } finally {
      lock.unlock();
    }
  }

  /**
   * Takes the next offset for an insert that has not committed yet: no reader sees it until {@link
   * #commit} stores the event, among the events after it.
   */
  public long reserveOffset() {
    lock.lock();
    try {
      return nextOffset++;
    } finally {
      lock.unlock();
    }
  }

  /** Commits the insert that took {@code offset} earlier, in offset order. */
  public void commit(long offset, String entityType) {
    lock.lock();
    try {
      int before = (int) log.stream().filter(event -> event.offset() < offset).count();
      log.add(
          before,
          new LogEvent(
              offset, entityType, "entityUpdated", "alice", Instant.ofEpochMilli(nowMillis), "{}"));
    } finally {
      lock.unlock();
    }
  }

  /** Leaves a hole in the offsets, as a rolled-back insert does. */
  public void skipOffset() {
    lock.lock();
    try {
      nextOffset++;
    } finally {
      lock.unlock();
    }
  }

  /** Deletes the oldest events, as data retention does. */
  public void deleteUpTo(long offset) {
    lock.lock();
    try {
      log.removeIf(event -> event.offset() <= offset);
    } finally {
      lock.unlock();
    }
  }

  /** Loses one event, as a database failover can lose a recent commit. */
  public void lose(long offset) {
    lock.lock();
    try {
      log.removeIf(event -> event.offset() == offset);
    } finally {
      lock.unlock();
    }
  }

  public void markBot(String userName) {
    lock.lock();
    try {
      bots.add(userName);
    } finally {
      lock.unlock();
    }
  }

  public Long position(ConsumerKey key) {
    lock.lock();
    try {
      return positions.get(key);
    } finally {
      lock.unlock();
    }
  }

  /** One claim row. */
  static final class ClaimRowState {
    String token;
    long leaseUntil;
    Long lastTurnEndedAt;
    String lastTurnBy;
    boolean paused;
  }
}
