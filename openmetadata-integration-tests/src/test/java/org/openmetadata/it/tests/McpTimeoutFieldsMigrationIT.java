package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.schema.api.configuration.MCPConfiguration;
import org.openmetadata.schema.exception.JsonParsingException;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.migration.utils.MigrationFile;

/**
 * The 2.2.0 upgrade path for the removed MCP connect and read timeouts
 * (ADR:2026-12-16-sso-provider-calls-have-their-own-timeouts).
 *
 * <p>Every stored MCP setting carries both fields, because the generated class wrote their
 * defaults, and the schema forbids unknown properties, so the setting stops loading on upgrade
 * until the migration strips them. Its deployment snapshot holds copies too: {@code values}, and
 * {@code meta.previousStored}, which is written back when the setting leaves ENV mode.
 *
 * <p>Isolated: the test parks the stored setting in its pre-upgrade shape, which no server reads.
 */
@Isolated
public class McpTimeoutFieldsMigrationIT {

  private static final String CONFIG_TYPE = "mcpConfiguration";
  private static final String CONNECT_TIMEOUT = "connectTimeout";
  private static final String READ_TIMEOUT = "readTimeout";
  private static final int LEGACY_TIMEOUT = 30000;
  private static final String VALUES = "values";
  private static final String META = "meta";
  private static final String PREVIOUS_STORED = "previousStored";
  private static final String APPLIED_JSON_HASH = "appliedJsonHash";

  @Test
  void migrationStripsTheTimeoutsFromTheSettingAndItsSnapshot() {
    StoredRow original = readRow();
    assertNotNull(original, "precondition: the server stored an MCP setting");
    ObjectNode legacy = withTimeouts(JsonUtils.readTree(original.json()));
    try {
      writeLegacyRow(legacy);
      assertThrows(
          JsonParsingException.class,
          () -> JsonUtils.readValue(readRow().json(), MCPConfiguration.class),
          "precondition: the stored setting no longer loads before the migration");

      runMigration();
      assertRepaired(original);

      runMigration();
      assertRepaired(original);
    } finally {
      restore(original);
    }
  }

  /** The timeouts are gone from the setting and its snapshot, and nothing else is. */
  private void assertRepaired(StoredRow original) {
    StoredRow row = readRow();
    assertEquals(JsonUtils.readTree(original.json()), JsonUtils.readTree(row.json()));
    assertDoesNotThrow(() -> JsonUtils.readValue(row.json(), MCPConfiguration.class));
    JsonNode snapshot = JsonUtils.readTree(row.snapshot());
    assertNoTimeouts(snapshot.get(VALUES), "the snapshot's applied values");
    assertNoTimeouts(snapshot.get(META).get(PREVIOUS_STORED), "the value kept for leaving ENV");
    assertEquals(
        JsonUtils.readTree(original.json()),
        snapshot.get(META).get(PREVIOUS_STORED),
        "previousStored keeps its other fields");
    assertEquals(
        storedJsonHash(),
        snapshot.get(META).get(APPLIED_JSON_HASH).asText(),
        "the snapshot still marks the stored value as the reconciliation's");
  }

  private static void assertNoTimeouts(JsonNode node, String where) {
    assertFalse(node.has(CONNECT_TIMEOUT), where + " still has connectTimeout");
    assertFalse(node.has(READ_TIMEOUT), where + " still has readTimeout");
  }

  private static ObjectNode withTimeouts(JsonNode setting) {
    ObjectNode legacy = ((ObjectNode) setting).deepCopy();
    legacy.put(CONNECT_TIMEOUT, LEGACY_TIMEOUT);
    legacy.put(READ_TIMEOUT, LEGACY_TIMEOUT);
    return legacy;
  }

  /** The snapshot the reconciliation wrote, its hash filled in by the database as it would be. */
  private static ObjectNode legacySnapshot(ObjectNode legacy) {
    ObjectNode snapshot = JsonUtils.getObjectNode();
    snapshot.set(VALUES, legacy.deepCopy());
    ObjectNode meta = snapshot.putObject(META);
    meta.put("mode", "ENV");
    meta.set(PREVIOUS_STORED, legacy.deepCopy());
    return snapshot;
  }

