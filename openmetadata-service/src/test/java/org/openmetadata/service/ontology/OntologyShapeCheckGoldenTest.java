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
package org.openmetadata.service.ontology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.io.IOException;
import java.io.InputStream;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.schema.api.data.OntologyCheckedShape;
import org.openmetadata.schema.api.data.OntologyShapeCheck;
import org.openmetadata.schema.api.data.OntologyShapeCheckReason;
import org.openmetadata.service.ontology.OntologyPartOutcome.NotEnforceable;
import org.openmetadata.service.ontology.OntologyShapeCheckGoldens.Golden;
import org.openmetadata.service.ontology.sql.SqlEngineFamily;

/**
 * Holds every generated shape check to the SQL text that a person read and committed: nine engine
 * families, the six mapping shapes and each part that compiles to a query. A pattern compiles to
 * one for Postgres alone. The test reads the files and never writes one.
 */
class OntologyShapeCheckGoldenTest {
  private static final int FAMILIES = 9;
  private static final int PARTS_OF_THE_SHAPES = 25;
  private static final List<String> NOT_WRITTEN_FOR_CLICKHOUSE =
      List.of(
          "columnRelation-placedBy-class",
          "compositeKey-accountTier-minCount",
          "linkTable-contains-class",
          "linkTable-contains-minCount",
          "repeatedContribution-addressCity-minCount");
  private static final List<String> PATTERNS =
      List.of(
          "compositeKey-accountTier-pattern",
          "filteredIdentity-personName-pattern",
          "repeatedContribution-addressCity-pattern",
          "unfilteredIdentity-customerEmail-pattern");

  /** Text that ends a string, starts a statement, opens a comment and names a parameter. */
  private static final String INJECTION = "ZQX'; DROP TABLE t; -- :p \\ %_";

  private static final String MARKER = "ZQX";

  static List<Golden> goldens() {
    return OntologyShapeCheckGoldens.all();
  }

  private static String file(final Golden golden) throws IOException {
    try (InputStream file =
        OntologyShapeCheckGoldenTest.class.getResourceAsStream("/" + golden.resource())) {
      assertNotNull(file, "No golden file " + golden.resource());
      return new String(file.readAllBytes(), StandardCharsets.UTF_8);
    }
  }

  @ParameterizedTest
  @MethodSource("goldens")
  void aCountQueryIsTheTextOfItsGoldenFile(final Golden golden) throws IOException {
    assertEquals(file(golden), golden.text());
  }

  /**
   * A person names and describes a shape, a property, a table and a column, and none of that text
   * is part of a statement. With an injection as each of them, the answer names the shape with
   * the text, the count that a test runs is still the golden file with its colons escaped, the
   * list of keys is still the one the count is made from, and no parameter holds the injection.
   */
  @ParameterizedTest
  @MethodSource("goldens")
  void injectionTextInEveryTermReachesNoStatement(final Golden golden) throws IOException {
    final OntologyCheckedShape shape = golden.checkedWhereEveryTermHolds(INJECTION);
    final List<OntologyShapeCheck> checks =
        shape.getConstraints().getFirst().getParts().getFirst().getChecks();
    final OntologyShapeCheck first = checks.getFirst();
    assertEquals(INJECTION, shape.getName());
    assertEquals(
        file(golden).stripTrailing().replace(":", "\\:"),
        first.getParameterValues().getFirst().getValue());
    assertEquals(golden.keys(), first.getInspectionQuery());
    for (final OntologyShapeCheck check : checks) {
      assertFalse(check.getInspectionQuery().contains(MARKER), check.getInspectionQuery());
      check
          .getParameterValues()
          .forEach(
              parameter ->
                  assertFalse(parameter.getValue().contains(MARKER), parameter.getValue()));
    }
  }

  @ParameterizedTest
  @MethodSource("goldens")
  void aCountQueryCountsTheRowsOfTheKeyList(final Golden golden) {
    assertEquals(
        "SELECT COUNT(*) AS violations\nFROM (\n  "
            + golden.keys().replace("\n", "\n  ")
            + "\n) c\n",
        golden.text());
  }

  @Test
  void everyGoldenFileBelongsToACheck() throws IOException, URISyntaxException {
    final Path directory =
        Path.of(
            OntologyShapeCheckGoldenTest.class
                .getResource("/" + OntologyShapeCheckGoldens.DIRECTORY)
                .toURI());
    try (Stream<Path> files = Files.walk(directory)) {
      assertEquals(
          goldens().stream().map(Golden::resource).sorted().toList(),
          files
              .filter(Files::isRegularFile)
              .map(file -> OntologyShapeCheckGoldens.DIRECTORY + "/" + directory.relativize(file))
              .map(path -> path.replace('\\', '/'))
              .sorted()
              .toList());
    }
    assertEquals(
        FAMILIES * PARTS_OF_THE_SHAPES
            - NOT_WRITTEN_FOR_CLICKHOUSE.size()
            - (FAMILIES - 1) * PATTERNS.size(),
        goldens().size());
  }

  @Test
  void aPartWithNoQueryIsAPatternOffPostgresOrOneThatKeepsUnmatchedRowsOnClickHouse() {
    final List<Golden> refused =
        OntologyShapeCheckGoldens.asked().stream().filter(golden -> !golden.isGenerated()).toList();
    final List<String> expected = new ArrayList<>();
    NOT_WRITTEN_FOR_CLICKHOUSE.forEach(name -> expected.add(resource("clickhouse", name)));
    for (final SqlEngineFamily family : SqlEngineFamily.values()) {
      if (family != SqlEngineFamily.POSTGRES) {
        final String directory = family.name().toLowerCase(Locale.ROOT);
        PATTERNS.forEach(name -> expected.add(resource(directory, name)));
      }
    }
    assertEquals(
        expected.stream().sorted().toList(),
        refused.stream().map(Golden::resource).sorted().toList());
    refused.forEach(
        golden ->
            assertEquals(
                new NotEnforceable(OntologyShapeCheckReason.ENGINE_NOT_SUPPORTED),
                golden.answer(),
                golden.resource()));
  }

  private static String resource(final String family, final String name) {
    return OntologyShapeCheckGoldens.DIRECTORY + "/" + family + "/" + name + ".sql";
  }
}
