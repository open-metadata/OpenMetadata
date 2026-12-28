package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.jdbi.v3.core.Handle;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.util.ScratchDatabase;
import org.openmetadata.it.util.ScratchTables;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.services.CreateDatabaseService;
import org.openmetadata.schema.api.services.DatabaseConnection;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.exception.JsonParsingException;
import org.openmetadata.schema.services.connections.database.SnowflakeConnection;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.migration.utils.MigrationFile;

/**
 * The 2.1.0 upgrade path for external S3 sample-data storage (collate#5995).
 *
 * <p>{@code sampleDataStorageConfig} used to hold a bucket name, prefix, file-path pattern,
 * overwrite flag and AWS credentials. Removing external storage left it able to hold nothing at
 * all, so the property itself was dropped from every connection and profiler schema. Connection
 * schemas set {@code additionalProperties: false}, so every stored row still carrying the key —
 * the legacy S3 shape and the empty OpenMetadata-hosted object alike — stops deserializing on
 * upgrade with an {@code UnrecognizedPropertyException} against the generated Java config class.
 * The SQL migration is the only thing that repairs those rows, and migration statements are
 * checksummed as applied, so a backfill that misses a table misses it permanently.
 *
 * <p>The first test proves the surgery on real service rows, in both shapes, and proves it takes
 * nothing else out of the connection with it. The second proves it on a version snapshot, because
 * version history is a second copy of the same JSON that {@code EntityRepository.getVersion}
 * deserializes into the same POJO — repairing only the live row leaves {@code GET
 * .../versions/{version}} broken.
 *
 * <p>Which paths the backfill has to reach is pinned in {@code SampleDataStorageMigrationPathsTest}
 * rather than restated here. This class only pins the statement count, so a table cannot be dropped
 * from the migration without one of the two tests noticing.
 *
 * <p>The shipped statements run unchanged on a scratch database holding only this test's rows, so
 * the rows that no longer deserialize never reach a table another test reads, and the whole-table
 * rewrites never touch rows other tests own.
 */
@ExtendWith(TestNamespaceExtension.class)
public class SampleDataStorageMigrationIT {

  /** The full pre-upgrade shape, as the removed DataStorageConfig serialized it. */
  private static final String LEGACY_CONFIG =
      "{\"bucketName\":\"legacy\",\"prefix\":\"p\","
          + "\"filePathPattern\":\"{service_name}/sample_data.parquet\","
          + "\"overwriteData\":true,\"storageConfig\":{\"awsRegion\":\"us-east-1\"}}";

  /** Every table the removed property can reach; one backfill statement each. */
  private static final List<String> BACKFILLED_TABLES =
      List.of(
          "dbservice_entity",
          "dashboard_service_entity",
          "pipeline_service_entity",
          "metadata_service_entity",
          "automations_workflow",
          "database_entity",
          "database_schema_entity",
          "entity_extension");

  /**
   * One per table, plus a second {@code entity_extension} statement. A version snapshot is a copy
   * of the entity, so the property is nested inside it; live profiler settings are stored as the
   * bare config under a {@code database.databaseProfilerConfig} extension, so there it sits at the
   * root. One statement cannot reach both.
   */
  private static final int BACKFILL_STATEMENTS = BACKFILLED_TABLES.size() + 1;

  private static final String CONNECTION = "connection";
  private static final String CONFIG = "config";
  private static final String STORAGE_CONFIG = "sampleDataStorageConfig";
  private static final String SERVICE_ENTITY_TYPE = "databaseService";
  private static final String SERVICE_TABLE = "dbservice_entity";
  private static final String VERSION_EXTENSION = "databaseService.version.0.1";
  private static final String PROFILER_EXTENSION = "database.databaseProfilerConfig";
  private static final String PROFILER_SCHEMA = "databaseProfilerConfig";
  private static final String SAMPLE_DATA_COUNT = "sampleDataCount";
  private static final String USERNAME = "username";
  private static final String CONNECTION_USERNAME = "migration-user";
  private static final String EXTENSION_TABLE = "entity_extension";

  @Test
  void migrationRemovesEveryStoredShapeAndTakesNothingElseWithIt(TestNamespace ns) {
    DatabaseService legacy = createSnowflakeService(ns, "legacy");
    DatabaseService hosted = createSnowflakeService(ns, "hosted");
    withBackfilledTables(
        handle -> {
          copyServiceRows(handle, legacy.getId(), hosted.getId());

          // Direct SQL, because the API would reject the shape it no longer has a schema for, which
          // is exactly how these rows came to exist: they were written before the property was
          // removed.
          injectStorageConfig(handle, legacy.getId(), LEGACY_CONFIG);
          injectStorageConfig(handle, hosted.getId(), "{}");

          assertThrows(
              JsonParsingException.class,
              () -> readConnectionConfig(serviceJson(handle, legacy.getId())),
              "precondition: the legacy row is what breaks on upgrade");
          assertThrows(
              JsonParsingException.class,
              () -> readConnectionConfig(serviceJson(handle, hosted.getId())),
              "precondition: so is the empty hosted row, now that the property is gone");

          runSampleDataStorageStatements(handle);

          assertRepaired(handle, legacy.getId(), "the legacy node is removed outright");
          assertRepaired(handle, hosted.getId(), "so is the empty hosted node");

          runSampleDataStorageStatements(handle);

          assertRepaired(handle, legacy.getId(), "re-running the migration changes nothing");
          assertRepaired(handle, hosted.getId(), "re-running the migration changes nothing");
        });
  }