  private static boolean isPostgres() {
    return TestSuiteBootstrap.getConnectionType() == ConnectionType.POSTGRES;
  }

  private static String hashOfStoredJson() {
    return isPostgres() ? "md5(CAST(json AS TEXT))" : "SHA2(CAST(json AS CHAR), 256)";
  }

  /**
   * Written as a row, because the API would refuse the removed fields: that is how these rows came
   * to exist, written before the schema lost them.
   */
  private static void writeLegacyRow(ObjectNode legacy) {
    String sql =
        isPostgres()
            ? "UPDATE openmetadata_settings SET json = CAST(:json AS JSONB), "
                + "deployment_snapshot = jsonb_set(CAST(:snapshot AS JSONB), "
                + "'{meta,appliedJsonHash}', to_jsonb(md5(CAST(CAST(:json AS JSONB) AS TEXT)))) "
                + "WHERE configType = :configType"
            : "UPDATE openmetadata_settings SET json = :json, "
                + "deployment_snapshot = JSON_SET(CAST(:snapshot AS JSON), "
                + "'$.meta.appliedJsonHash', SHA2(CAST(json AS CHAR), 256)) "
                + "WHERE configType = :configType";
    TestSuiteBootstrap.getJdbi()
        .useHandle(
            handle ->
                handle
                    .createUpdate(sql)
                    .bind("json", legacy.toString())
                    .bind("snapshot", legacySnapshot(legacy).toString())
                    .bind("configType", CONFIG_TYPE)
                    .execute());
  }

  private static void restore(StoredRow original) {
    String json = isPostgres() ? "CAST(:json AS JSONB)" : ":json";
    String snapshot = isPostgres() ? "CAST(:snapshot AS JSONB)" : ":snapshot";
    TestSuiteBootstrap.getJdbi()
        .useHandle(
            handle ->
                handle
                    .createUpdate(
                        "UPDATE openmetadata_settings SET json = "
                            + json
                            + ", deployment_snapshot = "
                            + snapshot
                            + " WHERE configType = :configType")
                    .bind("json", original.json())
                    .bind("snapshot", original.snapshot())
                    .bind("configType", CONFIG_TYPE)
                    .execute());
  }

  private static StoredRow readRow() {
    return TestSuiteBootstrap.getJdbi()
        .withHandle(
            handle ->
                handle
                    .createQuery(
                        "SELECT json, deployment_snapshot FROM openmetadata_settings "
                            + "WHERE configType = :configType")
                    .bind("configType", CONFIG_TYPE)
                    .map((rs, ctx) -> new StoredRow(rs.getString(1), rs.getString(2)))
                    .findOne()
                    .orElse(null));
  }

  private static String storedJsonHash() {
    return TestSuiteBootstrap.getJdbi()
        .withHandle(
            handle ->
                handle
                    .createQuery(
                        "SELECT "
                            + hashOfStoredJson()
                            + " FROM openmetadata_settings WHERE configType = :configType")
                    .bind("configType", CONFIG_TYPE)
                    .mapTo(String.class)
                    .one());
  }

  private static void runMigration() {
    List<String> statements =
        MigrationFile.parseSQLFile(
                migrationFile(isPostgres() ? "postgres" : "mysql").toFile(),
                TestSuiteBootstrap.getConnectionType())
            .stream()
            .filter(sql -> sql.contains(CONNECT_TIMEOUT))
            .toList();
    assertEquals(1, statements.size(), "one statement repairs the setting and its snapshot");
    TestSuiteBootstrap.getJdbi().useHandle(handle -> statements.forEach(handle::execute));
  }

  private static Path migrationFile(String dialect) {
    Path file =
        Path.of(
            "bootstrap",
            "sql",
            "migrations",
            "native",
            "2.2.0",
            dialect,
            "postDataMigrationSQLScript.sql");
    return Files.exists(file) ? file : Path.of("..").resolve(file);
  }

  private record StoredRow(String json, String snapshot) {}
}
