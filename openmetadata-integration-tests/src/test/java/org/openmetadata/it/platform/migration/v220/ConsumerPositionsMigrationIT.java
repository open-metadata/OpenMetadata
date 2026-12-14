package org.openmetadata.it.platform.migration.v220;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import org.jdbi.v3.core.Handle;
import org.junit.jupiter.api.Test;
import org.openmetadata.it.util.ScratchDatabase;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.jdbi3.locator.ConnectionType;

/**
 * The 2.2.0 data migration that moves consumers onto the runtime, run twice as a retried upgrade
 * meets it: each position is copied to its new key once, the old rows go, a position the runtime
 * already holds is left as it is, and no other alert's rows are touched.
 */
class ConsumerPositionsMigrationIT {
  // Each table that holds an alert's rows, with the column that names the alert.
  private static final Map<String, String> ALERT_COLUMN =
      Map.of(
          "change_event_consumers", "id",
          "consumers_dlq", "id",
          "event_subscription_entity", "id",
          "successful_sent_change_events", "event_subscription_id");

  @Test
  void theAuditLogWritersPositionMovesToItsNewKeyOnce() {
    ScratchDatabase.withDatabase(
        handle -> {
          boolean mysql = ScratchDatabase.dialect() == ConnectionType.MYSQL;
          PostDataScript.createTables(handle, mysql);
          insert(
              handle,
              mysql,
              "AUDIT_LOG_CONSUMER",
              "offset",
              "{\"timestamp\":5,\"currentOffset\":42,\"pendingGapSince\":0}");

          PostDataScript.migrate(handle, mysql);
          PostDataScript.migrate(handle, mysql);

          assertEquals(
              Optional.of(42L), positionOf(handle, "system.auditLog"), "the position, moved");
          assertEquals(0, rowsOf(handle, "AUDIT_LOG_CONSUMER"), "the old key's rows are gone");
        });
  }

  @Test
  void aPositionTheRuntimeAlreadyHoldsIsNotOverwritten() {
    ScratchDatabase.withDatabase(
        handle -> {
          boolean mysql = ScratchDatabase.dialect() == ConnectionType.MYSQL;
          PostDataScript.createTables(handle, mysql);
          insert(
              handle,
              mysql,
              "system.auditLog",
              "eventSubscription.Offset",
              "{\"timestamp\":9,\"currentOffset\":100,\"startingOffset\":100}");
          insert(
              handle,
              mysql,
              "AUDIT_LOG_CONSUMER",
              "offset",
              "{\"timestamp\":5,\"currentOffset\":42,\"pendingGapSince\":0}");

          PostDataScript.migrate(handle, mysql);

          assertEquals(
              Optional.of(100L), positionOf(handle, "system.auditLog"), "the runtime's position");
          assertEquals(0, rowsOf(handle, "AUDIT_LOG_CONSUMER"), "the old key's rows are gone");
        });
  }

  @Test
  void theWorkflowDispatcherTakesTheTriggerAlertsPositionAndTheAlertGoes() {
    ScratchDatabase.withDatabase(
        handle -> {
          boolean mysql = ScratchDatabase.dialect() == ConnectionType.MYSQL;
          PostDataScript.createTables(handle, mysql);
          String trigger = "00000000-0000-0000-0000-00000000000a";
          String other = "00000000-0000-0000-0000-00000000000b";
          alertWithItsRows(handle, mysql, trigger, "WorkflowEventConsumer");
          alertWithItsRows(handle, mysql, other, "tables_to_slack");

          PostDataScript.migrate(handle, mysql);
          PostDataScript.migrate(handle, mysql);

          assertEquals(
              Optional.of(77L),
              positionOf(handle, "system.governanceWorkflows"),
              "the dispatcher's position is the trigger alert's");
          assertEquals(
              Map.of(
                  "change_event_consumers", 0,
                  "consumers_dlq", 0,
                  "event_subscription_entity", 0,
                  "successful_sent_change_events", 0),
              rowsPerTable(handle, trigger),
              "the trigger alert's rows are gone");
          assertEquals(
              Map.of(
                  "change_event_consumers", 1,
                  "consumers_dlq", 1,
                  "event_subscription_entity", 1,
                  "successful_sent_change_events", 1),
              rowsPerTable(handle, other),
              "another alert's rows are kept");
        });
  }

  // A position, a failed event and a delivered event of the alert.
  private static void alertWithItsRows(Handle handle, boolean mysql, String id, String name) {
    handle.execute("INSERT INTO event_subscription_entity (id, name) VALUES (?, ?)", id, name);
    insert(
        handle,
        mysql,
        id,
        "eventSubscription.Offset",
        "{\"timestamp\":5,\"currentOffset\":77,\"startingOffset\":1}");
    handle.execute(
        "INSERT INTO consumers_dlq (id, extension, json) VALUES (?, 'failed', "
            + (mysql ? "'{}'" : "'{}'::jsonb")
            + ")",
        id);
    handle.execute(
        "INSERT INTO successful_sent_change_events (change_event_id,"
            + " event_subscription_id, json, timestamp) VALUES ('e1', ?, "
            + (mysql ? "'{}'" : "'{}'::jsonb")
            + ", 1)",
        id);
  }

  private static Map<String, Integer> rowsPerTable(Handle handle, String alertId) {
    return ALERT_COLUMN.entrySet().stream()
        .collect(
            Collectors.toMap(
                Map.Entry::getKey,
                table -> count(handle, table.getKey(), table.getValue(), alertId)));
  }

  private static int count(Handle handle, String table, String column, String id) {
    return handle
        .createQuery("SELECT COUNT(*) FROM " + table + " WHERE " + column + " = :id")
        .bind("id", id)
        .mapTo(Integer.class)
        .one();
  }

  private static void insert(
      Handle handle, boolean mysql, String id, String extension, String json) {
    handle
        .createUpdate(
            "INSERT INTO change_event_consumers (id, extension, jsonSchema, json) VALUES (:id,"
                + " :extension, 'schema', "
                + (mysql ? ":json" : ":json::jsonb")
                + ")")
        .bind("id", id)
        .bind("extension", extension)
        .bind("json", json)
        .execute();
  }

  private static Optional<Long> positionOf(Handle handle, String id) {
    return handle
        .createQuery(
            "SELECT json FROM change_event_consumers WHERE id = :id"
                + " AND extension = 'eventSubscription.Offset'")
        .bind("id", id)
        .mapTo(String.class)
        .findOne()
        .map(json -> JsonUtils.readTree(json).path("currentOffset").asLong());
  }

  private static int rowsOf(Handle handle, String id) {
    return handle
        .createQuery("SELECT COUNT(*) FROM change_event_consumers WHERE id = :id")
        .bind("id", id)
        .mapTo(Integer.class)
        .one();
  }
}
