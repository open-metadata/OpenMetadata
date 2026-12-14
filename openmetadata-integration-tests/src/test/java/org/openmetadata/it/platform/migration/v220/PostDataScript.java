package org.openmetadata.it.platform.migration.v220;

import org.jdbi.v3.core.Handle;
import org.openmetadata.it.util.MigrationScripts;

/**
 * The change event consumer section of the 2.2.0 post data migration script of the lane's
 * database, and the tables it touches, built in a scratch database the way an upgraded one holds
 * them. Only that section runs: the rest of the script belongs to other features and touches tables
 * the scratch database does not have.
 */
final class PostDataScript {
  private static final String BEGIN = "-- BEGIN change event consumers";
  private static final String END = "-- END change event consumers";

  private PostDataScript() {}

  static void createTables(Handle handle, boolean mysql) {
    createConsumerTables(handle, mysql);
    MigrationScripts.createQuartzTables(handle, mysql);
  }

  static void migrate(Handle handle, boolean mysql) {
    handle.createScript(consumerSection(mysql)).executeAsSeparateStatements();
  }

  private static String consumerSection(boolean mysql) {
    String script = MigrationScripts.read("2.2.0", "postDataMigrationSQLScript.sql", mysql);
    int begin = script.indexOf(BEGIN);
    int end = script.indexOf(END);
    if (begin < 0 || end < begin) {
      throw new IllegalStateException("The 2.2.0 post data script lost its consumer section");
    }
    return script.substring(begin, end);
  }

  private static void createConsumerTables(Handle handle, boolean mysql) {
    String json = mysql ? "JSON" : "jsonb";
    handle.execute(
        mysql
            ? "CREATE TABLE change_event_consumers (id VARCHAR(36) NOT NULL,"
                + " extension VARCHAR(256) NOT NULL, jsonSchema VARCHAR(256) NOT NULL,"
                + " json JSON NOT NULL, timestamp BIGINT UNSIGNED GENERATED ALWAYS AS"
                + " (json ->> '$.timestamp') NOT NULL, UNIQUE(id, extension))"
            : "CREATE TABLE change_event_consumers (id VARCHAR(36) NOT NULL,"
                + " extension VARCHAR(256) NOT NULL, jsonSchema VARCHAR(256) NOT NULL,"
                + " json jsonb NOT NULL, timestamp BIGINT GENERATED ALWAYS AS"
                + " ((json ->> 'timestamp')::bigint) STORED NOT NULL, UNIQUE(id, extension))");
    handle.execute(
        "CREATE TABLE event_subscription_entity (id VARCHAR(36) NOT NULL PRIMARY KEY,"
            + " name VARCHAR(256) NOT NULL)");
    handle.execute(
        "CREATE TABLE consumers_dlq (id VARCHAR(36) NOT NULL, extension VARCHAR(256) NOT NULL,"
            + " json "
            + json
            + " NOT NULL, UNIQUE(id, extension))");
    handle.execute(
        "CREATE TABLE successful_sent_change_events (change_event_id VARCHAR(36) NOT NULL,"
            + " event_subscription_id VARCHAR(36) NOT NULL, json "
            + json
            + " NOT NULL, timestamp BIGINT NOT NULL,"
            + " PRIMARY KEY (change_event_id, event_subscription_id))");
  }
}
