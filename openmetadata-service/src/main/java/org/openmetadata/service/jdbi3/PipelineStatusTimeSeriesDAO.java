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

package org.openmetadata.service.jdbi3;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.service.jdbi3.locator.ConnectionType.MYSQL;
import static org.openmetadata.service.jdbi3.locator.ConnectionType.POSTGRES;

import com.fasterxml.jackson.core.type.TypeReference;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import org.jdbi.v3.core.mapper.RowMapper;
import org.jdbi.v3.core.statement.StatementContext;
import org.jdbi.v3.sqlobject.config.RegisterRowMapper;
import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.customizer.BindList;
import org.jdbi.v3.sqlobject.customizer.BindMethods;
import org.jdbi.v3.sqlobject.customizer.Define;
import org.jdbi.v3.sqlobject.statement.SqlQuery;
import org.jdbi.v3.sqlobject.statement.SqlUpdate;
import org.jdbi.v3.sqlobject.transaction.Transaction;
import org.openmetadata.schema.entity.data.PipelineStatus;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.jdbi3.locator.ConnectionAwareSqlBatch;
import org.openmetadata.service.jdbi3.locator.ConnectionAwareSqlQuery;
import org.openmetadata.service.util.PipelineStatusUtils;
import org.openmetadata.service.util.jdbi.BindJson;

/**
 * The run history of pipelines, one row per run in {@code pipeline_status_time_series}, keyed by
 * the pipeline's id and the run's {@code timestamp}. It follows the time-series contract
 * (ADR:2026-12-11-each-time-series-kind-has-its-own-table-and-contract).
 */
public interface PipelineStatusTimeSeriesDAO {
  /**
   * Runs rank by when they started, then by their key: the generated {@code runStartTime} column
   * is {@code startTime}, else {@code timestamp}
   * (ADR:2026-12-10-pipeline-runs-are-ordered-by-their-start-time).
   */
  String LATEST_RUN_FIRST = "runStartTime DESC, timestamp DESC";

  /** Writes runs, replacing a stored run with the same key. */
  @Transaction
  @ConnectionAwareSqlBatch(
      value =
          "INSERT INTO pipeline_status_time_series (pipelineId, json) VALUES (:pipelineId, :json) "
              + "ON DUPLICATE KEY UPDATE json = VALUES(json)",
      connectionType = MYSQL)
  @ConnectionAwareSqlBatch(
      value =
          "INSERT INTO pipeline_status_time_series (pipelineId, json) "
              + "VALUES (:pipelineId, CAST(:json AS jsonb)) "
              + "ON CONFLICT (pipelineId, timestamp) DO UPDATE SET json = EXCLUDED.json",
      connectionType = POSTGRES)
  void upsert(@Bind("pipelineId") String pipelineId, @BindJson("json") List<String> jsons);

  @SqlQuery(
      "SELECT json FROM pipeline_status_time_series "
          + "WHERE pipelineId = :pipelineId AND timestamp = :timestamp")
  String getAtTimestamp(@Bind("pipelineId") String pipelineId, @Bind("timestamp") long timestamp);

  @SqlQuery(
      "SELECT json FROM pipeline_status_time_series "
          + "WHERE pipelineId = :pipelineId AND timestamp IN (<timestamps>)")
  List<String> listAtTimestamps(
      @Bind("pipelineId") String pipelineId, @BindList("timestamps") List<Long> timestamps);

  /** Every run of a pipeline, oldest first. */
  @SqlQuery(
      "SELECT json FROM pipeline_status_time_series WHERE pipelineId = :pipelineId "
          + "ORDER BY runStartTime, timestamp")
  List<String> listAll(@Bind("pipelineId") String pipelineId);

  @SqlQuery(
      "SELECT json FROM pipeline_status_time_series "
          + "WHERE pipelineId = :pipelineId "
          + "ORDER BY "
          + LATEST_RUN_FIRST
          + " LIMIT 1")
  String getLatestPipelineStatus(@Bind("pipelineId") String pipelineId);

  @SqlUpdate(
      "DELETE FROM pipeline_status_time_series "
          + "WHERE pipelineId = :pipelineId AND timestamp = :timestamp")
  void deleteAtTimestamp(@Bind("pipelineId") String pipelineId, @Bind("timestamp") long timestamp);

  /**
   * A hard-deleted pipeline takes its run history with it. Apart from deleting one run by its key,
   * this is the only way runs leave the table: no retention cleans them
   * (ADR:2026-12-10-pipeline-runs-are-ordered-by-their-start-time).
   */
  @SqlUpdate("DELETE FROM pipeline_status_time_series WHERE pipelineId = :pipelineId")
  void deleteAll(@Bind("pipelineId") String pipelineId);

