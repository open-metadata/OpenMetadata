package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;
import org.jdbi.v3.core.Jdbi;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openmetadata.it.util.ScratchDatabase;
import org.openmetadata.it.util.ScratchTables;
import org.openmetadata.service.OpenMetadataApplicationConfig;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.migration.api.MigrationWorkflow;

/**
 * A migration version whose SQL files gained statements is reprocessed, native and extension each
 * on their own. The workflow runs on a scratch database holding only SERVER_CHANGE_LOG and
 * SERVER_MIGRATION_SQL_LOGS, so its versions, tables and log rows never reach the shared database.
 */
class ContinuousMigrationIT {
  private static final String CHANGE_LOG = "SERVER_CHANGE_LOG";
  private static final String SQL_LOG = "SERVER_MIGRATION_SQL_LOGS";

  @TempDir Path tempDir;

  @Test
  void reprocessesNativeAndExtensionWhenBothHaveNewSql() throws Exception {
    ConnectionType connectionType = currentConnectionType();
    MigrationScenario scenario = createScenario(connectionType);
    withMigrationLogTables(
        jdbi -> {
          runWorkflow(jdbi, scenario.nativeRoot, scenario.extensionRoot, connectionType);
          assertTrue(columnExists(jdbi, connectionType, scenario.nativeTableName, "id"));
          assertTrue(columnExists(jdbi, connectionType, scenario.extensionTableName, "id"));

          appendSchemaStatement(
              scenario.nativeRoot,
              connectionType,
              scenario.nativeVersion,
              "ALTER TABLE " + scenario.nativeTableName + " ADD COLUMN native_name VARCHAR(64);");
          appendSchemaStatement(
              scenario.extensionRoot,
              connectionType,
              scenario.extensionVersion,
              "ALTER TABLE "
                  + scenario.extensionTableName
                  + " ADD COLUMN extension_name VARCHAR(64);");

          runWorkflow(jdbi, scenario.nativeRoot, scenario.extensionRoot, connectionType);

          assertTrue(columnExists(jdbi, connectionType, scenario.nativeTableName, "native_name"));
          assertTrue(
              columnExists(jdbi, connectionType, scenario.extensionTableName, "extension_name"));
          assertVersionCounts(jdbi, scenario.nativeVersion, 1, 2);
          assertVersionCounts(jdbi, scenario.extensionVersion, 1, 2);
        });
  }

  @Test
  void reprocessesOnlyNativeWhenExtensionHasNoNewSql() throws Exception {
    ConnectionType connectionType = currentConnectionType();
    MigrationScenario scenario = createScenario(connectionType);
    withMigrationLogTables(
        jdbi -> {
          runWorkflow(jdbi, scenario.nativeRoot, scenario.extensionRoot, connectionType);
          appendSchemaStatement(
              scenario.nativeRoot,
              connectionType,
              scenario.nativeVersion,
              "ALTER TABLE " + scenario.nativeTableName + " ADD COLUMN native_name VARCHAR(64);");

          runWorkflow(jdbi, scenario.nativeRoot, scenario.extensionRoot, connectionType);

          assertTrue(columnExists(jdbi, connectionType, scenario.nativeTableName, "native_name"));
          assertFalse(
              columnExists(jdbi, connectionType, scenario.extensionTableName, "extension_name"));
          assertVersionCounts(jdbi, scenario.nativeVersion, 1, 2);
          assertVersionCounts(jdbi, scenario.extensionVersion, 1, 1);
        });
  }

  @Test
  void reprocessesOnlyExtensionWhenNativeHasNoNewSql() throws Exception {
    ConnectionType connectionType = currentConnectionType();
    MigrationScenario scenario = createScenario(connectionType);
    withMigrationLogTables(
        jdbi -> {
          runWorkflow(jdbi, scenario.nativeRoot, scenario.extensionRoot, connectionType);
          appendSchemaStatement(
              scenario.extensionRoot,
              connectionType,
              scenario.extensionVersion,
              "ALTER TABLE "
                  + scenario.extensionTableName
                  + " ADD COLUMN extension_name VARCHAR(64);");

          runWorkflow(jdbi, scenario.nativeRoot, scenario.extensionRoot, connectionType);

          assertFalse(columnExists(jdbi, connectionType, scenario.nativeTableName, "native_name"));
          assertTrue(
              columnExists(jdbi, connectionType, scenario.extensionTableName, "extension_name"));
          assertVersionCounts(jdbi, scenario.nativeVersion, 1, 1);
          assertVersionCounts(jdbi, scenario.extensionVersion, 1, 2);
        });
  }

