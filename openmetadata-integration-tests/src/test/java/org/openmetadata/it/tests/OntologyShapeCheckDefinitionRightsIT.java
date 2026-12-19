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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.tests.OntologyBindingFixtures.client;
import static org.openmetadata.it.tests.OntologyBindingFixtures.readerReference;
import static org.openmetadata.it.tests.OntologyDraftFixtures.callerWithout;
import static org.openmetadata.it.tests.OntologyMappingFixtures.admin;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.answer;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.bound;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.checks;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.declare;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.limit;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.literals;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.on;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.parts;
import static org.openmetadata.schema.api.data.OntologyShapeCheckOutcome.HIDDEN;
import static org.openmetadata.schema.api.data.OntologyShapePart.CLASS;
import static org.openmetadata.schema.api.data.OntologyShapePart.IN;
import static org.openmetadata.schema.api.data.OntologyShapePart.MAX_COUNT;
import static org.openmetadata.schema.api.data.OntologyShapePart.MIN_COUNT;
import static org.openmetadata.schema.api.data.OntologyShapePart.RANGE;
import static org.openmetadata.schema.api.data.OntologyStatementVersion.DRAFT;
import static org.openmetadata.schema.api.data.OntologyStatementVersion.RELEASE;
import static org.openmetadata.service.ontology.OntologyMappingShapes.LINK_TABLE;

import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.util.RdfAccessFixtures;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateOntologyShape;
import org.openmetadata.schema.api.data.OntologyCheckedConstraint;
import org.openmetadata.schema.api.data.OntologyCheckedPart;
import org.openmetadata.schema.api.data.OntologyCheckedShape;
import org.openmetadata.schema.api.data.OntologyShapeCheckOutcome;
import org.openmetadata.schema.api.data.OntologyShapeChecks;
import org.openmetadata.schema.api.data.OntologyShapePart;
import org.openmetadata.schema.api.data.OntologyStatementVersion;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.entity.data.OntologyShape;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.OntologyBindingRole;
import org.openmetadata.schema.type.OntologyRowFilterOperator;
import org.openmetadata.schema.type.OntologyShapeSeverity;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.service.Entity;
import org.openmetadata.service.ontology.OntologyMappingShapes.BindingSpec;
import org.openmetadata.service.ontology.OntologyMappingShapes.FilterSpec;

/**
 * What a reader who may not view a shape, or the property a constraint is about, reads from {@code
 * GET /v1/ontologyConcepts/{id}/shapeChecks}. A shape the reader may not view is left out. A
 * constraint about a property the reader may not view says only {@code hidden} for each part it
 * states, and does not name the property. Every reader here holds every other right, so each
 * reads the working draft too.
 */
@ExtendWith(TestNamespaceExtension.class)
class OntologyShapeCheckDefinitionRightsIT extends BaseOntologyApprovalIT {
  private static final String ORDER_SHAPE = "OrderShape";
  private static final String LINE_SHAPE = "LineShape";
  private static final String EVERY_RESOURCE = "All";
  private static final String NOT_THE_OWNER = "!isOwner()";
  private static final String FILTER_TEXT = "SecretProductFilter";
  private static final String OTHER_FILTER_TEXT = "OtherProductFilter";
  private static final List<OntologyStatementVersion> VERSIONS = List.of(RELEASE, DRAFT);
  private static final List<String> PROPERTIES =
      List.of("orderChannel", "contains", "itemQuantity");

  /** The parts that each constraint of the two shapes states, by the id of the constraint. */
  private static final Map<String, List<OntologyShapePart>> STATED =
      Map.of(
          "onChannel", List.of(IN),
          "onProducts", List.of(MIN_COUNT, MAX_COUNT, CLASS),
          "channelRequired", List.of(MIN_COUNT),
          "onQuantity", List.of(RANGE));

