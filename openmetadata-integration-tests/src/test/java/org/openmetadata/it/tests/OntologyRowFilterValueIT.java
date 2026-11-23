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

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.tests.OntologyMappingFixtures.ORDER;
import static org.openmetadata.it.tests.OntologyMappingFixtures.admin;
import static org.openmetadata.it.tests.OntologyMappingFixtures.binding;
import static org.openmetadata.it.tests.OntologyMappingFixtures.bindings;
import static org.openmetadata.it.tests.OntologyMappingFixtures.column;
import static org.openmetadata.it.tests.OntologyMappingFixtures.filter;
import static org.openmetadata.it.tests.OntologyMappingFixtures.put;
import static org.openmetadata.it.tests.OntologyMappingFixtures.schema;
import static org.openmetadata.it.tests.OntologyMappingFixtures.table;
import static org.openmetadata.schema.type.OntologyRowFilterOperator.EQUALS;
import static org.openmetadata.schema.type.OntologyRowFilterOperator.GREATER_THAN;
import static org.openmetadata.schema.type.OntologyRowFilterOperator.GREATER_THAN_OR_EQUALS;
import static org.openmetadata.schema.type.OntologyRowFilterOperator.IN;
import static org.openmetadata.schema.type.OntologyRowFilterOperator.IS_NOT_NULL;
import static org.openmetadata.schema.type.OntologyRowFilterOperator.LESS_THAN;
import static org.openmetadata.schema.type.OntologyRowFilterOperator.NOT_EQUALS;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.function.Executable;
import org.openmetadata.it.util.RdfAccessFixtures;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.OntologyRowFilter;
import org.openmetadata.schema.type.OntologyRowFilterOperator;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.service.Entity;

/**
 * What a write of a row filter does with the value of the filter. It parses the value as the data
 * type of the filter column, refuses a value that does not parse, and stores a value that parses
 * as it was written. The refused values and the refused callers are the cases of {@code
 * ontology/sql-value-cases.json}.
 */
@ExtendWith(TestNamespaceExtension.class)
class OntologyRowFilterValueIT extends BaseOntologyApprovalIT {
  private static final int BAD_REQUEST = 400;
  private static final int FORBIDDEN = 403;
  private static final String NOT_A_WHOLE_NUMBER =
      "The value for column qty does not parse as INT: a whole number is written in ASCII digits,"
          + " with a leading minus sign when negative and no leading zeros";
  private static final String NOT_A_DECIMAL_NUMBER =
      "does not parse as DECIMAL: a decimal number is written in ASCII digits with at most one"
          + " decimal point, a leading minus sign when negative, and no exponent or leading zeros";

  @Test
  void aWriteRefusesEachCaseValueThatDoesNotParseAsTheDataTypeOfItsColumn(final TestNamespace ns) {
    final List<JsonNode> cases = refusedWith(BAD_REQUEST);
    final OntologyConcept order = declareClass(createOntology(ns), "Order", ORDER);
    final Table orders = table(schema(ns), "orders", columnsOf(cases));

    assertEquals(47, cases.size());
    assertAll(
        cases.stream()
            .map(json -> refusal(json, () -> save(order, orders, filterBesideItsValue(json)))));
    assertEquals(List.of(), bindings(admin(), order).getAssets());
  }

