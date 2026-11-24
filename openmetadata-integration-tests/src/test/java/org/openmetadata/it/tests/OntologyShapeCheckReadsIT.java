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
import static org.openmetadata.it.tests.OntologyMappingFixtures.admin;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.bound;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.checks;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.contributing;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.data;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.declare;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.identityTable;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.integer;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.joined;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.limit;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.literals;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.mapping;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.on;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.relation;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.table;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.text;
import static org.openmetadata.schema.api.data.OntologyStatementVersion.DRAFT;
import static org.openmetadata.schema.api.data.OntologyStatementVersion.RELEASE;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Isolated;
import org.openmetadata.it.util.SqlQueryCounter;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.OntologyShapeCheckBinding;
import org.openmetadata.schema.api.data.OntologyShapeChecks;
import org.openmetadata.schema.api.data.OntologyStatementVersion;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.type.OntologyShapeConstraint;
import org.openmetadata.service.Entity;
import org.openmetadata.service.monitoring.RequestLatencyContext;
import org.openmetadata.service.ontology.OntologyMappingShapes.Shape;

/**
 * How many statements {@code GET /v1/ontologyConcepts/{id}/shapeChecks} runs. Each kind of input is
 * read once for the answer, so a class with five shapes and forty constraints is read in the
 * statements of a class with one shape and one constraint.
 */
@Isolated("Counts the SQL statements that serve one request")
@ExtendWith(TestNamespaceExtension.class)
class OntologyShapeCheckReadsIT extends BaseOntologyApprovalIT {
  private static final String SELECT = "select";
  private static final String SHAPES = "from ontology_shape_entity";
  private static final String PROPERTIES = "from ontology_property_entity";
  private static final String BINDING_ROWS = "from ontology_concept_binding";
  private static final String RELEASE_MEMBERS = "from ontology_release_member";
  private static final String SETTINGS = "from openmetadata_settings";

  /** Every statement of one read of the draft, as an administrator, and of the active release. */
  private static final int DRAFT_STATEMENTS = 36;

  private static final int RELEASE_STATEMENTS = 44;

  /** An order class that binds five tables, and a relation that arrives at a sixth. */
  private static final Shape SIX_TABLES =
      mapping(
          "sixTables",
          List.of(
              table("orders", List.of(integer("id"), text("channel"))),
              table("order_notes", List.of(integer("order_id"), text("note"))),
              table("order_flags", List.of(integer("order_id"), text("flag"))),
              table("order_tags", List.of(integer("order_id"), text("tag"))),
              table(
                  "order_items",
                  List.of(integer("order_id"), text("product_sku"), integer("quantity"))),
              table("products", List.of(text("sku"), text("title")))),
          List.of("Order", "Product"),
          List.of(
              data("orderChannel", "Order"),
              data("orderNote", "Order"),
              data("orderFlag", "Order"),
              data("orderTag", "Order"),
              data("itemQuantity", "Order"),
              data("productTitle", "Product"),
              relation("contains", "Order", "Product")),
          identityTable("Order", "orders", List.of("id"), null, bound("orderChannel", "channel")),
          identityTable(
              "Product", "products", List.of("sku"), null, bound("productTitle", "title")),
          contributing("Order", "order_notes", List.of("order_id"), bound("orderNote", "note")),
          contributing("Order", "order_flags", List.of("order_id"), bound("orderFlag", "flag")),
          contributing("Order", "order_tags", List.of("order_id"), bound("orderTag", "tag")),
          contributing(
              "Order",
              "order_items",
              List.of("order_id"),
              bound("itemQuantity", "quantity"),
              joined("contains", "product_sku", "products", "sku")));

  /** The statements of one request, as the server rendered them. */
  private record Reads(OntologyShapeChecks answer, List<String> statements) {
    long of(final String fragment) {
      return statements.stream().filter(statement -> statement.contains(fragment)).count();
    }

    int constraints() {
      return answer.getShapes().stream().mapToInt(shape -> shape.getConstraints().size()).sum();
    }

    /** The tables that the tests of the answer read, the table a relation arrives at included. */
    Set<UUID> tables() {
      return answer.getShapes().stream()
          .flatMap(shape -> shape.getConstraints().stream())
          .flatMap(constraint -> constraint.getParts().stream())
          .filter(part -> part.getChecks() != null)
          .flatMap(part -> part.getChecks().stream())
          .flatMap(check -> check.getReadBindings().stream())
          .map(OntologyShapeCheckBinding::getAssetId)
          .filter(Objects::nonNull)
          .collect(Collectors.toSet());
    }

    String listed() {
      return String.join("\n", statements);
    }
  }

  /** A statement and the request that issued it. */
  private record Issued(RequestLatencyContext.RequestContext request, String statement) {}

  /** Asks once to fill what the server caches between requests, then records the next request. */
  private static Reads reads(
      final OntologyShapeFixture fixture, final OntologyStatementVersion version) {
    checks(admin(), fixture.type("Order"), version);
    final List<Issued> issued = Collections.synchronizedList(new ArrayList<>());
    try (var ignored =
        SqlQueryCounter.forRequests(
            Entity.getJdbi(),
            SELECT,
            statement ->
                issued.add(
                    new Issued(
                        RequestLatencyContext.getContext(), plain(statement.getRenderedSql()))))) {
      final OntologyShapeChecks answer = checks(admin(), fixture.type("Order"), version);
      return new Reads(answer, ofTheRequestThatReadTheBindings(List.copyOf(issued)));
    }
  }

