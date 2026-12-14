package org.openmetadata.service.events.consumer.runtime.store;

import java.time.Duration;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.Jdbi;
import org.openmetadata.service.events.consumer.api.ConsumerKey;
import org.openmetadata.service.events.consumer.api.FencedWork;
import org.openmetadata.service.events.consumer.api.LeaseLost;
import org.openmetadata.service.events.consumer.runtime.port.TurnClaim;

/**
 * A lease on one claim row. Each commit is one short transaction: it locks the claim row while the
 * token is still this turn's, runs the work on the same handle, and commits; the claim row is
 * always the first row it locks.
 */
final class JdbiTurnClaim implements TurnClaim {
  private final Jdbi jdbi;
  private final ConsumerKey key;
  private final String token;
  private final Duration lease;
  private volatile boolean lost;

  JdbiTurnClaim(Jdbi jdbi, ConsumerKey key, String token, Duration lease) {
    this.jdbi = jdbi;
    this.key = key;
    this.token = token;
    this.lease = lease;
  }

  @Override
  public ConsumerKey key() {
    return key;
  }

  @Override
  public <T> T commit(FencedWork<T> work) throws LeaseLost {
    return inFencedTransaction(handle -> work.run(new JdbiTurnTransaction(handle)));
  }

  @Override
  public void commitFinal(FencedWork<Void> work, String server) throws LeaseLost {
    inFencedTransaction(
        handle -> {
          work.run(new JdbiTurnTransaction(handle));
          handle.attach(ConsumerStoreDao.class).endTurn(key.value(), token, server);
          return null;
        });
  }

  @Override
  public void renew() throws LeaseLost {
    int renewed =
        jdbi.withExtension(
            ConsumerStoreDao.class, dao -> dao.renew(key.value(), token, lease.toMillis()));
    if (renewed != 1) {
      throw lostLease();
    }
  }

  @Override
  public boolean lost() {
    return lost;
  }

  @Override
  public void close() {
    if (!lost) {
      jdbi.useExtension(ConsumerStoreDao.class, dao -> dao.release(key.value(), token));
    }
  }

  private <T> T inFencedTransaction(HandleWork<T> work) throws LeaseLost {
    try {
      return jdbi.inTransaction(handle -> fenced(handle, work));
    } catch (LeaseLost | RuntimeException e) {
      throw e;
    } catch (Exception e) {
      throw new IllegalStateException("A fenced commit of " + key.value() + " failed", e);
    }
  }

  private <T> T fenced(Handle handle, HandleWork<T> work) throws Exception {
    if (handle.attach(ConsumerStoreDao.class).lockIfHeld(key.value(), token).isEmpty()) {
      throw lostLease();
    }
    return work.run(handle);
  }

  private LeaseLost lostLease() {
    lost = true;
    return new LeaseLost("The lease on " + key.value() + " is held by another turn or gone");
  }

  /** Work on the fenced transaction's handle, once the claim row is locked. */
  @FunctionalInterface
  private interface HandleWork<T> {
    T run(Handle handle) throws Exception;
  }
}
