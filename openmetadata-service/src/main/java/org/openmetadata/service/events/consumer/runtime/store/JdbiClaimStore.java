package org.openmetadata.service.events.consumer.runtime.store;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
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

/** {@link ClaimStore} on the {@code consumer_claim} table, one short statement at a time. */
public final class JdbiClaimStore implements ClaimStore {
  private final Jdbi jdbi;
  private final Duration lease;

  public JdbiClaimStore(Jdbi jdbi, Duration lease) {
    this.jdbi = jdbi;
    this.lease = lease;
  }

  @Override
  public void ensure(Collection<ConsumerKey> keys) {
    jdbi.useExtension(
        ConsumerStoreDao.class, dao -> keys.forEach(key -> dao.insertClaimIfAbsent(key.value())));
  }

  @Override
  public void delete(ConsumerKey key) {
    jdbi.useExtension(ConsumerStoreDao.class, dao -> dao.deleteClaim(key.value()));
  }

  @Override
  public Optional<TurnClaim> take(ConsumerKey key) {
    String token = UUID.randomUUID().toString();
    int taken =
        jdbi.withExtension(
            ConsumerStoreDao.class, dao -> dao.take(key.value(), token, lease.toMillis()));
    return taken == 1 ? Optional.of(new JdbiTurnClaim(jdbi, key, token, lease)) : Optional.empty();
  }

  @Override
  public List<ConsumerKey> dueTimed(Map<ConsumerKey, Duration> intervals) {
    List<ConsumerKey> due = new ArrayList<>();
    if (!intervals.isEmpty()) {
      List<String> keys = intervals.keySet().stream().map(ConsumerKey::value).toList();
      for (ConsumerStoreDao.ClaimRecord row :
          jdbi.withExtension(ConsumerStoreDao.class, dao -> dao.listClaimsIn(keys))) {
        ConsumerKey key = new ConsumerKey(row.consumerKey());
        if (row.lastTurnEndedAt() == null
            || row.lastTurnEndedAt() + intervals.get(key).toMillis() <= row.databaseNow()) {
          due.add(key);
        }
      }
    }
    return due;
  }

  @Override
  public void setPaused(ConsumerKey key, boolean paused) {
    jdbi.useExtension(ConsumerStoreDao.class, dao -> dao.setPaused(key.value(), paused));
  }

  @Override
  public List<ClaimRow> readAll() {
    return jdbi.withExtension(ConsumerStoreDao.class, ConsumerStoreDao::listClaims).stream()
        .map(
            row ->
                new ClaimRow(
                    new ConsumerKey(row.consumerKey()),
                    row.running(),
                    row.paused(),
                    Optional.ofNullable(row.lastTurnEndedAt()).map(Instant::ofEpochMilli),
                    Optional.ofNullable(row.lastTurnBy())))
        .toList();
  }
}
