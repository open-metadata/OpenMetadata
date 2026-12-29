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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.statement.SqlStatements;
import org.openmetadata.schema.utils.JsonUtils;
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
 *
 * <p>The upgrade also started a new workflow for each open incident. That wrote a second New under
 * the task id, and then a copy of the last earlier Ack or Assigned. The merge folds them into the
 * history the task takes: the last copy takes the content of the record it repeats, and that record
 * goes. The copy's id stays because search lists an incident by its newest record, and may not be reindexed.
 *
 * <p>1.x opened a new thread on every Ack, so two tasks can name one earlier history. The task
 * still open takes it, or else the newest.
 */
@Slf4j
public final class MigratedIncidentStateIdMerge {
  public static final String STEP_NAME = "mergeMigratedIncidentHistoryIntoTaskId";
  private static final String SEVERITY = "severity";

  private static final String SPLIT_INCIDENTS_MYSQL =
      """
      SELECT id AS taskId, aboutFqnHash,
        JSON_UNQUOTE(JSON_EXTRACT(json, '$.payload.testCaseResolutionStatusId')) AS stateId
      FROM task_entity
      WHERE type = 'TestCaseResolution'
        AND JSON_UNQUOTE(JSON_EXTRACT(json, '$.payload.testCaseResolutionStatusId')) <> id
      ORDER BY CASE WHEN status IN ('Open', 'InProgress', 'Pending') THEN 0 ELSE 1 END,
        createdAt DESC, id
      """;
  private static final String SPLIT_INCIDENTS_POSTGRES =
      """
      SELECT id AS taskId, aboutFqnHash,
        json -> 'payload' ->> 'testCaseResolutionStatusId' AS stateId
      FROM task_entity
      WHERE type = 'TestCaseResolution'
        AND json -> 'payload' ->> 'testCaseResolutionStatusId' <> id
      ORDER BY CASE WHEN status IN ('Open', 'InProgress', 'Pending') THEN 0 ELSE 1 END,
        createdAt DESC, id
      """;
  private static final String HISTORY_TEST_CASE =
      """
      SELECT entityFQNHash FROM test_case_resolution_status_time_series
      WHERE stateId = :stateId LIMIT 1
      """;
  private static final String RECORDS =
      """
      SELECT id, json FROM test_case_resolution_status_time_series
      WHERE stateId = :stateId ORDER BY timestamp, id
      """;
  private static final String UPDATE_RECORD_MYSQL =
      "UPDATE test_case_resolution_status_time_series SET json = :json WHERE id = :id";
  private static final String UPDATE_RECORD_POSTGRES =
      "UPDATE test_case_resolution_status_time_series SET json = CAST(:json AS JSONB) WHERE id = :id";
  private static final String DELETE_RECORDS =
      "DELETE FROM test_case_resolution_status_time_series WHERE id IN (<ids>)";
  private static final String DELETE_RECORD_LINKS =
      "DELETE FROM entity_relationship WHERE toId IN (<ids>)";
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

  private record StatusRecord(String id, JsonNode json) {
    boolean hasStatus(final String status) {
      return status.equals(json.path("testCaseResolutionStatusType").asText());
    }

    boolean isSameStepAs(final StatusRecord other) {
      return other.hasStatus(json.path("testCaseResolutionStatusType").asText())
          && assigneeId().equals(other.assigneeId());
    }

    private String assigneeId() {
      return json.at("/testCaseResolutionStatusDetails/assignee/id").asText();
    }

    /** The upgrade wrote both times equal; only a severity edit moves updatedAt past timestamp. */
    boolean isEdited() {
      return json.path("updatedAt").asLong() > json.path("timestamp").asLong();
    }
  }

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
    foldCopiedRecords(handle, incident, mysql);
    run(handle, mysql ? MOVE_RECORDS_MYSQL : MOVE_RECORDS_POSTGRES, incident);
    run(handle, DELETE_LEGACY_INCIDENT, incident);
    run(handle, mysql ? UPSERT_INCIDENT_MYSQL : UPSERT_INCIDENT_POSTGRES, incident);
    run(handle, DELETE_OPEN_INTERVALS, incident);
    run(handle, INSERT_OPEN_INTERVALS, incident);
    run(handle, mysql ? POINT_PAYLOAD_MYSQL : POINT_PAYLOAD_POSTGRES, incident);
    run(handle, mysql ? POINT_VERSION_PAYLOADS_MYSQL : POINT_VERSION_PAYLOADS_POSTGRES, incident);
  }

  /** Runs before the records move, while the state id still tells the two histories apart. */
  private static void foldCopiedRecords(
      final Handle handle, final SplitIncident incident, final boolean mysql) {
    // Empty when another task of the same incident already took the earlier history.
    final List<StatusRecord> earlier = records(handle, incident.stateId());
    final List<StatusRecord> copies =
        earlier.isEmpty()
            ? List.of()
            : copiedRecords(earlier.getLast(), records(handle, incident.taskId()));
    if (!copies.isEmpty()) {
      final StatusRecord repeated = earlier.getLast();
      final String keptId = copies.getLast().id();
      handle
          .createUpdate(mysql ? UPDATE_RECORD_MYSQL : UPDATE_RECORD_POSTGRES)
          .bind("json", foldedJson(repeated, copies))
          .bind("id", keptId)
          .execute();
      delete(
          handle,
          Stream.concat(Stream.of(repeated), copies.stream())
              .map(StatusRecord::id)
              .filter(id -> !id.equals(keptId))
              .toList());
    }
  }

  private static void delete(final Handle handle, final List<String> ids) {
    handle.createUpdate(DELETE_RECORDS).bindList("ids", ids).execute();
    handle.createUpdate(DELETE_RECORD_LINKS).bindList("ids", ids).execute();
  }

  private static List<StatusRecord> records(final Handle handle, final String stateId) {
    return handle
        .createQuery(RECORDS)
        .bind("stateId", stateId)
        .map(
            (row, ctx) ->
                new StatusRecord(row.getString("id"), JsonUtils.readTree(row.getString("json"))))
        .list();
  }

  /**
   * The records under the task id that only repeat the earlier history. A New that is not followed
   * by the earlier Ack or Assigned is real: the upgrade could not copy it, and left the task at New.
   */
  private static List<StatusRecord> copiedRecords(
      final StatusRecord lastEarlier, final List<StatusRecord> later) {
    final int opening = !later.isEmpty() && later.getFirst().hasStatus("New") ? 1 : 0;
    int copied = 0;
    if (later.size() > opening && later.get(opening).isSameStepAs(lastEarlier)) {
      copied = opening + 1;
    } else if (lastEarlier.hasStatus("New")) {
      copied = opening;
    }
    return lastEarlier.hasStatus("Resolved") ? List.of() : later.subList(0, copied);
  }

  /**
   * The repeated record under the last copy's id. A severity a user set or cleared after the
   * upgrade was saved on a copy, so it wins. One nobody edited is only the classifier's guess.
   */
  private static String foldedJson(final StatusRecord repeated, final List<StatusRecord> copies) {
    final ObjectNode json = repeated.json().deepCopy();
    json.put("id", copies.getLast().id());
    copies.stream()
        .filter(StatusRecord::isEdited)
        .reduce((earlier, latest) -> latest)
        .ifPresent(
            edited -> {
              json.remove(SEVERITY);
              if (edited.json().hasNonNull(SEVERITY)) {
                json.set(SEVERITY, edited.json().get(SEVERITY));
              }
            });
    return json.toString();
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
