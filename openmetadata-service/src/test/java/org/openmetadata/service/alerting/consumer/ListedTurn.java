package org.openmetadata.service.alerting.consumer;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.events.consumer.api.FencedWork;
import org.openmetadata.service.events.consumer.api.Interest;
import org.openmetadata.service.events.consumer.api.Lease;
import org.openmetadata.service.events.consumer.api.LeaseLost;
import org.openmetadata.service.events.consumer.api.LogEvent;
import org.openmetadata.service.events.consumer.api.LogTurn;
import org.openmetadata.service.events.consumer.runtime.fake.FakeCommits;

/**
 * A turn over a list of events: it hands out those its interest takes, as the runtime's read does,
 * records how many each read handed out and every commit, and commits through the fake database's
 * transaction. It holds its lease, unless the test says its commit finds it lost, and asks to stop
 * only when the test says so.
 */
final class ListedTurn implements LogTurn {
  final List<Long> commits = new ArrayList<>();
  final List<Integer> reads = new ArrayList<>();
  private final List<LogEvent> events;
  private final Interest interest;
  private BooleanSupplier stop = () -> false;
  private boolean leaseLostAtCommit;
  private long cursor;

  ListedTurn(List<LogEvent> events, Interest interest) {
    this.events = events;
    this.interest = interest;
  }

  /** Asks to stop once {@code stop} answers true. */
  ListedTurn stoppingWhen(BooleanSupplier stop) {
    this.stop = stop;
    return this;
  }

  /**
   * Holds its lease through the sends, then finds at its first commit that another server took the
   * alert: the commit fails with {@link LeaseLost}.
   */
  ListedTurn losingTheLeaseAtCommit() {
    this.leaseLostAtCommit = true;
    return this;
  }

  /** {@code count} events of {@code entityType} created by alice, at offsets from 1. */
  static List<LogEvent> created(String entityType, int count) {
    List<LogEvent> created = new ArrayList<>();
    for (long offset = 1; offset <= count; offset++) {
      ChangeEvent event =
          new ChangeEvent()
              .withId(UUID.randomUUID())
              .withEventType(EventType.ENTITY_CREATED)
              .withEntityType(entityType)
              .withEntityId(UUID.randomUUID())
              .withUserName("alice")
              .withTimestamp(1L);
      created.add(
          new LogEvent(
              offset,
              entityType,
              "entityCreated",
              "alice",
              Instant.EPOCH,
              JsonUtils.pojoToJson(event)));
    }
    return created;
  }

  @Override
  public Lease lease() {
    return () -> true;
  }

  @Override
  public boolean shouldStop() {
    return stop.getAsBoolean();
  }

  @Override
  public <T> T fenced(FencedWork<T> work) throws LeaseLost {
    return commit(cursor, work);
  }

  @Override
  public List<LogEvent> read(int maxEvents) {
    List<LogEvent> read =
        events.stream()
            .filter(event -> event.offset() > cursor)
            .filter(event -> takes(event.entityType()))
            .limit(maxEvents)
            .toList();
    reads.add(read.size());
    cursor = read.isEmpty() ? cursor : read.getLast().offset();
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
  public <T> T commit(long offset, FencedWork<T> work) throws LeaseLost {
    if (leaseLostAtCommit) {
      throw new LeaseLost("another server holds the alert");
    }
    try {
      T result = FakeCommits.commit(work);
      commits.add(offset);
      return result;
    } catch (RuntimeException e) {
      throw e;
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  @Override
  public void rewindTo(long offset) {
    cursor = offset;
  }
}
