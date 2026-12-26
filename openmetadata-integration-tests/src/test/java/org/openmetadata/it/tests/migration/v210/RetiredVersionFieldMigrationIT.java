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
package org.openmetadata.it.tests.migration.v210;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.statement.PreparedBatch;
import org.jdbi.v3.core.statement.SqlLogger;
import org.jdbi.v3.core.statement.SqlStatements;
import org.jdbi.v3.core.statement.StatementContext;
import org.junit.jupiter.api.Test;
import org.openmetadata.it.util.ScratchDatabase;
import org.openmetadata.it.util.ScratchTables;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.migration.utils.v210.RetiredVersionFieldMigration;

/**
 * The 2.1.0 rewrite of glossary, glossary term and context memory version snapshots, which drops
 * fields their schemas no longer have. It finds the snapshots by entity id, so the version rows of
 * every other entity type are never read. Runs on a scratch database holding the server's own table
 * definitions.
 */
class RetiredVersionFieldMigrationIT {
  private static final String GLOSSARY = "glossary_entity";
  private static final String TERM = "glossary_term_entity";
  private static final String MEMORY = "context_memory";
  private static final String VERSIONS = "entity_extension";

  @Test
  void rewritesTheSnapshotsOfTheThreeTypesAndNoOther() {
    withTables(
        handle -> {
          String glossary = entityWithVersion(handle, GLOSSARY, "glossary", GLOSSARY_BEFORE);
          String term = entityWithVersion(handle, TERM, "glossaryTerm", TERM_BEFORE);
          String draft = entityWithVersion(handle, MEMORY, "contextMemory", memory("Draft"));
          String active = entityWithVersion(handle, MEMORY, "contextMemory", memory("Active"));
          String archived = entityWithVersion(handle, MEMORY, "contextMemory", memory("Archived"));
          String other = UUID.randomUUID().toString();
          insertVersion(handle, other, "table", GLOSSARY_BEFORE);
          insertVersion(handle, glossary, "customFieldSchema", GLOSSARY_BEFORE);

          assertEquals(5, migrate(handle), "one snapshot of each entity is rewritten");

          assertVersion(handle, glossary, "glossary", "{\"name\":\"People\"}");
          assertVersion(
              handle, term, "glossaryTerm", "{\"name\":\"Employee\",\"iri\":\"urn:employee\"}");
          assertVersion(handle, draft, "contextMemory", migratedMemory("Draft"));
          assertVersion(handle, active, "contextMemory", migratedMemory("Approved"));
          assertVersion(handle, archived, "contextMemory", migratedMemory("Archived"));
          assertVersion(handle, other, "table", GLOSSARY_BEFORE);
          assertVersion(handle, glossary, "customFieldSchema", GLOSSARY_BEFORE);
          assertEquals(0, migrate(handle), "a second run finds nothing left to rewrite");
        });
  }

  @Test
  void rewritesTheHistoryOfAtMost500EntitiesPerStatement() {
    withTables(
        handle -> {
          insertTermsWithVersion(handle, 1001);
          List<String> updates = recordVersionUpdates(handle);

          assertEquals(1001, migrate(handle), "every term's snapshot is rewritten");
          assertEquals(3, updates.size(), "1001 terms take three statements of at most 500 ids");
        });
  }

  private static final String GLOSSARY_BEFORE =
      "{\"name\":\"People\",\"ontologyConfiguration\":{\"layer\":\"Domain\"}}";
  private static final String TERM_BEFORE =
      """
      {"name":"Employee","iri":"urn:employee","attributes":[{"name":"salary"}],
       "effectiveAttributes":[],"realizedIn":[],"conceptType":"OWL_CLASS","ontologySource":{},
       "sourceMemoryIds":[]}
      """;

  private static String memory(String status) {
    return "{\"title\":\"memory\",\"status\":\"%s\"}".formatted(status);
  }

  private static String migratedMemory(String entityStatus) {
    return "{\"title\":\"memory\",\"entityStatus\":\"%s\"}".formatted(entityStatus);
  }

  private static void withTables(Consumer<Handle> body) {
    ScratchDatabase.withDatabase(
        handle -> {
          for (String table : List.of(GLOSSARY, TERM, MEMORY)) {
            handle.execute("CREATE TABLE " + table + " (id VARCHAR(36) NOT NULL PRIMARY KEY)");
          }
          ScratchTables.create(handle, VERSIONS);
          body.accept(handle);
        });
  }

  private static int migrate(Handle handle) {
    return RetiredVersionFieldMigration.migrate(handle, ScratchDatabase.dialect());
  }

  private static String entityWithVersion(Handle handle, String table, String type, String json) {
    String id = UUID.randomUUID().toString();
    handle.execute("INSERT INTO " + table + " (id) VALUES (?)", id);
    insertVersion(handle, id, type, json);
    return id;
  }

  private static void insertTermsWithVersion(Handle handle, int count) {
    PreparedBatch terms = handle.prepareBatch("INSERT INTO " + TERM + " (id) VALUES (:id)");
    PreparedBatch versions = handle.prepareBatch(insertVersionSql());
    for (int index = 0; index < count; index++) {
      String id = UUID.randomUUID().toString();
      terms.bind("id", id).add();
      versions
          .bind("id", id)
          .bind("extension", versionKey("glossaryTerm"))
          .bind("type", "glossaryTerm")
          .bind("json", TERM_BEFORE)
          .add();
    }
    terms.execute();
    versions.execute();
  }

  private static void insertVersion(Handle handle, String id, String type, String json) {
    handle
        .createUpdate(insertVersionSql())
        .bind("id", id)
        .bind("extension", versionKey(type))
        .bind("type", type)
        .bind("json", json)
        .execute();
  }

  private static String insertVersionSql() {
    return "INSERT INTO entity_extension (id, extension, jsonSchema, json)"
        + " VALUES (:id, :extension, :type, "
        + (ScratchDatabase.dialect() == ConnectionType.MYSQL ? ":json)" : "CAST(:json AS JSONB))");
  }

  private static String versionKey(String type) {
    return type + ".version.0.1";
  }

  private static void assertVersion(Handle handle, String id, String type, String expected) {
    String stored =
        handle
            .createQuery("SELECT json FROM entity_extension WHERE id = :id AND extension = :key")
            .bind("id", id)
            .bind("key", versionKey(type))
            .mapTo(String.class)
            .one();
    assertEquals(JsonUtils.readTree(expected), JsonUtils.readTree(stored), type);
  }

  private static List<String> recordVersionUpdates(Handle handle) {
    List<String> updates = new ArrayList<>();
    handle
        .getConfig(SqlStatements.class)
        .setSqlLogger(
            new SqlLogger() {
              @Override
              public void logAfterExecution(StatementContext context) {
                if (context.getRenderedSql().contains("UPDATE entity_extension")) {
                  updates.add(context.getRenderedSql());
                }
              }
            });
    return updates;
  }
}
