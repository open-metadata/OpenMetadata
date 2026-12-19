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

package org.openmetadata.service.migration.utils.v212;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.statement.Update;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.migration.utils.IdBatches;

/**
 * Gives every chart a dashboard holds its Dashboard to Chart lineage edge, which the server now
 * keeps itself (ADR:2026-12-04-the-server-owns-dashboard-to-chart-lineage). A missing edge is
 * inserted. An edge the 2.1 ingestion stage drew carries the {@code DashboardLineage} source and
 * nothing else, and is moved to the server's own source so an {@code overrideLineage} run no longer
 * deletes it. Any other edge between the two keeps its details. It runs before the domain and data
 * product lineage rebuilds, so their counts include the new edges. The lineage views read search,
 * which the reindex command rebuilds.
 */
@Slf4j
public final class DashboardChartLineageBackfill {

  public static final String STEP_NAME = "backfillDashboardChartLineage";

  private static final String DASHBOARD = "dashboard";
  private static final String CHART = "chart";
  private static final String DASHBOARD_TABLE = "dashboard_entity";
  private static final String SOURCE = "source";
  private static final String STAGE_SOURCE = "DashboardLineage";
  private static final String SERVER_SOURCE = "DashboardChartLineage";
  private static final String SQL_QUERY = "sqlQuery";
  private static final String PIPELINE = "pipeline";
  private static final String COLUMNS_LINEAGE = "columnsLineage";
  private static final String CREATED_AT = "createdAt";
  private static final String UPDATED_AT = "updatedAt";
  private static final String CREATED_BY = "createdBy";
  private static final String UPDATED_BY = "updatedBy";
  private static final String AUTHOR = "admin";
  private static final int HAS = Relationship.HAS.ordinal();
  private static final int UPSTREAM = Relationship.UPSTREAM.ordinal();

  private static final String HELD =
      "SELECT fromId, toId FROM entity_relationship WHERE fromId IN (<ids>)"
          + " AND fromEntity = :dashboard AND toEntity = :chart AND relation = :has"
          + " AND deleted = FALSE";
  private static final String STORED =
      "SELECT fromId, toId, json FROM entity_relationship WHERE fromId IN (<ids>)"
          + " AND fromEntity = :dashboard AND toEntity = :chart AND relation = :upstream"
          + " AND relationType = ''";
  private static final String INSERT_MYSQL =
      "INSERT INTO entity_relationship (fromId, toId, fromEntity, toEntity, relation, relationType,"
          + " json) VALUES (:fromId, :toId, :dashboard, :chart, :upstream, '', :json)";
  private static final String INSERT_POSTGRES =
      "INSERT INTO entity_relationship (fromId, toId, fromEntity, toEntity, relation, relationType,"
          + " json) VALUES (:fromId, :toId, :dashboard, :chart, :upstream, '',"
          + " CAST(:json AS jsonb))";
  private static final String EDGE =
      " WHERE fromId = :fromId AND toId = :toId AND relation = :upstream AND relationType = ''";
  private static final String UPDATE_MYSQL = "UPDATE entity_relationship SET json = :json" + EDGE;
  private static final String UPDATE_POSTGRES =
      "UPDATE entity_relationship SET json = CAST(:json AS jsonb)" + EDGE;

  private DashboardChartLineageBackfill() {}

  public static int backfillAll(final Handle handle, final ConnectionType connectionType) {
    final int changed =
        IdBatches.fold(
            handle,
            DASHBOARD_TABLE,
            0,
            (total, batch) -> total + backfill(handle, connectionType, batch));
    LOG.info(
        "Backfilled dashboard to chart lineage: {} edges changed. Run `./bootstrap/openmetadata-ops.sh"
            + " reindex --entities=chart` so the lineage views read them.",
        changed);
    return changed;
  }

