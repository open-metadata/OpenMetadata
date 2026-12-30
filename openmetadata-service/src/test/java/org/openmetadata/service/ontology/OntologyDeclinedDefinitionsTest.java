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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import jakarta.ws.rs.BadRequestException;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.OntologyChangeSet;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.OntologyChangeOperation;
import org.openmetadata.schema.type.OntologyChangeOperationType;
import org.openmetadata.schema.type.OntologyDeclinedDefinition;
import org.openmetadata.schema.type.OntologyDeclinedDefinitionMatch;
import org.openmetadata.schema.type.OntologyDeclinedDefinitionPage;
import org.openmetadata.service.jdbi3.OntologyDeclinedDefinitionDAO;
import org.openmetadata.service.jdbi3.OntologyDeclinedDefinitionDAO.StoredDeclinedDefinition;

class OntologyDeclinedDefinitionsTest {
  private static final UUID ONTOLOGY = UUID.fromString("00000000-0000-0000-0000-0000000000b1");
  private static final EntityReference ONTOLOGY_REFERENCE =
      new EntityReference().withId(ONTOLOGY).withType("ontology");

  private final InMemoryRecords records = new InMemoryRecords();
  private final OntologyDeclinedDefinitions declined =
      new OntologyDeclinedDefinitions(
          records, Clock.fixed(Instant.ofEpochMilli(1_763_800_000_000L), ZoneOffset.UTC));

  @Test
  void decliningTwoOperationsWritesTwoRecordsAndDecliningThemAgainWritesNone() {
    final OntologyChangeOperation order = concept("Order", "An order");
    final OntologyChangeOperation customer = concept("Customer", "A customer");
    final OntologyChangeSet draft = draft(order, customer);

    final OntologyDeclinedDefinitionPage first =
        declined.decline(draft, List.of(order.getId(), customer.getId()), "not wanted", "ana");
    final OntologyDeclinedDefinitionPage again =
        declined.decline(draft, List.of(order.getId(), customer.getId()), "other reason", "bo");

    assertEquals(2, records.rows.size());
    assertEquals(first.getRecords(), again.getRecords());
    assertEquals(
        List.of("ana", "ana"),
        again.getRecords().stream().map(OntologyDeclinedDefinition::getDeclinedBy).toList());
    assertEquals(
        List.of("not wanted", "not wanted"),
        again.getRecords().stream().map(OntologyDeclinedDefinition::getReason).toList());
    assertEquals(draft.getId(), first.getRecords().getFirst().getChangeSetId());
    assertEquals(order.getId(), first.getRecords().getFirst().getOperationId());
    assertEquals(1_763_800_000_000L, first.getRecords().getFirst().getDeclinedAt());
  }

  @Test
  void aNewDraftOfTheSameDefinitionsWithFreshIdsMatchesAndAChangedDefinitionDoesNot() {
    final OntologyChangeOperation order = concept("Order", "An order");
    final OntologyChangeOperation customer = concept("Customer", "A customer");
    declined.decline(draft(order, customer), List.of(order.getId(), customer.getId()), null, "ana");

    final OntologyChangeOperation freshOrder = concept("Order", "An order");
    final OntologyChangeOperation changedCustomer = concept("Customer", "A buyer");
    final List<OntologyDeclinedDefinitionMatch> matches =
        declined.match(ONTOLOGY, List.of(freshOrder, changedCustomer)).getMatches();

    assertEquals(
        List.of(freshOrder.getId(), changedCustomer.getId()),
        matches.stream().map(OntologyDeclinedDefinitionMatch::getOperationId).toList());
    assertTrue(matches.get(0).getDeclined());
    assertEquals(order.getId(), matches.get(0).getRecord().getOperationId());
    assertFalse(matches.get(1).getDeclined());
    assertNull(matches.get(1).getRecord());
    assertEquals(
        OntologyDefinitionDigest.of(changedCustomer.getConcept()),
        matches.get(1).getPayloadDigest());
  }

  @Test
  void aDeclinedDefinitionDoesNotMatchInAnotherOntology() {
    final OntologyChangeOperation order = concept("Order", "An order");
    declined.decline(draft(order), List.of(order.getId()), null, "ana");

    final UUID other = UUID.fromString("00000000-0000-0000-0000-0000000000b2");

    assertFalse(declined.match(other, List.of(order)).getMatches().getFirst().getDeclined());
  }

  @Test
  void anOperationWithoutADefinitionIsNeverDeclined() {
    final OntologyChangeOperation delete =
        new OntologyChangeOperation()
            .withId(UUID.randomUUID())
            .withOperationType(OntologyChangeOperationType.DELETE_CONCEPT)
            .withTargetId(UUID.randomUUID());

    final OntologyDeclinedDefinitionMatch match =
        declined.match(ONTOLOGY, List.of(delete)).getMatches().getFirst();
    assertFalse(match.getDeclined());
    assertNull(match.getPayloadDigest());
    assertThrows(
        BadRequestException.class,
        () -> declined.decline(draft(delete), List.of(delete.getId()), null, "ana"));
  }

