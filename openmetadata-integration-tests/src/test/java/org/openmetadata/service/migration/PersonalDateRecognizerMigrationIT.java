package org.openmetadata.service.migration;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.jdbi.v3.core.Handle;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.it.tests.migration.ScratchDatabasePerTest;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.OpenMetadataApplicationConfig;
import org.openmetadata.service.jdbi3.MigrationDAO;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.migration.api.MigrationProcessImpl;
import org.openmetadata.service.migration.api.MigrationWorkflow;
import org.openmetadata.service.migration.utils.MigrationFile;
import org.openmetadata.service.migration.utils.v220.DisplayNameSortKeys;
import org.openmetadata.service.migration.utils.v220.PersonalDateRecognizerMigration;
import org.openmetadata.service.util.FullyQualifiedName;

@ExtendWith(ScratchDatabasePerTest.class)
class PersonalDateRecognizerMigrationIT {
  private static final String MYSQL = "mysql";
  private static final String TARGET = "PII.NonSensitive";
  private static final String VERSION = "2.2.0";
  private static final String ORIGINAL_STEP_MARKER =
      "data-migration-step:2.2.0:replaceNonSensitiveDateRecognizer";

  @TempDir Path migrationScripts;

  @ParameterizedTest
  @MethodSource("org.openmetadata.it.tests.migration.ScratchDatabasePerTest#laneDialect")
  void nativeMigrationReplacesOnlyTheStoredDefaultAndKeepsFeedback(final String dialect)
      throws ReflectiveOperationException {
    try (Handle handle = ScratchDatabasePerTest.jdbi().open()) {
      createTagTable(handle, dialect);
      createNativeMigrationTables(handle, dialect);
      final ObjectNode before = savedDateRuleWithEmptyEntities();
      insert(handle, dialect, TARGET, before);
      insert(handle, dialect, "PII.Sensitive", before);
      final ObjectNode expected = before.deepCopy();
      updateExpectedDateRule(expected);
      ((ObjectNode) expected.path("recognizers").get(1).path("recognizerConfig"))
          .set("supportedEntities", JsonUtils.readTree("[\"NRP\",\"LOCATION\"]"));

      final MigrationProcessImpl migration = nativeMigration(handle, dialect);
      migration.runDataMigration();

      assertEquals(expected, stored(handle, TARGET));
      assertEquals(before, stored(handle, "PII.Sensitive"));
      PersonalDateRecognizerMigration.migrate(handle, connectionType(dialect));
      assertEquals(expected, stored(handle, TARGET), "replaying the row transform is idempotent");
      write(handle, dialect, TARGET, before);
      migration.runDataMigration();
      assertEquals(before, stored(handle, TARGET), "both native markers prevent reapplication");
    }
  }

  @ParameterizedTest
  @MethodSource("org.openmetadata.it.tests.migration.ScratchDatabasePerTest#laneDialect")
  void workflowSelectsTheRepairAfterTheOriginalStepAlreadyRan(final String dialect)
      throws ReflectiveOperationException, IOException {
    try (Handle handle = ScratchDatabasePerTest.jdbi().open()) {
      createTagTable(handle, dialect);
      createNativeMigrationTables(handle, dialect);
      final MigrationDAO migrationDAO = handle.attach(MigrationDAO.class);
      seedPriorMigrationHistory(handle, migrationDAO);
      final MigrationWorkflow workflow = workflow(dialect);
      workflow.loadMigrations();
      final IllegalStateException pending =
          assertThrows(IllegalStateException.class, workflow::validateMigrationsForServer);
      assertTrue(pending.getMessage().contains(VERSION));
      final ObjectNode before = savedDateRuleWithEmptyEntities();
      insert(handle, dialect, TARGET, before);
      final ObjectNode expected = before.deepCopy();
      updateExpectedDateRule(expected);

      final MigrationProcessImpl migration = nativeMigration(handle, dialect);
      migration.runDataMigration();
      assertEquals(expected, stored(handle, TARGET), "only the date rule is corrected");
      assertEquals(
          "original step completed", migrationDAO.getSqlQuery(VERSION, ORIGINAL_STEP_MARKER));
      assertNotNull(
          migrationDAO.getSqlQuery(
              VERSION,
              "data-migration-step:"
                  + VERSION
                  + ":"
                  + PersonalDateRecognizerMigration.EMPTY_ENTITIES_STEP_NAME));
      migrationDAO.upsertServerMigrationSQL(
          VERSION, "current data migration completed", migration.getDataMigrationIdentity());
      workflow.loadMigrations();
      assertDoesNotThrow(workflow::validateMigrationsForServer);

      write(handle, dialect, TARGET, before);
      migration.runDataMigration();
      assertEquals(before, stored(handle, TARGET), "the corrective step runs once");
    }
  }

