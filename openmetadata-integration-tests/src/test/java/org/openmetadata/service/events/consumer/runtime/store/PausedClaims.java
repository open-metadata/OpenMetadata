package org.openmetadata.service.events.consumer.runtime.store;

import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jdbi.v3.core.Jdbi;
import org.openmetadata.service.events.consumer.api.ConsumerKey;
import org.openmetadata.service.events.consumer.runtime.port.ClaimRow;
import org.openmetadata.service.events.consumer.runtime.port.ClaimStore;
import org.openmetadata.service.events.consumer.runtime.port.TurnClaim;
import org.openmetadata.service.jdbi3.locator.ConnectionType;

/**
 * The claim store, except that a paused consumer can still be taken: a test pauses an alert so the
 * server's runtime leaves it alone, and drives its turns itself. A lease another turn holds is
 * still respected.
 */
public final class PausedClaims implements ClaimStore {
  private final Jdbi jdbi;
  private final Duration lease;
  private final ClaimStore stored;
  private final String now;

  public PausedClaims(Jdbi jdbi, Duration lease, ConnectionType dialect) {
    this.jdbi = jdbi;
    this.lease = lease;
    this.stored = new JdbiClaimStore(jdbi, lease);
    this.now =
        dialect == ConnectionType.MYSQL
            ? ConsumerStoreDao.MYSQL_NOW
            : ConsumerStoreDao.POSTGRES_NOW;
  }

  @Override
  public void ensure(Collection<ConsumerKey> keys) {
    stored.ensure(keys);
  }

  @Override
  public void delete(ConsumerKey key) {
    stored.delete(key);
  }

  @Override
  public Optional<TurnClaim> take(ConsumerKey key) {
    String token = UUID.randomUUID().toString();
    int taken =
        jdbi.withHandle(
            handle ->
                handle
                    .createUpdate(
                        "UPDATE consumer_claim SET token = :token, leaseUntil = "
                            + now
                            + " + :leaseMs WHERE consumerKey = :key AND (token IS NULL OR"
                            + " leaseUntil < "
                            + now
                            + ")")
                    .bind("token", token)
                    .bind("leaseMs", lease.toMillis())
                    .bind("key", key.value())
                    .execute());
    return taken == 1 ? Optional.of(new JdbiTurnClaim(jdbi, key, token, lease)) : Optional.empty();
  }

  @Override
  public List<ConsumerKey> dueTimed(Map<ConsumerKey, Duration> intervals) {
    return stored.dueTimed(intervals);
  }

  @Override
  public void setPaused(ConsumerKey key, boolean paused) {
    stored.setPaused(key, paused);
  }

  @Override
  public List<ClaimRow> readAll() {
    return stored.readAll();
  }
}
