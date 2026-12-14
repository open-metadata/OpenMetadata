package org.openmetadata.service.events.consumer.runtime.store;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.jdbi.v3.core.Jdbi;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.events.consumer.api.ConsumerKey;
import org.openmetadata.service.events.consumer.api.TurnTransaction;
import org.openmetadata.service.events.consumer.runtime.port.ConsumerPosition;
import org.openmetadata.service.events.consumer.runtime.port.PositionStore;

/**
 * Positions in {@code change_event_consumers}, under the extension every alert's position already
 * uses, keyed by the consumer's key; the in-progress note beside it. Keys are at most 36
 * characters, the width of that table's id.
 */
public final class JdbiPositionStore implements PositionStore {
  static final int LONGEST_KEY = 36;
  private static final String CURRENT_OFFSET = "currentOffset";
  private static final String STARTING_OFFSET = "startingOffset";
  private static final String OFFSET = "offset";
  private static final String ATTEMPTS = "attempts";
  private static final String TIMESTAMP = "timestamp";

  private final Jdbi jdbi;

  public JdbiPositionStore(Jdbi jdbi) {
    this.jdbi = jdbi;
  }

  @Override
  public List<ConsumerPosition> readAll() {
    return jdbi.withExtension(ConsumerStoreDao.class, ConsumerStoreDao::listPositions).stream()
        .map(
            row ->
                new ConsumerPosition(
                    new ConsumerKey(row.id()),
                    JsonUtils.readTree(row.json()).path(CURRENT_OFFSET).asLong()))
        .toList();
  }

  @Override
  public Optional<Long> position(ConsumerKey key) {
    return jdbi.withExtension(
            ConsumerStoreDao.class, dao -> dao.extension(storedKey(key), ConsumerStoreDao.POSITION))
        .map(json -> JsonUtils.readTree(json).path(CURRENT_OFFSET).asLong());
  }

  @Override
  public void startAt(ConsumerKey key, long offset) {
    String json =
        JsonUtils.getObjectNode()
            .put(CURRENT_OFFSET, offset)
            .put(STARTING_OFFSET, offset)
            .put(TIMESTAMP, System.currentTimeMillis())
            .toString();
    jdbi.useExtension(
        ConsumerStoreDao.class, dao -> dao.insertPositionIfAbsent(storedKey(key), json));
  }

  @Override
  public void commit(TurnTransaction tx, ConsumerKey key, long offset) {
    tx.attach(ConsumerStoreDao.class).advancePosition(storedKey(key), offset);
  }

  @Override
  public void noteOpening(TurnTransaction tx, ConsumerKey key, long position) {
    ConsumerStoreDao dao = tx.attach(ConsumerStoreDao.class);
    long attempts =
        attemptsAt(dao.extension(storedKey(key), ConsumerStoreDao.IN_PROGRESS), position);
    ObjectNode note =
        JsonUtils.getObjectNode()
            .put(OFFSET, position)
            .put(ATTEMPTS, attempts + 1)
            .put(TIMESTAMP, System.currentTimeMillis());
    dao.upsertExtension(
        storedKey(key),
        ConsumerStoreDao.IN_PROGRESS,
        ConsumerStoreDao.IN_PROGRESS_SCHEMA,
        note.toString());
  }

  @Override
  public void clearOpening(TurnTransaction tx, ConsumerKey key) {
    tx.attach(ConsumerStoreDao.class).deleteExtension(storedKey(key), ConsumerStoreDao.IN_PROGRESS);
  }

  @Override
  public int interruptedAttempts(ConsumerKey key) {
    return jdbi.withExtension(
        ConsumerStoreDao.class,
        dao -> {
          Optional<String> position = dao.extension(storedKey(key), ConsumerStoreDao.POSITION);
          long at =
              position
                  .map(json -> JsonUtils.readTree(json).path(CURRENT_OFFSET).asLong())
                  .orElse(-1L);
          return (int) attemptsAt(dao.extension(storedKey(key), ConsumerStoreDao.IN_PROGRESS), at);
        });
  }

  @Override
  public void recordTurnEnd(TurnTransaction tx, ConsumerKey key, String server) {
    tx.attach(ConsumerStoreDao.class).recordTurnEnd(key.value(), server);
  }

  @Override
  public Optional<Instant> previousRun(ConsumerKey key) {
    return jdbi.withExtension(ConsumerStoreDao.class, dao -> dao.lastTurnEndedAt(key.value()))
        .map(Instant::ofEpochMilli);
  }

  private static long attemptsAt(Optional<String> note, long position) {
    JsonNode read = note.map(JsonUtils::readTree).orElse(null);
    return read != null && read.path(OFFSET).asLong() == position
        ? read.path(ATTEMPTS).asLong()
        : 0;
  }

  private static String storedKey(ConsumerKey key) {
    if (key.value().length() > LONGEST_KEY) {
      throw new IllegalArgumentException(
          "A consumer key is at most " + LONGEST_KEY + " characters: " + key.value());
    }
    return key.value();
  }
}
