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
import static org.openmetadata.service.ontology.OntologyMappingShapes.COLUMN_RELATION;
import static org.openmetadata.service.ontology.OntologyMappingShapes.LINK_TABLE;
import static org.openmetadata.service.ontology.OntologyMappingShapes.REPEATED_CONTRIBUTION;
import static org.openmetadata.service.ontology.OntologyMappingShapes.UNFILTERED_IDENTITY;
import static org.openmetadata.service.ontology.OntologyShapeCheckModel.limit;
import static org.openmetadata.service.ontology.OntologyShapeCheckModel.literals;

import java.net.URI;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.api.data.OntologyCheckedConstraint;
import org.openmetadata.schema.api.data.OntologyCheckedPart;
import org.openmetadata.schema.api.data.OntologyCheckedShape;
import org.openmetadata.schema.api.data.OntologyShapeCheck;
import org.openmetadata.schema.tests.TestCaseParameterValue;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.OntologyShapeConstraint;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.ontology.OntologyShapeCheckAnswer.Hidden;

/**
 * The answer as a caller reads it: one kind of entry for each outcome, every test as a request to
 * create a test case takes it, and nothing about a constraint that rests on a table the caller
 * may not view.
 */
class OntologyShapeCheckAnswerTest {
  private static final String POSTGRES = "Postgres";
  private static final String CUSTOM_SQL = "tableCustomSQLQuery";
  private static final String CUSTOMERS_LINK = "<#E::table::warehouse.sales.shop.customers>";

  /** The parameters after the statement, which say that the test passes at 0 violations. */
  private static final String PASSES_AT_NO_VIOLATION =
      "[{\"name\":\"strategy\",\"value\":\"COUNT\"},"
          + "{\"name\":\"operator\",\"value\":\"<=\"},"
          + "{\"name\":\"threshold\",\"value\":\"0\"}]";

  /**
   * The reference of the customers table without its entity type. The type of a reference comes
   * from the registry of entity types. This test does not load the registry and another test of
   * the same run may, so {@link #withoutEntityType} takes the type out of what is compared.
   */
  private static final String CUSTOMERS_TABLE =
      "{\"id\":\"7cc39a8b-6fb0-313c-b68f-2dc9b46b50d5\",\"name\":\"customers\","
          + "\"fullyQualifiedName\":\"warehouse.sales.shop.customers\","
          + "\"displayName\":\"customers\",\"deleted\":false}";

  private static final String CUSTOMER_BINDING =
      "{\"conceptId\":\"25c48fe2-1541-3ad0-9724-3f720ced92d6\","
          + "\"assetId\":\"7cc39a8b-6fb0-313c-b68f-2dc9b46b50d5\",\"revision\":1}";

  private static OntologyShapeCheckModel customers() {
    return new OntologyShapeCheckModel(UNFILTERED_IDENTITY, POSTGRES);
  }

  /** The parts of the one constraint, as the caller who may not view {@code hidden} reads them. */
  private static List<OntologyCheckedPart> parts(
      final OntologyShapeCheckModel model,
      final String type,
      final OntologyShapeConstraint constraint,
      final Set<UUID> hidden) {
    return shapes(model, type, hidden, constraint)
        .getFirst()
        .getConstraints()
        .getFirst()
        .getParts();
  }

  /** The parts with no entity type on the table reference of a check. */
  private static List<OntologyCheckedPart> withoutEntityType(
      final List<OntologyCheckedPart> parts) {
    parts.stream()
        .filter(part -> part.getChecks() != null)
        .flatMap(part -> part.getChecks().stream())
        .forEach(check -> check.getTable().setType(null));
    return parts;
  }

  /** The answer for a caller who may not view the tables {@code hidden} and may view the rest. */
  private static List<OntologyCheckedShape> shapes(
      final OntologyShapeCheckModel model,
      final String type,
      final Set<UUID> hidden,
      final OntologyShapeConstraint... constraints) {
    return shapes(model, type, new Hidden(hidden, Set.of(), Set.of()), constraints);
  }

  private static List<OntologyCheckedShape> shapes(
      final OntologyShapeCheckModel model,
      final String type,
      final Hidden hidden,
      final OntologyShapeConstraint... constraints) {
    return OntologyShapeCheckAnswer.shapes(
        model.facts(type), List.of(model.targeting(type, constraints)), hidden);
  }

  private static OntologyShapeCheck check(
      final OntologyShapeCheckModel model,
      final String type,
      final OntologyShapeConstraint constraint) {
    return parts(model, type, constraint, Set.of()).getFirst().getChecks().getFirst();
  }

