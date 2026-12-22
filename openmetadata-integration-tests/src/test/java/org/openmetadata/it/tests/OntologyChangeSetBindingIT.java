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
import static org.openmetadata.it.tests.OntologyDraftFixtures.apply;
import static org.openmetadata.it.tests.OntologyDraftFixtures.assertNotFound;
import static org.openmetadata.it.tests.OntologyDraftFixtures.assertRefused;
import static org.openmetadata.it.tests.OntologyDraftFixtures.bindingOf;
import static org.openmetadata.it.tests.OntologyDraftFixtures.binds;
import static org.openmetadata.it.tests.OntologyDraftFixtures.boundColumn;
import static org.openmetadata.it.tests.OntologyDraftFixtures.callerWithout;
import static org.openmetadata.it.tests.OntologyDraftFixtures.creates;
import static org.openmetadata.it.tests.OntologyDraftFixtures.discard;
import static org.openmetadata.it.tests.OntologyDraftFixtures.draft;
import static org.openmetadata.it.tests.OntologyDraftFixtures.joinTo;
import static org.openmetadata.it.tests.OntologyDraftFixtures.lease;
import static org.openmetadata.it.tests.OntologyDraftFixtures.proposedClass;
import static org.openmetadata.it.tests.OntologyDraftFixtures.proposedDataProperty;
import static org.openmetadata.it.tests.OntologyDraftFixtures.proposedShape;
import static org.openmetadata.it.tests.OntologyDraftFixtures.read;
import static org.openmetadata.it.tests.OntologyDraftFixtures.replaceOperations;
import static org.openmetadata.it.tests.OntologyDraftFixtures.workingRevision;
import static org.openmetadata.it.tests.OntologyMappingFixtures.CUSTOMER;
import static org.openmetadata.it.tests.OntologyMappingFixtures.ORDER;
import static org.openmetadata.it.tests.OntologyMappingFixtures.admin;
import static org.openmetadata.it.tests.OntologyMappingFixtures.binding;
import static org.openmetadata.it.tests.OntologyMappingFixtures.bindings;
import static org.openmetadata.it.tests.OntologyMappingFixtures.column;
import static org.openmetadata.it.tests.OntologyMappingFixtures.conceptsBoundTo;
import static org.openmetadata.it.tests.OntologyMappingFixtures.filter;
import static org.openmetadata.it.tests.OntologyMappingFixtures.join;
import static org.openmetadata.it.tests.OntologyMappingFixtures.objectProperty;
import static org.openmetadata.it.tests.OntologyMappingFixtures.ownedTable;
import static org.openmetadata.it.tests.OntologyMappingFixtures.put;
import static org.openmetadata.it.tests.OntologyMappingFixtures.schema;
import static org.openmetadata.it.tests.OntologyMappingFixtures.table;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.util.RdfAccessFixtures;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyChangeSet;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.entity.data.OntologyShape;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.OntologyBindingChange;
import org.openmetadata.schema.type.OntologyBindingRole;
import org.openmetadata.schema.type.OntologyChangeOperation;
import org.openmetadata.schema.type.OntologyChangeSetState;
import org.openmetadata.schema.type.OntologyColumnBinding;
import org.openmetadata.schema.type.OntologyColumnJoin;
import org.openmetadata.schema.type.OntologyEditLeaseToken;
import org.openmetadata.schema.type.OntologyHydratedAssetBinding;
import org.openmetadata.schema.type.OntologyJoinChange;
import org.openmetadata.schema.type.OntologyJoinColumnPair;
import org.openmetadata.schema.type.OntologyJoinStatus;
import org.openmetadata.schema.type.OntologyRowFilter;
import org.openmetadata.schema.type.OntologyRowFilterOperator;
import org.openmetadata.schema.type.OntologyShapeBasis;
import org.openmetadata.schema.type.TableConstraint;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.service.Entity;