  /** The holder is gone, the rest of the connection is not, and the row parses again. */
  private static void assertRepaired(Handle handle, UUID serviceId, String because) {
    String json = serviceJson(handle, serviceId);
    assertNull(storageConfigNode(json), because);
    assertEquals(
        CONNECTION_USERNAME,
        connectionField(json, USERNAME),
        "only the holder is removed, not the connection around it");
    assertDoesNotThrow(
        () -> readConnectionConfig(json),
        "and the repaired row deserializes against the tightened schema");
  }

  @Test
  void migrationRepairsVersionSnapshotsAndNotOnlyLiveRows(TestNamespace ns) {
    DatabaseService service = createSnowflakeService(ns, "versioned");
    withBackfilledTables(
        handle -> {
          copyServiceRows(handle, service.getId());
          insertLegacyVersionSnapshot(handle, service.getId());

          assertThrows(
              JsonParsingException.class,
              () -> readConnectionConfig(snapshotJson(handle, service.getId())),
              "precondition: the snapshot is what breaks GET .../versions/{version}");

          runSampleDataStorageStatements(handle);

          assertNull(
              storageConfigNode(snapshotJson(handle, service.getId())),
              "version history is repaired, not just the live row");
          assertDoesNotThrow(
              () -> readConnectionConfig(snapshotJson(handle, service.getId())),
              "and the repaired snapshot deserializes against the tightened schema");
        });
  }

  /**
   * Profiler settings never reach the entity row or a version snapshot: {@code
   * addDatabaseProfilerConfig} writes the config straight to {@code entity_extension}, and the
   * stored JSON is the config itself. The nested paths the other statements strip cannot reach it.
   */
  @Test
  void migrationStripsTheLiveProfilerSettingsRow() {
    UUID databaseId = UUID.randomUUID();
    withBackfilledTables(
        handle -> {
          insertLegacyProfilerConfig(handle, databaseId);

          assertNotNull(
              profilerConfigJson(handle, databaseId).get(STORAGE_CONFIG),
              "precondition: the live profiler row carries the removed property at its root");

          runSampleDataStorageStatements(handle);

          assertNull(
              profilerConfigJson(handle, databaseId).get(STORAGE_CONFIG),
              "the live profiler row is repaired, not only the service rows the other statements"
                  + " reach");
          assertEquals(
              12,
              profilerConfigJson(handle, databaseId).get(SAMPLE_DATA_COUNT).asInt(),
              "only the holder is removed, not the profiler settings around it");

          runSampleDataStorageStatements(handle);

          assertNull(
              profilerConfigJson(handle, databaseId).get(STORAGE_CONFIG),
              "re-running the migration changes nothing");
        });
  }

  /** A scratch database with every table the statements rewrite, as the server defines them. */
  private static void withBackfilledTables(Consumer<Handle> body) {
    ScratchDatabase.withDatabase(
        handle -> {
          ScratchTables.create(handle, BACKFILLED_TABLES.toArray(String[]::new));
          body.accept(handle);
        });
  }

  /**
   * Written as a row rather than through the API for the same reason as the snapshot above: the
   * shape predates the schema that would now reject it.
   */
  private static void insertLegacyProfilerConfig(Handle handle, UUID databaseId) {
    String json =
        "{\"sampleDataCount\":12,\"randomizedSample\":true,\"sampleDataStorageConfig\":{\"config\":"
            + LEGACY_CONFIG
            + "}}";
    insertExtension(handle, databaseId, PROFILER_EXTENSION, PROFILER_SCHEMA, json);
  }

  private static JsonNode profilerConfigJson(Handle handle, UUID databaseId) {
    return JsonUtils.readTree(extensionJson(handle, databaseId, PROFILER_EXTENSION));
  }

  private DatabaseService createSnowflakeService(TestNamespace ns, String suffix) {
    CreateDatabaseService request =
        new CreateDatabaseService()
            .withName(ns.prefix("sample_data_storage_" + suffix + "_" + ns.uniqueShortId()))
            .withServiceType(CreateDatabaseService.DatabaseServiceType.Snowflake)
            .withConnection(
                new DatabaseConnection()
                    .withConfig(
                        new SnowflakeConnection()
                            .withAccount("migration-test")
                            .withUsername(CONNECTION_USERNAME)
                            .withWarehouse("migration-warehouse")));
    return SdkClients.adminClient().databaseServices().create(request);
  }

