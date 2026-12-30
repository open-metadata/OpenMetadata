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
import static org.openmetadata.service.ontology.OntologyMappingShapes.columnPlan;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.util.RdfAccessFixtures;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.OntologyExpandStatementRequest;
import org.openmetadata.schema.api.data.OntologyStatementDirection;
import org.openmetadata.schema.api.data.OntologyStatementKind;
import org.openmetadata.schema.api.data.OntologyStatementPlan;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;
import org.openmetadata.service.ontology.OntologyMappingShapes.Ask;

/**
 * A statement that reads the active release answers as it was released, whatever is deleted from
 * the working draft afterwards. The release holds the class, the relation, the related class and
 * the properties, so a plain delete in the draft changes the release answer in no way, and the
 * same request on the draft still answers from the draft.
 */
@ExtendWith(TestNamespaceExtension.class)
class OntologyStatementReleaseDeleteIT extends BaseOntologyApprovalIT {
  private static final String ORDER = "https://example.org/columnRelation#Order";
  private static final String CUSTOMER = "https://example.org/columnRelation#Customer";
  private static final String LATE = "https://example.org/columnRelation#Late";
  private static final Ask MATCH_CUSTOMERS =
      new Ask(
          "find-match",
          OntologyStatementKind.FIND,
          "Customer",
          "ada",
          null,
          null,
          null,
          null,
          null);
  private static final String ORDER_TOTAL = "1 property Order orderTotal";
  private static final String CUSTOMER_NAME = "2 displayName Customer customerName";

