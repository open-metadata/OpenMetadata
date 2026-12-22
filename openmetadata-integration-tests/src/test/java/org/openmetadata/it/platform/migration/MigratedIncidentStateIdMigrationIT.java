package org.openmetadata.it.platform.migration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import org.jdbi.v3.core.Handle;
import org.junit.jupiter.api.Test;
import org.openmetadata.it.util.ScratchDatabase;
import org.openmetadata.it.util.ScratchTables;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.migration.utils.v220.MigratedIncidentStateIdMerge;

/**
 * An incident migrated from a legacy thread has its earlier history under the stateId its task's
 * payload names, and every status since the upgrade under the task id. The 2.2.0 merge makes the task
 * id its only stateId (ADR:2026-12-21-an-incident-stateid-is-its-task-id). The step reads every
 * incident task, so each test runs it on its own scratch database holding the server's definition
 * of the tables it touches.
 */
class MigratedIncidentStateIdMigrationIT {
  private static final String TASK = "task";
  private static final String LEGACY = "legacy";
  private static final String TEST_CASE = "test-case-hash";

  @Test
  void openIncidentKeepsOneHistoryFromItsFirstLegacyRecord() {
    ScratchDatabase.withDatabase(
        handle -> {
          createTables(handle);
          insertTask(handle);
          insertLegacyIncident(handle, TEST_CASE);
          insertRecord(handle, "task-new", TASK, TEST_CASE, 200, "New", null);
          insertRecord(handle, "task-ack", TASK, TEST_CASE, 300, "Ack", "Severity2");
          insertIncident(handle, TASK, TEST_CASE, 200);

          for (int run = 1; run <= 2; run++) {
            merge(handle);

            assertMerged(handle, "run " + run);
            assertEquals(
                List.of("legacy-new", "task-new", "task-ack"),
                recordIds(handle, TASK),
                "run " + run);
            assertEquals(
                List.of("task|Ack|Severity2|100|300|task-ack"), incidents(handle), "run " + run);
            assertEquals(List.of("task|100|open"), openIntervals(handle), "run " + run);
          }
        });
  }

  @Test
  void resolvedIncidentClosesItsOpenPeriodAtTheResolution() {
    ScratchDatabase.withDatabase(
        handle -> {
          createTables(handle);
          insertTask(handle);
          insertLegacyIncident(handle, TEST_CASE);
          insertRecord(handle, "task-ack", TASK, TEST_CASE, 300, "Ack", "Severity2");
          insertRecord(handle, "task-resolved", TASK, TEST_CASE, 400, "Resolved", null);

          merge(handle);

          assertMerged(handle, "resolved");
          assertEquals(List.of("legacy-new", "task-ack", "task-resolved"), recordIds(handle, TASK));
          assertEquals(List.of("task|Resolved|none|100|400|task-resolved"), incidents(handle));
          assertEquals(List.of("task|100|400"), openIntervals(handle));
        });
  }

  @Test
  void historyOfAnotherTestCaseIsLeftAlone() {
    ScratchDatabase.withDatabase(
        handle -> {
          createTables(handle);
          insertTask(handle);
          insertLegacyIncident(handle, "another-test-case-hash");
          insertRecord(handle, "task-new", TASK, TEST_CASE, 200, "New", null);

          merge(handle);

          assertEquals(LEGACY, payloadStateId(handle, "task_entity"));
          assertEquals(LEGACY, payloadStateId(handle, "entity_extension"));
          assertEquals(List.of("legacy-new"), recordIds(handle, LEGACY));
          assertEquals(List.of("task-new"), recordIds(handle, TASK));
          assertEquals(List.of("legacy|New|none|100|100|legacy-new"), incidents(handle));
          assertEquals(List.of("legacy|100|open"), openIntervals(handle));
        });
  }

  private static void merge(final Handle handle) {
    MigratedIncidentStateIdMerge.migrate(handle, ScratchDatabase.dialect());
  }

  private static void assertMerged(final Handle handle, final String when) {
    assertEquals(List.of(), recordIds(handle, LEGACY), when);
    assertEquals(TASK, payloadStateId(handle, "task_entity"), when);
    assertEquals(TASK, payloadStateId(handle, "entity_extension"), when);
  }

