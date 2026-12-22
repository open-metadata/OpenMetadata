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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.io.IOException;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.awaitility.Awaitility;
import org.awaitility.core.ConditionTimeoutException;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.TableTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestLane;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.entity.app.AppRunRecord;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.exceptions.ConflictException;
import org.openmetadata.sdk.network.HttpClient;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;
import org.openmetadata.service.search.SearchClient;

/**
 * A reindex whose staged index the search cluster refuses to write to stops at once with the block
 * as its failure, and the table index that was serving keeps serving. The block is put on every
 * staged table index by an index template, the way a node past the flood-stage watermark blocks
 * every index with a shard on it.
 * ADR:2026-12-16-a-reindex-stops-on-a-cluster-write-block-and-keeps-its-live-indexes
 */
@Execution(ExecutionMode.SAME_THREAD)
// Blocks writes to every staged table index and runs a reindex of the shared table index
@Tag(TestLane.SERIAL)
@ExtendWith(TestNamespaceExtension.class)
public class ReindexClusterBlockIT {

  private static final String APP_NAME = "SearchIndexingApplication";
  private static final String TABLE_CANONICAL_ALIAS = "openmetadata_table_search_index";
  private static final String TABLE_REBUILD_PREFIX = TABLE_CANONICAL_ALIAS + "_rebuild_";
  private static final String BLOCK_TEMPLATE = "om-it-block-staged-table-writes";
  private static final Set<String> TERMINAL_STATUSES =
      Set.of("success", "completed", "failed", "activeerror", "stopped");
  private static final Duration FAILS_WITHIN = Duration.ofSeconds(90);

  @BeforeAll
  static void setup() {
    SdkClients.adminClient();
  }

  @Test
  void aWriteBlockedStagedIndexFailsTheRunFastAndKeepsTheLiveIndex(TestNamespace ns)
      throws IOException {
    assumeFalse(
        TestSuiteBootstrap.isK8sEnabled(), "App trigger not compatible with K8s pipeline backend");
    createTable(ns);
    HttpClient httpClient = SdkClients.adminClient().getHttpClient();
    waitForCurrentRunCompletion(httpClient);
    String liveBefore = liveTableIndex();

    AppRunRecord blockedRun;
    blockStagedTableWrites();
    try {
      Long previousStart = readLatestRunStartTime(httpClient);
      long triggeredAt = System.currentTimeMillis();
      triggerTableReindex(httpClient);
      blockedRun = waitForRunAfter(httpClient, previousStart);
      long tookMillis = System.currentTimeMillis() - triggeredAt;

      assertEquals("failed", normalizedStatus(blockedRun), () -> "run: " + blockedRun);
      assertTrue(
          failureMessage(blockedRun).startsWith("Search cluster refused writes on server "),
          () -> "failure: " + failureMessage(blockedRun));
      assertTrue(
          failureMessage(blockedRun).contains("index write (api)"),
          () -> "failure: " + failureMessage(blockedRun));
      assertTrue(
          tookMillis < FAILS_WITHIN.toMillis(),
          "a blocked run stops at the first refused bulk instead of retrying each one for minutes;"
              + " took "
              + tookMillis
              + " ms");
    } finally {
      removeBlock();
    }

    assertEquals(liveBefore, liveTableIndex(), "the table alias still points at the live index");
    assertEquals(
        Set.of(),
        stagedTableIndexesOtherThan(liveBefore),
        "the refused staged index is deleted, not left behind or promoted");

    triggerTableReindex(httpClient);
    AppRunRecord nextRun = waitForRunAfter(httpClient, blockedRun.getStartTime());
    assertTrue(
        Set.of("success", "completed").contains(normalizedStatus(nextRun)),
        () -> "the next run, with the block lifted, succeeds: " + nextRun);
  }