  private static String parameter(final OntologyShapeCheck check, final String name) {
    return check.getParameterValues().stream()
        .filter(parameter -> parameter.getName().equals(name))
        .map(TestCaseParameterValue::getValue)
        .findFirst()
        .orElseThrow();
  }

  private static String verdict(final OntologyShapeCheck check) {
    return JsonUtils.pojoToJson(check.getParameterValues().subList(1, 4));
  }

  @Test
  void minCountOneIsTheCustomQueryTestWhereTheRowsOfTheTableAreItsRecordsToo() {
    final OntologyShapeCheckModel model =
        customers().primaryKey("customers", "id").notNull("customers", "email");
    final OntologyShapeCheck check =
        check(model, "Customer", model.on("customerEmail").withMinCount(1));
    assertEquals(CUSTOM_SQL, check.getTestDefinition());
    assertEquals(CUSTOMERS_LINK, check.getEntityLink());
    assertEquals(
        """
        SELECT COUNT(*) AS violations
        FROM (
          SELECT k.k0
          FROM (
            SELECT DISTINCT t0.id AS k0, t0.email AS v0
            FROM shop.customers t0
            WHERE t0.id IS NOT NULL
          ) k
          GROUP BY k.k0
          HAVING SUM(CASE WHEN k.v0 IS NOT NULL THEN 1 ELSE 0 END) < 1
        ) c""",
        parameter(check, "sqlExpression"));
    assertEquals(PASSES_AT_NO_VIOLATION, verdict(check));
    assertEquals(4, check.getParameterValues().size());
  }

  @Test
  void inIsTheCustomQueryTestWhereTheColumnIsNeverNullAndTheRowsAreTheRecordsToo() {
    final OntologyShapeCheckModel model =
        customers().primaryKey("customers", "id").notNull("customers", "email");
    final OntologyShapeCheck check =
        check(model, "Customer", model.on("customerEmail").withIn(literals("a", "b")));
    assertEquals(CUSTOM_SQL, check.getTestDefinition());
    assertEquals(CUSTOMERS_LINK, check.getEntityLink());
    assertEquals(
        """
        SELECT COUNT(*) AS violations
        FROM (
          SELECT DISTINCT t0.id AS k0
          FROM shop.customers t0
          WHERE t0.id IS NOT NULL
            AND t0.email NOT IN ('a', 'b')
        ) c""",
        parameter(check, "sqlExpression"));
    assertEquals(PASSES_AT_NO_VIOLATION, verdict(check));
    assertEquals(4, check.getParameterValues().size());
  }

  @Test
  void rangeIsTheCustomQueryTestWhereTheRowsOfTheTableAreItsRecordsToo() {
    final OntologyShapeCheckModel model =
        new OntologyShapeCheckModel(COLUMN_RELATION, POSTGRES).primaryKey("orders", "id");
    final OntologyShapeCheck check =
        check(
            model,
            "Order",
            model.on("orderTotal").withMinInclusive(limit("0")).withMaxInclusive(limit("1000.5")));
    assertEquals(CUSTOM_SQL, check.getTestDefinition());
    assertEquals("<#E::table::warehouse.sales.shop.orders>", check.getEntityLink());
    assertEquals(
        """
        SELECT COUNT(*) AS violations
        FROM (
          SELECT DISTINCT t0.id AS k0
          FROM shop.orders t0
          WHERE t0.id IS NOT NULL
            AND (t0.total < 0 OR t0.total > 1000.5)
        ) c""",
        parameter(check, "sqlExpression"));
    assertEquals(PASSES_AT_NO_VIOLATION, verdict(check));
    assertEquals(4, check.getParameterValues().size());
  }

  @Test
  void patternIsTheCustomQueryTestWithItsColonsEscapedInTheCountOnly() {
    final OntologyShapeCheckModel model = customers();
    final OntologyShapeCheck check =
        check(model, "Customer", model.on("customerEmail").withPattern("^[a-z]+:.$"));
    assertEquals(CUSTOM_SQL, check.getTestDefinition());
    assertEquals(CUSTOMERS_LINK, check.getEntityLink());
    assertEquals(List.of(List.of("email")), check.getColumns());
    assertEquals(
        """
        SELECT COUNT(*) AS violations
        FROM (
          SELECT DISTINCT t0.id AS k0
          FROM shop.customers t0
          WHERE t0.id IS NOT NULL
            AND NOT (CAST(t0.email AS text) COLLATE "C" ~ E'^[a-z]+\\:[^\\\\n\\\\r]$')
        ) c""",
        parameter(check, "sqlExpression"));
    assertEquals(
        """
        SELECT DISTINCT t0.id AS k0
        FROM shop.customers t0
        WHERE t0.id IS NOT NULL
          AND NOT (CAST(t0.email AS text) COLLATE "C" ~ E'^[a-z]+:[^\\\\n\\\\r]$')""",
        check.getInspectionQuery());
    assertEquals(PASSES_AT_NO_VIOLATION, verdict(check));
    assertEquals("[" + CUSTOMER_BINDING + "]", JsonUtils.pojoToJson(check.getReadBindings()));
  }

