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

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.openmetadata.service.ontology.OntologyShapeCheckGoldens.Golden;

/**
 * Writes the golden SQL files of the generated shape checks that do not exist yet. It never
 * replaces a file: to write one again, delete it, run this class with the system property below,
 * and read the new text before committing it. No test run starts this class, because its name
 * matches no test pattern and it needs the property.
 */
class OntologyShapeCheckGoldenWriter {
  @Test
  @EnabledIfSystemProperty(named = "ontology.shapeCheck.goldens", matches = "write")
  void writesTheGoldensThatDoNotExist() throws IOException {
    final Path resources = Path.of(System.getProperty("basedir", "."), "src", "test", "resources");
    assertTrue(Files.isDirectory(resources), "Run it from the openmetadata-service module");
    for (final Golden golden : OntologyShapeCheckGoldens.all()) {
      final Path file = resources.resolve(golden.resource());
      if (Files.notExists(file)) {
        Files.createDirectories(file.getParent());
        Files.writeString(file, golden.text(), StandardOpenOption.CREATE_NEW);
      }
    }
  }
}
