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
 * The assets a page of lineage rows names, with the name each has now. An asset of a type this step
 * has no table for is taken to exist, with an unknown name.
 */
record LineageAssets(Map<String, String> namesById, Set<String> unknownTypes) {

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

  static LineageAssets of(final List<Row> rows, final Handle handle, final JsonText json) {
    final Map<String, Set<String>> idsByType =
        rows.stream()
            .flatMap(LineageAssets::namedBy)
            .filter(asset -> !asset.id().isEmpty())
            .collect(groupingBy(Asset::type, mapping(Asset::id, toSet())));
    final Map<String, String> names = new HashMap<>();
    final Set<String> unknownTypes = new HashSet<>();
    idsByType.forEach(
        (type, ids) -> {
          final String table = ASSET_TABLES.get(type);
          if (table == null) {
            unknownTypes.add(type);
          } else {
            names.putAll(names(handle, json, table, ids));
          }
        });
    return new LineageAssets(names, unknownTypes);
  }

  boolean has(final String type, final String id) {
    return unknownTypes.contains(type) || namesById.containsKey(id);
  }

  String nameOf(final String id) {
    return namesById.get(id);
  }

  private record Asset(String type, String id) {}

  private static Stream<Asset> namedBy(final Row row) {
    return Stream.of(
        new Asset(row.fromType(), row.fromId()),
        new Asset(row.toType(), row.toId()),
        new Asset(row.pipeline().path("type").asText(), row.pipeline().path("id").asText()));
  }

  // The primary key of each asset table.
  private static Map<String, String> names(
      final Handle handle, final JsonText json, final String table, final Set<String> ids) {
    final Map<String, String> names = new HashMap<>();
    handle
        .createQuery(
            "SELECT id, %s FROM %s WHERE id IN (<ids>)"
                .formatted(json.at("fullyQualifiedName"), table))
        .bindList("ids", new ArrayList<>(ids))
        .map((rs, ctx) -> new String[] {rs.getString(1), rs.getString(2)})
        .forEach(asset -> names.put(asset[0], asset[1]));
    return names;
  }
}
