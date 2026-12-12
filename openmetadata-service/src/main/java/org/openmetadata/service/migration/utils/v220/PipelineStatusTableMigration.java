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
import java.util.OptionalLong;
import java.util.stream.StreamSupport;
import lombok.extern.slf4j.Slf4j;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.statement.PreparedBatch;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.jdbi3.locator.ConnectionType;

/**
 * Moves pipeline runs from {@code entity_extension_time_series} into {@code
 * pipeline_status_time_series}, keyed by the pipeline's id
 * (ADR:2026-12-11-each-time-series-kind-has-its-own-table-and-contract). A run without {@code
 * startTime} gets its earliest task start on the way, as the server sets on write
 * (ADR:2026-12-10-pipeline-runs-are-ordered-by-their-start-time).
 *
 * <p>It walks {@code pipeline_entity}, so it reads only the runs of pipelines that exist, each by
 * an index seek; it never scans the shared table. Each batch is inserted and then deleted from the
 * shared table in one transaction, so an interrupted run carries on where it stopped. Runs left
 * under the name of a pipeline hard-deleted earlier are not read here and stay where they are.
 */
@Slf4j
public final class PipelineStatusTableMigration {

  public static final String STEP_NAME = "movePipelineRunsToTheirOwnTable";

  private static final String EXTENSION = "pipeline.pipelineStatus";
  private static final String START_TIME = "startTime";
  private static final String TASK_STATUS = "taskStatus";
  private static final int BATCH_SIZE = 500;

  private static final String NEXT_PIPELINES =
      "SELECT id, fqnHash FROM pipeline_entity WHERE id > :afterId ORDER BY id LIMIT :limit";
  private static final String NEXT_RUNS =
      """
      SELECT timestamp, json FROM entity_extension_time_series
      WHERE entityFQNHash = :hash AND extension = :extension
      ORDER BY timestamp LIMIT :limit
      """;
  private static final String MYSQL_INSERT =
      """
      INSERT INTO pipeline_status_time_series (pipelineId, json) VALUES (:pipelineId, :json)
      ON DUPLICATE KEY UPDATE pipelineId = pipelineId
      """;
  private static final String POSTGRES_INSERT =
      """
      INSERT INTO pipeline_status_time_series (pipelineId, json)
      VALUES (:pipelineId, CAST(:json AS jsonb)) ON CONFLICT (pipelineId, timestamp) DO NOTHING
      """;
  private static final String DELETE_MOVED =
      """
      DELETE FROM entity_extension_time_series
      WHERE entityFQNHash = :hash AND extension = :extension AND timestamp <= :last
      """;

  private PipelineStatusTableMigration() {}

  public static void moveRuns(final Handle handle, final ConnectionType connectionType) {
    moveRuns(handle, connectionType, BATCH_SIZE);
  }

  /** The same move, reading pipelines and runs {@code batchSize} at a time. */
  public static void moveRuns(
      final Handle handle, final ConnectionType connectionType, final int batchSize) {
    final String insert = connectionType == ConnectionType.MYSQL ? MYSQL_INSERT : POSTGRES_INSERT;
    long moved = 0;
    String afterId = "";
    boolean hasMore = true;
    while (hasMore) {
      final List<PipelineRow> pipelines = nextPipelines(handle, afterId, batchSize);
      for (final PipelineRow pipeline : pipelines) {
        moved += movePipeline(handle, insert, pipeline, batchSize);
      }
      hasMore = pipelines.size() == batchSize;
      if (hasMore) {
        afterId = pipelines.getLast().id();
      }
    }
    LOG.info("Moved {} pipeline runs to pipeline_status_time_series", moved);
  }

  private static List<PipelineRow> nextPipelines(
      final Handle handle, final String afterId, final int batchSize) {
    return handle
        .createQuery(NEXT_PIPELINES)
        .bind("afterId", afterId)
        .bind("limit", batchSize)
        .map((rs, ctx) -> new PipelineRow(rs.getString("id"), rs.getString("fqnHash")))
        .list();
  }

  private static long movePipeline(
      final Handle handle, final String insert, final PipelineRow pipeline, final int batchSize) {
    long moved = 0;
    boolean hasMore = true;
    while (hasMore) {
      final List<StoredRun> batch = nextRuns(handle, pipeline.fqnHash(), batchSize);
      final int deleted =
          batch.isEmpty() ? 0 : handle.inTransaction(tx -> moveBatch(tx, insert, pipeline, batch));
      moved += batch.size();
      // The next read starts over, so a batch that left the shared table untouched would repeat.
      hasMore = batch.size() == batchSize && requireProgress(deleted, pipeline);
    }
    return moved;
  }

  private static boolean requireProgress(final int deleted, final PipelineRow pipeline) {
    if (deleted == 0) {
      throw new IllegalStateException("Moving the runs of pipeline " + pipeline.id() + " stalled");
    }
    return true;
  }

  private static List<StoredRun> nextRuns(
      final Handle handle, final String hash, final int batchSize) {
    return handle
        .createQuery(NEXT_RUNS)
        .bind("hash", hash)
        .bind("extension", EXTENSION)
        .bind("limit", batchSize)
        .map((rs, ctx) -> new StoredRun(rs.getLong("timestamp"), rs.getString("json")))
        .list();
  }

  private static int moveBatch(
      final Handle tx,
      final String insert,
      final PipelineRow pipeline,
      final List<StoredRun> batch) {
    final PreparedBatch inserts = tx.prepareBatch(insert);
    for (final StoredRun run : batch) {
      inserts.bind("pipelineId", pipeline.id()).bind("json", withStartTime(run.json())).add();
    }
    inserts.execute();
    return tx.createUpdate(DELETE_MOVED)
        .bind("hash", pipeline.fqnHash())
        .bind("extension", EXTENSION)
        .bind("last", batch.getLast().timestamp())
        .execute();
  }

  /**
   * The run with its earliest positive task start as {@code startTime} when it has no positive one,
   * and without the field when no task started either, so it ranks by its key.
   */
  static String withStartTime(final String json) {
    final JsonNode run = JsonUtils.readTree(json);
    if (isMissing(run.get(START_TIME)) && run instanceof ObjectNode object) {
      final OptionalLong taskStart = earliestTaskStart(run);
      if (taskStart.isPresent()) {
        object.put(START_TIME, taskStart.getAsLong());
      } else {
        object.remove(START_TIME);
      }
    }
    return JsonUtils.pojoToJson(run);
  }

  private static OptionalLong earliestTaskStart(final JsonNode run) {
    final JsonNode tasks = run.get(TASK_STATUS);
    return tasks == null || !tasks.isArray()
        ? OptionalLong.empty()
        : StreamSupport.stream(tasks.spliterator(), false)
            .map(task -> task.get(START_TIME))
            .filter(time -> time != null && time.canConvertToLong() && time.asLong() > 0)
            .mapToLong(JsonNode::asLong)
            .min();
  }

  private static boolean isMissing(final JsonNode time) {
    return time == null || time.isNull() || time.asLong() <= 0;
  }

  private record PipelineRow(String id, String fqnHash) {}

  private record StoredRun(long timestamp, String json) {}
}