  /** A position in a pipeline's run history, in the order runs rank. */
  record RunCursor(long runStartTime, long timestamp) {
    private static final String SEPARATOR = ":";

    static RunCursor of(PipelineStatus status) {
      return new RunCursor(PipelineStatusUtils.runStartTime(status), status.getTimestamp());
    }

    static RunCursor parse(String cursor) {
      String[] parts = cursor.split(SEPARATOR, -1);
      if (parts.length != 2) {
        throw new IllegalArgumentException("Invalid pipeline status cursor: " + cursor);
      }
      return new RunCursor(Long.parseLong(parts[0]), Long.parseLong(parts[1]));
    }

    String encode() {
      return runStartTime + SEPARATOR + timestamp;
    }
  }

  record PipelineStatusFilter(
      Long startTs,
      Long endTs,
      String statusesJson,
      String taskNamePattern,
      String taskStatusesJson,
      Long minDuration,
      Long maxDuration,
      Long minTimestamp,
      Long maxTimestamp,
      RunCursor before,
      RunCursor after) {
    static PipelineStatusFilter fromRequest(
        Long startTs,
        Long endTs,
        String statuses,
        String search,
        String taskStatuses,
        Long minDuration,
        Long maxDuration,
        Long minTimestamp,
        Long maxTimestamp,
        RunCursor before,
        RunCursor after) {
      return new PipelineStatusFilter(
          startTs,
          endTs,
          buildStatusesJson(statuses),
          buildTaskNamePattern(search),
          buildStatusesJson(taskStatuses),
          minDuration,
          maxDuration,
          minTimestamp,
          maxTimestamp,
          before,
          after);
    }

    public Long beforeStart() {
      return before == null ? null : before.runStartTime();
    }

    public Long beforeTs() {
      return before == null ? null : before.timestamp();
    }

    public Long afterStart() {
      return after == null ? null : after.runStartTime();
    }

    public Long afterTs() {
      return after == null ? null : after.timestamp();
    }

    /** A {@code before} page is scanned oldest first, so it holds the rows nearest the cursor. */
    boolean pagesBackward() {
      return before != null;
    }

    String scanOrder() {
      return pagesBackward() ? "ASC" : "DESC";
    }

    PipelineStatusFilter newerThan(RunCursor cursor) {
      return withCursors(cursor, null);
    }

    PipelineStatusFilter olderThan(RunCursor cursor) {
      return withCursors(null, cursor);
    }

    private PipelineStatusFilter withCursors(RunCursor newBefore, RunCursor newAfter) {
      return new PipelineStatusFilter(
          startTs,
          endTs,
          statusesJson,
          taskNamePattern,
          taskStatusesJson,
          minDuration,
          maxDuration,
          minTimestamp,
          maxTimestamp,
          newBefore,
          newAfter);
    }

    private static String buildStatusesJson(String statuses) {
      return nullOrEmpty(statuses)
          ? null
          : JsonUtils.pojoToJson(Arrays.stream(statuses.split(",")).map(String::trim).toList());
    }

    private static String buildTaskNamePattern(String search) {
      return nullOrEmpty(search)
          ? null
          : "%"
              + search
                  .toLowerCase(Locale.ROOT)
                  .replace("!", "!!")
                  .replace("%", "!%")
                  .replace("_", "!_")
              + "%";
    }
  }

  String NO_TASK_FILTER = " :taskNamePattern IS NULL AND :taskStatusesJson IS NULL ";
  String MYSQL_TASK_MATCH =
      """
      (:taskNamePattern IS NULL
        OR LOWER(task.name) COLLATE utf8mb4_bin LIKE :taskNamePattern ESCAPE '!')
      AND (:taskStatusesJson IS NULL
        OR JSON_CONTAINS(CAST(:taskStatusesJson AS JSON), JSON_QUOTE(task.executionStatus)))
      """;
  String POSTGRES_TASK_MATCH =
      """
      (:taskNamePattern IS NULL
        OR LOWER(task.value->>'name') COLLATE "C" LIKE :taskNamePattern ESCAPE '!')
      AND (:taskStatusesJson IS NULL
        OR CAST(:taskStatusesJson AS jsonb) @> jsonb_build_array(task.value->>'executionStatus'))
      """;
  String PIPELINE_DURATION_FILTER =
      "AND (("
          + NO_TASK_FILTER
          + ") OR task_timings.matched > 0)\n"
          + """
      AND ((:minDuration IS NULL AND :maxDuration IS NULL) OR (
        task_timings.maxEnd >= task_timings.minStart
        AND (:minDuration IS NULL OR task_timings.maxEnd - task_timings.minStart >= :minDuration)
        AND (:maxDuration IS NULL OR task_timings.maxEnd - task_timings.minStart <= :maxDuration)
      ))
      """;