  /**
   * Two shapes of the order class of the link table mapping, with an active release. Between them
   * they state a part about each of its three properties, and they differ in name and severity.
   */
  private record Scene(OntologyShapeFixture fixture, OntologyShape orders, OntologyShape lines) {
    static Scene released(
        final TestNamespace ns, final Ontology ontology, final OntologyShapeFixture fixture) {
      fixture.bindAll();
      final OntologyShape orders =
          declare(
              ontology,
              fixture,
              ORDER_SHAPE,
              "Order",
              on(fixture, "onChannel", "orderChannel").withIn(literals("web", "store")),
              on(fixture, "onProducts", "contains")
                  .withMinCount(1)
                  .withMaxCount(1)
                  .withClassIri(fixture.type("Product").getIri()));
      final OntologyShape lines =
          admin()
              .ontologyShapes()
              .create(
                  new CreateOntologyShape()
                      .withName(LINE_SHAPE)
                      .withDisplayName(LINE_SHAPE)
                      .withDescription("What the lines of an order must satisfy")
                      .withOntology(ontology.getFullyQualifiedName())
                      .withTargetConcept(fixture.type("Order").getIri())
                      .withSeverity(OntologyShapeSeverity.WARNING)
                      .withConstraints(
                          List.of(
                              on(fixture, "channelRequired", "orderChannel").withMinCount(1),
                              on(fixture, "onQuantity", "itemQuantity")
                                  .withMinInclusive(limit("1")))));
      activate(ns, ontology);
      return new Scene(fixture, orders, lines);
    }

    OntologyConcept order() {
      return fixture.type("Order");
    }

    /** The answer as an administrator reads it now, which masks and leaves out nothing. */
    OntologyShapeChecks whole(final OntologyStatementVersion version) {
      final OntologyShapeChecks whole = checks(admin(), order(), version);
      assertEquals(
          List.of(LINE_SHAPE, ORDER_SHAPE),
          whole.getShapes().stream().map(OntologyCheckedShape::getName).toList());
      return whole;
    }

    /** The whole answer with only the shape of this name. */
    OntologyShapeChecks only(final OntologyStatementVersion version, final String shape) {
      final OntologyShapeChecks whole = whole(version);
      return whole.withShapes(
          whole.getShapes().stream().filter(found -> found.getName().equals(shape)).toList());
    }

    /**
     * The whole answer with each of these constraints as a reader who may not view its property
     * reads it: its id, and {@code hidden} for each part it states.
     */
    OntologyShapeChecks masking(final OntologyStatementVersion version, final String... ids) {
      final OntologyShapeChecks whole = whole(version);
      for (final OntologyCheckedShape shape : whole.getShapes()) {
        shape.setConstraints(
            shape.getConstraints().stream()
                .map(found -> Arrays.asList(ids).contains(found.getId()) ? hidden(found) : found)
                .toList());
      }
      return whole;
    }

    /**
     * The whole answer with the constraint of this id as a reader who may not view the class of
     * its class part reads it: hidden for each part it states, and its path kept.
     */
    OntologyShapeChecks maskingClassOf(final OntologyStatementVersion version, final String id) {
      final OntologyShapeChecks whole = whole(version);
      for (final OntologyCheckedShape shape : whole.getShapes()) {
        shape.setConstraints(
            shape.getConstraints().stream()
                .map(found -> found.getId().equals(id) ? hiddenWithPath(found) : found)
                .toList());
      }
      return whole;
    }

    private static OntologyCheckedConstraint hiddenWithPath(final OntologyCheckedConstraint found) {
      return hidden(found).withPath(found.getPath());
    }

    private static OntologyCheckedConstraint hidden(final OntologyCheckedConstraint found) {
      return new OntologyCheckedConstraint()
          .withId(found.getId())
          .withParts(
              STATED.get(found.getId()).stream()
                  .map(part -> new OntologyCheckedPart().withPart(part).withOutcome(HIDDEN))
                  .toList());
    }

