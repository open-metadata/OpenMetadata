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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.openmetadata.service.ontology.OntologyMappingShapes.UNFILTERED_IDENTITY;
import static org.openmetadata.service.ontology.OntologyShapeCheckModel.literals;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.schema.api.data.OntologyCheckedPart;
import org.openmetadata.schema.api.data.OntologyShapeCheck;
import org.openmetadata.schema.api.data.OntologyShapeCheckOutcome;
import org.openmetadata.schema.api.data.OntologyShapeCheckReason;
import org.openmetadata.schema.tests.TestCaseParameterValue;
import org.openmetadata.service.ontology.OntologyShapeCheckAnswer.Hidden;

/**
 * Sends each key value case of {@code ontology/sql-value-cases.json} that is for one text column
 * through an {@code in} list on a text column, once for each service type the case names. A case
 * says how its engine family writes the value, or that the value is refused. A check holds the
 * written value in the statement it runs, and a refused value leaves the part with no exact test.
 *
 * <p>The expected text of a case is the oracle. A case is never edited to make this test pass.
 */
class OntologyShapeCheckValueCasesTest {
  private static final String CASES = "/ontology/sql-value-cases.json";
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String KEY_VALUE = "keyValue";
  private static final String ONE_TEXT_COLUMN = "VARCHAR";
  private static final String RENDERED = "rendered";
  private static final String REFUSED = "refusedAtRequest";

  /** One case on one service type of the engine family the case is for. */
  private record Run(JsonNode json, String serviceType) {
    String outcome() {
      return json.at("/expectedOutcome/kind").asText();
    }

    String input() {
      return json.get("input").asText();
    }

    @Override
    public String toString() {
      return json.get("id").asText() + " " + serviceType;
    }
  }

  static Stream<Run> runs() throws IOException {
    try (InputStream cases = OntologyShapeCheckValueCasesTest.class.getResourceAsStream(CASES)) {
      final List<Run> runs = new ArrayList<>();
      for (final JsonNode json : JSON.readTree(cases)) {
        if (KEY_VALUE.equals(json.get("path").asText())
            && ONE_TEXT_COLUMN.equals(json.get("columnType").asText())) {
          json.get("serviceTypes").forEach(type -> runs.add(new Run(json, type.asText())));
        }
      }
      return runs.stream();
    }
  }

  /** The {@code in} part of a constraint that lists the value of the case, on a text column. */
  private static OntologyCheckedPart listed(final Run run) {
    final OntologyShapeCheckModel model =
        new OntologyShapeCheckModel(UNFILTERED_IDENTITY, run.serviceType());
    return OntologyShapeCheckAnswer.shapes(
            model.facts("Customer"),
            List.of(
                model.targeting(
                    "Customer", model.on("customerEmail").withIn(literals(run.input())))),
            new Hidden(Set.of(), Set.of(), Set.of()))
        .getFirst()
        .getConstraints()
        .getFirst()
        .getParts()
        .getFirst();
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("runs")
  void aListedValueIsWrittenAsItsCaseSaysOrLeavesNoTest(final Run run) {
    final OntologyCheckedPart part = listed(run);
    switch (run.outcome()) {
      case RENDERED -> assertTheCountHoldsTheWrittenValue(run, part);
      case REFUSED -> assertNoTest(part);
      default -> fail("No test covers " + run.outcome());
    }
  }

  private static void assertTheCountHoldsTheWrittenValue(
      final Run run, final OntologyCheckedPart part) {
    assertEquals(OntologyShapeCheckOutcome.CHECK, part.getOutcome());
    final OntologyShapeCheck check = part.getChecks().getFirst();
    final String count =
        check.getParameterValues().stream()
            .filter(parameter -> parameter.getName().equals("sqlExpression"))
            .map(TestCaseParameterValue::getValue)
            .findFirst()
            .orElseThrow();

    assertEquals("tableCustomSQLQuery", check.getTestDefinition());
    assertTrue(
        count.endsWith(" NOT IN (" + run.json().at("/expectedOutcome/text").asText() + ")\n) c"),
        count);
  }

  private static void assertNoTest(final OntologyCheckedPart part) {
    assertEquals(OntologyShapeCheckOutcome.NOT_ENFORCEABLE, part.getOutcome());
    assertEquals(OntologyShapeCheckReason.VALUE_DOES_NOT_FIT_COLUMN, part.getReason());
    assertNull(part.getChecks());
  }

  @Test
  void theCaseFileHoldsThirtyEightKeyValuesForOneTextColumn() throws IOException {
    final List<Run> runs = runs().toList();

    assertEquals(138, runs.size());
    assertEquals(38, runs.stream().map(run -> run.json().get("id").asText()).distinct().count());
    assertEquals(92, runs.stream().filter(run -> RENDERED.equals(run.outcome())).count());
    assertEquals(46, runs.stream().filter(run -> REFUSED.equals(run.outcome())).count());
  }
}
