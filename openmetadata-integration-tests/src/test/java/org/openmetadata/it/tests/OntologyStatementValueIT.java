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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.tests.OntologyMappingFixtures.admin;
import static org.openmetadata.it.tests.OntologyMappingFixtures.binding;
import static org.openmetadata.it.tests.OntologyMappingFixtures.column;
import static org.openmetadata.it.tests.OntologyMappingFixtures.put;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseTestFactory;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.schema.api.data.CreateOntologyProperty;
import org.openmetadata.schema.api.data.OntologyFindStatementRequest;
import org.openmetadata.schema.api.data.OntologyOpenStatementRequest;
import org.openmetadata.schema.api.data.OntologyStatementPlan;
import org.openmetadata.schema.api.data.OntologyStatementVersion;
import org.openmetadata.schema.api.services.CreateDatabaseService;
import org.openmetadata.schema.api.services.CreateDatabaseService.DatabaseServiceType;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.OntologyAssetBinding;
import org.openmetadata.schema.type.OntologyBindingRole;
import org.openmetadata.schema.type.OntologyPropertyKind;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;

/**
 * Sends every key and every search text of the value cases file through the statement endpoints.
 * A key goes to {@code open} and a search text goes to {@code find}, each on a class whose
 * identity table sits in a service of the engine family that the case is written for. The text
 * that a case expects must be the text in {@code escapedSql}, and a value that a case refuses
 * must be a 400 on every family.
 *
 * <p>One key case has the outcome {@code bound}. It gives values that a later statement reads
 * from an earlier result and binds as parameters. A plan holds its values in its text and has no
 * parameters, so no endpoint takes that case.
 */
class OntologyStatementValueIT {
  private static final TestNamespace NAMESPACE = new TestNamespace("OntologyStatementValueIT");
  private static final URI XSD_STRING = URI.create("http://www.w3.org/2001/XMLSchema#string");
  private static final String KEY = "keyValue";
  private static final String SEARCH = "searchText";
  private static final String RENDERED = "rendered";
  private static final String REFUSED = "refusedAtRequest";
  private static final String ANY_FAMILY = "any";
  private static final String TSQL = "tsql";
  private static final Column SEARCHED = column("name", ColumnDataType.VARCHAR);

  /**
   * One subject key that the cases give values for.
   *
   * @param searched the column that holds the display name, or null when the class has none
   */
  private record KeyTable(String table, List<Column> key, Column searched) {
    Column[] columns() {
      return Stream.concat(key.stream(), Stream.ofNullable(searched)).toArray(Column[]::new);
    }

    String signature() {
      return OntologyStatementValueIT.signature(key);
    }
  }

  private static final List<KeyTable> KEY_TABLES =
      List.of(
          new KeyTable(
              "customers_by_number",
              List.of(column("customer_no", ColumnDataType.VARCHAR)),
              SEARCHED),
          new KeyTable(
              "customers_by_tenant",
              List.of(
                  column("tenant_id", ColumnDataType.VARCHAR),
                  column("customer_id", ColumnDataType.INT)),
              null),
          new KeyTable("customers_by_id", List.of(column("customer_id", ColumnDataType.INT)), null),
          new KeyTable(
              "customers_by_day", List.of(column("created_on", ColumnDataType.DATE)), null));

  /** The class of each engine family that each key identifies, by family and key signature. */
  private static final Map<String, OntologyConcept> CLASSES = new ConcurrentHashMap<>();

  @BeforeAll
  static void bindAClassForEveryKeyInAServiceOfEveryFamily() {
    final Ontology ontology = BaseOntologyApprovalIT.createOntology(NAMESPACE, "statementValues");
    firstServiceTypes().forEach((family, serviceType) -> bind(ontology, family, serviceType));
  }

  @AfterAll
  static void deleteWhatTheClassCreated() {
    BaseOntologyIT.deleteRoots(NAMESPACE);
  }

  static Stream<Arguments> renderedKeys() {
    return cases(KEY, RENDERED).map(json -> Arguments.of(json.get("id").asText(), json));
  }

  static Stream<Arguments> renderedSearches() {
    return cases(SEARCH, RENDERED).map(json -> Arguments.of(json.get("id").asText(), json));
  }

  /** Every refused key and search text, once for each engine family. */
  static Stream<Arguments> refusedOnEveryFamily() {
    final List<String> families = List.copyOf(firstServiceTypes().keySet());
    return Stream.concat(cases(KEY, REFUSED), cases(SEARCH, REFUSED))
        .flatMap(
            json ->
                families.stream()
                    .map(family -> Arguments.of(json.get("id").asText(), family, json)));
  }

