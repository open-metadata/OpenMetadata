package org.openmetadata.service.events.consumer.runtime.store;

import static org.openmetadata.service.jdbi3.locator.ConnectionType.MYSQL;
import static org.openmetadata.service.jdbi3.locator.ConnectionType.POSTGRES;

import java.util.List;
import java.util.Optional;
import org.jdbi.v3.sqlobject.config.RegisterConstructorMapper;
import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.customizer.BindList;
import org.jdbi.v3.sqlobject.customizer.Define;
import org.jdbi.v3.sqlobject.statement.SqlQuery;
import org.jdbi.v3.sqlobject.statement.SqlUpdate;
import org.openmetadata.service.events.consumer.api.ConsumerRows;
import org.openmetadata.service.jdbi3.locator.ConnectionAwareSqlQuery;
import org.openmetadata.service.jdbi3.locator.ConnectionAwareSqlUpdate;
import org.openmetadata.service.util.jdbi.BindJson;

/**
 * The runtime's SQL, per database. Every time a lease is set or compared with is the database's
 * own, in milliseconds, so no server's clock decides an expiry. Every statement is short; nothing
 * is held between them.
 */
public interface ConsumerStoreDao {
  String MYSQL_NOW = "CAST(UNIX_TIMESTAMP(NOW(3)) * 1000 AS SIGNED)";
  String POSTGRES_NOW = "CAST(EXTRACT(EPOCH FROM clock_timestamp()) * 1000 AS BIGINT)";
  String POSITION = ConsumerRows.POSITION;
  String POSITION_SCHEMA = ConsumerRows.POSITION_SCHEMA;
  String IN_PROGRESS = ConsumerRows.IN_PROGRESS;
  String IN_PROGRESS_SCHEMA = ConsumerRows.IN_PROGRESS_SCHEMA;
  String PEOPLE_ONLY =
      "AND userName NOT IN (SELECT name FROM user_entity "
          + "WHERE isBot = TRUE AND (deleted IS NULL OR deleted = FALSE))";
  String CLAIM_COLUMNS_MYSQL =
      "SELECT consumerKey, COALESCE(token IS NOT NULL AND leaseUntil >= "
          + MYSQL_NOW
          + ", FALSE) AS running, paused, lastTurnEndedAt, lastTurnBy, "
          + MYSQL_NOW
          + " AS databaseNow FROM consumer_claim";
  String CLAIM_COLUMNS_POSTGRES =
      "SELECT consumerKey, COALESCE(token IS NOT NULL AND leaseUntil >= "
          + POSTGRES_NOW
          + ", FALSE) AS running, paused, lastTurnEndedAt, lastTurnBy, "
          + POSTGRES_NOW
          + " AS databaseNow FROM consumer_claim";

  record ClaimRecord(
      String consumerKey,
      boolean running,
      boolean paused,
      Long lastTurnEndedAt,
      String lastTurnBy,
      long databaseNow) {}

  record Extension(String id, String json) {}

  record ScannedRecord(long offset, String entityType, long eventTime, Long bytes) {}

  record SizedRecord(long offset, Long bytes) {}

  record EventRecord(
      long offset,
      String entityType,
      String eventType,
      String userName,
      long eventTime,
      String json) {}

  @ConnectionAwareSqlUpdate(
      value =
          "INSERT INTO consumer_claim (consumerKey) VALUES (:key) "
              + "ON DUPLICATE KEY UPDATE consumerKey = consumerKey",
      connectionType = MYSQL)
  @ConnectionAwareSqlUpdate(
      value = "INSERT INTO consumer_claim (consumerKey) VALUES (:key) ON CONFLICT DO NOTHING",
      connectionType = POSTGRES)
  void insertClaimIfAbsent(@Bind("key") String key);

  @SqlUpdate("DELETE FROM consumer_claim WHERE consumerKey = :key")
  void deleteClaim(@Bind("key") String key);

  @ConnectionAwareSqlUpdate(
      value =
          "UPDATE consumer_claim SET token = :token, leaseUntil = "
              + MYSQL_NOW
              + " + :leaseMs WHERE consumerKey = :key AND paused = FALSE "
              + "AND (token IS NULL OR leaseUntil < "
              + MYSQL_NOW
              + ")",
      connectionType = MYSQL)
  @ConnectionAwareSqlUpdate(
      value =
          "UPDATE consumer_claim SET token = :token, leaseUntil = "
              + POSTGRES_NOW
              + " + :leaseMs WHERE consumerKey = :key AND paused = FALSE "
              + "AND (token IS NULL OR leaseUntil < "
              + POSTGRES_NOW
              + ")",
      connectionType = POSTGRES)
  int take(@Bind("key") String key, @Bind("token") String token, @Bind("leaseMs") long leaseMs);

