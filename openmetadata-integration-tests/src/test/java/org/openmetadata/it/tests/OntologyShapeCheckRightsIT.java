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
import static org.openmetadata.it.tests.OntologyBindingFixtures.assertRefused;
import static org.openmetadata.it.tests.OntologyBindingFixtures.client;
import static org.openmetadata.it.tests.OntologyBindingFixtures.ownerReader;
import static org.openmetadata.it.tests.OntologyBindingFixtures.readerReference;
import static org.openmetadata.it.tests.OntologyMappingFixtures.admin;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.CUSTOM_SQL;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.answer;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.checks;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.countParameters;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.declare;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.goldenCount;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.identity;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.keyList;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.limit;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.literals;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.on;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.read;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.reference;
import static org.openmetadata.schema.api.data.OntologyShapeCheckOutcome.CHECK;
import static org.openmetadata.schema.api.data.OntologyShapeCheckOutcome.HIDDEN;
import static org.openmetadata.schema.api.data.OntologyShapePart.CLASS;
import static org.openmetadata.schema.api.data.OntologyShapePart.IN;
import static org.openmetadata.schema.api.data.OntologyShapePart.MAX_COUNT;
import static org.openmetadata.schema.api.data.OntologyShapePart.MIN_COUNT;
import static org.openmetadata.schema.api.data.OntologyShapePart.RANGE;
import static org.openmetadata.schema.api.data.OntologyStatementVersion.DRAFT;
import static org.openmetadata.schema.api.data.OntologyStatementVersion.RELEASE;
import static org.openmetadata.service.ontology.OntologyMappingShapes.LINK_TABLE;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.util.RdfAccessFixtures;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.OntologyCheckedConstraint;
import org.openmetadata.schema.api.data.OntologyCheckedPart;
import org.openmetadata.schema.api.data.OntologyCheckedShape;
import org.openmetadata.schema.api.data.OntologyShapeCheck;
import org.openmetadata.schema.api.data.OntologyShapeCheckBinding;
import org.openmetadata.schema.api.data.OntologyShapeCheckProposal;
import org.openmetadata.schema.api.data.OntologyShapeCheckProposalState;
import org.openmetadata.schema.api.data.OntologyShapeChecks;
import org.openmetadata.schema.api.data.OntologyShapePart;
import org.openmetadata.schema.api.data.OntologyStatementVersion;
import org.openmetadata.schema.api.data.OntologyStatementVersionRead;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyRelease;
import org.openmetadata.schema.entity.data.OntologyShape;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.OntologyShapeSeverity;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.service.Entity;

/**
 * Who gets an answer from {@code GET /v1/ontologyConcepts/{id}/shapeChecks}, and what a reader who
 * may not view a table reads in it. The mapping is the link table shape, whose order class has an
 * identity table, a link table that holds a relation, and a table the relation arrives at.
 */
@ExtendWith(TestNamespaceExtension.class)
class OntologyShapeCheckRightsIT extends BaseOntologyApprovalIT {
  private static final List<String> TABLES = List.of("orders", "order_items", "products");

  /** One shape of the order class with a constraint on each of its three properties. */
  private static OntologyShape orderShape(
      final Ontology ontology, final OntologyShapeFixture fixture) {
    return declare(
        ontology,
        fixture,
        "OrderShape",
        "Order",
        on(fixture, "channel", "orderChannel").withIn(literals("web", "store")),
        on(fixture, "contains", "contains")
            .withMinCount(1)
            .withMaxCount(1)
            .withClassIri(fixture.type("Product").getIri()),
        on(fixture, "quantity", "itemQuantity").withMinInclusive(limit("1")));
  }

  /** What an answer is about, and what the release it reads holds. */
  private record Scene(OntologyShapeFixture fixture, OntologyShape shape, OntologyRelease release) {
    OntologyShapeCheckBinding orders() {
      return read(fixture, "Order", "orders", 2L);
    }

    OntologyShapeCheckBinding items() {
      return read(fixture, "Order", "order_items", 2L);
    }

    OntologyShapeCheckBinding products() {
      return read(fixture, "Product", "products", 1L);
    }

    /** The reader owns the named tables and no other table of the mapping, so views only them. */
    void show(final OpenMetadataClient reader, final Set<String> visible) {
      final EntityReference owner = readerReference(reader);
      for (final String name : TABLES) {
        final String id = fixture.table(name).getId().toString();
        final Table table = admin().tables().get(id, "owners");
        admin()
            .tables()
            .update(id, table.withOwners(visible.contains(name) ? List.of(owner) : List.of()));
      }
    }

