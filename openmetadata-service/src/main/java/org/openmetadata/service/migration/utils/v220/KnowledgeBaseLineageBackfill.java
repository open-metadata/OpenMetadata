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

package org.openmetadata.service.migration.utils.v220;

import static java.util.Map.entry;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.util.List;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.jdbi.v3.core.Handle;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.migration.utils.IdBatches;
import org.openmetadata.service.migration.utils.v212.DataProductLineageRebuild;
import org.openmetadata.service.migration.utils.v212.DomainLineageRebuild;

/**
 * Gives every knowledge base an AI application already lists its lineage edge into the application,
 * which the server now draws when an application is saved. An edge already stored between the two
 * is kept as it is, and a reference to an entity that does not exist gets none. Soft-deleted ends
 * get theirs, so a restore brings the lineage back with them.
 *
 * <p>Live writes move the domain and data product rollups by one per edge, so an edge added here
 * without being counted would take another edge's count with it when it is deleted. The rollups are
 * therefore recounted when edges were added, and only then, as the recount reads every
 * relationship. The lineage views read search, which the reindex command rebuilds.
 * ADR:2026-12-09-the-server-draws-lineage-from-an-ai-applications-knowledge-bases
 */
@Slf4j
public final class KnowledgeBaseLineageBackfill {

  public static final String STEP_NAME = "backfillKnowledgeBaseLineage";

  private static final String APPLICATION = "aiApplication";
  private static final String APPLICATION_TABLE = "ai_application_entity";
  private static final String AUTHOR = "admin";
  private static final int UPSTREAM = Relationship.UPSTREAM.ordinal();

  /** The tables of the assets a knowledge base can be. Another type gets its edge at the next save. */
  private static final Map<String, String> KNOWLEDGE_BASE_TABLES =
      Map.ofEntries(
          entry("databaseService", "dbservice_entity"),
          entry("database", "database_entity"),
          entry("databaseSchema", "database_schema_entity"),
          entry("table", "table_entity"),
          entry("storedProcedure", "stored_procedure_entity"),
          entry("query", "query_entity"),
          entry("storageService", "storage_service_entity"),
          entry("container", "storage_container_entity"),
          entry("searchService", "search_service_entity"),
          entry("searchIndex", "search_index_entity"),
          entry("messagingService", "messaging_service_entity"),
          entry("topic", "topic_entity"),
          entry("driveService", "drive_service_entity"),
          entry("directory", "directory_entity"),
          entry("file", "file_entity"),
          entry("spreadsheet", "spreadsheet_entity"),
          entry("worksheet", "worksheet_entity"),
          entry("apiService", "api_service_entity"),
          entry("apiCollection", "api_collection_entity"),
          entry("apiEndpoint", "api_endpoint_entity"),
          entry("dashboard", "dashboard_entity"),
          entry("dashboardDataModel", "dashboard_data_model_entity"),
          entry("chart", "chart_entity"),
          entry("pipeline", "pipeline_entity"),
          entry("mlmodel", "ml_model_entity"),
          entry("metric", "metric_entity"),
          entry("glossary", "glossary_entity"),
          entry("glossaryTerm", "glossary_term_entity"),
          entry("page", "knowledge_center"),
          entry("contextFile", "context_file"),
          entry("dataProduct", "data_product_entity"),
          entry("llmModel", "llm_model_entity"),
          entry("mcpServer", "mcp_server_entity"),
          entry(APPLICATION, APPLICATION_TABLE));

  private KnowledgeBaseLineageBackfill() {}

  /** Adds the missing edges, recounts the rollups they belong to and returns how many it added. */
  public static int migrate(final Handle handle, final ConnectionType database) {
    // One transaction: a retry finds stored edges and adds none, so edges kept from a run whose
    // recount failed would never be counted.
    final int added = handle.inTransaction(transaction -> addAndRecount(transaction, database));
    LOG.info("Backfilled knowledge base lineage: {} edges added", added);
    if (added > 0) {
      LOG.info(
          "Run `./bootstrap/openmetadata-ops.sh reindex --force --entities=aiApplication` so the"
              + " lineage views read the added knowledge base edges.");
    }
    return added;
  }

  private static int addAndRecount(final Handle handle, final ConnectionType database) {
    final int added =
        IdBatches.fold(
            handle, APPLICATION_TABLE, 0, (total, ids) -> total + backfill(handle, database, ids));
    if (added > 0) {
      DomainLineageRebuild.rebuild(handle.attach(CollectionDAO.class));
      DataProductLineageRebuild.rebuildAll(handle, database);
    }
    return added;
  }

  private static int backfill(
      final Handle handle, final ConnectionType database, final List<String> applicationIds) {
    int added = 0;
    for (final JsonNode application : applications(handle, applicationIds)) {
      for (final JsonNode knowledgeBase : application.path("knowledgeBases")) {
        added += addEdge(handle, database, application.path("id").asText(), knowledgeBase);
      }
    }
    return added;
  }

  private static List<JsonNode> applications(final Handle handle, final List<String> ids) {
    return handle
        .createQuery("SELECT json FROM " + APPLICATION_TABLE + " WHERE id IN (<ids>)")
        .bindList("ids", ids)
        .mapTo(String.class)
        .map(JsonUtils::readTree)
        .list();
  }

  private static int addEdge(
      final Handle handle,
      final ConnectionType database,
      final String applicationId,
      final JsonNode knowledgeBase) {
    final String id = knowledgeBase.path("id").asText();
    final String type = knowledgeBase.path("type").asText();
    final String table = KNOWLEDGE_BASE_TABLES.get(type);
    int added = 0;
    if (table == null) {
      LOG.warn(
          "Knowledge base '{}' of type '{}' gets no lineage edge to AI application {} here",
          id,
          type,
          applicationId);
    } else if (!id.equals(applicationId)) {
      added =
          handle
              .createUpdate(insertFrom(table, database))
              .bind("knowledgeBaseId", id)
              .bind("type", type)
              .bind("applicationId", applicationId)
              .bind("application", APPLICATION)
              .bind("upstream", UPSTREAM)
              .bind("json", newEdge())
              .execute();
    }
    return added;
  }

  // The primary key holds one lineage row per pair of entities, so a stored edge wins.
  private static String insertFrom(final String table, final ConnectionType database) {
    final String insert =
        "INTO entity_relationship"
            + " (fromId, toId, fromEntity, toEntity, relation, relationType, json)"
            + " SELECT id, :applicationId, :type, :application, :upstream, '', CAST(:json AS JSON)"
            + " FROM "
            + table
            + " WHERE id = :knowledgeBaseId";
    return switch (database) {
      case MYSQL -> "INSERT IGNORE " + insert;
      case POSTGRES -> "INSERT " + insert + " ON CONFLICT DO NOTHING";
    };
  }

  private static String newEdge() {
    final long now = System.currentTimeMillis();
    return JsonNodeFactory.instance
        .objectNode()
        .put("createdAt", now)
        .put("updatedAt", now)
        .put("createdBy", AUTHOR)
        .put("updatedBy", AUTHOR)
        .put("source", "KnowledgeBaseLineage")
        .toString();
  }
}