  private static void createTable(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);
    assertNotNull(
        TableTestFactory.createWithName(ns, schema.getFullyQualifiedName(), "blocked_table")
            .getId());
  }

  private static void blockStagedTableWrites() throws IOException {
    Map<String, Object> template =
        Map.of(
            "index_patterns",
            List.of(TABLE_REBUILD_PREFIX + "*"),
            "priority",
            9999,
            "template",
            Map.of("settings", Map.of("index.blocks.write", true)));
    SearchClient.RawSearchResponse response =
        searchClient()
            .rawSearchRequest(
                "PUT", "/_index_template/" + BLOCK_TEMPLATE, JsonUtils.pojoToJson(template));
    assertTrue(response.statusCode() < 300, () -> "template not created: " + response.body());
  }

  private static void removeBlock() throws IOException {
    searchClient().rawSearchRequest("DELETE", "/_index_template/" + BLOCK_TEMPLATE, null);
    for (String staged : stagedTableIndexesOtherThan(liveTableIndex())) {
      searchClient().deleteIndexWithBackoff(staged);
    }
  }

  private static String liveTableIndex() {
    Set<String> targets = searchClient().getIndicesByAlias(TABLE_CANONICAL_ALIAS);
    if (targets.isEmpty()) {
      return TABLE_CANONICAL_ALIAS;
    }
    assertEquals(1, targets.size(), "table canonical alias should have a single target");
    return targets.iterator().next();
  }

  private static Set<String> stagedTableIndexesOtherThan(String liveIndex) {
    return searchClient().listIndicesByPrefix(TABLE_REBUILD_PREFIX).stream()
        .filter(index -> !index.equals(liveIndex))
        .collect(Collectors.toSet());
  }

  private static String failureMessage(AppRunRecord run) {
    if (run.getFailureContext() == null || run.getFailureContext().getFailure() == null) {
      return "";
    }
    String message = run.getFailureContext().getFailure().getMessage();
    return message == null ? "" : message;
  }

  private static void triggerTableReindex(HttpClient httpClient) {
    Map<String, Object> config = new HashMap<>();
    config.put("entities", List.of("table"));
    config.put("batchSize", 100);

    Awaitility.await("Trigger table-only " + APP_NAME)
        .atMost(Duration.ofMinutes(2))
        .pollInterval(Duration.ofSeconds(3))
        .ignoreException(ConflictException.class)
        .until(
            () -> {
              httpClient.execute(
                  HttpMethod.POST, "/v1/apps/trigger/" + APP_NAME, config, Void.class);
              return true;
            });
  }

  private static AppRunRecord waitForRunAfter(HttpClient httpClient, Long previousRunStartTime) {
    AppRunRecord[] holder = new AppRunRecord[1];
    Awaitility.await("Table reindex run to end")
        .atMost(Duration.ofMinutes(5))
        .pollDelay(Duration.ofSeconds(2))
        .pollInterval(Duration.ofSeconds(2))
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              AppRunRecord run = readLatestRun(httpClient);
              assertNotNull(run);
              assertNotNull(run.getStatus());
              assertTrue(
                  previousRunStartTime == null
                      || (run.getStartTime() != null && run.getStartTime() > previousRunStartTime),
                  "latest run is still the one before the trigger");
              assertTrue(
                  TERMINAL_STATUSES.contains(normalizedStatus(run)),
                  "run not in a terminal state: " + normalizedStatus(run));
              holder[0] = run;
            });
    return holder[0];
  }

  private static Long readLatestRunStartTime(HttpClient httpClient) {
    try {
      AppRunRecord latest = readLatestRun(httpClient);
      return latest == null ? null : latest.getStartTime();
    } catch (Exception ignored) {
      return null;
    }
  }

  private static AppRunRecord readLatestRun(HttpClient httpClient) {
    return httpClient.execute(
        HttpMethod.GET, "/v1/apps/name/" + APP_NAME + "/runs/latest", null, AppRunRecord.class);
  }

  private static void waitForCurrentRunCompletion(HttpClient httpClient) {
    try {
      Awaitility.await("Wait for in-flight " + APP_NAME)
          .atMost(Duration.ofMinutes(5))
          .pollInterval(Duration.ofSeconds(3))
          .ignoreExceptions()
          .until(
              () -> {
                AppRunRecord latest = readLatestRun(httpClient);
                if (latest == null || latest.getStatus() == null) {
                  return true;
                }
                String status = normalizedStatus(latest);
                return !"running".equals(status) && !"started".equals(status);
              });
    } catch (ConditionTimeoutException ignored) {
      // The trigger retry loop handles "already running" if the current run continues.
    }
  }

  private static String normalizedStatus(AppRunRecord run) {
    return run.getStatus().value().toLowerCase();
  }

  private static SearchClient searchClient() {
    return Entity.getSearchRepository().getSearchClient();
  }
}