  /**
   * The pipeline is bound as a value, never looked up in a subquery: with a subquery, MySQL 8.4
   * sorts and limits the page before the lateral task filter runs, and a page loses its rows.
   */
  String MYSQL_FILTERED_PIPELINE_STATUSES =
      """
      FROM pipeline_status_time_series history
      LEFT JOIN LATERAL (
        SELECT COUNT(*) matched, MIN(task.startTime) minStart, MAX(task.endTime) maxEnd
        FROM JSON_TABLE(history.json, '$.taskStatus[*]' COLUMNS (
          name TEXT PATH '$.name',
          executionStatus TEXT PATH '$.executionStatus',
          startTime BIGINT PATH '$.startTime',
          endTime BIGINT PATH '$.endTime'
        )) task
        WHERE NOT ("""
          + NO_TASK_FILTER
          + """
          AND :minDuration IS NULL AND :maxDuration IS NULL) AND """
          + MYSQL_TASK_MATCH
          + """
      ) task_timings ON TRUE
      WHERE history.pipelineId = :pipelineId
        AND history.runStartTime >= :startTs AND history.runStartTime <= :endTs
        AND (:minTimestamp IS NULL OR history.timestamp >= :minTimestamp)
        AND (:maxTimestamp IS NULL OR history.timestamp <= :maxTimestamp)
        AND (:statusesJson IS NULL
          OR JSON_CONTAINS(CAST(:statusesJson AS JSON), JSON_EXTRACT(history.json, '$.executionStatus')))
      """
          + PIPELINE_DURATION_FILTER;

  String POSTGRES_FILTERED_PIPELINE_STATUSES =
      """
      FROM pipeline_status_time_series history
      LEFT JOIN LATERAL (
        SELECT COUNT(*) matched,
          MIN((task.value->>'startTime')::bigint) minStart,
          MAX((task.value->>'endTime')::bigint) maxEnd
        FROM jsonb_array_elements(
          COALESCE(NULLIF(history.json->'taskStatus', 'null'::jsonb), '[]'::jsonb)
        ) task(value)
        WHERE NOT ("""
          + NO_TASK_FILTER
          + """
          AND :minDuration IS NULL AND :maxDuration IS NULL) AND """
          + POSTGRES_TASK_MATCH
          + """
      ) task_timings ON TRUE
      WHERE history.pipelineId = :pipelineId
        AND history.runStartTime >= :startTs AND history.runStartTime <= :endTs
        AND (:minTimestamp IS NULL OR history.timestamp >= :minTimestamp)
        AND (:maxTimestamp IS NULL OR history.timestamp <= :maxTimestamp)
        AND (:statusesJson IS NULL
          OR CAST(:statusesJson AS jsonb) @> jsonb_build_array(history.json->>'executionStatus'))
      """
          + PIPELINE_DURATION_FILTER;
  String MYSQL_PIPELINE_STATUS_SELECT =
      "SELECT history.json, CASE WHEN"
          + NO_TASK_FILTER
          + """
          THEN NULL ELSE (
            SELECT JSON_ARRAYAGG(task.taskIndex)
            FROM JSON_TABLE(history.json, '$.taskStatus[*]' COLUMNS (
              taskIndex FOR ORDINALITY,
              name TEXT PATH '$.name',
              executionStatus TEXT PATH '$.executionStatus'
            )) task
            WHERE """
          + MYSQL_TASK_MATCH
          + ") END taskIndexes\n";
  String POSTGRES_PIPELINE_STATUS_SELECT =
      "SELECT history.json, CASE WHEN"
          + NO_TASK_FILTER
          + """
          THEN NULL ELSE (
            SELECT jsonb_agg(task.taskIndex)
            FROM jsonb_array_elements(
              COALESCE(NULLIF(history.json->'taskStatus', 'null'::jsonb), '[]'::jsonb)
            ) WITH ORDINALITY task(value, taskIndex)
            WHERE """
          + POSTGRES_TASK_MATCH
          + ") END taskIndexes\n";

  /**
   * Keyset bounds on (runStartTime, timestamp): an OR chain on MySQL, a row comparison on
   * PostgreSQL
   * (ADR:2026-11-11-a-composite-keyset-page-is-a-row-comparison-on-postgres-and-an-or-chain-on-mysql).
   */
  String MYSQL_PIPELINE_STATUS_CURSORS =
      """
      AND (:beforeStart IS NULL OR history.runStartTime > :beforeStart
        OR (history.runStartTime = :beforeStart AND history.timestamp > :beforeTs))
      AND (:afterStart IS NULL OR history.runStartTime < :afterStart
        OR (history.runStartTime = :afterStart AND history.timestamp < :afterTs))
      """;