    /** The whole answer for the order class, with these parts for its three constraints. */
    OntologyShapeChecks answer(
        final List<OntologyCheckedPart> channel,
        final List<OntologyCheckedPart> contains,
        final List<OntologyCheckedPart> quantity) {
      return new OntologyShapeChecks()
          .withConceptId(fixture.type("Order").getId())
          .withClassIri(fixture.type("Order").getIri())
          .withVersion(
              new OntologyStatementVersionRead()
                  .withKind(OntologyStatementVersion.RELEASE)
                  .withReleaseId(release.getId())
                  .withReleaseRevision(release.getReleaseRevision())
                  .withSemanticVersion(release.getSemanticVersion()))
          .withShapes(
              List.of(
                  new OntologyCheckedShape()
                      .withId(shape.getId())
                      .withName("OrderShape")
                      .withSeverity(OntologyShapeSeverity.VIOLATION)
                      .withConstraints(
                          List.of(
                              constraint("channel", "orderChannel", channel),
                              constraint("contains", "contains", contains),
                              constraint("quantity", "itemQuantity", quantity)))));
    }

    private OntologyCheckedConstraint constraint(
        final String id, final String property, final List<OntologyCheckedPart> parts) {
      return new OntologyCheckedConstraint()
          .withId(id)
          .withPath(fixture.property(property).getIri())
          .withParts(parts);
    }

    /**
     * A part that one generated test checks, with the golden statement of the link table shape.
     *
     * @param column the bound column of the property on {@code tableName}
     * @param read every binding the test read, the binding of {@code tableName} among them
     */
    OntologyCheckedPart checked(
        final String constraint,
        final OntologyShapePart part,
        final String golden,
        final String tableName,
        final String column,
        final List<OntologyShapeCheckBinding> read) {
      final String count = goldenCount(fixture, golden);
      final OntologyShapeCheckBinding holder =
          read.stream()
              .filter(binding -> binding.getAssetId().equals(fixture.table(tableName).getId()))
              .findFirst()
              .orElseThrow();
      return new OntologyCheckedPart()
          .withPart(part)
          .withOutcome(CHECK)
          .withChecks(
              List.of(
                  new OntologyShapeCheck()
                      .withIdentity(identity(shape, constraint, part, holder, List.of(column)))
                      .withTable(reference(fixture, tableName))
                      .withColumns(List.of(List.of(column)))
                      .withTestDefinition(CUSTOM_SQL)
                      .withEntityLink(
                          "<#E::table::" + fixture.table(tableName).getFullyQualifiedName() + ">")
                      .withParameterValues(countParameters(count))
                      .withInspectionQuery(keyList(count))
                      .withReadBindings(read)
                      .withProposal(
                          new OntologyShapeCheckProposal()
                              .withState(OntologyShapeCheckProposalState.NONE))));
    }

    List<OntologyCheckedPart> channelChecked() {
      return List.of(
          checked(
              "channel", IN, "linkTable-orderChannel-in", "orders", "channel", List.of(orders())));
    }

    List<OntologyCheckedPart> quantityChecked() {
      return List.of(
          checked(
              "quantity",
              RANGE,
              "linkTable-itemQuantity-range",
              "order_items",
              "quantity",
              List.of(orders(), items())));
    }

    List<OntologyCheckedPart> containsChecked() {
      final List<OntologyShapeCheckBinding> toProducts = List.of(orders(), items(), products());
      return List.of(
          checked(
              "contains",
              MIN_COUNT,
              "linkTable-contains-minCount",
              "order_items",
              "product_sku",
              List.of(orders(), items())),
          checked(
              "contains",
              MAX_COUNT,
              "linkTable-contains-maxCount",
              "order_items",
              "product_sku",
              List.of(orders(), items())),
          checked(
              "contains",
              CLASS,
              "linkTable-contains-class",
              "order_items",
              "product_sku",
              toProducts));
    }
  }

  private static List<OntologyCheckedPart> hidden(final OntologyShapePart... parts) {
    final List<OntologyCheckedPart> entries = new ArrayList<>();
    for (final OntologyShapePart part : parts) {
      entries.add(new OntologyCheckedPart().withPart(part).withOutcome(HIDDEN));
    }
    return entries;
  }

  /** The body is exactly the expected answer, and it names nothing of the hidden table. */
  private static void assertAnswer(
      final OntologyShapeChecks expected, final String body, final Table... hidden) {
    assertEquals(JsonUtils.readTree(JsonUtils.pojoToJson(expected)), JsonUtils.readTree(body));
    for (final Table table : hidden) {
      assertFalse(body.contains(table.getName()), body);
      assertFalse(body.contains(table.getId().toString()), body);
    }
  }