/**
 * A draft that carries table bindings and shapes beside the definitions they belong to: what a
 * save checks, what an apply writes and with whose rights, and when an apply is refused. One
 * refusal is a case of {@code ontology/sql-value-cases.json}, the one that writes its row filter
 * through a change set.
 */
@ExtendWith(TestNamespaceExtension.class)
class OntologyChangeSetBindingIT extends BaseOntologyApprovalIT {
  private static final URI INVOICE = URI.create("urn:Invoice");
  private static final URI CUSTOMER_NAME = URI.create("urn:customerName");
  private static final int BAD_REQUEST = 400;
  private static final int FORBIDDEN = 403;
  private static final int PRECONDITION_FAILED = 412;
  private static final String NOT_A_WHOLE_NUMBER =
      "The value for column qty does not parse as INT: a whole number is written in ASCII digits,"
          + " with a leading minus sign when negative and no leading zeros";

  @Test
  void aDraftThatProposesAClassItsPropertyItsTableAndAShapeAppliesAsOne(final TestNamespace ns) {
    final Proposal proposal = propose(ns, createOntology(ns));

    final OntologyChangeSet applied = apply(admin(), proposal.draft());

    assertEquals(OntologyChangeSetState.APPLIED, applied.getState());
    assertEquals(4, applied.getApplicationResult().getOperationsApplied());
    assertEquals(CUSTOMER, admin().ontologyConcepts().get(proposal.customer().getId()).getIri());
    assertEquals(
        List.of(CUSTOMER), admin().ontologyProperties().get(proposal.name().getId()).getDomain());
    final var bound = bindings(admin(), proposal.customer());
    assertEquals(1L, bound.getRevision());
    final OntologyHydratedAssetBinding held = bound.getAssets().getFirst();
    assertEquals(proposal.customers().getId(), held.getAssetId());
    assertEquals(OntologyBindingRole.IDENTITY, held.getRole());
    assertEquals(List.of(List.of("id")), held.getSubjectKey());
    assertEquals(proposal.name().getId(), held.getColumns().getFirst().getPropertyId());
    assertEquals(List.of("name"), held.getColumns().getFirst().getColumnPath());
    final OntologyShape shape = admin().ontologyShapes().get(proposal.named().getId());
    assertEquals(CUSTOMER, shape.getTargetConcept());
    assertEquals(CUSTOMER_NAME, shape.getConstraints().getFirst().getPath());
    assertEquals(1, shape.getConstraints().getFirst().getMinCount());
    assertEquals(OntologyShapeBasis.OBSERVED, applied.getOperations().getLast().getBasis());
  }

  @Test
  void discardingTheDraftCreatesNothing(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns);
    final Proposal proposal = propose(ns, ontology);
    final long revision = workingRevision(ontology);

    final OntologyChangeSet discarded = discard(admin(), proposal.draft());

