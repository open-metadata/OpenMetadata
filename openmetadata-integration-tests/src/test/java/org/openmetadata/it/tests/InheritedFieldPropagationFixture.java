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
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.awaitility.Awaitility;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.schema.api.classification.CreateClassification;
import org.openmetadata.schema.api.classification.CreateTag;
import org.openmetadata.schema.api.data.CreateDatabase;
import org.openmetadata.schema.api.data.CreateDatabaseSchema;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.entity.classification.Classification;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.fluent.builders.ColumnBuilder;
import org.openmetadata.service.Entity;

/**
 * Children, parents and the engine's record of their propagation tasks, shared by the propagation
 * ITs. Every task lookup is filtered on a value only the calling test owns (its own tag or display
 * name), so another writer's tasks never count.
 */
final class InheritedFieldPropagationFixture {
  static final ObjectMapper MAPPER = new ObjectMapper();
  static final int CHILDREN = 200;
  static final int MAX_TRIALS = 6;
  static final String TABLE_INDEX = "table_search_index";
  // How a propagation names the indices it writes: by child alias, and the column update by index.
  static final Set<String> TABLE_TARGETS = Set.of(Entity.TABLE);
  static final Set<String> COLUMN_TARGETS = Set.of(Entity.TABLE_COLUMN, "column_search_index");
  private static final Duration CHILD_WRITES = Duration.ofSeconds(3);

  /** A parent change tried under concurrent child writes, and what its propagation skipped. */
  record Trial(long skipped, long finishedAt) {}

  private InheritedFieldPropagationFixture() {}

  static void assumeTheRaceWasReproduced(Trial trial) {
    assertTrue(
        trial.skipped() > 0,
        "the engine never skipped a child in %d trials; the race was not reproduced"
            .formatted(MAX_TRIALS));
  }

  /** Two tags of the test's own, so a propagation of either is found by its name alone. */
  static List<TagLabel> ownTags(OpenMetadataClient admin, TestNamespace ns) {
    Classification classification =
        admin
            .classifications()
            .create(
                new CreateClassification()
                    .withName("%s_tags".formatted(ns.shortPrefix()))
                    .withDescription("Propagation conflict test tags"));
    ns.trackRoot(Entity.CLASSIFICATION, classification);
    return Stream.of("tag_a", "tag_b")
        .map(
            name ->
                admin
                    .tags()
                    .create(
                        new CreateTag()
                            .withName(name)
                            .withClassification(classification.getFullyQualifiedName())
                            .withDescription("Propagation conflict test tag")))
        .map(
            tag ->
                new TagLabel()
                    .withTagFQN(tag.getFullyQualifiedName())
                    .withSource(TagLabel.TagSource.CLASSIFICATION)
                    .withLabelType(TagLabel.LabelType.MANUAL)
                    .withState(TagLabel.State.CONFIRMED))
        .toList();
  }

