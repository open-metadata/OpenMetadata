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
import static org.openmetadata.it.tests.InheritedFieldPropagationFixture.CHILDREN;
import static org.openmetadata.it.tests.InheritedFieldPropagationFixture.COLUMN_TARGETS;
import static org.openmetadata.it.tests.InheritedFieldPropagationFixture.MAPPER;
import static org.openmetadata.it.tests.InheritedFieldPropagationFixture.MAX_TRIALS;
import static org.openmetadata.it.tests.InheritedFieldPropagationFixture.TABLE_INDEX;
import static org.openmetadata.it.tests.InheritedFieldPropagationFixture.TABLE_TARGETS;
import static org.openmetadata.it.tests.InheritedFieldPropagationFixture.assumeTheRaceWasReproduced;
import static org.openmetadata.it.tests.InheritedFieldPropagationFixture.bulkUpdate;
import static org.openmetadata.it.tests.InheritedFieldPropagationFixture.changeWhileChildrenAreWritten;
import static org.openmetadata.it.tests.InheritedFieldPropagationFixture.childrenWithoutSchemaDisplayName;
import static org.openmetadata.it.tests.InheritedFieldPropagationFixture.childrenWithoutTag;
import static org.openmetadata.it.tests.InheritedFieldPropagationFixture.columns;
import static org.openmetadata.it.tests.InheritedFieldPropagationFixture.createSchema;
import static org.openmetadata.it.tests.InheritedFieldPropagationFixture.createTables;
import static org.openmetadata.it.tests.InheritedFieldPropagationFixture.finishedTasksSince;
import static org.openmetadata.it.tests.InheritedFieldPropagationFixture.index;
import static org.openmetadata.it.tests.InheritedFieldPropagationFixture.ownTags;
import static org.openmetadata.it.tests.InheritedFieldPropagationFixture.responsesOf;
import static org.openmetadata.it.tests.InheritedFieldPropagationFixture.search;
import static org.openmetadata.it.tests.InheritedFieldPropagationFixture.tasksSince;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.tests.InheritedFieldPropagationFixture.Trial;
import org.openmetadata.it.util.OssTestServer;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.service.Entity;
import org.openmetadata.service.search.SearchIndexRetryQueue;

/**
 * A parent's tags reach its children through a background update-by-query that
 * proceeds past version conflicts: a child document written between the query's snapshot and its
 * own write is skipped and keeps the previous value. Here the children's documents are written
 * continuously while the schema changes, until the engine reports that the propagation skipped at
 * least one of them; every child must still end up with the schema's value, through the replay of
 * the incomplete propagation. A replay writes only the children still missing the value, and a
 * table's own column rewrite is not raced by a second update.
 *
 * <p>Owners and domains do not take this path: a reconcile writes them a page at a time and retries
 * the conflicts (ADR:2026-12-16-inherited-owners-and-domains-in-search-follow-the-nearest-source).
 * What callers see of a domain change under such writes is {@code InheritedDomainReplayVisibilityIT}.
 *
 * <p>Each test owns its parent, children and tags, and finds its propagation tasks by a name only it
 * uses, so it runs concurrently with every other class.
 */
@Slf4j
@ExtendWith(TestNamespaceExtension.class)
public class InheritedFieldPropagationConflictIT {
  private static final int DETACHED_CHILDREN = 20;

  @BeforeAll
  static void requireEmbeddedServer() {
    Assumptions.assumeTrue(
        !OssTestServer.isExternalMode(),
        "Reads and writes the embedded server's search documents and queues a replay in its process");
  }

