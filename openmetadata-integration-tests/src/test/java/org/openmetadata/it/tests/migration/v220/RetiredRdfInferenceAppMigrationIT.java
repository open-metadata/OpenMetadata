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

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.jdbi.v3.core.Handle;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.it.tests.migration.ScratchDatabasePerTest;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.migration.utils.MigrationFile;

@ExtendWith(ScratchDatabasePerTest.class)
class RetiredRdfInferenceAppMigrationIT {
  private static final Path MIGRATIONS = Path.of("..", "bootstrap", "sql", "migrations");
  private static final String RETIRED_APP = "RdfInferenceApp";
  private static final String RETIRED_JOB_CLASS =
      "org.openmetadata.service.apps.bundles.rdf.RdfInferenceApp";
  private static final String RETIRED_MANUAL_JOB = RETIRED_APP + "-OnDemandJob";
  private static final String OTHER_APP = "rdfinferenceapp";
  private static final String OTHER_JOB = RETIRED_MANUAL_JOB + "-other-app";
  private static final String OTHER_CRON_JOB = RETIRED_APP + "-AnotherSchedule";
  private static final String OTHER_JOB_CLASS =
      "org.openmetadata.service.apps.bundles.rdf.RdfIndexApp";
  private static final String OWNER_ID = "00000000-0000-0000-0000-000000000001";
  private static final String INSTALLED = "installed_apps";
  private static final String MARKETPLACE = "apps_marketplace";
  private static final String MYSQL = "mysql";

  @ParameterizedTest
  @MethodSource("org.openmetadata.it.tests.migration.ScratchDatabasePerTest#laneDialect")
  void removesRetiredApplicationOnUpgrade(final String dialect) throws IOException {
    final List<String> migration = retiredAppStatements(dialect);
    ScratchDatabasePerTest.jdbi()
        .useHandle(
            handle -> {
              installSchema(handle, dialect);
              seedApps(handle, dialect);
              seedQuartz(handle);
              migration.forEach(handle::execute);
              assertOnlyUnrelatedRowsRemain(handle);
              migration.forEach(handle::execute);
              assertOnlyUnrelatedRowsRemain(handle);
            });
  }

  /**
   * The 2.2.0 script also carries statements for tables this scratch schema does not create, so
   * only the statements that remove the retired app run here.
   */
  private static List<String> retiredAppStatements(final String dialect) {
    final ConnectionType connectionType =
        MYSQL.equals(dialect) ? ConnectionType.MYSQL : ConnectionType.POSTGRES;
    final Path script =
        MIGRATIONS
            .resolve("native/2.2.0")
            .resolve(dialect)
            .resolve("postDataMigrationSQLScript.sql");
    return MigrationFile.parseSQLFile(script.toFile(), connectionType).stream()
        .filter(sql -> sql.contains(RETIRED_APP))
        .toList();
  }

  private static void installSchema(final Handle handle, final String dialect) throws IOException {
    final String appTables = nativeSql("1.2.0", dialect, "schemaChanges.sql");
    final String driver =
        MYSQL.equals(dialect) ? "com.mysql.cj.jdbc.Driver" : "org.postgresql.Driver";
    final String baseTables =
        Files.readString(
            MIGRATIONS.resolve("flyway/" + driver + "/v001__create_db_connection_info.sql"));
    for (String table : List.of(INSTALLED, MARKETPLACE)) {
      executeStatement(handle, appTables, "CREATE TABLE IF NOT EXISTS " + table + " (");
    }
    executeStatement(handle, baseTables, "CREATE TABLE IF NOT EXISTS entity_relationship (");
    executeStatement(handle, baseTables, "CREATE TABLE IF NOT EXISTS ingestion_pipeline_entity (");
    handle.createScript(nativeSql("1.3.1", dialect, "schemaChanges.sql")).execute();
  }

  private static String nativeSql(final String version, final String dialect, final String file)
      throws IOException {
    return Files.readString(
        MIGRATIONS.resolve("native").resolve(version).resolve(dialect).resolve(file));
  }

  private static void executeStatement(final Handle handle, final String ddl, final String prefix) {
    final int start = ddl.indexOf(prefix);
    handle.execute(ddl.substring(start, ddl.indexOf(';', start)));
  }

  private static void seedApps(final Handle handle, final String dialect) {
    for (String name : List.of(RETIRED_APP, OTHER_APP)) {
      relateOwner(handle, insertApp(handle, INSTALLED, name, dialect), "app");
      relateOwner(
          handle, insertApp(handle, MARKETPLACE, name, dialect), "appMarketPlaceDefinition");
    }
  }

  private static String insertApp(
      final Handle handle, final String table, final String name, final String dialect) {
    final String id = UUID.randomUUID().toString();
    final String json =
        """
        {"id":"%s","name":"%s","updatedAt":1,"updatedBy":"admin"}
        """
            .formatted(id, name);
    final String value = MYSQL.equals(dialect) ? "?" : "CAST(? AS JSONB)";
    handle.execute(
        "INSERT INTO " + table + " (nameHash, json) VALUES (MD5(?), " + value + ")", name, json);
    return id;
  }

