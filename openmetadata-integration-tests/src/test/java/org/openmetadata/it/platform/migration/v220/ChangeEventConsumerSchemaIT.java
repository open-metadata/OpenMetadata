package org.openmetadata.it.platform.migration.v220;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.statement.PreparedBatch;
import org.junit.jupiter.api.Test;
import org.openmetadata.it.util.ScratchDatabase;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.migration.utils.MigrationFile;

/**
 * The change event consumers' part of the 2.2.0 schema changes, run twice on a database that
 * already holds change events and alerts, as an upgrade meets it: the claim table, the size column
 * and its indexes appear, the rows already there keep their data with no size, and the alerts'
 * enabled flag follows their JSON. Every test runs the section twice, so each also shows the second
 * run changes nothing it checks. The query plans of the scan and of a read by type are written to
 * {@code target/explain-<database>.txt}.
 */
class ChangeEventConsumerSchemaIT {
  private static final String START = "-- Change event consumers (";
  private static final String END = "-- End of change event consumers.";
  private static final int EVENTS = 5000;

  @Test
  void theClaimTableAppears() {
    afterTwoRuns(
        (handle, mysql, alerts) ->
            assertTrue(
                exists(handle, mysql, "consumer_claim", "paused"),
                "consumer_claim with its paused column"));
  }

  @Test
  void changeEventsGainASizeThatTheRowsAlreadyThereLeaveEmpty() {
    afterTwoRuns(
        (handle, mysql, alerts) -> {
          assertTrue(exists(handle, mysql, "change_event", "bytes"), "change_event.bytes");
          assertEquals(
              EVENTS,
              count(handle, "SELECT COUNT(*) FROM change_event WHERE bytes IS NULL"),
              "every event already there keeps no size");
          writePlans(handle, mysql);
        });
  }

  @Test
  void theScanReadsAnIndexOfItsOwn() {
    afterTwoRuns(
        (handle, mysql, alerts) ->
            assertTrue(
                indexExists(handle, mysql, "change_event", "change_event_scan"),
                "change_event_scan"));
  }

  // MySQL's entity type index already carries the offset; PostgreSQL's is replaced by one that
  // does.
  @Test
  void aReadByTypeHasAnIndexThatCarriesTheOffset() {
    afterTwoRuns(
        (handle, mysql, alerts) ->
            assertEquals(
                readByTypeIndexes(mysql),
                indexesOf(handle, mysql, readByTypeIndexes(mysql).keySet()),
                "the indexes a read by type may use"));
  }

  @Test
  void anAlertIsEnabledUnlessItsJsonSaysItIsNot() {
    afterTwoRuns(
        (handle, mysql, alerts) ->
            assertEquals(
                Set.of(alerts.on(), alerts.unset()),
                Set.copyOf(enabledAlerts(handle)),
                "the alerts enabled or with no enabled member, not the one switched off"));
  }

  // An interrupted CONCURRENTLY build leaves an invalid index that IF NOT EXISTS skips; the next
  // run builds it again.
  @Test
  void anIndexAnInterruptedBuildLeftInvalidIsValidAfterTheNextRun() {
    assumeTrue(
        ScratchDatabase.dialect() == ConnectionType.POSTGRES,
        "PostgreSQL only: MySQL builds no index concurrently");
    ScratchDatabase.withDatabase(
        handle -> {
          legacyTables(handle, false);
          runSection(handle, false);
          handle.execute(
              "UPDATE pg_index SET indisvalid = false WHERE indexrelid IN"
                  + " ('change_event_scan'::regclass, 'change_event_type_offset'::regclass)");

          runSection(handle, false);

          assertEquals(
              Map.of("change_event_scan", true, "change_event_type_offset", true),
              validity(handle, Set.of("change_event_scan", "change_event_type_offset")),
              "whether each index is valid after the run that followed the interrupted build");
        });
  }

  /** The alerts written before the upgrade: switched on, switched off, and saying neither. */
  private record Alerts(String on, String off, String unset) {}

  @FunctionalInterface
  private interface Check {
    void on(Handle handle, boolean mysql, Alerts alerts);
  }

  private static void afterTwoRuns(Check check) {
    ScratchDatabase.withDatabase(
        handle -> {
          boolean mysql = ScratchDatabase.dialect() == ConnectionType.MYSQL;
          legacyTables(handle, mysql);
          Alerts alerts =
              new Alerts(
                  alert(handle, mysql, ",\"enabled\":true"),
                  alert(handle, mysql, ",\"enabled\":false"),
                  alert(handle, mysql, ""));
          events(handle, mysql);

          runSection(handle, mysql);
          runSection(handle, mysql);

          check.on(handle, mysql, alerts);
        });
  }