  @Test
  void refusesAnOperationThatIsNotInTheChangeSet() {
    final OntologyChangeOperation order = concept("Order", "An order");
    final UUID stranger = UUID.randomUUID();

    final BadRequestException refusal =
        assertThrows(
            BadRequestException.class,
            () -> declined.decline(draft(order), List.of(order.getId(), stranger), null, "ana"));

    assertTrue(refusal.getMessage().startsWith("Operation '" + stranger + "' is not part of"));
    assertTrue(records.rows.isEmpty(), "a refused request records nothing");
  }

  @Test
  void listsInTheOrderDecidedAndPagesWithACursor() {
    final List<OntologyChangeOperation> operations = new ArrayList<>();
    for (int index = 0; index < 5; index++) {
      operations.add(concept("Class" + index, "Class " + index));
    }
    final OntologyChangeSet draft = draft(operations.toArray(OntologyChangeOperation[]::new));
    declined.decline(
        draft, operations.stream().map(OntologyChangeOperation::getId).toList(), null, "ana");

    final OntologyDeclinedDefinitionPage first = declined.list(ONTOLOGY, 2, null);
    final OntologyDeclinedDefinitionPage second = declined.list(ONTOLOGY, 2, first.getAfter());
    final OntologyDeclinedDefinitionPage third = declined.list(ONTOLOGY, 2, second.getAfter());

    assertEquals(
        List.of(2, 2, 1),
        List.of(first.getRecords().size(), second.getRecords().size(), third.getRecords().size()));
    assertNull(third.getAfter());
    assertEquals(
        5,
        java.util.stream.Stream.of(first, second, third)
            .flatMap(page -> page.getRecords().stream())
            .map(OntologyDeclinedDefinition::getOperationId)
            .distinct()
            .count());
    assertThrows(BadRequestException.class, () -> declined.list(ONTOLOGY, 2, "not-a-cursor"));
  }

  private static OntologyChangeSet draft(final OntologyChangeOperation... operations) {
    return new OntologyChangeSet()
        .withId(UUID.randomUUID())
        .withOntology(ONTOLOGY_REFERENCE)
        .withOperations(List.of(operations));
  }

  private static OntologyChangeOperation concept(final String name, final String description) {
    return new OntologyChangeOperation()
        .withId(UUID.randomUUID())
        .withOperationType(OntologyChangeOperationType.UPSERT_CONCEPT)
        .withConcept(
            new OntologyConcept()
                .withId(UUID.randomUUID())
                .withName(name)
                .withDescription(description)
                .withOntology(ONTOLOGY_REFERENCE)
                .withIri(URI.create("https://example.org/sales/" + name)));
  }

  /** Keeps rows as the database would, with its key and its list order. */
  private static final class InMemoryRecords implements OntologyDeclinedDefinitionDAO {
    private final List<StoredDeclinedDefinition> rows = new ArrayList<>();

    @Override
    public void insertIfAbsent(final StoredDeclinedDefinition row) {
      if (rows.stream().noneMatch(stored -> key(stored).equals(key(row)))) {
        rows.add(row);
      }
    }

    @Override
    public void deleteByOntology(final String ontologyId) {
      rows.removeIf(row -> row.ontologyId().equals(ontologyId));
    }

    @Override
    public List<OntologyDeclinedDefinition> findByIriHashes(
        final String ontologyId, final List<String> iriHashes) {
      return rows.stream()
          .filter(row -> row.ontologyId().equals(ontologyId) && iriHashes.contains(row.iriHash()))
          .map(InMemoryRecords::toRecord)
          .toList();
    }

    @Override
    public List<OntologyDeclinedDefinition> listAfter(
        final String ontologyId,
        final boolean hasAfter,
        final long afterAt,
        final String afterType,
        final String afterIriHash,
        final String afterDigest,
        final int limit) {
      final String after =
          "%020d|%s|%s|%s".formatted(afterAt, afterType, afterIriHash, afterDigest);
      return rows.stream()
          .filter(row -> row.ontologyId().equals(ontologyId))
          .sorted(Comparator.comparing(InMemoryRecords::order))
          .filter(row -> !hasAfter || order(row).compareTo(after) > 0)
          .limit(limit)
          .map(InMemoryRecords::toRecord)
          .collect(Collectors.toList());
    }

    private static String order(final StoredDeclinedDefinition row) {
      return "%020d|%s|%s|%s"
          .formatted(row.declinedAt(), row.operationType(), row.iriHash(), row.payloadDigest());
    }

    private static String key(final StoredDeclinedDefinition row) {
      return row.ontologyId() + row.operationType() + row.iriHash() + row.payloadDigest();
    }

    private static OntologyDeclinedDefinition toRecord(final StoredDeclinedDefinition row) {
      return new OntologyDeclinedDefinition()
          .withOntologyId(UUID.fromString(row.ontologyId()))
          .withOperationType(OntologyChangeOperationType.fromValue(row.operationType()))
          .withIri(URI.create(row.iri()))
          .withPayloadDigest(row.payloadDigest())
          .withDeclinedBy(row.declinedBy())
          .withDeclinedAt(row.declinedAt())
          .withReason(row.reason())
          .withChangeSetId(UUID.fromString(row.changeSetId()))
          .withOperationId(UUID.fromString(row.operationId()));
    }
  }
}
