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
import org.jdbi.v3.core.Handle;
import org.junit.jupiter.api.Test;
import org.openmetadata.it.util.ScratchDatabase;
import org.openmetadata.it.util.ScratchTables;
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
 * <p>The statements run unchanged on a scratch database holding a copy of the two definition rows,
 * never against the seeded definitions every other test reads.
 */
public class CustomSqlDefinitionMigrationIT {

  private static final String DEFINITION_TABLE = "test_definition";
  private static final String DEFINITION_NAME = "tableCustomSQLQuery";
  private static final String UNRELATED_DEFINITION_NAME = "columnValuesToBeNotNull";
  private static final List<String> BACKFILLED_PARAMETERS =
      List.of("operator", "partitionExpression");

  @Test
  void upgradeAppendsOperatorAndPartitionExpressionToOldDefinitionRecords() {
    ScratchDatabase.withDatabase(
        handle -> {
          ScratchTables.create(handle, DEFINITION_TABLE);
          ScratchTables.copyRows(
              handle,
              DEFINITION_TABLE,
              "name",
              List.of(DEFINITION_NAME, UNRELATED_DEFINITION_NAME));
          String seededJson = readJson(handle, DEFINITION_NAME);
          upgradeOldRecord(handle, seededJson);
          upgradePartiallyRepairedRecord(handle);
          assertTrue(
              upgradeIsNoOpForModernRecord(handle, seededJson),
              "a record that already has both parameters must be untouched");
        });
  }

  /**
   * A record created from a pre-#20307 seed: neither backfilled parameter exists, and the ones the
   * 2.1.0 script appended are already there.
   */
  private static void upgradeOldRecord(Handle handle, String seededJson) {
    writeJson(handle, DEFINITION_NAME, withoutBackfilledParameters(seededJson));
    List<String> preExisting = parameterNames(handle, DEFINITION_NAME);
    assertPreconditions(preExisting);

    runTestDefinitionStatements(handle);

    assertBackfilledOnce(handle, seededJson, preExisting);
    assertUnrelatedDefinitionUntouched(handle);

    runTestDefinitionStatements(handle);

    BACKFILLED_PARAMETERS.forEach(
        parameter ->
            assertEquals(
                1,
                countParameter(parameters(handle, DEFINITION_NAME), parameter),
                "a second run must not append " + parameter + " again"));
  }

  private static void assertPreconditions(List<String> preExisting) {
    assertTrue(
        preExisting.stream().noneMatch(BACKFILLED_PARAMETERS::contains),
        "precondition: the record looks like one from before the operator seed");
    assertTrue(
        preExisting.contains("thresholdUnit"),
        "precondition: the 2.1.0 backfill has already added thresholdUnit");
  }

  private static void assertBackfilledOnce(
      Handle handle, String seededJson, List<String> preExisting) {
    JsonNode parameters = parameters(handle, DEFINITION_NAME);
    BACKFILLED_PARAMETERS.forEach(
        parameter ->
            assertEquals(1, countParameter(parameters, parameter), "exactly one " + parameter));
    assertMatchesSeed(parameters, seededJson);
    assertEquals(
        BACKFILLED_PARAMETERS,
        parameterNames(handle, DEFINITION_NAME).subList(preExisting.size(), preExisting.size() + 2),
        "the backfill appends the parameters after the ones already present");
    assertPreservesExistingParameters(handle, parameters, preExisting);
  }

  /** A record from between the two seeds: it has the operator but not the partition expression. */
  private static void upgradePartiallyRepairedRecord(Handle handle) {
    writeJson(
        handle, DEFINITION_NAME, withoutBackfilledParameters(readJson(handle, DEFINITION_NAME)));
    addParameter(handle, readJson(handle, DEFINITION_NAME), "operator");

    runTestDefinitionStatements(handle);

    JsonNode parameters = parameters(handle, DEFINITION_NAME);
    assertEquals(
        1, countParameter(parameters, "operator"), "the seeded operator is not duplicated");
    assertEquals(
        1, countParameter(parameters, "partitionExpression"), "the missing parameter is appended");
  }

  private static boolean upgradeIsNoOpForModernRecord(Handle handle, String seededJson) {
    writeJson(handle, DEFINITION_NAME, seededJson);

    runTestDefinitionStatements(handle);

    return seededJson.equals(readJson(handle, DEFINITION_NAME));
  }

  private static void runTestDefinitionStatements(Handle handle) {
    ConnectionType connectionType = ScratchDatabase.dialect();
    List<String> statements =
        MigrationFile.parseSQLFile(migrationFile(connectionType).toFile(), connectionType).stream()
            .filter(
                sql ->
                    sql.contains("UPDATE " + DEFINITION_TABLE)
                        && sql.contains("tableCustomSQLQuery")
                        && (sql.contains("'operator'") || sql.contains("'partitionExpression'")))
            .toList();
    assertEquals(
        BACKFILLED_PARAMETERS.size(),
        statements.size(),
        "the backfill appends one statement per parameter");
    statements.forEach(handle::execute);
  }

  private static void assertMatchesSeed(JsonNode parameters, String seededJson) {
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
  private static void assertPreservesExistingParameters(
      Handle handle, JsonNode parameters, List<String> preExisting) {
    List<String> current = parameterNames(handle, DEFINITION_NAME);
    assertEquals(
        preExisting, current.subList(0, preExisting.size()), "existing parameters are preserved");
    preExisting.forEach(
        name -> assertEquals(1, countParameter(parameters, name), name + " is not duplicated"));
  }

  private static void assertUnrelatedDefinitionUntouched(Handle handle) {
    JsonNode parameters = parameters(handle, UNRELATED_DEFINITION_NAME);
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
  private static void addParameter(Handle handle, String json, String name) {
    ObjectNode definition = (ObjectNode) JsonUtils.readTree(json);
    ArrayNode parameterDefinition = (ArrayNode) definition.path("parameterDefinition");
    ObjectNode parameter = parameterDefinition.addObject();
    parameter.put("name", name);

    writeJson(handle, DEFINITION_NAME, JsonUtils.pojoToJson(definition));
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

  private static JsonNode parameters(Handle handle, String name) {
    return JsonUtils.readTree(readJson(handle, name)).path("parameterDefinition");
  }

  private static List<String> parameterNames(Handle handle, String name) {
    List<String> names = new ArrayList<>();
    parameters(handle, name).forEach(parameter -> names.add(parameter.path("name").asText()));

    return names;
  }

  private static String readJson(Handle handle, String name) {
    return handle
        .createQuery("SELECT json FROM " + DEFINITION_TABLE + " WHERE name = :name")
        .bind("name", name)
        .mapTo(String.class)
        .one();
  }

  private static void writeJson(Handle handle, String name, String json) {
    String jsonBind =
        ScratchDatabase.dialect() == ConnectionType.POSTGRES ? "CAST(:json AS JSONB)" : ":json";
    handle
        .createUpdate(
            "UPDATE " + DEFINITION_TABLE + " SET json = " + jsonBind + " WHERE name = :name")
        .bind("json", json)
        .bind("name", name)
        .execute();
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