  /** Backfills the edges of the given dashboards and returns how many rows it changed. */
  public static int backfill(
      final Handle handle, final ConnectionType connectionType, final List<String> dashboardIds) {
    final Map<EdgePair, JsonNode> stored = stored(handle, dashboardIds);
    int changed = 0;
    for (final EdgePair pair : held(handle, dashboardIds)) {
      final boolean rowChanged =
          stored.containsKey(pair)
              ? adoptStageEdge(handle, connectionType, pair, stored.get(pair))
              : insertEdge(handle, connectionType, pair);
      changed += rowChanged ? 1 : 0;
    }
    return changed;
  }

  private static Set<EdgePair> held(final Handle handle, final List<String> ids) {
    final Set<EdgePair> held = new HashSet<>();
    handle
        .createQuery(HELD)
        .bindList("ids", ids)
        .bind("dashboard", DASHBOARD)
        .bind("chart", CHART)
        .bind("has", HAS)
        .map((rs, ctx) -> new EdgePair(rs.getString(1), rs.getString(2)))
        .forEach(held::add);
    return held;
  }

  private static Map<EdgePair, JsonNode> stored(final Handle handle, final List<String> ids) {
    final Map<EdgePair, JsonNode> stored = new HashMap<>();
    handle
        .createQuery(STORED)
        .bindList("ids", ids)
        .bind("dashboard", DASHBOARD)
        .bind("chart", CHART)
        .bind("upstream", UPSTREAM)
        .map(
            (rs, ctx) ->
                Map.entry(new EdgePair(rs.getString(1), rs.getString(2)), details(rs.getString(3))))
        .forEach(row -> stored.put(row.getKey(), row.getValue()));
    return stored;
  }

  private static JsonNode details(final String json) {
    return json == null ? NullNode.getInstance() : JsonUtils.readTree(json);
  }

  private static boolean insertEdge(
      final Handle handle, final ConnectionType connectionType, final EdgePair pair) {
    write(
            handle.createUpdate(
                connectionType == ConnectionType.MYSQL ? INSERT_MYSQL : INSERT_POSTGRES),
            pair,
            newEdge())
        .bind("dashboard", DASHBOARD)
        .bind("chart", CHART)
        .execute();
    return true;
  }

  private static boolean adoptStageEdge(
      final Handle handle,
      final ConnectionType connectionType,
      final EdgePair pair,
      final JsonNode stored) {
    final boolean stageEdge = isStageEdge(stored);
    if (stageEdge) {
      final ObjectNode details = ((ObjectNode) stored).deepCopy();
      details.put(SOURCE, SERVER_SOURCE);
      write(
              handle.createUpdate(
                  connectionType == ConnectionType.MYSQL ? UPDATE_MYSQL : UPDATE_POSTGRES),
              pair,
              details)
          .execute();
    }
    return stageEdge;
  }

  // The 2.1 stage wrote the source alone. An edge with a query, a pipeline or column lineage was
  // drawn by another writer and keeps its source.
  static boolean isStageEdge(final JsonNode details) {
    return details.isObject()
        && STAGE_SOURCE.equals(details.path(SOURCE).asText())
        && isUnset(details.get(SQL_QUERY))
        && isUnset(details.get(PIPELINE))
        && isUnset(details.get(COLUMNS_LINEAGE));
  }

  // JsonNode.isEmpty() is true for every scalar, so only containers and text are checked for it.
  private static boolean isUnset(final JsonNode value) {
    return value == null
        || value.isNull()
        || (value.isContainerNode() && value.isEmpty())
        || (value.isTextual() && value.asText().isEmpty());
  }

  private static ObjectNode newEdge() {
    final long now = System.currentTimeMillis();
    final ObjectNode details = JsonNodeFactory.instance.objectNode();
    details.put(CREATED_AT, now);
    details.put(UPDATED_AT, now);
    details.put(CREATED_BY, AUTHOR);
    details.put(UPDATED_BY, AUTHOR);
    details.put(SOURCE, SERVER_SOURCE);
    return details;
  }

  private static Update write(final Update update, final EdgePair pair, final ObjectNode details) {
    return update
        .bind("fromId", pair.fromId())
        .bind("toId", pair.toId())
        .bind("upstream", UPSTREAM)
        .bind("json", details.toString());
  }

  private record EdgePair(String fromId, String toId) {}
}
