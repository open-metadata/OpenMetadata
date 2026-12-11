package org.openmetadata.service.migration.utils.v220;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.jdbi.v3.core.Handle;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.migration.utils.IdBatches;

/** Builds the inverse of existing application declarations, including applications awaiting restore. */
public final class AIApplicationUsesBackfill {
  public static final String STEP_NAME = "backfillAIApplicationUses";
  private static final String APP_TABLE = "ai_application_entity";

  private AIApplicationUsesBackfill() {}

  public static int migrate(final Handle handle, final ConnectionType database) {
    return IdBatches.fold(
        handle, APP_TABLE, 0, (total, ids) -> total + backfill(handle, database, ids));
  }

  public static int backfill(
      final Handle handle, final ConnectionType database, final List<String> ids) {
    final var apps =
        handle
            .createQuery("SELECT json FROM ai_application_entity WHERE id IN (<ids>)")
            .bindList("ids", ids)
            .mapTo(String.class)
            .map(JsonUtils::readTree)
            .list();
    int changed = 0;
    for (final Target target : Target.values()) {
      changed += insertEdges(handle, database, apps, target);
    }
    return changed;
  }

  private enum Target {
    MODEL("llmModel", "llm_model_entity"),
    PROMPT("promptTemplate", "prompt_template_entity"),
    SERVER("mcpServer", "mcp_server_entity");

    private final String type;
    private final String table;

    Target(final String type, final String table) {
      this.type = type;
      this.table = table;
    }

    Set<String> ids(final JsonNode app) {
      final List<JsonNode> references = new ArrayList<>();
      switch (this) {
        case MODEL -> {
          references.add(app.path("primaryModel"));
          app.path("modelConfigurations").forEach(config -> references.add(config.path("model")));
        }
        case PROMPT -> app.path("promptTemplates").forEach(references::add);
        case SERVER -> app.path("mcpServers").forEach(references::add);
      }
      final Set<String> ids = new HashSet<>();
      for (final JsonNode reference : references) {
        if (type.equals(reference.path("type").asText()) && reference.path("id").isTextual()) {
          ids.add(reference.path("id").asText());
        }
      }
      return ids;
    }
  }

  private static int insertEdges(
      final Handle handle,
      final ConnectionType database,
      final List<JsonNode> apps,
      final Target target) {
    // A formerly accepted external or undefined reference must never create a catalog edge.
    final String select =
        " INTO entity_relationship (fromId, toId, fromEntity, toEntity, relation)"
            + " SELECT :appId, id, 'aiApplication', :type, :uses FROM "
            + target.table
            + " WHERE id = :targetId";
    final String sql =
        switch (database) {
          case MYSQL -> "INSERT IGNORE" + select;
          case POSTGRES -> "INSERT" + select + " ON CONFLICT DO NOTHING";
        };
    final var batch = handle.prepareBatch(sql);
    for (final JsonNode app : apps) {
      for (final String id : target.ids(app)) {
        batch
            .bind("appId", app.path("id").asText())
            .bind("targetId", id)
            .bind("type", target.type)
            .bind("uses", Relationship.USES.ordinal())
            .add();
      }
    }
    return java.util.Arrays.stream(batch.execute()).sum();
  }
}
