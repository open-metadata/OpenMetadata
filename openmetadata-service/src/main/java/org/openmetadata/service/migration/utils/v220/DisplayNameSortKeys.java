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

import java.util.List;
import java.util.Optional;
import org.jdbi.v3.core.Handle;

/**
 * The display-name sort key of the entity lists that page by the label shown
 * (ADR:2026-12-10-name-sorted-entity-lists-page-on-a-database-sort-key): the display name, or the
 * name when it is blank, lower-cased and cut to 256 characters. MySQL keeps it in the virtual column
 * {@code displayNameSort} indexed with {@code id}; PostgreSQL indexes the expression, which {@code
 * EntityDAO} repeats verbatim.
 *
 * <p>Built here rather than in schemaChanges.sql, per
 * ADR:2026-10-22-guarded-index-ddl-runs-from-a-java-data-migration: each column and index is checked
 * before it is added, so a rerun carries on from wherever an interrupted one stopped, and an
 * interrupted PostgreSQL CONCURRENTLY build leaves an INVALID index that is dropped and built again.
 * The expressions are copied, not shared, so later code cannot change what this step builds.
 */
public final class DisplayNameSortKeys {

  public static final String STEP_NAME = "addDisplayNameSortKeys";

  public static final List<String> TABLES =
      List.of(
          "database_entity",
          "database_schema_entity",
          "table_entity",
          "stored_procedure_entity",
          "topic_entity",
          "dashboard_entity",
          "dashboard_data_model_entity",
          "pipeline_entity",
          "ml_model_entity",
          "storage_container_entity",
          "search_index_entity",
          "api_collection_entity",
          "api_endpoint_entity",
          "directory_entity",
          "file_entity",
          "spreadsheet_entity");

  private static final String COLUMN = "displayNameSort";

  private static final String MYSQL_COLUMN_EXISTS =
      """
      SELECT COUNT(*) FROM information_schema.columns
      WHERE table_schema = DATABASE() AND table_name = :table AND column_name = :column
      """;

  private static final String MYSQL_INDEX_EXISTS =
      """
      SELECT COUNT(*) FROM information_schema.statistics
      WHERE table_schema = DATABASE() AND table_name = :table AND index_name = :index
      """;

  private static final String MYSQL_ADD_COLUMN =
      "ALTER TABLE %s ADD COLUMN displayNameSort VARCHAR(256) GENERATED ALWAYS AS "
          + "(LOWER(LEFT(COALESCE(NULLIF(TRIM(json_unquote(json_extract(`json`, '$.displayName'))), ''), "
          + "json_unquote(json_extract(`json`, '$.name'))), 256))) VIRTUAL";

  private static final String MYSQL_ADD_INDEX = "ALTER TABLE %s ADD INDEX %s (displayNameSort, id)";

  private static final String POSTGRES_INDEX_IS_VALID =
      """
      SELECT i.indisvalid FROM pg_index i
      JOIN pg_class c ON c.oid = i.indexrelid
      JOIN pg_namespace n ON n.oid = c.relnamespace
      WHERE n.nspname = current_schema() AND c.relname = :name
      """;

  private static final String POSTGRES_CREATE_INDEX =
      "CREATE INDEX CONCURRENTLY IF NOT EXISTS %s ON %s "
          + "((LOWER(LEFT(COALESCE(NULLIF(TRIM(json ->> 'displayName'), ''), json ->> 'name'), 256))), id)";

  private DisplayNameSortKeys() {}

  public static String indexName(final String table) {
    return "idx_" + table + "_display_name_sort";
  }

  public static void addOnMysql(final Handle handle) {
    TABLES.forEach(table -> addMysqlKey(handle, table));
  }

  public static void addOnPostgres(final Handle handle) {
    TABLES.forEach(table -> addPostgresIndex(handle, table));
  }

  private static void addMysqlKey(final Handle handle, final String table) {
    if (!mysqlColumnExists(handle, table)) {
      handle.execute(String.format(MYSQL_ADD_COLUMN, table));
    }
    if (!mysqlIndexExists(handle, table)) {
      handle.execute(String.format(MYSQL_ADD_INDEX, table, indexName(table)));
    }
  }

  private static boolean mysqlColumnExists(final Handle handle, final String table) {
    return handle
            .createQuery(MYSQL_COLUMN_EXISTS)
            .bind("table", table)
            .bind("column", COLUMN)
            .mapTo(Integer.class)
            .one()
        > 0;
  }

  private static boolean mysqlIndexExists(final Handle handle, final String table) {
    return handle
            .createQuery(MYSQL_INDEX_EXISTS)
            .bind("table", table)
            .bind("index", indexName(table))
            .mapTo(Integer.class)
            .one()
        > 0;
  }

  private static void addPostgresIndex(final Handle handle, final String table) {
    final String index = indexName(table);
    final Optional<Boolean> validity =
        handle
            .createQuery(POSTGRES_INDEX_IS_VALID)
            .bind("name", index)
            .mapTo(Boolean.class)
            .findOne();
    final boolean isValid = validity.orElse(false);
    if (validity.isPresent() && !isValid) {
      handle.execute("DROP INDEX CONCURRENTLY IF EXISTS " + index);
    }
    if (!isValid) {
      handle.execute(String.format(POSTGRES_CREATE_INDEX, index, table));
    }
  }
}
