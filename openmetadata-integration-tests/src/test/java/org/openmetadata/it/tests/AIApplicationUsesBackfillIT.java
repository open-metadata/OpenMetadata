package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.jdbi.v3.core.Handle;
import org.junit.jupiter.api.Test;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.migration.utils.v220.AIApplicationUsesBackfill;

class AIApplicationUsesBackfillIT {
  private static final List<String> TABLES =
      List.of(
          "entity_relationship",
          "llm_model_entity",
          "mcp_server_entity",
          "prompt_template_entity",
          "ai_application_entity");

  @Test
  void backfillsOnlyDefinedTargetsAndPreservesDeclaredSkillLoaders() {
    TestSuiteBootstrap.getJdbi()
        .useHandle(handle -> verifyBackfill(handle, TestSuiteBootstrap.getConnectionType()));
  }

  static void verifyBackfill(final Handle handle, final ConnectionType database) {
    try {
      for (final String table : TABLES.subList(1, TABLES.size())) {
        handle.execute(
            "CREATE TEMPORARY TABLE " + table + " (id VARCHAR(36) PRIMARY KEY, json TEXT)");
      }
      handle.execute(
          """
          CREATE TEMPORARY TABLE entity_relationship (fromId VARCHAR(36), toId VARCHAR(36),
            fromEntity VARCHAR(36), toEntity VARCHAR(36), relation INT, relationType VARCHAR(64) DEFAULT '',
            PRIMARY KEY (fromId, toId, relation, relationType))
          """);
      handle.execute("INSERT INTO llm_model_entity (id) VALUES ('model')");
      handle.execute("INSERT INTO mcp_server_entity (id) VALUES ('server')");
      handle.execute("INSERT INTO prompt_template_entity (id) VALUES ('prompt')");
      handle.execute(
          "INSERT INTO ai_application_entity VALUES ('app', ?), ('deleted', ?)",
          """
          {"id":"app","primaryModel":{"id":"model","type":"llmModel"},
           "modelConfigurations":[{"model":{"id":"model","type":"llmModel"}}],
           "promptTemplates":[{"id":"prompt","type":"promptTemplate"},{"id":"missing","type":"promptTemplate"}],
           "mcpServers":[{"id":"server","type":"mcpServer"}]}
          """,
          """
          {"id":"deleted","deleted":true,"primaryModel":{"id":"model","type":"llmModel"},
           "promptTemplates":[{"id":"prompt","type":"mcpServer"}]}
          """);
      handle.execute(
          "INSERT INTO entity_relationship (fromId,toId,fromEntity,toEntity,relation) VALUES ('app','skill','aiApplication','aiSkill',?)",
          Relationship.USES.ordinal());
      AIApplicationUsesBackfill.migrate(handle, database);
      AIApplicationUsesBackfill.migrate(handle, database);
      assertEquals(
          List.of("app/model", "app/prompt", "app/server", "app/skill", "deleted/model"),
          handle
              .createQuery(
                  "SELECT CONCAT(fromId,'/',toId) FROM entity_relationship WHERE relation = :uses ORDER BY fromId,toId")
              .bind("uses", Relationship.USES.ordinal())
              .mapTo(String.class)
              .list());
    } finally {
      for (final String table : TABLES) {
        handle.execute(
            database == ConnectionType.MYSQL
                ? "DROP TEMPORARY TABLE IF EXISTS " + table
                : "DROP TABLE IF EXISTS pg_temp." + table);
      }
    }
  }
}
