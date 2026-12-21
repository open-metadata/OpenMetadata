/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.openmetadata.service.migration.utils.v220;

import java.util.List;
import java.util.Objects;
import lombok.extern.slf4j.Slf4j;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.statement.SqlStatements;
import org.openmetadata.service.jdbi3.locator.ConnectionType;

/**
 * Gives every incident migrated from a legacy thread one stateId: its task's id
 * (ADR:2026-12-21-an-incident-stateid-is-its-task-id).
 *
 * <p>The v200 migration builds the task with the thread's id and keeps the incident's earlier
 * history under another stateId, {@code payload.testCaseResolutionStatusId}. Every status after the
 * upgrade is written under the task id, so the history was split across two ids. This step moves
 * the earlier records onto the task id, rebuilds that incident's summary row and open periods, and
 * points the payload, live and versioned, at the task id. It acts only when the earlier history
 * belongs to the task's test case. A merged task's payload names its own id, so a second run
 * finds nothing to do.
 */
@Slf4j
public final class MigratedIncidentStateIdMerge {
  public static final String STEP_NAME = "mergeMigratedIncidentHistoryIntoTaskId";

  private static final String SPLIT_INCIDENTS_MYSQL =
      """
      SELECT id AS taskId, aboutFqnHash,
        JSON_UNQUOTE(JSON_EXTRACT(json, '$.payload.testCaseResolutionStatusId')) AS stateId
      FROM task_entity
      WHERE type = 'TestCaseResolution'
        AND JSON_UNQUOTE(JSON_EXTRACT(json, '$.payload.testCaseResolutionStatusId')) <> id
      """;
  private static final String SPLIT_INCIDENTS_POSTGRES =
      """
      SELECT id AS taskId, aboutFqnHash,
        json -> 'payload' ->> 'testCaseResolutionStatusId' AS stateId
      FROM task_entity
      WHERE type = 'TestCaseResolution'
        AND json -> 'payload' ->> 'testCaseResolutionStatusId' <> id
      """;
  private static final String HISTORY_TEST_CASE =
      """
      SELECT entityFQNHash FROM test_case_resolution_status_time_series
      WHERE stateId = :stateId LIMIT 1
      """;
  private static final String MOVE_RECORDS_MYSQL =
      """
      UPDATE test_case_resolution_status_time_series
      SET json = JSON_SET(json, '$.stateId', :taskId)
      WHERE stateId = :stateId
      """;
  private static final String MOVE_RECORDS_POSTGRES =
      """
      UPDATE test_case_resolution_status_time_series
      SET json = jsonb_set(json, '{stateId}', to_jsonb(CAST(:taskId AS text)))
      WHERE stateId = :stateId
      """;
  // Its open periods go with it (ON DELETE CASCADE).
  private static final String DELETE_LEGACY_INCIDENT =
      "DELETE FROM test_case_incident WHERE stateId = :stateId";
  private static final String UPSERT_INCIDENT_MYSQL =
      """
      INSERT INTO test_case_incident (stateId, entityFQNHash, testCaseResolutionStatusType,
        assignee, severity, createdAt, updatedAt, latestRecordId)
      SELECT t.stateId, t.entityFQNHash, t.testCaseResolutionStatusType, t.assignee,
        JSON_UNQUOTE(JSON_EXTRACT(t.json, '$.severity')),
        (SELECT MIN(timestamp) FROM test_case_resolution_status_time_series
         WHERE stateId = :taskId),
        t.timestamp, t.id
      FROM test_case_resolution_status_time_series t
      WHERE t.stateId = :taskId
      ORDER BY t.timestamp DESC, t.id DESC LIMIT 1
      ON DUPLICATE KEY UPDATE
        testCaseResolutionStatusType = VALUES(testCaseResolutionStatusType),
        assignee = VALUES(assignee), severity = VALUES(severity),
        createdAt = VALUES(createdAt), updatedAt = VALUES(updatedAt),
        latestRecordId = VALUES(latestRecordId)
      """;
  private static final String UPSERT_INCIDENT_POSTGRES =
      """
      INSERT INTO test_case_incident (stateId, entityFQNHash, testCaseResolutionStatusType,
        assignee, severity, createdAt, updatedAt, latestRecordId)
      SELECT t.stateId, t.entityFQNHash, t.testCaseResolutionStatusType, t.assignee,
        t.json ->> 'severity',
        (SELECT MIN(timestamp) FROM test_case_resolution_status_time_series
         WHERE stateId = :taskId),
        t.timestamp, t.id
      FROM test_case_resolution_status_time_series t
      WHERE t.stateId = :taskId
      ORDER BY t.timestamp DESC, t.id DESC LIMIT 1
      ON CONFLICT (stateId) DO UPDATE SET
        testCaseResolutionStatusType = EXCLUDED.testCaseResolutionStatusType,
        assignee = EXCLUDED.assignee, severity = EXCLUDED.severity,
        createdAt = EXCLUDED.createdAt, updatedAt = EXCLUDED.updatedAt,
        latestRecordId = EXCLUDED.latestRecordId
      """;
  private static final String DELETE_OPEN_INTERVALS =
      "DELETE FROM test_case_incident_open_interval WHERE stateId = :taskId";
  // The projection IncidentOpenIntervalMigration (v211) builds, for one incident.
  private static final String INSERT_OPEN_INTERVALS =
      """
      INSERT INTO test_case_incident_open_interval (stateId, openedAt, closedAt)
      WITH ranked AS (
        SELECT stateId, timestamp,
          CASE WHEN testCaseResolutionStatusType IN ('New', 'Ack', 'Assigned') THEN 1 ELSE 0 END AS isOpen,
          ROW_NUMBER() OVER (PARTITION BY stateId, timestamp ORDER BY id DESC) AS position
        FROM test_case_resolution_status_time_series WHERE stateId = :taskId
      ), changes AS (
        SELECT stateId, timestamp, isOpen,
          LAG(isOpen, 1, 0) OVER (PARTITION BY stateId ORDER BY timestamp) AS wasOpen
        FROM ranked WHERE position = 1
      ), boundaries AS (
        SELECT stateId, timestamp, isOpen,
          LEAD(timestamp) OVER (PARTITION BY stateId ORDER BY timestamp) AS closedAt
        FROM changes WHERE isOpen <> wasOpen
      )
      SELECT stateId, timestamp, closedAt FROM boundaries WHERE isOpen = 1
      """;
  private static final String POINT_PAYLOAD_MYSQL =
      """
      UPDATE task_entity
      SET json = JSON_SET(json, '$.payload.testCaseResolutionStatusId', :taskId)
      WHERE id = :taskId
      """;
  private static final String POINT_PAYLOAD_POSTGRES =
      """
      UPDATE task_entity
      SET json = jsonb_set(json, '{payload,testCaseResolutionStatusId}', to_jsonb(CAST(:taskId AS text)))
      WHERE id = :taskId
      """;
  private static final String POINT_VERSION_PAYLOADS_MYSQL =
      """
      UPDATE entity_extension
      SET json = JSON_SET(json, '$.payload.testCaseResolutionStatusId', :taskId)
      WHERE id = :taskId AND extension LIKE 'task.version.%'
        AND JSON_UNQUOTE(JSON_EXTRACT(json, '$.payload.testCaseResolutionStatusId')) = :stateId
      """;
  private static final String POINT_VERSION_PAYLOADS_POSTGRES =
      """
      UPDATE entity_extension
      SET json = jsonb_set(json, '{payload,testCaseResolutionStatusId}', to_jsonb(CAST(:taskId AS text)))
      WHERE id = :taskId AND extension LIKE 'task.version.%'
        AND json -> 'payload' ->> 'testCaseResolutionStatusId' = :stateId
      """;