  @ParameterizedTest
  @MethodSource("org.openmetadata.it.tests.migration.ScratchDatabasePerTest#laneDialect")
  void independentChangesPreserveCustomDateConfigurationAndSkipDeletedTags(final String dialect) {
    try (Handle handle = ScratchDatabasePerTest.jdbi().open()) {
      createTagTable(handle, dialect);
      final ObjectNode custom = legacyTag();
      ((ObjectNode) custom.path("recognizers").get(0).path("recognizerConfig"))
          .set("context", JsonUtils.readTree("[\"appointment\"]"));
      final ObjectNode expected = custom.deepCopy();
      ((ObjectNode) expected.path("recognizers").get(1).path("recognizerConfig"))
          .set("supportedEntities", JsonUtils.readTree("[\"NRP\",\"LOCATION\"]"));
      insert(handle, dialect, TARGET, custom);

      PersonalDateRecognizerMigration.migrate(handle, connectionType(dialect));

      assertEquals(expected, stored(handle, TARGET));
      final ObjectNode deleted = legacyTag();
      deleted.put("deleted", true);
      write(handle, dialect, TARGET, deleted);
      PersonalDateRecognizerMigration.migrate(handle, connectionType(dialect));
      assertEquals(deleted, stored(handle, TARGET));
    }
  }

  private static void seedPriorMigrationHistory(
      final Handle handle, final MigrationDAO migrationDAO) {
    migrationDAO.upsertServerMigrationSQL(VERSION, "original step completed", ORIGINAL_STEP_MARKER);
    // A prior build's opaque fingerprint must not suppress the changed migration class.
    final String priorIdentity = "0".repeat(64);
    migrationDAO.upsertServerMigrationSQL(VERSION, "prior data migration completed", priorIdentity);
    handle.execute("CREATE TABLE SERVER_CHANGE_LOG (version VARCHAR(32) PRIMARY KEY)");
    handle.execute("INSERT INTO SERVER_CHANGE_LOG (version) VALUES (?)", VERSION);
  }

  private static void createTagTable(final Handle handle, final String dialect) {
    final String jsonType = MYSQL.equals(dialect) ? "JSON" : "JSONB";
    handle.execute(
        "CREATE TABLE tag (fqnHash VARCHAR(768) NOT NULL PRIMARY KEY, json "
            + jsonType
            + " NOT NULL)");
  }

  private static void insert(
      final Handle handle, final String dialect, final String fqn, final JsonNode tag) {
    handle
        .createUpdate("INSERT INTO tag (fqnHash, json) VALUES (:hash, " + jsonBind(dialect) + ")")
        .bind("hash", FullyQualifiedName.buildHash(fqn))
        .bind("json", tag.toString())
        .execute();
  }

  private static void write(
      final Handle handle, final String dialect, final String fqn, final JsonNode tag) {
    handle
        .createUpdate("UPDATE tag SET json = " + jsonBind(dialect) + " WHERE fqnHash = :hash")
        .bind("hash", FullyQualifiedName.buildHash(fqn))
        .bind("json", tag.toString())
        .execute();
  }

  private static JsonNode stored(final Handle handle, final String fqn) {
    return JsonUtils.readTree(
        handle
            .createQuery("SELECT json FROM tag WHERE fqnHash = :hash")
            .bind("hash", FullyQualifiedName.buildHash(fqn))
            .mapTo(String.class)
            .one());
  }

  private static String jsonBind(final String dialect) {
    return MYSQL.equals(dialect) ? ":json" : "CAST(:json AS JSONB)";
  }

  private static ConnectionType connectionType(final String dialect) {
    return MYSQL.equals(dialect) ? ConnectionType.MYSQL : ConnectionType.POSTGRES;
  }

  private static MigrationProcessImpl nativeMigration(final Handle handle, final String dialect)
      throws ReflectiveOperationException {
    final MigrationFile file =
        new MigrationFile(
            repositoryRoot().resolve("bootstrap/sql/migrations/native").resolve(VERSION).toFile(),
            handle.attach(MigrationDAO.class),
            connectionType(dialect),
            new OpenMetadataApplicationConfig(),
            false);
    final MigrationProcessImpl migration =
        (MigrationProcessImpl)
            Class.forName(file.getMigrationProcessClassName())
                .getConstructor(MigrationFile.class)
                .newInstance(file);
    migration.initialize(handle, ScratchDatabasePerTest.jdbi());
    return migration;
  }

