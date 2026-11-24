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
import static org.openmetadata.service.ontology.OntologyMappingShapes.COMPOSITE_KEY;
import static org.openmetadata.service.ontology.OntologyMappingShapes.REPEATED_CONTRIBUTION;
import static org.openmetadata.service.ontology.OntologyMappingShapes.UNFILTERED_IDENTITY;
import static org.openmetadata.service.ontology.OntologyMappingShapes.bound;
import static org.openmetadata.service.ontology.OntologyMappingShapes.identity;
import static org.openmetadata.service.ontology.OntologyMappingShapes.integer;
import static org.openmetadata.service.ontology.OntologyMappingShapes.relation;
import static org.openmetadata.service.ontology.OntologyMappingShapes.table;
import static org.openmetadata.service.ontology.OntologyMappingShapes.text;
import static org.openmetadata.service.ontology.OntologyShapeCheckModel.FILTERED_TARGET;
import static org.openmetadata.service.ontology.OntologyShapeCheckModel.TWO_COLUMN_RELATION;
import static org.openmetadata.service.ontology.OntologyShapeCheckModel.limit;
import static org.openmetadata.service.ontology.OntologyShapeCheckModel.literals;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.type.OntologyBindingRole;
import org.openmetadata.schema.type.OntologyJoinStatus;
import org.openmetadata.schema.type.OntologyRowFilterOperator;
import org.openmetadata.schema.type.OntologyShapeConstraint;
import org.openmetadata.service.ontology.OntologyMappingShapes.BindingSpec;
import org.openmetadata.service.ontology.OntologyMappingShapes.ColumnBindingSpec;
import org.openmetadata.service.ontology.OntologyMappingShapes.FilterSpec;
import org.openmetadata.service.ontology.OntologyMappingShapes.JoinSpec;
import org.openmetadata.service.ontology.OntologyMappingShapes.Shape;
import org.openmetadata.service.ontology.OntologyShapeCheckSql.Statements;
import org.openmetadata.service.ontology.sql.SqlEngineFamily;

/**
 * The text of the generated shape checks that the golden files of the six mapping shapes do not
 * hold: a join of several columns, a filtered table on the far side of a join, a bound on one side,
 * a list with no member and a pattern with a backslash.
 */
class OntologyShapeCheckSqlTest {
  private static final String POSTGRES = "Postgres";

  /** An order names its customer by email, which is not the key of the customer table. */
  private static final Shape JOIN_OFF_THE_KEY =
      new Shape(
          "joinOffTheKey",
          List.of(
              table("customers", List.of(integer("id"), text("email"))),
              table("orders", List.of(integer("id"), text("customer_email")))),
          List.of("Order", "Customer"),
          List.of(relation("placedBy", "Order", "Customer")),
          List.of(
              identity("Customer", "customers", List.of("id"), null),
              identity(
                  "Order",
                  "orders",
                  List.of("id"),
                  null,
                  new ColumnBindingSpec(
                      "placedBy",
                      "customer_email",
                      new JoinSpec(
                          "customers",
                          OntologyJoinStatus.CONFIRMED,
                          List.of("customer_email"),
                          List.of("email"))))),
          List.of());

  private static String keys(
      final OntologyShapeCheckModel model, final String type, final OntologyShapeConstraint part) {
    return SqlEngineFamily.POSTGRES.finish(statements(model, type, part).keys()).sql();
  }

  private static Statements statements(
      final OntologyShapeCheckModel model, final String type, final OntologyShapeConstraint part) {
    return OntologyShapeCheckSql.write(model.check(type, part).probe());
  }

  private static OntologyShapeCheckModel shape(final Shape shape) {
    return new OntologyShapeCheckModel(shape, POSTGRES);
  }

  /** The addresses of the customers with a row filter on the table that holds them. */
  private static OntologyShapeCheckModel filteredAddresses() {
    return new OntologyShapeCheckModel(
        REPEATED_CONTRIBUTION,
        POSTGRES,
        List.of(
            identity("Customer", "customers", List.of("id"), null, bound("customerName", "name")),
            new BindingSpec(
                "Customer",
                "customer_addresses",
                OntologyBindingRole.CONTRIBUTING,
                List.of("customer_id"),
                new FilterSpec("country", OntologyRowFilterOperator.NOT_EQUALS, "XX"),
                List.of(bound("addressCity", "city")))));
  }

