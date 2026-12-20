package org.openmetadata.service.migration.utils.v220;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.Arrays;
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
  public static final String DIRECT_CONSUMERS_STEP = "backfillDirectAIAssetConsumers";
  private static final String APP_TABLE = "ai_application_entity";

  private AIApplicationUsesBackfill() {}

  public static int migrate(final Handle handle, final ConnectionType database) {
    return IdBatches.fold(
        handle, APP_TABLE, 0, (total, ids) -> total + backfill(handle, database, ids));
  }

  public static int migrateDirectConsumers(final Handle handle, final ConnectionType database) {
    return backfillDirectConsumers(handle, database, Target.MODEL, "usedByAgents")
        + backfillDirectConsumers(handle, database, Target.SERVER, "usedByApplications");
  }

  private static int backfillDirectConsumers(
      final Handle handle, final ConnectionType database, final Target target, final String field) {
    return IdBatches.fold(
        handle,
        target.table,
        0,
        (total, ids) ->
            total
                + insertDirectConsumers(
                    handle, database, target, field, rows(handle, target.table, ids)));
  }

  private static int insertDirectConsumers(
      final Handle handle,
      final ConnectionType database,
      final Target target,
      final String field,
      final List<JsonNode> assets) {
    final var batch =
        handle.prepareBatch(
            insertIgnoringDuplicates(
                database,
                """
        INTO entity_relationship (fromId, toId, fromEntity, toEntity, relation, relationType)
        SELECT id, :assetId, 'aiApplication', :type, :uses, 'assetConsumer'
        FROM ai_application_entity WHERE id = :applicationId
        """));
    for (final JsonNode asset : assets) {
      for (final String id : referenceIds(asset.path(field), "aiApplication")) {
        batch
            .bind("assetId", asset.path("id").asText())
            .bind("type", target.type)
            .bind("uses", Relationship.USES.ordinal())
            .bind("applicationId", id)
            .add();
      }
    }
    return Arrays.stream(batch.execute()).sum();
  }

  private static List<JsonNode> rows(
      final Handle handle, final String table, final List<String> ids) {
    return handle
        .createQuery("SELECT json FROM " + table + " WHERE id IN (<ids>)")
        .bindList("ids", ids)
        .mapTo(String.class)
        .map(JsonUtils::readTree)
        .list();
  }

  public static int backfill(
      final Handle handle, final ConnectionType database, final List<String> ids) {
    final var apps = rows(handle, APP_TABLE, ids);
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
      return referenceIds(references, type);
    }
  }

  private static Set<String> referenceIds(final Iterable<JsonNode> references, final String type) {
    final Set<String> ids = new HashSet<>();
    for (final JsonNode reference : references) {
      if (type.equals(reference.path("type").asText()) && reference.path("id").isTextual()) {
        ids.add(reference.path("id").asText());
      }
    }
    return ids;
  }

  private static int insertEdges(
      final Handle handle,
      final ConnectionType database,
      final List<JsonNode> apps,
      final Target target) {
    // A formerly accepted external or undefined reference must never create a catalog edge.
    final String select =
        "INTO entity_relationship (fromId, toId, fromEntity, toEntity, relation)"
            + " SELECT :appId, id, 'aiApplication', :type, :uses FROM "
            + target.table
            + " WHERE id = :targetId";
    final var batch = handle.prepareBatch(insertIgnoringDuplicates(database, select));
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
    return Arrays.stream(batch.execute()).sum();
  }

  private static String insertIgnoringDuplicates(
      final ConnectionType database, final String select) {
    return switch (database) {
      case MYSQL -> "INSERT IGNORE " + select;
      case POSTGRES -> "INSERT " + select + " ON CONFLICT DO NOTHING";
    };
  }
}
