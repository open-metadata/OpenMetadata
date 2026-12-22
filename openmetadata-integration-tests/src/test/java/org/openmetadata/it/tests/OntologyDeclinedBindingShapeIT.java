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
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.openmetadata.it.tests.OntologyDraftFixtures.bindingOf;
import static org.openmetadata.it.tests.OntologyDraftFixtures.binds;
import static org.openmetadata.it.tests.OntologyDraftFixtures.boundColumn;
import static org.openmetadata.it.tests.OntologyDraftFixtures.creates;
import static org.openmetadata.it.tests.OntologyDraftFixtures.draft;
import static org.openmetadata.it.tests.OntologyDraftFixtures.proposedDataProperty;
import static org.openmetadata.it.tests.OntologyDraftFixtures.proposedShape;
import static org.openmetadata.it.tests.OntologyMappingFixtures.ORDER;
import static org.openmetadata.it.tests.OntologyMappingFixtures.admin;
import static org.openmetadata.it.tests.OntologyMappingFixtures.column;
import static org.openmetadata.it.tests.OntologyMappingFixtures.schema;
import static org.openmetadata.it.tests.OntologyMappingFixtures.table;

import java.net.URI;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.DeclineOntologyDefinitions;
import org.openmetadata.schema.api.data.MatchOntologyDeclinedDefinitions;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyChangeSet;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.OntologyBindingChange;
import org.openmetadata.schema.type.OntologyBindingRole;
import org.openmetadata.schema.type.OntologyChangeOperation;
import org.openmetadata.schema.type.OntologyChangeOperationType;
import org.openmetadata.schema.type.OntologyDeclinedDefinition;
import org.openmetadata.schema.type.OntologyDeclinedDefinitionMatch;
import org.openmetadata.schema.type.OntologyDeclinedDefinitionPage;
import org.openmetadata.schema.type.OntologyRowFilter;
import org.openmetadata.schema.type.OntologyRowFilterOperator;

/**
 * Declining a table binding and a shape of a draft, and matching later drafts against them. The
 * same binding and shape under fresh ids match, and one that changed does not.
 */
@Execution(ExecutionMode.SAME_THREAD)
@ExtendWith(TestNamespaceExtension.class)
public class OntologyDeclinedBindingShapeIT extends BaseOntologyApprovalIT {
  private static final URI TOTAL = URI.create("urn:total");

  @Test
  void aDeclinedBindingAndShapeMatchUnderFreshIdsAndAChangedOneDoesNot(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns);
    declareClass(ontology, "Order", ORDER);
    final DatabaseSchema schema = schema(ns);
    final Table orders = orders(schema, "orders");
    final Table archive = orders(schema, "orders_archive");
    final OntologyChangeOperation binding = binds(keyed(orders, "order_id"));
    final OntologyChangeOperation shape = shape(ontology, 1);
    final OntologyChangeSet proposal = proposal(ns, ontology, binding, shape);

    final OntologyDeclinedDefinitionPage declined =
        admin()
            .ontologyDeclinedDefinitions()
            .decline(ontology.getId(), decline(proposal, binding, shape));

    assertEquals(
        List.of(
            OntologyChangeOperationType.UPSERT_BINDING, OntologyChangeOperationType.UPSERT_SHAPE),
        declined.getRecords().stream().map(OntologyDeclinedDefinition::getOperationType).toList());
    assertEquals(
        List.of(ORDER, ORDER),
        declined.getRecords().stream().map(OntologyDeclinedDefinition::getIri).toList());
    final List<OntologyDeclinedDefinitionMatch> matches =
        match(
                ontology,
                binds(keyed(orders, "order_id")),
                shape(ontology, 1),
                binds(keyed(archive, "order_id")),
                binds(keyed(orders, "customer_id")),
                shape(ontology, 2),
                binds(
                    keyed(orders, "order_id").withColumns(List.of(boundColumn(TOTAL, "order_id")))),
                binds(keyed(orders, "order_id").withRole(OntologyBindingRole.CONTRIBUTING)),
                binds(keyed(orders, "order_id").withRowFilter(statusFilter())))
            .getMatches();
    assertEquals(
        List.of(true, true, false, false, false, true, false, false),
        matches.stream().map(OntologyDeclinedDefinitionMatch::getDeclined).toList());
    assertEquals(binding.getId(), matches.get(0).getRecord().getOperationId());
    assertEquals(shape.getId(), matches.get(1).getRecord().getOperationId());
    assertNotEquals(matches.get(0).getPayloadDigest(), matches.get(2).getPayloadDigest());
    assertNull(matches.get(4).getRecord());
  }

  @Test
  void decliningABindingTwiceKeepsOneRecord(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns);
    declareClass(ontology, "Order", ORDER);
    final Table orders = orders(schema(ns), "orders");
    final OntologyChangeOperation binding = binds(keyed(orders, "order_id"));
    final OntologyChangeSet proposal = proposal(ns, ontology, binding);

    admin().ontologyDeclinedDefinitions().decline(ontology.getId(), decline(proposal, binding));
    admin().ontologyDeclinedDefinitions().decline(ontology.getId(), decline(proposal, binding));

    assertEquals(
        1,
        admin()
            .ontologyDeclinedDefinitions()
            .list(ontology.getId(), null, null)
            .getRecords()
            .size());
  }

  private static OntologyChangeSet proposal(
      final TestNamespace ns, final Ontology ontology, final OntologyChangeOperation... held) {
    final var total = proposedDataProperty(ontology, "total", TOTAL, ORDER);
    final OntologyChangeOperation[] operations = new OntologyChangeOperation[held.length + 1];
    operations[0] = creates(total);
    System.arraycopy(held, 0, operations, 1, held.length);
    return draft(admin(), ns, ontology, operations);
  }

  private static OntologyChangeOperation shape(final Ontology ontology, final int minCount) {
    final var shape = proposedShape(ontology, "orderShape", ORDER, TOTAL);
    shape.getConstraints().getFirst().setMinCount(minCount);
    return creates(shape);
  }

  private static OntologyRowFilter statusFilter() {
    return new OntologyRowFilter()
        .withColumn(List.of("customer_id"))
        .withOperator(OntologyRowFilterOperator.IS_NOT_NULL);
  }

  private static OntologyBindingChange keyed(final Table table, final String key) {
    return bindingOf(ORDER, table)
        .withRole(OntologyBindingRole.IDENTITY)
        .withSubjectKey(List.of(List.of(key)));
  }

  private static Table orders(final DatabaseSchema schema, final String name) {
    return table(
        schema,
        name,
        column("order_id", ColumnDataType.BIGINT),
        column("customer_id", ColumnDataType.BIGINT));
  }

  private static DeclineOntologyDefinitions decline(
      final OntologyChangeSet draft, final OntologyChangeOperation... operations) {
    final LinkedHashSet<UUID> ids = new LinkedHashSet<>();
    for (final OntologyChangeOperation operation : operations) {
      ids.add(operation.getId());
    }
    return new DeclineOntologyDefinitions()
        .withChangeSetId(draft.getId())
        .withOperationIds(ids)
        .withReason("wrong table");
  }

  private static org.openmetadata.schema.type.OntologyDeclinedDefinitionMatches match(
      final Ontology ontology, final OntologyChangeOperation... candidates) {
    return admin()
        .ontologyDeclinedDefinitions()
        .match(
            ontology.getId(),
            new MatchOntologyDeclinedDefinitions().withCandidates(List.of(candidates)));
  }
}
