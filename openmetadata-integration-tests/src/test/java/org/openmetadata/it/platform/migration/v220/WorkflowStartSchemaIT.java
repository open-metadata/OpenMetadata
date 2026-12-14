package org.openmetadata.it.platform.migration.v220;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import org.jdbi.v3.core.statement.UnableToExecuteStatementException;
import org.junit.jupiter.api.Test;
import org.openmetadata.it.util.ScratchDatabase;
import org.openmetadata.service.jdbi3.locator.ConnectionType;

/**
 * The governance workflow starts' part of the 2.2.0 schema changes, run twice as an upgrade that is
 * retried meets it: both tables appear once, a start row is unique per run, and the pending starts
 * keep their JSON.
 */
class WorkflowStartSchemaIT {
  private static final String START = "-- Governance workflow starts (";
  private static final String END = "-- End of governance workflow starts.";

  @Test
  void theStartTablesAppearOnceAndARunHasOneRow() {
    ScratchDatabase.withDatabase(
        handle -> {
          boolean mysql = ScratchDatabase.dialect() == ConnectionType.MYSQL;
          handle.createScript(section(mysql)).executeAsSeparateStatements();
          handle.createScript(section(mysql)).executeAsSeparateStatements();

          handle.execute(
              "INSERT INTO workflow_start (runId, workflowKey, entityId, createdAt)"
                  + " VALUES ('r1', 'w', 'e', 1)");
          UnableToExecuteStatementException duplicate =
              assertThrows(
                  UnableToExecuteStatementException.class,
                  () ->
                      handle.execute(
                          "INSERT INTO workflow_start (runId, workflowKey, entityId, createdAt)"
                              + " VALUES ('r1', 'w', 'e', 2)"),
                  "a run id has one start row");
          assertEquals(
              uniqueViolation(mysql),
              ((SQLException) duplicate.getCause()).getSQLState(),
              "the second row breaks the run id's uniqueness: " + duplicate.getMessage());
          handle.execute(
              "INSERT INTO workflow_pending_start (runId, workflowKey, entityId, eventOffset,"
                  + " attempts, nextAttemptAt, status, variables) VALUES ('r2', 'w', 'e', 7, 0, 0,"
                  + " 'PENDING', "
                  + (mysql ? "'{\"a\":1}'" : "'{\"a\":1}'::jsonb")
                  + ")");
          assertEquals(
              1,
              handle
                  .createQuery("SELECT COUNT(*) FROM workflow_pending_start WHERE entityId = 'e'")
                  .mapTo(Integer.class)
                  .one(),
              "the pending start is stored with its JSON");
        });
  }

  // MySQL reports a duplicate key as an integrity violation; PostgreSQL names unique_violation.
  private static String uniqueViolation(boolean mysql) {
    return mysql ? "23000" : "23505";
  }

  private static String section(boolean mysql) {
    Path root = Path.of(System.getProperty("user.dir"));
    if (root.endsWith("openmetadata-integration-tests")) {
      root = root.getParent();
    }
    try {
      String sql =
          Files.readString(
              root.resolve("bootstrap/sql/migrations/native/2.2.0")
                  .resolve(mysql ? "mysql" : "postgres")
                  .resolve("schemaChanges.sql"));
      int start = sql.indexOf(START);
      int end = sql.indexOf(END, start);
      assertTrue(start >= 0 && end > start, "the workflow starts' section is in 2.2.0");
      return sql.substring(start, end);
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }
}
