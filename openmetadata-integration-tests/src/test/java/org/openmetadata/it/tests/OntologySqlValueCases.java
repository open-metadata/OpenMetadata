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

package org.openmetadata.it.tests;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.stream.StreamSupport;
import org.openmetadata.schema.utils.JsonUtils;

/**
 * The cases of {@code ontology/sql-value-cases.json}, which the service module ships with its
 * tests. Each case gives a value as it can arrive and what must happen to it.
 */
final class OntologySqlValueCases {
  private static final String CASES = "/ontology/sql-value-cases.json";

  private OntologySqlValueCases() {}

  /** Every case whose outcome is of {@code kind}, in the order of the file. */
  static List<JsonNode> withOutcome(final String kind) {
    return all().stream()
        .filter(json -> kind.equals(json.at("/expectedOutcome/kind").asText()))
        .toList();
  }

  /** Every case that gives a value on {@code path}, whatever must happen to it. */
  static List<JsonNode> onPath(final String path) {
    return all().stream().filter(json -> path.equals(json.get("path").asText())).toList();
  }

  private static List<JsonNode> all() {
    try (InputStream cases = OntologySqlValueCases.class.getResourceAsStream(CASES)) {
      return StreamSupport.stream(JsonUtils.getObjectMapper().readTree(cases).spliterator(), false)
          .toList();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
