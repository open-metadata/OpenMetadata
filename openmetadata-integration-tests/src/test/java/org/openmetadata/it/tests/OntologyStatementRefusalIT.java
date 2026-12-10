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
import static org.openmetadata.it.tests.OntologyBindingFixtures.assertRefused;
import static org.openmetadata.it.tests.OntologyBindingFixtures.client;
import static org.openmetadata.it.tests.OntologyBindingFixtures.ownerReader;
import static org.openmetadata.it.tests.OntologyBindingFixtures.readerReference;
import static org.openmetadata.it.tests.OntologyMappingFixtures.admin;
import static org.openmetadata.schema.api.data.OntologyStatementVersion.DRAFT;
import static org.openmetadata.service.ontology.OntologyMappingShapes.COLUMN_RELATION;
import static org.openmetadata.service.ontology.OntologyMappingShapes.COMPOSITE_KEY;
import static org.openmetadata.service.ontology.OntologyMappingShapes.LINK_TABLE;
import static org.openmetadata.service.ontology.OntologyMappingShapes.UNFILTERED_IDENTITY;

import java.net.URI;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.util.RdfAccessFixtures;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.OntologyAggregateStatementRequest;
import org.openmetadata.schema.api.data.OntologyExpandStatementRequest;
import org.openmetadata.schema.api.data.OntologyStatementDirection;
import org.openmetadata.schema.api.data.OntologyStatementKind;
import org.openmetadata.schema.api.data.OntologyStatementPlan;
import org.openmetadata.schema.api.data.OntologyStatementVersion;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.OntologyJoinStatus;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;
import org.openmetadata.service.ontology.OntologyMappingShapes.Ask;
import org.openmetadata.service.ontology.OntologyMappingShapes.BindingSpec;
import org.openmetadata.service.ontology.OntologyMappingShapes.ColumnBindingSpec;
import org.openmetadata.service.ontology.OntologyMappingShapes.JoinSpec;

/**
 * Every way the four statement endpoints of a class refuse a request, each with its status and
 * its message. A refusal about a table names the class and never the table.
 */
@ExtendWith(TestNamespaceExtension.class)
class OntologyStatementRefusalIT extends BaseOntologyApprovalIT {
  private static final String ORDER = "https://example.org/columnRelation#Order";
  private static final String CUSTOMER = "https://example.org/columnRelation#Customer";
  private static final String PLACED_BY = "https://example.org/columnRelation#placedBy";
  private static final String ORDER_HIDDEN =
      "The identity table of class " + ORDER + " is not visible to you";
  private static final String CUSTOMER_HIDDEN =
      "The identity table of class " + CUSTOMER + " is not visible to you";
  private static final String LINK_HIDDEN =
      "The table that links class https://example.org/linkTable#Order to class"
          + " https://example.org/linkTable#Product for relation"
          + " https://example.org/linkTable#contains is not visible to you";
  private static final String CUSTOMER_UNBOUND = "Class " + CUSTOMER + " has no identity table";
  private static final String NO_JOIN =
      "Relation "
          + PLACED_BY
          + " has no join from class "
          + ORDER
          + " to the identity table of class "
          + CUSTOMER;
  private static final String JOIN_NOT_CONFIRMED =
      "The join of relation "
          + PLACED_BY
          + " from class "
          + ORDER
          + " to class "
          + CUSTOMER
          + " is not confirmed";
  private static final String NOT_A_WHOLE_NUMBER =
      " does not parse as INT: a whole number is written in ASCII digits, with a leading minus"
          + " sign when negative and no leading zeros";
  private static final String RELATION_OR_COUNT =
      "An aggregate over a relation takes the relation and the direction together. A count of the"
          + " class takes neither, and no related class";
  private static final String STRANGER = "https://example.org/elsewhere#Stranger";
  private static final String THING = "http://www.w3.org/2002/07/owl#Thing";
  private static final List<String> ALONG_THE_RELATION =
      List.of("expand-forward", "expand-inverse", "aggregate-forward", "aggregate-inverse");

