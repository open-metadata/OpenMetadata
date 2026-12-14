package org.openmetadata.it.alerts.runtime;

import java.time.Duration;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.Jdbi;
import org.openmetadata.it.util.ScratchSchema;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.service.events.consumer.api.ConsumerKey;
import org.openmetadata.service.events.consumer.runtime.store.ConsumerStoreDao;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.locator.ConnectionType;

/**
 * The runtime's tables on a copy of their own, for the store and two-server tests: claims,
 * positions, the change event log, and the users a people-only read leaves out when they are bots.
 */
final class RuntimeScratch {
  private RuntimeScratch() {}

  static ScratchSchema open() {
    return ScratchSchema.cloning(
        "consumer_claim", "change_event_consumers", "change_event", "user_entity");
  }

  /** Waits until every lease taken on {@code key} has expired on the database's clock. */
  static void awaitLeaseExpiry(Jdbi jdbi, ConsumerKey key) {
    Awaitility.await("the lease on " + key.value() + " to expire")
        .atMost(Duration.ofSeconds(30))
        .pollInterval(Duration.ofMillis(200))
        .until(() -> leaseUntil(jdbi, key) < databaseNow(jdbi));
  }

  static long databaseNow(Jdbi jdbi) {
    return jdbi.withExtension(ConsumerStoreDao.class, ConsumerStoreDao::databaseNow);
  }

  /** When the lease on {@code key} runs out on the database's clock, or 0 when none is taken. */
  static long leaseUntil(Jdbi jdbi, ConsumerKey key) {
    return jdbi.withHandle(
        handle ->
            handle
                .createQuery(
                    "SELECT COALESCE(leaseUntil, 0) FROM consumer_claim WHERE consumerKey = :key")
                .bind("key", key.value())
                .mapTo(Long.class)
                .findOne()
                .orElse(0L));
  }

  /** Stores a change event row and returns its offset. */
  static long append(ScratchSchema copy, String entityType, String author, String json) {
    String event =
        "{\"id\":\"%s\",\"eventType\":\"entityUpdated\",\"entityType\":\"%s\",\"userName\":\"%s\",\"timestamp\":%d,\"payload\":%s}"
            .formatted(UUID.randomUUID(), entityType, author, System.currentTimeMillis(), json);
    return copy.jdbi()
        .withHandle(handle -> insert(handle, copy.dialect() == ConnectionType.MYSQL, event));
  }

  /** Stores a bot user, the row a people-only read looks its authors up in. */
  static void storeBot(ScratchSchema copy, String name) {
    User bot =
        new User()
            .withId(UUID.randomUUID())
            .withName(name)
            .withFullyQualifiedName(name)
            .withEmail(name + "@scratch.local")
            .withIsBot(true)
            .withDeleted(false)
            .withVersion(0.1)
            .withUpdatedAt(System.currentTimeMillis())
            .withUpdatedBy("admin");
    copy.jdbi().onDemand(CollectionDAO.UserDAO.class).insert(bot, name);
  }

  private static long insert(Handle handle, boolean mysql, String event) {
    return mysql
        ? handle
            .createUpdate("INSERT INTO change_event (json, bytes) VALUES (:json, :bytes)")
            .bind("json", event)
            .bind("bytes", event.length())
            .executeAndReturnGeneratedKeys()
            .mapTo(Long.class)
            .one()
        : handle
            .createQuery(
                "INSERT INTO change_event (json, bytes) VALUES (CAST(:json AS jsonb), :bytes) RETURNING \"offset\"")
            .bind("json", event)
            .bind("bytes", event.length())
            .mapTo(Long.class)
            .one();
  }
}