  @Test
  void everyKeyAndSearchCaseIsSentToAnEndpointOrIsTheOneBoundCase() {
    final Map<String, Long> outcomes =
        Stream.concat(
                OntologySqlValueCases.onPath(KEY).stream(),
                OntologySqlValueCases.onPath(SEARCH).stream())
            .collect(
                Collectors.groupingBy(
                    json ->
                        json.get("path").asText() + " " + json.at("/expectedOutcome/kind").asText(),
                    Collectors.counting()));

    assertEquals(
        Map.of(
            "keyValue rendered", 45L,
            "keyValue refusedAtRequest", 7L,
            "keyValue bound", 1L,
            "searchText rendered", 81L,
            "searchText refusedAtRequest", 2L),
        outcomes);
    assertEquals(9, firstServiceTypes().size());
    assertEquals(
        List.of(ANY_FAMILY),
        Stream.concat(cases(KEY, REFUSED), cases(SEARCH, REFUSED))
            .map(json -> json.get("engineFamily").asText())
            .distinct()
            .toList());
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("renderedKeys")
  void aKeyReachesTheEscapedStatementAsItsCaseWritesIt(final String id, final JsonNode json) {
    final String family = json.get("engineFamily").asText();
    final List<Object> key = keyOf(json);
    final String[] parts = json.at("/expectedOutcome/text").asText().split(" \\| ", key.size());

    final OntologyStatementPlan plan = open(typeOf(family, json), key);

    final List<String> where = whereLines(plan.getEscapedSql());
    for (int part = 0; part < parts.length; part++) {
      assertTrue(where.get(part).endsWith(" = " + parts[part]), plan::getEscapedSql);
    }
    assertEquals(limitLines(family, "LIMIT 101"), where.subList(parts.length, where.size()));
    assertEquals(family, plan.getFamily().value());
    assertEquals(plan.getEscapedSql().replace("\\:", ":"), plan.getSql());
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("renderedSearches")
  void aSearchTextReachesTheEscapedStatementAsItsCaseWritesIt(
      final String id, final JsonNode json) {
    final String family = json.get("engineFamily").asText();
    final String text = json.at("/expectedOutcome/text").asText();

    final OntologyStatementPlan plan = find(typeOf(family, json), json.get("input").asText());

    final List<String> where = whereLines(plan.getEscapedSql());
    assertTrue(where.get(0).endsWith(" IS NOT NULL"), plan::getEscapedSql);
    assertTrue(where.get(1).endsWith(" LIKE " + text), plan::getEscapedSql);
    assertEquals(limitLines(family, "LIMIT 25"), where.subList(2, where.size()));
    assertEquals(family, plan.getFamily().value());
    assertEquals(plan.getEscapedSql().replace("\\:", ":"), plan.getSql());
  }

  @ParameterizedTest(name = "{0} {1}")
  @MethodSource("refusedOnEveryFamily")
  void aValueThatItsCaseRefusesIsRefusedOnEveryFamily(
      final String id, final String family, final JsonNode json) {
    final OntologyConcept type = typeOf(family, json);

    final OpenMetadataException refused =
        assertThrows(
            OpenMetadataException.class,
            () -> {
              if (KEY.equals(json.get("path").asText())) {
                open(type, keyOf(json));
              } else {
                find(type, json.get("input").asText());
              }
            });

    assertEquals(json.at("/expectedOutcome/status").asInt(), refused.getStatusCode());
    for (final JsonNode words : json.at("/expectedOutcome/messageContains")) {
      assertTrue(refused.getMessage().contains(words.asText()), refused::getMessage);
    }
  }

  private static Stream<JsonNode> cases(final String path, final String outcome) {
    return OntologySqlValueCases.onPath(path).stream()
        .filter(json -> outcome.equals(json.at("/expectedOutcome/kind").asText()));
  }

  /** The first service type that the cases list for each engine family, in the order of the file. */
  private static Map<String, String> firstServiceTypes() {
    final Map<String, String> first = new LinkedHashMap<>();
    Stream.concat(cases(KEY, RENDERED), cases(SEARCH, RENDERED))
        .forEach(
            json ->
                first.putIfAbsent(
                    json.get("engineFamily").asText(), json.at("/serviceTypes/0").asText()));
    return first;
  }

  private static void bind(final Ontology ontology, final String family, final String serviceType) {
    final DatabaseService service =
        NAMESPACE.trackRoot(
            Entity.DATABASE_SERVICE,
            admin()
                .databaseServices()
                .create(
                    new CreateDatabaseService()
                        .withName(NAMESPACE.prefix(family))
                        .withServiceType(DatabaseServiceType.fromValue(serviceType))));
    final DatabaseSchema schema =
        DatabaseSchemaTestFactory.create(
            DatabaseTestFactory.create(NAMESPACE, service.getFullyQualifiedName())
                .getFullyQualifiedName(),
            "sales");
    KEY_TABLES.forEach(keyed -> bind(ontology, family, schema, keyed));
  }

  private static void bind(
      final Ontology ontology,
      final String family,
      final DatabaseSchema schema,
      final KeyTable keyed) {
    final String name = family + "_" + keyed.table();
    final OntologyConcept type =
        BaseOntologyApprovalIT.declareClass(
            ontology, name, URI.create("https://example.org/values#" + name));
    final Table table = OntologyMappingFixtures.table(schema, keyed.table(), keyed.columns());
    final OntologyAssetBinding identity =
        binding(
            table,
            OntologyBindingRole.IDENTITY,
            keyed.key().stream().map(Column::getName).toArray(String[]::new));
    CLASSES.put(family + " " + keyed.signature(), type);
    if (keyed.searched() != null) {
      identity.withColumns(
          List.of(column(displayName(ontology, type), keyed.searched().getName())));
      CLASSES.put(family + " " + signature(List.of(keyed.searched())), type);
    }
    put(admin(), type, identity, 0L);
  }

  private static OntologyProperty displayName(final Ontology ontology, final OntologyConcept type) {
    return admin()
        .ontologyProperties()
        .create(
            new CreateOntologyProperty()
                .withName(type.getName() + "_name")
                .withOntology(ontology.getFullyQualifiedName())
                .withKind(OntologyPropertyKind.DATA)
                .withDomain(List.of(type.getIri()))
                .withRange(List.of(XSD_STRING))
                .withIsDisplayName(true));
  }

  /** The class of the family whose key, or whose display name, is the column of the case. */
  private static OntologyConcept typeOf(final String family, final JsonNode json) {
    final JsonNode column = json.get("column");
    final List<String> names = new ArrayList<>();
    if (column.get(0).isArray()) {
      column.forEach(path -> names.add(path.get(0).asText()));
    } else {
      names.add(column.get(0).asText());
    }
    final String signature = String.join(",", names) + "|" + json.get("columnType").asText();
    return Objects.requireNonNull(
        CLASSES.get(family + " " + signature), () -> "No class has the columns " + signature);
  }

  private static String signature(final List<Column> columns) {
    return columns.stream().map(Column::getName).collect(Collectors.joining(","))
        + "|"
        + columns.stream()
            .map(column -> column.getDataType().value())
            .collect(Collectors.joining(","));
  }

  /** The input of a key case is the whole key when it is a list, and its one value otherwise. */
  private static List<Object> keyOf(final JsonNode json) {
    final Object input = JsonUtils.treeToValue(json.get("input"), Object.class);
    return input instanceof List<?> parts
        ? new ArrayList<>(parts)
        : Collections.singletonList(input);
  }

  private static OntologyStatementPlan open(final OntologyConcept type, final List<Object> key) {
    return statement(
        type,
        "open",
        new OntologyOpenStatementRequest()
            .withVersion(OntologyStatementVersion.DRAFT)
            .withKey(key));
  }

  private static OntologyStatementPlan find(final OntologyConcept type, final String matchText) {
    return statement(
        type,
        "find",
        new OntologyFindStatementRequest()
            .withVersion(OntologyStatementVersion.DRAFT)
            .withMatchText(matchText));
  }

  private static OntologyStatementPlan statement(
      final OntologyConcept type, final String kind, final Object request) {
    return admin()
        .getHttpClient()
        .execute(
            HttpMethod.POST,
            "/v1/ontologyConcepts/" + type.getId() + "/statements/" + kind,
            request,
            OntologyStatementPlan.class);
  }

  /** The lines of a statement from its {@code WHERE} on. */
  private static List<String> whereLines(final String sql) {
    return sql.substring(sql.indexOf("\nWHERE ") + 1).lines().toList();
  }

  /** T-SQL writes its row limit after {@code SELECT}, so nothing follows its last condition. */
  private static List<String> limitLines(final String family, final String limit) {
    return TSQL.equals(family) ? List.of() : List.of(limit);
  }
}
