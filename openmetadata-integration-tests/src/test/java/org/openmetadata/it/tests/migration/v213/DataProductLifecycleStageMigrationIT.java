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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.jdbi.v3.core.Handle;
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
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.migration.utils.MigrationFile;

/**
 * The 2.1.3 upgrade path for the removed data product {@code lifecycleStage} (issue #38967).
 *
 * <p>The schema rejects unknown fields, so a stored data product or version snapshot that still
 * carries the key cannot be read after the upgrade. The migration deletes only the key: every other
 * field, {@code entityStatus} included, stays exactly as stored, and version rows of other entity
 * types are not touched.
 *
 * <p>The shipped statements run on a scratch database holding the server's own table definitions
 * and copies of a real data product's live row and version snapshot, with the key put back the way
 * a pre-2.1.3 server stored it. No API can write the key any more, which is why the rows are edited
 * in SQL; the test ends with the removal of this migration.
 */
@ExtendWith(TestNamespaceExtension.class)
class DataProductLifecycleStageMigrationIT {

  private static final String ENTITY_TABLE = "data_product_entity";
  private static final String EXTENSION_TABLE = "entity_extension";
  private static final String FIELD = "lifecycleStage";
  private static final String VERSION_PREFIX = "dataProduct.version.";
  private static final String OTHER_TYPE_VERSION = "glossaryTerm.version.0.1";

  @Test
  void upgradeDeletesOnlyTheLifecycleStageFromDataProductsAndTheirVersions(TestNamespace ns) {
    String id = productWithAVersion(ns).getId().toString();

    ScratchDatabase.withDatabase(
        handle -> {
          ScratchTables.create(handle, ENTITY_TABLE, EXTENSION_TABLE);
          ScratchTables.copyRows(handle, ENTITY_TABLE, "id", List.of(id));
          ScratchTables.copyRows(handle, EXTENSION_TABLE, "id", List.of(id));
          String versionKey = onlyVersionKey(handle, id);
          String storedEntity = readEntity(handle, id);
          String storedVersion = readExtension(handle, id, versionKey);
          writeEntity(handle, id, withStage(storedEntity, "DEPRECATED"));
          writeExtension(handle, id, versionKey, withStage(storedVersion, "PRODUCTION"));
          insertOtherTypeVersion(handle, id, withStage(storedVersion, "PRODUCTION"));
          assertThrows(
              RuntimeException.class,
              () -> JsonUtils.readValue(readEntity(handle, id), DataProduct.class),
              "precondition: a row still carrying lifecycleStage does not load");

          runLifecycleStageStatements(handle);

          assertRestoredToStoredForm(handle, id, versionKey, storedEntity, storedVersion);
          assertTrue(
              hasStage(readExtension(handle, id, OTHER_TYPE_VERSION)),
              "a version row of another entity type keeps its lifecycleStage");

          runLifecycleStageStatements(handle);

          assertRestoredToStoredForm(handle, id, versionKey, storedEntity, storedVersion);
        });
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

  private static void runLifecycleStageStatements(Handle handle) {
    ConnectionType connectionType = ScratchDatabase.dialect();
    List<String> statements =
        MigrationFile.parseSQLFile(migrationFile(connectionType).toFile(), connectionType).stream()
            .filter(sql -> sql.contains(FIELD))
            .toList();
    assertEquals(2, statements.size(), "one statement for live rows, one for version snapshots");
    statements.forEach(handle::execute);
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

  private static void insertOtherTypeVersion(Handle handle, String id, String json) {
    handle
        .createUpdate(
            "INSERT INTO %s (id, extension, jsonSchema, json) VALUES (:id, :extension, :schema, %s)"
                .formatted(EXTENSION_TABLE, jsonBind()))
        .bind("id", id)
        .bind("extension", OTHER_TYPE_VERSION)
        .bind("schema", "glossaryTerm")
        .bind("json", json)
        .execute();
  }

  private static String jsonBind() {
    return ScratchDatabase.dialect() == ConnectionType.POSTGRES ? "CAST(:json AS JSONB)" : ":json";
  }

  private static String shortId() {
    return UUID.randomUUID().toString().substring(0, 8);
  }

  private static Path migrationFile(ConnectionType connectionType) {
    String dialect = connectionType == ConnectionType.POSTGRES ? "postgres" : "mysql";
    Path file =
        Path.of(
            "bootstrap",
            "sql",
            "migrations",
            "native",
            "2.1.3",
            dialect,
            "postDataMigrationSQLScript.sql");

    return Files.exists(file) ? file : Path.of("..").resolve(file);
  }
}
