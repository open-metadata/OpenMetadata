package org.openmetadata.service.jdbi3;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.core.statement.SqlStatements;
import org.jdbi.v3.core.statement.UnableToExecuteStatementException;
import org.jdbi.v3.sqlobject.SqlObjectPlugin;
import org.jdbi.v3.sqlobject.SqlObjects;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.openmetadata.it.util.ScratchDatabase;
import org.openmetadata.it.util.TestLane;
import org.openmetadata.schema.entity.data.Pipeline;
import org.openmetadata.schema.entity.data.PipelineStatus;
import org.openmetadata.schema.exception.JsonParsingException;
import org.openmetadata.schema.type.PipelineExecutionTrend;
import org.openmetadata.schema.type.PipelineExecutionTrendList;
import org.openmetadata.schema.type.Status;
import org.openmetadata.schema.type.StatusType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.locator.ConnectionAwareAnnotationSqlLocator;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.migration.utils.v212.PipelineRunIdCollationAlignment;
import org.openmetadata.service.migration.utils.v212.PipelineStatusTableMigration;
import org.openmetadata.service.util.FullyQualifiedName;
import org.openmetadata.service.util.PipelineStatusUtils;
import org.openmetadata.service.util.RestUtil;

/**
 * Pipeline runs live in their own table and rank by when they started, not by their key
 * (ADR:2026-12-11-each-time-series-kind-has-its-own-table-and-contract,
 * ADR:2026-12-10-pipeline-runs-are-ordered-by-their-start-time). The runs are keyed like Airflow
 * runs: an old slot backfilled now carries a key weeks before the run.
 */
// Replaces the static Entity collection DAO and pipeline repository
@Tag(TestLane.SERIAL)
class PipelineStatusTableSqlIT {
  private static final String FQN = "pipeline_service.backfilled_pipeline";
  private static final String DELETED_FQN = "pipeline_service.hard_deleted_pipeline";
  private static final String SHARED_EXTENSION = "pipeline.pipelineStatus";
  private static final String START_TIME = "startTime";
  private static final List<String> OTHER_FQNS =
      List.of("pipeline_service.other_pipeline_a", "pipeline_service.other_pipeline_b");

  // Within ten seconds of 12:07:30 UTC two days ago: inside the 30-day window, and on one trend
  // date in any session time zone, since every UTC offset is a whole number of quarter hours.
  private static final long BASE =
      Instant.now()
          .truncatedTo(ChronoUnit.DAYS)
          .minus(Duration.ofDays(2))
          .plus(Duration.parse("PT12H7M30S"))
          .toEpochMilli();

  /** A backfill of a slot 20 days old that ran last, and failed. */
  private static final long BACKFILL = BASE - Duration.ofDays(20).toMillis();

  /** Sends its own start time, earlier than its first task's start. */
  private static final long SENT_START = BASE + 6_000;

  private static final long SCHEDULED = BASE + 3_000;

  /** No task started and no start time: ranks by its key. */
  private static final long QUEUED = BASE + 2_000;

  /** A slot 40 days old whose run started at BASE + 1,000 and ended 600 ms later. */
  private static final long OLD_SLOT = BASE - Duration.ofDays(40).toMillis();

  private static final String EDGE_FQN = "pipeline_service.edge_case_pipeline";

  /**
   * Stored runs in shapes a connector or an older server may have left, each with the start time
   * it must move with (null: none). The migration computes it in SQL and the server with {@code
   * PipelineStatusUtils.withStartTime}, so the two must agree.
   */
  private static final List<EdgeRun> EDGE_RUNS =
      List.of(
          new EdgeRun(
              1,
              "\"taskStatus\":[{\"name\":\"a\",\"startTime\":300},{\"name\":\"b\",\"startTime\":100}]",
              100L),
          new EdgeRun(
              2, "\"startTime\":0,\"taskStatus\":[{\"name\":\"a\",\"startTime\":500}]", 500L),
          new EdgeRun(
              3, "\"startTime\":null,\"taskStatus\":[{\"name\":\"a\",\"startTime\":600}]", 600L),
          new EdgeRun(
              4, "\"startTime\":900,\"taskStatus\":[{\"name\":\"a\",\"startTime\":100}]", 900L),
          new EdgeRun(
              5,
              "\"startTime\":-5,\"taskStatus\":[{\"name\":\"a\",\"startTime\":0},{\"name\":\"b\"}]",
              null),
          new EdgeRun(
              6,
              "\"taskStatus\":[{\"name\":\"a\",\"startTime\":null},"
                  + "{\"name\":\"b\",\"startTime\":-1},{\"name\":\"c\",\"startTime\":700}]",
              700L),
          new EdgeRun(7, "\"taskStatus\":[]", null),
          new EdgeRun(8, "\"taskStatus\":null", null),
          new EdgeRun(9, "\"error\":{\"message\":\"\\\"quoted\\\" é\"}", null),
          new EdgeRun(
              10,
              "\"startTime\":\"soon\",\"taskStatus\":[{\"name\":\"a\",\"startTime\":\"later\"},"
                  + "{\"name\":\"b\",\"startTime\":800}]",
              800L),
          new EdgeRun(11, "\"taskStatus\":{\"name\":\"not a list\"}", null));