  String POSTGRES_PIPELINE_STATUS_CURSORS =
      """
      AND (:beforeStart IS NULL
        OR (history.runStartTime, history.timestamp) > (:beforeStart, :beforeTs))
      AND (:afterStart IS NULL
        OR (history.runStartTime, history.timestamp) < (:afterStart, :afterTs))
      """;
  String PIPELINE_STATUS_ORDER =
      "ORDER BY history.runStartTime <scanOrder>, history.timestamp <scanOrder> LIMIT :limit\n";

  /**
   * The runtime of the run in row {@code pst}, null unless positive. The observability average and
   * the runtime trend both select it, so the two agree
   * (ADR:2026-11-06-pipeline-run-runtime-has-one-sql-definition).
   */
  String MYSQL_RUN_RUNTIME =
      """
      NULLIF(GREATEST(COALESCE(
        (SELECT MAX(task.endTime) - MIN(task.startTime)
          FROM JSON_TABLE(pst.json, '$.taskStatus[*]' COLUMNS (
            startTime BIGINT PATH '$.startTime',
            endTime BIGINT PATH '$.endTime'
          )) task
          WHERE task.startTime IS NOT NULL AND task.endTime IS NOT NULL),
        JSON_EXTRACT(pst.json, '$.endTime') - pst.runStartTime), 0), 0)
      """;

  String POSTGRES_RUN_RUNTIME =
      """
      NULLIF(GREATEST(COALESCE(
        (SELECT MAX((task.value->>'endTime')::bigint) - MIN((task.value->>'startTime')::bigint)
          FROM jsonb_array_elements(
            COALESCE(NULLIF(pst.json->'taskStatus', 'null'::jsonb), '[]'::jsonb)
          ) task(value)
          WHERE task.value->>'startTime' IS NOT NULL AND task.value->>'endTime' IS NOT NULL),
        (pst.json->>'endTime')::bigint - pst.runStartTime), 0), 0)
      """;
  String PIPELINE_RUNS_BETWEEN =
      """
      FROM pipeline_status_time_series pst
      WHERE pst.pipelineId = :pipelineId
        AND pst.runStartTime >= :startTs AND pst.runStartTime <= :endTs
      """;

  /** Null when no run in the range has a runtime. */
  @ConnectionAwareSqlQuery(
      value = "SELECT AVG(" + MYSQL_RUN_RUNTIME + ") " + PIPELINE_RUNS_BETWEEN,
      connectionType = MYSQL)
  @ConnectionAwareSqlQuery(
      value = "SELECT AVG(" + POSTGRES_RUN_RUNTIME + ") " + PIPELINE_RUNS_BETWEEN,
      connectionType = POSTGRES)
  Double averagePipelineRuntime(
      @Bind("pipelineId") String pipelineId,
      @Bind("startTs") long startTs,
      @Bind("endTs") long endTs);

  @ConnectionAwareSqlQuery(
      value = "SELECT COUNT(*) " + MYSQL_FILTERED_PIPELINE_STATUSES,
      connectionType = MYSQL)
  @ConnectionAwareSqlQuery(
      value = "SELECT COUNT(*) " + POSTGRES_FILTERED_PIPELINE_STATUSES,
      connectionType = POSTGRES)
  int countPipelineStatuses(
      @Bind("pipelineId") String pipelineId, @BindMethods PipelineStatusFilter filter);

  @ConnectionAwareSqlQuery(
      value =
          "SELECT EXISTS (SELECT 1 "
              + MYSQL_FILTERED_PIPELINE_STATUSES
              + MYSQL_PIPELINE_STATUS_CURSORS
              + ")",
      connectionType = MYSQL)
  @ConnectionAwareSqlQuery(
      value =
          "SELECT EXISTS (SELECT 1 "
              + POSTGRES_FILTERED_PIPELINE_STATUSES
              + POSTGRES_PIPELINE_STATUS_CURSORS
              + ")",
      connectionType = POSTGRES)
  boolean hasPipelineStatuses(
      @Bind("pipelineId") String pipelineId, @BindMethods PipelineStatusFilter filter);

  @ConnectionAwareSqlQuery(
      value =
          MYSQL_PIPELINE_STATUS_SELECT
              + MYSQL_FILTERED_PIPELINE_STATUSES
              + MYSQL_PIPELINE_STATUS_CURSORS
              + PIPELINE_STATUS_ORDER,
      connectionType = MYSQL)
  @ConnectionAwareSqlQuery(
      value =
          POSTGRES_PIPELINE_STATUS_SELECT
              + POSTGRES_FILTERED_PIPELINE_STATUSES
              + POSTGRES_PIPELINE_STATUS_CURSORS
              + PIPELINE_STATUS_ORDER,
      connectionType = POSTGRES)
  @RegisterRowMapper(PipelineStatusPageMapper.class)
  List<PipelineStatus> listPipelineStatuses(
      @Bind("pipelineId") String pipelineId,
      @BindMethods PipelineStatusFilter filter,
      @Bind("limit") int limit,
      @Define("scanOrder") String scanOrder);