    void assertNamesNothingOf(final String body, final OntologyShape denied) {
      assertFalse(body.contains(denied.getId().toString()), body);
      assertFalse(body.contains(denied.getName()), body);
      assertFalse(body.contains(denied.getSeverity().value()), body);
    }

    void assertNamesNothingOf(final String body, final String property) {
      final OntologyProperty denied = fixture.property(property);
      assertFalse(body.contains(denied.getId().toString()), body);
      assertFalse(body.contains(denied.getName()), body);
      assertFalse(body.contains(denied.getIri().toString()), body);
    }
  }

  private static void assertAnswer(final OntologyShapeChecks expected, final String body) {
    assertEquals(
        OntologyShapeCheckFixtures.withoutProposals(expected),
        OntologyShapeCheckFixtures.withoutProposals(body));
  }

  private static void owns(final OpenMetadataClient reader, final OntologyShape shape) {
    final String id = shape.getId().toString();
    admin()
        .ontologyShapes()
        .update(
            id,
            admin()
                .ontologyShapes()
                .get(id, "owners")
                .withOwners(List.of(readerReference(reader))));
  }

  private static void owns(final OpenMetadataClient reader, final OntologyConcept type) {
    final String id = type.getId().toString();
    admin()
        .ontologyConcepts()
        .update(
            id,
            admin()
                .ontologyConcepts()
                .get(id, "owners")
                .withOwners(List.of(readerReference(reader))));
  }

  private static void owns(final OpenMetadataClient reader, final OntologyProperty property) {
    final String id = property.getId().toString();
    admin()
        .ontologyProperties()
        .update(
            id,
            admin()
                .ontologyProperties()
                .get(id, "owners")
                .withOwners(List.of(readerReference(reader))));
  }