  private static void injectStorageConfig(Handle handle, UUID serviceId, String config) {
    String json = JsonUtils.pojoToJson(withStorageConfig(serviceJson(handle, serviceId), config));
    handle
        .createUpdate(
            "UPDATE " + SERVICE_TABLE + " SET json = " + jsonBindExpression() + " WHERE id = :id")
        .bind("json", json)
        .bind("id", serviceId.toString())
        .execute();
  }

  /**
   * A snapshot can only hold the legacy shape because it was written before the schema was
   * tightened, so it goes in the same way the upgrade finds it: as a row, not through the API.
   */
  private static void insertLegacyVersionSnapshot(Handle handle, UUID serviceId) {
    String json =
        JsonUtils.pojoToJson(withStorageConfig(serviceJson(handle, serviceId), LEGACY_CONFIG));
    insertExtension(handle, serviceId, VERSION_EXTENSION, SERVICE_ENTITY_TYPE, json);
  }

  private static void insertExtension(
      Handle handle, UUID id, String extension, String jsonSchema, String json) {
    handle
        .createUpdate(
            "INSERT INTO "
                + EXTENSION_TABLE
                + " (id, extension, jsonSchema, json) VALUES (:id, :extension, :jsonSchema, "
                + jsonBindExpression()
                + ")")
        .bind("id", id.toString())
        .bind("extension", extension)
        .bind("jsonSchema", jsonSchema)
        .bind("json", json)
        .execute();
  }

  private static ObjectNode withStorageConfig(String entityJson, String config) {
    ObjectNode root = (ObjectNode) JsonUtils.readTree(entityJson);
    ObjectNode connectionConfig = (ObjectNode) root.get(CONNECTION).get(CONFIG);
    connectionConfig.set(
        STORAGE_CONFIG, JsonUtils.getObjectNode(CONFIG, JsonUtils.readTree(config)));
    return root;
  }

  /** Copies the service rows the API wrote, so the test rewrites the copies, not the live rows. */
  private static void copyServiceRows(Handle handle, UUID... serviceIds) {
    ScratchTables.copyRows(
        handle, SERVICE_TABLE, "id", Stream.of(serviceIds).map(UUID::toString).toList());
  }

  private static String serviceJson(Handle handle, UUID serviceId) {
    return handle
        .createQuery("SELECT json FROM " + SERVICE_TABLE + " WHERE id = :id")
        .bind("id", serviceId.toString())
        .mapTo(String.class)
        .one();
  }

  private static String snapshotJson(Handle handle, UUID serviceId) {
    return extensionJson(handle, serviceId, VERSION_EXTENSION);
  }

  private static String extensionJson(Handle handle, UUID id, String extension) {
    return handle
        .createQuery(
            "SELECT json FROM " + EXTENSION_TABLE + " WHERE id = :id AND extension = :extension")
        .bind("id", id.toString())
        .bind("extension", extension)
        .mapTo(String.class)
        .one();
  }

  private static SnowflakeConnection readConnectionConfig(String entityJson) {
    JsonNode config = JsonUtils.readTree(entityJson).get(CONNECTION).get(CONFIG);
    return JsonUtils.readValue(JsonUtils.pojoToJson(config), SnowflakeConnection.class);
  }

  private static JsonNode storageConfigNode(String entityJson) {
    return JsonUtils.readTree(entityJson).get(CONNECTION).get(CONFIG).get(STORAGE_CONFIG);
  }

  private static String connectionField(String entityJson, String field) {
    return JsonUtils.readTree(entityJson).get(CONNECTION).get(CONFIG).get(field).asText();
  }

  /** Postgres stores the entity as JSONB, so the bound string needs an explicit cast. */
  private static String jsonBindExpression() {
    return ScratchDatabase.dialect() == ConnectionType.POSTGRES ? "CAST(:json AS JSONB)" : ":json";
  }

  private static void runSampleDataStorageStatements(Handle handle) {
    ConnectionType dialect = ScratchDatabase.dialect();
    List<String> statements =
        MigrationFile.parseSQLFile(
                migrationFile(dialect == ConnectionType.POSTGRES ? "postgres" : "mysql").toFile(),
                dialect)
            .stream()
            .filter(sql -> sql.contains(STORAGE_CONFIG))
            .toList();
    assertEquals(
        BACKFILL_STATEMENTS,
        statements.size(),
        "one statement per table the removed property can reach, plus the live profiler row");
    statements.forEach(handle::execute);
  }

  private static Path migrationFile(String dialect) {
    Path file =
        Path.of(
            "bootstrap",
            "sql",
            "migrations",
            "native",
            "2.1.0",
            dialect,
            "postDataMigrationSQLScript.sql");
    return Files.exists(file) ? file : Path.of("..").resolve(file);
  }
}
