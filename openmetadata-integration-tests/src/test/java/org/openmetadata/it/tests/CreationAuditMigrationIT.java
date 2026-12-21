package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.Jdbi;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.TableTestFactory;
import org.openmetadata.it.util.ScratchDatabase;
import org.openmetadata.it.util.ScratchTables;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.sdk.fluent.DatabaseSchemas;
import org.openmetadata.sdk.fluent.Databases;
import org.openmetadata.service.jdbi3.MigrationDAO;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.migration.utils.DataMigrationStep;
import org.openmetadata.service.migration.utils.v210.CreationAuditMigration;

/**
 * Exercises the 2.1.0 creation-audit backfill in both dialects.
 *
 * <p>Rows created before 2.1.0 have no {@code createdAt}/{@code createdBy}. These tests recreate
 * that state by stripping the fields from the stored JSON, then assert the migration recovers the
 * values from version history and falls back to the entity's own timestamps when no history exists.
 *
 * <p>The backfill rewrites every row of the audited tables that is missing createdAt, so it runs on
 * a scratch database holding the server's definition of those tables and entity_extension. Each
 * test creates its table through the API and copies its stored row and versions in.
 */
@ExtendWith(TestNamespaceExtension.class)
class CreationAuditMigrationIT {

  private static final String TABLE_ENTITY = "table_entity";
  private static final String ENTITY_EXTENSION = "entity_extension";

  // The step walks each of these tables, so the scratch database must hold all of them.
  private static final String[] MIGRATION_TABLES = {
    TABLE_ENTITY,
    ENTITY_EXTENSION,
    "database_entity",
    "database_schema_entity",
    "dashboard_entity",
    "chart_entity",
    "dashboard_data_model_entity",
    "pipeline_entity",
    "topic_entity",
    "ml_model_entity",
    "storage_container_entity",
    "metric_entity",
    "query_entity",
    "user_entity",
    "team_entity",
    "role_entity"
  };

  @Test
  void backfillRecoversCreationAuditFromOldestVersion(TestNamespace ns) throws Exception {
    Table table = createTableWithVersionHistory(ns, "creation-audit-history");

    withCopyOf(
        table.getId(),
        handle -> {
          long expectedCreatedAt = oldestVersionUpdatedAt(handle, table.getId());
          String expectedCreatedBy = oldestVersionUpdatedBy(handle, table.getId());

          stripCreationAudit(handle, table.getId());
          assertNull(
              readCreatedAt(handle, table.getId()),
              "precondition: createdAt removed from stored row");

          runBackfill(handle);

          assertEquals(
              expectedCreatedAt,
              readCreatedAt(handle, table.getId()),
              "createdAt should come from the oldest stored version");
          assertEquals(
              expectedCreatedBy,
              readCreatedBy(handle, table.getId()),
              "createdBy should come from the oldest stored version");
        });
  }

  @Test
  void backfillFallsBackToCurrentStateWhenVersionHistoryIsMissing(TestNamespace ns)
      throws Exception {
    Table table = createTableWithVersionHistory(ns, "creation-audit-nohistory");

    withCopyOf(
        table.getId(),
        handle -> {
          long currentUpdatedAt = readUpdatedAt(handle, table.getId());
          String currentUpdatedBy = readUpdatedBy(handle, table.getId());

          deleteVersionHistory(handle, table.getId());
          stripCreationAudit(handle, table.getId());

          runBackfill(handle);

          assertEquals(
              currentUpdatedAt,
              readCreatedAt(handle, table.getId()),
              "createdAt should fall back to the entity's own updatedAt");
          assertEquals(
              currentUpdatedBy,
              readCreatedBy(handle, table.getId()),
              "createdBy should fall back to the entity's own updatedBy");
        });
  }

  @Test
  void backfillIsIdempotentAndLeavesExistingValuesAlone(TestNamespace ns) throws Exception {
    Table table = createTableWithVersionHistory(ns, "creation-audit-idempotent");

    withCopyOf(
        table.getId(),
        handle -> {
          Long createdAtAfterCreate = readCreatedAt(handle, table.getId());
          assertNotNull(createdAtAfterCreate, "a newly created table is already stamped");

          runBackfill(handle);
          runBackfill(handle);

          assertEquals(
              createdAtAfterCreate,
              readCreatedAt(handle, table.getId()),
              "re-running the backfill must not move an already-populated createdAt");
        });
  }

  /** The id cursor reads every row, deleted or not, so a soft-deleted table is backfilled too. */
  @Test
  void backfillReachesSoftDeletedEntities(TestNamespace ns) throws Exception {
    Table table = createTableWithVersionHistory(ns, "creation-audit-deleted");
    SdkClients.adminClient().tables().delete(table.getId().toString());

    withCopyOf(
        table.getId(),
        handle -> {
          long expectedCreatedAt = oldestVersionUpdatedAt(handle, table.getId());

          stripCreationAudit(handle, table.getId());
          runBackfill(handle);

          assertEquals(
              expectedCreatedAt,
              readCreatedAt(handle, table.getId()),
              "a soft-deleted table must still get createdAt from its oldest version");
        });
  }