  @Test
  void aReaderWhoMayViewNoShapeReadsAnAnswerWithNoShape(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "deniedShapes");
    try (OntologyShapeFixture fixture = new OntologyShapeFixture(ns, ontology, LINK_TABLE);
        var basic = new RdfAccessFixtures("chkShB" + ns.shortPrefix());
        var all = new RdfAccessFixtures("chkShA" + ns.shortPrefix())) {
      final Scene scene = Scene.released(ns, ontology, fixture);
      final List<OpenMetadataClient> readers =
          List.of(
              callerWithout(basic, MetadataOperation.VIEW_BASIC, Entity.ONTOLOGY_SHAPE, null),
              callerWithout(all, MetadataOperation.VIEW_ALL, Entity.ONTOLOGY_SHAPE, null));

      for (final OntologyStatementVersion version : VERSIONS) {
        for (final OpenMetadataClient reader : readers) {
          final String body = answer(reader, scene.order(), version);

          assertAnswer(scene.whole(version).withShapes(List.of()), body);
          scene.assertNamesNothingOf(body, scene.orders());
          scene.assertNamesNothingOf(body, scene.lines());
        }
      }
    }
  }

  @Test
  void aReaderWhoMayViewNoPropertyReadsHiddenForEveryConstraintAndNoPath(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "deniedProperties");
    try (OntologyShapeFixture fixture = new OntologyShapeFixture(ns, ontology, LINK_TABLE);
        var basic = new RdfAccessFixtures("chkPrB" + ns.shortPrefix());
        var all = new RdfAccessFixtures("chkPrA" + ns.shortPrefix())) {
      final Scene scene = Scene.released(ns, ontology, fixture);
      final List<OpenMetadataClient> readers =
          List.of(
              callerWithout(basic, MetadataOperation.VIEW_BASIC, Entity.ONTOLOGY_PROPERTY, null),
              callerWithout(all, MetadataOperation.VIEW_ALL, Entity.ONTOLOGY_PROPERTY, null));

      for (final OntologyStatementVersion version : VERSIONS) {
        for (final OpenMetadataClient reader : readers) {
          final String body = answer(reader, scene.order(), version);

          assertAnswer(
              scene.masking(version, "onChannel", "onProducts", "channelRequired", "onQuantity"),
              body);
          assertFalse(body.contains("\"path\""), body);
          PROPERTIES.forEach(property -> scene.assertNamesNothingOf(body, property));
        }
      }
    }
  }

  @Test
  void aReaderReadsTheShapesAndThePropertiesTheyMayViewAsAnyoneReadsThem(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "ownedDefinitions");
    try (OntologyShapeFixture fixture = new OntologyShapeFixture(ns, ontology, LINK_TABLE);
        var shapes = new RdfAccessFixtures("chkShO" + ns.shortPrefix());
        var properties = new RdfAccessFixtures("chkPrO" + ns.shortPrefix())) {
      final Scene scene = Scene.released(ns, ontology, fixture);
      final OpenMetadataClient ofOneShape =
          callerWithout(shapes, MetadataOperation.VIEW_BASIC, Entity.ONTOLOGY_SHAPE, NOT_THE_OWNER);
      final OpenMetadataClient ofTwoProperties =
          callerWithout(
              properties, MetadataOperation.VIEW_BASIC, Entity.ONTOLOGY_PROPERTY, NOT_THE_OWNER);
      owns(ofOneShape, scene.orders());
      owns(ofTwoProperties, fixture.property("orderChannel"));
      owns(ofTwoProperties, fixture.property("itemQuantity"));

      for (final OntologyStatementVersion version : VERSIONS) {
        final String oneShape = answer(ofOneShape, scene.order(), version);
        final String twoProperties = answer(ofTwoProperties, scene.order(), version);

        assertAnswer(scene.only(version, ORDER_SHAPE), oneShape);
        scene.assertNamesNothingOf(oneShape, scene.lines());
        assertAnswer(scene.masking(version, "onProducts"), twoProperties);
        scene.assertNamesNothingOf(twoProperties, "contains");
      }
    }
  }

  /** Product's identity binding with a row filter whose value is {@code filterValue}. */
  private static void filterProducts(final OntologyShapeFixture fixture, final String filterValue) {
    fixture.bind(
        new BindingSpec(
            "Product",
            "products",
            OntologyBindingRole.IDENTITY,
            List.of("sku"),
            new FilterSpec("title", OntologyRowFilterOperator.NOT_EQUALS, filterValue),
            List.of(bound("productTitle", "title"))));
  }

  @Test
  void aReaderWhoMayNotViewTheClassOfAClassPartReadsHiddenAndNothingOfThatClass(
      final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "deniedClass");
    try (OntologyShapeFixture fixture = new OntologyShapeFixture(ns, ontology, LINK_TABLE);
        var access = new RdfAccessFixtures("chkCl" + ns.shortPrefix())) {
      final Scene scene = Scene.released(ns, ontology, fixture);
      filterProducts(fixture, FILTER_TEXT);
      final OpenMetadataClient reader =
          callerWithout(
              access, MetadataOperation.VIEW_BASIC, Entity.ONTOLOGY_CONCEPT, NOT_THE_OWNER);
      owns(reader, scene.order());
      final OntologyConcept product = fixture.type("Product");
      final Table products = fixture.table("products");

      for (final OntologyStatementVersion version : VERSIONS) {
        final String body = answer(reader, scene.order(), version);
        final String whole = answer(admin(), scene.order(), version);

        assertAnswer(scene.maskingClassOf(version, "onProducts"), body);
        final OntologyCheckedConstraint masked =
            checks(reader, scene.order(), version).getShapes().stream()
                .flatMap(shape -> shape.getConstraints().stream())
                .filter(found -> found.getId().equals("onProducts"))
                .findFirst()
                .orElseThrow();
        assertEquals(fixture.property("contains").getIri(), masked.getPath());
        assertEquals(
            List.of(MIN_COUNT, MAX_COUNT, CLASS),
            masked.getParts().stream().map(OntologyCheckedPart::getPart).toList());
        masked
            .getParts()
            .forEach(
                part -> {
                  assertEquals(HIDDEN, part.getOutcome());
                  assertNull(part.getChecks());
                });
        assertAbsent(
            body,
            product.getId().toString(),
            product.getIri().toString(),
            products.getId().toString(),
            products.getName(),
            products.getFullyQualifiedName(),
            "sku",
            FILTER_TEXT);
        assertTrue(whole.contains(product.getId().toString()), whole);
        assertTrue(whole.contains(products.getName()), whole);
        assertTrue(whole.contains(FILTER_TEXT), whole);
        assertEquals(
            OntologyShapeCheckOutcome.CHECK,
            parts(checks(admin(), scene.order(), version), "onProducts", CLASS)
                .getFirst()
                .getOutcome());
      }
    }
  }

  @Test
  void aWriteToTheBindingOfAClassThatAReaderMayNotViewChangesNothingTheReaderReads(
      final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "deniedClassRevision");
    try (OntologyShapeFixture fixture = new OntologyShapeFixture(ns, ontology, LINK_TABLE);
        var access = new RdfAccessFixtures("chkCv" + ns.shortPrefix())) {
      final Scene scene = Scene.released(ns, ontology, fixture);
      filterProducts(fixture, FILTER_TEXT);
      final OpenMetadataClient reader =
          callerWithout(
              access, MetadataOperation.VIEW_BASIC, Entity.ONTOLOGY_CONCEPT, NOT_THE_OWNER);
      owns(reader, scene.order());
      final Map<OntologyStatementVersion, String> before =
          new EnumMap<>(OntologyStatementVersion.class);
      final Map<OntologyStatementVersion, String> adminBefore =
          new EnumMap<>(OntologyStatementVersion.class);
      for (final OntologyStatementVersion version : VERSIONS) {
        before.put(version, answer(reader, scene.order(), version));
        adminBefore.put(version, answer(admin(), scene.order(), version));
      }

      filterProducts(fixture, OTHER_FILTER_TEXT);

      for (final OntologyStatementVersion version : VERSIONS) {
        assertEquals(
            OntologyShapeCheckFixtures.withoutProposals(before.get(version)),
            OntologyShapeCheckFixtures.withoutProposals(answer(reader, scene.order(), version)));
        assertNotEquals(adminBefore.get(version), answer(admin(), scene.order(), version));
      }
    }
  }

  private static void assertAbsent(final String body, final String... texts) {
    for (final String text : texts) {
      assertFalse(body.contains(text), text + " in " + body);
    }
  }

  @Test
  void aReaderWhoMayViewEverythingReadsTheBytesAnAdministratorReads(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "allowedReader");
    try (OntologyShapeFixture fixture = new OntologyShapeFixture(ns, ontology, LINK_TABLE);
        var access = new RdfAccessFixtures("chkAll" + ns.shortPrefix())) {
      final Scene scene = Scene.released(ns, ontology, fixture);
      final var everything = access.allowRole(MetadataOperation.ALL, EVERY_RESOURCE);
      final OpenMetadataClient reader =
          client(access.userToken("reader", List.of(everything.getId())));

      for (final OntologyStatementVersion version : VERSIONS) {
        final String body = answer(reader, scene.order(), version);

        assertEquals(
            OntologyShapeCheckFixtures.withoutProposals(answer(admin(), scene.order(), version)),
            OntologyShapeCheckFixtures.withoutProposals(body));
        assertTrue(body.contains(scene.orders().getId().toString()), body);
        assertTrue(body.contains(scene.lines().getId().toString()), body);
        PROPERTIES.forEach(
            property ->
                assertTrue(body.contains(fixture.property(property).getIri().toString()), body));
      }
    }
  }

  @Test
  void aReleasedShapeIsReadAsReleasedAfterItsWorkingRowIsDeleted(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "deletedShape");
    try (OntologyShapeFixture fixture = new OntologyShapeFixture(ns, ontology, LINK_TABLE);
        var owned = new RdfAccessFixtures("chkShD" + ns.shortPrefix());
        var denied = new RdfAccessFixtures("chkShN" + ns.shortPrefix())) {
      final Scene scene = Scene.released(ns, ontology, fixture);
      final OpenMetadataClient owner =
          callerWithout(owned, MetadataOperation.VIEW_BASIC, Entity.ONTOLOGY_SHAPE, NOT_THE_OWNER);
      final OpenMetadataClient ofNoShape =
          callerWithout(denied, MetadataOperation.VIEW_BASIC, Entity.ONTOLOGY_SHAPE, null);
      owns(owner, scene.lines());
      final String ownerRead = answer(owner, scene.order(), RELEASE);
      final String everyoneRead = answer(admin(), scene.order(), RELEASE);
      assertAnswer(scene.only(RELEASE, LINE_SHAPE), ownerRead);

      admin().ontologyShapes().delete(scene.lines().getId().toString());

      assertEquals(
          OntologyShapeCheckFixtures.withoutProposals(ownerRead),
          OntologyShapeCheckFixtures.withoutProposals(answer(owner, scene.order(), RELEASE)));
      assertEquals(
          OntologyShapeCheckFixtures.withoutProposals(everyoneRead),
          OntologyShapeCheckFixtures.withoutProposals(answer(admin(), scene.order(), RELEASE)));
      scene.assertNamesNothingOf(answer(ofNoShape, scene.order(), RELEASE), scene.lines());
      assertEquals(
          List.of(ORDER_SHAPE),
          checks(admin(), scene.order(), DRAFT).getShapes().stream()
              .map(OntologyCheckedShape::getName)
              .toList());
    }
  }

  @Test
  void aReleasedClassPartIsReadAsReleasedAfterItsClassIsDeleted(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "deletedClass");
    try (OntologyShapeFixture fixture = new OntologyShapeFixture(ns, ontology, LINK_TABLE);
        var access = new RdfAccessFixtures("chkClD" + ns.shortPrefix())) {
      fixture.bindAll();
      fixture.bind(
          new BindingSpec(
              "Stock", "products", OntologyBindingRole.IDENTITY, List.of("sku"), null, List.of()));
      final OntologyConcept stock = fixture.type("Stock");
      final OntologyShape shape =
          declare(
              ontology,
              fixture,
              ORDER_SHAPE,
              "Order",
              on(fixture, "onStock", "contains").withClassIri(stock.getIri()));
      final OpenMetadataClient owner =
          callerWithout(
              access, MetadataOperation.VIEW_BASIC, Entity.ONTOLOGY_CONCEPT, NOT_THE_OWNER);
      owns(owner, fixture.type("Order"));
      owns(owner, stock);
      activate(ns, ontology);
      final String ownerRead = answer(owner, fixture.type("Order"), RELEASE);
      final String everyoneRead = answer(admin(), fixture.type("Order"), RELEASE);
      assertEquals(
          OntologyShapeCheckOutcome.CHECK,
          parts(checks(owner, fixture.type("Order"), RELEASE), "onStock", CLASS)
              .getFirst()
              .getOutcome());

      admin().ontologyShapes().delete(shape.getId().toString());
      admin().ontologyConcepts().delete(stock.getId().toString());

      assertEquals(
          OntologyShapeCheckFixtures.withoutProposals(ownerRead),
          OntologyShapeCheckFixtures.withoutProposals(
              answer(owner, fixture.type("Order"), RELEASE)));
      assertEquals(
          OntologyShapeCheckFixtures.withoutProposals(everyoneRead),
          OntologyShapeCheckFixtures.withoutProposals(
              answer(admin(), fixture.type("Order"), RELEASE)));
    }
  }
}