  @Test
  void classOverAJoinOfTwoColumnsComparesBothAndAsksBothForAValue() {
    final OntologyShapeCheckModel model = shape(TWO_COLUMN_RELATION);
    assertEquals(
        """
        SELECT DISTINCT t0.id AS k0
        FROM shop.shipments t0
        LEFT JOIN shop.crm_customers t1 ON t1.tenant_id = t0.tenant AND t1.customer_id = t0.customer
        WHERE t0.id IS NOT NULL
          AND t0.tenant IS NOT NULL
          AND t0.customer IS NOT NULL
          AND t1.tenant_id IS NULL""",
        keys(
            model,
            "Shipment",
            model.on("shippedTo").withClassIri(TWO_COLUMN_RELATION.iri("Account"))));
  }

  @Test
  void minCountOfARelationOfTwoColumnsCountsTheRowsWhereBothHoldAValue() {
    final OntologyShapeCheckModel model = shape(TWO_COLUMN_RELATION);
    assertEquals(
        """
        SELECT k.k0
        FROM (
          SELECT DISTINCT t0.id AS k0, t0.tenant AS v0, t0.customer AS v1
          FROM shop.shipments t0
          WHERE t0.id IS NOT NULL
        ) k
        GROUP BY k.k0
        HAVING SUM(CASE WHEN k.v0 IS NOT NULL AND k.v1 IS NOT NULL THEN 1 ELSE 0 END) < 1""",
        keys(model, "Shipment", model.on("shippedTo").withMinCount(1)));
  }

  @Test
  void classCarriesTheRowFilterOfTheClassItsValuesMustBeRecordsOf() {
    final OntologyShapeCheckModel model = shape(FILTERED_TARGET);
    assertEquals(
        """
        SELECT DISTINCT t0.id AS k0
        FROM shop.memberships t0
        LEFT JOIN shop.parties t1 ON t1.id = t0.party_id AND t1.kind = 'person'
        WHERE t0.id IS NOT NULL
          AND t0.party_id IS NOT NULL
          AND t1.id IS NULL""",
        keys(model, "Membership", model.on("heldBy").withClassIri(FILTERED_TARGET.iri("Person"))));
  }

  @Test
  void classOverAJoinOffTheKeyAsksTheKeyOfTheFoundRowForAValue() {
    final OntologyShapeCheckModel model = shape(JOIN_OFF_THE_KEY);
    assertEquals(
        """
        SELECT DISTINCT t0.id AS k0
        FROM shop.orders t0
        LEFT JOIN shop.customers t1 ON t1.email = t0.customer_email AND t1.id IS NOT NULL
        WHERE t0.id IS NOT NULL
          AND t0.customer_email IS NOT NULL
          AND t1.email IS NULL""",
        keys(model, "Order", model.on("placedBy").withClassIri(JOIN_OFF_THE_KEY.iri("Customer"))));
  }

  @Test
  void rangeWithOnlyAnUpperBoundComparesOnce() {
    final OntologyShapeCheckModel model = shape(COLUMN_RELATION);
    assertEquals(
        """
        SELECT DISTINCT t0.id AS k0
        FROM shop.orders t0
        WHERE t0.id IS NOT NULL
          AND t0.total > 100""",
        keys(model, "Order", model.on("orderTotal").withMaxInclusive(limit("100"))));
  }

  @Test
  void listWithNoMemberIsBrokenByEveryValue() {
    final OntologyShapeCheckModel model = shape(UNFILTERED_IDENTITY);
    assertEquals(
        """
        SELECT DISTINCT t0.id AS k0
        FROM shop.customers t0
        WHERE t0.id IS NOT NULL
          AND t0.email IS NOT NULL""",
        keys(model, "Customer", model.on("customerEmail").withIn(List.of())));
  }

