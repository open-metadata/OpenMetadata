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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.openmetadata.it.tests.OntologyBindingFixtures.assertRefused;
import static org.openmetadata.it.tests.OntologyBindingFixtures.ownerReader;
import static org.openmetadata.it.tests.OntologyMappingFixtures.admin;
import static org.openmetadata.schema.api.data.OntologyStatementDirection.FORWARD;
import static org.openmetadata.schema.api.data.OntologyStatementMeasure.LINK_COUNT;
import static org.openmetadata.schema.api.data.OntologyStatementMeasure.TOP_RECORDS;
import static org.openmetadata.schema.api.data.OntologyStatementVersion.DRAFT;
import static org.openmetadata.service.ontology.OntologyMappingShapes.COLUMN_RELATION;
import static org.openmetadata.service.ontology.OntologyMappingShapes.LINK_TABLE;
import static org.openmetadata.service.ontology.OntologyMappingShapes.columnPlan;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.function.Executable;
import org.openmetadata.it.util.RdfAccessFixtures;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.OntologyStatementKind;
import org.openmetadata.schema.api.data.OntologyStatementPlan;
import org.openmetadata.schema.api.data.OntologyStatementRelation;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyRelease;
import org.openmetadata.schema.type.OntologyJoinStatus;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.service.Entity;
import org.openmetadata.service.ontology.OntologyLinkShapes;
import org.openmetadata.service.ontology.OntologyMappingShapes.Ask;
import org.openmetadata.service.ontology.OntologyMappingShapes.BindingSpec;
import org.openmetadata.service.ontology.OntologyMappingShapes.ColumnBindingSpec;
import org.openmetadata.service.ontology.OntologyMappingShapes.JoinSpec;
import org.openmetadata.service.ontology.OntologyMappingShapes.PropertySpec;
import org.openmetadata.service.ontology.OntologyMappingShapes.Shape;

/**
 * Asks the aggregate endpoint for the number of links of a relation, over each of seven mappings of
 * a relation with the tables created in the database this suite runs on, and runs the statement
 * that comes back. A statement must be the golden text of its engine family, and the number it
 * returns must be the one that a person worked out from the rows.
 */
@ExtendWith(TestNamespaceExtension.class)
class OntologyLinkCountIT extends BaseOntologyApprovalIT {
  private static final String ORDER = "https://example.org/columnRelation#Order";
  private static final String CUSTOMER = "https://example.org/columnRelation#Customer";
  private static final String PLACED_BY = "https://example.org/columnRelation#placedBy";
  private static final String MEASURE_OF_A_RELATION =
      "A measure belongs to a relation. A count of the class takes no measure";
  private static final String RELATION_OR_COUNT =
      "An aggregate over a relation takes the relation and the direction together. A count of the"
          + " class takes neither, and no related class";

  @Test
  void aRelationHeldInAColumnCountsEachDistinctPairWithAKeyOnBothSides(final TestNamespace ns) {
    assertEquals(
        List.of(List.of(List.of("4")), List.of(List.of("3"))),
        links(ns, OntologyLinkShapes.COLUMN));
  }

  @Test
  void aLinkCountsOnlyARecordThatPassesTheRowFilterOfTheClassThatBindsTheRelation(
      final TestNamespace ns) {
    assertEquals(
        List.of(List.of(List.of("4")), List.of(List.of("2"))),
        links(ns, OntologyLinkShapes.FILTERED_START));
  }

  @Test
  void aRelationHeldInTwoColumnsCountsAPairOnlyWhenNeitherColumnIsNull(final TestNamespace ns) {
    assertEquals(
        List.of(List.of(List.of("4")), List.of(List.of("3"))),
        links(ns, OntologyLinkShapes.COMPOSITE_KEY));
  }

  @Test
  void aLinkTableThatRepeatsAPairCountsItOnce(final TestNamespace ns) {
    assertEquals(
        List.of(List.of(List.of("4")), List.of(List.of("3"))),
        links(ns, OntologyLinkShapes.LINK_TABLE));
  }

  @Test
  void aLinkTableOverATwoColumnKeyCountsEachPairOnce(final TestNamespace ns) {
    assertEquals(
        List.of(List.of(List.of("4")), List.of(List.of("3"))),
        links(ns, OntologyLinkShapes.COMPOSITE_LINK_TABLE));
  }

  @Test
  void aLinkTableOfAFilteredClassCountsOnlyTheLinksOfTheRecordsThatItKeeps(final TestNamespace ns) {
    assertEquals(
        List.of(List.of(List.of("3")), List.of(List.of("2"))),
        links(ns, OntologyLinkShapes.FILTERED_LINK_TABLE));
  }

  @Test
  void aTableThatHoldsARelationWithARowFilterOfItsOwnCountsOnlyTheRowsItKeeps(
      final TestNamespace ns) {
    assertEquals(
        List.of(List.of(List.of("2")), List.of(List.of("1"))),
        links(ns, OntologyLinkShapes.FILTERED_CONTRIBUTING));
  }