  private static Map<String, Boolean> readByTypeIndexes(boolean mysql) {
    return mysql
        ? Map.of("entity_type_index", true)
        : Map.of("change_event_type_offset", true, "change_event_entity_type_index", false);
  }

  private static Map<String, Boolean> indexesOf(Handle handle, boolean mysql, Set<String> indexes) {
    return indexes.stream()
        .collect(
            Collectors.toMap(
                index -> index, index -> indexExists(handle, mysql, "change_event", index)));
  }

  private static void legacyTables(Handle handle, boolean mysql) {
    if (mysql) {
      handle.execute(
          """
          CREATE TABLE change_event (
            eventType VARCHAR(36) GENERATED ALWAYS AS (json ->> '$.eventType') NOT NULL,
            entityType VARCHAR(36) GENERATED ALWAYS AS (json ->> '$.entityType') NOT NULL,
            userName VARCHAR(256) GENERATED ALWAYS AS (json ->> '$.userName') NOT NULL,
            eventTime BIGINT UNSIGNED GENERATED ALWAYS AS (json ->> '$.timestamp') NOT NULL,
            json JSON NOT NULL,
            `offset` INT AUTO_INCREMENT, PRIMARY KEY (`offset`),
            INDEX event_type_index (eventType),
            INDEX entity_type_index (entityType),
            INDEX event_time_index (eventTime))""");
      handle.execute(
          """
          CREATE TABLE event_subscription_entity (
            id VARCHAR(36) GENERATED ALWAYS AS (json ->> '$.id') STORED NOT NULL,
            name VARCHAR(256) GENERATED ALWAYS AS (json ->> '$.name') NOT NULL,
            json JSON NOT NULL,
            PRIMARY KEY (id))""");
    } else {
      handle.execute(
          """
          CREATE TABLE change_event (
            eventType VARCHAR(36) GENERATED ALWAYS AS (json ->> 'eventType') STORED NOT NULL,
            entityType VARCHAR(36) GENERATED ALWAYS AS (json ->> 'entityType') STORED NOT NULL,
            userName VARCHAR(256) GENERATED ALWAYS AS (json ->> 'userName') STORED NOT NULL,
            eventTime BIGINT GENERATED ALWAYS AS ((json ->> 'timestamp')::bigint) STORED NOT NULL,
            json JSONB NOT NULL,
            "offset" SERIAL PRIMARY KEY)""");
      handle.execute("CREATE INDEX change_event_entity_type_index ON change_event(entityType)");
      handle.execute(
          """
          CREATE TABLE event_subscription_entity (
            id VARCHAR(36) GENERATED ALWAYS AS (json ->> 'id') STORED NOT NULL,
            name VARCHAR(256) GENERATED ALWAYS AS (json ->> 'name') STORED NOT NULL,
            json JSONB NOT NULL,
            PRIMARY KEY (id))""");
    }
  }

  /** An alert row; {@code enabled} is the JSON member to add, or empty for none. */
  private static String alert(Handle handle, boolean mysql, String enabled) {
    String id = UUID.randomUUID().toString();
    String json =
        "{\"id\":\"%s\",\"name\":\"a%s\",\"updatedAt\":1%s}"
            .formatted(id, id.substring(0, 8), enabled);
    handle
        .createUpdate(
            "INSERT INTO event_subscription_entity (json) VALUES ("
                + (mysql ? ":json" : "CAST(:json AS jsonb)")
                + ")")
        .bind("json", json)
        .execute();
    return id;
  }

  private static void events(Handle handle, boolean mysql) {
    String insert =
        "INSERT INTO change_event (json) VALUES ("
            + (mysql ? ":json" : "CAST(:json AS jsonb)")
            + ")";
    PreparedBatch batch = handle.prepareBatch(insert);
    for (int i = 0; i < EVENTS; i++) {
      String type = i % 10 == 0 ? "topic" : "table";
      batch
          .bind(
              "json",
              "{\"eventType\":\"entityUpdated\",\"entityType\":\"%s\",\"userName\":\"alice\",\"timestamp\":%d}"
                  .formatted(type, 1_000_000L + i))
          .add();
    }
    batch.execute();
  }

  private static List<String> enabledAlerts(Handle handle) {
    return handle
        .createQuery(
            "SELECT id FROM event_subscription_entity WHERE enabled = TRUE ORDER BY updatedAt, id")
        .mapTo(String.class)
        .list()
        .stream()
        .sorted()
        .toList();
  }

