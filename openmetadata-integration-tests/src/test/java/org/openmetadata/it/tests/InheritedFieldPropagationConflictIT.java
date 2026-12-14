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
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import es.co.elastic.clients.transport.rest5_client.low_level.Request;
import es.co.elastic.clients.transport.rest5_client.low_level.Rest5Client;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.StreamSupport;
import lombok.extern.slf4j.Slf4j;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.Isolated;
import org.openmetadata.it.bootstrap.SharedEntities;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateDatabase;
import org.openmetadata.schema.api.data.CreateDatabaseSchema;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.fluent.builders.ColumnBuilder;
import org.openmetadata.service.Entity;

/**
 * A parent's owner reaches its children through a background update-by-query that proceeds past
 * version conflicts: a child document written between the query's snapshot and its own write is
 * skipped and keeps the previous owner. Here the children's documents are written continuously
 * while the schema's owner changes, until the engine reports that the propagation skipped at least
 * one of them; every child must still end up with the schema's owner, through the replay of the
 * incomplete propagation.
 *
 * <p>Isolated: the propagation task is found among the engine's finished update-by-query tasks, and
 * the continuous child writes would slow down any other test's search writes.
 */
@Slf4j
@Execution(ExecutionMode.SAME_THREAD)
@Isolated
@ExtendWith(TestNamespaceExtension.class)
public class InheritedFieldPropagationConflictIT {
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final int CHILDREN = 200;
  private static final int MAX_TRIALS = 6;
  private static final Duration CHILD_WRITES = Duration.ofSeconds(3);

  @Test
  void aPropagationThatSkippedChildrenOnVersionConflictsIsReplayed(TestNamespace ns)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    DatabaseSchema schema = createSchema(client, ns);
    List<String> tables = createTables(client, ns, schema);
    List<EntityReference> owners =
        List.of(SharedEntities.get().USER1_REF, SharedEntities.get().USER2_REF);

    String owner = null;
    long skipped = 0;
    long changedAt = 0;
    for (int trial = 0; trial < MAX_TRIALS && skipped == 0; trial++) {
      EntityReference next = owners.get(trial % owners.size());
      owner = next.getId().toString();
      changedAt = System.currentTimeMillis();
      skipped = changeOwnerWhileChildrenAreWritten(client, schema, tables, next);
      log.info("Trial {}: the owner propagation skipped {} children", trial, skipped);
    }
    assertTrue(
        skipped > 0,
        "the engine never skipped a child in %d trials; the race was not reproduced"
            .formatted(MAX_TRIALS));