  @ConnectionAwareSqlUpdate(
      value =
          "UPDATE consumer_claim SET leaseUntil = "
              + MYSQL_NOW
              + " + :leaseMs WHERE consumerKey = :key AND token = :token",
      connectionType = MYSQL)
  @ConnectionAwareSqlUpdate(
      value =
          "UPDATE consumer_claim SET leaseUntil = "
              + POSTGRES_NOW
              + " + :leaseMs WHERE consumerKey = :key AND token = :token",
      connectionType = POSTGRES)
  int renew(@Bind("key") String key, @Bind("token") String token, @Bind("leaseMs") long leaseMs);

  /** Locks the claim row when this token still holds it: the first statement of every commit. */
  @SqlQuery(
      "SELECT consumerKey FROM consumer_claim WHERE consumerKey = :key AND token = :token FOR UPDATE")
  Optional<String> lockIfHeld(@Bind("key") String key, @Bind("token") String token);

  @SqlUpdate(
      "UPDATE consumer_claim SET token = NULL, leaseUntil = NULL "
          + "WHERE consumerKey = :key AND token = :token")
  int release(@Bind("key") String key, @Bind("token") String token);

  @ConnectionAwareSqlUpdate(
      value =
          "UPDATE consumer_claim SET token = NULL, leaseUntil = NULL, lastTurnEndedAt = "
              + MYSQL_NOW
              + ", lastTurnBy = :server WHERE consumerKey = :key AND token = :token",
      connectionType = MYSQL)
  @ConnectionAwareSqlUpdate(
      value =
          "UPDATE consumer_claim SET token = NULL, leaseUntil = NULL, lastTurnEndedAt = "
              + POSTGRES_NOW
              + ", lastTurnBy = :server WHERE consumerKey = :key AND token = :token",
      connectionType = POSTGRES)
  int endTurn(@Bind("key") String key, @Bind("token") String token, @Bind("server") String server);

  @ConnectionAwareSqlUpdate(
      value =
          "UPDATE consumer_claim SET lastTurnEndedAt = "
              + MYSQL_NOW
              + ", lastTurnBy = :server WHERE consumerKey = :key",
      connectionType = MYSQL)
  @ConnectionAwareSqlUpdate(
      value =
          "UPDATE consumer_claim SET lastTurnEndedAt = "
              + POSTGRES_NOW
              + ", lastTurnBy = :server WHERE consumerKey = :key",
      connectionType = POSTGRES)
  void recordTurnEnd(@Bind("key") String key, @Bind("server") String server);

  @SqlUpdate("UPDATE consumer_claim SET paused = :paused WHERE consumerKey = :key")
  void setPaused(@Bind("key") String key, @Bind("paused") boolean paused);

  @ConnectionAwareSqlQuery(value = CLAIM_COLUMNS_MYSQL, connectionType = MYSQL)
  @ConnectionAwareSqlQuery(value = CLAIM_COLUMNS_POSTGRES, connectionType = POSTGRES)
  @RegisterConstructorMapper(ClaimRecord.class)
  List<ClaimRecord> listClaims();

  @ConnectionAwareSqlQuery(
      value = CLAIM_COLUMNS_MYSQL + " WHERE consumerKey IN (<keys>)",
      connectionType = MYSQL)
  @ConnectionAwareSqlQuery(
      value = CLAIM_COLUMNS_POSTGRES + " WHERE consumerKey IN (<keys>)",
      connectionType = POSTGRES)
  @RegisterConstructorMapper(ClaimRecord.class)
  List<ClaimRecord> listClaimsIn(@BindList("keys") List<String> keys);

  @SqlQuery("SELECT lastTurnEndedAt FROM consumer_claim WHERE consumerKey = :key")
  Optional<Long> lastTurnEndedAt(@Bind("key") String key);

  @SqlQuery(
      "SELECT id, json FROM change_event_consumers WHERE extension = '"
          + POSITION
          + "' AND id IN (SELECT consumerKey FROM consumer_claim)")
  @RegisterConstructorMapper(Extension.class)
  List<Extension> listPositions();

