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
package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.util.TestLane;
import org.openmetadata.schema.system.EventPublisherJob;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.apps.bundles.searchIndex.OrphanedIndexCleaner;
import org.openmetadata.service.apps.bundles.searchIndex.distributed.IndexJobStatus;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.search.SearchClient;
import org.openmetadata.service.search.SearchClusterMetrics;
import org.openmetadata.service.search.fitness.ReindexDiskPreflight;

/**
 * The reindex disk check reads this cluster's real node, shard and alias responses on both engines,
 * and the orphan cleanup leaves alone the staged index an unfinished reindex job is building.
 * ADR:2026-12-16-a-reindex-is-refused-when-its-copies-would-pass-the-high-disk-watermark
 */
@Execution(ExecutionMode.SAME_THREAD)
// Runs the server-wide reindex disk check and the orphan cleanup of staged indexes
@Tag(TestLane.SERIAL)
public class ReindexDiskPreflightIT {

  @Test
  void theDiskCheckNamesTheNodeAndIndexThatWouldPassTheWatermark() {
    Optional<String> refusal =
        ReindexDiskPreflight.checkAgainst(Entity.getSearchRepository(), Set.of("table"), "0.001%");

    assertTrue(refusal.isPresent(), "any node with data passes a 0.001% watermark");
    assertTrue(refusal.get().startsWith("Not enough search disk to reindex: node "), refusal.get());
    assertTrue(refusal.get().contains("table_search_index"), refusal.get());
  }

  /** AutoTune bounds bulks by what this reads; ADR:2026-12-16-autotune-respects-indexing-pressure-and-small-pods. */
  @Test
  void theClusterReportsTheIndexingPressureAutoTuneBoundsBulksBy() {
    SearchClusterMetrics.WriteCapacity capacity =
        SearchClusterMetrics.readWriteCapacity(Entity.getSearchRepository().getSearchClient());

    assertTrue(capacity.dataNodes() >= 1, "capacity: " + capacity);
    assertTrue(capacity.minIndexingPressureBytes() > 0, "capacity: " + capacity);
    assertTrue(capacity.inFlightBudgetBytes() > 0, "capacity: " + capacity);
  }

  @Test
  void aStagedIndexAnUnfinishedJobIsBuildingSurvivesOrphanCleanup() {
    CollectionDAO dao = Entity.getCollectionDAO();
    SearchClient client = Entity.getSearchRepository().getSearchClient();
    long thirtyOneMinutesAgo = System.currentTimeMillis() - TimeUnit.MINUTES.toMillis(31);
    String staged = "openmetadata_it_disk_preflight_rebuild_" + thirtyOneMinutesAgo;
    String jobId = UUID.randomUUID().toString();
    client.createIndex(staged, "{\"mappings\":{\"properties\":{}}}");
    insertRunningJob(dao, jobId, Map.of("table", staged));
    try {
      new OrphanedIndexCleaner(dao).cleanupOrphanedIndices(client);
      assertTrue(client.indexExists(staged), "the running job's staged index is kept");

      dao.searchIndexJobDAO().delete(jobId);
      new OrphanedIndexCleaner(dao).cleanupOrphanedIndices(client);
      assertFalse(client.indexExists(staged), "once no job builds it, it is an orphan");
    } finally {
      dao.searchIndexJobDAO().delete(jobId);
      if (client.indexExists(staged)) {
        client.deleteIndex(staged);
      }
    }
  }

  private static void insertRunningJob(
      CollectionDAO dao, String jobId, Map<String, String> stagedIndexMapping) {
    long now = System.currentTimeMillis();
    dao.searchIndexJobDAO()
        .insert(
            jobId,
            IndexJobStatus.RUNNING.name(),
            JsonUtils.pojoToJson(new EventPublisherJob().withEntities(Set.of("table"))),
            "staged_it_",
            0,
            0,
            0,
            0,
            "{}",
            "ReindexDiskPreflightIT",
            now,
            now,
            null);
    dao.searchIndexJobDAO()
        .updateStagedIndexMapping(jobId, JsonUtils.pojoToJson(stagedIndexMapping), now);
  }
}