    String expectedOwner = owner;
    Awaitility.await("every child takes the schema's owner after the propagation is replayed")
        .atMost(Duration.ofSeconds(120))
        .pollInterval(Duration.ofSeconds(2))
        .ignoreExceptions()
        .untilAsserted(() -> assertEquals(Map.of(), childrenWithoutOwner(tables, expectedOwner)));
    long changeStartedAt = changedAt;
    Awaitility.await("the replay finishes without skipping the children it reindexed")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              List<Long> conflicts = versionConflictsPerTaskSince(changeStartedAt);
              log.info("Version conflicts of each update-by-query since the change: {}", conflicts);
              assertTrue(conflicts.size() > 1 && conflicts.getLast() == 0, conflicts.toString());
            });
  }

  private static DatabaseSchema createSchema(OpenMetadataClient client, TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    Database database =
        client
            .databases()
            .create(
                new CreateDatabase()
                    .withName(ns.prefix("conflict_db"))
                    .withService(service.getFullyQualifiedName()));
    DatabaseSchema schema =
        client
            .databaseSchemas()
            .create(
                new CreateDatabaseSchema()
                    .withName(ns.prefix("conflict_schema"))
                    .withDatabase(database.getFullyQualifiedName()));
    return client.databaseSchemas().get(schema.getId().toString(), "owners");
  }

  private static List<String> createTables(
      OpenMetadataClient client, TestNamespace ns, DatabaseSchema schema) throws Exception {
    ExecutorService pool = Executors.newFixedThreadPool(8);
    try {
      List<Future<String>> created =
          IntStream.range(0, CHILDREN)
              .mapToObj(
                  i ->
                      pool.submit(
                          () ->
                              client
                                  .tables()
                                  .create(
                                      new CreateTable()
                                          .withName(ns.prefix("conflict_table_" + i))
                                          .withDatabaseSchema(schema.getFullyQualifiedName())
                                          .withColumns(
                                              List.of(ColumnBuilder.of("id", "BIGINT").build())))
                                  .getId()
                                  .toString()))
              .toList();
      List<String> ids = new ArrayList<>();
      for (Future<String> table : created) {
        ids.add(table.get());
      }
      return ids;
    } finally {
      pool.shutdownNow();
    }
  }

  // Returns the documents the propagation task skipped on version conflicts.
  private static long changeOwnerWhileChildrenAreWritten(
      OpenMetadataClient client, DatabaseSchema schema, List<String> tables, EntityReference owner)
      throws Exception {
    long changedAt = System.currentTimeMillis();
    ExecutorService writer = Executors.newSingleThreadExecutor();
    try {
      Future<?> childWrites = writer.submit(() -> writeChildrenUntil(tables, CHILD_WRITES));
      schema.setOwners(List.of(owner));
      client.databaseSchemas().update(schema.getId().toString(), schema);
      childWrites.get();
    } finally {
      writer.shutdownNow();
    }
    return versionConflictsOfPropagationsSince(changedAt);
  }

  // Partial writes of a field the propagation does not touch: a conflicted child keeps the owner
  // it had, so a skipped child is stale until something replays the propagation.
  private static Void writeChildrenUntil(List<String> tables, Duration duration) throws Exception {
    long end = System.nanoTime() + duration.toNanos();
    int round = 0;
    while (System.nanoTime() < end) {
      StringBuilder bulk = new StringBuilder();
      for (String table : tables) {
        bulk.append("{\"update\":{\"_index\":\"%s\",\"_id\":\"%s\"}}\n".formatted(index(), table));
        bulk.append("{\"doc\":{\"description\":\"round %d\"}}\n".formatted(round));
      }
      search("POST", "/_bulk", bulk.toString());
      round++;
    }
    return null;
  }

  private static List<Long> versionConflictsPerTaskSince(long since) throws Exception {
    return StreamSupport.stream(
            hits(search("POST", "/.tasks/_search", propagationTasksSince(since))).spliterator(),
            false)
        .map(hit -> hit.path("_source").path("response").path("version_conflicts").asLong(0))
        .toList();
  }

  private static String propagationTasksSince(long since) {
    return """
        {"size":50,"sort":[{"task.start_time_in_millis":"asc"}],"query":{"bool":{"filter":[
          {"term":{"task.action":"indices:data/write/update/byquery"}},
          {"range":{"task.start_time_in_millis":{"gte":%d}}}]}}}"""
        .formatted(since - 1000);
  }

  // The engine keeps each background task's result in .tasks once it finishes. Sum the documents
  // the
  // propagations started by the owner change skipped; one stored late only costs another trial.
  private static long versionConflictsOfPropagationsSince(long since) {
    String query = propagationTasksSince(since);
    List<JsonNode> finished = new ArrayList<>();
    Awaitility.await("the owner propagation finishes")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofMillis(500))
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              finished.clear();
              hits(search("POST", "/.tasks/_search", query)).forEach(finished::add);
              assertTrue(!finished.isEmpty());
            });
    return finished.stream()
        .mapToLong(hit -> hit.path("_source").path("response").path("version_conflicts").asLong(0))
        .sum();
  }

  private static Map<String, List<String>> childrenWithoutOwner(List<String> tables, String owner)
      throws Exception {
    ObjectNode body = MAPPER.createObjectNode();
    body.put("size", tables.size());
    body.putArray("_source").add("owners");
    ArrayNode ids = body.putObject("query").putObject("ids").putArray("values");
    tables.forEach(ids::add);
    search("POST", "/%s/_refresh".formatted(index()), null);
    return StreamSupport.stream(
            hits(search("POST", "/%s/_search".formatted(index()), body.toString())).spliterator(),
            false)
        .collect(
            Collectors.toMap(
                hit -> hit.path("_id").asText(),
                hit ->
                    StreamSupport.stream(hit.path("_source").path("owners").spliterator(), false)
                        .map(o -> o.path("id").asText())
                        .toList()))
        .entrySet()
        .stream()
        .filter(child -> !child.getValue().equals(List.of(owner)))
        .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
  }

  private static JsonNode hits(String response) throws Exception {
    return MAPPER.readTree(response).path("hits").path("hits");
  }

  private static String index() {
    String alias = Entity.getSearchRepository().getClusterAlias();
    return (alias == null || alias.isEmpty() ? "" : alias + "_") + "table_search_index";
  }

  private static String search(String method, String path, String body) throws Exception {
    Request request = new Request(method, path);
    if (body != null) {
      request.setJsonEntity(body);
    }
    try (Rest5Client client = TestSuiteBootstrap.createSearchClient()) {
      return new String(
          client.performRequest(request).getEntity().getContent().readAllBytes(),
          StandardCharsets.UTF_8);
    }
  }
}
