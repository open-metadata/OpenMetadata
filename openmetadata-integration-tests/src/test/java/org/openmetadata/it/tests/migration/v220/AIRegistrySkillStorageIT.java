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

package org.openmetadata.it.tests.migration.v220;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.statement.UnableToExecuteStatementException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.it.tests.migration.ScratchDatabasePerTest;
import org.openmetadata.it.util.ScratchDatabase;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.jdbi3.AiGovernanceDAOs.AISkillDAO;
import org.openmetadata.service.jdbi3.FeedDAOs.TaskDAO;
import org.openmetadata.service.jdbi3.ListFilter;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.migration.utils.MigrationFile;
import org.openmetadata.service.migration.utils.SqlUnit;
import org.openmetadata.service.resources.databases.DatasourceConfig;
import org.openmetadata.service.util.FullyQualifiedName;

@ExtendWith(ScratchDatabasePerTest.class)
class AIRegistrySkillStorageIT {
  private static final String REGISTRY = "ai_registry_skill_entity";
  private static final String LEGACY = "ai_skill_entity";
  private static final UUID SKILL_ID = UUID.randomUUID();
  private static final String NAME = "shared-name";
  private static final String PACKAGE = "aiSkill.publishedPackage";

  @Test
  void preservesExistingStudioSkillDuringRegistryCreationAndHardDelete() throws SQLException {
    try (Handle handle = ScratchDatabasePerTest.jdbi().open()) {
      handle.execute(
          "CREATE TABLE ai_skill_entity (id VARCHAR(36) PRIMARY KEY, nameHash VARCHAR(256) UNIQUE, json "
              + jsonType()
              + " NOT NULL)");
      handle.execute(
          "INSERT INTO ai_skill_entity VALUES (?, ?, " + jsonParam() + ")",
          SKILL_ID.toString(),
          FullyQualifiedName.buildHash(NAME),
          "{\"name\":\"studio\"}");

      migrateRegistry(handle);
      AISkillDAO skills = handle.attach(AISkillDAO.class);
      insert(skills, SKILL_ID, NAME);
      migrateRegistry(handle);

      assertRegistryIndexes(handle);
      assertEquals(NAME, skills.findEntityByName(NAME, Include.ALL).getName());
      assertThrows(
          UnableToExecuteStatementException.class, () -> insert(skills, UUID.randomUUID(), NAME));
      skills.delete(SKILL_ID);
      assertEquals(0, skills.listTotalCount());
      assertEquals(
          "studio",
          JsonUtils.readTree(
                  handle
                      .createQuery("SELECT json FROM ai_skill_entity WHERE id = ? AND nameHash = ?")
                      .bind(0, SKILL_ID.toString())
                      .bind(1, FullyQualifiedName.buildHash(NAME))
                      .mapTo(String.class)
                      .one())
              .path("name")
              .asText());
    }
  }

  @Test
  void upgradesAnInstalledRegistryAndNeverResurrectsAHardDeleteOnReplay() throws SQLException {
    try (Handle handle = ScratchDatabasePerTest.jdbi().open()) {
      // The old registry used the same entity columns, with an FQN hash, under the Studio name.
      String ddl =
          registryUnits().stream()
              .map(SqlUnit::text)
              .filter(sql -> sql.contains("CREATE TABLE IF NOT EXISTS " + REGISTRY))
              .findFirst()
              .orElseThrow();
      handle.execute(ddl.replace(REGISTRY, LEGACY));
      if (!mysql()) {
        handle.execute("CREATE INDEX ai_skill_name_index ON ai_skill_entity(name)");
        handle.execute("CREATE INDEX ai_skill_deleted_index ON ai_skill_entity(deleted)");
      }
      AISkillDAO skills = handle.attach(AISkillDAO.class);
      skills.insert(LEGACY, "fqnHash", NAME, skillJson(SKILL_ID, NAME));
      migrateRegistry(handle);
      migrateRegistry(handle);
      assertEquals(SKILL_ID, skills.findEntityByName(NAME, Include.ALL).getId());
      assertThrows(
          UnableToExecuteStatementException.class, () -> insert(skills, UUID.randomUUID(), NAME));

      assertRegistryIndexes(handle);
      handle.execute("ALTER TABLE ai_registry_skill_entity RENAME TO ai_skill_entity");
      String rollbackName = "written-during-rollback";
      skills.insert(LEGACY, "fqnHash", rollbackName, skillJson(UUID.randomUUID(), rollbackName));
      handle.execute("ALTER TABLE ai_skill_entity RENAME TO ai_registry_skill_entity");
      assertEquals(rollbackName, skills.findEntityByName(rollbackName, Include.ALL).getName());
      skills.delete(SKILL_ID);
      migrateRegistry(handle);
      assertEquals(1, skills.listTotalCount());
      assertFalse(skills.existsByName(skills.getTableName(), skills.getNameHashColumn(), NAME));
    }
  }

