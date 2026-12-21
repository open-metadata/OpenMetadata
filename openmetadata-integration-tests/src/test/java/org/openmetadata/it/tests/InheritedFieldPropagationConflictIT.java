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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import es.co.elastic.clients.transport.rest5_client.low_level.Request;
import es.co.elastic.clients.transport.rest5_client.low_level.Rest5Client;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.StreamSupport;
import lombok.extern.slf4j.Slf4j;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.Isolated;
import org.openmetadata.it.bootstrap.SharedEntities;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.util.OssTestServer;
import org.openmetadata.it.util.RbacPreferencesFixture;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateDatabase;
import org.openmetadata.schema.api.data.CreateDatabaseSchema;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.type.Include;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.fluent.builders.ColumnBuilder;
import org.openmetadata.service.Entity;
import org.openmetadata.service.search.SearchIndexRetryQueue;

/**
 * A parent's inherited fields reach its children through a background update-by-query that
 * proceeds past version conflicts: a child document written between the query's snapshot and its
 * own write is skipped and keeps the previous value. Here the children's documents are written
 * continuously while the schema changes, until the engine reports that the propagation skipped at
 * least one of them; every child must still end up with the schema's value, through the replay of
 * the incomplete propagation.
 *
 * <p>Isolated: the propagation tasks are found among the engine's finished update-by-query tasks,
 * and the continuous child writes would slow down any other test's search writes.
 */
@Slf4j
@Execution(ExecutionMode.SAME_THREAD)
@Isolated
@ExtendWith(TestNamespaceExtension.class)
public class InheritedFieldPropagationConflictIT {
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final int CHILDREN = 200;
  private static final int DETACHED_CHILDREN = 20;
  private static final int MAX_TRIALS = 6;
  private static final Duration CHILD_WRITES = Duration.ofSeconds(3);
  private static final String TABLE_INDEX = "table_search_index";
  // How a propagation names the indices it writes: by child alias, and the column update by index.
  private static final Set<String> TABLE_TARGETS = Set.of(Entity.TABLE);
  private static final Set<String> COLUMN_TARGETS =
      Set.of(Entity.TABLE_COLUMN, "column_search_index");

  /** A parent change tried under concurrent child writes, and what its propagation skipped. */
  private record Trial(long skipped, long finishedAt) {}

