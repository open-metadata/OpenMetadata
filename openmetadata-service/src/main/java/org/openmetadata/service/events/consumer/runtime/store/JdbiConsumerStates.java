package org.openmetadata.service.events.consumer.runtime.store;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.jdbi.v3.core.Jdbi;
import org.openmetadata.service.events.consumer.api.ConsumerKey;
import org.openmetadata.service.events.consumer.api.ConsumerStates;
import org.openmetadata.service.events.consumer.api.FencedWork;

/** {@link ConsumerStates} on a consumer's {@code consumer_claim} row. */
public final class JdbiConsumerStates implements ConsumerStates {
  private final Jdbi jdbi;

  public JdbiConsumerStates(Jdbi jdbi) {
    this.jdbi = jdbi;
  }

  @Override
  public Optional<LastTurn> lastTurn(ConsumerKey key) {
    return jdbi
        .withExtension(ConsumerStoreDao.class, dao -> dao.listClaimsIn(List.of(key.value())))
        .stream()
        .filter(row -> row.lastTurnEndedAt() != null)
        .findFirst()
        .map(row -> new LastTurn(Instant.ofEpochMilli(row.lastTurnEndedAt()), row.lastTurnBy()));
  }

  @Override
  public void setPaused(ConsumerKey key, boolean paused) {
    jdbi.useExtension(
        ConsumerStoreDao.class,
        dao -> {
          dao.insertClaimIfAbsent(key.value());
          dao.setPaused(key.value(), paused);
        });
  }

  @Override
  public <T> T forget(ConsumerKey key, FencedWork<T> withIt) {
    try {
      return jdbi.inTransaction(
          handle -> {
            handle.attach(ConsumerStoreDao.class).deleteClaim(key.value());
            return withIt.run(new JdbiTurnTransaction(handle));
          });
    } catch (RuntimeException e) {
      throw e;
    } catch (Exception e) {
      throw new IllegalStateException("Forgetting consumer " + key.value() + " failed", e);
    }
  }
}
