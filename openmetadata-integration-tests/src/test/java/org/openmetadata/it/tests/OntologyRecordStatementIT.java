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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.tests.OntologyBindingFixtures.assertRefused;
import static org.openmetadata.it.tests.OntologyBindingFixtures.ownerReader;
import static org.openmetadata.it.tests.OntologyMappingFixtures.admin;
import static org.openmetadata.service.ontology.OntologyMappingShapes.COLUMN_RELATION;
import static org.openmetadata.service.ontology.OntologyMappingShapes.COMPOSITE_KEY;
import static org.openmetadata.service.ontology.OntologyMappingShapes.FILTERED_IDENTITY;
import static org.openmetadata.service.ontology.OntologyMappingShapes.LINK_TABLE;
import static org.openmetadata.service.ontology.OntologyMappingShapes.PAGED_COMPOSITE_RELATED_KEY;
import static org.openmetadata.service.ontology.OntologyMappingShapes.REPEATED_CONTRIBUTION;
import static org.openmetadata.service.ontology.OntologyMappingShapes.UNFILTERED_IDENTITY;
import static org.openmetadata.service.ontology.OntologyMappingShapes.columnPlan;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.function.Executable;
import org.openmetadata.it.util.RdfAccessFixtures;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.OntologyStatementBindingRevision;
import org.openmetadata.schema.api.data.OntologyStatementDirection;
import org.openmetadata.schema.api.data.OntologyStatementKind;
import org.openmetadata.schema.api.data.OntologyStatementPlan;
import org.openmetadata.schema.api.data.OntologyStatementRelation;
import org.openmetadata.schema.api.data.OntologyStatementVersion;
import org.openmetadata.schema.api.data.OntologyStatementVersionRead;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyRelease;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.service.Entity;
import org.openmetadata.service.ontology.OntologyMappingShapes.Ask;
import org.openmetadata.service.ontology.OntologyMappingShapes.BindingSpec;
import org.openmetadata.service.ontology.OntologyMappingShapes.PropertySpec;
import org.openmetadata.service.ontology.OntologyMappingShapes.Shape;

/**
 * Asks the four statement endpoints of a class about each mapping shape, with the tables of the
 * shape created in the database this suite runs on, and runs every statement that comes back. A
 * statement must be the golden text of its engine family, and must return the rows that the shape
 * says its tables hold.
 */
@ExtendWith(TestNamespaceExtension.class)
class OntologyRecordStatementIT extends BaseOntologyApprovalIT {
  /** The rows a statement may return: its row cap, and whether it asks for one row more. */
  private record Limit(int rowCap, boolean extraRow) {
    int rows() {
      return extraRow ? rowCap + 1 : rowCap;
    }
  }

  private static final Limit FIND = new Limit(25, false);
  private static final Limit OPEN = new Limit(100, true);
  private static final Limit EXPAND = new Limit(25, true);
  private static final Limit TOP_RECORDS = new Limit(8, false);
  private static final Limit COUNT = new Limit(1, false);

  @Test
  void anIdentityTableWithoutAFilterAnswersEveryStatement(final TestNamespace ns) {
    final Map<String, List<List<String>>> rows = everyStatement(ns, UNFILTERED_IDENTITY);

    assertEquals(List.of(List.of("3")), rows.get("count"));
  }

  @Test
  void twoClassesOverOneFilteredTableEachAnswerWithTheirOwnRows(final TestNamespace ns) {
    final Map<String, List<List<String>>> rows = everyStatement(ns, FILTERED_IDENTITY);

    assertEquals(List.of(List.of("2")), rows.get("person-count"));
    assertEquals(List.of(List.of("2")), rows.get("organization-count"));
  }

  @Test
  void aTwoColumnKeyPairsWithItsContributingTableByPosition(final TestNamespace ns) {
    final Map<String, List<List<String>>> rows = everyStatement(ns, COMPOSITE_KEY);

    assertEquals(List.of(List.of("eu", "42", "Northwind", "gold")), rows.get("open"));
  }

  @Test
  void aContributingTableWithSeveralRowsForOneKeyGivesSeveralRows(final TestNamespace ns) {
    final Map<String, List<List<String>>> rows = everyStatement(ns, REPEATED_CONTRIBUTION);

    assertEquals(3, rows.get("open").size());
  }

  @Test
  void aRelationHeldInAColumnIsFollowedBothWaysAndPagedByOneExtraRow(final TestNamespace ns) {
    final Map<String, List<List<String>>> rows = everyStatement(ns, COLUMN_RELATION);

    assertEquals(26, rows.get("expand-inverse-page").size());
    assertEquals(25, rows.get("find").size());
    assertEquals(List.of(List.of("31", "2", "Grace Hopper")), rows.get("expand-forward"));
    assertEquals(List.of(List.of("31", "2", "Grace Hopper")), rows.get("expand-forward-after"));
  }