  /** Runs {@code body} on a scratch database holding only the two migration log tables. */
  private static void withMigrationLogTables(Consumer<Jdbi> body) {
    ScratchDatabase.withJdbi(
        jdbi -> {
          jdbi.useHandle(handle -> ScratchTables.create(handle, CHANGE_LOG, SQL_LOG));
          body.accept(jdbi);
        });
  }

  private void runWorkflow(
      Jdbi jdbi, Path nativeRoot, Path extensionRoot, ConnectionType connectionType) {
    MigrationWorkflow workflow =
        new MigrationWorkflow(
            jdbi,
            nativeRoot.toString(),
            connectionType,
            extensionRoot.toString(),
            "",
            new OpenMetadataApplicationConfig(),
            false);
    workflow.loadMigrations();
    workflow.runMigrationWorkflows(false);
  }

  private void writeMigrationFiles(
      Path nativeRoot, ConnectionType connectionType, String version, String schemaSql)
      throws Exception {
    Path dbDir =
        Files.createDirectories(
            nativeRoot
                .resolve(version)
                .resolve(connectionType == ConnectionType.MYSQL ? "mysql" : "postgres"));
    Files.writeString(dbDir.resolve("schemaChanges.sql"), schemaSql);
    Files.writeString(dbDir.resolve("postDataMigrationSQLScript.sql"), "");
  }

  private void appendSchemaStatement(
      Path nativeRoot, ConnectionType connectionType, String version, String schemaSql) {
    Path schemaFile =
        nativeRoot
            .resolve(version)
            .resolve(connectionType == ConnectionType.MYSQL ? "mysql" : "postgres")
            .resolve("schemaChanges.sql");
    try {
      Files.writeString(schemaFile, System.lineSeparator() + schemaSql, StandardOpenOption.APPEND);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private boolean columnExists(
      Jdbi jdbi, ConnectionType connectionType, String tableName, String columnName) {
    String query =
        connectionType == ConnectionType.MYSQL
            ? "SELECT COUNT(*) FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = :tableName AND column_name = :columnName"
            : "SELECT COUNT(*) FROM information_schema.columns WHERE table_schema = current_schema() AND table_name = :tableName AND column_name = :columnName";
    return jdbi.withHandle(
            handle ->
                handle
                    .createQuery(query)
                    .bind("tableName", tableName)
                    .bind("columnName", columnName)
                    .mapTo(Integer.class)
                    .one())
        == 1;
  }

  private int countByVersion(Jdbi jdbi, String tableName, String version) {
    return jdbi.withHandle(
        handle ->
            handle
                .createQuery("SELECT COUNT(*) FROM " + tableName + " WHERE version = :version")
                .bind("version", version)
                .mapTo(Integer.class)
                .one());
  }

  private void assertVersionCounts(
      Jdbi jdbi, String version, int expectedChangeLogCount, int expectedSqlLogCount) {
    assertEquals(expectedChangeLogCount, countByVersion(jdbi, CHANGE_LOG, version));
    assertEquals(expectedSqlLogCount, countByVersion(jdbi, SQL_LOG, version));
  }

  private MigrationScenario createScenario(ConnectionType connectionType) throws Exception {
    String version = "0.0." + ThreadLocalRandom.current().nextInt(1, Integer.MAX_VALUE);
    String nativeTableName =
        "it_continuous_native_"
            + Integer.toUnsignedString(ThreadLocalRandom.current().nextInt(), 36);
    String extensionTableName =
        "it_continuous_extension_"
            + Integer.toUnsignedString(ThreadLocalRandom.current().nextInt(), 36);
    Path nativeRoot = Files.createDirectories(tempDir.resolve("native"));
    Path extensionRoot = Files.createDirectories(tempDir.resolve("extension"));
    // A primary key keeps these tables out of PostgresReplicaIdentityIT's schema-wide check.
    writeMigrationFiles(
        nativeRoot,
        connectionType,
        version,
        "CREATE TABLE " + nativeTableName + " (id INT PRIMARY KEY);");
    writeMigrationFiles(
        extensionRoot,
        connectionType,
        version + "-collate",
        "CREATE TABLE " + extensionTableName + " (id INT PRIMARY KEY);");
    return new MigrationScenario(
        nativeRoot,
        extensionRoot,
        version,
        version + "-collate",
        nativeTableName,
        extensionTableName);
  }

  private ConnectionType currentConnectionType() {
    return "mysql".equalsIgnoreCase(System.getProperty("databaseType", "postgres"))
        ? ConnectionType.MYSQL
        : ConnectionType.POSTGRES;
  }

  private record MigrationScenario(
      Path nativeRoot,
      Path extensionRoot,
      String nativeVersion,
      String extensionVersion,
      String nativeTableName,
      String extensionTableName) {}
}
