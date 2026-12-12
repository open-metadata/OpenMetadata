package org.openmetadata.service.jdbi3;

import static org.junit.jupiter.api.Assertions.assertFalse;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.jdbi.v3.core.Handle;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.migration.utils.MigrationFile;
import org.openmetadata.service.util.FullyQualifiedName;

/**
 * The pipeline tables a scratch database needs for SQL tests of pipeline runs: {@code
 * pipeline_status_time_series} as the 2.2.0 migration creates it, and a {@code pipeline_entity}
 * holding only the columns the run queries join on.
 */
final class PipelineStatusTables {
  private static final String TABLE = "pipeline_status_time_series";

  private PipelineStatusTables() {}

  static void create(Handle handle, ConnectionType connectionType) {
    List<String> statements =
        MigrationFile.parseSQLFile(migrationFile(connectionType).toFile(), connectionType).stream()
            .filter(statement -> statement.contains(TABLE))
            .toList();
    assertFalse(statements.isEmpty(), "The 2.2.0 migration must create " + TABLE);
    statements.forEach(handle::execute);
    boolean mysql = connectionType == ConnectionType.MYSQL;
    handle.execute(
        "CREATE TABLE pipeline_entity (id VARCHAR(36), name VARCHAR(256), fqnHash VARCHAR(256), "
            + "deleted BOOLEAN, json "
            + (mysql ? "JSON" : "JSONB")
            + ")");
  }

  /** Adds a pipeline and returns its id. */
  static String addPipeline(Handle handle, ConnectionType connectionType, String fqn) {
    String id = UUID.randomUUID().toString();
    handle
        .createUpdate(
            "INSERT INTO pipeline_entity VALUES (:id, :name, :fqnHash, FALSE, "
                + (connectionType == ConnectionType.MYSQL
                    ? "CAST(:json AS JSON)"
                    : "CAST(:json AS JSONB)")
                + ")")
        .bind("id", id)
        .bind("name", fqn)
        .bind("fqnHash", FullyQualifiedName.buildHash(fqn))
        .bind("json", "{}")
        .execute();
    return id;
  }

  static String insertRunSql(ConnectionType connectionType) {
    return "INSERT INTO "
        + TABLE
        + " (pipelineId, json) VALUES (:pipelineId, "
        + (connectionType == ConnectionType.MYSQL ? "CAST(:json AS JSON)" : "CAST(:json AS JSONB)")
        + ")";
  }

  private static Path migrationFile(ConnectionType connectionType) {
    Path root = Path.of(System.getProperty("user.dir"));
    if (!Files.isDirectory(root.resolve("bootstrap"))) {
      root = root.getParent();
    }
    return root.resolve("bootstrap/sql/migrations/native/2.2.0")
        .resolve(connectionType == ConnectionType.MYSQL ? "mysql" : "postgres")
        .resolve("schemaChanges.sql");
  }
}
