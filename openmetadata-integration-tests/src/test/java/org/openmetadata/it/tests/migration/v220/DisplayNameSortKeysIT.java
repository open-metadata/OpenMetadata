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

package org.openmetadata.it.tests.migration.v220;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import org.jdbi.v3.core.Handle;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.util.ScratchDatabase;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.migration.utils.v220.DisplayNameSortKeys;

/**
 * Adds the display-name sort key to every listed table, carries on from a run interrupted between
 * the column and its index (MySQL) or mid CONCURRENTLY build (PostgreSQL), and does nothing on a
 * second run. The key is the label lower-cased, falling back to the name when the display name is
 * blank. ADR:2026-12-10-name-sorted-entity-lists-page-on-a-database-sort-key
 */
@Execution(ExecutionMode.SAME_THREAD)
class DisplayNameSortKeysIT {
  private static final String PROBE_TABLE = "table_entity";

  @Test
  void addsTheKeyOnceAndFinishesAnInterruptedRunOnMysql() {
    assumeTrue(ScratchDatabase.dialect() == ConnectionType.MYSQL, "MySQL only");
    ScratchDatabase.withDatabase(
        handle -> {
          DisplayNameSortKeys.TABLES.forEach(
              table ->
                  handle.execute(
                      "CREATE TABLE "
                          + table
                          + " (id VARCHAR(36) NOT NULL PRIMARY KEY, json JSON NOT NULL)"));
          handle.execute(
              "INSERT INTO table_entity (id, json) VALUES "
                  + "('1', '{\"name\": \"Zeta\", \"displayName\": \"\"}'), "
                  + "('2', '{\"name\": \"b\", \"displayName\": \"Alpha Report\"}')");
          // An interrupted run: the column exists, its index does not.
          handle.execute(
              "ALTER TABLE table_entity ADD COLUMN displayNameSort VARCHAR(256) GENERATED ALWAYS AS "
                  + "(LOWER(LEFT(COALESCE(NULLIF(TRIM(json_unquote(json_extract(`json`, '$.displayName'))), ''), "
                  + "json_unquote(json_extract(`json`, '$.name'))), 256))) VIRTUAL");

          DisplayNameSortKeys.addOnMysql(handle);
          DisplayNameSortKeys.addOnMysql(handle);

          DisplayNameSortKeys.TABLES.forEach(
              table ->
                  assertEquals(
                      "displayNameSort,id", mysqlIndexColumns(handle, table), table + " index"));
          assertEquals(
              "alpha report,zeta",
              handle
                  .createQuery(
                      "SELECT GROUP_CONCAT(displayNameSort ORDER BY displayNameSort) FROM "
                          + PROBE_TABLE)
                  .mapTo(String.class)
                  .one());
        });
  }

  @Test
  void addsTheIndexOnceAndRebuildsAnInvalidOneOnPostgres() {
    assumeTrue(ScratchDatabase.dialect() == ConnectionType.POSTGRES, "PostgreSQL only");
    ScratchDatabase.withDatabase(
        handle -> {
          DisplayNameSortKeys.TABLES.forEach(
              table ->
                  handle.execute(
                      "CREATE TABLE "
                          + table
                          + " (id VARCHAR(36) NOT NULL PRIMARY KEY, json JSONB NOT NULL)"));

          DisplayNameSortKeys.addOnPostgres(handle);
          DisplayNameSortKeys.addOnPostgres(handle);
          DisplayNameSortKeys.TABLES.forEach(
              table -> assertTrue(isValid(handle, table), table + " index"));

          // What an interrupted CONCURRENTLY build leaves behind.
          String probeIndex = DisplayNameSortKeys.indexName(PROBE_TABLE);
          handle.execute(
              "UPDATE pg_index SET indisvalid = false WHERE indexrelid = '"
                  + probeIndex
                  + "'::regclass");
          DisplayNameSortKeys.addOnPostgres(handle);

          assertTrue(isValid(handle, PROBE_TABLE));
        });
  }

  private static String mysqlIndexColumns(Handle handle, String table) {
    return handle
        .createQuery(
            """
            SELECT GROUP_CONCAT(column_name ORDER BY seq_in_index)
            FROM information_schema.statistics
            WHERE table_schema = DATABASE() AND table_name = :table AND index_name = :index
            """)
        .bind("table", table)
        .bind("index", DisplayNameSortKeys.indexName(table))
        .mapTo(String.class)
        .one();
  }

  private static boolean isValid(Handle handle, String table) {
    return handle
        .createQuery(
            "SELECT i.indisvalid FROM pg_index i JOIN pg_class c ON c.oid = i.indexrelid "
                + "WHERE c.relname = :index")
        .bind("index", DisplayNameSortKeys.indexName(table))
        .mapTo(Boolean.class)
        .one();
  }
}