    assertEquals(OntologyChangeSetState.DISCARDED, discarded.getState());
    assertNothingWasWritten(proposal);
    assertEquals(revision, workingRevision(ontology));
  }

  @Test
  void aDraftBuiltBeforeAnUnrelatedEditIsStillReadAndNarrowedAndIsRefusedAtApply(
      final TestNamespace ns) {
    final Ontology ontology = createOntology(ns);
    final Proposal proposal = propose(ns, ontology);
    declareClass(ontology, "Invoice", INVOICE);

    final List<OntologyChangeOperation> read = read(admin(), proposal.draft()).getOperations();
    final OntologyEditLeaseToken lease = lease(admin(), proposal.draft());
    final OntologyChangeSet narrowed =
        replaceOperations(admin(), proposal.draft(), lease, read.subList(0, 3));

    assertEquals(4, read.size());
    assertEquals(ids(read.subList(0, 3)), ids(narrowed.getOperations()));
    assertRefused(
        PRECONDITION_FAILED,
        "Ontology changed since this draft was created",
        () -> apply(admin(), proposal.draft(), lease));
    assertNothingWasWritten(proposal);
    assertEquals(OntologyChangeSetState.DRAFT, read(admin(), proposal.draft()).getState());
  }

  @Test
  void aBindingIsWrittenWithTheRightsOfTheCallerWhoAppliesAndNotOfTheAuthor(
      final TestNamespace ns) {
    final Ontology ontology = createOntology(ns);
    final Table invoices = table(schema(ns), "invoices", column("id", ColumnDataType.BIGINT));
    try (var fixtures = new RdfAccessFixtures("applyRights" + ns.shortPrefix())) {
      final OpenMetadataClient seesNoTable =
          callerWithout(fixtures, MetadataOperation.VIEW_BASIC, Entity.TABLE, null);
      final OntologyConcept refused = proposedClass(ontology, "Invoice", INVOICE);
      final OntologyChangeSet byAdmin =
          draft(admin(), ns, ontology, creates(refused), binds(bindingOf(INVOICE, invoices)));

      assertRefused(FORBIDDEN, "ViewBasic", () -> apply(seesNoTable, byAdmin));
      assertNotFound(() -> admin().ontologyConcepts().get(refused.getId()));
      assertEquals(List.of(), conceptsBoundTo(admin(), invoices).getLinks());
      assertEquals(OntologyChangeSetState.DRAFT, read(admin(), byAdmin).getState());

      final OntologyConcept written = proposedClass(ontology, "Invoice", INVOICE);
      final OntologyChangeSet byCaller =
          draft(seesNoTable, ns, ontology, creates(written), binds(bindingOf(INVOICE, invoices)));

      assertEquals(OntologyChangeSetState.APPLIED, apply(admin(), byCaller).getState());
      assertEquals(List.of(invoices.getId()), boundTables(written));
    }
  }

  @Test
  void aBindingAppliedByACallerWithoutEditAllOnTheClassIsRefusedAndNothingIsWritten(
      final TestNamespace ns) {
    final Ontology ontology = createOntology(ns);
    final OntologyConcept order = declareClass(ontology, "Order", ORDER);
    final Table orders = orders(schema(ns));
    try (var fixtures = new RdfAccessFixtures("applyClass" + ns.shortPrefix())) {
      final OpenMetadataClient cannotEditClass =
          callerWithout(fixtures, MetadataOperation.EDIT_ALL, Entity.ONTOLOGY_CONCEPT, null);
      final OntologyChangeSet draft = draft(admin(), ns, ontology, binds(bindingOf(ORDER, orders)));
      final long revision = workingRevision(ontology);

      assertRefused(FORBIDDEN, "EditAll", () -> apply(cannotEditClass, draft));

      assertEquals(List.of(), bindings(admin(), order).getAssets());
      assertEquals(revision, workingRevision(ontology));
      assertEquals(OntologyChangeSetState.DRAFT, read(admin(), draft).getState());
      assertEquals(OntologyChangeSetState.APPLIED, apply(admin(), draft).getState());
    }
  }

  @Test
  void aJoinAppliedByACallerWhoMayNotViewItsTargetIsRefusedAndNothingIsWritten(
      final TestNamespace ns) {
    final Ontology ontology = createOntology(ns);
    final OntologyConcept customer = declareClass(ontology, "Customer", CUSTOMER);
    final OntologyConcept order = declareClass(ontology, "Order", ORDER);
    final OntologyProperty placedBy = objectProperty(ontology, "placedBy", order, customer);
    final DatabaseSchema schema = schema(ns);
    final Table customers = table(schema, "customers", column("id", ColumnDataType.BIGINT));
    try (var fixtures = new RdfAccessFixtures("applyJoin" + ns.shortPrefix())) {
      final OpenMetadataClient ownTablesOnly =
          callerWithout(fixtures, MetadataOperation.VIEW_BASIC, Entity.TABLE, "!isOwner()");
      final Table orders =
          ownedTable(
              schema,
              "orders",
              OntologyBindingFixtures.readerReference(ownTablesOnly),
              column("order_id", ColumnDataType.BIGINT),
              column("customer_id", ColumnDataType.BIGINT));
      final OntologyChangeSet draft =
          draft(
              admin(),
              ns,
              ontology,
              binds(
                  bindingOf(ORDER, orders)
                      .withColumns(
                          List.of(
                              boundColumn(placedBy.getIri(), "customer_id")
                                  .withJoin(joinTo(customers, "customer_id", "id"))))));
      final long revision = workingRevision(ontology);

      assertRefused(FORBIDDEN, "ViewBasic", () -> apply(ownTablesOnly, draft));

      assertEquals(List.of(), bindings(admin(), order).getAssets());
      assertEquals(revision, workingRevision(ontology));
      assertEquals(OntologyChangeSetState.DRAFT, read(admin(), draft).getState());
      assertEquals(OntologyChangeSetState.APPLIED, apply(admin(), draft).getState());
    }
  }

  @Test
  void aRowFilterAppliedByACallerWithoutViewSampleDataIsRefusedAsItsCaseExpects(
      final TestNamespace ns) {
    final JsonNode json = caseWrittenThroughAChangeSet();
    final OntologyRowFilter rowFilter = rowFilterOf(json);
    final Ontology ontology = createOntology(ns);
    final OntologyConcept order = declareClass(ontology, "Order", ORDER);
    final Table people =
        table(
            schema(ns),
            "people",
            column(
                rowFilter.getColumn().getFirst(),
                ColumnDataType.fromValue(json.get("columnType").asText())));
    try (var fixtures = new RdfAccessFixtures("applyFilter" + ns.shortPrefix())) {
      final OpenMetadataClient seesNoSample =
          callerWithout(fixtures, MetadataOperation.VIEW_SAMPLE_DATA, Entity.TABLE, null);
      final OntologyChangeSet draft =
          draft(admin(), ns, ontology, binds(bindingOf(ORDER, people).withRowFilter(rowFilter)));

      final OpenMetadataException refusal =
          assertThrows(OpenMetadataException.class, () -> apply(seesNoSample, draft));

      assertEquals(
          json.at("/expectedOutcome/status").asInt(), refusal.getStatusCode(), refusal::getMessage);
      json.at("/expectedOutcome/messageContains")
          .forEach(
              part ->
                  assertTrue(refusal.getMessage().contains(part.asText()), refusal::getMessage));
      assertEquals(List.of(), bindings(admin(), order).getAssets());
      assertEquals(OntologyChangeSetState.APPLIED, apply(admin(), draft).getState());
      assertEquals(rowFilter, bindings(admin(), order).getAssets().getFirst().getRowFilter());
    }
  }

  @Test
  void aRowFilterValueThatDoesNotParseAsTheTypeOfItsColumnIsRefusedAtApply(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns);
    final OntologyConcept order = declareClass(ontology, "Order", ORDER);
    final Table orders = table(schema(ns), "orders", column("qty", ColumnDataType.INT));
    final OntologyChangeSet draft =
        draft(
            admin(),
            ns,
            ontology,
            binds(
                bindingOf(ORDER, orders)
                    .withRowFilter(filter("qty", OntologyRowFilterOperator.EQUALS, "abc"))));

    assertRefused(BAD_REQUEST, NOT_A_WHOLE_NUMBER, () -> apply(admin(), draft));

    assertEquals(List.of(), bindings(admin(), order).getAssets());
    assertEquals(OntologyChangeSetState.DRAFT, read(admin(), draft).getState());
  }

  @Test
  void aJoinThatAnOperationWritesIsStoredAsInferredEvenAfterAPersonConfirmedIt(
      final TestNamespace ns) {
    final Ontology ontology = createOntology(ns);
    final OntologyConcept customer = declareClass(ontology, "Customer", CUSTOMER);
    final OntologyConcept order = declareClass(ontology, "Order", ORDER);
    final DatabaseSchema schema = schema(ns);
    final Table customers = table(schema, "customers", column("id", ColumnDataType.BIGINT));
    final Table orders = orders(schema);
    final OntologyProperty placedBy = objectProperty(ontology, "placedBy", order, customer);
    final OntologyBindingChange joined =
        bindingOf(ORDER, orders)
            .withColumns(
                List.of(
                    boundColumn(placedBy.getIri(), "customer_id")
                        .withJoin(joinTo(customers, "customer_id", "id"))));

    apply(admin(), draft(admin(), ns, ontology, binds(joined)));

    assertEquals(customers.getId(), storedJoin(order).getTargetAssetId());
    assertEquals(OntologyJoinStatus.INFERRED, storedJoin(order).getStatus());
    final OntologyColumnBinding confirmed =
        column(placedBy, "customer_id")
            .withJoin(join(customers, OntologyJoinStatus.CONFIRMED, "customer_id", "id"));
    put(admin(), order, binding(orders).withColumns(List.of(confirmed)), 1L);
    assertEquals(OntologyJoinStatus.CONFIRMED, storedJoin(order).getStatus());

    apply(admin(), draft(admin(), ns, ontology, binds(joined).withBaseVersion(2.0)));

    assertEquals(OntologyJoinStatus.INFERRED, storedJoin(order).getStatus());
    assertEquals(3L, bindings(admin(), order).getRevision());
  }

  @Test
  void aJoinOnAForeignKeyTheTableDeclaresIsStoredAsConfirmed(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns);
    final OntologyConcept customer = declareClass(ontology, "Customer", CUSTOMER);
    final OntologyConcept order = declareClass(ontology, "Order", ORDER);
    final DatabaseSchema schema = schema(ns);
    final Table customers = table(schema, "customers", column("id", ColumnDataType.BIGINT));
    final Table orders = ordersDeclaring(schema, customers, List.of("customer_id"), List.of("id"));
    final OntologyProperty placedBy = objectProperty(ontology, "placedBy", order, customer);

    apply(admin(), draft(admin(), ns, ontology, binds(placedByJoin(orders, placedBy, customers))));

    assertEquals(OntologyJoinStatus.CONFIRMED, storedJoin(order).getStatus());
  }

  @Test
  void aJoinOnOtherColumnsThanTheDeclaredForeignKeyStaysInferred(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns);
    final OntologyConcept customer = declareClass(ontology, "Customer", CUSTOMER);
    final OntologyConcept order = declareClass(ontology, "Order", ORDER);
    final DatabaseSchema schema = schema(ns);
    final Table customers =
        table(
            schema,
            "customers",
            column("id", ColumnDataType.BIGINT),
            column("order_ref", ColumnDataType.BIGINT));
    final Table orders = ordersDeclaring(schema, customers, List.of("customer_id"), List.of("id"));
    final OntologyProperty placedBy = objectProperty(ontology, "placedBy", order, customer);
    final OntologyBindingChange other =
        bindingOf(ORDER, orders)
            .withColumns(
                List.of(
                    boundColumn(placedBy.getIri(), "order_id")
                        .withJoin(joinTo(customers, "order_id", "order_ref"))));

    apply(admin(), draft(admin(), ns, ontology, binds(other)));

    assertEquals(OntologyJoinStatus.INFERRED, storedJoin(order).getStatus());
  }

  @Test
  void aJoinOnACompositeForeignKeyInAnotherColumnOrderIsStoredAsConfirmed(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns);
    final OntologyConcept customer = declareClass(ontology, "Customer", CUSTOMER);
    final OntologyConcept order = declareClass(ontology, "Order", ORDER);
    final DatabaseSchema schema = schema(ns);
    final Table customers =
        table(
            schema,
            "customers",
            column("tenant", ColumnDataType.BIGINT),
            column("id", ColumnDataType.BIGINT));
    final Table orders =
        ordersDeclaring(
            schema, customers, List.of("order_id", "customer_id"), List.of("tenant", "id"));
    final OntologyProperty placedBy = objectProperty(ontology, "placedBy", order, customer);
    final OntologyJoinChange reordered =
        new OntologyJoinChange()
            .withTargetAssetId(customers.getId())
            .withOn(
                List.of(
                    new OntologyJoinColumnPair()
                        .withChild(List.of("customer_id"))
                        .withParent(List.of("id")),
                    new OntologyJoinColumnPair()
                        .withChild(List.of("order_id"))
                        .withParent(List.of("tenant"))));
    final OntologyBindingChange composite =
        bindingOf(ORDER, orders)
            .withColumns(
                List.of(boundColumn(placedBy.getIri(), "customer_id").withJoin(reordered)));

    apply(admin(), draft(admin(), ns, ontology, binds(composite)));

    assertEquals(OntologyJoinStatus.CONFIRMED, storedJoin(order).getStatus());
  }

  @Test
  void aBindingOperationBuiltAgainstAnEarlierBindingRevisionIsRefusedAndAppliesOnceRebuilt(
      final TestNamespace ns) {
    final Ontology ontology = createOntology(ns);
    final OntologyConcept order = declareClass(ontology, "Order", ORDER);
    final Table orders = orders(schema(ns));
    put(admin(), order, binding(orders), 0L);
    final OntologyChangeOperation keyed =
        binds(keyed(orders, OntologyBindingRole.IDENTITY)).withBaseVersion(1.0);
    final OntologyChangeSet draft = draft(admin(), ns, ontology, keyed);
    put(admin(), order, binding(orders, OntologyBindingRole.CONTRIBUTING, "order_id"), 1L);

    assertRefused(
        PRECONDITION_FAILED,
        "The binding of class urn:Order to table "
            + orders.getId()
            + " changed since operation '"
            + keyed.getId()
            + "' was built: the operation carries binding revision 1 and the class is at binding"
            + " revision 2",
        () -> apply(admin(), draft));
    assertEquals(
        OntologyBindingRole.CONTRIBUTING,
        bindings(admin(), order).getAssets().getFirst().getRole());
    assertEquals(OntologyChangeSetState.DRAFT, read(admin(), draft).getState());

    final OntologyEditLeaseToken lease = lease(admin(), draft);
    replaceOperations(admin(), draft, lease, List.of(keyed.withBaseVersion(2.0)));

    assertEquals(OntologyChangeSetState.APPLIED, apply(admin(), draft, lease).getState());
    assertEquals(3L, bindings(admin(), order).getRevision());
    assertEquals(
        OntologyBindingRole.IDENTITY, bindings(admin(), order).getAssets().getFirst().getRole());
  }

  @Test
  void aBindingOperationBuiltWhenItsTableWasNotBoundIsRefusedOnceTheTableIsBound(
      final TestNamespace ns) {
    final Ontology ontology = createOntology(ns);
    final OntologyConcept order = declareClass(ontology, "Order", ORDER);
    final Table orders = orders(schema(ns));
    final OntologyChangeOperation keyed = binds(keyed(orders, OntologyBindingRole.IDENTITY));
    final OntologyChangeSet draft = draft(admin(), ns, ontology, keyed);
    put(admin(), order, binding(orders), 0L);

    assertRefused(
        PRECONDITION_FAILED,
        "The binding of class urn:Order to table "
            + orders.getId()
            + " changed since operation '"
            + keyed.getId()
            + "' was built: the operation carries no binding revision and the class is at binding"
            + " revision 1",
        () -> apply(admin(), draft));
    assertEquals(1L, bindings(admin(), order).getRevision());
  }

  @Test
  void aDraftChangesTwoBindingsOfOneClassThatItReadAtOneRevision(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns);
    final OntologyConcept order = declareClass(ontology, "Order", ORDER);
    final DatabaseSchema schema = schema(ns);
    final Table orders = orders(schema);
    final Table archive =
        table(schema, "orders_archive", column("order_id", ColumnDataType.BIGINT));
    put(admin(), order, binding(orders), 0L);
    put(admin(), order, binding(archive), 1L);

    final OntologyChangeSet applied =
        apply(
            admin(),
            draft(
                admin(),
                ns,
                ontology,
                binds(keyed(orders, OntologyBindingRole.IDENTITY)).withBaseVersion(2.0),
                binds(keyed(archive, OntologyBindingRole.CONTRIBUTING)).withBaseVersion(2.0)));

    assertEquals(OntologyChangeSetState.APPLIED, applied.getState());
    final var bound = bindings(admin(), order);
    assertEquals(4L, bound.getRevision());
    assertEquals(OntologyBindingRole.IDENTITY, roleOf(bound.getAssets(), orders));
    assertEquals(OntologyBindingRole.CONTRIBUTING, roleOf(bound.getAssets(), archive));
  }

  @Test
  void aSaveRefusesABindingOrAShapeThatNamesWhatDoesNotExist(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns);
    declareClass(ontology, "Order", ORDER);
    final Table orders = orders(schema(ns));
    final UUID noTable = UUID.randomUUID();

    assertRefused(
        BAD_REQUEST,
        "names the table " + noTable + ", which does not exist",
        () ->
            draft(
                admin(),
                ns,
                ontology,
                binds(new OntologyBindingChange().withClassIri(ORDER).withTableId(noTable))));
    assertRefused(
        BAD_REQUEST,
        "names the column missing, which table " + orders.getId() + " does not have",
        () ->
            draft(
                admin(),
                ns,
                ontology,
                binds(
                    bindingOf(ORDER, orders)
                        .withRole(OntologyBindingRole.IDENTITY)
                        .withSubjectKey(List.of(List.of("missing"))))));
    assertRefused(
        BAD_REQUEST,
        "needs the class urn:Invoice, which the ontology does not declare and no earlier"
            + " operation creates",
        () ->
            draft(
                admin(),
                ns,
                ontology,
                binds(bindingOf(INVOICE, orders)),
                creates(proposedClass(ontology, "Invoice", INVOICE))));

    final OntologyChangeSet draft = draft(admin(), ns, ontology, binds(bindingOf(ORDER, orders)));
    final OntologyShape paid = proposedShape(ontology, "PaidInvoice", INVOICE, CUSTOMER_NAME);
    assertRefused(
        BAD_REQUEST,
        "needs the class urn:Invoice, which the ontology does not declare and no earlier"
            + " operation creates",
        () -> replaceOperations(admin(), draft, lease(admin(), draft), List.of(creates(paid))));
    assertEquals(1, read(admin(), draft).getOperations().size());
  }

  /** A draft that proposes a class with the property, the table and the shape that belong to it. */
  private record Proposal(
      Table customers,
      OntologyConcept customer,
      OntologyProperty name,
      OntologyShape named,
      OntologyChangeSet draft) {}

  private static Proposal propose(final TestNamespace ns, final Ontology ontology) {
    final Table customers =
        table(
            schema(ns),
            "customers",
            column("id", ColumnDataType.BIGINT),
            column("name", ColumnDataType.VARCHAR));
    final OntologyConcept customer = proposedClass(ontology, "Customer", CUSTOMER);
    final OntologyProperty name =
        proposedDataProperty(ontology, "customerName", CUSTOMER_NAME, CUSTOMER);
    final OntologyShape named = proposedShape(ontology, "NamedCustomer", CUSTOMER, CUSTOMER_NAME);
    final OntologyBindingChange held =
        bindingOf(CUSTOMER, customers)
            .withRole(OntologyBindingRole.IDENTITY)
            .withSubjectKey(List.of(List.of("id")))
            .withColumns(List.of(boundColumn(CUSTOMER_NAME, "name")));
    final OntologyChangeSet draft =
        draft(
            admin(),
            ns,
            ontology,
            creates(customer),
            creates(name),
            binds(held).withRequiresConceptIris(List.of(CUSTOMER)),
            creates(named)
                .withBasis(OntologyShapeBasis.OBSERVED)
                .withRequiresConceptIris(List.of(CUSTOMER)));
    return new Proposal(customers, customer, name, named, draft);
  }

  private static void assertNothingWasWritten(final Proposal proposal) {
    assertNotFound(() -> admin().ontologyConcepts().get(proposal.customer().getId()));
    assertNotFound(() -> admin().ontologyProperties().get(proposal.name().getId()));
    assertNotFound(() -> admin().ontologyShapes().get(proposal.named().getId()));
    assertEquals(List.of(), conceptsBoundTo(admin(), proposal.customers()).getLinks());
  }

  private static Table orders(final DatabaseSchema schema) {
    return table(
        schema,
        "orders",
        column("order_id", ColumnDataType.BIGINT),
        column("customer_id", ColumnDataType.BIGINT));
  }

  /** The orders table, declaring a foreign key from {@code columns} onto {@code referred}. */
  private static Table ordersDeclaring(
      final DatabaseSchema schema,
      final Table target,
      final List<String> columns,
      final List<String> referred) {
    return admin()
        .tables()
        .create(
            new CreateTable()
                .withName("orders")
                .withDatabaseSchema(schema.getFullyQualifiedName())
                .withColumns(
                    List.of(
                        column("order_id", ColumnDataType.BIGINT),
                        column("customer_id", ColumnDataType.BIGINT)))
                .withTableConstraints(
                    List.of(
                        new TableConstraint()
                            .withConstraintType(TableConstraint.ConstraintType.FOREIGN_KEY)
                            .withColumns(columns)
                            .withReferredColumns(
                                referred.stream()
                                    .map(name -> target.getFullyQualifiedName() + "." + name)
                                    .toList()))));
  }

  private static OntologyBindingChange placedByJoin(
      final Table orders, final OntologyProperty placedBy, final Table customers) {
    return bindingOf(ORDER, orders)
        .withColumns(
            List.of(
                boundColumn(placedBy.getIri(), "customer_id")
                    .withJoin(joinTo(customers, "customer_id", "id"))));
  }

  /** A binding of {@code table} to the order class, keyed by the order id. */
  private static OntologyBindingChange keyed(final Table table, final OntologyBindingRole role) {
    return bindingOf(ORDER, table).withRole(role).withSubjectKey(List.of(List.of("order_id")));
  }

  private static List<UUID> ids(final List<OntologyChangeOperation> operations) {
    return operations.stream().map(OntologyChangeOperation::getId).toList();
  }

  private static OntologyBindingRole roleOf(
      final List<OntologyHydratedAssetBinding> assets, final Table table) {
    return assets.stream()
        .filter(asset -> table.getId().equals(asset.getAssetId()))
        .findFirst()
        .orElseThrow()
        .getRole();
  }

  private static List<UUID> boundTables(final OntologyConcept concept) {
    return bindings(admin(), concept).getAssets().stream()
        .map(OntologyHydratedAssetBinding::getAssetId)
        .toList();
  }

  /** The join of the one column the order class binds. */
  private static OntologyColumnJoin storedJoin(final OntologyConcept order) {
    return bindings(admin(), order).getAssets().getFirst().getColumns().getFirst().getJoin();
  }

  /** The one case of the file whose row filter is written by applying a change set. */
  private static JsonNode caseWrittenThroughAChangeSet() {
    final List<JsonNode> cases =
        OntologySqlValueCases.withOutcome("refusedAtSave").stream()
            .filter(json -> "changeSet".equals(json.at("/input/via").asText()))
            .toList();
    assertEquals(List.of("PRB-005"), cases.stream().map(json -> json.get("id").asText()).toList());
    assertEquals(FORBIDDEN, cases.getFirst().at("/expectedOutcome/status").asInt());
    assertEquals(
        "ViewSampleData", cases.getFirst().at("/expectedOutcome/messageContains/0").asText());
    return cases.getFirst();
  }

  /** The row filter a case carries beside the path that writes it. */
  private static OntologyRowFilter rowFilterOf(final JsonNode json) {
    final ObjectNode input = json.get("input").deepCopy();
    input.remove("via");
    return JsonUtils.getObjectMapper().convertValue(input, OntologyRowFilter.class);
  }
}
