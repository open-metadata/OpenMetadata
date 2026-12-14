package org.openmetadata.service.events.consumer.runtime.port;

import org.openmetadata.service.events.consumer.api.ConsumerKey;
import org.openmetadata.service.events.consumer.api.FencedWork;
import org.openmetadata.service.events.consumer.api.LeaseLost;

/**
 * A lease taken for one turn. Every commit is fenced: it locks the claim row, compares the token
 * with its own, runs the work and commits, or rolls back and throws {@link LeaseLost}. Nothing is
 * held between statements.
 */
public interface TurnClaim extends AutoCloseable {
  ConsumerKey key();

  /** One short transaction, the token checked. */
  <T> T commit(FencedWork<T> work) throws LeaseLost;

  /** As {@link #commit}, and also clears the token and records when and where the turn ended. */
  void commitFinal(FencedWork<Void> work, String server) throws LeaseLost;

  /** Called by the renewer only: moves the lease's expiry forward, on the database's clock. */
  void renew() throws LeaseLost;

  /** True once a renewal or a commit found the token gone. */
  boolean lost();

  /** Clears the token if this turn still holds it. */
  @Override
  void close();
}
