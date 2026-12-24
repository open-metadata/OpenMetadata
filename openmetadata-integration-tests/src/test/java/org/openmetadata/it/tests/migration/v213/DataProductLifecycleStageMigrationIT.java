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

package org.openmetadata.it.tests.migration.v213;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.core.statement.PreparedBatch;
import org.jdbi.v3.core.statement.SqlLogger;
import org.jdbi.v3.core.statement.SqlStatements;
import org.jdbi.v3.core.statement.StatementContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.util.ScratchDatabase;
import org.openmetadata.it.util.ScratchTables;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.domains.CreateDataProduct;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.entity.domains.DataProduct;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.OpenMetadataApplicationConfig;
import org.openmetadata.service.jdbi3.MigrationDAO;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.migration.api.MigrationProcessImpl;
import org.openmetadata.service.migration.utils.MigrationFile;
import org.openmetadata.service.migration.utils.v213.DataProductLifecycleStageRemoval;
import org.openmetadata.service.migration.utils.v213.McpServerConnectionMaskMigration;

/**
 * The 2.1.3 upgrade path for the removed data product {@code lifecycleStage} (issue #38967).
 *
 * <p>The schema rejects unknown fields, so a stored data product or version snapshot that still
 * carries the key cannot be read after the upgrade. The migration deletes only the key: every other
 * field, {@code entityStatus} included, stays exactly as stored, and version rows of other entity
 * types are not touched.
 *
 * <p>The first test runs the step through the dialect's 2.1.3 {@code Migration}, as an upgrade does;
 * the second calls the step directly to count its statements. Both run on a scratch database holding the server's own table
 * definitions and copies of a real data product's live row and version snapshot, with the key put
 * back the way a pre-2.1.3 server stored it. No API can write the key any more, which is why the rows are edited
 * in SQL; the test ends with the removal of this migration.
 */
@ExtendWith(TestNamespaceExtension.class)
class DataProductLifecycleStageMigrationIT {

  private static final String ENTITY_TABLE = "data_product_entity";
  private static final String EXTENSION_TABLE = "entity_extension";
  private static final String FIELD = "lifecycleStage";
  private static final String VERSION_PREFIX = "dataProduct.version.";
  private static final String OTHER_TYPE_VERSION = "glossaryTerm.version.0.1";
  private static final String VERSION = "2.1.3";
  private static final String NATIVE_MIGRATIONS = "bootstrap/sql/migrations/native";
  // DataMigrationStep's marker format; its markerFor is package-private on this branch.
  private static final String MCP_STEP_MARKER =
      "data-migration-step:%s:%s".formatted(VERSION, McpServerConnectionMaskMigration.STEP_NAME);

  @Test
  void upgradeDeletesOnlyTheLifecycleStageFromDataProductsAndTheirVersions(TestNamespace ns) {
    String id = productWithAVersion(ns).getId().toString();

    ScratchDatabase.withJdbi(
        jdbi ->
            jdbi.useHandle(
                handle -> {
                  ScratchTables.create(handle, ENTITY_TABLE, EXTENSION_TABLE, migrationLogTable());
                  ScratchTables.copyRows(handle, ENTITY_TABLE, "id", List.of(id));
                  ScratchTables.copyRows(handle, EXTENSION_TABLE, "id", List.of(id));
                  String versionKey = onlyVersionKey(handle, id);
                  String storedEntity = readEntity(handle, id);
                  String storedVersion = readExtension(handle, id, versionKey);
                  writeEntity(handle, id, withStage(storedEntity, "DEPRECATED"));
                  writeExtension(handle, id, versionKey, withStage(storedVersion, "PRODUCTION"));
                  insertVersion(
                      handle, id, OTHER_TYPE_VERSION, withStage(storedVersion, "PRODUCTION"));
                  assertThrows(
                      RuntimeException.class,
                      () -> JsonUtils.readValue(readEntity(handle, id), DataProduct.class),
                      "precondition: a row still carrying lifecycleStage does not load");
                  MigrationProcessImpl migration = dialectMigration(handle, jdbi);
                  assertEquals(
                      "org.openmetadata.service.migration.%s.v213.Migration"
                          .formatted(dialectPackage()),
                      migration.getClass().getName(),
                      "the server resolves the dialect's own 2.1.3 Migration, not the default");

                  migration.runDataMigration();

                  assertRestoredToStoredForm(handle, id, versionKey, storedEntity, storedVersion);
                  assertTrue(
                      hasStage(readExtension(handle, id, OTHER_TYPE_VERSION)),
                      "a version row of another entity type keeps its lifecycleStage");
                  assertEquals(
                      0,
                      DataProductLifecycleStageRemoval.removeAll(handle, ScratchDatabase.dialect()),
                      "a second run of the step finds nothing left to delete");
                  writeEntity(handle, id, withStage(storedEntity, "DEPRECATED"));
                  migration.runDataMigration();
                  assertTrue(
                      hasStage(readEntity(handle, id)),
                      "a later migrate skips the step its marker records as applied");
                }));
  }