  @Test
  void aRefusalNamesTheColumnItsDataTypeAndTheFormThatTheTypeExpects(final TestNamespace ns) {
    final OntologyConcept order = declareClass(createOntology(ns), "Order", ORDER);
    final Table orders = orders(schema(ns));

    assertRejected(NOT_A_WHOLE_NUMBER, () -> save(order, orders, filter("qty", EQUALS, "abc")));
    assertRejected(
        NOT_A_WHOLE_NUMBER, () -> save(order, orders, filter("qty", IN, List.of(1, "2 OR 1=1"))));
    assertRejected(
        "The value for column qty does not parse as INT: the type holds whole numbers from"
            + " -2147483648 to 2147483647",
        () -> save(order, orders, filter("qty", EQUALS, "2147483648")));
    assertRejected(
        "The value for column amount " + NOT_A_DECIMAL_NUMBER,
        () -> save(order, orders, filter("amount", GREATER_THAN, "1e3")));
    assertRejected(
        "The value for column active does not parse as BOOLEAN: a boolean is the JSON value true"
            + " or false",
        () -> save(order, orders, filter("active", EQUALS, "true")));
    assertRejected(
        "The value for column created_on does not parse as DATE: a date is written YYYY-MM-DD and"
            + " names a real calendar day",
        () -> save(order, orders, filter("created_on", LESS_THAN, "2024-02-30")));
    assertRejected(
        "The value for column created_at does not parse as TIMESTAMP: a timestamp is written"
            + " YYYY-MM-DD hh:mm:ss with at most six fraction digits and no offset",
        () -> save(order, orders, filter("created_at", EQUALS, "2024-01-01T10:30:00Z")));
    assertRejected(
        "SQL generation does not support column type JSON of column payload",
        () -> save(order, orders, filter("payload", EQUALS, "{}")));
    assertEquals(List.of(), bindings(admin(), order).getAssets());
  }

  @Test
  void aValueOfTheDataTypeOfItsColumnIsStoredAsItWasWrittenAndReadBack(final TestNamespace ns) {
    final OntologyConcept order = declareClass(createOntology(ns), "Order", ORDER);
    final Table orders = orders(schema(ns));
    final List<OntologyRowFilter> filters =
        List.of(
            filter("qty", EQUALS, "42"),
            filter("qty", IN, List.of(1, 2)),
            filter("amount", GREATER_THAN, "0.10"),
            filter("active", EQUALS, true),
            filter("created_on", LESS_THAN, "2024-02-29"),
            filter("created_at", GREATER_THAN_OR_EQUALS, "2024-01-01T10:30:00"),
            filter("status", NOT_EQUALS, "O'Brien"),
            filter("payload", IS_NOT_NULL, null));

    long revision = 0L;
    for (final OntologyRowFilter filter : filters) {
      final var saved = put(admin(), order, binding(orders).withRowFilter(filter), revision);
      revision = saved.getRevision();

      assertEquals(filter, saved.getAssets().getFirst().getRowFilter());
      assertEquals(filter, bindings(admin(), order).getAssets().getFirst().getRowFilter());
    }
  }

  /**
   * One case of the file writes through a change set. OntologyChangeSetBindingIT applies that
   * change set, so this test leaves the case out.
   */
  @Test
  void aCallerWithoutViewSampleDataSetsAndChangesNoRowFilterOfTheCases(final TestNamespace ns) {
    final List<JsonNode> cases =
        refusedWith(FORBIDDEN).stream().filter(json -> !json.get("input").has("via")).toList();
    final OntologyConcept order = declareClass(createOntology(ns), "Order", ORDER);
    final Table people =
        table(
            schema(ns),
            "people",
            column("salary", ColumnDataType.DECIMAL),
            column("ssn", ColumnDataType.VARCHAR));
    final OntologyRowFilter stored = filter("salary", LESS_THAN, 1);
    try (var fixtures = new RdfAccessFixtures("filterValue" + ns.shortPrefix())) {
      final var noSamples = fixtures.denyRole(MetadataOperation.VIEW_SAMPLE_DATA, Entity.TABLE);
      final var editor = fixtures.allowRole(MetadataOperation.EDIT_ALL, Entity.ONTOLOGY_CONCEPT);
      final var client =
          OntologyBindingFixtures.client(
              fixtures.userToken("editor", List.of(noSamples.getId(), editor.getId())));

      assertEquals(4, cases.size());
      assertAll(refusals(cases, client, order, people, 0L));
      put(admin(), order, binding(people).withRowFilter(stored), 0L);
      assertAll(refusals(cases, client, order, people, 1L));
      assertRejected(
          "The value for column salary " + NOT_A_DECIMAL_NUMBER,
          () ->
              put(
                  client,
                  order,
                  binding(people).withRowFilter(filter("salary", GREATER_THAN, "1e6")),
                  1L));
      assertEquals(stored, bindings(admin(), order).getAssets().getFirst().getRowFilter());
    }
  }

