package org.openmetadata.service.governance.workflows.trigger;

import static org.openmetadata.service.jdbi3.locator.ConnectionType.MYSQL;
import static org.openmetadata.service.jdbi3.locator.ConnectionType.POSTGRES;

import java.util.List;
import org.jdbi.v3.sqlobject.config.RegisterConstructorMapper;
import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.customizer.BindList;
import org.jdbi.v3.sqlobject.statement.SqlQuery;
import org.jdbi.v3.sqlobject.statement.SqlUpdate;
import org.openmetadata.service.jdbi3.locator.ConnectionAwareSqlQuery;
import org.openmetadata.service.jdbi3.locator.ConnectionAwareSqlUpdate;
import org.openmetadata.service.util.jdbi.BindJson;

/** The SQL of workflow starts and pending starts. Times are the database's clock, in ms. */
public interface StartsDao {
  String NOW_MYSQL = "CAST(UNIX_TIMESTAMP(NOW(3)) * 1000 AS SIGNED)";
  String NOW_POSTGRES = "CAST(EXTRACT(EPOCH FROM clock_timestamp()) * 1000 AS BIGINT)";
  String PENDING_COLUMNS =
      "runId, workflowKey, entityId, eventOffset, attempts, nextAttemptAt, status, lastError, ";

  /** A pending start as stored; {@code start} is the start's JSON. */
  record PendingRow(
      String runId,
      String workflowKey,
      String entityId,
      long eventOffset,
      int attempts,
      long nextAttemptAt,
      String status,
      String lastError,
      String start) {}

  @ConnectionAwareSqlUpdate(
      value =
          "INSERT IGNORE INTO workflow_start (runId, workflowKey, entityId, createdAt) "
              + "VALUES (:runId, :workflowKey, :entityId, "
              + NOW_MYSQL
              + ")",
      connectionType = MYSQL)
  @ConnectionAwareSqlUpdate(
      value =
          "INSERT INTO workflow_start (runId, workflowKey, entityId, createdAt) "
              + "VALUES (:runId, :workflowKey, :entityId, "
              + NOW_POSTGRES
              + ") ON CONFLICT (runId) DO NOTHING",
      connectionType = POSTGRES)
  int insertStart(
      @Bind("runId") String runId,
      @Bind("workflowKey") String workflowKey,
      @Bind("entityId") String entityId);

  @SqlUpdate("DELETE FROM workflow_start WHERE runId IN (<runIds>)")
  int deleteStarts(@BindList("runIds") List<String> runIds);

  @ConnectionAwareSqlUpdate(
      value =
          "INSERT INTO workflow_pending_start ("
              + PENDING_COLUMNS
              + "variables) VALUES (:runId, :workflowKey, :entityId, :eventOffset, 0, "
              + NOW_MYSQL
              + ", 'PENDING', :lastError, :start) "
              + "ON DUPLICATE KEY UPDATE runId = runId",
      connectionType = MYSQL)
  @ConnectionAwareSqlUpdate(
      value =
          "INSERT INTO workflow_pending_start ("
              + PENDING_COLUMNS
              + "variables) VALUES (:runId, :workflowKey, :entityId, :eventOffset, 0, "
              + NOW_POSTGRES
              + ", 'PENDING', :lastError, :start :: jsonb) ON CONFLICT (runId) DO NOTHING",
      connectionType = POSTGRES)
  int insertPending(
      @Bind("runId") String runId,
      @Bind("workflowKey") String workflowKey,
      @Bind("entityId") String entityId,
      @Bind("eventOffset") long eventOffset,
      @Bind("lastError") String lastError,
      @BindJson("start") String start);

  /** A workflow and entity with a pending start. */
  record HeldRow(String entityId, String workflowKey) {}

  /** The workflows of {@code entityIds} with a pending start that is not waiting for attention. */
  @SqlQuery(
      "SELECT DISTINCT entityId, workflowKey FROM workflow_pending_start"
          + " WHERE status = 'PENDING' AND entityId IN (<entityIds>)")
  @RegisterConstructorMapper(HeldRow.class)
  List<HeldRow> held(@BindList("entityIds") List<String> entityIds);

  /** The oldest pending start of each workflow and entity, when it is due. */
  @ConnectionAwareSqlQuery(
      value =
          "SELECT "
              + PENDING_COLUMNS
              + "variables AS start FROM workflow_pending_start p WHERE status = 'PENDING' "
              + "AND nextAttemptAt <= "
              + NOW_MYSQL
              + " AND eventOffset = (SELECT MIN(q.eventOffset) FROM workflow_pending_start q "
              + "WHERE q.entityId = p.entityId AND q.workflowKey = p.workflowKey"
              + " AND q.status = 'PENDING') ORDER BY eventOffset LIMIT :limit",
      connectionType = MYSQL)
  @ConnectionAwareSqlQuery(
      value =
          "SELECT "
              + PENDING_COLUMNS
              + "variables::text AS start FROM workflow_pending_start p WHERE status = 'PENDING' "
              + "AND nextAttemptAt <= "
              + NOW_POSTGRES
              + " AND eventOffset = (SELECT MIN(q.eventOffset) FROM workflow_pending_start q "
              + "WHERE q.entityId = p.entityId AND q.workflowKey = p.workflowKey"
              + " AND q.status = 'PENDING') ORDER BY eventOffset LIMIT :limit",
      connectionType = POSTGRES)
  @RegisterConstructorMapper(PendingRow.class)
  List<PendingRow> due(@Bind("limit") int limit);

  /** How many pending starts are in one status. */
  record StatusCount(String status, long starts) {}

  @SqlQuery("SELECT status, COUNT(*) AS starts FROM workflow_pending_start GROUP BY status")
  @RegisterConstructorMapper(StatusCount.class)
  List<StatusCount> countsByStatus();

  @SqlUpdate("DELETE FROM workflow_pending_start WHERE runId = :runId")
  int deletePending(@Bind("runId") String runId);

  @ConnectionAwareSqlUpdate(
      value =
          "UPDATE workflow_pending_start SET attempts = :attempts, status = :status, "
              + "lastError = :lastError, nextAttemptAt = "
              + NOW_MYSQL
              + " + :delayMillis WHERE runId = :runId",
      connectionType = MYSQL)
  @ConnectionAwareSqlUpdate(
      value =
          "UPDATE workflow_pending_start SET attempts = :attempts, status = :status, "
              + "lastError = :lastError, nextAttemptAt = "
              + NOW_POSTGRES
              + " + :delayMillis WHERE runId = :runId",
      connectionType = POSTGRES)
  int reschedule(
      @Bind("runId") String runId,
      @Bind("attempts") int attempts,
      @Bind("status") String status,
      @Bind("lastError") String lastError,
      @Bind("delayMillis") long delayMillis);
}