  @Test
  void aTestRunsItsCountWithColonsEscapedAndListsItsKeysAsAPersonReadsThem() {
    final OntologyShapeCheckModel model = customers();
    assertEquals(
        "[{\"part\":\"in\",\"outcome\":\"check\",\"checks\":[{"
            + "\"identity\":\"5f601e0183676bea515c7d2a3fc65c264a4e6358b42df7a0382c8e9b80572854\","
            + "\"table\":"
            + CUSTOMERS_TABLE
            + ",\"columns\":[[\"email\"]],"
            + "\"testDefinition\":\"tableCustomSQLQuery\","
            + "\"entityLink\":\"<#E::table::warehouse.sales.shop.customers>\","
            + "\"parameterValues\":[{\"name\":\"sqlExpression\",\"value\":\""
            + "SELECT COUNT(*) AS violations\\nFROM (\\n"
            + "  SELECT DISTINCT t0.id AS k0\\n  FROM shop.customers t0\\n"
            + "  WHERE t0.id IS NOT NULL\\n    AND t0.email NOT IN ('mailto\\\\:a', 'b')\\n) c\"},"
            + "{\"name\":\"strategy\",\"value\":\"COUNT\"},"
            + "{\"name\":\"operator\",\"value\":\"<=\"},"
            + "{\"name\":\"threshold\",\"value\":\"0\"}],"
            + "\"inspectionQuery\":\"SELECT DISTINCT t0.id AS k0\\nFROM shop.customers t0\\n"
            + "WHERE t0.id IS NOT NULL\\n  AND t0.email NOT IN ('mailto:a', 'b')\","
            + "\"readBindings\":["
            + CUSTOMER_BINDING
            + "]}]}]",
        JsonUtils.pojoToJson(
            withoutEntityType(
                parts(
                    model,
                    "Customer",
                    model.on("customerEmail").withIn(literals("mailto:a", "b")),
                    Set.of()))));
  }

  @Test
  void anAnswerWithoutATestSaysWhichKindItIsAndAReasonOnlyWhenItIsNotEnforceable() {
    final OntologyShapeCheckModel model = customers();
    assertEquals(
        "[{\"part\":\"minCount\",\"outcome\":\"heldByMapping\"},"
            + "{\"part\":\"pattern\",\"outcome\":\"notEnforceable\","
            + "\"reason\":\"patternNotPortable\"}]",
        JsonUtils.pojoToJson(
            parts(
                model,
                "Customer",
                model.on("customerEmail").withMinCount(0).withPattern("^\\d+$"),
                Set.of())));
    assertEquals(
        "[{\"part\":\"maxCount\",\"outcome\":\"notMapped\"}]",
        JsonUtils.pojoToJson(
            parts(
                model,
                "Customer",
                new OntologyShapeConstraint()
                    .withId("c2")
                    .withPath(URI.create("https://example.org/unfilteredIdentity#unbound"))
                    .withMaxCount(1),
                Set.of())));
  }

  @Test
  void aCheckIsNamedByWhatItChecksAndNotByAValueOfTheConstraint() {
    final OntologyShapeCheckModel model = customers();
    final String listed =
        check(model, "Customer", model.on("customerEmail").withIn(literals("a"))).getIdentity();
    assertEquals("5f601e0183676bea515c7d2a3fc65c264a4e6358b42df7a0382c8e9b80572854", listed);
    assertEquals(
        listed,
        check(model, "Customer", model.on("customerEmail").withIn(literals("a", "b", "c")))
            .getIdentity());
    assertEquals(
        "327d378c098bf5ae96b85be4b07fcc63093278a62dff2c38bb518f295604baf0",
        check(model, "Customer", model.on("customerEmail").withMinCount(1)).getIdentity());
  }

