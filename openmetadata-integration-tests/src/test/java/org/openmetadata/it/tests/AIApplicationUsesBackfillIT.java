package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import org.jdbi.v3.core.Handle;
import org.junit.jupiter.api.Test;
import org.openmetadata.it.util.ScratchDatabase;
import org.openmetadata.it.util.ScratchTables;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.migration.utils.v220.AIApplicationUsesBackfill;

/**
 * The 2.2.0 backfill builds the uses edges of AI applications and their direct consumers, and a
 * second run adds nothing. The step reads every row of the tables it touches, so it runs on a
 * scratch database holding the server's definition of those tables and only this test's rows.
 */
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
    ScratchDatabase.withDatabase(
        handle -> {
          ScratchTables.create(handle, TABLES.toArray(String[]::new));
          verifyBackfill(handle, ScratchDatabase.dialect());
        });
  }

  private static void verifyBackfill(final Handle handle, final ConnectionType database) {
    insertEntity(
        handle,
        "llm_model_entity",
        """
        {"id":"model","usedByAgents":[{"id":"app","type":"aiApplication"},
         {"id":"legacy","type":"aiApplication"},{"id":"legacy","type":"aiApplication"},
         {"id":"missing","type":"aiApplication"},{"id":"deleted","type":"user"}]}
        """);
    insertEntity(
        handle,
        "mcp_server_entity",
        """
        {"id":"server","deleted":true,"usedByApplications":[{"id":"deleted","type":"aiApplication"}]}
        """);
    insertEntity(handle, "prompt_template_entity", "{\"id\":\"prompt\"}");
    insertEntity(handle, "ai_application_entity", "{\"id\":\"legacy\"}");
    insertEntity(
        handle,
        "ai_application_entity",
        """
        {"id":"app","primaryModel":{"id":"model","type":"llmModel"},
         "modelConfigurations":[{"model":{"id":"model","type":"llmModel"}}],
         "promptTemplates":[{"id":"prompt","type":"promptTemplate"},{"id":"missing","type":"promptTemplate"}],
         "mcpServers":[{"id":"server","type":"mcpServer"}]}
        """);
    insertEntity(
        handle,
        "ai_application_entity",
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
  }

  /** Adds the fields the entity table requires to the fields the step reads. */
  private static void insertEntity(final Handle handle, final String table, final String fields) {
    final ObjectNode json = (ObjectNode) JsonUtils.readTree(fields);
    final String id = json.path("id").asText();
    json.put("name", id).put("updatedAt", 0).put("updatedBy", "admin");
    handle
        .createUpdate("INSERT INTO " + table + " (fqnHash, json) VALUES (:id, CAST(:json AS JSON))")
        .bind("id", id)
        .bind("json", json.toString())
        .execute();
  }
}
