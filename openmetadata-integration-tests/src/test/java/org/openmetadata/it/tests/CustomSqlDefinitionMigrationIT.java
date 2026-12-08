package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.migration.utils.MigrationFile;

/**
 * The 2.1.0 upgrade path for the tableCustomSQLQuery definition (the statements appended to the
 * post-DDL script).
 *
 * <p>Seeding never rewrites a test definition that already exists, so on an install whose record
 * predates #20307/#22697 the migration is the only thing that adds {@code operator} and {@code
 * partitionExpression}. Without the operator the Add Test Case form has no way to compare the query
 * result to the threshold; without the partition expression Compute Row Count has nothing to count
 * by. Each statement is guarded on the parameter being absent, so re-runs — and deployments that
 * already have the parameter — must be no-ops.
 *
 * <p>The statements run against a copy of the two definition rows, never against the seeded
 * definitions every other test reads.
 */
public class CustomSqlDefinitionMigrationIT {

  private static final String DEFINITION_TABLE = "test_definition";
  private static final String DEFINITION_NAME = "tableCustomSQLQuery";
  private static final String UNRELATED_DEFINITION_NAME = "columnValuesToBeNotNull";
  private static final List<String> BACKFILLED_PARAMETERS =
      List.of("operator", "partitionExpression");

  private final String copyTable =
      "it_custom_sql_definition_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);

  @Test
  void upgradeAppendsOperatorAndPartitionExpressionToOldDefinitionRecords() {
    try {
      copyDefinitions();
      String seededJson = readJson(DEFINITION_NAME);
      upgradeOldRecord(seededJson);
      upgradePartiallyRepairedRecord();
      assertTrue(
          upgradeIsNoOpForModernRecord(seededJson),
          "a record that already has both parameters must be untouched");
    } finally {
      TestSuiteBootstrap.getJdbi()
          .useHandle(handle -> handle.execute("DROP TABLE IF EXISTS " + copyTable));
    }
  }

  /** Copies the two definition rows the test rewrites, with the columns the statements match on. */
  private void copyDefinitions() {
    String jsonType =
        TestSuiteBootstrap.getConnectionType() == ConnectionType.POSTGRES ? "JSONB" : "JSON";
    TestSuiteBootstrap.getJdbi()
        .useHandle(
            handle -> {
              handle.execute(
                  "CREATE TABLE "
                      + copyTable
                      + " (id VARCHAR(36) PRIMARY KEY, name VARCHAR(512) NOT NULL, json "
                      + jsonType
                      + " NOT NULL)");
              handle
                  .createUpdate(
                      "INSERT INTO "
                          + copyTable
                          + " (id, name, json) SELECT id, name, json FROM "
                          + DEFINITION_TABLE
                          + " WHERE name IN (<names>)")
                  .bindList("names", List.of(DEFINITION_NAME, UNRELATED_DEFINITION_NAME))
                  .execute();
            });
  }

  /**
   * A record created from a pre-#20307 seed: neither backfilled parameter exists, and the ones the
   * 2.1.0 script appended are already there.
   */
  private void upgradeOldRecord(String seededJson) {
    writeJson(DEFINITION_NAME, withoutBackfilledParameters(seededJson));
    List<String> preExisting = parameterNames(DEFINITION_NAME);
    assertPreconditions(preExisting);

    runTestDefinitionStatements();

    assertBackfilledOnce(seededJson, preExisting);
    assertUnrelatedDefinitionUntouched();

    runTestDefinitionStatements();

    BACKFILLED_PARAMETERS.forEach(
        parameter ->
            assertEquals(
                1,
                countParameter(parameters(DEFINITION_NAME), parameter),
                "a second run must not append " + parameter + " again"));
  }

  private void assertPreconditions(List<String> preExisting) {
    assertTrue(
        preExisting.stream().noneMatch(BACKFILLED_PARAMETERS::contains),
        "precondition: the record looks like one from before the operator seed");
    assertTrue(
        preExisting.contains("thresholdUnit"),
        "precondition: the 2.1.0 backfill has already added thresholdUnit");
  }

  private void assertBackfilledOnce(String seededJson, List<String> preExisting) {
    JsonNode parameters = parameters(DEFINITION_NAME);
    BACKFILLED_PARAMETERS.forEach(
        parameter ->
            assertEquals(1, countParameter(parameters, parameter), "exactly one " + parameter));
    assertMatchesSeed(parameters, seededJson);
    assertEquals(
        BACKFILLED_PARAMETERS,
        parameterNames(DEFINITION_NAME).subList(preExisting.size(), preExisting.size() + 2),
        "the backfill appends the parameters after the ones already present");
    assertPreservesExistingParameters(parameters, preExisting);
  }

  /** A record from between the two seeds: it has the operator but not the partition expression. */
  private void upgradePartiallyRepairedRecord() {
    writeJson(DEFINITION_NAME, withoutBackfilledParameters(readJson(DEFINITION_NAME)));
    addParameter(readJson(DEFINITION_NAME), "operator");

    runTestDefinitionStatements();

    JsonNode parameters = parameters(DEFINITION_NAME);
    assertEquals(
        1, countParameter(parameters, "operator"), "the seeded operator is not duplicated");
    assertEquals(
        1, countParameter(parameters, "partitionExpression"), "the missing parameter is appended");
  }

  private boolean upgradeIsNoOpForModernRecord(String seededJson) {
    writeJson(DEFINITION_NAME, seededJson);

    runTestDefinitionStatements();

    return seededJson.equals(readJson(DEFINITION_NAME));
  }

