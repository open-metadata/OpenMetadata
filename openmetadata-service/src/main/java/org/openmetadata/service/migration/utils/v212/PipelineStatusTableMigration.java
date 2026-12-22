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

package org.openmetadata.service.migration.utils.v212;

import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.jdbi.v3.core.Handle;
import org.openmetadata.service.jdbi3.locator.ConnectionType;

/**
 * Moves pipeline runs from {@code entity_extension_time_series} into {@code
 * pipeline_status_time_series}, keyed by the pipeline's id
 * (ADR:2026-12-11-each-time-series-kind-has-its-own-table-and-contract). A run without a positive
 * {@code startTime} gets its earliest positive task start on the way, the rule the server applies on
 * write, and loses the field when no task started
 * (ADR:2026-12-10-pipeline-runs-are-ordered-by-their-start-time).
 *
 * <p>The database copies and rewrites the runs itself: no run is read into the server, so a run's
 * size does not matter. It walks {@code pipeline_entity}, so it reads only the runs of pipelines
 * that exist, each by an index seek. Each pipeline's runs move in batches of keys, each inserted and
 * deleted from the shared table in one transaction, so an interrupted run carries on where it
 * stopped. Runs left under the name of a pipeline hard-deleted earlier stay where they are.
 */
@Slf4j
public final class PipelineStatusTableMigration {

  public static final String STEP_NAME = "movePipelineRunsToTheirOwnTable";

  private static final String EXTENSION = "pipeline.pipelineStatus";
  private static final int BATCH_SIZE = 500;

  private static final String NEXT_PIPELINES =
      "SELECT id, fqnHash FROM pipeline_entity WHERE id > :afterId ORDER BY id LIMIT :limit";

  /** The last key of the next batch, read from the index alone; null when none is left. */
  private static final String BATCH_END =
      """
      SELECT MAX(timestamp) FROM (
        SELECT timestamp FROM entity_extension_time_series
        WHERE entityFQNHash = :hash AND extension = :extension
        ORDER BY timestamp LIMIT :limit
      ) batch
      """;

  // MySQL orders a JSON string above any number, so the start is compared only when it is one.
  private static final String MYSQL_MOVE =
      """
      INSERT INTO pipeline_status_time_series (pipelineId, json)
      SELECT :pipelineId,
        CASE
          WHEN JSON_TYPE(JSON_EXTRACT(run.json, '$.startTime'))
                 IN ('INTEGER', 'UNSIGNED INTEGER', 'DOUBLE')
               AND JSON_EXTRACT(run.json, '$.startTime') > 0 THEN run.json
          WHEN first_task.startTime IS NULL THEN JSON_REMOVE(run.json, '$.startTime')
          ELSE JSON_SET(run.json, '$.startTime', first_task.startTime)
        END
      FROM entity_extension_time_series run
      LEFT JOIN LATERAL (
        SELECT MIN(task.startTime) startTime
        FROM JSON_TABLE(run.json, '$.taskStatus[*]' COLUMNS (
          startTime BIGINT PATH '$.startTime' NULL ON ERROR)) task
        WHERE task.startTime > 0
      ) first_task ON TRUE
      WHERE run.entityFQNHash = :hash AND run.extension = :extension AND run.timestamp <= :last
      ON DUPLICATE KEY UPDATE pipelineId = pipelineId
      """;

  private static final String POSTGRES_MOVE =
      """
      INSERT INTO pipeline_status_time_series (pipelineId, json)
      SELECT :pipelineId,
        CASE
          WHEN (CASE WHEN jsonb_typeof(run.json->'startTime') = 'number'
                  THEN (run.json->>'startTime')::numeric END) > 0 THEN run.json
          WHEN first_task.startTime IS NULL THEN run.json - 'startTime'
          ELSE jsonb_set(run.json, '{startTime}', to_jsonb(first_task.startTime))
        END
      FROM entity_extension_time_series run
      LEFT JOIN LATERAL (
        SELECT MIN(CASE WHEN jsonb_typeof(task.value->'startTime') = 'number'
                     THEN (task.value->>'startTime')::numeric END)::bigint startTime
        FROM jsonb_array_elements(CASE WHEN jsonb_typeof(run.json->'taskStatus') = 'array'
                                    THEN run.json->'taskStatus' ELSE '[]'::jsonb END) task(value)
        WHERE (CASE WHEN jsonb_typeof(task.value->'startTime') = 'number'
                 THEN (task.value->>'startTime')::numeric END) > 0
      ) first_task ON TRUE
      WHERE run.entityFQNHash = :hash AND run.extension = :extension AND run.timestamp <= :last
      ON CONFLICT (pipelineId, timestamp) DO NOTHING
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

  /** The same move, reading pipelines and run keys {@code batchSize} at a time. */
  public static void moveRuns(
      final Handle handle, final ConnectionType connectionType, final int batchSize) {
    final String move = connectionType == ConnectionType.MYSQL ? MYSQL_MOVE : POSTGRES_MOVE;
    long moved = 0;
    String afterId = "";
    boolean hasMore = true;
    while (hasMore) {
      final List<PipelineRow> pipelines = nextPipelines(handle, afterId, batchSize);
      for (final PipelineRow pipeline : pipelines) {
        moved += movePipeline(handle, move, pipeline, batchSize);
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
      final Handle handle, final String move, final PipelineRow pipeline, final int batchSize) {
    long moved = 0;
    Long last = batchEnd(handle, pipeline.fqnHash(), batchSize);
    while (last != null) {
      final long end = last;
      final int deleted = handle.inTransaction(tx -> moveBatch(tx, move, pipeline, end));
      // The next batch is read from what is left, so a batch that deleted nothing would repeat.
      if (deleted == 0) {
        throw new IllegalStateException(
            "Moving the runs of pipeline " + pipeline.id() + " stalled");
      }
      moved += deleted;
      last = batchEnd(handle, pipeline.fqnHash(), batchSize);
    }
    return moved;
  }

  private static Long batchEnd(final Handle handle, final String hash, final int batchSize) {
    return handle
        .createQuery(BATCH_END)
        .bind("hash", hash)
        .bind("extension", EXTENSION)
        .bind("limit", batchSize)
        .mapTo(Long.class)
        .one();
  }

  private static int moveBatch(
      final Handle tx, final String move, final PipelineRow pipeline, final long last) {
    tx.createUpdate(move)
        .bind("pipelineId", pipeline.id())
        .bind("hash", pipeline.fqnHash())
        .bind("extension", EXTENSION)
        .bind("last", last)
        .execute();
    return tx.createUpdate(DELETE_MOVED)
        .bind("hash", pipeline.fqnHash())
        .bind("extension", EXTENSION)
        .bind("last", last)
        .execute();
  }

  private record PipelineRow(String id, String fqnHash) {}
}
