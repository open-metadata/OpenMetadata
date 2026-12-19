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

package org.openmetadata.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.core.JsonPointer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * jsonschema2pojo pairs {@code javaEnums[i].name} with {@code enum[i]} by position. A value added to
 * {@code enum} without a {@code javaEnums} entry at the same index silently moves every later
 * constant onto its neighbour's value: {@code Databricks("Clickzetta")}, {@code
 * Neo4j("SapBw4Hana")}. This walks every schema in openmetadata-spec and fails when a {@code
 * javaEnums} list differs in length from its {@code enum}, or a name does not spell the value at its
 * index.
 *
 * <p>A name spells a value when both are equal once lower-cased and stripped of everything but
 * letters and digits, so {@code ENTITY_CREATED} spells {@code entityCreated} and {@code
 * NON_DELETED} spells {@code non-deleted}. A name that cannot spell its value is listed in {@link
 * #RENAMED_CONSTANTS} with the reason.
 */
class JavaEnumsAlignmentTest {

  private static final Path SCHEMA_ROOT =
      Path.of("openmetadata-spec/src/main/resources/json/schema");

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private static final String JWT_EXPIRY = "auth/jwtAuth.json#/definitions/JWTTokenExpiry";
  private static final String SPREADSHEET_MIME_TYPE =
      "entity/data/spreadsheet.json#/definitions/spreadsheetMimeType";

  private static final Map<EnumSlot, String> RENAMED_CONSTANTS =
      Map.ofEntries(
          // A Java identifier cannot start with a digit.
          Map.entry(new EnumSlot(JWT_EXPIRY, "1"), "One"),
          Map.entry(new EnumSlot(JWT_EXPIRY, "7"), "Seven"),
          Map.entry(new EnumSlot(JWT_EXPIRY, "30"), "Thirty"),
          Map.entry(new EnumSlot(JWT_EXPIRY, "60"), "Sixty"),
          Map.entry(new EnumSlot(JWT_EXPIRY, "90"), "Ninety"),
          // A MIME type is not a Java identifier.
          Map.entry(
              new EnumSlot(SPREADSHEET_MIME_TYPE, "application/vnd.google-apps.spreadsheet"),
              "GoogleSheets"),
          Map.entry(
              new EnumSlot(
                  SPREADSHEET_MIME_TYPE,
                  "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
              "ExcelXlsx"),
          Map.entry(new EnumSlot(SPREADSHEET_MIME_TYPE, "application/vnd.ms-excel"), "ExcelXls"),
          Map.entry(
              new EnumSlot(SPREADSHEET_MIME_TYPE, "application/vnd.oasis.opendocument.spreadsheet"),
              "OpenDocument"),
          Map.entry(new EnumSlot(SPREADSHEET_MIME_TYPE, "text/csv"), "Csv"),
          Map.entry(new EnumSlot(SPREADSHEET_MIME_TYPE, "text/tab-separated-values"), "Tsv"),
          // Names older than this check and public API of the generated classes; renaming one
          // breaks its callers (Relationship.CREATED is used throughout the service).
          Map.entry(
              new EnumSlot(
                  "entity/services/metadataService.json#/definitions/metadataServiceType",
                  "OpenMetadata"),
              "OpenMetadataServer"),
          Map.entry(
              new EnumSlot(
                  "type/entityRelationship.json#/definitions/relationshipType", "createdBy"),
              "CREATED"));

  @Test
  void everyJavaEnumsNameSpellsTheEnumValueAtItsIndex() {
    Path schemaRoot = resolveSchemaRoot();
    List<JavaEnums> schemaEnums = collectJavaEnums(schemaRoot);
    List<String> misalignments = findMisalignments(schemaEnums, RENAMED_CONSTANTS);

    assertFalse(schemaEnums.isEmpty(), "No javaEnums found under " + schemaRoot);
    assertTrue(
        misalignments.isEmpty(),
        () ->
            "jsonschema2pojo pairs javaEnums[i].name with enum[i] by position, so these generated"
                + " constants carry another value. Put each javaEnums entry at the index of its"
                + " enum value; a name that cannot spell its value goes in RENAMED_CONSTANTS with"
                + " the reason.\n"
                + String.join("\n", misalignments));
  }

  @Test
  void everyRenamedConstantIsStillInItsSchema() {
    Map<EnumSlot, String> namesBySlot = namesBySlot(collectJavaEnums(resolveSchemaRoot()));
    List<String> staleRenames = new ArrayList<>();
    RENAMED_CONSTANTS.forEach(
        (slot, name) -> {
          if (!name.equals(namesBySlot.get(slot))) {
            staleRenames.add(slot + " -> " + name);
          }
        });

    assertTrue(
        staleRenames.isEmpty(),
        () -> "RENAMED_CONSTANTS entries no schema matches any more:\n" + staleRenames);
  }

  @Test
  void reportsAValueAddedToEnumWithoutAJavaEnumsEntry(@TempDir Path schemaRoot) {
    writeSchema(
        schemaRoot,
        "services/service.json",
        """
        {"definitions": {"serviceType": {
          "enum": ["Clickhouse", "Clickzetta", "Databricks"],
          "javaEnums": [{"name": "Clickhouse"}, {"name": "Databricks"}]}}}
        """);

    assertEquals(
        List.of(
            "services/service.json#/definitions/serviceType: enum has 3 values, javaEnums has 2"
                + " names",
            "services/service.json#/definitions/serviceType[1]: name 'Databricks' does not spell"
                + " value 'Clickzetta' (1 of 2 names misplaced)"),
        findMisalignments(collectJavaEnums(schemaRoot), Map.of()));
  }

  @Test
  void reportsSwappedNames(@TempDir Path schemaRoot) {
    writeSchema(
        schemaRoot,
        "pipelineService.json",
        """
        {"enum": ["Airflow", "Stitch", "DataFactory"],
         "javaEnums": [{"name": "Airflow"}, {"name": "DataFactory"}, {"name": "Stitch"}]}
        """);

    assertEquals(
        List.of(
            "pipelineService.json#[1]: name 'DataFactory' does not spell value 'Stitch' (2 of 3"
                + " names misplaced)"),
        findMisalignments(collectJavaEnums(schemaRoot), Map.of()));
  }

  @Test
  void acceptsNamesThatDifferOnlyInCaseAndSeparatorsOrAreRenamed(@TempDir Path schemaRoot) {
    writeSchema(
        schemaRoot,
        "type/include.json",
        """
        {"enum": ["entityCreated", "non-deleted", "table", "1"],
         "javaEnums": [{"name": "ENTITY_CREATED"}, {"name": "NON_DELETED"}, {"name": "Table"},
                       {"name": "One"}]}
        """);

    assertEquals(
        List.of(),
        findMisalignments(
            collectJavaEnums(schemaRoot), Map.of(new EnumSlot("type/include.json#", "1"), "One")));
  }

  private static List<String> findMisalignments(
      List<JavaEnums> schemaEnums, Map<EnumSlot, String> renames) {
    List<String> misalignments = new ArrayList<>();
    for (JavaEnums javaEnums : schemaEnums) {
      if (javaEnums.values().size() != javaEnums.names().size()) {
        misalignments.add(
            String.format(
                "%s: enum has %d values, javaEnums has %d names",
                javaEnums.location(), javaEnums.values().size(), javaEnums.names().size()));
      }
      misalignments.addAll(misplacedNames(javaEnums, renames));
    }
    return misalignments;
  }

  private static List<String> misplacedNames(JavaEnums javaEnums, Map<EnumSlot, String> renames) {
    List<Integer> misplaced = new ArrayList<>();
    for (int index = 0; index < javaEnums.pairedCount(); index++) {
      String value = javaEnums.values().get(index);
      String name = javaEnums.names().get(index);
      if (!spells(name, value) && !name.equals(renames.get(javaEnums.slot(value)))) {
        misplaced.add(index);
      }
    }
    return misplaced.isEmpty() ? List.of() : List.of(describeFirstMisplaced(javaEnums, misplaced));
  }

  private static String describeFirstMisplaced(JavaEnums javaEnums, List<Integer> misplaced) {
    int first = misplaced.get(0);
    return String.format(
        "%s[%d]: name '%s' does not spell value '%s' (%d of %d names misplaced)",
        javaEnums.location(),
        first,
        javaEnums.names().get(first),
        javaEnums.values().get(first),
        misplaced.size(),
        javaEnums.pairedCount());
  }

  private static boolean spells(String name, String value) {
    return identifierLetters(name).equals(identifierLetters(value));
  }

  private static String identifierLetters(String text) {
    return text.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
  }

  private static Map<EnumSlot, String> namesBySlot(List<JavaEnums> schemaEnums) {
    Map<EnumSlot, String> namesBySlot = new HashMap<>();
    for (JavaEnums javaEnums : schemaEnums) {
      for (int index = 0; index < javaEnums.pairedCount(); index++) {
        namesBySlot.put(
            javaEnums.slot(javaEnums.values().get(index)), javaEnums.names().get(index));
      }
    }
    return namesBySlot;
  }

  private static List<JavaEnums> collectJavaEnums(Path schemaRoot) {
    List<JavaEnums> schemaEnums = new ArrayList<>();
    try (Stream<Path> files = Files.walk(schemaRoot)) {
      files
          .filter(file -> file.toString().endsWith(".json"))
          .sorted()
          .forEach(
              file ->
                  collect(
                      readTree(file),
                      schemaFile(schemaRoot, file),
                      JsonPointer.empty(),
                      schemaEnums));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    return schemaEnums;
  }

  private static void collect(
      JsonNode node, String schemaFile, JsonPointer pointer, List<JavaEnums> schemaEnums) {
    if (node.has("javaEnums")) {
      schemaEnums.add(
          new JavaEnums(
              schemaFile + "#" + pointer,
              texts(node.path("enum"), ""),
              texts(node.get("javaEnums"), "/name")));
    }
    if (node.isObject()) {
      node.properties()
          .forEach(
              child ->
                  collect(
                      child.getValue(),
                      schemaFile,
                      pointer.appendProperty(child.getKey()),
                      schemaEnums));
    } else if (node.isArray()) {
      for (int index = 0; index < node.size(); index++) {
        collect(node.get(index), schemaFile, pointer.appendIndex(index), schemaEnums);
      }
    }
  }

  private static List<String> texts(JsonNode array, String pointerInElement) {
    List<String> texts = new ArrayList<>();
    array.forEach(element -> texts.add(element.at(pointerInElement).asText()));
    return texts;
  }

  private static JsonNode readTree(Path file) {
    try {
      return MAPPER.readTree(file.toFile());
    } catch (IOException e) {
      throw new UncheckedIOException("Cannot parse " + file, e);
    }
  }

  private static String schemaFile(Path schemaRoot, Path file) {
    return schemaRoot.relativize(file).toString().replace(file.getFileSystem().getSeparator(), "/");
  }

  private static void writeSchema(Path schemaRoot, String schemaFile, String json) {
    Path file = schemaRoot.resolve(schemaFile);
    try {
      Files.createDirectories(file.getParent());
      Files.writeString(file, json);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** Surefire runs from the module directory; an IDE may run from the repository root. */
  private static Path resolveSchemaRoot() {
    Path root = Files.isDirectory(SCHEMA_ROOT) ? SCHEMA_ROOT : Path.of("..").resolve(SCHEMA_ROOT);
    assertTrue(Files.isDirectory(root), "Cannot find " + SCHEMA_ROOT);
    return root;
  }

  /** One {@code enum} value of one schema node, addressed by schema file and JSON pointer. */
  private record EnumSlot(String location, String value) {}

  private record JavaEnums(String location, List<String> values, List<String> names) {
    int pairedCount() {
      return Math.min(values.size(), names.size());
    }

    EnumSlot slot(String value) {
      return new EnumSlot(location, value);
    }
  }
}