  @ConnectionAwareSqlUpdate(
      value =
          "INSERT INTO change_event_consumers (id, extension, jsonSchema, json) "
              + "VALUES (:key, '"
              + POSITION
              + "', '"
              + POSITION_SCHEMA
              + "', :json) ON DUPLICATE KEY UPDATE id = id",
      connectionType = MYSQL)
  @ConnectionAwareSqlUpdate(
      value =
          "INSERT INTO change_event_consumers (id, extension, jsonSchema, json) "
              + "VALUES (:key, '"
              + POSITION
              + "', '"
              + POSITION_SCHEMA
              + "', (:json :: jsonb)) ON CONFLICT (id, extension) DO NOTHING",
      connectionType = POSTGRES)
  void insertPositionIfAbsent(@Bind("key") String key, @BindJson("json") String json);

  @ConnectionAwareSqlUpdate(
      value =
          "UPDATE change_event_consumers SET json = JSON_SET(json, '$.currentOffset', :offset, "
              + "'$.timestamp', "
              + MYSQL_NOW
              + ") WHERE id = :key AND extension = '"
              + POSITION
              + "' AND CAST(JSON_EXTRACT(json, '$.currentOffset') AS SIGNED) < :offset",
      connectionType = MYSQL)
  @ConnectionAwareSqlUpdate(
      value =
          "UPDATE change_event_consumers SET json = jsonb_set(jsonb_set(json, '{currentOffset}', "
              + "to_jsonb(CAST(:offset AS BIGINT))), '{timestamp}', to_jsonb("
              + POSTGRES_NOW
              + ")) WHERE id = :key AND extension = '"
              + POSITION
              + "' AND (json ->> 'currentOffset')::bigint < :offset",
      connectionType = POSTGRES)
  int advancePosition(@Bind("key") String key, @Bind("offset") long offset);

  @SqlQuery("SELECT json FROM change_event_consumers WHERE id = :key AND extension = :extension")
  Optional<String> extension(@Bind("key") String key, @Bind("extension") String extension);

  @ConnectionAwareSqlUpdate(
      value =
          "INSERT INTO change_event_consumers (id, extension, jsonSchema, json) "
              + "VALUES (:key, :extension, :jsonSchema, :json) "
              + "ON DUPLICATE KEY UPDATE json = :json",
      connectionType = MYSQL)
  @ConnectionAwareSqlUpdate(
      value =
          "INSERT INTO change_event_consumers (id, extension, jsonSchema, json) "
              + "VALUES (:key, :extension, :jsonSchema, (:json :: jsonb)) "
              + "ON CONFLICT (id, extension) DO UPDATE SET json = EXCLUDED.json",
      connectionType = POSTGRES)
  void upsertExtension(
      @Bind("key") String key,
      @Bind("extension") String extension,
      @Bind("jsonSchema") String jsonSchema,
      @BindJson("json") String json);

  @SqlUpdate("DELETE FROM change_event_consumers WHERE id = :key AND extension = :extension")
  void deleteExtension(@Bind("key") String key, @Bind("extension") String extension);

  @ConnectionAwareSqlQuery(
      value =
          // The optimizer prefers the clustered key for a range on it, which reads every row's
          // JSON; the covering index reads none.
          "SELECT `offset`, entityType, eventTime, bytes FROM change_event "
              + "FORCE INDEX (change_event_scan) "
              + "WHERE `offset` >= :from ORDER BY `offset` LIMIT :limit",
      connectionType = MYSQL)
  @ConnectionAwareSqlQuery(
      value =
          "SELECT \"offset\", entityType, eventTime, bytes FROM change_event "
              + "WHERE \"offset\" >= :from ORDER BY \"offset\" LIMIT :limit",
      connectionType = POSTGRES)
  @RegisterConstructorMapper(ScannedRecord.class)
  List<ScannedRecord> scan(@Bind("from") long from, @Bind("limit") int limit);

