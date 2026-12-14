package org.openmetadata.it.util;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import org.jdbi.v3.core.Handle;

/** The repository's native migration scripts, for tests that build a schema in a scratch database. */
public final class MigrationScripts {
  private static final String QUARTZ_TABLE = "CREATE TABLE IF NOT EXISTS QRTZ_";

  private MigrationScripts() {}

  /** One script of one version, for the lane's database. */
  public static String read(String version, String file, boolean mysql) {
    Path root = Path.of(System.getProperty("user.dir"));
    if (root.endsWith("openmetadata-integration-tests")) {
      root = root.getParent();
    }
    try {
      return Files.readString(
          root.resolve("bootstrap/sql/migrations/native")
              .resolve(version)
              .resolve(mysql ? "mysql" : "postgres")
              .resolve(file));
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }

  /**
   * The Quartz tables as the migration that introduced them creates them, so their keys and the
   * order a delete must follow are the ones an upgraded database has.
   */
  public static void createQuartzTables(Handle handle, boolean mysql) {
    Arrays.stream(read("1.3.1", "schemaChanges.sql", mysql).split(";"))
        .map(MigrationScripts::withoutComments)
        .filter(statement -> statement.startsWith(QUARTZ_TABLE))
        .forEach(handle::execute);
  }

  private static String withoutComments(String statement) {
    return statement
        .lines()
        .filter(line -> !line.strip().startsWith("--"))
        .reduce("", (a, b) -> a + "\n" + b)
        .strip();
  }
}