  private static void writePlans(Handle handle, boolean mysql) {
    String offset = mysql ? "`offset`" : "\"offset\"";
    String scan =
        "SELECT %1$s, entityType, eventTime, bytes FROM change_event %2$s WHERE %1$s >= 100 ORDER BY %1$s LIMIT 1000"
            .formatted(offset, mysql ? "FORCE INDEX (change_event_scan)" : "");
    String typed =
        "SELECT %1$s, bytes FROM change_event WHERE entityType = 'topic' AND %1$s > 100 AND %1$s <= 4000 ORDER BY %1$s LIMIT 1000"
            .formatted(offset);
    if (!mysql) {
      // As autovacuum leaves a table in use: statistics and a visibility map, without which no
      // plan can be index-only.
      handle.execute("VACUUM ANALYZE change_event");
    }
    String plans =
        "scan:\n" + plan(handle, scan) + "\nread by type:\n" + plan(handle, typed) + "\n";
    try {
      Files.writeString(
          Path.of("target", "explain-" + (mysql ? "mysql" : "postgres") + ".txt"), plans);
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }

  private static String plan(Handle handle, String query) {
    return String.join(
        "\n", handle.createQuery("EXPLAIN " + query).map((rs, ctx) -> row(rs)).list());
  }

  private static String row(ResultSet rs) throws SQLException {
    StringBuilder line = new StringBuilder();
    for (int column = 1; column <= rs.getMetaData().getColumnCount(); column++) {
      line.append(rs.getMetaData().getColumnLabel(column))
          .append('=')
          .append(rs.getString(column))
          .append(' ');
    }
    return line.toString().trim();
  }

  private static boolean exists(Handle handle, boolean mysql, String table, String column) {
    String sql =
        mysql
            ? "SELECT COUNT(*) FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = :table AND column_name = :column"
            : "SELECT COUNT(*) FROM information_schema.columns WHERE table_schema = current_schema() AND table_name = :table AND column_name = :column";
    return handle
            .createQuery(sql)
            .bind("table", table)
            .bind("column", mysql ? column : column.toLowerCase(Locale.ROOT))
            .mapTo(Integer.class)
            .one()
        == 1;
  }

  private static boolean indexExists(Handle handle, boolean mysql, String table, String index) {
    String sql =
        mysql
            ? "SELECT COUNT(*) FROM information_schema.statistics WHERE table_schema = DATABASE() AND table_name = :table AND index_name = :index"
            : "SELECT COUNT(*) FROM pg_indexes WHERE tablename = :table AND indexname = :index";
    return handle
            .createQuery(sql)
            .bind("table", table)
            .bind("index", index)
            .mapTo(Integer.class)
            .one()
        > 0;
  }

  private static Map<String, Boolean> validity(Handle handle, Set<String> indexes) {
    return indexes.stream()
        .collect(
            Collectors.toMap(
                index -> index,
                index ->
                    handle
                        .createQuery(
                            "SELECT i.indisvalid FROM pg_index i JOIN pg_class c"
                                + " ON c.oid = i.indexrelid WHERE c.relname = :index")
                        .bind("index", index)
                        .mapTo(Boolean.class)
                        .one()));
  }

  // As the server's migration runs it: the statements as Flyway's parser splits them, which keeps
  // a DO block whole.
  private static void runSection(Handle handle, boolean mysql) {
    try {
      Path file = Files.createTempFile("change-event-consumers", ".sql");
      Files.writeString(file, section(mysql));
      MigrationFile.parseSQLFile(
              file.toFile(), mysql ? ConnectionType.MYSQL : ConnectionType.POSTGRES)
          .forEach(handle::execute);
      Files.delete(file);
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }

  private static int count(Handle handle, String sql) {
    return handle.createQuery(sql).mapTo(Integer.class).one();
  }

  private static String section(boolean mysql) {
    Path root = Path.of(System.getProperty("user.dir"));
    if (root.endsWith("openmetadata-integration-tests")) {
      root = root.getParent();
    }
    try {
      String sql =
          Files.readString(
              root.resolve("bootstrap/sql/migrations/native/2.2.0")
                  .resolve(mysql ? "mysql" : "postgres")
                  .resolve("schemaChanges.sql"));
      int start = sql.indexOf(START);
      int end = sql.indexOf(END, start);
      assertTrue(start >= 0 && end > start, "the change event consumers' section is in 2.2.0");
      return sql.substring(start, end);
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }
}