  @Test
  void upgradeWalksAProductWhoseHistoryIsLongerThanOneBatch(TestNamespace ns) {
    String id = productWithAVersion(ns).getId().toString();

    ScratchDatabase.withDatabase(
        handle -> {
          ScratchTables.create(handle, ENTITY_TABLE, EXTENSION_TABLE);
          ScratchTables.copyRows(handle, ENTITY_TABLE, "id", List.of(id));
          ScratchTables.copyRows(handle, EXTENSION_TABLE, "id", List.of(id));
          String versionKey = onlyVersionKey(handle, id);
          String staged = withStage(readExtension(handle, id, versionKey), "PRODUCTION");
          writeExtension(handle, id, versionKey, staged);
          insertMoreVersions(handle, id, staged, 1200);
          List<String> versionUpdates = recordVersionUpdates(handle);

          assertEquals(
              1201,
              DataProductLifecycleStageRemoval.removeAll(handle, ScratchDatabase.dialect()),
              "all 1201 snapshots are cleaned");
          assertEquals(
              3,
              versionUpdates.size(),
              "the 1201 snapshot keys are updated in three statements of at most 500 keys");
          assertEquals(0, countWithStage(handle, id), "no snapshot of the product keeps the key");
        });
  }

  /**
   * The 2.1.3 {@code Migration} the server resolves for this lane's dialect, initialised on the
   * scratch database the way {@code MigrationWorkflow} initialises it.
   */
  private static MigrationProcessImpl dialectMigration(Handle handle, Jdbi jdbi) {
    MigrationDAO migrationDAO = handle.attach(MigrationDAO.class);
    MigrationFile file =
        new MigrationFile(
            Path.of(NATIVE_MIGRATIONS, VERSION).toFile(),
            migrationDAO,
            ScratchDatabase.dialect(),
            new OpenMetadataApplicationConfig(),
            false);
    MigrationProcessImpl migration = newMigration(file);
    migration.initialize(handle, jdbi);
    // The other 2.1.3 step reads tables this scratch database does not have; recording it as
    // applied leaves the data product step as the only one runDataMigration() runs.
    migrationDAO.upsertServerMigrationSQL(
        VERSION, "-- recorded by DataProductLifecycleStageMigrationIT", MCP_STEP_MARKER);
    return migration;
  }

  private static MigrationProcessImpl newMigration(MigrationFile file) {
    String className = file.getMigrationProcessClassName();
    try {
      return (MigrationProcessImpl)
          Class.forName(className).getConstructor(MigrationFile.class).newInstance(file);
    } catch (ReflectiveOperationException e) {
      throw new IllegalStateException("Cannot construct migration %s".formatted(className), e);
    }
  }

  private static String migrationLogTable() {
    return ScratchDatabase.dialect() == ConnectionType.POSTGRES
        ? "server_migration_sql_logs"
        : "SERVER_MIGRATION_SQL_LOGS";
  }

  private static String dialectPackage() {
    return ScratchDatabase.dialect() == ConnectionType.POSTGRES ? "postgres" : "mysql";
  }

  private static void assertRestoredToStoredForm(
      Handle handle, String id, String versionKey, String storedEntity, String storedVersion) {
    String entity = readEntity(handle, id);
    String version = readExtension(handle, id, versionKey);
    assertFalse(hasStage(entity), "lifecycleStage is deleted from the live row");
    assertFalse(hasStage(version), "lifecycleStage is deleted from the version snapshot");
    assertEquals(
        JsonUtils.readTree(storedEntity),
        JsonUtils.readTree(entity),
        "the live row is otherwise unchanged; no value is copied into entityStatus or elsewhere");
    assertEquals(
        JsonUtils.readTree(storedVersion),
        JsonUtils.readTree(version),
        "the version snapshot is otherwise unchanged");
    assertEquals(id, JsonUtils.readValue(entity, DataProduct.class).getId().toString());
    assertEquals(id, JsonUtils.readValue(version, DataProduct.class).getId().toString());
  }

  /** A product updated once, so the server has stored a version snapshot of it. */
  private static DataProduct productWithAVersion(TestNamespace ns) {
    Domain domain =
        SdkClients.adminClient()
            .domains()
            .create(
                new CreateDomain()
                    .withName(ns.prefix("lcs_domain_" + shortId()))
                    .withDomainType(CreateDomain.DomainType.AGGREGATE)
                    .withDescription("lifecycleStage migration"));
    DataProduct product =
        SdkClients.adminClient()
            .dataProducts()
            .create(
                new CreateDataProduct()
                    .withName(ns.prefix("lcs_product_" + shortId()))
                    .withDescription("before")
                    .withDomains(List.of(domain.getFullyQualifiedName())));
    product.setDescription("after");
    return SdkClients.adminClient().dataProducts().update(product.getId().toString(), product);
  }

