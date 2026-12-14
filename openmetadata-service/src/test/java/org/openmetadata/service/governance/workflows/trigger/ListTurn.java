package org.openmetadata.service.governance.workflows.trigger;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.openmetadata.service.events.consumer.api.FencedWork;
import org.openmetadata.service.events.consumer.api.Interest;
import org.openmetadata.service.events.consumer.api.Lease;
import org.openmetadata.service.events.consumer.api.LogEvent;
import org.openmetadata.service.events.consumer.api.LogTurn;
import org.openmetadata.service.events.consumer.api.TurnTransaction;

/**
 * A turn over a fixed list of events, that records its reads, commits and rewinds. Given an interest, it hands
 * out only the events of its types, as the runtime does.
 */
final class ListTurn implements LogTurn {
  final List<Long> commits = new ArrayList<>();
  final List<Long> rewinds = new ArrayList<>();
  int reads;
  private final List<LogEvent> events = new ArrayList<>();
  private final Runnable afterFirstRead;
  private boolean readOnce;
  private long cursor;
  private Interest interest = Interest.allTypes();

  /** {@code afterFirstRead} runs once, after the first read that hands out events. */
  ListTurn(Runnable afterFirstRead) {
    this.afterFirstRead = afterFirstRead;
  }

  ListTurn add(String entityType, String json) {
    events.add(
        new LogEvent(
            events.size() + 1L, entityType, "entityCreated", "alice", Instant.now(), json));
    return this;
  }

  /** Reads with this interest, as the runtime reads with the one it asked for at the turn's start. */
  ListTurn readingWith(Interest interest) {
    this.interest = interest;
    return this;
  }

  @Override
  public Lease lease() {
    return () -> true;
  }

  @Override
  public boolean shouldStop() {
    return false;
  }

  @Override
  public <T> T fenced(FencedWork<T> work) {
    return run(work);
  }

  @Override
  public List<LogEvent> read(int maxEvents) {
    reads++;
    List<LogEvent> read =
        events.stream()
            .filter(event -> event.offset() > cursor)
            .filter(event -> takes(event.entityType()))
            .limit(maxEvents)
            .toList();
    cursor = read.isEmpty() ? cursor : read.getLast().offset();
    if (!readOnce && !read.isEmpty()) {
      readOnce = true;
      afterFirstRead.run();
    }
    return read;
  }

  private boolean takes(String type) {
    return switch (interest) {
      case Interest.All all -> true;
      case Interest.Types types -> types.entityTypes().contains(type);
      case Interest.Nothing nothing -> false;
    };
  }

  @Override
  public void commit(long offset) {
    commits.add(offset);
  }

  @Override
  public <T> T commit(long offset, FencedWork<T> work) {
    T result = run(work);
    commits.add(offset);
    return result;
  }

  @Override
  public void rewindTo(long offset) {
    rewinds.add(offset);
    cursor = offset;
  }

  private static <T> T run(FencedWork<T> work) {
    try {
      return work.run(
          new TurnTransaction() {
            @Override
            public <D> D attach(Class<D> daoType) {
              throw new UnsupportedOperationException();
            }
          });
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }
}