  @Test
  void aCheckOnALinkTableBelongsToItAndNamesTheRevisionOfEveryBindingItRead() {
    final OntologyShapeCheckModel model = new OntologyShapeCheckModel(LINK_TABLE, POSTGRES);
    final OntologyShapeCheck check =
        check(model, "Order", model.on("contains").withClassIri(LINK_TABLE.iri("Product")));
    assertEquals(
        "45a138d09a62daec111a6beb791f69f0d112a8e63be1f3e55fb9ef13500b145c", check.getIdentity());
    assertEquals("warehouse.sales.shop.order_items", check.getTable().getFullyQualifiedName());
    assertEquals("<#E::table::warehouse.sales.shop.order_items>", check.getEntityLink());
    assertEquals(List.of(List.of("product_sku")), check.getColumns());
    assertEquals(
        "[{\"conceptId\":\"3709c2f7-5944-3e4d-b2da-78de8278487b\","
            + "\"assetId\":\"b5ad3863-fafc-3abc-8825-22d9088467a4\",\"revision\":1},"
            + "{\"conceptId\":\"3709c2f7-5944-3e4d-b2da-78de8278487b\","
            + "\"assetId\":\"4a6b56cc-2fb6-31ef-8e8c-0cf153c56336\",\"revision\":1},"
            + "{\"conceptId\":\"ad7613c7-65d8-3f2f-a0b6-17f1b0497611\","
            + "\"assetId\":\"9d471789-03f5-3b02-a136-5d5206dff661\",\"revision\":2}]",
        JsonUtils.pojoToJson(check.getReadBindings()));
  }

  @Test
  void aConstraintOnAHiddenIdentityTableSaysOnlyHiddenForEachPart() {
    final OntologyShapeCheckModel model = customers();
    final Set<UUID> hidden = Set.of(model.mapping().id("customers"));
    assertEquals(
        "[{\"id\":\"c740db69-5948-3a3f-8958-af47e77417cb\",\"name\":\"shape\","
            + "\"severity\":\"Violation\",\"constraints\":["
            + "{\"id\":\"c1\",\"path\":\"https://example.org/unfilteredIdentity#customerEmail\","
            + "\"parts\":[{\"part\":\"minCount\",\"outcome\":\"hidden\"},"
            + "{\"part\":\"in\",\"outcome\":\"hidden\"}]},"
            + "{\"id\":\"c2\",\"path\":\"https://example.org/unfilteredIdentity#unbound\","
            + "\"parts\":[{\"part\":\"maxCount\",\"outcome\":\"hidden\"}]}]}]",
        JsonUtils.pojoToJson(
            shapes(
                model,
                "Customer",
                hidden,
                model.on("customerEmail").withMinCount(1).withIn(literals("a")),
                new OntologyShapeConstraint()
                    .withId("c2")
                    .withPath(URI.create("https://example.org/unfilteredIdentity#unbound"))
                    .withMaxCount(1))));
  }

  @Test
  void aConstraintAboutAHiddenPropertySaysOnlyHiddenForEachPartAndDoesNotNameTheProperty() {
    final OntologyShapeCheckModel model = customers();
    final Hidden hidden =
        new Hidden(Set.of(), Set.of(UNFILTERED_IDENTITY.iri("customerEmail")), Set.of());
    assertEquals(
        "[{\"id\":\"c740db69-5948-3a3f-8958-af47e77417cb\",\"name\":\"shape\","
            + "\"severity\":\"Violation\",\"constraints\":["
            + "{\"id\":\"c1\","
            + "\"parts\":[{\"part\":\"minCount\",\"outcome\":\"hidden\"},"
            + "{\"part\":\"in\",\"outcome\":\"hidden\"}]},"
            + "{\"id\":\"c2\",\"path\":\"https://example.org/unfilteredIdentity#customerName\","
            + "\"parts\":[{\"part\":\"minCount\",\"outcome\":\"heldByMapping\"}]}]}]",
        JsonUtils.pojoToJson(
            shapes(
                model,
                "Customer",
                hidden,
                model.on("customerEmail").withMinCount(1).withIn(literals("a")),
                model.on("customerName").withId("c2").withMinCount(0))));
  }

  @Test
  void aHiddenPropertyOnAHiddenTableIsNotNamedEither() {
    final OntologyShapeCheckModel model = customers();
    final Hidden hidden =
        new Hidden(
            Set.of(model.mapping().id("customers")),
            Set.of(UNFILTERED_IDENTITY.iri("customerEmail")),
            Set.of());
    assertEquals(
        "[{\"id\":\"c1\",\"parts\":[{\"part\":\"maxCount\",\"outcome\":\"hidden\"}]}]",
        JsonUtils.pojoToJson(
            shapes(model, "Customer", hidden, model.on("customerEmail").withMaxCount(1))
                .getFirst()
                .getConstraints()));
  }