  private void runTestDefinitionStatements() {
    ConnectionType connectionType = TestSuiteBootstrap.getConnectionType();
    List<String> statements =
        MigrationFile.parseSQLFile(migrationFile(connectionType).toFile(), connectionType).stream()
            .filter(
                sql ->
                    sql.contains("UPDATE " + DEFINITION_TABLE)
                        && sql.contains("tableCustomSQLQuery")
                        && (sql.contains("'operator'") || sql.contains("'partitionExpression'")))
            .map(sql -> sql.replace("UPDATE " + DEFINITION_TABLE, "UPDATE " + copyTable))
            .toList();
    assertEquals(
        BACKFILLED_PARAMETERS.size(),
        statements.size(),
        "the backfill appends one statement per parameter");
    TestSuiteBootstrap.getJdbi().useHandle(handle -> statements.forEach(handle::execute));
  }

  private void assertMatchesSeed(JsonNode parameters, String seededJson) {
    JsonNode seededParameters = JsonUtils.readTree(seededJson).path("parameterDefinition");
    BACKFILLED_PARAMETERS.forEach(
        parameter -> {
          JsonNode expected = findParameter(seededParameters, parameter);
          JsonNode actual = findParameter(parameters, parameter);
          List.of("displayName", "description", "dataType")
              .forEach(
                  field ->
                      assertEquals(
                          expected.path(field).asText(),
                          actual.path(field).asText(),
                          parameter + " " + field));
          assertEquals(optionValues(expected), optionValues(actual), parameter + " optionValues");
        });
  }

  /**
   * The parameters the record already had keep their position and their values — the backfill
   * appends, it never rewrites.
   */
  private void assertPreservesExistingParameters(JsonNode parameters, List<String> preExisting) {
    List<String> current = parameterNames(DEFINITION_NAME);
    assertEquals(
        preExisting, current.subList(0, preExisting.size()), "existing parameters are preserved");
    preExisting.forEach(
        name -> assertEquals(1, countParameter(parameters, name), name + " is not duplicated"));
  }

  private void assertUnrelatedDefinitionUntouched() {
    JsonNode parameters = parameters(UNRELATED_DEFINITION_NAME);
    BACKFILLED_PARAMETERS.forEach(
        parameter ->
            assertEquals(
                0,
                countParameter(parameters, parameter),
                "the backfill must not touch " + UNRELATED_DEFINITION_NAME));
  }

  private static String withoutBackfilledParameters(String json) {
    ObjectNode definition = (ObjectNode) JsonUtils.readTree(json);
    ArrayNode kept = JsonUtils.getObjectMapper().createArrayNode();
    definition
        .path("parameterDefinition")
        .forEach(
            parameter -> {
              if (!BACKFILLED_PARAMETERS.contains(parameter.path("name").asText())) {
                kept.add(parameter);
              }
            });
    definition.set("parameterDefinition", kept);

    return JsonUtils.pojoToJson(definition);
  }

  /** Appends a parameter the way a seed between the two backfills would have left it. */
  private void addParameter(String json, String name) {
    ObjectNode definition = (ObjectNode) JsonUtils.readTree(json);
    ArrayNode parameterDefinition = (ArrayNode) definition.path("parameterDefinition");
    ObjectNode parameter = parameterDefinition.addObject();
    parameter.put("name", name);

    writeJson(DEFINITION_NAME, JsonUtils.pojoToJson(definition));
  }

  private static JsonNode findParameter(JsonNode parameters, String name) {
    for (JsonNode parameter : parameters) {
      if (name.equals(parameter.path("name").asText())) {
        return parameter;
      }
    }

    return JsonUtils.getObjectMapper().createObjectNode();
  }

  private static int countParameter(JsonNode parameters, String name) {
    int count = 0;
    for (JsonNode parameter : parameters) {
      if (name.equals(parameter.path("name").asText())) {
        count++;
      }
    }

    return count;
  }

  private static List<String> optionValues(JsonNode parameter) {
    List<String> values = new ArrayList<>();
    parameter.path("optionValues").forEach(value -> values.add(value.asText()));

    return values;
  }

  private JsonNode parameters(String name) {
    return JsonUtils.readTree(readJson(name)).path("parameterDefinition");
  }

  private List<String> parameterNames(String name) {
    List<String> names = new ArrayList<>();
    parameters(name).forEach(parameter -> names.add(parameter.path("name").asText()));

    return names;
  }

  private String readJson(String name) {
    return TestSuiteBootstrap.getJdbi()
        .withHandle(
            handle ->
                handle
                    .createQuery("SELECT json FROM " + copyTable + " WHERE name = :name")
                    .bind("name", name)
                    .mapTo(String.class)
                    .one());
  }

  private void writeJson(String name, String json) {
    String jsonBind =
        TestSuiteBootstrap.getConnectionType() == ConnectionType.POSTGRES
            ? "CAST(:json AS JSONB)"
            : ":json";
    TestSuiteBootstrap.getJdbi()
        .useHandle(
            handle ->
                handle
                    .createUpdate(
                        "UPDATE " + copyTable + " SET json = " + jsonBind + " WHERE name = :name")
                    .bind("json", json)
                    .bind("name", name)
                    .execute());
  }

  private static Path migrationFile(ConnectionType connectionType) {
    String dialect = connectionType == ConnectionType.POSTGRES ? "postgres" : "mysql";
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