  private static Table orders(final DatabaseSchema schema) {
    return table(
        schema,
        "orders",
        column("status", ColumnDataType.VARCHAR),
        column("qty", ColumnDataType.INT),
        column("amount", ColumnDataType.DECIMAL),
        column("active", ColumnDataType.BOOLEAN),
        column("created_on", ColumnDataType.DATE),
        column("created_at", ColumnDataType.TIMESTAMP),
        column("payload", ColumnDataType.JSON));
  }

  /** The cases that a write must refuse with {@code status}. */
  private static List<JsonNode> refusedWith(final int status) {
    return OntologySqlValueCases.withOutcome("refusedAtSave").stream()
        .filter(json -> json.at("/expectedOutcome/status").asInt() == status)
        .toList();
  }

  /** One column for each column that the cases name, of the data type that the cases give it. */
  private static Column[] columnsOf(final List<JsonNode> cases) {
    final Map<String, ColumnDataType> types = new LinkedHashMap<>();
    cases.forEach(
        json ->
            types.merge(
                json.get("column").get(0).asText(),
                ColumnDataType.fromValue(json.get("columnType").asText()),
                (first, second) -> {
                  assertEquals(first, second, json.get("id").asText());
                  return first;
                }));
    return types.entrySet().stream()
        .map(entry -> accepted(entry.getKey(), entry.getValue()))
        .toArray(Column[]::new);
  }

  /** A column that the catalog accepts: a binary column has a length and an array a member type. */
  private static Column accepted(final String name, final ColumnDataType type) {
    final Column column = column(name, type);
    return switch (type) {
      case BINARY -> column.withDataLength(64);
      case ARRAY -> column.withArrayDataType(ColumnDataType.INT);
      default -> column;
    };
  }

  /** The row filter of a case that gives the column and the operator beside the value. */
  private static OntologyRowFilter filterBesideItsValue(final JsonNode json) {
    return filter(
        json.get("column").get(0).asText(),
        OntologyRowFilterOperator.fromValue(json.get("operator").asText()),
        JsonUtils.getObjectMapper().convertValue(json.get("input"), Object.class));
  }

  /** The row filter of a case that gives the whole filter as the request carries it. */
  private static OntologyRowFilter whole(final JsonNode json) {
    return JsonUtils.getObjectMapper().convertValue(json.get("input"), OntologyRowFilter.class);
  }

  private static void save(
      final OntologyConcept concept, final Table table, final OntologyRowFilter filter) {
    put(admin(), concept, binding(table).withRowFilter(filter), 0L);
  }

  /** What each case expects when {@code client} sends its row filter at {@code revision}. */
  private static Stream<Executable> refusals(
      final List<JsonNode> cases,
      final OpenMetadataClient client,
      final OntologyConcept concept,
      final Table table,
      final long revision) {
    return cases.stream()
        .map(
            json ->
                refusal(
                    json,
                    () ->
                        put(client, concept, binding(table).withRowFilter(whole(json)), revision)));
  }

  /** The refusal that a case expects: its status, and a message that holds each part it names. */
  private static Executable refusal(final JsonNode json, final Runnable request) {
    final List<String> parts = new ArrayList<>();
    json.at("/expectedOutcome/messageContains").forEach(part -> parts.add(part.asText()));
    return () ->
        assertRefused(
            json.get("id").asText(), json.at("/expectedOutcome/status").asInt(), parts, request);
  }

  private static void assertRejected(final String message, final Runnable request) {
    assertRefused(message, BAD_REQUEST, List.of(message), request);
  }

  private static void assertRefused(
      final String what, final int status, final List<String> parts, final Runnable request) {
    final var refused = assertThrows(OpenMetadataException.class, request::run, what);
    assertEquals(status, refused.getStatusCode(), () -> what + ": " + refused.getMessage());
    parts.forEach(
        part ->
            assertTrue(
                refused.getMessage().contains(part),
                () -> what + " expects '" + part + "' in " + refused.getMessage()));
  }
}