  @Test
  void aHiddenTableThatHoldsOnePropertyHidesOnlyTheConstraintsOnThatProperty() {
    final OntologyShapeCheckModel model =
        new OntologyShapeCheckModel(REPEATED_CONTRIBUTION, POSTGRES);
    final List<OntologyCheckedShape> shapes =
        shapes(
            model,
            "Customer",
            Set.of(model.mapping().id("customer_addresses")),
            model.on("addressCity").withMaxCount(1).withIn(literals("London")),
            model.on("customerName").withId("c2").withMinCount(0));
    assertEquals(
        "[{\"id\":\"c1\",\"path\":\"https://example.org/repeatedContribution#addressCity\","
            + "\"parts\":[{\"part\":\"maxCount\",\"outcome\":\"hidden\"},"
            + "{\"part\":\"in\",\"outcome\":\"hidden\"}]},"
            + "{\"id\":\"c2\",\"path\":\"https://example.org/repeatedContribution#customerName\","
            + "\"parts\":[{\"part\":\"minCount\",\"outcome\":\"heldByMapping\"}]}]",
        JsonUtils.pojoToJson(shapes.getFirst().getConstraints()));
  }

  @Test
  void aHiddenTableThatAJoinReachesHidesEveryPartOfTheRelation() {
    final OntologyShapeCheckModel model = new OntologyShapeCheckModel(COLUMN_RELATION, POSTGRES);
    final List<OntologyCheckedShape> shapes =
        shapes(
            model,
            "Order",
            Set.of(model.mapping().id("customers")),
            model.on("placedBy").withMinCount(1).withClassIri(COLUMN_RELATION.iri("Customer")),
            model.on("orderTotal").withId("c2").withMinCount(0));
    assertEquals(
        "[{\"id\":\"c1\",\"path\":\"https://example.org/columnRelation#placedBy\","
            + "\"parts\":[{\"part\":\"minCount\",\"outcome\":\"hidden\"},"
            + "{\"part\":\"class\",\"outcome\":\"hidden\"}]},"
            + "{\"id\":\"c2\",\"path\":\"https://example.org/columnRelation#orderTotal\","
            + "\"parts\":[{\"part\":\"minCount\",\"outcome\":\"heldByMapping\"}]}]",
        JsonUtils.pojoToJson(shapes.getFirst().getConstraints()));
  }

  @Test
  void aClassPartThatNamesAHiddenClassHidesEveryPartOfItsConstraintAndKeepsThePath() {
    final OntologyShapeCheckModel model = new OntologyShapeCheckModel(LINK_TABLE, POSTGRES);
    final Hidden hidden = new Hidden(Set.of(), Set.of(), Set.of(LINK_TABLE.iri("Product")));
    final List<OntologyCheckedConstraint> constraints =
        shapes(
                model,
                "Order",
                hidden,
                model.on("contains").withMinCount(1).withClassIri(LINK_TABLE.iri("Product")),
                model.on("orderChannel").withId("c2").withMinCount(0))
            .getFirst()
            .getConstraints();
    assertEquals(
        "[{\"id\":\"c1\",\"path\":\"https://example.org/linkTable#contains\","
            + "\"parts\":[{\"part\":\"minCount\",\"outcome\":\"hidden\"},"
            + "{\"part\":\"class\",\"outcome\":\"hidden\"}]},"
            + "{\"id\":\"c2\",\"path\":\"https://example.org/linkTable#orderChannel\","
            + "\"parts\":[{\"part\":\"minCount\",\"outcome\":\"heldByMapping\"}]}]",
        JsonUtils.pojoToJson(constraints));
  }

  @Test
  void aHiddenAnswerDoesNotTellHowManyAnswersTheTablesGave() {
    final OntologyShapeCheckModel model =
        new OntologyShapeCheckModel(
            REPEATED_CONTRIBUTION,
            POSTGRES,
            List.of(
                OntologyMappingShapes.identity(
                    "Customer",
                    "customers",
                    List.of("id"),
                    null,
                    OntologyMappingShapes.bound("customerName", "name")),
                OntologyMappingShapes.contributing(
                    "Customer",
                    "customer_addresses",
                    List.of("customer_id"),
                    OntologyMappingShapes.bound("customerName", "city"))));
    model.mapping().table("customer_addresses").getColumns().stream()
        .filter(column -> column.getName().equals("city"))
        .forEach(column -> column.setDataType(ColumnDataType.CHAR));
    final OntologyShapeConstraint pattern = model.on("customerName").withPattern("^[0-9]+$");
    assertEquals(2, parts(model, "Customer", pattern, Set.of()).size());
    assertEquals(
        "[{\"part\":\"pattern\",\"outcome\":\"hidden\"}]",
        JsonUtils.pojoToJson(
            parts(model, "Customer", pattern, Set.of(model.mapping().id("customer_addresses")))));
  }
}