  class PipelineStatusPageMapper implements RowMapper<PipelineStatus> {
    @Override
    public PipelineStatus map(ResultSet rs, StatementContext ctx) throws SQLException {
      PipelineStatus status = JsonUtils.readValue(rs.getString("json"), PipelineStatus.class);
      String indexesJson = rs.getString("taskIndexes");
      if (indexesJson != null) {
        List<Integer> indexes = JsonUtils.readValue(indexesJson, new TypeReference<>() {});
        // SQL ordinality preserves task order without relying on JSON aggregate ordering.
        status.setTaskStatus(
            indexes.stream().sorted().map(i -> status.getTaskStatus().get(i - 1)).toList());
      }
      return status;
    }
  }

  @ConnectionAwareSqlQuery(
      value =
          "SELECT "
              + "  DATE(FROM_UNIXTIME(pst.runStartTime / 1000)) as date_key, "
              + "  pst.executionStatus as status, "
              + "  COUNT(*) as count "
              + "FROM pipeline_status_time_series pst "
              + "INNER JOIN pipeline_entity pe ON pst.pipelineId = pe.id "
              + "WHERE pe.deleted = 0 "
              + "  AND pst.runStartTime >= :startTs "
              + "  AND pst.runStartTime <= :endTs "
              + "  <pipelineFqnFilter> "
              + "  <mysqlServiceTypeFilter> "
              + "  <serviceFilter> "
              + "  <mysqlStatusFilter> "
              + "  <domainFilter> "
              + "  <ownerFilter> "
              + "  <tierFilter> "
              + "GROUP BY date_key, status "
              + "ORDER BY date_key ASC",
      connectionType = MYSQL)
  @ConnectionAwareSqlQuery(
      value =
          "SELECT "
              + "  DATE(TO_TIMESTAMP(pst.runStartTime / 1000)) as date_key, "
              + "  pst.executionStatus as status, "
              + "  COUNT(*) as count "
              + "FROM pipeline_status_time_series pst "
              + "INNER JOIN pipeline_entity pe ON pst.pipelineId = pe.id "
              + "WHERE pe.deleted = false "
              + "  AND pst.runStartTime >= :startTs "
              + "  AND pst.runStartTime <= :endTs "
              + "  <pipelineFqnFilter> "
              + "  <postgresServiceTypeFilter> "
              + "  <serviceFilter> "
              + "  <postgresStatusFilter> "
              + "  <domainFilter> "
              + "  <ownerFilter> "
              + "  <tierFilter> "
              + "GROUP BY date_key, status "
              + "ORDER BY date_key ASC",
      connectionType = POSTGRES)
  @RegisterRowMapper(SharedRowMappers.ExecutionTrendRowMapper.class)
  List<SharedRowMappers.ExecutionTrendRow> getExecutionTrendData(
      @Bind("startTs") Long startTs,
      @Bind("endTs") Long endTs,
      @Define("pipelineFqnFilter") String pipelineFqnFilter,
      @Define("mysqlServiceTypeFilter") String mysqlServiceTypeFilter,
      @Define("postgresServiceTypeFilter") String postgresServiceTypeFilter,
      @Define("serviceFilter") String serviceFilter,
      @Define("mysqlStatusFilter") String mysqlStatusFilter,
      @Define("postgresStatusFilter") String postgresStatusFilter,
      @Define("domainFilter") String domainFilter,
      @Define("ownerFilter") String ownerFilter,
      @Define("tierFilter") String tierFilter,
      @Bind("psService") String psService,
      @Bind("psServiceType") String psServiceType,
      @Bind("psStatus") String psStatus,
      @Bind("psTier") String psTier);

