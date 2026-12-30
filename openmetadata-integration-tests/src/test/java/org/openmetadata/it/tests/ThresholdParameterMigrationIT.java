package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jdbi.v3.core.Handle;
import org.junit.jupiter.api.Test;
import org.openmetadata.it.util.ScratchDatabase;
import org.openmetadata.it.util.ScratchTables;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.migration.utils.MigrationFile;

/**
 * The 2.1.0 upgrade path for the failure-threshold parameters.
 *
 * <p>Seeding never rewrites a test definition that already exists, so on an upgraded install the
 * migration is the only thing that adds {@code threshold} and its companions. Its statements match
 * on {@code test_definition.name}, and for three definitions that name differs from the seed file
 * name — matching on the file name updates nothing, silently, and saving a threshold on those tests
 * then fails with "Parameter 'threshold' is not defined".
 *
 * <p>The statements run unchanged on a scratch database holding a copy of the three definition
 * rows, never against the seeded definitions every other test reads.
 */
public class ThresholdParameterMigrationIT {

  private static final String DEFINITION_TABLE = "test_definition";

  private static final Set<String> THRESHOLD_PARAMETERS =
      Set.of("threshold", "thresholdUnit", "dimensionFailurePolicy", "minRowsPerDimension");

  /** Definition name to the parameters 2.1.0 must give it. */
  private static final Map<String, List<String>> EXPECTED_PARAMETERS =
      Map.of(
          "columnValueLengthsToBeBetween",
          List.of("threshold", "thresholdUnit", "dimensionFailurePolicy", "minRowsPerDimension"),
          "columnValuesMissingCount",
          List.of("threshold", "thresholdUnit", "dimensionFailurePolicy"),
          "columnValuesToBeAtExpectedLocation",
          List.of("threshold", "thresholdUnit", "dimensionFailurePolicy"));

  @Test
  void upgradeAddsThresholdParametersToDefinitionsWhoseNameDiffersFromTheirSeedFile() {
    ScratchDatabase.withDatabase(
        handle -> {
          ScratchTables.create(handle, DEFINITION_TABLE);
          ScratchTables.copyRows(
              handle, DEFINITION_TABLE, "name", List.copyOf(EXPECTED_PARAMETERS.keySet()));
          upgradeAddsThresholdParameters(handle);
        });
  }

  private static void upgradeAddsThresholdParameters(Handle handle) {
    EXPECTED_PARAMETERS
        .keySet()
        .forEach(
            name -> writeJson(handle, name, withoutThresholdParameters(readJson(handle, name))));
    EXPECTED_PARAMETERS
        .keySet()
        .forEach(
            name ->
                assertTrue(
                    parameterNames(handle, name).stream().noneMatch(THRESHOLD_PARAMETERS::contains),
                    "precondition: " + name + " looks like a definition from before 2.1.0"));

    runTestDefinitionStatements(handle);

    EXPECTED_PARAMETERS.forEach(
        (name, expected) ->
            assertTrue(
                parameterNames(handle, name).containsAll(expected),
                name + " should gain " + expected + " but has " + parameterNames(handle, name)));

    runTestDefinitionStatements(handle);

    EXPECTED_PARAMETERS.forEach(
        (name, expected) ->
            expected.forEach(
                parameter ->
                    assertEquals(
                        1,
                        parameterNames(handle, name).stream().filter(parameter::equals).count(),
                        "a second run must not append " + parameter + " to " + name + " again")));
  }

  private static void runTestDefinitionStatements(Handle handle) {
    ConnectionType connectionType = ScratchDatabase.dialect();
    List<String> statements =
        MigrationFile.parseSQLFile(migrationFile(connectionType).toFile(), connectionType).stream()
            .filter(sql -> sql.contains("UPDATE " + DEFINITION_TABLE))
            .toList();
    assertFalse(statements.isEmpty(), "the 2.1.0 script backfills test definitions");
    statements.forEach(handle::execute);
  }

  private static String withoutThresholdParameters(String json) {
    ObjectNode definition = (ObjectNode) JsonUtils.readTree(json);
    ArrayNode kept = JsonUtils.getObjectMapper().createArrayNode();
    definition
        .path("parameterDefinition")
        .forEach(
            parameter -> {
              if (!THRESHOLD_PARAMETERS.contains(parameter.path("name").asText())) {
                kept.add(parameter);
              }
            });
    definition.set("parameterDefinition", kept);
    return JsonUtils.pojoToJson(definition);
  }

  private static List<String> parameterNames(Handle handle, String name) {
    List<String> names = new ArrayList<>();
    JsonNode parameters = JsonUtils.readTree(readJson(handle, name)).path("parameterDefinition");
    parameters.forEach(parameter -> names.add(parameter.path("name").asText()));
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