  static DatabaseSchema createSchema(OpenMetadataClient client, TestNamespace ns, Domain domain) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    Database database =
        client
            .databases()
            .create(
                new CreateDatabase()
                    .withName(ns.prefix("conflict_db"))
                    .withService(service.getFullyQualifiedName()));
    CreateDatabaseSchema create =
        new CreateDatabaseSchema()
            .withName(ns.prefix("conflict_schema"))
            .withDatabase(database.getFullyQualifiedName());
    if (domain != null) {
      create.withDomains(List.of(domain.getFullyQualifiedName()));
    }
    DatabaseSchema schema = client.databaseSchemas().create(create);
    return client.databaseSchemas().get(schema.getId().toString(), "tags,domains");
  }

  static List<String> createTables(
      OpenMetadataClient client, TestNamespace ns, DatabaseSchema schema, int count)
      throws Exception {
    ExecutorService pool = Executors.newFixedThreadPool(8);
    try {
      List<Future<String>> created =
          IntStream.range(0, count)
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
                                          .withColumns(columns(1)))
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

  static List<Column> columns(int count) {
    return IntStream.range(0, count)
        .mapToObj(i -> ColumnBuilder.of("column_" + i, "BIGINT").build())
        .toList();
  }

  /** {@code value} is what only this change's propagation carries: its tag's name. */
  static Trial changeWhileChildrenAreWritten(
      List<String> children, DatabaseSchema changed, OpenMetadataClient client, String value)
      throws Exception {
    long changedAt = System.currentTimeMillis();
    updateWhileChildrenAreWritten(children, changed, client);
    List<JsonNode> finished = finishedTasksSince(changedAt, TABLE_TARGETS, 1, value);
    long skipped =
        finished.stream()
            .mapToLong(
                hit -> hit.path("_source").path("response").path("version_conflicts").asLong(0))
            .sum();
    return new Trial(skipped, System.currentTimeMillis());
  }

  static void updateWhileChildrenAreWritten(
      List<String> children, DatabaseSchema changed, OpenMetadataClient client) throws Exception {
    ExecutorService writer = Executors.newSingleThreadExecutor();
    try {
      Future<?> childWrites = writer.submit(() -> writeChildrenUntil(children, CHILD_WRITES));
      client.databaseSchemas().update(changed.getId().toString(), changed);
      childWrites.get();
    } finally {
      writer.shutdownNow();
    }
  }

  // Partial writes of a field the propagation does not touch: a conflicted child keeps the value
  // it had, so a skipped child is stale until something replays the propagation.
  private static Void writeChildrenUntil(List<String> children, Duration duration)
      throws Exception {
    long end = System.nanoTime() + duration.toNanos();
    int round = 0;
    while (System.nanoTime() < end) {
      int current = round;
      bulkUpdate(
          children, child -> "{\"doc\":{\"description\":\"round %d\"}}".formatted(current), "");
      round++;
    }
    return null;
  }

  static void bulkUpdate(List<String> children, Function<String, String> doc, String parameters)
      throws Exception {
    StringBuilder bulk = new StringBuilder();
    for (String child : children) {
      bulk.append(
          "{\"update\":{\"_index\":\"%s\",\"_id\":\"%s\"}}\n".formatted(index(TABLE_INDEX), child));
      bulk.append(doc.apply(child)).append('\n');
    }
    search("POST", "/_bulk" + parameters, bulk.toString());
  }

  // The engine keeps each background task's result in .tasks once it finishes. One stored late
  // only costs another trial.
  static List<JsonNode> finishedTasksSince(
      long since, Set<String> targets, int atLeast, String value) {
    List<JsonNode> finished = new ArrayList<>();
    Awaitility.await("the propagation carrying " + value + " finishes")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofMillis(500))
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              finished.clear();
              finished.addAll(tasksSince(since, targets, value));
              assertTrue(finished.size() >= atLeast);
            });
    return finished;
  }

  // Update-by-query tasks started since a moment that write one of the targets with a script that
  // carries the value. The engine describes such a task as "update-by-query [<indices>] updated
  // with Script{..., params={...}}".
  static List<JsonNode> tasksSince(long since, Set<String> targets, String value) throws Exception {
    String query =
        """
        {"size":100,"sort":[{"task.start_time_in_millis":"asc"}],"query":{"bool":{"filter":[
          {"term":{"task.action":"indices:data/write/update/byquery"}},
          {"match_phrase":{"task.description":%s}},
          {"range":{"task.start_time_in_millis":{"gte":%d}}}]}}}"""
            .formatted(MAPPER.writeValueAsString(value), since - 1000);
    Set<String> names = targets.stream().map(target -> index(target)).collect(Collectors.toSet());
    return StreamSupport.stream(hits(search("POST", "/.tasks/_search", query)).spliterator(), false)
        .filter(
            hit -> {
              String description = hit.path("_source").path("task").path("description").asText();
              return writesAnyOf(description, names) && description.contains(value);
            })
        .toList();
  }

  private static boolean writesAnyOf(String description, Set<String> names) {
    int start = description.indexOf('[');
    int end = description.indexOf(']');
    return start >= 0
        && end > start
        && List.of(description.substring(start + 1, end).split(",\\s*")).stream()
            .anyMatch(names::contains);
  }

  static List<String> responsesOf(List<JsonNode> tasks) {
    return tasks.stream()
        .map(
            task -> {
              JsonNode response = task.path("_source").path("response");
              return "updated=%d noops=%d conflicts=%d"
                  .formatted(
                      response.path("updated").asLong(),
                      response.path("noops").asLong(),
                      response.path("version_conflicts").asLong());
            })
        .toList();
  }

  /** The children whose document does not carry exactly this tag, with the tags it has. */
  static Map<String, List<String>> childrenWithoutTag(List<String> children, String tagFqn)
      throws Exception {
    return childrenWithout(
        children,
        source ->
            StreamSupport.stream(source.path("tags").spliterator(), false)
                .map(tag -> tag.path("tagFQN").asText())
                .toList(),
        tagFqn);
  }

  /** The children whose document names their schema otherwise, with the name it has. */
  static Map<String, List<String>> childrenWithoutSchemaDisplayName(
      List<String> children, String displayName) throws Exception {
    return childrenWithout(
        children,
        source -> List.of(source.path("databaseSchema").path("displayName").asText()),
        displayName);
  }

  private static Map<String, List<String>> childrenWithout(
      List<String> children, Function<JsonNode, List<String>> valuesOf, String expected)
      throws Exception {
    ObjectNode body = MAPPER.createObjectNode();
    body.put("size", children.size());
    body.putArray("_source").add("tags").add("databaseSchema");
    ArrayNode ids = body.putObject("query").putObject("ids").putArray("values");
    children.forEach(ids::add);
    search("POST", "/%s/_refresh".formatted(index(TABLE_INDEX)), null);
    Map<String, List<String>> valuesById =
        StreamSupport.stream(
                hits(search("POST", "/%s/_search".formatted(index(TABLE_INDEX)), body.toString()))
                    .spliterator(),
                false)
            .collect(
                Collectors.toMap(
                    hit -> hit.path("_id").asText(), hit -> valuesOf.apply(hit.path("_source"))));
    assertEquals(children.size(), valuesById.size(), "every child has a document");
    return valuesById.entrySet().stream()
        .filter(child -> !child.getValue().equals(List.of(expected)))
        .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
  }

  static JsonNode hits(String response) throws Exception {
    return MAPPER.readTree(response).path("hits").path("hits");
  }

  static String index(String name) {
    String alias = Entity.getSearchRepository().getClusterAlias();
    return (alias == null || alias.isEmpty() ? "" : alias + "_") + name;
  }

  static String search(String method, String path, String body) throws Exception {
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
