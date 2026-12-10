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

package org.openmetadata.service.migration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import org.jdbi.v3.core.Handle;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.it.tests.migration.ScratchDatabasePerTest;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.migration.utils.v220.DefaultBotSampleClearMigration;

@ExtendWith(ScratchDatabasePerTest.class)
class DefaultBotSampleClearMigrationIT {
  @ParameterizedTest
  @MethodSource("org.openmetadata.it.tests.migration.ScratchDatabasePerTest#laneDialect")
  void upgradesOnlyStockDefaultsAndIsIdempotent(String dialect) throws IOException {
    try (Handle handle = ScratchDatabasePerTest.jdbi().open()) {
      createTable(handle, dialect);
      for (String name : List.of("IngestionBotPolicy", "QualityBotPolicy")) {
        ObjectNode before = frozen(name);
        insert(handle, dialect, before);
        DefaultBotSampleClearMigration.migrate(handle, connectionType(dialect));
        ObjectNode expected = upgraded(before);
        assertEquals(expected, stored(handle, name));
        DefaultBotSampleClearMigration.migrate(handle, connectionType(dialect));
        assertEquals(expected, stored(handle, name));
      }
      assertEquals(
          2, handle.createQuery("SELECT COUNT(*) FROM policy_entity").mapTo(Integer.class).one());
    }
  }

  @ParameterizedTest
  @MethodSource("org.openmetadata.it.tests.migration.ScratchDatabasePerTest#laneDialect")
  void upgradesHistoricalIngestionDefaultAndIsIdempotent(String dialect) throws IOException {
    try (Handle handle = ScratchDatabasePerTest.jdbi().open()) {
      createTable(handle, dialect);
      ObjectNode before = frozen("PreBulkIngestionBotPolicy");
      insert(handle, dialect, before);
      DefaultBotSampleClearMigration.migrate(handle, connectionType(dialect));
      ObjectNode expected = upgraded(before);
      assertEquals(expected, stored(handle, before.path("name").asText()));
      DefaultBotSampleClearMigration.migrate(handle, connectionType(dialect));
      assertEquals(expected, stored(handle, before.path("name").asText()));
    }
  }

  @ParameterizedTest
  @MethodSource("org.openmetadata.it.tests.migration.ScratchDatabasePerTest#laneDialect")
  void leavesCustomizedAndDisabledDefaultsUntouched(String dialect) throws IOException {
    List<Consumer<ObjectNode>> changes =
        List.of(
            p -> p.put("enabled", false),
            p -> p.put("disabled", true),
            p -> p.put("deleted", true),
            p -> p.put("provider", "user"),
            p -> p.put("description", "Custom description"),
            p -> ((ObjectNode) p.path("rules").get(0)).put("condition", "isOwner()"),
            p ->
                ((ArrayNode) p.path("rules"))
                    .add(
                        JsonUtils.readTree(
                            """
            {"name":"custom-deny","resources":["testCase"],
             "operations":["DeleteTestCaseFailedRowsSample"],"effect":"deny"}
            """)));
    try (Handle handle = ScratchDatabasePerTest.jdbi().open()) {
      createTable(handle, dialect);
      for (String name :
          List.of("IngestionBotPolicy", "QualityBotPolicy", "PreBulkIngestionBotPolicy")) {
        for (Consumer<ObjectNode> change : changes) {
          handle.execute("DELETE FROM policy_entity");
          ObjectNode before = frozen(name);
          change.accept(before);
          insert(handle, dialect, before);
          DefaultBotSampleClearMigration.migrate(handle, connectionType(dialect));
          assertEquals(before, stored(handle, before.path("name").asText()));
          assertEquals(
              1,
              handle.createQuery("SELECT COUNT(*) FROM policy_entity").mapTo(Integer.class).one());
        }
      }
    }
  }

