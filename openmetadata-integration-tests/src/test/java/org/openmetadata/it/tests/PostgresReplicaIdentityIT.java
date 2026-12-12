package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.List;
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
}