  @Test
  void maxCountZeroFindsEveryRecordWithAValue() {
    final OntologyShapeCheckModel model = shape(UNFILTERED_IDENTITY);
    assertEquals(
        """
        SELECT k.k0
        FROM (
          SELECT DISTINCT t0.id AS k0, t0.email AS v0
          FROM shop.customers t0
          WHERE t0.id IS NOT NULL
            AND t0.email IS NOT NULL
        ) k
        GROUP BY k.k0
        HAVING COUNT(*) > 0""",
        keys(model, "Customer", model.on("customerEmail").withMaxCount(0)));
  }

  @Test
  void rowFilterOfATableThatHoldsThePropertyIsPartOfItsJoin() {
    final OntologyShapeCheckModel model = filteredAddresses();
    assertEquals(
        """
        SELECT k.k0
        FROM (
          SELECT DISTINCT t0.id AS k0, t1.city AS v0
          FROM shop.customers t0
          LEFT JOIN shop.customer_addresses t1 ON t1.customer_id = t0.id AND t1.country <> 'XX'
          WHERE t0.id IS NOT NULL
        ) k
        GROUP BY k.k0
        HAVING SUM(CASE WHEN k.v0 IS NOT NULL THEN 1 ELSE 0 END) < 1""",
        keys(model, "Customer", model.on("addressCity").withMinCount(1)));
    assertEquals(
        """
        SELECT DISTINCT t0.id AS k0
        FROM shop.customers t0
        JOIN shop.customer_addresses t1 ON t1.customer_id = t0.id AND t1.country <> 'XX'
        WHERE t0.id IS NOT NULL
          AND t1.city NOT IN ('London')""",
        keys(model, "Customer", model.on("addressCity").withIn(literals("London"))));
  }

  @Test
  void patternIsMatchedAgainstTheValueAsTextUnderTheCodePointCollation() {
    final OntologyShapeCheckModel model = shape(UNFILTERED_IDENTITY);
    assertEquals(
        """
        SELECT DISTINCT t0.id AS k0
        FROM shop.customers t0
        WHERE t0.id IS NOT NULL
          AND NOT (CAST(t0.email AS text) COLLATE "C" ~ '^[a-z]+$')""",
        keys(model, "Customer", model.on("customerEmail").withPattern("^[a-z]+$")));
  }

  @Test
  void patternWithABackslashIsWrittenAsAStringThatReadsItsEscapes() {
    final OntologyShapeCheckModel model = shape(UNFILTERED_IDENTITY);
    assertEquals(
        """
        SELECT DISTINCT t0.id AS k0
        FROM shop.customers t0
        WHERE t0.id IS NOT NULL
          AND NOT (CAST(t0.email AS text) COLLATE "C" ~ E'^[a-z]+[^\\\\n\\\\r]\\\\@example\\\\.org$')""",
        keys(
            model, "Customer", model.on("customerEmail").withPattern("^[a-z]+.\\@example\\.org$")));
  }

  @Test
  void patternOnATableThatAddsToTheRecordsJoinsItByTheKey() {
    final OntologyShapeCheckModel model = shape(COMPOSITE_KEY);
    assertEquals(
        """
        SELECT DISTINCT t0.tenant_id AS k0, t0.customer_id AS k1
        FROM shop.crm_customers t0
        JOIN shop.crm_customer_profile t1 ON t1.tenant = t0.tenant_id AND t1.customer = t0.customer_id
        WHERE t0.tenant_id IS NOT NULL
          AND t0.customer_id IS NOT NULL
          AND NOT (CAST(t1.tier AS text) COLLATE "C" ~ '^(gold|silver)$')""",
        keys(model, "Account", model.on("accountTier").withPattern("^(gold|silver)$")));
  }

  @Test
  void countQueryHoldsTheKeyListAndNothingThatOrdersOrLimitsIt() {
    final OntologyShapeCheckModel model = new OntologyShapeCheckModel(COLUMN_RELATION, "Mssql");
    final Statements statements =
        statements(model, "Order", model.on("orderTotal").withMinInclusive(limit("0")));
    assertEquals(
        """
        SELECT COUNT(*) AS violations
        FROM (
          SELECT DISTINCT t0.[id] AS k0
          FROM [shop].[orders] t0
          WHERE t0.[id] IS NOT NULL
            AND t0.[total] < 0
        ) c""",
        SqlEngineFamily.TSQL.finish(statements.count()).sql());
  }
}