  @Test
  void aReaderWhoMayNotViewAnIdentityTableIsRefusedByClassAndNeverByTable(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "hiddenIdentity");
    try (OntologyShapeFixture fixture = new OntologyShapeFixture(ns, ontology, COLUMN_RELATION);
        var first = new RdfAccessFixtures("stmtCustomers" + ns.shortPrefix());
        var second = new RdfAccessFixtures("stmtOrders" + ns.shortPrefix())) {
      fixture.bindAll();
      activate(ns, ontology);
      final OpenMetadataClient seesCustomers = ownerReader(first, Entity.TABLE);
      fixture.ownedBy(seesCustomers, "customers");
      final OpenMetadataClient seesOrders = ownerReader(second, Entity.TABLE);
      fixture.ownedBy(seesOrders, "orders");

      for (final String start : List.of("find", "open", "count")) {
        assertRefused(403, ORDER_HIDDEN, () -> ask(fixture, seesCustomers, start));
      }
      for (final String relation : ALONG_THE_RELATION) {
        assertRefused(403, ORDER_HIDDEN, () -> ask(fixture, seesCustomers, relation));
        assertRefused(403, CUSTOMER_HIDDEN, () -> ask(fixture, seesOrders, relation));
      }
      assertEquals(OntologyStatementKind.FIND, ask(fixture, seesOrders, "find").getStatement());
    }
  }

  @Test
  void aReaderWhoMayNotViewTheLinkTableOfARelationIsRefusedWithoutItBeingNamed(
      final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "hiddenLink");
    try (OntologyShapeFixture fixture = new OntologyShapeFixture(ns, ontology, LINK_TABLE);
        var access = new RdfAccessFixtures("stmtLink" + ns.shortPrefix())) {
      fixture.bindAll();
      activate(ns, ontology);
      final OpenMetadataClient reader = ownerReader(access, Entity.TABLE);
      fixture.ownedBy(reader, "orders", "products");

      for (final String relation : ALONG_THE_RELATION) {
        assertRefused(403, LINK_HIDDEN, () -> ask(fixture, reader, relation));
      }
      assertEquals(
          List.of(fixture.table("orders").getFullyQualifiedName()),
          ask(fixture, reader, "open").getTables());
    }
  }

  @Test
  void aClassWithoutAnIdentityTableGivesNoStatement(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "noIdentity");
    try (OntologyShapeFixture fixture = new OntologyShapeFixture(ns, ontology, COLUMN_RELATION)) {
      final List<Ask> ofCustomer =
          List.of(
              new Ask(
                  "find",
                  OntologyStatementKind.FIND,
                  "Customer",
                  null,
                  null,
                  null,
                  null,
                  null,
                  null),
              new Ask(
                  "open",
                  OntologyStatementKind.OPEN,
                  "Customer",
                  null,
                  List.of(1),
                  null,
                  null,
                  null,
                  null),
              new Ask(
                  "count",
                  OntologyStatementKind.AGGREGATE,
                  "Customer",
                  null,
                  null,
                  null,
                  null,
                  null,
                  null));

      ofCustomer.forEach(
          ask -> assertRefused(409, CUSTOMER_UNBOUND, () -> fixture.ask(admin(), ask, DRAFT)));
      fixture.bind(
          new BindingSpec(
              "Customer",
              "customers",
              null,
              List.of(),
              null,
              List.of(new ColumnBindingSpec("customerName", "name", null))));
      ofCustomer.forEach(
          ask -> assertRefused(409, CUSTOMER_UNBOUND, () -> fixture.ask(admin(), ask, DRAFT)));
      fixture.bind(COLUMN_RELATION.binding("Order", "orders"));
      for (final String relation : ALONG_THE_RELATION) {
        assertRefused(409, CUSTOMER_UNBOUND, () -> ask(fixture, admin(), relation, DRAFT));
      }
    }
  }

  @Test
  void aRelationIsFollowedOnlyOverAConfirmedJoin(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "joins");
    final BindingSpec orders = COLUMN_RELATION.binding("Order", "orders");
    try (OntologyShapeFixture fixture = new OntologyShapeFixture(ns, ontology, COLUMN_RELATION)) {
      fixture.bind(COLUMN_RELATION.binding("Customer", "customers"));

      fixture.bind(withColumns(orders, List.of(orders.columns().getFirst())));
      for (final String relation : ALONG_THE_RELATION) {
        assertRefused(409, NO_JOIN, () -> ask(fixture, admin(), relation, DRAFT));
      }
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
      for (final String relation : ALONG_THE_RELATION) {
        assertRefused(409, JOIN_NOT_CONFIRMED, () -> ask(fixture, admin(), relation, DRAFT));
      }
      fixture.bind(orders);
      for (final String relation : ALONG_THE_RELATION) {
        final Ask asked = COLUMN_RELATION.ask(relation);
        assertEquals(asked.kind(), fixture.ask(admin(), asked, DRAFT).getStatement());
      }
    }
  }

  @Test
  void aDraftReadTakesEditRightsAndAReleaseReadTakesAnActiveRelease(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "versionRights");
    try (OntologyShapeFixture fixture =
            new OntologyShapeFixture(ns, ontology, UNFILTERED_IDENTITY);
        var access = new RdfAccessFixtures("stmtDraft" + ns.shortPrefix())) {
      fixture.bindAll();
      final OpenMetadataClient consumer = client(access.userToken("consumer", List.of()));
      final String name = readerReference(consumer).getName();

      assertRefused(
          404,
          "Ontology " + ontology.getFullyQualifiedName() + " has no active release",
          () -> ask(fixture, admin(), "find"));
      for (final Ask asked : UNFILTERED_IDENTITY.asks()) {
        assertRefused(
            403,
            "Principal: CatalogPrincipal{name='" + name + "'} operations [EditAll] not allowed",
            () -> fixture.ask(consumer, asked, DRAFT));
      }
      activate(ns, ontology);

      assertEquals(
          OntologyStatementVersion.RELEASE, ask(fixture, consumer, "find").getVersion().getKind());
      assertEquals(DRAFT, ask(fixture, admin(), "find", DRAFT).getVersion().getKind());
    }
  }

  @Test
  void aReaderWhoMayNotViewTheClassIsRefusedOnEveryStatement(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "hiddenClass");
    try (OntologyShapeFixture fixture = new OntologyShapeFixture(ns, ontology, COLUMN_RELATION);
        var access = new RdfAccessFixtures("stmtClass" + ns.shortPrefix())) {
      fixture.bindAll();
      final var denied = access.denyRole(MetadataOperation.VIEW_BASIC, Entity.ONTOLOGY_CONCEPT);
      final OpenMetadataClient reader = client(access.userToken("reader", List.of(denied.getId())));
      final String refusal =
          "Principal: CatalogPrincipal{name='"
              + readerReference(reader).getName()
              + "'} operation ViewBasic denied";

      for (final Ask asked : COLUMN_RELATION.asks()) {
        final OpenMetadataException refused =
            assertThrows(OpenMetadataException.class, () -> fixture.ask(reader, asked, null));
        assertEquals(403, refused.getStatusCode(), asked.name());
        assertTrue(refused.getMessage().startsWith(refusal), refused.getMessage());
      }
    }
  }

  @Test
  void aKeyThatDoesNotFitTheSubjectKeyIsRefusedByColumnAndType(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "keys");
    final Ask open = COMPOSITE_KEY.ask("open");
    try (OntologyShapeFixture fixture = new OntologyShapeFixture(ns, ontology, COMPOSITE_KEY)) {
      fixture.bindAll();

      assertRefused(
          400,
          "The key has 2 columns but the request gives 1 value",
          () -> fixture.ask(admin(), withKey(open, List.of("eu")), DRAFT));
      assertRefused(
          400,
          "The key has 2 columns but the request gives 0 values",
          () -> fixture.ask(admin(), withKey(open, List.of()), DRAFT));
      assertRefused(
          400,
          "The value for column customer_id" + NOT_A_WHOLE_NUMBER,
          () -> fixture.ask(admin(), withKey(open, List.of("eu", "forty-two")), DRAFT));
      assertRefused(
          400,
          "The value for column customer_id is null",
          () -> fixture.ask(admin(), withKey(open, Arrays.asList("eu", null)), DRAFT));
      assertEquals(OntologyStatementKind.OPEN, fixture.ask(admin(), open, DRAFT).getStatement());
    }
  }

  @Test
  void aRelationRequestNamesAnObjectPropertyItsDirectionAndAKeyThatFits(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "relationRequests");
    final Ask forward = COLUMN_RELATION.ask("expand-forward");
    final Ask top = COLUMN_RELATION.ask("aggregate-forward");
    try (OntologyShapeFixture fixture = new OntologyShapeFixture(ns, ontology, COLUMN_RELATION)) {
      fixture.bindAll();

      assertRefused(
          400,
          "The value for column id" + NOT_A_WHOLE_NUMBER,
          () -> fixture.ask(admin(), withKey(forward, List.of("thirty-one")), DRAFT));
      assertRefused(
          400,
          "Relation https://example.org/columnRelation#orderTotal is not an object property of"
              + " the ontology of class "
              + ORDER,
          () -> fixture.ask(admin(), along(forward, "orderTotal", forward.direction()), DRAFT));
      assertRefused(
          400, RELATION_OR_COUNT, () -> fixture.ask(admin(), along(top, "placedBy", null), DRAFT));
      assertRefused(
          400,
          RELATION_OR_COUNT,
          () -> fixture.ask(admin(), along(top, null, OntologyStatementDirection.FORWARD), DRAFT));
    }
  }

  @Test
  void aRequestNamesTheRelatedClassWhenTheRelationDoesNotNameOne(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "relatedClass");
    final Ontology elsewhere = createOntology(ns, "elsewhere");
    try (OntologyShapeFixture fixture = new OntologyShapeFixture(ns, ontology, COLUMN_RELATION)) {
      fixture.bindAll();
      final UUID order = fixture.type("Order").getId();
      final UUID customer = fixture.type("Customer").getId();
      final UUID stranger = declareClass(elsewhere, "Stranger", URI.create(STRANGER)).getId();
      final OntologyProperty placedBy = fixture.property("placedBy");
      final String toTheCustomer = fixture.golden(COLUMN_RELATION.ask("expand-forward"));

      final OntologyStatementPlan named = expand(order, placedBy, customer);

      assertEquals(toTheCustomer, named.getSql() + "\n");
      assertEquals(URI.create(CUSTOMER), named.getRelation().getRelatedClassIri());
      assertEquals(toTheCustomer, expand(order, placedBy, null).getSql() + "\n");
      assertRefused(
          400,
          "Class " + STRANGER + " is not a class of the ontology of class " + ORDER,
          () -> expand(order, placedBy, stranger));
      assertRefused(
          400,
          RELATION_OR_COUNT,
          () ->
              post(
                  order,
                  "aggregate",
                  new OntologyAggregateStatementRequest()
                      .withVersion(DRAFT)
                      .withRelatedClass(customer)));

      rangeOf(placedBy, URI.create(CUSTOMER), URI.create(ORDER));
      assertRefused(
          400,
          "Relation "
              + PLACED_BY
              + " names 2 classes in its range, so the request must name the related class",
          () -> expand(order, placedBy, null));
      assertEquals(toTheCustomer, expand(order, placedBy, customer).getSql() + "\n");

      rangeOf(placedBy, URI.create(THING));
      assertRefused(
          404,
          "Class " + THING + " is not a class of ontology " + ontology.getFullyQualifiedName(),
          () -> expand(order, placedBy, null));
      assertEquals(toTheCustomer, expand(order, placedBy, customer).getSql() + "\n");
    }
  }

  @Test
  void anInverseRequestNamesTheRelatedClassWhenTheDomainNamesSeveral(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "relatedDomain");
    try (OntologyShapeFixture fixture = new OntologyShapeFixture(ns, ontology, COLUMN_RELATION)) {
      fixture.bindAll();
      final UUID order = fixture.type("Order").getId();
      final UUID customer = fixture.type("Customer").getId();
      final OntologyProperty placedBy = fixture.property("placedBy");
      final String toTheOrders = fixture.golden(COLUMN_RELATION.ask("expand-inverse"));

      assertEquals(toTheOrders, expandBack(customer, placedBy, null).getSql() + "\n");
      final String id = placedBy.getId().toString();
      admin()
          .ontologyProperties()
          .update(
              id,
              admin()
                  .ontologyProperties()
                  .get(id)
                  .withDomain(List.of(URI.create(ORDER), URI.create(CUSTOMER))));

      assertRefused(
          400,
          "Relation "
              + PLACED_BY
              + " names 2 classes in its domain, so the request must name the related class",
          () -> expandBack(customer, placedBy, null));
      final OntologyStatementPlan named = expandBack(customer, placedBy, order);
      assertEquals(toTheOrders, named.getSql() + "\n");
      assertEquals(URI.create(ORDER), named.getRelation().getRelatedClassIri());
    }
  }

  /** Asks the expand statement of order 31 with a request that can name the related class. */
  private static OntologyStatementPlan expand(
      final UUID type, final OntologyProperty relation, final UUID relatedClass) {
    return post(
        type,
        "expand",
        new OntologyExpandStatementRequest()
            .withVersion(DRAFT)
            .withKey(List.of(31))
            .withRelation(relation.getId())
            .withDirection(OntologyStatementDirection.FORWARD)
            .withRelatedClass(relatedClass));
  }

  /** Asks for the orders of customer 2, against the relation that the orders hold. */
  private static OntologyStatementPlan expandBack(
      final UUID type, final OntologyProperty relation, final UUID relatedClass) {
    return post(
        type,
        "expand",
        new OntologyExpandStatementRequest()
            .withVersion(DRAFT)
            .withKey(List.of(2))
            .withRelation(relation.getId())
            .withDirection(OntologyStatementDirection.INVERSE)
            .withRelatedClass(relatedClass));
  }

  private static OntologyStatementPlan post(
      final UUID type, final String statement, final Object request) {
    return admin()
        .getHttpClient()
        .execute(
            HttpMethod.POST,
            "/v1/ontologyConcepts/" + type + "/statements/" + statement,
            request,
            OntologyStatementPlan.class);
  }

  /** Makes the relation name these classes as its range in the working draft. */
  private static void rangeOf(final OntologyProperty relation, final URI... classes) {
    final String id = relation.getId().toString();
    admin()
        .ontologyProperties()
        .update(id, admin().ontologyProperties().get(id).withRange(List.of(classes)));
  }

  private static OntologyStatementPlan ask(
      final OntologyShapeFixture fixture, final OpenMetadataClient client, final String name) {
    return ask(fixture, client, name, null);
  }

  /** Asks the statement that the shape of the fixture lists under {@code name}. */
  private static OntologyStatementPlan ask(
      final OntologyShapeFixture fixture,
      final OpenMetadataClient client,
      final String name,
      final OntologyStatementVersion version) {
    return fixture.ask(client, fixture.shape().ask(name), version);
  }

  private static Ask withKey(final Ask ask, final List<Object> key) {
    return new Ask(
        ask.name(),
        ask.kind(),
        ask.type(),
        ask.matchText(),
        key,
        ask.relation(),
        ask.direction(),
        ask.columns(),
        ask.rows());
  }

  private static Ask along(
      final Ask ask, final String relation, final OntologyStatementDirection direction) {
    return new Ask(
        ask.name(),
        ask.kind(),
        ask.type(),
        ask.matchText(),
        ask.key(),
        relation,
        direction,
        ask.columns(),
        ask.rows());
  }

  private static BindingSpec withColumns(
      final BindingSpec binding, final List<ColumnBindingSpec> columns) {
    return new BindingSpec(
        binding.type(), binding.table(), binding.role(), binding.key(), binding.filter(), columns);
  }
}