  private static void createTables(final Handle handle) {
    ScratchTables.create(
        handle,
        "task_entity",
        "entity_extension",
        "test_case_resolution_status_time_series",
        "test_case_incident",
        "test_case_incident_open_interval");
    // ScratchTables leaves foreign keys out, and the step relies on this one to drop open periods.
    handle.execute(
        "ALTER TABLE test_case_incident_open_interval ADD CONSTRAINT fk_tcioi_incident "
            + "FOREIGN KEY (stateId) REFERENCES test_case_incident (stateId) ON DELETE CASCADE");
  }

  /** A task the v200 migration built from a legacy thread, and one version snapshot of it. */
  private static void insertTask(final Handle handle) {
    final String json =
        JsonUtils.pojoToJson(
            Map.of(
                "id",
                TASK,
                "taskId",
                "TASK-1",
                "name",
                TASK,
                "category",
                "Incident",
                "type",
                "TestCaseResolution",
                "status",
                "Open",
                "createdAt",
                100,
                "updatedAt",
                100,
                "aboutFqnHash",
                TEST_CASE,
                "payload",
                Map.of("testCaseResolutionStatusId", LEGACY)));
    handle.execute(
        "INSERT INTO task_entity (id, fqnHash, json) VALUES (?, ?, CAST(? AS JSON))",
        TASK,
        TASK,
        json);
    handle.execute(
        "INSERT INTO entity_extension (id, extension, jsonSchema, json) "
            + "VALUES (?, 'task.version.0.1', 'task', CAST(? AS JSON))",
        TASK,
        json);
  }

  private static void insertLegacyIncident(final Handle handle, final String testCase) {
    insertRecord(handle, "legacy-new", LEGACY, testCase, 100, "New", null);
    insertIncident(handle, LEGACY, testCase, 100);
  }

  private static void insertRecord(
      final Handle handle,
      final String id,
      final String stateId,
      final String testCase,
      final long timestamp,
      final String status,
      final String severity) {
    final String severityField = severity == null ? "" : ",\"severity\":\"" + severity + "\"";
    handle.execute(
        "INSERT INTO test_case_resolution_status_time_series (entityFQNHash, jsonSchema, json) "
            + "VALUES (?, 'testCaseResolutionStatus', CAST(? AS JSON))",
        testCase,
        "{\"id\":\"%s\",\"stateId\":\"%s\",\"timestamp\":%d,\"testCaseResolutionStatusType\":\"%s\"%s}"
            .formatted(id, stateId, timestamp, status, severityField));
  }

  /** The summary row and the open period the server keeps for an incident opened by one New. */
  private static void insertIncident(
      final Handle handle, final String stateId, final String testCase, final long openedAt) {
    handle.execute(
        "INSERT INTO test_case_incident (stateId, entityFQNHash, testCaseResolutionStatusType, "
            + "createdAt, updatedAt, latestRecordId) VALUES (?, ?, 'New', ?, ?, ?)",
        stateId,
        testCase,
        openedAt,
        openedAt,
        stateId + "-new");
    handle.execute(
        "INSERT INTO test_case_incident_open_interval (stateId, openedAt) VALUES (?, ?)",
        stateId,
        openedAt);
  }

  private static List<String> recordIds(final Handle handle, final String stateId) {
    return handle
        .createQuery(
            "SELECT id FROM test_case_resolution_status_time_series "
                + "WHERE stateId = :stateId ORDER BY timestamp")
        .bind("stateId", stateId)
        .mapTo(String.class)
        .list();
  }

  private static List<String> incidents(final Handle handle) {
    return handle
        .createQuery(
            "SELECT CONCAT(stateId, '|', testCaseResolutionStatusType, '|', "
                + "COALESCE(severity, 'none'), '|', createdAt, '|', updatedAt, '|', latestRecordId) "
                + "FROM test_case_incident ORDER BY stateId")
        .mapTo(String.class)
        .list();
  }

  private static List<String> openIntervals(final Handle handle) {
    return handle
        .createQuery(
            "SELECT CONCAT(stateId, '|', openedAt, '|', COALESCE(CAST(closedAt AS CHAR(20)), 'open')) "
                + "FROM test_case_incident_open_interval ORDER BY stateId, openedAt")
        .map((row, ctx) -> row.getString(1).replace(" ", ""))
        .list();
  }

  private static String payloadStateId(final Handle handle, final String table) {
    final String field =
        ScratchDatabase.dialect() == ConnectionType.MYSQL
            ? "JSON_UNQUOTE(JSON_EXTRACT(json, '$.payload.testCaseResolutionStatusId'))"
            : "json -> 'payload' ->> 'testCaseResolutionStatusId'";
    return handle.createQuery("SELECT " + field + " FROM " + table).mapTo(String.class).one();
  }
}
