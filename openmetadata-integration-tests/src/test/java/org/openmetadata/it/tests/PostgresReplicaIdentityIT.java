package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jdbi.v3.core.Jdbi;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.schema.entity.app.AppExtension;
import org.openmetadata.schema.entity.app.AppRunRecord;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.migration.utils.v2012.UniqueKeyReplicaIdentity;

/**
 * Postgres rejects UPDATE and DELETE on a table in a publication when the table has no replica
 * identity, so a database replicated with AWS DMS, Debezium or an RDS blue/green deployment needs
 * one on every table OpenMetadata writes.
 *
 * <p>ADR:2026-12-08-every-postgres-table-has-a-primary-key-or-a-replica-identity
 */
@Execution(ExecutionMode.CONCURRENT)
class PostgresReplicaIdentityIT {
  private static final String STATUS = AppExtension.ExtensionType.STATUS.toString();

  // The rule Postgres applies before an UPDATE or DELETE on a published table.
  private static final String TABLES_REJECTING_PUBLISHED_WRITES =
      """
      SELECT c.relname
      FROM pg_class c
      JOIN pg_namespace n ON n.oid = c.relnamespace
      WHERE n.nspname = current_schema()
        AND c.relkind = 'r'
        AND NOT (
          c.relreplident = 'f'
          OR (c.relreplident = 'd' AND EXISTS (
                SELECT 1 FROM pg_index i WHERE i.indrelid = c.oid AND i.indisprimary))
          OR (c.relreplident = 'i' AND EXISTS (
                SELECT 1 FROM pg_index i WHERE i.indrelid = c.oid AND i.indisreplident))
        )
      ORDER BY c.relname
      """;

  private static final List<String> TABLES_KEYED_BY_A_NULLABLE_COLUMN =
      List.of(
          "tag_usage",
          "data_quality_data_time_series",
          "query_cost_time_series",
          "test_case_resolution_status_time_series",
          "entity_usage");

  private static final String REPLICA_IDENTITY =
      """
      SELECT c.relreplident::text FROM pg_class c
      JOIN pg_namespace n ON n.oid = c.relnamespace
      WHERE n.nspname = current_schema() AND c.relname = :table AND c.relkind = 'r'
      """;
  private static final String COLUMN_IS_NOT_NULL =
      """
      SELECT a.attnotnull FROM pg_attribute a
      JOIN pg_class c ON c.oid = a.attrelid
      JOIN pg_namespace n ON n.oid = c.relnamespace
      WHERE n.nspname = current_schema() AND c.relname = :table AND a.attname = :column
      """;
  private static final String LEFTOVER_CHECKS =
      """
      SELECT COUNT(*) FROM pg_constraint k
      JOIN pg_class c ON c.oid = k.conrelid
      JOIN pg_namespace n ON n.oid = c.relnamespace
      WHERE n.nspname = current_schema() AND c.relname = :table AND k.contype = 'c'
      """;

  private Jdbi jdbi;

  @BeforeEach
  void requirePostgres() {
    assumeTrue(!"mysql".equalsIgnoreCase(System.getProperty("databaseType", "postgres")));
    jdbi = TestSuiteBootstrap.getJdbi();
  }

  @Test
  void everyTableAcceptsUpdatesAndDeletesUnderAPublication() {
    final List<String> rejecting =
        jdbi.withHandle(
            handle ->
                handle.createQuery(TABLES_REJECTING_PUBLISHED_WRITES).mapTo(String.class).list());

    assertEquals(List.of(), rejecting, "tables with neither a primary key nor a replica identity");
  }

