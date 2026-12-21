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
      final String columns =
          database == ConnectionType.MYSQL
              ? "(json JSON NOT NULL, id VARCHAR(36) GENERATED ALWAYS AS (json ->> '$.id') STORED PRIMARY KEY)"
              : "(json JSONB NOT NULL, id VARCHAR(36) GENERATED ALWAYS AS (json ->> 'id') STORED PRIMARY KEY)";
      for (final String table : TABLES.subList(1, TABLES.size())) {
        handle.execute("CREATE TEMPORARY TABLE " + table + " " + columns);
      }
      handle.execute(
          """
          CREATE TEMPORARY TABLE entity_relationship (fromId VARCHAR(36), toId VARCHAR(36),
            fromEntity VARCHAR(36), toEntity VARCHAR(36), relation INT, relationType VARCHAR(64) DEFAULT '',
            PRIMARY KEY (fromId, toId, relation, relationType))
          """);
      handle.execute(
          "INSERT INTO llm_model_entity (json) VALUES (CAST(? AS JSON))",
          """
          {"id":"model","usedByAgents":[{"id":"app","type":"aiApplication"},
           {"id":"legacy","type":"aiApplication"},{"id":"legacy","type":"aiApplication"},
           {"id":"missing","type":"aiApplication"},{"id":"deleted","type":"user"}]}
          """);
      handle.execute(
          "INSERT INTO mcp_server_entity (json) VALUES (CAST(? AS JSON))",
          """
          {"id":"server","deleted":true,"usedByApplications":[{"id":"deleted","type":"aiApplication"}]}
          """);
      handle.execute("INSERT INTO prompt_template_entity (json) VALUES ('{\"id\":\"prompt\"}')");
      handle.execute(
          "INSERT INTO ai_application_entity (json) VALUES (CAST(? AS JSON))",
          "{\"id\":\"legacy\"}");
      handle.execute(
          "INSERT INTO ai_application_entity (json) VALUES (CAST(? AS JSON)), (CAST(? AS JSON))",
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
      AIApplicationUsesBackfill.migrateDirectConsumers(handle, database);
      AIApplicationUsesBackfill.migrate(handle, database);
      AIApplicationUsesBackfill.migrateDirectConsumers(handle, database);
      assertEquals(
          List.of(
              "app/model/",
              "app/model/assetConsumer",
              "app/prompt/",
              "app/server/",
              "app/skill/",
              "deleted/model/",
              "deleted/server/assetConsumer",
              "legacy/model/assetConsumer"),
          handle
              .createQuery(
                  "SELECT CONCAT(fromId,'/',toId,'/',relationType) FROM entity_relationship WHERE relation = :uses ORDER BY fromId,toId,relationType")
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
