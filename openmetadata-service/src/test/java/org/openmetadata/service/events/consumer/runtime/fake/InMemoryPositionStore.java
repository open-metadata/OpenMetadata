package org.openmetadata.service.events.consumer.runtime.fake;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.openmetadata.service.events.consumer.api.ConsumerKey;
import org.openmetadata.service.events.consumer.api.TurnTransaction;
import org.openmetadata.service.events.consumer.runtime.port.ConsumerPosition;
import org.openmetadata.service.events.consumer.runtime.port.PositionStore;

/** {@link PositionStore} over the fake database; writes go through the fenced transaction. */
public final class InMemoryPositionStore implements PositionStore {
  private final FakeDatabase database;

  public InMemoryPositionStore(FakeDatabase database) {
    this.database = database;
  }

  @Override
  public List<ConsumerPosition> readAll() {
    database.lock.lock();
    try {
      List<ConsumerPosition> all = new ArrayList<>();
      database.positions.forEach((key, offset) -> all.add(new ConsumerPosition(key, offset)));
      return all;
    } finally {
      database.lock.unlock();
    }
  }

  @Override
  public Optional<Long> position(ConsumerKey key) {
    return Optional.ofNullable(database.position(key));
  }

  @Override
  public void startAt(ConsumerKey key, long offset) {
    database.lock.lock();
    try {
      database.positions.putIfAbsent(key, offset);
    } finally {
      database.lock.unlock();
    }
  }

  @Override
  public void commit(TurnTransaction tx, ConsumerKey key, long offset) {
    InMemoryTurnTransaction.of(tx).stage(() -> database.positions.merge(key, offset, Math::max));
  }

  @Override
  public void noteOpening(TurnTransaction tx, ConsumerKey key, long position) {
    InMemoryTurnTransaction.of(tx)
        .stage(
            () -> {
              long[] note = database.openingNotes.get(key);
              long attempts = note != null && note[0] == position ? note[1] + 1 : 1;
              database.openingNotes.put(key, new long[] {position, attempts});
            });
  }

  @Override
  public void clearOpening(TurnTransaction tx, ConsumerKey key) {
    InMemoryTurnTransaction.of(tx).stage(() -> database.openingNotes.remove(key));
  }

  @Override
  public int interruptedAttempts(ConsumerKey key) {
    database.lock.lock();
    try {
      long[] note = database.openingNotes.get(key);
      Long position = database.positions.get(key);
      return note != null && position != null && note[0] == position ? (int) note[1] : 0;
    } finally {
      database.lock.unlock();
    }
  }

  @Override
  public void recordTurnEnd(TurnTransaction tx, ConsumerKey key, String server) {
    InMemoryTurnTransaction.of(tx)
        .stage(
            () -> {
              FakeDatabase.ClaimRowState row = database.claims.get(key);
              if (row != null) {
                row.lastTurnEndedAt = database.now();
                row.lastTurnBy = server;
              }
            });
  }

  @Override
  public Optional<Instant> previousRun(ConsumerKey key) {
    database.lock.lock();
    try {
      FakeDatabase.ClaimRowState row = database.claims.get(key);
      return Optional.ofNullable(row == null ? null : row.lastTurnEndedAt)
          .map(Instant::ofEpochMilli);
    } finally {
      database.lock.unlock();
    }
  }
}