  @Test
  void aReaderWhoMayNotViewATableReadsHiddenForEveryConstraintThatRestsOnIt(
      final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "hiddenTables");
    try (OntologyShapeFixture fixture = new OntologyShapeFixture(ns, ontology, LINK_TABLE);
        var access = new RdfAccessFixtures("checkTables" + ns.shortPrefix())) {
      fixture.bindAll();
      final OntologyShape shape = orderShape(ontology, fixture);
      final Scene scene = new Scene(fixture, shape, current(activate(ns, ontology)));
      final OpenMetadataClient reader = ownerReader(access, Entity.TABLE);
      final var order = fixture.type("Order");

      assertAnswer(
          scene.answer(scene.channelChecked(), scene.containsChecked(), scene.quantityChecked()),
          answer(admin(), order, null));

      scene.show(reader, Set.of("order_items", "products"));
      assertAnswer(
          scene.answer(hidden(IN), hidden(MIN_COUNT, MAX_COUNT, CLASS), hidden(RANGE)),
          answer(reader, order, null),
          fixture.table("orders"),
          fixture.table("order_items"),
          fixture.table("products"));

      scene.show(reader, Set.of("orders", "products"));
      assertAnswer(
          scene.answer(scene.channelChecked(), hidden(MIN_COUNT, MAX_COUNT, CLASS), hidden(RANGE)),
          answer(reader, order, null),
          fixture.table("order_items"),
          fixture.table("products"));

      scene.show(reader, Set.of("orders", "order_items"));
      assertAnswer(
          scene.answer(
              scene.channelChecked(), hidden(MIN_COUNT, MAX_COUNT, CLASS), scene.quantityChecked()),
          answer(reader, order, null),
          fixture.table("products"));

      scene.show(reader, Set.of("orders", "order_items", "products"));
      assertAnswer(
          scene.answer(scene.channelChecked(), scene.containsChecked(), scene.quantityChecked()),
          answer(reader, order, null));
    }
  }

  @Test
  void aDraftReadTakesEditRightsAndAReleaseReadTakesAnActiveRelease(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "checkVersionRights");
    try (OntologyShapeFixture fixture = new OntologyShapeFixture(ns, ontology, LINK_TABLE);
        var access = new RdfAccessFixtures("checkDraft" + ns.shortPrefix())) {
      fixture.bindAll();
      final OntologyShape shape = orderShape(ontology, fixture);
      final OpenMetadataClient consumer = client(access.userToken("consumer", List.of()));
      final String name = readerReference(consumer).getName();
      final var order = fixture.type("Order");

      assertRefused(
          404,
          "Ontology " + ontology.getFullyQualifiedName() + " has no active release",
          () -> checks(consumer, order, null));
      assertRefused(
          403,
          "Principal: CatalogPrincipal{name='" + name + "'} operations [EditAll] not allowed",
          () -> checks(consumer, order, DRAFT));
      final Scene scene = new Scene(fixture, shape, current(activate(ns, ontology)));

      assertAnswer(
          scene.answer(scene.channelChecked(), scene.containsChecked(), scene.quantityChecked()),
          answer(consumer, order, RELEASE));
      assertRefused(
          403,
          "Principal: CatalogPrincipal{name='" + name + "'} operations [EditAll] not allowed",
          () -> checks(consumer, order, DRAFT));
      assertEquals(DRAFT, checks(admin(), order, DRAFT).getVersion().getKind());
    }
  }

  @Test
  void aReaderWhoMayNotViewTheClassIsRefusedOnEitherVersion(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "checkHiddenClass");
    try (OntologyShapeFixture fixture = new OntologyShapeFixture(ns, ontology, LINK_TABLE);
        var access = new RdfAccessFixtures("checkClass" + ns.shortPrefix())) {
      fixture.bindAll();
      orderShape(ontology, fixture);
      activate(ns, ontology);
      final Role denied = access.denyRole(MetadataOperation.VIEW_BASIC, Entity.ONTOLOGY_CONCEPT);
      final Policy policy =
          admin().policies().get(denied.getPolicies().getFirst().getId().toString(), "rules");
      final OpenMetadataClient reader = client(access.userToken("reader", List.of(denied.getId())));
      final String refusal =
          "Principal: CatalogPrincipal{name='"
              + readerReference(reader).getName()
              + "'} operation ViewBasic denied by role "
              + denied.getName()
              + ", policy "
              + policy.getName()
              + ", rule "
              + policy.getRules().getFirst().getName();

      for (final OntologyStatementVersion version : List.of(RELEASE, DRAFT)) {
        assertRefused(403, refusal, () -> checks(reader, fixture.type("Order"), version));
      }
    }
  }
}