  /**
   * The suite's bootstrap ran the real migration workflow, so this step already recorded its
   * marker. A later re-run of 2.1.0, which any change to a v210 helper triggers, must skip it.
   */
  @Test
  void upgradeRecordedTheBackfillSoAReRunSkipsIt() {
    MigrationDAO migrationDAO = jdbi().onDemand(MigrationDAO.class);
    AtomicInteger runs = new AtomicInteger();

    DataMigrationStep.runOnce(
        migrationDAO, "2.1.0", CreationAuditMigration.STEP_NAME, runs::incrementAndGet);

    assertEquals(
        0,
        runs.get(),
        "the upgrade already ran the backfill, so a re-run must not scan the tables again");
  }

  /** Runs {@code body} on a scratch database holding copies of this table's row and versions. */
  private void withCopyOf(UUID id, Consumer<Handle> body) {
    ScratchDatabase.withDatabase(
        handle -> {
          ScratchTables.create(handle, MIGRATION_TABLES);
          ScratchTables.copyRows(handle, TABLE_ENTITY, "id", List.of(id.toString()));
          ScratchTables.copyRows(handle, ENTITY_EXTENSION, "id", List.of(id.toString()));
          body.accept(handle);
        });
  }

  private void runBackfill(Handle handle) {
    CreationAuditMigration.backfillCreationAudit(handle, dialect());
  }

  /** Two updates leave versions 0.1 and 0.2 in entity_extension. */
  private Table createTableWithVersionHistory(TestNamespace ns, String prefix) throws Exception {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    Database database =
        Databases.create()
            .name(ns.prefix(prefix + "-db"))
            .in(service.getFullyQualifiedName())
            .execute();
    DatabaseSchema schema =
        DatabaseSchemas.create()
            .name(ns.prefix(prefix + "-schema"))
            .in(database.getFullyQualifiedName())
            .execute();
    Table table = TableTestFactory.createSimple(ns, schema.getFullyQualifiedName());

    table.setDescription("first revision");
    table = SdkClients.adminClient().tables().update(table.getId().toString(), table);
    table.setDescription("second revision");
    return SdkClients.adminClient().tables().update(table.getId().toString(), table);
  }

  private void stripCreationAudit(Handle handle, UUID id) {
    String sql =
        dialect() == ConnectionType.MYSQL
            ? "UPDATE table_entity SET json = JSON_REMOVE(json, '$.createdAt', '$.createdBy') WHERE id = :id"
            : "UPDATE table_entity SET json = (json - 'createdAt') - 'createdBy' WHERE id = :id";
    handle.createUpdate(sql).bind("id", id.toString()).execute();
  }

  private void deleteVersionHistory(Handle handle, UUID id) {
    handle
        .createUpdate(
            "DELETE FROM entity_extension WHERE id = :id AND extension LIKE 'table.version.%'")
        .bind("id", id.toString())
        .execute();
  }

  private long oldestVersionUpdatedAt(Handle handle, UUID id) {
    return Long.parseLong(oldestVersionField(handle, id, "updatedAt"));
  }

  private String oldestVersionUpdatedBy(Handle handle, UUID id) {
    return oldestVersionField(handle, id, "updatedBy");
  }

  private String oldestVersionField(Handle handle, UUID id, String field) {
    return handle
        .createQuery(oldestVersionQuery(field))
        .bind("id", id.toString())
        .mapTo(String.class)
        .one();
  }

  private String oldestVersionQuery(String field) {
    String order =
        dialect() == ConnectionType.MYSQL
            ? "CAST(JSON_UNQUOTE(JSON_EXTRACT(json, '$.updatedAt')) AS UNSIGNED)"
            : "(json ->> 'updatedAt')::bigint";
    String projection =
        dialect() == ConnectionType.MYSQL
            ? "JSON_UNQUOTE(JSON_EXTRACT(json, '$." + field + "'))"
            : "json ->> '" + field + "'";
    return "SELECT "
        + projection
        + " FROM entity_extension WHERE id = :id AND extension LIKE 'table.version.%'"
        + " ORDER BY "
        + order
        + " ASC LIMIT 1";
  }

  private Long readCreatedAt(Handle handle, UUID id) {
    String raw = readJsonField(handle, id, "createdAt");
    return raw == null ? null : Long.valueOf(raw);
  }

  private String readCreatedBy(Handle handle, UUID id) {
    return readJsonField(handle, id, "createdBy");
  }

  private long readUpdatedAt(Handle handle, UUID id) {
    return Long.parseLong(readJsonField(handle, id, "updatedAt"));
  }

  private String readUpdatedBy(Handle handle, UUID id) {
    return readJsonField(handle, id, "updatedBy");
  }

  /** Every field is read as text so one accessor works for both dialects and for absent keys. */
  private String readJsonField(Handle handle, UUID id, String field) {
    String projection =
        dialect() == ConnectionType.MYSQL
            ? "JSON_UNQUOTE(JSON_EXTRACT(json, '$." + field + "'))"
            : "json ->> '" + field + "'";
    String sql = "SELECT " + projection + " FROM " + TABLE_ENTITY + " WHERE id = :id";
    return handle
        .createQuery(sql)
        .bind("id", id.toString())
        .mapTo(String.class)
        .findOne()
        .orElse(null);
  }

  private Jdbi jdbi() {
    return TestSuiteBootstrap.getJdbi();
  }

  private ConnectionType dialect() {
    return "mysql".equalsIgnoreCase(System.getProperty("databaseType", "postgres"))
        ? ConnectionType.MYSQL
        : ConnectionType.POSTGRES;
  }
}