  @Test
  void aPropagationThatSkippedChildrenOnVersionConflictsIsReplayed(TestNamespace ns)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    DatabaseSchema schema = createSchema(client, ns, null);
    List<String> tables = createTables(client, ns, schema, CHILDREN);
    List<String> detached = copyAsDetachedChildren(tables, ns);
    List<String> children = new ArrayList<>(tables);
    children.addAll(detached);
    List<TagLabel> tags = ownTags(client, ns);
    try {
      TagLabel tag = null;
      Trial trial = new Trial(0, 0);
      for (int attempt = 0; attempt < MAX_TRIALS && trial.skipped() == 0; attempt++) {
        TagLabel previous = tag;
        tag = tags.get(attempt % tags.size());
        trial =
            changeWhileChildrenAreWritten(
                children, schema.withTags(List.of(tag)), client, tag.getTagFQN());
        log.info("Trial {}: the tag propagation skipped {} children", attempt, trial.skipped());
        if (trial.skipped() > 0) {
          writeInheritedTag(detached, previous);
        }
      }
      assumeTheRaceWasReproduced(trial);

      String expectedTag = tag.getTagFQN();
      Awaitility.await("every child, detached ones included, takes the schema's tag")
          .atMost(Duration.ofSeconds(120))
          .pollInterval(Duration.ofSeconds(2))
          .ignoreExceptions()
          .untilAsserted(() -> assertEquals(Map.of(), childrenWithoutTag(children, expectedTag)));
      long replayedFrom = trial.finishedAt();
      Awaitility.await("this parent's replay rewrites the detached children and skips nothing")
          .atMost(Duration.ofSeconds(60))
          .pollInterval(Duration.ofSeconds(1))
          .ignoreExceptions()
          .untilAsserted(
              () -> {
                List<JsonNode> replays = tasksSince(replayedFrom, TABLE_TARGETS, expectedTag);
                log.info("Replays of the tag change: {}", responsesOf(replays));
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

  /**
   * The retry worker reindexes the children from the database before it replays. The reindex writes
   * the schema's display name as the propagation does, so the replay has nothing left to change.
   */
  @Test
  void aReplayRewritesOnlyTheChildrenStillMissingTheParentsValue(TestNamespace ns)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    DatabaseSchema schema = createSchema(client, ns, null);
    List<String> tables = createTables(client, ns, schema, 50);
    String displayName = "%s_renamed".formatted(ns.shortPrefix());
    client.databaseSchemas().update(schema.getId().toString(), schema.withDisplayName(displayName));
    Awaitility.await("every child of " + schema.getId() + " takes the schema's display name")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(
            () -> assertEquals(Map.of(), childrenWithoutSchemaDisplayName(tables, displayName)));

    long queuedAt = System.currentTimeMillis();
    DatabaseSchema queuedSchema =
        Entity.getEntity(Entity.DATABASE_SCHEMA, schema.getId(), "", Include.ALL);
    SearchIndexRetryQueue.enqueueWithPropagation(
        queuedSchema,
        new ChangeDescription()
            .withPreviousVersion(schema.getVersion())
            .withFieldsAdded(List.of())
            .withFieldsUpdated(
                List.of(
                    new FieldChange()
                        .withName(Entity.FIELD_DISPLAY_NAME)
                        .withNewValue(displayName)))
            .withFieldsDeleted(List.of()),
        "replayed by the test");

    Awaitility.await("the replay of " + displayName + " leaves every child that has it unwritten")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              List<JsonNode> replays = tasksSince(queuedAt, TABLE_TARGETS, displayName);
              JsonNode response = replays.getLast().path("_source").path("response");
              log.info("Replay of a display name every child already has: {}", response);
              assertEquals(0, response.path("updated").asLong(-1), response.toString());
              assertTrue(response.path("noops").asLong() >= tables.size(), response.toString());
            });
  }

  /**
   * A table change that is not tags-only rewrites its column documents from the table with an
   * update of its own. A second update-by-query over the same documents, submitted milliseconds
   * later, would skip the ones the first had not refreshed yet as version conflicts.
   */
  @Test
  void aTableDisplayNameChangeDoesNotSkipItsOwnColumns(TestNamespace ns) throws Exception {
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
    List<Long> conflicts = new ArrayList<>();
    for (int attempt = 0; attempt < 4; attempt++) {
      long changedAt = System.currentTimeMillis();
      String displayName = "%s_wide_%d".formatted(ns.shortPrefix(), attempt);
      Table current = client.tables().get(table.getId().toString());
      client.tables().update(table.getId().toString(), current.withDisplayName(displayName));
      List<JsonNode> finished = finishedTasksSince(changedAt, COLUMN_TARGETS, 1, displayName);
      conflicts.addAll(
          finished.stream()
              .map(task -> task.path("_source").path("response").path("version_conflicts").asLong())
              .toList());
    }
    log.info(
        "Version conflicts on the column documents of each display name change: {}", conflicts);
    assertFalse(conflicts.stream().anyMatch(count -> count > 0), conflicts.toString());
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

  // What a child write built before the parent's change would leave behind: the parent's previous
  // tag, stamped Derived as the propagation stamps the copies it writes and later removes.
  private static void writeInheritedTag(List<String> children, TagLabel tag) throws Exception {
    String tags =
        MAPPER.writeValueAsString(
            tag == null
                ? List.of()
                : List.of(
                    Map.of(
                        "tagFQN",
                        tag.getTagFQN(),
                        "source",
                        "Classification",
                        "labelType",
                        "Derived",
                        "state",
                        "Confirmed")));
    bulkUpdate(children, child -> "{\"doc\":{\"tags\":%s}}".formatted(tags), "?refresh=true");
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
}
