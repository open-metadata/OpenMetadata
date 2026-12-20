package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.util.OssTestServer;
import org.openmetadata.schema.api.configuration.MCPConfiguration;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.migration.utils.MigrationFile;

/**
 * The 2.2.0 upgrade path for the removed MCP connect and read timeouts
 * (ADR:2026-12-16-sso-provider-calls-have-their-own-timeouts).
 *
 * <p>Every stored MCP setting carries both fields, because the generated class wrote their
 * defaults. 2.2 keeps them in the schema, deprecated, so the setting still loads, and strips them
 * so the later removal does not leave rows that no longer load. Its deployment snapshot holds
 * copies too: {@code values}, and {@code meta.previousStored}, which is written back when the
 * setting leaves ENV mode.
 *
 * <p>Each case copies the server's stored MCP setting into a settings table of its own and runs the
 * shipped statement against that copy, with only the table name changed, so the server's row is
 * never in its pre-upgrade shape and the cases run concurrently with every other class.
 */
public class McpTimeoutFieldsMigrationIT {

  private static final String CONFIG_TYPE = "mcpConfiguration";
  private static final String SETTINGS_TABLE = "openmetadata_settings";
  private static final String CONNECT_TIMEOUT = "connectTimeout";
  private static final String READ_TIMEOUT = "readTimeout";
  private static final int LEGACY_TIMEOUT = 30000;
  private static final String VALUES = "values";
  private static final String META = "meta";
  private static final String PREVIOUS_STORED = "previousStored";
  private static final String APPLIED_JSON_HASH = "appliedJsonHash";
  private static final String STALE_HASH_VALUE = "hash-of-an-earlier-value";

  private final String copy =
      "it_" + SETTINGS_TABLE + "_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);

  /**
   * The snapshot shapes a stored MCP setting can carry. Most rows hold the seed shape: the
   * reconciliation that first stored the setting writes a null hash and no previousStored.
   */
  enum Snapshot {
    /** Written by a later reconciliation: the hash marks the stored value as its own. */
    RECONCILED,
    /** Written by the first start: no hash and no previousStored yet. */
    SEED,
    /** The stored value changed through the API after the reconciliation that hashed it. */
    STALE_HASH,
    /** A row no reconciliation has touched. */
    NONE
  }

  @BeforeEach
  void copyTheStoredSetting() {
    assumeFalse(OssTestServer.isExternalMode(), "Reads the embedded server's settings rows");
    TestSuiteBootstrap.getJdbi()
        .useHandle(
            handle -> {
              handle.execute(
                  isPostgres()
                      ? "CREATE TABLE " + copy + " (LIKE " + SETTINGS_TABLE + " INCLUDING ALL)"
                      : "CREATE TABLE " + copy + " LIKE " + SETTINGS_TABLE);
              handle
                  .createUpdate(
                      "INSERT INTO "
                          + copy
                          + " (configType, json, deployment_snapshot) SELECT configType, json,"
                          + " deployment_snapshot FROM "
                          + SETTINGS_TABLE
                          + " WHERE configType = :configType")
                  .bind("configType", CONFIG_TYPE)
                  .execute();
            });
  }

  @AfterEach
  void dropTheCopy() {
    TestSuiteBootstrap.getJdbi()
        .useHandle(handle -> handle.execute("DROP TABLE IF EXISTS " + copy));
  }

  @ParameterizedTest
  @EnumSource(Snapshot.class)
  void migrationStripsTheTimeoutsFromTheSettingAndItsSnapshot(final Snapshot shape) {
    final StoredRow original = readRow();
    assertNotNull(original, "precondition: the server stored an MCP setting");
    final ObjectNode legacy = withTimeouts(JsonUtils.readTree(original.json()));
    writeLegacyRow(legacy, shape);
    assertEquals(legacy, JsonUtils.readTree(readRow().json()), "precondition: legacy row stored");

    runMigration();
    assertRepaired(original, shape);

    runMigration();
    assertRepaired(original, shape);
  }

  /** The timeouts are gone from the setting and its snapshot, and nothing else is. */
  private void assertRepaired(final StoredRow original, final Snapshot shape) {
    final StoredRow row = readRow();
    final ObjectNode expected = ((ObjectNode) JsonUtils.readTree(original.json())).deepCopy();
    expected.remove(CONNECT_TIMEOUT);
    expected.remove(READ_TIMEOUT);
    assertEquals(expected, JsonUtils.readTree(row.json()));
    assertDoesNotThrow(() -> JsonUtils.readValue(row.json(), MCPConfiguration.class));
    if (shape == Snapshot.NONE) {
      assertNull(row.snapshot(), "a row with no snapshot keeps none");
    } else {
      final JsonNode snapshot = JsonUtils.readTree(row.snapshot());
      assertEquals(expected, snapshot.get(VALUES), "the applied values lose only the timeouts");
      assertEquals(
          shape == Snapshot.SEED ? NullNode.getInstance() : expected,
          snapshot.get(META).get(PREVIOUS_STORED),
          "the value kept for leaving ENV loses only the timeouts");
      assertEquals(
          expectedHash(shape), snapshot.get(META).get(APPLIED_JSON_HASH), "appliedJsonHash");
    }
  }

