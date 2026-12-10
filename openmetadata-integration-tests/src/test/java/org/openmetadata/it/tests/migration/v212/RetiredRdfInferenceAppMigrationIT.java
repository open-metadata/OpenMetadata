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

package org.openmetadata.it.tests.migration.v212;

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

@ExtendWith(ScratchDatabasePerTest.class)
class RetiredRdfInferenceAppMigrationIT {
  private static final Path MIGRATIONS = Path.of("..", "bootstrap", "sql", "migrations");
  private static final String RETIRED_APP = "RdfInferenceApp";
  private static final String RETIRED_JOB_CLASS =
      "org.openmetadata.service.apps.bundles.rdf.RdfInferenceApp";
  private static final String RETIRED_MANUAL_JOB = RETIRED_APP + "-OnDemandJob";
  private static final String OTHER_APP = "rdfinferenceapp";
  private static final String OTHER_JOB = RETIRED_MANUAL_JOB + "-other-app";
  private static final String OTHER_JOB_CLASS =
      "org.openmetadata.service.apps.bundles.rdf.RdfIndexApp";
  private static final String OWNER_ID = "00000000-0000-0000-0000-000000000001";
  private static final String INSTALLED = "installed_apps";
  private static final String MARKETPLACE = "apps_marketplace";
  private static final String MYSQL = "mysql";

  @ParameterizedTest
  @MethodSource("org.openmetadata.it.tests.migration.ScratchDatabasePerTest#laneDialect")
  void removesRetiredApplicationOnUpgrade(final String dialect) throws IOException {
    final String migration = nativeSql("2.1.2", dialect, "postDataMigrationSQLScript.sql");
    ScratchDatabasePerTest.jdbi()
        .useHandle(
            handle -> {
              installSchema(handle, dialect);
              seedApps(handle, dialect);
              seedQuartz(handle);
              handle.createScript(migration).execute();
              assertOnlyUnrelatedRowsRemain(handle);
              handle.createScript(migration).execute();
              assertOnlyUnrelatedRowsRemain(handle);
            });
  }

  private static void installSchema(final Handle handle, final String dialect) throws IOException {
    final String appTables = nativeSql("1.2.0", dialect, "schemaChanges.sql");
    final String driver =
        MYSQL.equals(dialect) ? "com.mysql.cj.jdbc.Driver" : "org.postgresql.Driver";
    final String relationshipTables =
        Files.readString(
            MIGRATIONS.resolve("flyway/" + driver + "/v001__create_db_connection_info.sql"));
    createTable(handle, appTables, INSTALLED);
    createTable(handle, appTables, MARKETPLACE);
    createTable(handle, relationshipTables, "entity_relationship");
    final String jsonType = MYSQL.equals(dialect) ? "JSON" : "JSONB";
    handle.execute("CREATE TABLE ingestion_pipeline_entity (json " + jsonType + ")");
    for (String table : List.of("policy_entity", "role_entity")) {
      handle.execute("CREATE TABLE " + table + " (name VARCHAR(256), json " + jsonType + ")");
    }
    handle.createScript(nativeSql("1.3.1", dialect, "schemaChanges.sql")).execute();
  }

  private static String nativeSql(final String version, final String dialect, final String file)
      throws IOException {
    return Files.readString(
        MIGRATIONS.resolve("native").resolve(version).resolve(dialect).resolve(file));
  }

  private static void createTable(final Handle handle, final String ddl, final String table) {
    final int start = ddl.indexOf("CREATE TABLE IF NOT EXISTS " + table + " (");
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
    insertJobAndTrigger(handle, RETIRED_APP, RETIRED_JOB_CLASS, "CRON");
    handle.execute(
        """
        INSERT INTO QRTZ_CRON_TRIGGERS (SCHED_NAME, TRIGGER_NAME, TRIGGER_GROUP, CRON_EXPRESSION)
        VALUES ('test', ?, 'OMAppsJobGroup', '0 0 * * * ?')
        """,
        RETIRED_APP);
    insertManualJob(handle, RETIRED_MANUAL_JOB, RETIRED_JOB_CLASS);
    insertManualJob(handle, OTHER_JOB, OTHER_JOB_CLASS);
    handle.execute(
        """
        INSERT INTO QRTZ_FIRED_TRIGGERS
            (SCHED_NAME, ENTRY_ID, TRIGGER_NAME, TRIGGER_GROUP, INSTANCE_NAME, FIRED_TIME,
             SCHED_TIME, PRIORITY, STATE)
        VALUES ('test', 'fired', ?, 'OMAppsJobGroup', 'test-instance', 0, 0, 0, 'ACQUIRED')
        """,
        RETIRED_MANUAL_JOB);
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
    assertEquals(List.of(OTHER_JOB), values(handle, "SELECT JOB_NAME FROM QRTZ_JOB_DETAILS"));
    assertEquals(List.of(OTHER_JOB), values(handle, "SELECT TRIGGER_NAME FROM QRTZ_TRIGGERS"));
    assertEquals(
        List.of(OTHER_JOB), values(handle, "SELECT TRIGGER_NAME FROM QRTZ_SIMPLE_TRIGGERS"));
    assertEquals(List.of(), values(handle, "SELECT TRIGGER_NAME FROM QRTZ_CRON_TRIGGERS"));
    assertEquals(List.of(), values(handle, "SELECT TRIGGER_NAME FROM QRTZ_FIRED_TRIGGERS"));
  }

  private static List<String> values(final Handle handle, final String sql) {
    return handle.createQuery(sql).mapTo(String.class).list();
  }
}