  @ParameterizedTest
  @MethodSource("org.openmetadata.it.tests.migration.ScratchDatabasePerTest#laneDialect")
  void skipsOwnerAndDomainAttributesButAllowsRoleAndTeamAssignments(String dialect)
      throws IOException {
    try (Handle handle = ScratchDatabasePerTest.jdbi().open()) {
      createTable(handle, dialect);
      for (String name :
          List.of("IngestionBotPolicy", "QualityBotPolicy", "PreBulkIngestionBotPolicy")) {
        for (String fromEntity : List.of("user", "domain", "role", "team")) {
          handle.execute("DELETE FROM entity_relationship");
          handle.execute("DELETE FROM policy_entity");
          ObjectNode before = frozen(name);
          insert(handle, dialect, before);
          Relationship relation = "user".equals(fromEntity) ? Relationship.OWNS : Relationship.HAS;
          insertRelationship(handle, before.path("id").asText(), fromEntity, relation);
          DefaultBotSampleClearMigration.migrate(handle, connectionType(dialect));
          boolean customized = "user".equals(fromEntity) || "domain".equals(fromEntity);
          assertEquals(
              customized ? before : upgraded(before),
              stored(handle, before.path("name").asText()),
              fromEntity);
          assertEquals(
              1,
              handle
                  .createQuery("SELECT COUNT(*) FROM entity_relationship")
                  .mapTo(Integer.class)
                  .one());
        }
      }
    }
  }

  private static void insertRelationship(
      Handle handle, String policyId, String fromEntity, Relationship relation) {
    handle
        .createUpdate(
            """
        INSERT INTO entity_relationship (fromId, toId, fromEntity, toEntity, relation)
        VALUES (:fromId, :toId, :fromEntity, 'policy', :relation)
        """)
        .bind("fromId", UUID.randomUUID().toString())
        .bind("toId", policyId)
        .bind("fromEntity", fromEntity)
        .bind("relation", relation.ordinal())
        .execute();
  }

  private static ObjectNode upgraded(ObjectNode before) {
    ObjectNode expected = before.deepCopy();
    ((ArrayNode) expected.path("rules"))
        .add(
            JsonUtils.readTree(
                """
        {"name":"DeleteTestCaseFailedRowsSample-Allow",
         "description":"Allow bots to clear failed rows samples for test cases",
         "resources":["testCase"],"operations":["DeleteTestCaseFailedRowsSample"],"effect":"allow"}
        """));
    return expected;
  }

  private static void createTable(Handle handle, String dialect) {
    String jsonType = "mysql".equals(dialect) ? "JSON" : "JSONB";
    handle.execute(
        "CREATE TABLE policy_entity (id VARCHAR(36) PRIMARY KEY, name VARCHAR(256) UNIQUE, json "
            + jsonType
            + " NOT NULL)");
    handle.execute(
        "CREATE TABLE entity_relationship (fromId VARCHAR(36) NOT NULL, toId VARCHAR(36) NOT NULL,"
            + " fromEntity VARCHAR(256) NOT NULL, toEntity VARCHAR(256) NOT NULL, relation SMALLINT NOT NULL,"
            + " relationType VARCHAR(64) NOT NULL DEFAULT '', jsonSchema VARCHAR(256), json "
            + jsonType
            + ", deleted BOOLEAN NOT NULL DEFAULT FALSE, PRIMARY KEY (fromId, toId, relation, relationType))");
    handle.execute(
        "CREATE INDEX idx_entity_relationship_to_type_relation ON entity_relationship (toId, toEntity, relation)");
  }

  private static void insert(Handle handle, String dialect, ObjectNode policy) {
    String id = UUID.randomUUID().toString();
    policy.put("id", id).put("updatedAt", 1234).put("updatedBy", "admin").put("version", 0.1);
    String jsonBind = "mysql".equals(dialect) ? ":json" : "CAST(:json AS JSONB)";
    handle
        .createUpdate(
            "INSERT INTO policy_entity (id, name, json) VALUES (:id, :name, " + jsonBind + ")")
        .bind("id", id)
        .bind("name", policy.path("name").asText())
        .bind("json", policy.toString())
        .execute();
  }

  private static JsonNode stored(Handle handle, String name) {
    return JsonUtils.readTree(
        handle
            .createQuery("SELECT json FROM policy_entity WHERE name = :name")
            .bind("name", name)
            .mapTo(String.class)
            .one());
  }

  private static ConnectionType connectionType(String dialect) {
    return "mysql".equals(dialect) ? ConnectionType.MYSQL : ConnectionType.POSTGRES;
  }

  private static ObjectNode frozen(String name) throws IOException {
    Path root = Path.of("").toAbsolutePath();
    while (root != null && !Files.isDirectory(root.resolve("bootstrap/sql/migrations"))) {
      root = root.getParent();
    }
    if (root == null) {
      throw new IOException("Cannot find frozen migration fixtures");
    }
    return (ObjectNode)
        JsonUtils.readTree(
            Files.readString(
                root.resolve(
                    "openmetadata-service/src/test/resources/migration/v220/default-bot-policies/"
                        + name
                        + ".json")));
  }
}