  private static void relateOwner(final Handle handle, final String id, final String type) {
    handle.execute(
        """
        INSERT INTO entity_relationship (fromId, toId, fromEntity, toEntity, relation)
        VALUES (?, ?, 'team', ?, 1), (?, ?, ?, 'team', 1)
        """,
        OWNER_ID,
        id,
        type,
        id,
        OWNER_ID,
        type);
  }

  private static void seedQuartz(final Handle handle) {
    insertCronJob(handle, RETIRED_APP, RETIRED_JOB_CLASS);
    insertCronJob(handle, OTHER_CRON_JOB, OTHER_JOB_CLASS);
    insertManualJob(handle, RETIRED_MANUAL_JOB, RETIRED_JOB_CLASS);
    insertManualJob(handle, OTHER_JOB, OTHER_JOB_CLASS);
    insertFiredTrigger(handle, RETIRED_MANUAL_JOB);
    insertFiredTrigger(handle, OTHER_JOB);
  }

  private static void insertCronJob(final Handle handle, final String job, final String jobClass) {
    insertJobAndTrigger(handle, job, jobClass, "CRON");
    handle.execute(
        """
        INSERT INTO QRTZ_CRON_TRIGGERS (SCHED_NAME, TRIGGER_NAME, TRIGGER_GROUP, CRON_EXPRESSION)
        VALUES ('test', ?, 'OMAppsJobGroup', '0 0 * * * ?')
        """,
        job);
  }

  private static void insertFiredTrigger(final Handle handle, final String job) {
    handle.execute(
        """
        INSERT INTO QRTZ_FIRED_TRIGGERS
            (SCHED_NAME, ENTRY_ID, TRIGGER_NAME, TRIGGER_GROUP, INSTANCE_NAME, FIRED_TIME,
             SCHED_TIME, PRIORITY, STATE)
        VALUES ('test', ?, ?, 'OMAppsJobGroup', 'test-instance', 0, 0, 0, 'ACQUIRED')
        """,
        job,
        job);
  }

  private static void insertManualJob(
      final Handle handle, final String job, final String jobClass) {
    insertJobAndTrigger(handle, job, jobClass, "SIMPLE");
    handle.execute(
        """
        INSERT INTO QRTZ_SIMPLE_TRIGGERS
            (SCHED_NAME, TRIGGER_NAME, TRIGGER_GROUP, REPEAT_COUNT, REPEAT_INTERVAL, TIMES_TRIGGERED)
        VALUES ('test', ?, 'OMAppsJobGroup', 0, 0, 0)
        """,
        job);
  }

  private static void insertJobAndTrigger(
      final Handle handle, final String job, final String jobClass, final String type) {
    handle.execute(
        """
        INSERT INTO QRTZ_JOB_DETAILS
            (SCHED_NAME, JOB_NAME, JOB_GROUP, JOB_CLASS_NAME, IS_DURABLE, IS_NONCONCURRENT,
             IS_UPDATE_DATA, REQUESTS_RECOVERY)
        VALUES ('test', ?, 'OMAppsJobGroup', ?, false, false, false, false)
        """,
        job,
        jobClass);
    handle.execute(
        """
        INSERT INTO QRTZ_TRIGGERS
            (SCHED_NAME, TRIGGER_NAME, TRIGGER_GROUP, JOB_NAME, JOB_GROUP, TRIGGER_STATE,
             TRIGGER_TYPE, START_TIME)
        VALUES ('test', ?, 'OMAppsJobGroup', ?, 'OMAppsJobGroup', 'WAITING', ?, 0)
        """,
        job,
        job,
        type);
  }

  private static void assertOnlyUnrelatedRowsRemain(final Handle handle) {
    assertEquals(List.of(OTHER_APP), values(handle, "SELECT name FROM installed_apps"));
    assertEquals(List.of(OTHER_APP), values(handle, "SELECT name FROM apps_marketplace"));
    assertEquals(
        4, handle.createQuery("SELECT COUNT(*) FROM entity_relationship").mapTo(int.class).one());
    final List<String> expectedJobs = List.of(OTHER_CRON_JOB, OTHER_JOB);
    assertEquals(
        expectedJobs, values(handle, "SELECT JOB_NAME FROM QRTZ_JOB_DETAILS ORDER BY JOB_NAME"));
    assertEquals(
        expectedJobs,
        values(handle, "SELECT TRIGGER_NAME FROM QRTZ_TRIGGERS ORDER BY TRIGGER_NAME"));
    assertEquals(
        List.of(OTHER_JOB), values(handle, "SELECT TRIGGER_NAME FROM QRTZ_SIMPLE_TRIGGERS"));
    assertEquals(
        List.of(OTHER_CRON_JOB), values(handle, "SELECT TRIGGER_NAME FROM QRTZ_CRON_TRIGGERS"));
    assertEquals(
        List.of(OTHER_JOB), values(handle, "SELECT TRIGGER_NAME FROM QRTZ_FIRED_TRIGGERS"));
  }

  private static List<String> values(final Handle handle, final String sql) {
    return handle.createQuery(sql).mapTo(String.class).list();
  }
}
