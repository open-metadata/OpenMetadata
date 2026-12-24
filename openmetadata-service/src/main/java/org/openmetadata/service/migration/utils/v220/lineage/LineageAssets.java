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

package org.openmetadata.service.migration.utils.v220.lineage;

import static java.util.stream.Collectors.groupingBy;
import static java.util.stream.Collectors.mapping;
import static java.util.stream.Collectors.toSet;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.jdbi.v3.core.Handle;
import org.openmetadata.service.migration.utils.v220.lineage.LineageRows.Row;

/**
 * The assets a page names, as each is now. An asset of a type this step has no table for is taken to
 * exist, and is called by its id.
 */
record LineageAssets(Map<String, Asset> byId, Set<String> unknownTypes) {
  /** Where each type of asset that can have lineage is stored. */
  private static final Map<String, String> ASSET_TABLES =
      Map.ofEntries(
          Map.entry("table", "table_entity"),
          Map.entry("storedProcedure", "stored_procedure_entity"),
          Map.entry("database", "database_entity"),
          Map.entry("databaseSchema", "database_schema_entity"),
          Map.entry("metric", "metric_entity"),
          Map.entry("dashboard", "dashboard_entity"),
          Map.entry("dashboardDataModel", "dashboard_data_model_entity"),
          Map.entry("chart", "chart_entity"),
          Map.entry("pipeline", "pipeline_entity"),
          Map.entry("topic", "topic_entity"),
          Map.entry("searchIndex", "search_index_entity"),
          Map.entry("apiCollection", "api_collection_entity"),
          Map.entry("apiEndpoint", "api_endpoint_entity"),
          Map.entry("mlmodel", "ml_model_entity"),
          Map.entry("container", "storage_container_entity"),
          Map.entry("query", "query_entity"),
          Map.entry("directory", "directory_entity"),
          Map.entry("file", "file_entity"),
          Map.entry("spreadsheet", "spreadsheet_entity"),
          Map.entry("worksheet", "worksheet_entity"),
          Map.entry("domain", "domain_entity"),
          Map.entry("dataProduct", "data_product_entity"),
          Map.entry("databaseService", "dbservice_entity"),
          Map.entry("messagingService", "messaging_service_entity"),
          Map.entry("dashboardService", "dashboard_service_entity"),
          Map.entry("pipelineService", "pipeline_service_entity"),
          Map.entry("storageService", "storage_service_entity"),
          Map.entry("mlmodelService", "mlmodel_service_entity"),
          Map.entry("metadataService", "metadata_service_entity"),
          Map.entry("searchService", "search_service_entity"),
          Map.entry("securityService", "security_service_entity"),
          Map.entry("apiService", "api_service_entity"),
          Map.entry("driveService", "drive_service_entity"));

  record Asset(String id, String type, String fqn, boolean deleted) {}

  private record Named(String type, String id) {}

  static LineageAssets of(final List<Row> rows, final Handle handle, final JsonText json) {
    final Map<String, Set<String>> idsByType =
        rows.stream()
            .flatMap(LineageAssets::namedBy)
            .filter(asset -> !asset.id().isEmpty())
            .collect(groupingBy(Named::type, mapping(Named::id, toSet())));
    return of(idsByType, handle, json);
  }

  static LineageAssets of(
      final Map<String, Set<String>> idsByType, final Handle handle, final JsonText json) {
    final Map<String, Asset> assets = new HashMap<>();
    final Set<String> unknownTypes = new HashSet<>();
    idsByType.forEach(
        (type, ids) -> {
          if (ASSET_TABLES.containsKey(type)) {
            read(handle, json, type, ids).forEach(asset -> assets.put(asset.id(), asset));
          } else {
            unknownTypes.add(type);
            ids.forEach(id -> assets.put(id, new Asset(id, type, id, false)));
          }
        });
    return new LineageAssets(assets, unknownTypes);
  }

  boolean has(final String id) {
    return byId.containsKey(id);
  }

  /** Null for an asset whose name this step cannot know. */
  String nameOf(final String id) {
    final Asset asset = byId.get(id);
    return asset == null || unknownTypes.contains(asset.type()) ? null : asset.fqn();
  }

  private static Stream<Named> namedBy(final Row row) {
    return Stream.of(
        new Named(row.fromType(), row.fromId()),
        new Named(row.toType(), row.toId()),
        new Named(row.pipeline().path("type").asText(), row.pipeline().path("id").asText()));
  }

  // The primary key of each asset table.
  private static List<Asset> read(
      final Handle handle, final JsonText json, final String type, final Set<String> ids) {
    return handle
        .createQuery(
            "SELECT id, %s, %s FROM %s WHERE id IN (<ids>)"
                .formatted(
                    json.at("fullyQualifiedName"), json.at("deleted"), ASSET_TABLES.get(type)))
        .bindList("ids", new ArrayList<>(ids))
        .map(
            (rs, ctx) ->
                new Asset(
                    rs.getString(1), type, rs.getString(2), Boolean.parseBoolean(rs.getString(3))))
        .list();
  }
}