  @ConnectionAwareSqlQuery(
      value =
          "WITH runtime_calc AS ( "
              + "  SELECT "
              + "    pst.*, "
              + "    pe.fqnHash, "
              + MYSQL_RUN_RUNTIME
              + "    AS runtime "
              + "  FROM pipeline_status_time_series pst "
              + "  INNER JOIN pipeline_entity pe ON pst.pipelineId = pe.id "
              + "  WHERE pe.deleted = 0 "
              + "    AND pst.runStartTime >= :startTs "
              + "    AND pst.runStartTime <= :endTs "
              + "    <pipelineFqnFilter> "
              + "    <mysqlServiceTypeFilter> "
              + "    <serviceFilter> "
              + "    <mysqlStatusFilter> "
              + "    <domainFilter> "
              + "    <ownerFilter> "
              + "    <tierFilter> "
              + ") "
              + "SELECT "
              + "  DATE(FROM_UNIXTIME(runStartTime / 1000)) as date_key, "
              + "  MIN(runStartTime) as first_timestamp, "
              + "  MAX(runtime) as max_runtime, "
              + "  MIN(runtime) as min_runtime, "
              + "  AVG(runtime) as avg_runtime, "
              + "  COUNT(DISTINCT fqnHash) as total_pipelines "
              + "FROM runtime_calc "
              + "WHERE runtime IS NOT NULL "
              + "GROUP BY date_key "
              + "ORDER BY date_key ASC",
      connectionType = MYSQL)
  @ConnectionAwareSqlQuery(
      value =
          "WITH runtime_calc AS ( "
              + "  SELECT "
              + "    pst.runStartTime, "
              + "    pst.json, "
              + "    pe.fqnHash, "
              + POSTGRES_RUN_RUNTIME
              + "    AS runtime "
              + "  FROM pipeline_status_time_series pst "
              + "  INNER JOIN pipeline_entity pe ON pst.pipelineId = pe.id "
              + "  WHERE pe.deleted = false "
              + "    AND pst.runStartTime >= :startTs "
              + "    AND pst.runStartTime <= :endTs "
              + "    <pipelineFqnFilter> "
              + "    <postgresServiceTypeFilter> "
              + "    <serviceFilter> "
              + "    <postgresStatusFilter> "
              + "    <domainFilter> "
              + "    <ownerFilter> "
              + "    <tierFilter> "
              + ") "
              + "SELECT "
              + "  DATE(TO_TIMESTAMP(runStartTime / 1000)) as date_key, "
              + "  MIN(runStartTime) as first_timestamp, "
              + "  MAX(runtime) as max_runtime, "
              + "  MIN(runtime) as min_runtime, "
              + "  AVG(runtime) as avg_runtime, "
              + "  COUNT(DISTINCT fqnHash) as total_pipelines "
              + "FROM runtime_calc "
              + "WHERE runtime IS NOT NULL "
              + "GROUP BY date_key "
              + "ORDER BY date_key ASC",
      connectionType = POSTGRES)
  @RegisterRowMapper(SharedRowMappers.RuntimeTrendRowMapper.class)
  List<SharedRowMappers.RuntimeTrendRow> getRuntimeTrendData(
      @Bind("startTs") Long startTs,
      @Bind("endTs") Long endTs,
      @Define("pipelineFqnFilter") String pipelineFqnFilter,
      @Define("mysqlServiceTypeFilter") String mysqlServiceTypeFilter,
      @Define("postgresServiceTypeFilter") String postgresServiceTypeFilter,
      @Define("serviceFilter") String serviceFilter,
      @Define("mysqlStatusFilter") String mysqlStatusFilter,
      @Define("postgresStatusFilter") String postgresStatusFilter,
      @Define("domainFilter") String domainFilter,
      @Define("ownerFilter") String ownerFilter,
      @Define("tierFilter") String tierFilter,
      @Bind("psService") String psService,
      @Bind("psServiceType") String psServiceType,
      @Bind("psStatus") String psStatus,
      @Bind("psTier") String psTier);

  @ConnectionAwareSqlQuery(
      value =
          "SELECT "
              + "  JSON_UNQUOTE(JSON_EXTRACT(pe.json, '$.serviceType')) as service_type, "
              + "  COUNT(*) as pipeline_count "
              + "FROM pipeline_entity pe "
              + "LEFT JOIN pipeline_status_time_series pst "
              + "  ON pe.id = pst.pipelineId "
              + "WHERE pe.deleted = 0 "
              + "  <mysqlServiceTypeFilter> "
              + "  <serviceFilter> "
              + "  <mysqlStatusFilter> "
              + "  <domainFilter> "
              + "  <ownerFilter> "
              + "  <tierFilter> "
              + "  <startTsFilter> "
              + "  <endTsFilter> "
              + "GROUP BY service_type",
      connectionType = MYSQL)
  @ConnectionAwareSqlQuery(
      value =
          "SELECT "
              + "  pe.json->>'serviceType' as service_type, "
              + "  COUNT(*) as pipeline_count "
              + "FROM pipeline_entity pe "
              + "LEFT JOIN pipeline_status_time_series pst "
              + "  ON pe.id = pst.pipelineId "
              + "WHERE pe.deleted = false "
              + "  <postgresServiceTypeFilter> "
              + "  <serviceFilter> "
              + "  <postgresStatusFilter> "
              + "  <domainFilter> "
              + "  <ownerFilter> "
              + "  <tierFilter> "
              + "  <startTsFilter> "
              + "  <endTsFilter> "
              + "GROUP BY service_type",
      connectionType = POSTGRES)
  @RegisterRowMapper(SharedRowMappers.ServiceBreakdownRowMapper.class)
  List<SharedRowMappers.ServiceBreakdownRow> getServiceBreakdown(
      @Define("mysqlServiceTypeFilter") String mysqlServiceTypeFilter,
      @Define("postgresServiceTypeFilter") String postgresServiceTypeFilter,
      @Define("serviceFilter") String serviceFilter,
      @Define("mysqlStatusFilter") String mysqlStatusFilter,
      @Define("postgresStatusFilter") String postgresStatusFilter,
      @Define("domainFilter") String domainFilter,
      @Define("ownerFilter") String ownerFilter,
      @Define("tierFilter") String tierFilter,
      @Define("startTsFilter") String startTsFilter,
      @Define("endTsFilter") String endTsFilter,
      @Bind("psService") String psService,
      @Bind("psServiceType") String psServiceType,
      @Bind("psStatus") String psStatus,
      @Bind("psTier") String psTier);

