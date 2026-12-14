package org.openmetadata.service.events.consumer.runtime.fake;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import org.openmetadata.service.events.consumer.api.ConsumerKey;
import org.openmetadata.service.events.consumer.runtime.port.ClaimRow;
import org.openmetadata.service.events.consumer.runtime.port.ClaimStore;
import org.openmetadata.service.events.consumer.runtime.port.TurnClaim;

/** {@link ClaimStore} over the fake database. */
public final class InMemoryClaimStore implements ClaimStore {
  private final FakeDatabase database;
  private final Duration lease;
  private final Map<Class<?>, Function<InMemoryTurnTransaction, ?>> daos =
      new ConcurrentHashMap<>();

  public InMemoryClaimStore(FakeDatabase database, Duration lease) {
    this.database = database;
    this.lease = lease;
  }

  /**
   * A fake data access object that fenced work can attach, opened over the transaction it joins: it
   * stages its writes there, so a work that throws leaves none of them, as a rollback would.
   */
  public <D> void register(Class<D> daoType, Function<InMemoryTurnTransaction, D> openedIn) {
    daos.put(daoType, openedIn);
  }

  @Override
  public void ensure(Collection<ConsumerKey> keys) {
    database.lock.lock();
    try {
      keys.forEach(
          key -> database.claims.computeIfAbsent(key, k -> new FakeDatabase.ClaimRowState()));
    } finally {
      database.lock.unlock();
    }
  }

  @Override
  public void delete(ConsumerKey key) {
    database.lock.lock();
    try {
      database.claims.remove(key);
    } finally {
      database.lock.unlock();
    }
  }

  @Override
  public Optional<TurnClaim> take(ConsumerKey key) {
    database.lock.lock();
    try {
      FakeDatabase.ClaimRowState row = database.claims.get(key);
      Optional<TurnClaim> taken = Optional.empty();
      if (row != null && !row.paused && (row.token == null || row.leaseUntil < database.now())) {
        row.token = UUID.randomUUID().toString();
        row.leaseUntil = database.now() + lease.toMillis();
        taken = Optional.of(new InMemoryTurnClaim(database, key, row.token, lease, daos));
      }
      return taken;
    } finally {
      database.lock.unlock();
    }
  }

  @Override
  public List<ConsumerKey> dueTimed(Map<ConsumerKey, Duration> intervals) {
    database.lock.lock();
    try {
      List<ConsumerKey> due = new ArrayList<>();
      intervals.forEach(
          (key, interval) -> {
            FakeDatabase.ClaimRowState row = database.claims.get(key);
            if (row != null
                && (row.lastTurnEndedAt == null
                    || row.lastTurnEndedAt + interval.toMillis() <= database.now())) {
              due.add(key);
            }
          });
      return due;
    } finally {
      database.lock.unlock();
    }
  }

  @Override
  public void setPaused(ConsumerKey key, boolean paused) {
    database.lock.lock();
    try {
      FakeDatabase.ClaimRowState row = database.claims.get(key);
      if (row != null) {
        row.paused = paused;
      }
    } finally {
      database.lock.unlock();
    }
  }

  @Override
  public List<ClaimRow> readAll() {
    database.lock.lock();
    try {
      List<ClaimRow> rows = new ArrayList<>();
      database.claims.forEach(
          (key, row) ->
              rows.add(
                  new ClaimRow(
                      key,
                      row.token != null && row.leaseUntil >= database.now(),
                      row.paused,
                      Optional.ofNullable(row.lastTurnEndedAt).map(Instant::ofEpochMilli),
                      Optional.ofNullable(row.lastTurnBy))));
      return rows;
    } finally {
      database.lock.unlock();
    }
  }
}