  /**
   * The statements of the request that read the binding rows. Work that an earlier request left
   * running keeps the context of that request, and it reads no binding. A server setting is cached
   * for every request, and the request that finds the cached value lapsed reads it again, so a read
   * of a setting is not a read for the answer.
   */
  private static List<String> ofTheRequestThatReadTheBindings(final List<Issued> issued) {
    final RequestLatencyContext.RequestContext answering =
        issued.stream()
            .filter(read -> read.statement().contains(BINDING_ROWS))
            .map(Issued::request)
            .findFirst()
            .orElseThrow();
    return issued.stream()
        .filter(read -> read.request() == answering)
        .map(Issued::statement)
        .filter(statement -> statement.startsWith(SELECT) && !statement.contains(SETTINGS))
        .toList();
  }

  /** A statement in lower case, without the comment that names its method and on one line. */
  private static String plain(final String rendered) {
    return rendered
        .replaceAll("/\\*.*?\\*/", " ")
        .replaceAll("\\s+", " ")
        .trim()
        .toLowerCase(Locale.ROOT);
  }

  /** The first {@code count} of ten constraints that between them rest on all six tables. */
  private static OntologyShapeConstraint[] constraints(
      final OntologyShapeFixture fixture, final int count) {
    return List.of(
            on(fixture, "product", "contains").withClassIri(fixture.type("Product").getIri()),
            on(fixture, "channel", "orderChannel").withIn(literals("web", "store")),
            on(fixture, "note", "orderNote").withMinCount(1),
            on(fixture, "flag", "orderFlag").withMaxCount(1),
            on(fixture, "tag", "orderTag").withIn(literals("new", "gift")),
            on(fixture, "quantity", "itemQuantity").withMinInclusive(limit("1")),
            on(fixture, "some", "contains").withMinCount(1),
            on(fixture, "one", "contains").withMaxCount(1),
            on(fixture, "noteOnce", "orderNote").withMaxCount(1),
            on(fixture, "tagRequired", "orderTag").withMinCount(1))
        .subList(0, count)
        .toArray(OntologyShapeConstraint[]::new);
  }

  private static List<Integer> sizes(final Reads reads) {
    return List.of(reads.answer().getShapes().size(), reads.constraints(), reads.tables().size());
  }

  @Test
  void fortyConstraintsInFiveShapesAreReadInTheStatementsOfOneConstraint(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "shapeReads");
    try (OntologyShapeFixture fixture = new OntologyShapeFixture(ns, ontology, SIX_TABLES)) {
      fixture.bindAll();
      declare(ontology, fixture, "Shape0", "Order", constraints(fixture, 1));
      final Reads one = reads(fixture, DRAFT);
      for (int shape = 1; shape < 4; shape++) {
        declare(ontology, fixture, "Shape" + shape, "Order", constraints(fixture, 10));
      }
      declare(ontology, fixture, "Shape4", "Order", constraints(fixture, 9));

      final Reads forty = reads(fixture, DRAFT);

      assertEquals(List.of(1, 1, 3), sizes(one));
      assertEquals(List.of(5, 40, 6), sizes(forty));
      assertEquals(
          List.of(DRAFT_STATEMENTS, DRAFT_STATEMENTS),
          List.of(one.statements().size(), forty.statements().size()),
          forty::listed);
      assertEquals(1, forty.of(SHAPES), forty::listed);
      assertEquals(1, forty.of(PROPERTIES), forty::listed);
      assertEquals(2, forty.of(BINDING_ROWS), forty::listed);
      assertEquals(0, forty.of(RELEASE_MEMBERS), forty::listed);
    }
  }

  @Test
  void aReleaseWithFortyConstraintsIsReadInTheStatementsOfAnyRelease(final TestNamespace ns) {
    final Reads forty = released(ns, "fortyReleased", 5, 8);

    assertEquals(List.of(5, 40, 6), sizes(forty));
    assertReleaseReads(forty);
  }

  @Test
  void aReleaseWithOneConstraintIsReadInTheStatementsOfAnyRelease(final TestNamespace ns) {
    final Reads one = released(ns, "oneReleased", 1, 1);

    assertEquals(List.of(1, 1, 3), sizes(one));
    assertReleaseReads(one);
  }

  /** The statements of a read of the active release of a class with this many shapes. */
  private static Reads released(
      final TestNamespace ns, final String name, final int shapes, final int constraints) {
    final Ontology ontology = createOntology(ns, name);
    try (OntologyShapeFixture fixture = new OntologyShapeFixture(ns, ontology, SIX_TABLES)) {
      fixture.bindAll();
      for (int shape = 0; shape < shapes; shape++) {
        declare(ontology, fixture, "Shape" + shape, "Order", constraints(fixture, constraints));
      }
      activate(ns, ontology);
      return reads(fixture, RELEASE);
    }
  }

  private static void assertReleaseReads(final Reads reads) {
    assertEquals(RELEASE_STATEMENTS, reads.statements().size(), reads::listed);
    assertEquals(0, reads.of(SHAPES), reads::listed);
    assertEquals(1, reads.of(PROPERTIES), reads::listed);
    assertEquals(2, reads.of(BINDING_ROWS), reads::listed);
    assertEquals(4, reads.of(RELEASE_MEMBERS), reads::listed);
  }
}