  @ConnectionAwareSqlQuery(
      value =
          "SELECT "
              + "  COUNT(DISTINCT pe.fqnHash) as total_pipelines, "
              + "  COUNT(DISTINCT CASE WHEN pst.pipelineId IS NOT NULL THEN pe.id END) as active_pipelines, "
              + "  COUNT(DISTINCT CASE WHEN pst.executionStatus = 'Successful' THEN pe.fqnHash END) as successful_pipelines, "
              + "  COUNT(DISTINCT CASE WHEN pst.executionStatus = 'Failed' THEN pe.fqnHash END) as failed_pipelines "
              + "FROM pipeline_entity pe "
              + "LEFT JOIN pipeline_status_time_series pst "
              + "  ON pe.id = pst.pipelineId "
              + "WHERE pe.deleted = 0 "
              + "  <mysqlServiceTypeFilter> "
              + "  <serviceFilter> "
              + "  <mysqlStatusFilter> "
              + "  <domainFilter> "
              + "  <ownerFilter> "
              + "  <tierFilter> "
              + "  <startTsFilter> "
              + "  <endTsFilter>",
      connectionType = MYSQL)
  @ConnectionAwareSqlQuery(
      value =
          "SELECT "
              + "  COUNT(DISTINCT pe.fqnHash) as total_pipelines, "
              + "  COUNT(DISTINCT CASE WHEN pst.pipelineId IS NOT NULL THEN pe.id END) as active_pipelines, "
              + "  COUNT(DISTINCT CASE WHEN pst.executionStatus = 'Successful' THEN pe.fqnHash END) as successful_pipelines, "
              + "  COUNT(DISTINCT CASE WHEN pst.executionStatus = 'Failed' THEN pe.fqnHash END) as failed_pipelines "
              + "FROM pipeline_entity pe "
              + "LEFT JOIN pipeline_status_time_series pst "
              + "  ON pe.id = pst.pipelineId "
              + "WHERE pe.deleted = false "
              + "  <postgresServiceTypeFilter> "
              + "  <serviceFilter> "
              + "  <postgresStatusFilter> "
              + "  <domainFilter> "
              + "  <ownerFilter> "
              + "  <tierFilter> "
              + "  <startTsFilter> "
              + "  <endTsFilter>",
      connectionType = POSTGRES)
  @RegisterRowMapper(SharedRowMappers.PipelineMetricsRowMapper.class)
  SharedRowMappers.PipelineMetricsRow getPipelineMetricsData(
      @Define("mysqlServiceTypeFilter") String mysqlServiceTypeFilter,
      @Define("postgresServiceTypeFilter") String postgresServiceTypeFilter,
      @Define("serviceFilter") String serviceFilter,
      @Define("mysqlStatusFilter") String mysqlStatusFilter,
      @Define("postgresStatusFilter") String postgresStatusFilter,
      @Define("domainFilter") String domainFilter,
      @Define("ownerFilter") String ownerFilter,
      @Define("tierFilter") String tierFilter,
      @Define("startTsFilter") String startTsFilter,
      @Define("endTsFilter") String endTsFilter,
      @Bind("psService") String psService,
      @Bind("psServiceType") String psServiceType,
      @Bind("psStatus") String psStatus,
      @Bind("psTier") String psTier);