  private MigratedIncidentStateIdMerge() {}

  private record SplitIncident(String taskId, String stateId, String testCaseHash) {}

  /** Returns how many incidents were merged. */
  public static int migrate(final Handle handle, final ConnectionType database) {
    final boolean mysql = database == ConnectionType.MYSQL;
    final List<SplitIncident> incidents =
        handle
            .createQuery(mysql ? SPLIT_INCIDENTS_MYSQL : SPLIT_INCIDENTS_POSTGRES)
            .map(
                (row, ctx) ->
                    new SplitIncident(
                        row.getString("taskId"),
                        row.getString("stateId"),
                        row.getString("aboutFqnHash")))
            .list()
            .stream()
            .filter(incident -> isHistoryOfTaskTestCase(handle, incident))
            .toList();
    incidents.forEach(
        incident -> handle.useTransaction(transaction -> merge(transaction, incident, mysql)));
    LOG.info("Merged the history of {} migrated incident(s) into their task id", incidents.size());
    return incidents.size();
  }

  private static boolean isHistoryOfTaskTestCase(
      final Handle handle, final SplitIncident incident) {
    final String historyTestCase =
        handle
            .createQuery(HISTORY_TEST_CASE)
            .bind("stateId", incident.stateId())
            .mapTo(String.class)
            .findOne()
            .orElse(null);
    return historyTestCase != null && Objects.equals(historyTestCase, incident.testCaseHash());
  }

  private static void merge(
      final Handle handle, final SplitIncident incident, final boolean mysql) {
    run(handle, mysql ? MOVE_RECORDS_MYSQL : MOVE_RECORDS_POSTGRES, incident);
    run(handle, DELETE_LEGACY_INCIDENT, incident);
    run(handle, mysql ? UPSERT_INCIDENT_MYSQL : UPSERT_INCIDENT_POSTGRES, incident);
    run(handle, DELETE_OPEN_INTERVALS, incident);
    run(handle, INSERT_OPEN_INTERVALS, incident);
    run(handle, mysql ? POINT_PAYLOAD_MYSQL : POINT_PAYLOAD_POSTGRES, incident);
    run(handle, mysql ? POINT_VERSION_PAYLOADS_MYSQL : POINT_VERSION_PAYLOADS_POSTGRES, incident);
  }

  private static void run(final Handle handle, final String sql, final SplitIncident incident) {
    // Each statement binds the ids it names; the two are bound together for brevity.
    handle
        .createUpdate(sql)
        .configure(SqlStatements.class, statements -> statements.setUnusedBindingAllowed(true))
        .bind("taskId", incident.taskId())
        .bind("stateId", incident.stateId())
        .execute();
  }
}
