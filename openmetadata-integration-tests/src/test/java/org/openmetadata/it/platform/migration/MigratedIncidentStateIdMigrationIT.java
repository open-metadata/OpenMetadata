package org.openmetadata.it.platform.migration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.jdbi.v3.core.Handle;
import org.junit.jupiter.api.Test;
import org.openmetadata.it.util.ScratchDatabase;
import org.openmetadata.it.util.ScratchTables;
import org.openmetadata.schema.type.Relationship;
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
            assertEquals(List.of("task-new", "task-ack"), recordIds(handle, TASK), "run " + run);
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
  void stepsTheUpgradeCopiedAreFoldedIntoOne() {
    ScratchDatabase.withDatabase(
        handle -> {
          createTables(handle);
          insertTask(handle);
          insertLegacyIncident(handle, TEST_CASE);
          insertAssigned(handle, "legacy-assigned", LEGACY, 150, "user-1", "Severity1");
          insertRecord(handle, "task-new", TASK, TEST_CASE, 200, "New", "Severity5");
          insertAssigned(handle, "task-copy", TASK, 210, "user-1", "Severity5");
          insertIncident(handle, TASK, TEST_CASE, 200);

          merge(handle);

          assertMerged(handle, "copied");
          assertEquals(List.of("legacy-new", "task-copy"), recordIds(handle, TASK));
          // The copies' Severity5 is the classifier's guess, so the user's Severity1 stays.
          assertEquals(List.of("task|Assigned|Severity1|100|150|task-copy"), incidents(handle));
          assertEquals(List.of("task|100|open"), openIntervals(handle));
          // Search still lists the incident by the copy's id, so that record and its link must
          // stay.
          assertEquals(List.of("legacy-new", "task-copy"), linkedRecordIds(handle));
        });
  }

  @Test
  void severityEditedOnACopiedStepIsKept() {
    ScratchDatabase.withDatabase(
        handle -> {
          createTables(handle);
          insertTask(handle);
          insertLegacyIncident(handle, TEST_CASE);
          insertAssigned(handle, "legacy-assigned", LEGACY, 150, "user-1", "Severity1");
          insertRecord(handle, "task-new", TASK, TEST_CASE, 200, "New", "Severity5");
          insertAssigned(handle, "task-copy", TASK, 210, "user-1", "Severity3");
          editRecord(handle, "task-copy", 500);

          merge(handle);

          assertEquals(List.of("legacy-new", "task-copy"), recordIds(handle, TASK));
          assertEquals(List.of("task|Assigned|Severity3|100|150|task-copy"), incidents(handle));
        });
  }

  @Test
  void severityClearedOnACopiedStepStaysCleared() {
    ScratchDatabase.withDatabase(
        handle -> {
          createTables(handle);
          insertTask(handle);
          insertLegacyIncident(handle, TEST_CASE);
          insertAssigned(handle, "legacy-assigned", LEGACY, 150, "user-1", "Severity1");
          insertRecord(handle, "task-new", TASK, TEST_CASE, 200, "New", "Severity5");
          insertAssigned(handle, "task-copy", TASK, 210, "user-1", null);
          editRecord(handle, "task-copy", 500);

          merge(handle);

          assertEquals(List.of("task|Assigned|none|100|150|task-copy"), incidents(handle));
        });
  }

  @Test
  void stepsAfterTheCopyAreKept() {
    ScratchDatabase.withDatabase(
        handle -> {
          createTables(handle);
          insertTask(handle);
          insertLegacyIncident(handle, TEST_CASE);
          insertRecord(handle, "legacy-ack", LEGACY, TEST_CASE, 150, "Ack", null);
          // No New before the copy: writing a status record is best effort.
          insertRecord(handle, "task-copy", TASK, TEST_CASE, 210, "Ack", null);
          insertAssigned(handle, "task-assigned", TASK, 300, "user-1", null);
          insertRecord(handle, "task-ack", TASK, TEST_CASE, 400, "Ack", null);

          merge(handle);

          assertEquals(
              List.of("legacy-new", "task-copy", "task-assigned", "task-ack"),
              recordIds(handle, TASK));
        });
  }

  /** 1.x opened a thread on every Ack, so an incident acknowledged twice became two tasks. */
  @Test
  void openTaskTakesTheHistoryItSharesWithAClosedOne() {
    ScratchDatabase.withDatabase(
        handle -> {
          createTables(handle);
          insertTask(handle, "a-closed-task", "Completed", 120);
          insertTask(handle);
          insertLegacyIncident(handle, TEST_CASE);
          insertRecord(handle, "task-new", TASK, TEST_CASE, 200, "New", null);

          merge(handle);

          assertEquals(List.of(), recordIds(handle, LEGACY));
          assertEquals(List.of("task-new"), recordIds(handle, TASK));
          assertEquals(List.of("task|New|none|100|100|task-new"), incidents(handle));
          assertEquals(List.of(), recordIds(handle, "a-closed-task"));
          assertEquals(List.of("a-closed-task", TASK), payloadStateIds(handle, "task_entity"));
        });
  }

  @Test
  void stepsTheUpgradeDidNotCopyAreKept() {
    assertAllKept("Ack", null, "Assigned", "user-1", "the replay failed, so the task is at New");
    assertAllKept("Assigned", "user-1", "Assigned", "user-2", "assigned to someone else");
    assertAllKept("Resolved", "user-1", "Ack", null, "the earlier incident was already resolved");
  }

  private static void assertAllKept(
      final String legacyStatus,
      final String legacyAssignee,
      final String nextStatus,
      final String nextAssignee,
      final String why) {
    ScratchDatabase.withDatabase(
        handle -> {
          createTables(handle);
          insertTask(handle);
          insertLegacyIncident(handle, TEST_CASE);
          insertRecord(
              handle, "legacy-last", LEGACY, TEST_CASE, 150, legacyStatus, null, legacyAssignee);
          insertRecord(handle, "task-new", TASK, TEST_CASE, 200, "New", null);
          insertRecord(handle, "task-next", TASK, TEST_CASE, 210, nextStatus, null, nextAssignee);

          merge(handle);

          assertEquals(
              List.of("legacy-new", "legacy-last", "task-new", "task-next"),
              recordIds(handle, TASK),
              why);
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
        "entity_relationship",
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
    insertTask(handle, TASK, "Open", 100);
  }

  private static void insertTask(
      final Handle handle, final String id, final String status, final long createdAt) {
    final String json =
        JsonUtils.pojoToJson(
            Map.of(
                "id",
                id,
                "taskId",
                "TASK-1",
                "name",
                id,
                "category",
                "Incident",
                "type",
                "TestCaseResolution",
                "status",
                status,
                "createdAt",
                createdAt,
                "updatedAt",
                100,
                "aboutFqnHash",
                TEST_CASE,
                "payload",
                Map.of("testCaseResolutionStatusId", LEGACY)));
    handle.execute(
        "INSERT INTO task_entity (id, fqnHash, json) VALUES (?, ?, CAST(? AS JSON))", id, id, json);
    handle.execute(
        "INSERT INTO entity_extension (id, extension, jsonSchema, json) "
            + "VALUES (?, 'task.version.0.1', 'task', CAST(? AS JSON))",
        id,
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
    insertRecord(handle, id, stateId, testCase, timestamp, status, severity, null);
  }

  private static void insertAssigned(
      final Handle handle,
      final String id,
      final String stateId,
      final long timestamp,
      final String assignee,
      final String severity) {
    insertRecord(handle, id, stateId, TEST_CASE, timestamp, "Assigned", severity, assignee);
  }

  /** A status record as the server first writes it, linked to its test case. */
  private static void insertRecord(
      final Handle handle,
      final String id,
      final String stateId,
      final String testCase,
      final long timestamp,
      final String status,
      final String severity,
      final String assignee) {
    final Map<String, Object> json =
        new HashMap<>(
            Map.of(
                "id",
                id,
                "stateId",
                stateId,
                "timestamp",
                timestamp,
                "updatedAt",
                timestamp,
                "testCaseResolutionStatusType",
                status));
    if (severity != null) {
      json.put("severity", severity);
    }
    if (assignee != null) {
      json.put(
          "testCaseResolutionStatusDetails",
          Map.of("assignee", Map.of("id", assignee, "type", "user", "name", assignee)));
    }
    handle.execute(
        "INSERT INTO test_case_resolution_status_time_series (entityFQNHash, jsonSchema, json) "
            + "VALUES (?, 'testCaseResolutionStatus', CAST(? AS JSON))",
        testCase,
        JsonUtils.pojoToJson(json));
    handle.execute(
        "INSERT INTO entity_relationship (fromId, toId, fromEntity, toEntity, relation) "
            + "VALUES (?, ?, 'testCase', 'testCaseResolutionStatus', ?)",
        testCase,
        id,
        Relationship.PARENT_OF.ordinal());
  }

  /** A severity edit rewrites the record in place and moves its updatedAt past its timestamp. */
  private static void editRecord(final Handle handle, final String id, final long updatedAt) {
    handle.execute(
        ScratchDatabase.dialect() == ConnectionType.MYSQL
            ? "UPDATE test_case_resolution_status_time_series "
                + "SET json = JSON_SET(json, '$.updatedAt', ?) WHERE id = ?"
            : "UPDATE test_case_resolution_status_time_series "
                + "SET json = jsonb_set(json::jsonb, '{updatedAt}', to_jsonb(CAST(? AS bigint))) WHERE id = ?",
        updatedAt,
        id);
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

  private static List<String> linkedRecordIds(final Handle handle) {
    return handle
        .createQuery("SELECT toId FROM entity_relationship ORDER BY toId")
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
    final List<String> stateIds = payloadStateIds(handle, table);
    assertEquals(1, stateIds.size());
    return stateIds.getFirst();
  }

  private static List<String> payloadStateIds(final Handle handle, final String table) {
    final String field =
        ScratchDatabase.dialect() == ConnectionType.MYSQL
            ? "JSON_UNQUOTE(JSON_EXTRACT(json, '$.payload.testCaseResolutionStatusId'))"
            : "json -> 'payload' ->> 'testCaseResolutionStatusId'";
    return handle
        .createQuery("SELECT " + field + " FROM " + table + " ORDER BY id")
        .mapTo(String.class)
        .list();
  }
}