  private static String onlyVersionKey(Handle handle, String id) {
    List<String> keys =
        handle
            .createQuery(
                "SELECT extension FROM "
                    + EXTENSION_TABLE
                    + " WHERE id = :id AND extension LIKE :prefix")
            .bind("id", id)
            .bind("prefix", VERSION_PREFIX + "%")
            .mapTo(String.class)
            .list();
    assertEquals(1, keys.size(), "the update stores exactly one version snapshot, found " + keys);
    return keys.getFirst();
  }

  private static String withStage(String json, String stage) {
    ObjectNode node = (ObjectNode) JsonUtils.readTree(json);
    node.put(FIELD, stage);
    return JsonUtils.pojoToJson(node);
  }

  private static boolean hasStage(String json) {
    JsonNode node = JsonUtils.readTree(json);
    return node.has(FIELD);
  }

  private static String readEntity(Handle handle, String id) {
    return handle
        .createQuery("SELECT json FROM " + ENTITY_TABLE + " WHERE id = :id")
        .bind("id", id)
        .mapTo(String.class)
        .one();
  }

  private static String readExtension(Handle handle, String id, String extension) {
    return handle
        .createQuery(
            "SELECT json FROM " + EXTENSION_TABLE + " WHERE id = :id AND extension = :extension")
        .bind("id", id)
        .bind("extension", extension)
        .mapTo(String.class)
        .one();
  }

  private static void writeEntity(Handle handle, String id, String json) {
    handle
        .createUpdate("UPDATE " + ENTITY_TABLE + " SET json = " + jsonBind() + " WHERE id = :id")
        .bind("json", json)
        .bind("id", id)
        .execute();
  }

  private static void writeExtension(Handle handle, String id, String extension, String json) {
    handle
        .createUpdate(
            "UPDATE %s SET json = %s WHERE id = :id AND extension = :extension"
                .formatted(EXTENSION_TABLE, jsonBind()))
        .bind("json", json)
        .bind("id", id)
        .bind("extension", extension)
        .execute();
  }

  private static void insertVersion(Handle handle, String id, String extension, String json) {
    handle
        .createUpdate(
            "INSERT INTO %s (id, extension, jsonSchema, json) VALUES (:id, :extension, :schema, %s)"
                .formatted(EXTENSION_TABLE, jsonBind()))
        .bind("id", id)
        .bind("extension", extension)
        .bind("schema", extension.substring(0, extension.indexOf('.')))
        .bind("json", json)
        .execute();
  }

  /** Copies of the snapshot under keys {@code dataProduct.version.1.0 .. 1.<count-1>}. */
  private static void insertMoreVersions(Handle handle, String id, String json, int count) {
    PreparedBatch batch =
        handle.prepareBatch(
            "INSERT INTO %s (id, extension, jsonSchema, json) VALUES (:id, :extension, :schema, %s)"
                .formatted(EXTENSION_TABLE, jsonBind()));
    IntStream.range(0, count)
        .forEach(
            i ->
                batch
                    .bind("id", id)
                    .bind("extension", VERSION_PREFIX + "1." + i)
                    .bind("schema", "dataProduct")
                    .bind("json", json)
                    .add());
    batch.execute();
  }

  /** Collects the snapshot updates sent through {@code handle} from now on. */
  private static List<String> recordVersionUpdates(Handle handle) {
    List<String> updates = new ArrayList<>();
    handle
        .getConfig(SqlStatements.class)
        .setSqlLogger(
            new SqlLogger() {
              @Override
              public void logAfterExecution(StatementContext context) {
                if (context.getRenderedSql().contains("UPDATE entity_extension")) {
                  updates.add(context.getRenderedSql());
                }
              }
            });
    return updates;
  }

  private static int countWithStage(Handle handle, String id) {
    String hasKey =
        ScratchDatabase.dialect() == ConnectionType.POSTGRES
            ? "json::jsonb #> '{lifecycleStage}' IS NOT NULL"
            : "JSON_CONTAINS_PATH(json, 'one', '$.lifecycleStage')";
    return handle
        .createQuery(
            "SELECT COUNT(*) FROM %s WHERE id = :id AND extension LIKE :prefix AND %s"
                .formatted(EXTENSION_TABLE, hasKey))
        .bind("id", id)
        .bind("prefix", VERSION_PREFIX + "%")
        .mapTo(Integer.class)
        .one();
  }

  private static String jsonBind() {
    return ScratchDatabase.dialect() == ConnectionType.POSTGRES ? "CAST(:json AS JSONB)" : ":json";
  }

  private static String shortId() {
    return UUID.randomUUID().toString().substring(0, 8);
  }
}