  @Test
  void staleRunIsStoppedWhileAPublicationCoversRunStatuses() {
    final UUID appId = UUID.randomUUID();
    final String appName = "PostgresReplicaIdentityIT-" + appId;
    final String publication = "it_run_status_" + appId.toString().replace("-", "");
    final CollectionDAO.AppExtensionTimeSeries runs =
        Entity.getCollectionDAO().appExtensionTimeSeriesDao();
    jdbi.useHandle(
        handle ->
            handle.execute(
                "CREATE PUBLICATION " + publication + " FOR TABLE apps_extension_time_series"));
    try {
      runs.insert(
          JsonUtils.pojoToJson(
              new AppRunRecord()
                  .withAppId(appId)
                  .withAppName(appName)
                  .withTimestamp(1_000L)
                  .withStartTime(1_000L)
                  .withStatus(AppRunRecord.Status.RUNNING)),
          STATUS);

      runs.markStaleEntriesStoppedBefore(appName, 5_000L);

      final List<String> stored =
          runs.listAppExtensionInWindowByName(appName, 1, 0, 1_000L, 1_001L, STATUS);
      assertEquals(1, stored.size());
      assertEquals(
          AppRunRecord.Status.STOPPED,
          JsonUtils.readValue(stored.getFirst(), AppRunRecord.class).getStatus());
      runs.deleteAllByAppId(appId.toString());
    } finally {
      // Dropped before the clean-up delete, which a failing assertion may have skipped above.
      jdbi.useHandle(handle -> handle.execute("DROP PUBLICATION IF EXISTS " + publication));
      runs.deleteAllByAppId(appId.toString());
    }
  }

  @Test
  void tablesKeyedByANullableColumnUseTheirUniqueKey() {
    final Map<String, String> identities = new LinkedHashMap<>();
    TABLES_KEYED_BY_A_NULLABLE_COLUMN.forEach(table -> identities.put(table, identity(table)));

    final Map<String, String> byIndex = new LinkedHashMap<>();
    TABLES_KEYED_BY_A_NULLABLE_COLUMN.forEach(table -> byIndex.put(table, "i"));
    assertEquals(byIndex, identities);
  }

  @Test
  void aNullableKeyWithoutNullsBecomesTheIdentity() {
    final String table = scratchTable("x", "y");
    try {
      jdbi.useHandle(
          handle -> {
            UniqueKeyReplicaIdentity.apply(handle, table, List.of("b"));
            UniqueKeyReplicaIdentity.apply(handle, table, List.of("b"));
          });

      assertEquals("i", identity(table));
      assertTrue(isNotNull(table, "b"));
      assertEquals(0, leftoverChecks(table));
    } finally {
      drop(table);
    }
  }

  @Test
  void aKeyHoldingNullsKeepsTheFullRow() {
    final String table = scratchTable("x", null);
    try {
      jdbi.useHandle(handle -> UniqueKeyReplicaIdentity.apply(handle, table, List.of("b")));

      assertEquals("f", identity(table));
      assertFalse(isNotNull(table, "b"));
      assertEquals(0, leftoverChecks(table));
    } finally {
      drop(table);
    }
  }

  /** One row per value of {@code b}; created FULL in one transaction, so it always has an identity. */
  private String scratchTable(final String... keyValues) {
    final String table =
        "it_replica_identity_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    jdbi.useTransaction(
        handle -> {
          handle.execute("CREATE TABLE " + table + " (a TEXT NOT NULL, b TEXT)");
          handle.execute("CREATE UNIQUE INDEX " + table + "_key ON " + table + " (a, b)");
          handle.execute("ALTER TABLE " + table + " REPLICA IDENTITY FULL");
          final List<String> values = Arrays.asList(keyValues);
          for (int row = 0; row < values.size(); row++) {
            handle
                .createUpdate("INSERT INTO " + table + " (a, b) VALUES (:a, :b)")
                .bind("a", "row" + row)
                .bind("b", values.get(row))
                .execute();
          }
        });
    return table;
  }

  private String identity(final String table) {
    return jdbi.withHandle(
        handle ->
            handle.createQuery(REPLICA_IDENTITY).bind("table", table).mapTo(String.class).one());
  }

  private boolean isNotNull(final String table, final String column) {
    return jdbi.withHandle(
        handle ->
            handle
                .createQuery(COLUMN_IS_NOT_NULL)
                .bind("table", table)
                .bind("column", column)
                .mapTo(Boolean.class)
                .one());
  }

  private int leftoverChecks(final String table) {
    return jdbi.withHandle(
        handle ->
            handle.createQuery(LEFTOVER_CHECKS).bind("table", table).mapTo(Integer.class).one());
  }

  private void drop(final String table) {
    jdbi.useHandle(handle -> handle.execute("DROP TABLE IF EXISTS " + table));
  }
}
