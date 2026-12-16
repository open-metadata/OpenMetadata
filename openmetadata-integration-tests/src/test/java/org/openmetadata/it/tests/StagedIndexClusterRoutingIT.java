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

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.Isolated;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.TableTestFactory;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.system.EventPublisherJob;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.search.IndexMapping;
import org.openmetadata.service.Entity;
import org.openmetadata.service.apps.bundles.searchIndex.distributed.IndexJobStatus;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.search.SearchClient;
import org.openmetadata.service.search.SearchRepository;

/**
 * A reindex coordinated by another server records its staged indexes in its job. This server reads
 * them and writes its live edits to both the live and the staged index, then back to the live
 * index alone once the job ends. No reindex runs here: only the job row says one does.
 * ADR:2026-12-16-live-writes-reach-both-the-live-and-the-staged-index-on-every-server
 */
@Execution(ExecutionMode.SAME_THREAD)
@Isolated
@ExtendWith(TestNamespaceExtension.class)
public class StagedIndexClusterRoutingIT {

  private static final Duration ROUTING_REFRESH = Duration.ofSeconds(30);

  @Test
  void editsReachTheStagedIndexAnotherServersReindexRecordedAndStopWhenItEnds(TestNamespace ns)
      throws IOException {
    SearchRepository repository = Entity.getSearchRepository();
    SearchClient client = repository.getSearchClient();
    CollectionDAO dao = Entity.getCollectionDAO();
    IndexMapping tableMapping = repository.getIndexMapping(Entity.TABLE);
    String canonical = tableMapping.getIndexName(repository.getClusterAlias());
    String staged = canonical + "_rebuild_" + System.currentTimeMillis();
    String jobId = UUID.randomUUID().toString();
    client.createIndex(staged, repository.readIndexMapping(tableMapping));
    try {
      insertRunningJob(dao, jobId, Map.of(Entity.TABLE, staged));
      awaitWriteIndexes(repository, tableMapping, List.of(canonical, staged));

      Table duringRun = createTable(ns, "routed_during_run");
      assertEquals(200, docStatus(client, canonical, duringRun), "the live index is current");
      assertEquals(200, docStatus(client, staged, duringRun), "the staged index has the edit");

      dao.searchIndexJobDAO().delete(jobId);
      awaitWriteIndexes(repository, tableMapping, List.of(canonical));

      Table afterRun = createTable(ns, "routed_after_run");
      assertEquals(200, docStatus(client, canonical, afterRun));
      assertEquals(404, docStatus(client, staged, afterRun), "the ended run's index is left alone");
    } finally {
      dao.searchIndexJobDAO().delete(jobId);
      if (client.indexExists(staged)) {
        client.deleteIndex(staged);
      }
    }
  }

  private static void awaitWriteIndexes(
      SearchRepository repository, IndexMapping mapping, List<String> expected) {
    Awaitility.await("live writes routed to " + expected)
        .atMost(ROUTING_REFRESH)
        .pollInterval(Duration.ofMillis(500))
        .until(() -> repository.getWriteIndexNames(mapping).equals(expected));
  }

  private static Table createTable(TestNamespace ns, String name) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);
    return TableTestFactory.createWithName(ns, schema.getFullyQualifiedName(), name);
  }

  private static int docStatus(SearchClient client, String index, Table table) throws IOException {
    return client
        .rawSearchRequest("GET", "/" + index + "/_doc/" + table.getId(), null)
        .statusCode();
  }

  private static void insertRunningJob(
      CollectionDAO dao, String jobId, Map<String, String> stagedIndexMapping) {
    long now = System.currentTimeMillis();
    dao.searchIndexJobDAO()
        .insert(
            jobId,
            IndexJobStatus.RUNNING.name(),
            JsonUtils.pojoToJson(new EventPublisherJob().withEntities(Set.of(Entity.TABLE))),
            "staged_it_",
            0,
            0,
            0,
            0,
            "{}",
            "StagedIndexClusterRoutingIT",
            now,
            now,
            null);
    dao.searchIndexJobDAO()
        .updateStagedIndexMapping(jobId, JsonUtils.pojoToJson(stagedIndexMapping), now);
  }
}