  @Test
  void aClassDeletedFromTheDraftIsStillReadOnTheRelease(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "deletedClass");
    try (OntologyShapeFixture fixture = new OntologyShapeFixture(ns, ontology, COLUMN_RELATION)) {
      fixture.bindAll();
      activate(ns, ontology);
      final Map<String, String> before = everyAnswer(fixture, admin());

      deleteClass(fixture, "Order", false);

      assertEquals(before, everyAnswer(fixture, admin()));
      assertEquals(404, draftStatus(fixture, COLUMN_RELATION.ask("find")));
      assertEquals(404, draftStatus(fixture, COLUMN_RELATION.ask("expand-forward")));
    }
  }

  @Test
  void aRelationDeletedFromTheDraftIsStillFollowedOnTheRelease(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "deletedRelation");
    try (OntologyShapeFixture fixture = new OntologyShapeFixture(ns, ontology, COLUMN_RELATION)) {
      fixture.bindAll();
      activate(ns, ontology);
      final Map<String, String> before = everyAnswer(fixture, admin());

      admin().ontologyProperties().delete(fixture.property("placedBy").getId().toString());

      assertEquals(before, everyAnswer(fixture, admin()));
      assertEquals(404, draftStatus(fixture, COLUMN_RELATION.ask("expand-forward")));
      assertEquals(404, draftStatus(fixture, COLUMN_RELATION.ask("aggregate-forward")));
      assertEquals(
          List.of("0 key Order part 0", ORDER_TOTAL),
          columnPlan(fixture.ask(admin(), COLUMN_RELATION.ask("open"), DRAFT).getColumns()));
    }
  }

  @Test
  void aRelatedClassDeletedFromTheDraftIsStillReachedWithAndWithoutItBeingNamed(
      final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "deletedRelated");
    try (OntologyShapeFixture fixture = new OntologyShapeFixture(ns, ontology, COLUMN_RELATION)) {
      fixture.bindAll();
      activate(ns, ontology);
      final UUID order = fixture.type("Order").getId();
      final UUID customer = fixture.type("Customer").getId();
      final OntologyProperty placedBy = fixture.property("placedBy");
      final Map<String, String> before = everyAnswer(fixture, admin());
      final String named = expandForward(order, placedBy, customer);
      assertEquals(before.get("expand-forward"), named);

      deleteClass(fixture, "Customer", false);

      assertEquals(before, everyAnswer(fixture, admin()));
      assertEquals(named, expandForward(order, placedBy, customer));
      assertEquals(named, expandForward(order, placedBy, null));
      assertEquals(404, draftStatus(fixture, COLUMN_RELATION.ask("expand-forward")));
    }
  }

  @Test
  void aDataPropertyDeletedFromTheDraftStaysInTheReleasePlan(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "deletedProperty");
    try (OntologyShapeFixture fixture = new OntologyShapeFixture(ns, ontology, COLUMN_RELATION)) {
      fixture.bindAll();
      activate(ns, ontology);
      final Map<String, String> before = everyAnswer(fixture, admin());

      admin().ontologyProperties().delete(fixture.property("orderTotal").getId().toString());

      assertEquals(before, everyAnswer(fixture, admin()));
      assertEquals(
          List.of("0 key Order part 0", ORDER_TOTAL),
          columnPlan(fixture.ask(admin(), COLUMN_RELATION.ask("open"), null).getColumns()));
      assertEquals(
          List.of("0 key Order part 0"),
          columnPlan(fixture.ask(admin(), COLUMN_RELATION.ask("open"), DRAFT).getColumns()));
    }
  }

  @Test
  void theDisplayNameDeletedFromTheDraftStaysInTheReleaseAndMatchTextIsStillAccepted(
      final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "deletedDisplayName");
    try (OntologyShapeFixture fixture = new OntologyShapeFixture(ns, ontology, COLUMN_RELATION)) {
      fixture.bindAll();
      activate(ns, ontology);
      final Map<String, String> before = everyAnswer(fixture, admin());
      assertTrue(before.get("find-match").contains("LIKE"), before.get("find-match"));

      admin().ontologyProperties().delete(fixture.property("customerName").getId().toString());

      assertEquals(before, everyAnswer(fixture, admin()));
      assertEquals(
          List.of("0 key Order part 0", "1 key Customer part 0", CUSTOMER_NAME),
          columnPlan(
              fixture.ask(admin(), COLUMN_RELATION.ask("expand-forward"), null).getColumns()));
      assertRefused(
          409,
          "Class "
              + CUSTOMER
              + " binds no display name column on its identity table, so it takes no match text",
          () -> fixture.ask(admin(), MATCH_CUSTOMERS, DRAFT));
    }
  }

  @Test
  void aReaderWithoutEditRightsReadsTheReleaseAndIsRefusedTheDraft(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "deletedForReader");
    try (OntologyShapeFixture fixture = new OntologyShapeFixture(ns, ontology, COLUMN_RELATION);
        var access = new RdfAccessFixtures("stmtDelRead" + ns.shortPrefix())) {
      fixture.bindAll();
      activate(ns, ontology);
      final OpenMetadataClient consumer = client(access.userToken("consumer", List.of()));
      final String name = readerReference(consumer).getName();
      final Map<String, String> before = everyAnswer(fixture, consumer);

      deleteClass(fixture, "Order", false);
      admin().ontologyProperties().delete(fixture.property("placedBy").getId().toString());

      assertEquals(before, everyAnswer(fixture, consumer));
      // The draft of a class that is still there is refused before anything else is read.
      assertRefused(
          403,
          "Principal: CatalogPrincipal{name='" + name + "'} operations [EditAll] not allowed",
          () -> fixture.ask(consumer, MATCH_CUSTOMERS, DRAFT));
    }
  }

  @Test
  void aReaderWithoutViewBasicOnTheDeletedClassIsRefusedAsForALiveOne(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "deletedHiddenClass");
    try (OntologyShapeFixture fixture = new OntologyShapeFixture(ns, ontology, COLUMN_RELATION);
        var access = new RdfAccessFixtures("stmtDelClass" + ns.shortPrefix())) {
      fixture.bindAll();
      activate(ns, ontology);
      final var denied = access.denyRole(MetadataOperation.VIEW_BASIC, Entity.ONTOLOGY_CONCEPT);
      final OpenMetadataClient reader = client(access.userToken("reader", List.of(denied.getId())));
      final String refusal =
          "Principal: CatalogPrincipal{name='"
              + readerReference(reader).getName()
              + "'} operation ViewBasic denied";
      final Map<String, String> live = refusals(fixture, reader);

      deleteClass(fixture, "Order", false);
      deleteClass(fixture, "Customer", false);

      assertEquals(live, refusals(fixture, reader));
      live.values().forEach(message -> assertTrue(message.startsWith(refusal), message));
      assertEquals(COLUMN_RELATION.asks().size(), live.size());
    }
  }

  @Test
  void aReaderWithoutViewBasicOnADeletedPropertyGetsThePlanWithoutIt(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "deletedHiddenProperty");
    try (OntologyShapeFixture fixture = new OntologyShapeFixture(ns, ontology, COLUMN_RELATION);
        var access = new RdfAccessFixtures("stmtDelProp" + ns.shortPrefix())) {
      fixture.bindAll();
      activate(ns, ontology);
      final OpenMetadataClient reader = ownerReader(access, Entity.ONTOLOGY_PROPERTY);
      owns(reader, fixture.property("placedBy"));
      owns(reader, fixture.property("customerName"));
      final Ask open = COLUMN_RELATION.ask("open");
      final Ask expand = COLUMN_RELATION.ask("expand-forward");
      assertEquals(
          List.of("0 key Order part 0"), columnPlan(fixture.ask(reader, open, null).getColumns()));
      final String expandAnswer = fixture.answer(reader, expand, null);

      admin().ontologyProperties().delete(fixture.property("orderTotal").getId().toString());

      assertEquals(
          List.of("0 key Order part 0"), columnPlan(fixture.ask(reader, open, null).getColumns()));
      assertEquals(expandAnswer, fixture.answer(reader, expand, null));
      assertEquals(
          List.of("0 key Order part 0", ORDER_TOTAL),
          columnPlan(fixture.ask(admin(), open, null).getColumns()));
    }
  }

  @Test
  void aReaderWithoutViewBasicOnTheRelationIsRefusedByEveryStatementAlongIt(
      final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "deletedHiddenRelation");
    try (OntologyShapeFixture fixture = new OntologyShapeFixture(ns, ontology, COLUMN_RELATION);
        var access = new RdfAccessFixtures("stmtDelRel" + ns.shortPrefix())) {
      fixture.bindAll();
      activate(ns, ontology);
      final OpenMetadataClient reader = ownerReader(access, Entity.ONTOLOGY_PROPERTY);
      owns(reader, fixture.property("orderTotal"));
      owns(reader, fixture.property("customerName"));
      final String refusal =
          "Principal: CatalogPrincipal{name='"
              + readerReference(reader).getName()
              + "'} operation ViewBasic denied";
      final String openAnswer = fixture.answer(reader, COLUMN_RELATION.ask("open"), null);
      final Map<String, String> live = alongTheRelation(fixture, reader);

      admin().ontologyProperties().delete(fixture.property("placedBy").getId().toString());

      assertEquals(live, alongTheRelation(fixture, reader));
      assertEquals(4, live.size());
      live.values().forEach(message -> assertTrue(message.startsWith(refusal), message));
      assertEquals(openAnswer, fixture.answer(reader, COLUMN_RELATION.ask("open"), null));
    }
  }

  @Test
  void aClassDeletedForGoodLeavesNoRowToFindItsOntologyAndNoBindings(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "hardDeleted");
    try (OntologyShapeFixture fixture = new OntologyShapeFixture(ns, ontology, COLUMN_RELATION)) {
      fixture.bindAll();
      activate(ns, ontology);
      final UUID order = fixture.type("Order").getId();
      final UUID customer = fixture.type("Customer").getId();
      final OntologyProperty placedBy = fixture.property("placedBy");

      deleteClass(fixture, "Customer", true);

      assertRefused(
          409,
          "Class " + CUSTOMER + " has no identity table",
          () -> expandForward(order, placedBy, customer));
      assertRefused(
          404,
          "Class " + CUSTOMER + " is not a class of ontology " + ontology.getFullyQualifiedName(),
          () -> expandForward(order, placedBy, null));
      assertRefused(
          404,
          "ontologyConcept instance for " + customer + " not found",
          () -> fixture.ask(admin(), COLUMN_RELATION.ask("expand-inverse"), null));
    }
  }

  @Test
  void aClassWhoseWorkingRowIsLiveButTheReleaseLacksIsNotInTheRelease(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "lateClass");
    try (OntologyShapeFixture fixture = new OntologyShapeFixture(ns, ontology, COLUMN_RELATION)) {
      fixture.bindAll();
      activate(ns, ontology);
      final UUID late = declareClass(ontology, "Late", URI.create(LATE)).getId();

      assertRefused(
          404,
          "Class "
              + LATE
              + " is not in the active release of ontology "
              + ontology.getFullyQualifiedName(),
          () -> postFind(late));
    }
  }

  /**
   * Deletes the class from the draft. A class that a property still names in its domain or range
   * cannot be deleted, so the properties that name it go first and the class goes last.
   */
  private static void deleteClass(
      final OntologyShapeFixture fixture, final String name, final boolean hard) {
    final URI iri = fixture.type(name).getIri();
    for (final String property : List.of("orderTotal", "customerName", "placedBy")) {
      final OntologyProperty held = fixture.property(property);
      final boolean names = held.getDomain().contains(iri) || held.getRange().contains(iri);
      final var current = admin().ontologyProperties().get(held.getId().toString(), null, "all");
      if (names && !Boolean.TRUE.equals(current.getDeleted())) {
        admin().ontologyProperties().delete(held.getId().toString());
      }
    }
    admin()
        .ontologyConcepts()
        .delete(
            fixture.type(name).getId().toString(), Map.of("hardDelete", Boolean.toString(hard)));
  }

  private static Map<String, String> everyAnswer(
      final OntologyShapeFixture fixture, final OpenMetadataClient client) {
    final Map<String, String> answers = new LinkedHashMap<>();
    for (final Ask asked : COLUMN_RELATION.asks()) {
      answers.put(asked.name(), fixture.answer(client, asked, null));
    }
    answers.put(MATCH_CUSTOMERS.name(), fixture.answer(client, MATCH_CUSTOMERS, null));
    return answers;
  }

  private static Map<String, String> refusals(
      final OntologyShapeFixture fixture, final OpenMetadataClient client) {
    final Map<String, String> refused = new LinkedHashMap<>();
    for (final Ask asked : COLUMN_RELATION.asks()) {
      refused.put(asked.name(), refusal(() -> fixture.ask(client, asked, null)));
    }
    return refused;
  }

  private static Map<String, String> alongTheRelation(
      final OntologyShapeFixture fixture, final OpenMetadataClient client) {
    final Map<String, String> refused = new LinkedHashMap<>();
    for (final String name :
        List.of("expand-forward", "expand-inverse", "aggregate-forward", "aggregate-inverse")) {
      refused.put(name, refusal(() -> fixture.ask(client, COLUMN_RELATION.ask(name), null)));
    }
    return refused;
  }

  private static String refusal(final Runnable request) {
    final OpenMetadataException refused = assertThrows(OpenMetadataException.class, request::run);
    assertEquals(403, refused.getStatusCode());
    return refused.getMessage();
  }

  private static int draftStatus(final OntologyShapeFixture fixture, final Ask asked) {
    return assertThrows(OpenMetadataException.class, () -> fixture.ask(admin(), asked, DRAFT))
        .getStatusCode();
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

  /** The body of the expand statement of order 31 on the release, as the server wrote it. */
  private static String expandForward(
      final UUID type, final OntologyProperty relation, final UUID relatedClass) {
    return admin()
        .getHttpClient()
        .executeForString(
            HttpMethod.POST,
            "/v1/ontologyConcepts/" + type + "/statements/expand",
            new OntologyExpandStatementRequest()
                .withKey(List.of(31))
                .withRelation(relation.getId())
                .withDirection(OntologyStatementDirection.FORWARD)
                .withRelatedClass(relatedClass));
  }

  private static OntologyStatementPlan postFind(final UUID type) {
    return admin()
        .getHttpClient()
        .execute(
            HttpMethod.POST,
            "/v1/ontologyConcepts/" + type + "/statements/find",
            new org.openmetadata.schema.api.data.OntologyFindStatementRequest(),
            OntologyStatementPlan.class);
  }
}