  @ParameterizedTest
  @MethodSource("tableCollations")
  void readsReviewVersionsAndPublishedPackagesOnlyForLiveSkills(String tableSuffix) {
    try (Handle handle = ScratchDatabasePerTest.jdbi().open()) {
      migrateRegistry(handle);
      handle.execute(
          "CREATE TABLE entity_extension (id VARCHAR(36), extension VARCHAR(256), json "
              + jsonType()
              + ", PRIMARY KEY (id, extension))"
              + tableSuffix);
      AISkillDAO skills = handle.attach(AISkillDAO.class);
      insert(skills, SKILL_ID, NAME);
      handle.execute(
          "INSERT INTO entity_extension VALUES (?, ?, " + jsonParam() + ")",
          SKILL_ID.toString(),
          PACKAGE,
          "{\"version\":0.3}");
      UUID unpublished = UUID.randomUUID();
      insert(skills, unpublished, "unpublished");

      assertEquals(
          0.3,
          JsonUtils.readTree(skills.getLivePackage(SKILL_ID, PACKAGE)).path("version").asDouble());
      assertTrue(skills.includesReviewVersion(SKILL_ID, PACKAGE, 0.4));
      assertFalse(skills.includesReviewVersion(SKILL_ID, PACKAGE, 0.2));
      assertFalse(skills.includesReviewVersion(SKILL_ID, PACKAGE, 0.5));
      List<String> candidates = List.of(unpublished.toString(), SKILL_ID.toString());
      assertEquals(
          Map.of(SKILL_ID.toString(), FullyQualifiedName.buildHash(NAME)),
          skills.getLivePackageNameHashes(candidates, PACKAGE));

      skills.update(skills.findEntityById(SKILL_ID, Include.ALL).withDeleted(true));
      assertNull(skills.getLivePackage(SKILL_ID, PACKAGE));
      assertFalse(skills.includesReviewVersion(SKILL_ID, PACKAGE, 0.4));
      assertTrue(skills.getLivePackageNameHashes(candidates, PACKAGE).isEmpty());
    }
  }

  @ParameterizedTest
  @MethodSource("tableCollations")
  void listsOnlyTheAssignedTaskMatchingTheWorkflowAndAsset(String tableSuffix) {
    try (Handle handle = ScratchDatabasePerTest.jdbi().open()) {
      DatasourceConfig.initialize(ScratchDatabase.dialect().label);
      createTaskTables(handle, tableSuffix);
      String workflowId = UUID.randomUUID().toString();
      String assignee = UUID.randomUUID().toString();
      handle.execute(
          "INSERT INTO user_entity VALUES (?, ?)",
          assignee,
          FullyQualifiedName.buildHash("reviewer"));
      handle.execute(
          "INSERT INTO entity_relationship VALUES (?, ?, 'user', 'aiSkill', ?, FALSE)",
          assignee,
          SKILL_ID.toString(),
          Relationship.OWNS.ordinal());
      handle.execute(
          "INSERT INTO workflow_definition_entity VALUES (?, ?)",
          workflowId,
          FullyQualifiedName.buildHash("approval"));
      insertAssignedTask(handle, workflowId, assignee);
      insertAssignedTask(handle, UUID.randomUUID().toString(), assignee);

      TaskDAO tasks = handle.attach(TaskDAO.class);
      ListFilter assigned = new ListFilter().addQueryParam("assigneeIds", "'" + assignee + "'");
      assertEquals(2, tasks.listCount(assigned));
      assertEquals(2, tasks.listCount(new ListFilter().addQueryParam("assignee", "reviewer")));
      assertEquals(
          2, tasks.listCount(new ListFilter().addQueryParam("reviewerOrAssigneeIds", assignee)));
      assertEquals(
          2,
          tasks.listCount(
              new ListFilter().addQueryParam("visibleOwnedByIds", "'" + assignee + "'")));
      assertEquals(
          0,
          tasks.listCount(
              new ListFilter().addQueryParam("assigneeId", UUID.randomUUID().toString())));
      ListFilter review =
          new ListFilter()
              .addQueryParam("aboutEntityIds", SKILL_ID.toString())
              .addQueryParam("taskWorkflowDefinitionName", "approval");
      assertEquals(1, tasks.listCount(review));
      assertEquals(
          1, tasks.listTasksByCreatedAtCount(review.getCondition(), review.getQueryParams()));
      assertEquals(0, tasks.listCount(review.addQueryParam("taskWorkflowDefinitionName", "other")));
    }
  }