  @ConnectionAwareSqlQuery(
      value =
          "SELECT `offset`, COALESCE(bytes, LENGTH(json)) AS bytes FROM change_event "
              + "WHERE entityType = :type AND `offset` > :after AND `offset` <= :upTo <authors> "
              + "ORDER BY `offset` LIMIT :limit",
      connectionType = MYSQL)
  @ConnectionAwareSqlQuery(
      value =
          "SELECT \"offset\", COALESCE(bytes, octet_length(json::text)) AS bytes FROM change_event "
              + "WHERE entityType = :type AND \"offset\" > :after AND \"offset\" <= :upTo <authors> "
              + "ORDER BY \"offset\" LIMIT :limit",
      connectionType = POSTGRES)
  @RegisterConstructorMapper(SizedRecord.class)
  List<SizedRecord> sizesOfType(
      @Bind("type") String type,
      @Bind("after") long after,
      @Bind("upTo") long upTo,
      @Define("authors") String authors,
      @Bind("limit") int limit);

  @ConnectionAwareSqlQuery(
      value =
          "SELECT `offset`, COALESCE(bytes, LENGTH(json)) AS bytes FROM change_event "
              + "WHERE `offset` > :after AND `offset` <= :upTo <authors> "
              + "ORDER BY `offset` LIMIT :limit",
      connectionType = MYSQL)
  @ConnectionAwareSqlQuery(
      value =
          "SELECT \"offset\", COALESCE(bytes, octet_length(json::text)) AS bytes FROM change_event "
              + "WHERE \"offset\" > :after AND \"offset\" <= :upTo <authors> "
              + "ORDER BY \"offset\" LIMIT :limit",
      connectionType = POSTGRES)
  @RegisterConstructorMapper(SizedRecord.class)
  List<SizedRecord> sizesOfAll(
      @Bind("after") long after,
      @Bind("upTo") long upTo,
      @Define("authors") String authors,
      @Bind("limit") int limit);

  @ConnectionAwareSqlQuery(
      value =
          "SELECT `offset`, entityType, eventType, userName, eventTime, json FROM change_event "
              + "WHERE `offset` IN (<offsets>) ORDER BY `offset`",
      connectionType = MYSQL)
  @ConnectionAwareSqlQuery(
      value =
          "SELECT \"offset\", entityType, eventType, userName, eventTime, json FROM change_event "
              + "WHERE \"offset\" IN (<offsets>) ORDER BY \"offset\"",
      connectionType = POSTGRES)
  @RegisterConstructorMapper(EventRecord.class)
  List<EventRecord> events(@BindList("offsets") List<Long> offsets);

  @ConnectionAwareSqlQuery(
      value = "SELECT COALESCE(MIN(`offset`), 0) FROM change_event",
      connectionType = MYSQL)
  @ConnectionAwareSqlQuery(
      value = "SELECT COALESCE(MIN(\"offset\"), 0) FROM change_event",
      connectionType = POSTGRES)
  long oldestOffset();

  @ConnectionAwareSqlQuery(
      value = "SELECT COALESCE(MAX(`offset`), 0) FROM change_event",
      connectionType = MYSQL)
  @ConnectionAwareSqlQuery(
      value = "SELECT COALESCE(MAX(\"offset\"), 0) FROM change_event",
      connectionType = POSTGRES)
  long newestOffset();

  @ConnectionAwareSqlQuery(value = "SELECT " + MYSQL_NOW, connectionType = MYSQL)
  @ConnectionAwareSqlQuery(value = "SELECT " + POSTGRES_NOW, connectionType = POSTGRES)
  long databaseNow();

  record CheckInRow(String server, long checkedInAt) {}

  @ConnectionAwareSqlQuery(
      value =
          "SELECT INSTANCE_NAME AS server, LAST_CHECKIN_TIME AS checkedInAt"
              + " FROM QRTZ_SCHEDULER_STATE WHERE SCHED_NAME = :name"
              + " AND LAST_CHECKIN_TIME > "
              + MYSQL_NOW
              + " - :ageMs",
      connectionType = MYSQL)
  @ConnectionAwareSqlQuery(
      value =
          "SELECT INSTANCE_NAME AS server, LAST_CHECKIN_TIME AS checkedInAt"
              + " FROM QRTZ_SCHEDULER_STATE WHERE SCHED_NAME = :name"
              + " AND LAST_CHECKIN_TIME > "
              + POSTGRES_NOW
              + " - :ageMs",
      connectionType = POSTGRES)
  @RegisterConstructorMapper(CheckInRow.class)
  List<CheckInRow> checkInsOf(@Bind("name") String name, @Bind("ageMs") long ageMs);
}