  @Test
  void aPropagationThatSkippedChildrenOnVersionConflictsIsReplayed(TestNamespace ns)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    DatabaseSchema schema = createSchema(client, ns, null);
    List<String> tables = createTables(client, ns, schema, CHILDREN);
    List<String> detached = copyAsDetachedChildren(tables, ns);
    List<String> children = new ArrayList<>(tables);
    children.addAll(detached);
    List<EntityReference> owners =
        List.of(SharedEntities.get().USER1_REF, SharedEntities.get().USER2_REF);
    try {
      EntityReference owner = null;
      Trial trial = new Trial(0, 0);
      for (int attempt = 0; attempt < MAX_TRIALS && trial.skipped() == 0; attempt++) {
        EntityReference previous = owner;
        owner = owners.get(attempt % owners.size());
        trial = changeWhileChildrenAreWritten(children, schema.withOwners(List.of(owner)), client);
        log.info("Trial {}: the owner propagation skipped {} children", attempt, trial.skipped());
        if (trial.skipped() > 0) {
          writeInheritedOwner(detached, previous);
        }
      }
      assumeTheRaceWasReproduced(trial);

      String expectedOwner = owner.getId().toString();
      Awaitility.await("every child, detached ones included, takes the schema's owner")
          .atMost(Duration.ofSeconds(120))
          .pollInterval(Duration.ofSeconds(2))
          .ignoreExceptions()
          .untilAsserted(
              () -> assertEquals(Map.of(), childrenWithoutOwner(children, expectedOwner)));
      long replayedFrom = trial.finishedAt();
      Awaitility.await("this parent's replay rewrites the detached children and skips nothing")
          .atMost(Duration.ofSeconds(60))
          .pollInterval(Duration.ofSeconds(1))
          .ignoreExceptions()
          .untilAsserted(
              () -> {
                List<JsonNode> replays = tasksSince(replayedFrom, TABLE_TARGETS, expectedOwner);
                log.info("Replays of the owner change: {}", responsesOf(replays));
                JsonNode last = replays.getLast().path("_source").path("response");
                assertEquals(0, last.path("version_conflicts").asLong(-1), last.toString());
                assertTrue(
                    replays.stream()
                        .anyMatch(
                            replay ->
                                replay.path("_source").path("response").path("updated").asLong()
                                    >= DETACHED_CHILDREN),
                    responsesOf(replays).toString());
              });
    } finally {
      deleteDocuments(detached);
    }
  }

  @Test
  void aReplayRewritesOnlyTheChildrenStillMissingTheParentsValue(TestNamespace ns)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    DatabaseSchema schema = createSchema(client, ns, null);
    List<String> tables = createTables(client, ns, schema, 50);
    EntityReference owner = SharedEntities.get().USER1_REF;
    client.databaseSchemas().update(schema.getId().toString(), schema.withOwners(List.of(owner)));
    Awaitility.await("every child takes the schema's owner")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(
            () -> assertEquals(Map.of(), childrenWithoutOwner(tables, owner.getId().toString())));

    long queuedAt = System.currentTimeMillis();
    DatabaseSchema queuedSchema =
        Entity.getEntity(Entity.DATABASE_SCHEMA, schema.getId(), "owners", Include.ALL);
    SearchIndexRetryQueue.enqueueWithPropagation(
        queuedSchema,
        new ChangeDescription()
            .withPreviousVersion(schema.getVersion())
            .withFieldsAdded(List.of())
            .withFieldsUpdated(List.of(new FieldChange().withName(Entity.FIELD_OWNERS)))
            .withFieldsDeleted(List.of()),
        "replayed by the test");

    Awaitility.await("the replay leaves every child that already has the owner unwritten")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              List<JsonNode> replays =
                  tasksSince(queuedAt, TABLE_TARGETS, owner.getId().toString());
              JsonNode response = replays.getLast().path("_source").path("response");
              log.info("Replay of an owner every child already has: {}", response);
              assertEquals(0, response.path("updated").asLong(-1), response.toString());
              assertTrue(response.path("noops").asLong() >= tables.size(), response.toString());
            });
  }

  @Test
  void aReplayedDomainChangeShowsTheChildrenOnlyToTheSchemasDomain(TestNamespace ns)
      throws Exception {
    Assumptions.assumeTrue(
        !OssTestServer.isExternalMode(),
        "Signs the callers' tokens with the harness key, which a deployed cluster rejects");
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      List<Domain> domains =
          List.of(
              createDomain(admin, ns, "first", cleanup),
              createDomain(admin, ns, "second", cleanup));
      DatabaseSchema schema = createSchema(admin, ns, domains.getFirst());
      List<String> tables = createTables(admin, ns, schema, CHILDREN);
      List<OpenMetadataClient> callers =
          List.of(
              domainOnlyCaller(admin, ns, domains.getFirst(), "first", cleanup),
              domainOnlyCaller(admin, ns, domains.getLast(), "second", cleanup));
      cleanup.push(
          RbacPreferencesFixture.enforceUntilRestored(
              admin, RbacPreferencesFixture.Surface.SEARCH));

      int current = 0;
      Trial trial = new Trial(0, 0);
      for (int attempt = 0; attempt < MAX_TRIALS && trial.skipped() == 0; attempt++) {
        current = 1 - current;
        Domain domain = domains.get(current);
        trial =
            changeWhileChildrenAreWritten(
                tables, schema.withDomains(List.of(domain.getEntityReference())), admin);
        log.info("Trial {}: the domain propagation skipped {} children", attempt, trial.skipped());
      }
      assumeTheRaceWasReproduced(trial);

      OpenMetadataClient schemasDomain = callers.get(current);
      OpenMetadataClient otherDomain = callers.get(1 - current);
      Set<String> everyChild = Set.copyOf(tables);
      Awaitility.await("the schema's domain finds every child and the other domain none")
          .atMost(Duration.ofSeconds(120))
          .pollInterval(Duration.ofSeconds(2))
          .ignoreExceptions()
          .untilAsserted(
              () -> {
                assertEquals(everyChild, childrenFoundBy(schemasDomain, schema));
                assertEquals(Set.of(), childrenFoundBy(otherDomain, schema));
              });
    } finally {
      drain(cleanup);
    }
  }

  /**
   * A table change that is not tags-only rewrites its column documents from the table with an
   * update of its own. A second update-by-query over the same documents, submitted milliseconds
   * later, would skip the ones the first had not refreshed yet as version conflicts.
   */
  @Test
  void aTableOwnerChangeDoesNotSkipItsOwnColumns(TestNamespace ns) throws Exception {
    Assumptions.assumeTrue(
        Entity.getSearchRepository().isColumnIndexingEnabled(), "column indexing is off");
    OpenMetadataClient client = SdkClients.adminClient();
    DatabaseSchema schema = createSchema(client, ns, null);
    Table table =
        client
            .tables()
            .create(
                new CreateTable()
                    .withName(ns.prefix("wide_table"))
                    .withDatabaseSchema(schema.getFullyQualifiedName())
                    .withColumns(columns(200)));
    List<EntityReference> owners =
        List.of(SharedEntities.get().USER1_REF, SharedEntities.get().USER2_REF);
    List<Long> conflicts = new ArrayList<>();
    Set<String> seenTaskIds = new HashSet<>();
    for (int attempt = 0; attempt < 4; attempt++) {
      long changedAt = System.currentTimeMillis();
      Table current = client.tables().get(table.getId().toString(), "owners");
      client
          .tables()
          .update(
              table.getId().toString(),
              current.withOwners(List.of(owners.get(attempt % owners.size()))));
      // Filter out tasks from previous attempts so each update waits for its own column
      // propagation task before starting the next owner change on the same 200 columns.
      List<JsonNode> finished = new ArrayList<>();
      Awaitility.await("attempt %d column propagation finishes".formatted(attempt))
          .atMost(Duration.ofSeconds(60))
          .pollInterval(Duration.ofMillis(500))
          .ignoreExceptions()
          .untilAsserted(
              () -> {
                finished.clear();
                tasksSince(changedAt, COLUMN_TARGETS, "").stream()
                    .filter(task -> !seenTaskIds.contains(task.path("_id").asText()))
                    .forEach(finished::add);
                assertTrue(!finished.isEmpty());
              });
      finished.forEach(task -> seenTaskIds.add(task.path("_id").asText()));
      conflicts.addAll(
          finished.stream()
              .map(task -> task.path("_source").path("response").path("version_conflicts").asLong())
              .toList());
    }
    log.info("Version conflicts on the column documents of each owner change: {}", conflicts);
    assertFalse(conflicts.stream().anyMatch(count -> count > 0), conflicts.toString());
  }

  private static void assumeTheRaceWasReproduced(Trial trial) {
    assertTrue(
        trial.skipped() > 0,
        "the engine never skipped a child in %d trials; the race was not reproduced"
            .formatted(MAX_TRIALS));
  }

  private static DatabaseSchema createSchema(
      OpenMetadataClient client, TestNamespace ns, Domain domain) {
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
    return client.databaseSchemas().get(schema.getId().toString(), "owners,domains");
  }

  private static List<String> createTables(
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

  private static List<Column> columns(int count) {
    return IntStream.range(0, count)
        .mapToObj(i -> ColumnBuilder.of("column_" + i, "BIGINT").build())
        .toList();
  }

  // Copies of child documents under ids no entity has, matched by the propagation's query like the
  // children but never written by the retry worker's reindex from the database: only a replayed
  // update-by-query reaches them.
  private static List<String> copyAsDetachedChildren(List<String> tables, TestNamespace ns)
      throws Exception {
    search("POST", "/%s/_refresh".formatted(index(TABLE_INDEX)), null);
    StringBuilder bulk = new StringBuilder();
    List<String> detached = new ArrayList<>();
    for (String table : tables.subList(0, DETACHED_CHILDREN)) {
      JsonNode source =
          MAPPER.readTree(search("GET", "/%s/_doc/%s".formatted(index(TABLE_INDEX), table), null));
      String id = "%s-detached-%s".formatted(ns.shortPrefix(), UUID.randomUUID());
      detached.add(id);
      bulk.append(
          "{\"index\":{\"_index\":\"%s\",\"_id\":\"%s\"}}\n".formatted(index(TABLE_INDEX), id));
      bulk.append(MAPPER.writeValueAsString(source.path("_source"))).append('\n');
    }
    search("POST", "/_bulk?refresh=true", bulk.toString());
    return detached;
  }

  // What a child write built before the parent's change would leave behind.
  private static void writeInheritedOwner(List<String> children, EntityReference owner)
      throws Exception {
    String owners =
        MAPPER.writeValueAsString(
            owner == null
                ? List.of()
                : List.of(
                    Map.of("id", owner.getId().toString(), "type", "user", "inherited", true)));
    bulkUpdate(children, child -> "{\"doc\":{\"owners\":%s}}".formatted(owners), "?refresh=true");
  }

  private static void deleteDocuments(List<String> ids) throws Exception {
    StringBuilder bulk = new StringBuilder();
    ids.forEach(
        id ->
            bulk.append(
                "{\"delete\":{\"_index\":\"%s\",\"_id\":\"%s\"}}\n"
                    .formatted(index(TABLE_INDEX), id)));
    search("POST", "/_bulk?refresh=true", bulk.toString());
  }

  private static Trial changeWhileChildrenAreWritten(
      List<String> children, DatabaseSchema changed, OpenMetadataClient client) throws Exception {
    long changedAt = System.currentTimeMillis();
    ExecutorService writer = Executors.newSingleThreadExecutor();
    try {
      Future<?> childWrites = writer.submit(() -> writeChildrenUntil(children, CHILD_WRITES));
      client.databaseSchemas().update(changed.getId().toString(), changed);
      childWrites.get();
    } finally {
      writer.shutdownNow();
    }
    List<JsonNode> finished = finishedTasksSince(changedAt, TABLE_TARGETS, 1);
    long skipped =
        finished.stream()
            .mapToLong(
                hit -> hit.path("_source").path("response").path("version_conflicts").asLong(0))
            .sum();
    return new Trial(skipped, System.currentTimeMillis());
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

  private static void bulkUpdate(
      List<String> children, Function<String, String> doc, String parameters) throws Exception {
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
  private static List<JsonNode> finishedTasksSince(long since, Set<String> targets, int atLeast) {
    List<JsonNode> finished = new ArrayList<>();
    Awaitility.await("the propagation finishes")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofMillis(500))
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              finished.clear();
              finished.addAll(tasksSince(since, targets, ""));
              assertTrue(finished.size() >= atLeast);
            });
    return finished;
  }

  // Update-by-query tasks started since a moment that write one of the targets with a script that
  // carries the value. The engine describes such a task as "update-by-query [<indices>] updated
  // with Script{..., params={...}}".
  private static List<JsonNode> tasksSince(long since, Set<String> targets, String value)
      throws Exception {
    String query =
        """
        {"size":100,"sort":[{"task.start_time_in_millis":"asc"}],"query":{"bool":{"filter":[
          {"term":{"task.action":"indices:data/write/update/byquery"}},
          {"range":{"task.start_time_in_millis":{"gte":%d}}}]}}}"""
            .formatted(since - 1000);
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

  private static List<String> responsesOf(List<JsonNode> tasks) {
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

  private static Map<String, List<String>> childrenWithoutOwner(List<String> children, String owner)
      throws Exception {
    ObjectNode body = MAPPER.createObjectNode();
    body.put("size", children.size());
    body.putArray("_source").add("owners");
    ArrayNode ids = body.putObject("query").putObject("ids").putArray("values");
    children.forEach(ids::add);
    search("POST", "/%s/_refresh".formatted(index(TABLE_INDEX)), null);
    Map<String, List<String>> ownersById =
        StreamSupport.stream(
                hits(search("POST", "/%s/_search".formatted(index(TABLE_INDEX)), body.toString()))
                    .spliterator(),
                false)
            .collect(
                Collectors.toMap(
                    hit -> hit.path("_id").asText(),
                    hit ->
                        StreamSupport.stream(
                                hit.path("_source").path("owners").spliterator(), false)
                            .map(o -> o.path("id").asText())
                            .toList()));
    assertEquals(children.size(), ownersById.size(), "every child has a document");
    return ownersById.entrySet().stream()
        .filter(child -> !child.getValue().equals(List.of(owner)))
        .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
  }

  private static Set<String> childrenFoundBy(OpenMetadataClient caller, DatabaseSchema schema)
      throws Exception {
    String filter =
        MAPPER.writeValueAsString(
            Map.of(
                "query", Map.of("term", Map.of("databaseSchema.id", schema.getId().toString()))));
    String response =
        caller.search().query("*").index(TABLE_INDEX).queryFilter(filter).size(500).execute();
    Set<String> ids = new HashSet<>();
    hits(response).forEach(hit -> ids.add(hit.path("_source").path("id").asText()));
    return ids;
  }

  private static Domain createDomain(
      OpenMetadataClient admin, TestNamespace ns, String name, Deque<Runnable> cleanup) {
    Domain domain =
        admin
            .domains()
            .create(
                new CreateDomain()
                    .withName(ns.prefix(name))
                    .withDomainType(CreateDomain.DomainType.AGGREGATE)
                    .withDescription("Propagation replay test domain"));
    cleanup.push(() -> admin.domains().delete(domain.getId().toString()));
    return domain;
  }

  private static OpenMetadataClient domainOnlyCaller(
      OpenMetadataClient admin,
      TestNamespace ns,
      Domain domain,
      String label,
      Deque<Runnable> cleanup) {
    Role domainOnly = admin.roles().getByName("DomainOnlyAccessRole");
    String name = "%s_%s".formatted(ns.shortPrefix(), label);
    String email = name + "@test.openmetadata.org";
    User user =
        admin
            .users()
            .create(
                new CreateUser()
                    .withName(name)
                    .withEmail(email)
                    .withDomains(List.of(domain.getFullyQualifiedName()))
                    .withRoles(List.of(domainOnly.getId())));
    cleanup.push(() -> admin.users().delete(user.getId().toString(), Map.of("hardDelete", "true")));
    return SdkClients.createClient(email, email, new String[] {});
  }

  private static void drain(Deque<Runnable> cleanup) {
    Consumer<Runnable> runQuietly =
        step -> {
          try {
            step.run();
          } catch (RuntimeException e) {
            log.debug("Cleanup step failed: {}", e.getMessage());
          }
        };
    while (!cleanup.isEmpty()) {
      runQuietly.accept(cleanup.pop());
    }
  }

  private static JsonNode hits(String response) throws Exception {
    return MAPPER.readTree(response).path("hits").path("hits");
  }

  private static String index(String name) {
    String alias = Entity.getSearchRepository().getClusterAlias();
    return (alias == null || alias.isEmpty() ? "" : alias + "_") + name;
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