  @Test
  void runsMoveAndRankByTheirStartOnMysql() {
    assumeTrue(ScratchDatabase.dialect() == ConnectionType.MYSQL, "MySQL only");
    ScratchDatabase.withJdbi(scratch -> check(scratch, ConnectionType.MYSQL));
  }

  @Test
  void runsMoveAndRankByTheirStartOnPostgres() {
    assumeTrue(ScratchDatabase.dialect() == ConnectionType.POSTGRES, "PostgreSQL only");
    ScratchDatabase.withJdbi(scratch -> check(scratch, ConnectionType.POSTGRES));
  }

  /**
   * An install first set up with another default collation keeps it on pipeline_entity.id, and
   * MySQL refuses to compare it with the run table's pipelineId. The migration gives pipelineId the
   * collation of pipeline_entity.id before runs move, so every join of runs to pipelines works.
   */
  @Test
  void pipelineIdTakesTheCollationOfPipelineIdsOnMysql() {
    assumeTrue(ScratchDatabase.dialect() == ConnectionType.MYSQL, "MySQL only");
    ScratchDatabase.withJdbi(
        scratch -> {
          try (Handle handle = scratch.open()) {
            PipelineStatusTables.create(handle, ConnectionType.MYSQL);
            handle.execute(
                "ALTER TABLE pipeline_entity MODIFY id VARCHAR(36) "
                    + "CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
            PipelineStatusTables.addPipeline(handle, ConnectionType.MYSQL, FQN);
            assertThrows(
                UnableToExecuteStatementException.class,
                () -> countPipelinesJoinedToRuns(handle),
                "an older install's pipeline ids do not compare with the new table's");

            assertTrue(PipelineRunIdCollationAlignment.alignOnMySql(handle));
            assertEquals(1, countPipelinesJoinedToRuns(handle));
            assertFalse(
                PipelineRunIdCollationAlignment.alignOnMySql(handle),
                "a second run changes nothing");
          }
        });
  }

  private static int countPipelinesJoinedToRuns(Handle handle) {
    return handle
        .createQuery(
            "SELECT COUNT(*) FROM pipeline_entity pe "
                + "LEFT JOIN pipeline_status_time_series pst ON pst.pipelineId = pe.id")
        .mapTo(Integer.class)
        .one();
  }

  @SuppressWarnings("unchecked")
  private void check(Jdbi jdbi, ConnectionType dialect) {
    jdbi.installPlugin(new SqlObjectPlugin());
    jdbi.getConfig(SqlStatements.class).setUnusedBindingAllowed(true);
    jdbi.getConfig(SqlObjects.class)
        .setSqlLocator(new ConnectionAwareAnnotationSqlLocator(dialect.label));
    CollectionDAO originalDao = Entity.getCollectionDAO();
    EntityRepository<?> originalRepository = Entity.getEntityRepository(Entity.PIPELINE);
    try (Handle handle = jdbi.open()) {
      PipelineStatusTables.create(handle, dialect);
      String pipelineId = PipelineStatusTables.addPipeline(handle, dialect, FQN);
      seedSharedTable(handle, dialect);
      String edgePipelineId = PipelineStatusTables.addPipeline(handle, dialect, EDGE_FQN);
      for (EdgeRun edge : EDGE_RUNS) {
        insertShared(handle, dialect == ConnectionType.MYSQL, edge.key(), edge.json());
      }
      for (String other : OTHER_FQNS) {
        PipelineStatusTables.addPipeline(handle, dialect, other);
        insertShared(
            handle,
            dialect == ConnectionType.MYSQL,
            other,
            SHARED_EXTENSION,
            run(BASE, StatusType.Successful));
      }

      // Batches of two, so the pages of pipelines and of runs both continue (four pipelines, five
      // runs of FQN): one pass moves every run. The rerun moves nothing more.
      int storedRuns = OTHER_FQNS.size() + 5 + EDGE_RUNS.size();
      PipelineStatusTableMigration.moveRuns(handle, dialect, 2);
      assertEquals(storedRuns, countMovedRuns(handle));
      PipelineStatusTableMigration.moveRuns(handle, dialect);
      assertEquals(storedRuns, countMovedRuns(handle));
      checkMove(handle, pipelineId);
      checkEdgeRuns(handle, edgePipelineId);

      CollectionDAO dao = jdbi.onDemand(CollectionDAO.class);
      Entity.setCollectionDAO(dao);
      PipelineRepository repository = new PipelineRepository();
      PipelineStatusTimeSeriesDAO runs = dao.pipelineStatusTimeSeriesDao();

      assertEquals(BACKFILL, latest(runs, pipelineId));
      checkStatusPages(repository);
      checkLookupByKey(repository);
      checkAggregates(repository, pipelineId);
      runs.deleteAll(pipelineId);
      assertEquals(List.of(), runs.listAll(pipelineId));
    } finally {
      Entity.setCollectionDAO(originalDao);
      Entity.registerEntity(
          Pipeline.class, Entity.PIPELINE, (EntityRepository<Pipeline>) originalRepository);
    }
  }

  /**
   * Every run of an existing pipeline moves once, with its start time filled from its tasks; a
   * rerun moves nothing more. Runs of a pipeline deleted before and other kinds stay put.
   */
  private void checkMove(Handle handle, String pipelineId) {
    Map<Long, Long> startTimes = new HashMap<>();
    Map<Long, Long> runStartTimes = new HashMap<>();
    handle
        .createQuery(
            "SELECT timestamp, json, runStartTime FROM pipeline_status_time_series "
                + "WHERE pipelineId = :pipelineId")
        .bind("pipelineId", pipelineId)
        .map(
            (rs, ctx) -> {
              PipelineStatus run = JsonUtils.readValue(rs.getString("json"), PipelineStatus.class);
              startTimes.put(rs.getLong("timestamp"), run.getStartTime());
              runStartTimes.put(rs.getLong("timestamp"), rs.getLong("runStartTime"));
              return run;
            })
        .list();
    assertEquals(BASE + 5_000, startTimes.get(BACKFILL));
    assertEquals(BASE + 4_500, startTimes.get(SENT_START));
    assertEquals(BASE + 4_000, startTimes.get(SCHEDULED));
    assertNull(startTimes.get(QUEUED));
    assertEquals(BASE + 1_000, startTimes.get(OLD_SLOT));
    assertEquals(
        Map.of(
            BACKFILL, BASE + 5_000,
            SENT_START, BASE + 4_500,
            SCHEDULED, BASE + 4_000,
            QUEUED, QUEUED,
            OLD_SLOT, BASE + 1_000),
        runStartTimes);
    assertEquals(
        List.of(DELETED_FQN + "/" + SHARED_EXTENSION, FQN + "/other"),
        handle
            .createQuery(
                "SELECT entityFQNHash, extension FROM entity_extension_time_series "
                    + "ORDER BY extension DESC")
            .map(
                (rs, ctx) ->
                    (rs.getString("entityFQNHash").equals(FullyQualifiedName.buildHash(FQN))
                            ? FQN
                            : DELETED_FQN)
                        + "/"
                        + rs.getString("extension"))
            .list());
  }

  /** Each edge run moves with the start the server would give it, and nothing else changes. */
  private static void checkEdgeRuns(Handle handle, String pipelineId) {
    for (EdgeRun edge : EDGE_RUNS) {
      JsonNode moved =
          JsonUtils.readTree(
              handle
                  .createQuery(
                      "SELECT json FROM pipeline_status_time_series "
                          + "WHERE pipelineId = :pipelineId AND timestamp = :timestamp")
                  .bind("pipelineId", pipelineId)
                  .bind("timestamp", edge.key())
                  .mapTo(String.class)
                  .one());
      assertEquals(edge.start(), moved.has(START_TIME) ? moved.get(START_TIME).asLong() : null);
      assertEquals(withoutStart(JsonUtils.readTree(edge.json())), withoutStart(moved));
      assertServerAgrees(edge);
    }
  }

  // The server's rule, for the runs its model can read.
  private static void assertServerAgrees(EdgeRun edge) {
    PipelineStatus status;
    try {
      status = JsonUtils.readValue(edge.json(), PipelineStatus.class);
    } catch (JsonParsingException unreadable) {
      return;
    }
    assertEquals(edge.start(), PipelineStatusUtils.withStartTime(status).getStartTime());
  }

  private static JsonNode withoutStart(JsonNode run) {
    ObjectNode copy = run.deepCopy();
    copy.remove(START_TIME);
    return copy;
  }

  /** The status list orders, ranges and pages runs by their start, newest first. */
  private void checkStatusPages(PipelineRepository repository) {
    List<Long> newestFirst = List.of(BACKFILL, SENT_START, SCHEDULED, QUEUED, OLD_SLOT);
    assertEquals(newestFirst, keys(page(repository, BASE, BASE + 10_000, 10, null, null)));

    ResultList<PipelineStatus> first = page(repository, BASE, BASE + 10_000, 2, null, null);
    assertEquals(List.of(BACKFILL, SENT_START), keys(first));
    assertNull(first.getPaging().getBefore());
    assertEquals(cursor(BASE + 4_500, SENT_START), first.getPaging().getAfter());
    ResultList<PipelineStatus> second =
        page(repository, BASE, BASE + 10_000, 2, null, first.getPaging().getAfter());
    assertEquals(List.of(SCHEDULED, QUEUED), keys(second));
    ResultList<PipelineStatus> last =
        page(repository, BASE, BASE + 10_000, 2, null, second.getPaging().getAfter());
    assertEquals(List.of(OLD_SLOT), keys(last));
    assertNull(last.getPaging().getAfter());
    assertEquals(
        List.of(SCHEDULED, QUEUED),
        keys(page(repository, BASE, BASE + 10_000, 2, last.getPaging().getBefore(), null)));

    assertEquals(
        List.of(SENT_START, SCHEDULED),
        keys(page(repository, BASE + 4_000, BASE + 4_600, 10, null, null)));
  }

  /**
   * A client that finds a run by its key (OpenLineage, within a second of the run id's time) reads
   * it whatever its start time: the backfill started weeks after its key, the other run 1.5 s
   * before it (ADR:2026-11-18-openlineage-run-status-is-one-row-per-run-keyed-by-its-runid-time).
   */
  private void checkLookupByKey(PipelineRepository repository) {
    assertEquals(List.of(BACKFILL), keys(keyRange(repository, BACKFILL, BACKFILL + 999)));
    assertEquals(List.of(SENT_START), keys(keyRange(repository, SENT_START, SENT_START + 999)));
    assertEquals(List.of(), keys(keyRange(repository, SENT_START + 1, SENT_START + 1_000)));
  }

  private static ResultList<PipelineStatus> keyRange(
      PipelineRepository repository, long minTimestamp, long maxTimestamp) {
    return repository.getPipelineStatuses(
        FQN,
        0L,
        Long.MAX_VALUE,
        10,
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        minTimestamp,
        maxTimestamp);
  }

  /** Trends bucket and range runs by their start; a run's runtime falls back to end minus start. */
  private void checkAggregates(PipelineRepository repository, String pipelineId) {
    PipelineExecutionTrendList trend =
        repository.getPipelineExecutionTrend(
            BASE - 1_000, BASE + 10_000, FQN, null, null, null, null, null, null, null, null);
    assertEquals(1, trend.getData().size(), String.valueOf(trend.getErrorMessage()));
    PipelineExecutionTrend day = trend.getData().getFirst();
    assertEquals(1, day.getFailedCount());
    assertEquals(4, day.getSuccessCount());

    // Task spans 100, 500 and 100; the old slot's 600 is its end minus its start, not its key.
    assertEquals(
        (100 + 500 + 100 + 600) / 4.0,
        repository.calculateAverageRuntime(UUID.fromString(pipelineId)),
        1e-9);
  }

  private static void seedSharedTable(Handle handle, ConnectionType dialect) {
    boolean mysql = dialect == ConnectionType.MYSQL;
    handle.execute(
        "CREATE TABLE entity_extension_time_series (entityFQNHash VARCHAR(256), "
            + "extension VARCHAR(256), timestamp "
            + (mysql ? "BIGINT UNSIGNED, json JSON" : "BIGINT, json JSONB")
            + ", PRIMARY KEY(entityFQNHash, extension, timestamp))");
    insertShared(
        handle,
        mysql,
        FQN,
        SHARED_EXTENSION,
        run(
            BACKFILL,
            StatusType.Failed,
            task("load", BASE + 5_050, BASE + 5_100),
            task("extract", BASE + 5_000, BASE + 5_060)));
    insertShared(
        handle,
        mysql,
        FQN,
        SHARED_EXTENSION,
        run(SENT_START, StatusType.Successful, task("extract", BASE + 4_400, BASE + 4_900))
            .withStartTime(BASE + 4_500));
    insertShared(
        handle,
        mysql,
        FQN,
        SHARED_EXTENSION,
        run(SCHEDULED, StatusType.Successful, task("extract", BASE + 4_000, BASE + 4_100)));
    insertShared(
        handle,
        mysql,
        FQN,
        SHARED_EXTENSION,
        run(QUEUED, StatusType.Successful, task("extract", null, null)));
    insertShared(
        handle,
        mysql,
        FQN,
        SHARED_EXTENSION,
        run(OLD_SLOT, StatusType.Successful).withStartTime(BASE + 1_000).withEndTime(BASE + 1_600));
    insertShared(handle, mysql, DELETED_FQN, SHARED_EXTENSION, run(BASE, StatusType.Failed));
    insertShared(handle, mysql, FQN, "other", run(BASE + 7_000, StatusType.Failed));
  }

  private static int countMovedRuns(Handle handle) {
    return handle
        .createQuery("SELECT COUNT(*) FROM pipeline_status_time_series")
        .mapTo(Integer.class)
        .one();
  }

  private static void insertShared(
      Handle handle, boolean mysql, String fqn, String extension, PipelineStatus run) {
    handle
        .createUpdate(
            "INSERT INTO entity_extension_time_series (entityFQNHash, extension, timestamp, json) "
                + "VALUES (:fqn, :extension, :timestamp, "
                + (mysql ? "CAST(:json AS JSON)" : "CAST(:json AS JSONB)")
                + ")")
        .bind("fqn", FullyQualifiedName.buildHash(fqn))
        .bind("extension", extension)
        .bind("timestamp", run.getTimestamp())
        .bind("json", JsonUtils.pojoToJson(run))
        .execute();
  }

  private static void insertShared(Handle handle, boolean mysql, long timestamp, String json) {
    handle
        .createUpdate(
            "INSERT INTO entity_extension_time_series (entityFQNHash, extension, timestamp, json) "
                + "VALUES (:fqn, :extension, :timestamp, "
                + (mysql ? "CAST(:json AS JSON)" : "CAST(:json AS JSONB)")
                + ")")
        .bind("fqn", FullyQualifiedName.buildHash(EDGE_FQN))
        .bind("extension", SHARED_EXTENSION)
        .bind("timestamp", timestamp)
        .bind("json", json)
        .execute();
  }

  private static long latest(PipelineStatusTimeSeriesDAO runs, String pipelineId) {
    return JsonUtils.readValue(runs.getLatestPipelineStatus(pipelineId), PipelineStatus.class)
        .getTimestamp();
  }

  private static PipelineStatus run(long timestamp, StatusType type, Status... tasks) {
    return new PipelineStatus()
        .withTimestamp(timestamp)
        .withExecutionStatus(type)
        .withTaskStatus(tasks.length == 0 ? null : List.of(tasks));
  }

  private static Status task(String name, Long start, Long end) {
    return new Status().withName(name).withStartTime(start).withEndTime(end);
  }

  private static ResultList<PipelineStatus> page(
      PipelineRepository repository,
      long startTs,
      long endTs,
      int limit,
      String before,
      String after) {
    return repository.getPipelineStatuses(
        FQN, startTs, endTs, limit, before, after, null, null, null, null, null, null, null);
  }

  private static String cursor(long runStartTime, long timestamp) {
    return RestUtil.encodeCursor(runStartTime + ":" + timestamp);
  }

  private static List<Long> keys(ResultList<PipelineStatus> page) {
    return page.getData().stream().map(PipelineStatus::getTimestamp).toList();
  }

  private record EdgeRun(long key, String fields, Long start) {
    String json() {
      return "{\"timestamp\":" + key + ",\"executionStatus\":\"Failed\"," + fields + "}";
    }
  }
}