  private static void createTaskTables(Handle handle, String tableSuffix) {
    String taskSuffix = mysql() ? " COLLATE utf8mb4_0900_ai_ci" : "";
    handle.execute(
        "CREATE TABLE task_entity (id VARCHAR(36) PRIMARY KEY, json "
            + jsonType()
            + ", deleted BOOLEAN)"
            + taskSuffix);
    handle.execute(
        "CREATE TABLE entity_relationship (fromId VARCHAR(36), toId VARCHAR(36), fromEntity VARCHAR(256), toEntity VARCHAR(256), relation INT, deleted BOOLEAN)"
            + tableSuffix);
    handle.execute(
        "CREATE TABLE workflow_definition_entity (id VARCHAR(36) PRIMARY KEY, fqnHash VARCHAR(256) UNIQUE)"
            + tableSuffix);
    handle.execute(
        "CREATE TABLE user_entity (id VARCHAR(36) PRIMARY KEY, nameHash VARCHAR(256) UNIQUE)"
            + tableSuffix);
    handle.execute(
        "CREATE TABLE team_entity (id VARCHAR(36) PRIMARY KEY, nameHash VARCHAR(256) UNIQUE)"
            + tableSuffix);
  }

  private static void insertAssignedTask(Handle handle, String workflow, String assignee) {
    String task = UUID.randomUUID().toString();
    handle.execute(
        "INSERT INTO task_entity VALUES (?, " + jsonParam() + ", FALSE)",
        task,
        "{\"workflowDefinitionId\":\"" + workflow + "\"}");
    handle.execute(
        "INSERT INTO entity_relationship VALUES (?, ?, 'aiSkill', 'task', ?, FALSE)",
        SKILL_ID.toString(),
        task,
        Relationship.MENTIONED_IN.ordinal());
    handle.execute(
        "INSERT INTO entity_relationship VALUES (?, ?, 'user', 'task', ?, FALSE)",
        assignee,
        task,
        Relationship.ASSIGNED_TO.ordinal());
  }

  private static void assertRegistryIndexes(Handle handle) throws SQLException {
    var connection = handle.getConnection();
    Set<String> indexed = new HashSet<>();
    try (ResultSet indexes =
        connection
            .getMetaData()
            .getIndexInfo(connection.getCatalog(), null, REGISTRY, false, false)) {
      while (indexes.next()) {
        indexed.add(indexes.getString("COLUMN_NAME").toLowerCase(Locale.ROOT));
      }
    }
    assertTrue(indexed.containsAll(Set.of("id", "fqnhash", "name", "deleted")), indexed.toString());
  }

  private static void insert(AISkillDAO skills, UUID id, String name) {
    skills.insert(skills.getTableName(), skills.getNameHashColumn(), name, skillJson(id, name));
  }

  private static String skillJson(UUID id, String name) {
    return """
        {"id":"%s","name":"%s","fullyQualifiedName":"%s","version":0.4,"deleted":false,"updatedAt":1,"updatedBy":"fixture"}
        """
        .formatted(id, name, name);
  }

  private static void migrateRegistry(Handle handle) {
    List<SqlUnit> units = registryUnits();
    assertFalse(units.isEmpty(), "registry migration must exist");
    units.forEach(unit -> unit.statements().forEach(handle::execute));
  }

  private static List<SqlUnit> registryUnits() {
    Path migrations = Path.of("bootstrap/sql/migrations/native/2.2.0");
    Path root = Path.of("").toAbsolutePath();
    while (root != null && !Files.isDirectory(root.resolve(migrations))) {
      root = root.getParent();
    }
    assertNotNull(root, "Could not find the migrations directory");
    Path file =
        root.resolve(migrations)
            .resolve(mysql() ? "mysql" : "postgres")
            .resolve("schemaChanges.sql");
    return MigrationFile.parseSqlUnits(file.toFile(), ScratchDatabase.dialect()).stream()
        .filter(unit -> unit.text().contains(REGISTRY))
        .toList();
  }

  private static boolean mysql() {
    return ScratchDatabase.dialect() == ConnectionType.MYSQL;
  }

  private static Stream<String> tableCollations() {
    return mysql()
        ? Stream.of(" COLLATE utf8mb4_unicode_ci", " COLLATE utf8mb4_0900_ai_ci")
        : Stream.of("");
  }

  private static String jsonType() {
    return mysql() ? "JSON" : "JSONB";
  }

  private static String jsonParam() {
    return mysql() ? "?" : "CAST(? AS jsonb)";
  }
}
