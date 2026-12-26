package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.core.statement.PreparedBatch;
import org.jdbi.v3.core.statement.SqlLogger;
import org.jdbi.v3.core.statement.SqlStatements;
import org.jdbi.v3.core.statement.StatementContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.TableTestFactory;
import org.openmetadata.it.util.ScratchDatabase;
import org.openmetadata.it.util.ScratchTables;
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
import org.openmetadata.service.migration.utils.v210.LifeCycleCreatedSentinelMigration;

/**
 * Exercises the 2.1.0 repair that removes the placeholder {@code lifeCycle.created} earlier
 * ingestion runs stored when a source reported no creation time.
 *
 * <p>The repair rewrites every table_entity row with a negative lifeCycle.created, so it runs on a
 * scratch database holding the server's definition of table_entity. Each test creates its table
 * through the API, copies the stored row in and gives it the old life cycle there.
 */
@ExtendWith(TestNamespaceExtension.class)
class LifeCycleCreatedSentinelMigrationIT {

  // What LifeCycleQueryMixin stored for datetime.min: epoch milliseconds for 0001-01-01T00:00Z.
  private static final String TABLE_ENTITY = "table_entity";
  private static final long PLACEHOLDER_CREATED = -62135596800000L;
  private static final long REAL_CREATED = 1609459200000L;

  @Test
  void repairRemovesPlaceholderCreatedTime(TestNamespace ns) throws Exception {
    Table table = createTable(ns, "lifecycle-placeholder");

    withCopyOf(
        table,
        handle -> {
          storeCreatedTimestamp(handle, table.getId(), PLACEHOLDER_CREATED);

          runRepair(handle);

          assertNull(
              readCreatedTimestamp(handle, table.getId()),
              "the placeholder created time should be removed");
        });
  }

  @Test
  void repairKeepsRealCreatedTimeAndIsIdempotent(TestNamespace ns) throws Exception {
    Table table = createTable(ns, "lifecycle-real");

    withCopyOf(
        table,
        handle -> {
          storeCreatedTimestamp(handle, table.getId(), REAL_CREATED);

          runRepair(handle);
          runRepair(handle);

          assertEquals(
              REAL_CREATED,
              readCreatedTimestamp(handle, table.getId()),
              "a real created time must survive the repair, however often it runs");
        });
  }

  @Test
  void repairUpdatesAtMost500TablesPerStatement(TestNamespace ns) throws Exception {
    Table table = createTable(ns, "lifecycle-batches");

    withCopyOf(
        table,
        handle -> {
          storeCreatedTimestamp(handle, table.getId(), PLACEHOLDER_CREATED);
          copyStoredRow(handle, table.getId(), 1000);
          List<String> updates = recordTableUpdates(handle);

          runRepair(handle);

          assertEquals(3, updates.size(), "1001 tables take three statements of at most 500 ids");
          assertEquals(0, countWithCreated(handle), "no table keeps the placeholder");
        });
  }

  /**
   * The suite's bootstrap ran the real migration workflow, so this step already recorded its
   * marker. A later re-run of 2.1.0, which any change to a v210 helper triggers, must skip it.
   */
  @Test
  void upgradeRecordedTheRepairSoAReRunSkipsIt() {
    MigrationDAO migrationDAO = jdbi().onDemand(MigrationDAO.class);
    AtomicInteger runs = new AtomicInteger();

    DataMigrationStep.runOnce(
        migrationDAO, "2.1.0", LifeCycleCreatedSentinelMigration.STEP_NAME, runs::incrementAndGet);

    assertEquals(
        0,
        runs.get(),
        "the upgrade already ran the repair, so a re-run must not scan table_entity again");
  }

  /** Runs {@code body} on a scratch database holding a copy of this test's stored table row. */
  private void withCopyOf(Table table, Consumer<Handle> body) {
    ScratchDatabase.withDatabase(
        handle -> {
          ScratchTables.create(handle, TABLE_ENTITY);
          ScratchTables.copyRows(handle, TABLE_ENTITY, "id", List.of(table.getId().toString()));
          body.accept(handle);
        });
  }

  private void runRepair(Handle handle) {
    LifeCycleCreatedSentinelMigration.removeCreatedSentinel(handle, dialect());
  }

  private Table createTable(TestNamespace ns, String prefix) throws Exception {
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
    return TableTestFactory.createSimple(ns, schema.getFullyQualifiedName());
  }

  /** Writes the life cycle straight into the stored row, the way the ingestion sink left it. */
  private void storeCreatedTimestamp(Handle handle, UUID id, long timestamp) {
    String sql =
        dialect() == ConnectionType.MYSQL
            ? "UPDATE table_entity SET json = JSON_SET(json, '$.lifeCycle',"
                + " JSON_OBJECT('created', JSON_OBJECT('timestamp', :timestamp))) WHERE id = :id"
            : "UPDATE table_entity SET json = jsonb_set(json, '{lifeCycle}',"
                + " jsonb_build_object('created', jsonb_build_object('timestamp',"
                + " CAST(:timestamp AS bigint)))) WHERE id = :id";
    handle.createUpdate(sql).bind("timestamp", timestamp).bind("id", id.toString()).execute();
  }

  /** Adds {@code count} tables that differ from the stored row only in their id. */
  private void copyStoredRow(Handle handle, UUID id, int count) {
    String json =
        handle
            .createQuery("SELECT json FROM table_entity WHERE id = :id")
            .bind("id", id.toString())
            .mapTo(String.class)
            .one();
    PreparedBatch batch =
        handle.prepareBatch(
            "INSERT INTO table_entity (json, fqnHash) VALUES ("
                + (dialect() == ConnectionType.MYSQL ? ":json" : "CAST(:json AS JSONB)")
                + ", :hash)");
    for (int index = 0; index < count; index++) {
      String copyId = UUID.randomUUID().toString();
      batch.bind("json", json.replace(id.toString(), copyId)).bind("hash", copyId).add();
    }
    batch.execute();
  }

  private int countWithCreated(Handle handle) {
    String created =
        dialect() == ConnectionType.MYSQL
            ? "JSON_EXTRACT(json, '$.lifeCycle.created')"
            : "json #> '{lifeCycle,created}'";
    return handle
        .createQuery("SELECT COUNT(*) FROM table_entity WHERE " + created + " IS NOT NULL")
        .mapTo(Integer.class)
        .one();
  }

  private List<String> recordTableUpdates(Handle handle) {
    List<String> updates = new ArrayList<>();
    handle
        .getConfig(SqlStatements.class)
        .setSqlLogger(
            new SqlLogger() {
              @Override
              public void logAfterExecution(StatementContext context) {
                if (context.getRenderedSql().contains("UPDATE table_entity")) {
                  updates.add(context.getRenderedSql());
                }
              }
            });
    return updates;
  }

  private Long readCreatedTimestamp(Handle handle, UUID id) {
    String projection =
        dialect() == ConnectionType.MYSQL
            ? "JSON_UNQUOTE(JSON_EXTRACT(json, '$.lifeCycle.created.timestamp'))"
            : "json -> 'lifeCycle' -> 'created' ->> 'timestamp'";
    String raw =
        handle
            .createQuery("SELECT " + projection + " FROM table_entity WHERE id = :id")
            .bind("id", id.toString())
            .mapTo(String.class)
            .findOne()
            .orElse(null);
    return raw == null ? null : Long.valueOf(raw);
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