  @Test
  void aRequestWithNoMeasureStillGivesTheRecordsThatRelateToTheMost(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "defaultMeasure");
    final Ask top = COLUMN_RELATION.ask("aggregate-inverse");
    try (OntologyShapeFixture fixture =
        new OntologyShapeFixture(ns, ontology, COLUMN_RELATION).withRows()) {
      fixture.bindAll();
      activate(ns, ontology);

      final OntologyStatementPlan byDefault = fixture.ask(admin(), top, null);
      final OntologyStatementPlan named = fixture.ask(admin(), top.withMeasure(TOP_RECORDS), null);

      assertEquals(fixture.golden(top), byDefault.getSql() + "\n");
      assertEquals(byDefault, named);
      assertEquals(TOP_RECORDS, byDefault.getMeasure());
      assertEquals(8, byDefault.getRowCap());
      assertNull(
          fixture.ask(admin(), COLUMN_RELATION.ask("count"), null).getMeasure(),
          "A class count names no measure");
    }
  }

  @Test
  void aMeasureBelongsToARelation(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "measureOfAClass");
    final Ask count = COLUMN_RELATION.ask("count");
    final Ask forward = COLUMN_RELATION.ask("aggregate-forward").withMeasure(LINK_COUNT);
    try (OntologyShapeFixture fixture = new OntologyShapeFixture(ns, ontology, COLUMN_RELATION)) {
      fixture.bindAll();

      assertRefused(
          400,
          MEASURE_OF_A_RELATION,
          () -> fixture.ask(admin(), count.withMeasure(LINK_COUNT), DRAFT));
      assertRefused(
          400,
          MEASURE_OF_A_RELATION,
          () -> fixture.ask(admin(), count.withMeasure(TOP_RECORDS), DRAFT));
      assertRefused(
          400, RELATION_OR_COUNT, () -> fixture.ask(admin(), withoutDirection(forward), DRAFT));
      assertEquals(
          OntologyStatementKind.AGGREGATE, fixture.ask(admin(), forward, DRAFT).getStatement());
    }
  }

  @Test
  void aLinkCountIsRefusedLikeTheRecordsThatRelateToTheMost(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "linkRefusals");
    final BindingSpec orders = COLUMN_RELATION.binding("Order", "orders");
    final List<Ask> both =
        List.of(
            COLUMN_RELATION.ask("aggregate-forward").withMeasure(LINK_COUNT),
            COLUMN_RELATION.ask("aggregate-inverse").withMeasure(LINK_COUNT));
    try (OntologyShapeFixture fixture = new OntologyShapeFixture(ns, ontology, COLUMN_RELATION)) {
      fixture.bind(COLUMN_RELATION.binding("Customer", "customers"));

      fixture.bind(withColumns(orders, List.of(orders.columns().getFirst())));
      both.forEach(
          ask ->
              assertRefused(
                  409,
                  "Relation "
                      + PLACED_BY
                      + " has no join from class "
                      + ORDER
                      + " to the identity table of class "
                      + CUSTOMER,
                  () -> fixture.ask(admin(), ask, DRAFT)));
      fixture.bind(
          withColumns(
              orders,
              List.of(
                  orders.columns().getFirst(),
                  new ColumnBindingSpec(
                      "placedBy",
                      "customer_id",
                      new JoinSpec(
                          "customers",
                          OntologyJoinStatus.INFERRED,
                          List.of("customer_id"),
                          List.of("id"))))));
      both.forEach(
          ask ->
              assertRefused(
                  409,
                  "The join of relation "
                      + PLACED_BY
                      + " from class "
                      + ORDER
                      + " to class "
                      + CUSTOMER
                      + " is not confirmed",
                  () -> fixture.ask(admin(), ask, DRAFT)));
      fixture.bind(orders);
      both.forEach(
          ask ->
              assertEquals(
                  OntologyStatementKind.AGGREGATE,
                  fixture.ask(admin(), ask, DRAFT).getStatement()));
    }
  }

  @Test
  void aReaderWhoMayNotViewAnIdentityTableIsRefusedByClassAndNeverByTable(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "linkHidden");
    final Ask forward = COLUMN_RELATION.ask("aggregate-forward").withMeasure(LINK_COUNT);
    final Ask inverse = COLUMN_RELATION.ask("aggregate-inverse").withMeasure(LINK_COUNT);
    try (OntologyShapeFixture fixture = new OntologyShapeFixture(ns, ontology, COLUMN_RELATION);
        var first = new RdfAccessFixtures("linkCustomers" + ns.shortPrefix());
        var second = new RdfAccessFixtures("linkOrders" + ns.shortPrefix())) {
      fixture.bindAll();
      activate(ns, ontology);
      final OpenMetadataClient seesCustomers = ownerReader(first, Entity.TABLE);
      fixture.ownedBy(seesCustomers, "customers");
      final OpenMetadataClient seesOrders = ownerReader(second, Entity.TABLE);
      fixture.ownedBy(seesOrders, "orders");

      assertRefused(
          403,
          "The identity table of class " + ORDER + " is not visible to you",
          () -> fixture.ask(seesCustomers, forward, null));
      assertRefused(
          403,
          "The identity table of class " + CUSTOMER + " is not visible to you",
          () -> fixture.ask(seesOrders, inverse, null));
      assertEquals(
          OntologyStatementKind.AGGREGATE, fixture.ask(admin(), forward, null).getStatement());
    }
  }

  @Test
  void aReaderWhoMayNotViewTheLinkTableOfARelationIsRefusedWithoutItBeingNamed(
      final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "linkHiddenTable");
    final Ask forward = LINK_TABLE.ask("aggregate-forward").withMeasure(LINK_COUNT);
    try (OntologyShapeFixture fixture = new OntologyShapeFixture(ns, ontology, LINK_TABLE);
        var access = new RdfAccessFixtures("linkItems" + ns.shortPrefix())) {
      fixture.bindAll();
      activate(ns, ontology);
      final OpenMetadataClient reader = ownerReader(access, Entity.TABLE);
      fixture.ownedBy(reader, "orders", "products");

      assertRefused(
          403,
          "The table that links class https://example.org/linkTable#Order to class"
              + " https://example.org/linkTable#Product for relation"
              + " https://example.org/linkTable#contains is not visible to you",
          () -> fixture.ask(reader, forward, null));
    }
  }

  /**
   * Binds the shape over real tables, activates a release and asks the link count of each
   * direction as a request that names no version.
   *
   * @return the rows of each ask, forward first
   */
  private static List<List<List<String>>> links(final TestNamespace ns, final Shape shape) {
    final Ontology ontology = createOntology(ns, shape.name());
    final List<List<List<String>>> rows = new ArrayList<>();
    try (OntologyShapeFixture fixture = new OntologyShapeFixture(ns, ontology, shape).withRows()) {
      fixture.bindAll();
      final OntologyRelease release = current(activate(ns, ontology));
      assertAll(
          shape.asks().stream()
              .map(ask -> (Executable) () -> rows.add(answered(fixture, shape, ask, release))));
    }
    return List.copyOf(rows);
  }

  private static List<List<String>> answered(
      final OntologyShapeFixture fixture,
      final Shape shape,
      final Ask ask,
      final OntologyRelease release) {
    final OntologyStatementPlan plan = fixture.ask(admin(), ask, null);
    final String name = shape.name() + " " + ask.name();

    assertEquals(fixture.golden(ask), plan.getSql() + "\n", name + " sql");
    assertEquals(plan.getSql(), plan.getEscapedSql(), name + " escapedSql");
    assertFalse(plan.getSql().contains("ORDER BY"), name + " has an order");
    assertFalse(plan.getSql().contains("LIMIT"), name + " has a limit");
    assertFalse(plan.getSql().contains("TOP"), name + " has a limit");
    assertEquals(OntologyStatementKind.AGGREGATE, plan.getStatement(), name + " statement");
    assertEquals(LINK_COUNT, plan.getMeasure(), name + " measure");
    assertEquals(fixture.family(), plan.getFamily().value(), name + " family");
    assertEquals(fixture.tablesOf(ask), plan.getTables(), name + " tables");
    assertEquals(ask.columns(), columnPlan(plan.getColumns()), name + " columns");
    assertEquals(1, plan.getRowCap(), name + " rowCap");
    assertFalse(plan.getExtraRow(), name + " extraRow");
    assertEquals(relationOf(shape, ask), plan.getRelation(), name + " relation");
    assertEquals(
        List.of(fixture.revisionOf(ask.type()), fixture.revisionOf(relatedTo(shape, ask))),
        plan.getBindingRevisions(),
        name + " revisions");
    assertEquals(release.getId(), plan.getVersion().getReleaseId(), name + " release");
    final List<List<String>> rows = OntologyShapeFixture.run(plan.getSql());
    assertEquals(ask.rows(), rows, name + " rows");
    return rows;
  }

  private static OntologyStatementRelation relationOf(final Shape shape, final Ask ask) {
    return new OntologyStatementRelation()
        .withPropertyIri(shape.iri(ask.relation()))
        .withDirection(ask.direction())
        .withRelatedClassIri(shape.iri(relatedTo(shape, ask)));
  }

  /** The class at the far end of the relation: its range forward and its domain going back. */
  private static String relatedTo(final Shape shape, final Ask ask) {
    final PropertySpec relation = shape.property(ask.relation());
    return ask.direction() == FORWARD ? relation.range() : relation.domain();
  }

  private static Ask withoutDirection(final Ask ask) {
    return new Ask(
        ask.name(),
        ask.kind(),
        ask.type(),
        ask.matchText(),
        ask.key(),
        ask.relation(),
        null,
        ask.columns(),
        ask.rows(),
        ask.measure());
  }

  private static BindingSpec withColumns(
      final BindingSpec spec, final List<ColumnBindingSpec> columns) {
    return new BindingSpec(
        spec.type(), spec.table(), spec.role(), spec.key(), spec.filter(), columns);
  }
}
