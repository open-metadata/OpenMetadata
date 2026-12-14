package org.openmetadata.service.events.consumer.runtime.fake;

import java.time.Duration;
import java.util.Map;
import java.util.function.Function;
import org.openmetadata.service.events.consumer.api.ConsumerKey;
import org.openmetadata.service.events.consumer.api.FencedWork;
import org.openmetadata.service.events.consumer.api.LeaseLost;
import org.openmetadata.service.events.consumer.runtime.port.TurnClaim;

/** A lease on the fake database: every commit checks the token under the database's lock. */
final class InMemoryTurnClaim implements TurnClaim {
  private final FakeDatabase database;
  private final ConsumerKey key;
  private final String token;
  private final Duration lease;
  private final Map<Class<?>, Function<InMemoryTurnTransaction, ?>> daos;
  private volatile boolean lost;

  InMemoryTurnClaim(
      FakeDatabase database,
      ConsumerKey key,
      String token,
      Duration lease,
      Map<Class<?>, Function<InMemoryTurnTransaction, ?>> daos) {
    this.database = database;
    this.key = key;
    this.token = token;
    this.lease = lease;
    this.daos = daos;
  }

  @Override
  public ConsumerKey key() {
    return key;
  }

  @Override
  public <T> T commit(FencedWork<T> work) throws LeaseLost {
    database.lock.lock();
    try {
      requireHeld();
      InMemoryTurnTransaction tx = new InMemoryTurnTransaction(daos);
      T result = run(work, tx);
      tx.apply();
      return result;
    } finally {
      database.lock.unlock();
    }
  }

  @Override
  public void commitFinal(FencedWork<Void> work, String server) throws LeaseLost {
    database.lock.lock();
    try {
      commit(work);
      FakeDatabase.ClaimRowState row = database.claims.get(key);
      row.token = null;
      row.leaseUntil = 0;
      row.lastTurnEndedAt = database.now();
      row.lastTurnBy = server;
    } finally {
      database.lock.unlock();
    }
  }

  @Override
  public void renew() throws LeaseLost {
    database.lock.lock();
    try {
      requireHeld();
      database.claims.get(key).leaseUntil = database.now() + lease.toMillis();
    } finally {
      database.lock.unlock();
    }
  }

  @Override
  public boolean lost() {
    return lost;
  }

  @Override
  public void close() {
    database.lock.lock();
    try {
      FakeDatabase.ClaimRowState row = database.claims.get(key);
      if (row != null && token.equals(row.token)) {
        row.token = null;
        row.leaseUntil = 0;
      }
    } finally {
      database.lock.unlock();
    }
  }

  private void requireHeld() throws LeaseLost {
    FakeDatabase.ClaimRowState row = database.claims.get(key);
    if (row == null || !token.equals(row.token)) {
      lost = true;
      throw new LeaseLost("The lease on " + key.value() + " is held by another turn or gone");
    }
  }

  private static <T> T run(FencedWork<T> work, InMemoryTurnTransaction tx) {
    try {
      return work.run(tx);
    } catch (RuntimeException e) {
      throw e;
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }
}
