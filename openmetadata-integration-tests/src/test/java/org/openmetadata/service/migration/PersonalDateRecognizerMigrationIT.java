package org.openmetadata.service.migration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import org.jdbi.v3.core.Handle;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.it.tests.migration.ScratchDatabasePerTest;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.OpenMetadataApplicationConfig;
import org.openmetadata.service.jdbi3.MigrationDAO;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.migration.api.MigrationProcessImpl;
import org.openmetadata.service.migration.utils.MigrationFile;
import org.openmetadata.service.migration.utils.v212.PersonalDateRecognizerMigration;
import org.openmetadata.service.util.FullyQualifiedName;

@ExtendWith(ScratchDatabasePerTest.class)
class PersonalDateRecognizerMigrationIT {
  private static final String MYSQL = "mysql";
  private static final String TARGET = "PII.NonSensitive";

  @ParameterizedTest
  @MethodSource("org.openmetadata.it.tests.migration.ScratchDatabasePerTest#laneDialect")
  void nativeMigrationReplacesOnlyTheStoredDefaultAndKeepsFeedback(final String dialect)
      throws ReflectiveOperationException {
    try (Handle handle = ScratchDatabasePerTest.jdbi().open()) {
      createTagTable(handle, dialect);
      final ObjectNode before = legacyTag();
      insert(handle, dialect, TARGET, before);
      insert(handle, dialect, "PII.Sensitive", before);
      final ObjectNode expected = before.deepCopy();
      final ObjectNode date = (ObjectNode) expected.path("recognizers").get(0);
      date.put("displayName", "Personal Date Recognizer");
      date.put("description", "Recognize actual dates with personal-date context.");
      ((ObjectNode) date.path("recognizerConfig")).put("name", "PersonalDateRecognizer");
      ((ObjectNode) expected.path("recognizers").get(1).path("recognizerConfig"))
          .set("supportedEntities", JsonUtils.readTree("[\"NRP\",\"LOCATION\"]"));

      final MigrationProcessImpl migration = nativeMigration(handle, dialect);
      migration.runDataMigration();

      assertEquals(expected, stored(handle, TARGET));
      assertEquals(before, stored(handle, "PII.Sensitive"));
      PersonalDateRecognizerMigration.migrate(handle, connectionType(dialect));
      assertEquals(expected, stored(handle, TARGET), "replaying the row transform is idempotent");
      ((ObjectNode) expected.path("recognizers").get(0).path("recognizerConfig"))
          .put("name", "DateRecognizer");
      write(handle, dialect, TARGET, expected);
      migration.runDataMigration();
      assertEquals(
          expected, stored(handle, TARGET), "the native step marker prevents reapplication");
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
    final MigrationDAO migrationDAO = mock(MigrationDAO.class);
    final Set<String> completed = new HashSet<>();
    when(migrationDAO.getSqlQuery(anyString(), anyString()))
        .thenAnswer(
            invocation -> {
              final String marker = invocation.getArgument(1);
              return !marker.endsWith(":" + PersonalDateRecognizerMigration.STEP_NAME)
                      || completed.contains(marker)
                  ? "already applied"
                  : null;
            });
    doAnswer(invocation -> completed.add(invocation.getArgument(2)))
        .when(migrationDAO)
        .upsertServerMigrationSQL(anyString(), anyString(), anyString());
    final MigrationFile file =
        new MigrationFile(
            repositoryRoot().resolve("bootstrap/sql/migrations/native/2.1.2").toFile(),
            migrationDAO,
            connectionType(dialect),
            new OpenMetadataApplicationConfig(),
            false);
    final MigrationProcessImpl migration =
        (MigrationProcessImpl)
            Class.forName(file.getMigrationProcessClassName())
                .getConstructor(MigrationFile.class)
                .newInstance(file);
    setField(migration, "handle", handle);
    setField(migration, "migrationDAO", migrationDAO);
    return migration;
  }

  private static void setField(
      final MigrationProcessImpl migration, final String name, final Object value)
      throws ReflectiveOperationException {
    final Field field = MigrationProcessImpl.class.getDeclaredField(name);
    field.setAccessible(true);
    field.set(migration, value);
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
                  "supportedEntities":["DATE_TIME","NRP","LOCATION"],"context":["city"]}}
             ]}
            """);
  }
}