  @Test
  void aRelationHeldInALinkTableIsFollowedBothWays(final TestNamespace ns) {
    final Map<String, List<List<String>>> rows = everyStatement(ns, LINK_TABLE);

    assertEquals(
        List.of(
            List.of("A-1", "Anvil", "2"),
            List.of("B-2", "Bolt", "1"),
            List.of("C-3", "Crate", "1")),
        rows.get("aggregate-inverse"));
    assertEquals(
        List.of(List.of("1", "B-2", "Bolt"), List.of("1", "C-3", "Crate")),
        rows.get("expand-forward-after"));
  }

  @Test
  void aRelatedKeyOfTwoColumnsIsFollowedBothWaysAndStartsAfterAGivenKey(final TestNamespace ns) {
    final Map<String, List<List<String>>> rows = everyStatement(ns, PAGED_COMPOSITE_RELATED_KEY);

    assertEquals(List.of(List.of("b", "7", "1", "Main Ledger")), rows.get("expand-forward"));
    assertEquals(List.of(List.of("b", "7", "1", "Main Ledger")), rows.get("expand-forward-after"));
  }

  @Test
  void aContributingTableTheReaderMayNotViewLeavesTheStatementAndIsNamedNowhere(
      final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "hiddenContribution");
    final Ask open = REPEATED_CONTRIBUTION.ask("open");
    try (OntologyShapeFixture fixture =
            new OntologyShapeFixture(ns, ontology, REPEATED_CONTRIBUTION).withRows();
        var access = new RdfAccessFixtures("stmtRecord" + ns.shortPrefix())) {
      fixture.bindAll();
      activate(ns, ontology);
      final OpenMetadataClient reader = ownerReader(access, Entity.TABLE);
      fixture.ownedBy(reader, "customers");

      final OntologyStatementPlan asReader = fixture.ask(reader, open, null);
      final String answer = fixture.answer(reader, open, null);
      final OntologyStatementPlan asAdmin = fixture.ask(admin(), open, null);

      assertEquals(
          String.join(
              "\n",
              "SELECT t0." + fixture.name("id") + ", t0." + fixture.name("name"),
              "FROM " + fixture.from("customers") + " t0",
              "WHERE t0." + fixture.name("id") + " = 1",
              "LIMIT 101"),
          asReader.getSql());
      assertEquals(
          List.of("0 key Customer part 0", "1 displayName Customer customerName"),
          columnPlan(asReader.getColumns()));
      assertEquals(
          List.of(fixture.table("customers").getFullyQualifiedName()), asReader.getTables());
      assertEquals(
          List.of(List.of("1", "Ada Lovelace")), OntologyShapeFixture.run(asReader.getSql()));
      assertNamesNothingOf(fixture.table("customer_addresses"), answer);
      // The hidden table and both properties bound on it have "address" in their names.
      assertFalse(answer.contains("address"), answer);
      assertEquals(asReader.getColumns(), asAdmin.getColumns().subList(0, 2));
      assertEquals(open.columns(), columnPlan(asAdmin.getColumns()));
    }
  }

  @Test
  void aStatementReadsTheVersionThatItsRequestNames(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "versions");
    final Ask open = LINK_TABLE.ask("open");
    final Ask products = LINK_TABLE.ask("count");
    final Ask contained = LINK_TABLE.ask("expand-forward");
    try (OntologyShapeFixture fixture =
        new OntologyShapeFixture(ns, ontology, LINK_TABLE).withRows()) {
      fixture.bind(LINK_TABLE.binding("Order", "orders"));
      final OntologyRelease release = current(activate(ns, ontology));
      fixture.bind(LINK_TABLE.binding("Product", "products"));
      fixture.bind(LINK_TABLE.binding("Order", "order_items"));
      final String inRelease =
          " is not in the active release of ontology " + ontology.getFullyQualifiedName();

      final OntologyStatementPlan released =
          fixture.ask(admin(), open, OntologyStatementVersion.RELEASE);
      final OntologyStatementPlan drafted =
          fixture.ask(admin(), open, OntologyStatementVersion.DRAFT);

      assertRefused(
          404,
          "Class https://example.org/linkTable#Product" + inRelease,
          () -> fixture.ask(admin(), products, OntologyStatementVersion.RELEASE));
      assertRefused(
          404,
          "Relation https://example.org/linkTable#contains" + inRelease,
          () -> fixture.ask(admin(), contained, OntologyStatementVersion.RELEASE));
      assertEquals(
          List.of("0 key Order part 0", "1 property Order orderChannel"),
          columnPlan(released.getColumns()));
      assertEquals(List.of(fixture.table("orders").getFullyQualifiedName()), released.getTables());
      assertEquals(List.of(List.of("1", "web")), OntologyShapeFixture.run(released.getSql()));
      assertEquals(releaseRead(release), released.getVersion());
      assertEquals(open.columns(), columnPlan(drafted.getColumns()));
      assertRows(open, OPEN, OntologyShapeFixture.run(drafted.getSql()));
      assertEquals(
          new OntologyStatementVersionRead()
              .withKind(OntologyStatementVersion.DRAFT)
              .withWorkingRevision(
                  admin().ontologies().state(ontology.getId()).getWorkingRevision()),
          drafted.getVersion());
      assertEquals(
          List.of(List.of("4")),
          OntologyShapeFixture.run(
              fixture.ask(admin(), products, OntologyStatementVersion.DRAFT).getSql()));
      assertRows(
          contained,
          EXPAND,
          OntologyShapeFixture.run(
              fixture.ask(admin(), contained, OntologyStatementVersion.DRAFT).getSql()));
    }
  }

  @Test
  void theDisplayNameFlagComesFromTheVersionThatARequestNames(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "displayNameVersions");
    final Ask find = UNFILTERED_IDENTITY.ask("find");
    try (OntologyShapeFixture fixture =
        new OntologyShapeFixture(ns, ontology, UNFILTERED_IDENTITY)) {
      fixture.bindAll();
      activate(ns, ontology);
      final String name = fixture.property("customerName").getId().toString();
      admin()
          .ontologyProperties()
          .update(name, admin().ontologyProperties().get(name).withIsDisplayName(false));

      assertEquals(
          List.of(
              "0 key Customer part 0",
              "1 displayName Customer customerName",
              "2 property Customer customerEmail"),
          columnPlan(fixture.ask(admin(), find, OntologyStatementVersion.RELEASE).getColumns()));
      assertEquals(
          List.of(
              "0 key Customer part 0",
              "1 property Customer customerEmail",
              "2 property Customer customerName"),
          columnPlan(fixture.ask(admin(), find, OntologyStatementVersion.DRAFT).getColumns()));
    }
  }

  @Test
  void aBindingWriteMovesTheBindingRevisionOfTheNextPlan(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "revisions");
    final Ask find = UNFILTERED_IDENTITY.ask("find");
    final BindingSpec bound = UNFILTERED_IDENTITY.binding("Customer", "customers");
    try (OntologyShapeFixture fixture =
        new OntologyShapeFixture(ns, ontology, UNFILTERED_IDENTITY)) {
      fixture.bindAll();

      final OntologyStatementPlan first =
          fixture.ask(admin(), find, OntologyStatementVersion.DRAFT);
      fixture.bind(
          new BindingSpec(
              bound.type(),
              bound.table(),
              bound.role(),
              bound.key(),
              null,
              List.of(bound.columns().getLast())));
      final OntologyStatementPlan second =
          fixture.ask(admin(), find, OntologyStatementVersion.DRAFT);

      assertEquals(List.of(fixture.revision("Customer", 1L)), first.getBindingRevisions());
      assertEquals(find.columns(), columnPlan(first.getColumns()));
      assertEquals(List.of(fixture.revision("Customer", 2L)), second.getBindingRevisions());
      assertEquals(
          List.of("0 key Customer part 0", "1 displayName Customer customerName"),
          columnPlan(second.getColumns()));
    }
  }

  /**
   * Binds the shape over real tables, activates a release and asks every statement of the shape as
   * a request that names no version.
   *
   * @return the rows each statement returned, by the name of its ask
   */
  private static Map<String, List<List<String>>> everyStatement(
      final TestNamespace ns, final Shape shape) {
    final Ontology ontology = createOntology(ns, shape.name());
    final Map<String, List<List<String>>> rows = new ConcurrentHashMap<>();
    try (OntologyShapeFixture fixture = new OntologyShapeFixture(ns, ontology, shape).withRows()) {
      fixture.bindAll();
      final OntologyRelease release = current(activate(ns, ontology));
      assertAll(
          shape.asks().stream()
              .map(
                  ask ->
                      (Executable)
                          () -> rows.put(ask.name(), answered(fixture, shape, ask, release))));
    }
    return rows;
  }

  /** Checks the plan of one statement, runs the statement and checks its rows. */
  private static List<List<String>> answered(
      final OntologyShapeFixture fixture,
      final Shape shape,
      final Ask ask,
      final OntologyRelease release) {
    final OntologyStatementPlan plan = fixture.ask(admin(), ask, null);
    final Limit limit = limitOf(ask);
    final String name = ask.name();

    assertEquals(fixture.golden(ask), plan.getSql() + "\n", name + " sql");
    assertEquals(plan.getSql(), plan.getEscapedSql(), name + " escapedSql");
    assertEquals(ask.kind(), plan.getStatement(), name + " statement");
    assertEquals(fixture.family(), plan.getFamily().value(), name + " family");
    assertEquals(fixture.dialect(), plan.getDialect(), name + " dialect");
    assertEquals(fixture.service().getName(), plan.getService(), name + " service");
    assertEquals(
        fixture.service().getServiceType().value(), plan.getServiceType(), name + " serviceType");
    assertEquals(fixture.tablesOf(ask), plan.getTables(), name + " tables");
    assertEquals(ask.columns(), columnPlan(plan.getColumns()), name + " columns");
    assertEquals(relationOf(shape, ask), plan.getRelation(), name + " relation");
    assertEquals(limit.rowCap(), plan.getRowCap(), name + " rowCap");
    assertEquals(limit.extraRow(), plan.getExtraRow(), name + " extraRow");
    assertEquals(orderedBy(shape, ask), plan.getOrderedBy(), name + " orderedBy");
    assertEquals(releaseRead(release), plan.getVersion(), name + " version");
    assertEquals(revisionsOf(fixture, shape, ask), plan.getBindingRevisions(), name + " revisions");
    final List<List<String>> rows = OntologyShapeFixture.run(plan.getSql());
    assertRows(ask, limit, rows);
    return rows;
  }

  private static Limit limitOf(final Ask ask) {
    return switch (ask.kind()) {
      case FIND -> FIND;
      case OPEN -> OPEN;
      case EXPAND -> EXPAND;
      case AGGREGATE -> ask.relation() == null ? COUNT : TOP_RECORDS;
    };
  }

  /**
   * An aggregate returns exactly its rows, in order. Any other statement returns rows that the
   * shape lists, each as often as the shape lists it, and stops at its row limit.
   */
  private static void assertRows(final Ask ask, final Limit limit, final List<List<String>> rows) {
    if (ask.kind() == OntologyStatementKind.AGGREGATE) {
      assertEquals(ask.rows(), rows, ask.name() + " rows");
      return;
    }
    if (ask.kind() == OntologyStatementKind.EXPAND) {
      final int kept = Math.min(ask.rows().size(), limit.rows());
      assertEquals(ask.rows().subList(0, kept), rows, ask.name() + " rows");
      return;
    }
    final List<List<String>> listed = new ArrayList<>(ask.rows());
    for (final List<String> row : rows) {
      assertTrue(listed.remove(row), () -> ask.name() + " returned " + row);
    }
    assertEquals(Math.min(ask.rows().size(), limit.rows()), rows.size(), ask.name() + " row count");
  }

  /**
   * The result columns that hold the key of the related record when the statement is an expand,
   * and none for another statement.
   */
  private static List<Integer> orderedBy(final Shape shape, final Ask ask) {
    if (ask.kind() != OntologyStatementKind.EXPAND) {
      return List.of();
    }
    final String related = "key " + relatedTo(shape, ask) + " part";
    return IntStream.range(0, ask.columns().size())
        .filter(index -> ask.columns().get(index).contains(related))
        .boxed()
        .toList();
  }

  /** What a plan says about the relation that the ask follows, and null when it follows none. */
  private static OntologyStatementRelation relationOf(final Shape shape, final Ask ask) {
    return ask.relation() == null
        ? null
        : new OntologyStatementRelation()
            .withPropertyIri(shape.iri(ask.relation()))
            .withDirection(ask.direction())
            .withRelatedClassIri(shape.iri(relatedTo(shape, ask)));
  }

  /** The class at the far end of the relation: its range forward and its domain going back. */
  private static String relatedTo(final Shape shape, final Ask ask) {
    final PropertySpec relation = shape.property(ask.relation());
    return ask.direction() == OntologyStatementDirection.FORWARD
        ? relation.range()
        : relation.domain();
  }

  /** The binding revision of each class the statement reads, as the bindings endpoint gives it. */
  private static List<OntologyStatementBindingRevision> revisionsOf(
      final OntologyShapeFixture fixture, final Shape shape, final Ask ask) {
    return ask.relation() == null
        ? List.of(fixture.revisionOf(ask.type()))
        : List.of(fixture.revisionOf(ask.type()), fixture.revisionOf(relatedTo(shape, ask)));
  }

  private static OntologyStatementVersionRead releaseRead(final OntologyRelease release) {
    return new OntologyStatementVersionRead()
        .withKind(OntologyStatementVersion.RELEASE)
        .withReleaseId(release.getId())
        .withReleaseRevision(release.getReleaseRevision())
        .withSemanticVersion(release.getSemanticVersion());
  }

  private static void assertNamesNothingOf(final Table hidden, final String answer) {
    assertFalse(answer.contains(hidden.getName()), answer);
    assertFalse(answer.contains(hidden.getId().toString()), answer);
  }
}