  @ConnectionAwareSqlQuery(
      value =
          "SELECT pe.id, pe.json, "
              + "(SELECT pst_latest.json FROM pipeline_status_time_series pst_latest "
              + " WHERE pst_latest.pipelineId = pe.id "
              + " ORDER BY pst_latest.runStartTime DESC, pst_latest.timestamp DESC LIMIT 1) as latest_status "
              + "FROM pipeline_entity pe "
              + "WHERE pe.deleted = 0 "
              + "  <serviceFilter> "
              + "  AND (:serviceType IS NULL OR JSON_UNQUOTE(JSON_EXTRACT(pe.json, '$.serviceType')) = :serviceType) "
              + "  <domainFilter> "
              + "  <ownerFilter> "
              + "  <tierFilter> "
              + "  AND (:search IS NULL OR pe.name LIKE CONCAT('%', :search, '%') OR JSON_UNQUOTE(JSON_EXTRACT(pe.json, '$.fullyQualifiedName')) LIKE CONCAT('%', :search, '%')) "
              + "  <mysqlStatusFilter> "
              + "ORDER BY pe.name "
              + "LIMIT :limit OFFSET :offset",
      connectionType = MYSQL)
  @ConnectionAwareSqlQuery(
      value =
          "SELECT pe.id, pe.json, "
              + "(SELECT pst_latest.json FROM pipeline_status_time_series pst_latest "
              + " WHERE pst_latest.pipelineId = pe.id "
              + " ORDER BY pst_latest.runStartTime DESC, pst_latest.timestamp DESC LIMIT 1) as latest_status "
              + "FROM pipeline_entity pe "
              + "WHERE pe.deleted = false "
              + "  <serviceFilter> "
              + "  AND (:serviceType IS NULL OR pe.json->>'serviceType' = :serviceType) "
              + "  <domainFilter> "
              + "  <ownerFilter> "
              + "  <tierFilter> "
              + "  AND (:search IS NULL OR pe.name LIKE '%' || :search || '%' OR pe.json->>'fullyQualifiedName' LIKE '%' || :search || '%') "
              + "  <postgresStatusFilter> "
              + "ORDER BY pe.name "
              + "LIMIT :limit OFFSET :offset",
      connectionType = POSTGRES)
  @RegisterRowMapper(SharedRowMappers.PipelineSummaryRowMapper.class)
  List<SharedRowMappers.PipelineSummaryRow> listPipelineSummariesFiltered(
      @Define("serviceFilter") String serviceFilter,
      @Bind("serviceType") String serviceType,
      @Define("domainFilter") String domainFilter,
      @Define("ownerFilter") String ownerFilter,
      @Define("tierFilter") String tierFilter,
      @Define("mysqlStatusFilter") String mysqlStatusFilter,
      @Define("postgresStatusFilter") String postgresStatusFilter,
      @Bind("search") String search,
      @Bind("limit") int limit,
      @Bind("offset") int offset,
      @Bind("psService") String psService,
      @Bind("psStatus") String psStatus,
      @Bind("psTier") String psTier);

  @ConnectionAwareSqlQuery(
      value =
          "SELECT COUNT(DISTINCT pe.id) "
              + "FROM pipeline_entity pe "
              + "WHERE pe.deleted = 0 "
              + "  <serviceFilter> "
              + "  AND (:serviceType IS NULL OR JSON_UNQUOTE(JSON_EXTRACT(pe.json, '$.serviceType')) = :serviceType) "
              + "  <domainFilter> "
              + "  <ownerFilter> "
              + "  <tierFilter> "
              + "  AND (:search IS NULL OR pe.name LIKE CONCAT('%', :search, '%') OR JSON_UNQUOTE(JSON_EXTRACT(pe.json, '$.fullyQualifiedName')) LIKE CONCAT('%', :search, '%')) "
              + "  <mysqlStatusFilter>",
      connectionType = MYSQL)
  @ConnectionAwareSqlQuery(
      value =
          "SELECT COUNT(DISTINCT pe.id) "
              + "FROM pipeline_entity pe "
              + "WHERE pe.deleted = false "
              + "  <serviceFilter> "
              + "  AND (:serviceType IS NULL OR pe.json->>'serviceType' = :serviceType) "
              + "  <domainFilter> "
              + "  <ownerFilter> "
              + "  <tierFilter> "
              + "  AND (:search IS NULL OR pe.name LIKE '%' || :search || '%' OR pe.json->>'fullyQualifiedName' LIKE '%' || :search || '%') "
              + "  <postgresStatusFilter>",
      connectionType = POSTGRES)
  int countPipelineSummariesFiltered(
      @Define("serviceFilter") String serviceFilter,
      @Bind("serviceType") String serviceType,
      @Define("domainFilter") String domainFilter,
      @Define("ownerFilter") String ownerFilter,
      @Define("tierFilter") String tierFilter,
      @Define("mysqlStatusFilter") String mysqlStatusFilter,
      @Define("postgresStatusFilter") String postgresStatusFilter,
      @Bind("search") String search,
      @Bind("psService") String psService,
      @Bind("psStatus") String psStatus,
      @Bind("psTier") String psTier);
}
