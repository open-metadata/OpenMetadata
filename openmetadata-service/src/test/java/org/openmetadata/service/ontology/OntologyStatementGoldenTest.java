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
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.io.IOException;
import java.io.InputStream;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.service.ontology.OntologyStatementGoldens.Golden;

/**
 * Holds every statement about records to the SQL text that a person read and committed: nine
 * engine families, fourteen mapping shapes (seven that hold the other statements and seven that
 * hold the link counts of a relation) and each statement that applies to a shape. The test reads
 * the files and never writes one.
 */
class OntologyStatementGoldenTest {
  private static final int FAMILIES = 9;
  private static final int STATEMENTS_OF_THE_SHAPES = 55;

  static List<Golden> goldens() {
    return OntologyStatementGoldens.all();
  }

  @ParameterizedTest
  @MethodSource("goldens")
  void aStatementIsTheTextOfItsGoldenFile(final Golden golden) throws IOException {
    try (InputStream file =
        OntologyStatementGoldenTest.class.getResourceAsStream("/" + golden.resource())) {
      assertNotNull(file, "No golden file " + golden.resource());
      assertEquals(new String(file.readAllBytes(), StandardCharsets.UTF_8), golden.text());
    }
  }

  @ParameterizedTest
  @MethodSource("goldens")
  void aStatementPlansTheColumnsThatItsShapeNames(final Golden golden) {
    assertEquals(golden.ask().columns(), golden.columns());
  }

  @Test
  void everyGoldenFileBelongsToAStatement() throws IOException, URISyntaxException {
    final Path directory =
        Path.of(
            OntologyStatementGoldenTest.class
                .getResource("/" + OntologyStatementGoldens.DIRECTORY)
                .toURI());
    try (Stream<Path> files = Files.walk(directory)) {
      assertEquals(
          goldens().stream().map(Golden::resource).sorted().toList(),
          files
              .filter(Files::isRegularFile)
              .map(file -> OntologyStatementGoldens.DIRECTORY + "/" + directory.relativize(file))
              .map(path -> path.replace('\\', '/'))
              .sorted()
              .toList());
    }
    assertEquals(FAMILIES * STATEMENTS_OF_THE_SHAPES, goldens().size());
  }
}