  private static void createNativeMigrationTables(final Handle handle, final String dialect) {
    final String jsonType = MYSQL.equals(dialect) ? "JSON" : "JSONB";
    handle.execute(
        "CREATE TABLE openmetadata_settings (configType VARCHAR(256) PRIMARY KEY, json "
            + jsonType
            + " NOT NULL)");
    handle.execute(
        "CREATE TABLE policy_entity (id VARCHAR(36) PRIMARY KEY, name VARCHAR(256) NOT NULL, json "
            + jsonType
            + " NOT NULL)");
    createNativeEntityTable(handle, "mcp_server_entity", jsonType);
    createNativeEntityTable(handle, "llm_model_entity", jsonType);
    createNativeEntityTable(handle, "ai_application_entity", jsonType);
    DisplayNameSortKeys.TABLES.forEach(table -> createNativeEntityTable(handle, table, jsonType));
    handle.execute(
        """
        CREATE TABLE SERVER_MIGRATION_SQL_LOGS (
          version VARCHAR(32) NOT NULL,
          sqlStatement VARCHAR(10000) NOT NULL,
          checksum VARCHAR(256) PRIMARY KEY,
          executedAt TIMESTAMP NOT NULL
        )
        """);
  }

  private static void createNativeEntityTable(
      final Handle handle, final String table, final String jsonType) {
    handle.execute(
        "CREATE TABLE " + table + " (id VARCHAR(36) PRIMARY KEY, json " + jsonType + " NOT NULL)");
  }

  private MigrationWorkflow workflow(final String dialect) throws IOException {
    // Isolate Java reprocessing from unrelated SQL upgrades on the minimal scratch schema.
    final Path databaseScripts = migrationScripts.resolve(VERSION).resolve(dialect);
    Files.createDirectories(databaseScripts);
    Files.writeString(databaseScripts.resolve("schemaChanges.sql"), "");
    Files.writeString(databaseScripts.resolve("postDataMigrationSQLScript.sql"), "");
    return new MigrationWorkflow(
        ScratchDatabasePerTest.jdbi(),
        migrationScripts.toString(),
        connectionType(dialect),
        "",
        "",
        new OpenMetadataApplicationConfig(),
        false);
  }

  private static ObjectNode savedDateRuleWithEmptyEntities() {
    final ObjectNode tag = legacyTag();
    final ObjectNode config = (ObjectNode) tag.path("recognizers").get(0).path("recognizerConfig");
    config.put("supportedLanguage", "en").putArray("supportedEntities");
    config.putArray("context");
    return tag;
  }

  private static void updateExpectedDateRule(final ObjectNode tag) {
    final ObjectNode date = (ObjectNode) tag.path("recognizers").get(0);
    date.put("displayName", "Personal Date Recognizer");
    date.put("description", "Recognize actual dates with personal-date context.");
    ((ObjectNode) date.path("recognizerConfig")).put("name", "PersonalDateRecognizer");
  }

  private static Path repositoryRoot() {
    Path root = Path.of("").toAbsolutePath();
    while (root != null && !Files.isDirectory(root.resolve("bootstrap/sql/migrations"))) {
      root = root.getParent();
    }
    if (root == null) {
      throw new IllegalStateException("Cannot find native migration scripts");
    }
    return root;
  }

  private static ObjectNode legacyTag() {
    return (ObjectNode)
        JsonUtils.readTree(
            """
            {"id":"00000000-0000-0000-0000-000000000001","name":"NonSensitive",
             "description":"Non-sensitive personal data","fullyQualifiedName":"PII.NonSensitive",
             "disabled":true,"updatedBy":"admin",
             "autoClassificationEnabled":false,"version":1.2,"updatedAt":1234,
             "recognizers":[
               {"id":"00000000-0000-0000-0000-000000000002","name":"DateRecognizer","displayName":"Date Recognizer",
                "description":"Recognize date using regex.","enabled":false,"isSystemDefault":true,
                "confidenceThreshold":0.9,"target":"content",
                "exceptionList":[{"entityLink":"<#E::table::service.db.schema.table::columns::birth_date>","reason":"keep feedback"}],
                "recognizerConfig":{"type":"predefined","name":"DateRecognizer"}},
               {"id":"00000000-0000-0000-0000-000000000003","name":"SpacyRecognizer","isSystemDefault":true,
                "recognizerConfig":{"type":"predefined","name":"SpacyRecognizer",
                  "supportedEntities":["DATE_TIME","NRP","LOCATION"]}}
             ]}
            """);
  }
}
