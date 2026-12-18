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

package org.openmetadata.service.migration.utils.v2012;

import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.statement.UnableToExecuteStatementException;

/**
 * Makes a table's unique key its Postgres replica identity where 2.0.11 fell back to the full row
 * only because a key column was nullable. Under logical replication the full row is logged for
 * every update and delete. The listed columns are always written, so they become NOT NULL: a CHECK
 * added NOT VALID is validated in its own statement, under a lock that lets reads and writes
 * through, and SET NOT NULL then relies on it instead of scanning again. A table whose key column
 * holds NULLs keeps the full row. Each statement checks first, so a rerun carries on where an
 * interrupted one stopped (ADR:2026-10-22-guarded-index-ddl-runs-from-a-java-data-migration,
 * ADR:2026-12-08-every-postgres-table-has-a-primary-key-or-a-replica-identity).
 */
@Slf4j
public final class UniqueKeyReplicaIdentity {

  public static final String STEP_NAME = "useUniqueKeysAsReplicaIdentity";

  private record NullableKey(String table, List<String> columns) {}

  private static final List<NullableKey> NULLABLE_KEYS =
      List.of(
          new NullableKey("tag_usage", List.of("tagfqnhash", "targetfqnhash")),
          new NullableKey("data_quality_data_time_series", List.of("entityfqnhash")),
          new NullableKey("query_cost_time_series", List.of("entityfqnhash")),
          new NullableKey("test_case_resolution_status_time_series", List.of("entityfqnhash")),
          new NullableKey("entity_usage", List.of("usagedate")));

  private static final String CHECK_NAME = "replica_identity_not_null";
  private static final String CHECK_VIOLATION = "23514";

  private static final String IS_CANDIDATE =
      """
      SELECT COUNT(*) FROM pg_class c
      JOIN pg_namespace n ON n.oid = c.relnamespace
      WHERE n.nspname = current_schema() AND c.relname = :table AND c.relkind = 'r'
        AND c.relreplident IN ('d', 'f')
        AND pg_has_role(c.relowner, 'USAGE')
        AND NOT EXISTS (
          SELECT 1 FROM pg_constraint k WHERE k.conrelid = c.oid AND k.contype = 'p')
      """;
  private static final String CHECK_EXISTS =
      """
      SELECT COUNT(*) FROM pg_constraint k
      JOIN pg_class c ON c.oid = k.conrelid
      JOIN pg_namespace n ON n.oid = c.relnamespace
      WHERE n.nspname = current_schema() AND c.relname = :table AND k.conname = :check
      """;
  // The rule 2.0.11 applied: unique, immediate, valid, not partial, no expression, NOT NULL
  // columns.
  private static final String IDENTITY_INDEX =
      """
      SELECT ic.relname FROM pg_index i
      JOIN pg_class ic ON ic.oid = i.indexrelid
      JOIN pg_class c ON c.oid = i.indrelid
      JOIN pg_namespace n ON n.oid = c.relnamespace
      WHERE n.nspname = current_schema() AND c.relname = :table
        AND i.indisunique AND i.indimmediate AND i.indisvalid
        AND i.indpred IS NULL AND i.indexprs IS NULL
        AND NOT EXISTS (
          SELECT 1 FROM pg_attribute a
          WHERE a.attrelid = c.oid AND a.attnum = ANY (i.indkey) AND NOT a.attnotnull)
      ORDER BY i.indnatts, ic.relname
      LIMIT 1
      """;

  private UniqueKeyReplicaIdentity() {}

  public static void applyOnPostgres(final Handle handle) {
    NULLABLE_KEYS.forEach(key -> apply(handle, key.table(), key.columns()));
  }

  /** Public so integration tests can run it on tables of their own. */
  public static void apply(final Handle handle, final String table, final List<String> columns) {
    if (count(handle, IS_CANDIDATE, table) == 0) {
      return;
    }
    if (!checkExists(handle, table)) {
      handle.execute(
          alterTable(table)
              + " ADD CONSTRAINT "
              + CHECK_NAME
              + " CHECK ("
              + join(columns, "%s IS NOT NULL", " AND ")
              + ") NOT VALID");
    }
    if (!validate(handle, table, columns)) {
      return;
    }
    handle.execute(alterTable(table) + " " + join(columns, "ALTER COLUMN %s SET NOT NULL", ", "));
    final Optional<String> index =
        handle.createQuery(IDENTITY_INDEX).bind("table", table).mapTo(String.class).findOne();
    if (index.isEmpty()) {
      handle.execute(alterTable(table) + " DROP CONSTRAINT " + CHECK_NAME);
      LOG.warn("Kept REPLICA IDENTITY FULL on {}: it has no unique key on NOT NULL columns", table);
      return;
    }
    handle.execute(
        alterTable(table)
            + " DROP CONSTRAINT "
            + CHECK_NAME
            + ", REPLICA IDENTITY USING INDEX "
            + quote(index.get()));
  }

  private static boolean validate(
      final Handle handle, final String table, final List<String> columns) {
    try {
      handle.execute(alterTable(table) + " VALIDATE CONSTRAINT " + CHECK_NAME);
      return true;
    } catch (UnableToExecuteStatementException e) {
      if (!(e.getCause() instanceof SQLException sql)
          || !CHECK_VIOLATION.equals(sql.getSQLState())) {
        throw e;
      }
      handle.execute(alterTable(table) + " DROP CONSTRAINT " + CHECK_NAME);
      LOG.warn(
          "Kept REPLICA IDENTITY FULL on {}: {} holds NULL values, so its unique key cannot be the"
              + " identity. Logical replication logs the whole old row of each update and delete.",
          table,
          columns);
      return false;
    }
  }

  private static boolean checkExists(final Handle handle, final String table) {
    return handle
            .createQuery(CHECK_EXISTS)
            .bind("table", table)
            .bind("check", CHECK_NAME)
            .mapTo(Integer.class)
            .one()
        > 0;
  }

  private static int count(final Handle handle, final String sql, final String table) {
    return handle.createQuery(sql).bind("table", table).mapTo(Integer.class).one();
  }

  private static String alterTable(final String table) {
    return "ALTER TABLE " + quote(table);
  }

  private static String join(final List<String> columns, final String format, final String glue) {
    return columns.stream()
        .map(column -> String.format(format, quote(column)))
        .collect(Collectors.joining(glue));
  }

  private static String quote(final String identifier) {
    return "\"" + identifier.replace("\"", "\"\"") + "\"";
  }
}