  /** Only a hash that marked the old stored value follows it to the new one. */
  private JsonNode expectedHash(final Snapshot shape) {
    return switch (shape) {
      case RECONCILED -> TextNode.valueOf(storedJsonHash());
      case STALE_HASH -> TextNode.valueOf(STALE_HASH_VALUE);
      case SEED, NONE -> NullNode.getInstance();
    };
  }

  private static ObjectNode withTimeouts(final JsonNode setting) {
    final ObjectNode legacy = ((ObjectNode) setting).deepCopy();
    legacy.put(CONNECT_TIMEOUT, LEGACY_TIMEOUT);
    legacy.put(READ_TIMEOUT, LEGACY_TIMEOUT);
    return legacy;
  }

  /** A snapshot of {@code shape} over the legacy value; RECONCILED gets its hash in SQL. */
  private static String legacySnapshot(final ObjectNode legacy, final Snapshot shape) {
    final ObjectNode snapshot = JsonUtils.getObjectNode();
    snapshot.set(VALUES, legacy.deepCopy());
    final ObjectNode meta = snapshot.putObject(META);
    meta.put("mode", "ENV");
    meta.set(PREVIOUS_STORED, shape == Snapshot.SEED ? NullNode.getInstance() : legacy.deepCopy());
    meta.set(
        APPLIED_JSON_HASH,
        shape == Snapshot.STALE_HASH ? TextNode.valueOf(STALE_HASH_VALUE) : NullNode.getInstance());
    return shape == Snapshot.NONE ? null : snapshot.toString();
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
  private void writeLegacyRow(final ObjectNode legacy, final Snapshot shape) {
    final String json = isPostgres() ? "CAST(:json AS JSONB)" : ":json";
    final String snapshot = isPostgres() ? "CAST(:snapshot AS JSONB)" : "CAST(:snapshot AS JSON)";
    TestSuiteBootstrap.getJdbi()
        .useHandle(
            handle -> {
              handle
                  .createUpdate(
                      "UPDATE "
                          + copy
                          + " SET json = "
                          + json
                          + ", deployment_snapshot = "
                          + snapshot
                          + " WHERE configType = :configType")
                  .bind("json", legacy.toString())
                  .bind("snapshot", legacySnapshot(legacy, shape))
                  .bind("configType", CONFIG_TYPE)
                  .execute();
              if (shape == Snapshot.RECONCILED) {
                handle.createUpdate(markReconciledSql()).bind("configType", CONFIG_TYPE).execute();
              }
            });
  }

  /** Sets appliedJsonHash to the stored value's hash, as the reconciliation's write does. */
  private String markReconciledSql() {
    return isPostgres()
        ? "UPDATE "
            + copy
            + " SET deployment_snapshot = jsonb_set(deployment_snapshot, "
            + "'{meta,appliedJsonHash}', to_jsonb(md5(CAST(json AS TEXT)))) "
            + "WHERE configType = :configType"
        : "UPDATE "
            + copy
            + " SET deployment_snapshot = JSON_SET(deployment_snapshot, "
            + "'$.meta.appliedJsonHash', SHA2(CAST(json AS CHAR), 256)) "
            + "WHERE configType = :configType";
  }

  private StoredRow readRow() {
    return TestSuiteBootstrap.getJdbi()
        .withHandle(
            handle ->
                handle
                    .createQuery(
                        "SELECT json, deployment_snapshot FROM "
                            + copy
                            + " WHERE configType = :configType")
                    .bind("configType", CONFIG_TYPE)
                    .map((rs, ctx) -> new StoredRow(rs.getString(1), rs.getString(2)))
                    .findOne()
                    .orElse(null));
  }

  private String storedJsonHash() {
    return TestSuiteBootstrap.getJdbi()
        .withHandle(
            handle ->
                handle
                    .createQuery(
                        "SELECT "
                            + hashOfStoredJson()
                            + " FROM "
                            + copy
                            + " WHERE configType = :configType")
                    .bind("configType", CONFIG_TYPE)
                    .mapTo(String.class)
                    .one());
  }

  private void runMigration() {
    final List<String> statements =
        MigrationFile.parseSQLFile(
                migrationFile(isPostgres() ? "postgres" : "mysql").toFile(),
                TestSuiteBootstrap.getConnectionType())
            .stream()
            .filter(sql -> sql.contains(CONNECT_TIMEOUT))
            .toList();
    assertEquals(1, statements.size(), "one statement repairs the setting and its snapshot");
    final String onCopy =
        statements.getFirst().replaceAll("\\bUPDATE " + SETTINGS_TABLE + "\\b", "UPDATE " + copy);
    assertNotEquals(statements.getFirst(), onCopy, "the statement runs against the copy");
    TestSuiteBootstrap.getJdbi().useHandle(handle -> handle.execute(onCopy));
  }

  private static Path migrationFile(final String dialect) {
    final Path file =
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
