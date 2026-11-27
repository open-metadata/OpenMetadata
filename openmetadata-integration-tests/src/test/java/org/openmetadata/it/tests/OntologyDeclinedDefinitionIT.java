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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.util.OssTestServer;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.AcquireOntologyEditLock;
import org.openmetadata.schema.api.data.ApplyOntologyChangeSet;
import org.openmetadata.schema.api.data.CreateOntologyChangeSet;
import org.openmetadata.schema.api.data.DeclineOntologyDefinitions;
import org.openmetadata.schema.api.data.MatchOntologyDeclinedDefinitions;
import org.openmetadata.schema.api.data.OntologyChangeSetCommand;
import org.openmetadata.schema.api.data.UpdateOntologyChangeSet;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyChangeSet;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.type.OntologyChangeOperation;
import org.openmetadata.schema.type.OntologyChangeOperationState;
import org.openmetadata.schema.type.OntologyChangeOperationType;
import org.openmetadata.schema.type.OntologyChangeSetState;
import org.openmetadata.schema.type.OntologyConceptType;
import org.openmetadata.schema.type.OntologyDeclinedDefinition;
import org.openmetadata.schema.type.OntologyDeclinedDefinitionMatches;
import org.openmetadata.schema.type.OntologyDeclinedDefinitionPage;
import org.openmetadata.schema.type.OntologyEditLeaseToken;
import org.openmetadata.schema.type.OntologyEditLock;
import org.openmetadata.schema.type.OntologyPropertyKind;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;

/**
 * Declining the definitions of a draft, matching a later draft against them, and refusing to narrow
 * a draft to operations that need a class only a removed operation creates.
 */
@Execution(ExecutionMode.SAME_THREAD)
@ExtendWith(TestNamespaceExtension.class)
public class OntologyDeclinedDefinitionIT extends BaseOntologyApprovalIT {
  private static final URI STRING = URI.create("http://www.w3.org/2001/XMLSchema#string");

  @Test
  void decliningTwoOperationsOfADiscardedDraftWritesTwoRecordsAndDecliningAgainChangesNothing(
      final TestNamespace ns) {
    final OpenMetadataClient client = SdkClients.adminClient();
    final Ontology ontology = createOntology(ns, "declined");
    final OntologyChangeOperation order = concept(ontology, "Order", "A purchase");
    final OntologyChangeOperation customer = concept(ontology, "Customer", "A buyer");
    final OntologyChangeSet draft = draft(ns, ontology, List.of(order, customer));
    client
        .ontologyChangeSets()
        .discard(draft.getId(), new OntologyChangeSetCommand().withLease(lease(draft)));

    final OntologyDeclinedDefinitionPage first =
        client
            .ontologyDeclinedDefinitions()
            .decline(
                ontology.getId(), decline(draft, "out of scope", order.getId(), customer.getId()));
    final OntologyDeclinedDefinitionPage again =
        client
            .ontologyDeclinedDefinitions()
            .decline(
                ontology.getId(),
                decline(draft, "a different reason", order.getId(), customer.getId()));

    assertEquals(2, first.getRecords().size());
    assertEquals(first.getRecords(), again.getRecords());
    final OntologyDeclinedDefinition orderRecord = first.getRecords().getFirst();
    assertEquals(ontology.getId(), orderRecord.getOntologyId());
    assertEquals(OntologyChangeOperationType.UPSERT_CONCEPT, orderRecord.getOperationType());
    assertEquals(order.getConcept().getIri(), orderRecord.getIri());
    assertEquals(64, orderRecord.getPayloadDigest().length());
    assertEquals("out of scope", orderRecord.getReason());
    assertEquals(draft.getId(), orderRecord.getChangeSetId());
    assertEquals(order.getId(), orderRecord.getOperationId());
    assertFalse(orderRecord.getDeclinedBy().isBlank());
    final OntologyDeclinedDefinitionPage listed =
        client.ontologyDeclinedDefinitions().list(ontology.getId(), null, null);
    assertEquals(2, listed.getRecords().size());
    assertEquals(null, listed.getAfter());
  }

  @Test
  void listsInPagesWithACursor(final TestNamespace ns) {
    final OpenMetadataClient client = SdkClients.adminClient();
    final Ontology ontology = createOntology(ns, "paged");
    final List<OntologyChangeOperation> operations =
        List.of(
            concept(ontology, "A", "a"), concept(ontology, "B", "b"), concept(ontology, "C", "c"));
    final OntologyChangeSet draft = draft(ns, ontology, operations);
    client
        .ontologyDeclinedDefinitions()
        .decline(
            ontology.getId(),
            decline(
                draft,
                null,
                operations.stream().map(OntologyChangeOperation::getId).toArray(UUID[]::new)));

    final OntologyDeclinedDefinitionPage first =
        client.ontologyDeclinedDefinitions().list(ontology.getId(), 2, null);
    final OntologyDeclinedDefinitionPage second =
        client.ontologyDeclinedDefinitions().list(ontology.getId(), 2, first.getAfter());

    assertEquals(2, first.getRecords().size());
    assertEquals(1, second.getRecords().size());
    assertEquals(null, second.getAfter());
    assertEquals(
        3,
        java.util.stream.Stream.concat(first.getRecords().stream(), second.getRecords().stream())
            .map(OntologyDeclinedDefinition::getOperationId)
            .distinct()
            .count());
  }

  @Test
  void aNewDraftBuiltFromTheSameDefinitionsWithFreshIdsMatchesBoth(final TestNamespace ns) {
    final OpenMetadataClient client = SdkClients.adminClient();
    final Ontology ontology = createOntology(ns, "rematched");
    final OntologyChangeOperation order = concept(ontology, "Order", "A purchase");
    final OntologyChangeOperation customer = concept(ontology, "Customer", "A buyer");
    final OntologyChangeSet first = draft(ns, ontology, List.of(order, customer));
    client
        .ontologyDeclinedDefinitions()
        .decline(ontology.getId(), decline(first, null, order.getId(), customer.getId()));

    final OntologyChangeOperation freshOrder = concept(ontology, "Order", "A purchase");
    final OntologyChangeOperation freshCustomer = concept(ontology, "Customer", "A buyer");
    final OntologyDeclinedDefinitionMatches matches =
        client
            .ontologyDeclinedDefinitions()
            .match(ontology.getId(), candidates(freshOrder, freshCustomer));

    assertEquals(
        List.of(freshOrder.getId(), freshCustomer.getId()),
        matches.getMatches().stream().map(match -> match.getOperationId()).toList());
    assertTrue(matches.getMatches().stream().allMatch(match -> match.getDeclined()));
    assertEquals(order.getId(), matches.getMatches().get(0).getRecord().getOperationId());
    assertEquals(customer.getId(), matches.getMatches().get(1).getRecord().getOperationId());
    assertEquals(
        matches.getMatches().get(0).getPayloadDigest(),
        matches.getMatches().get(0).getRecord().getPayloadDigest());
  }

  @Test
  void aChangedDefinitionDoesNotMatch(final TestNamespace ns) {
    final OpenMetadataClient client = SdkClients.adminClient();
    final Ontology ontology = createOntology(ns, "changed");
    final OntologyChangeOperation order = concept(ontology, "Order", "A purchase");
    final OntologyChangeSet draft = draft(ns, ontology, List.of(order));
    client
        .ontologyDeclinedDefinitions()
        .decline(ontology.getId(), decline(draft, null, order.getId()));

    final OntologyChangeOperation relabeled = concept(ontology, "Order", "A purchase order");
    final OntologyDeclinedDefinitionMatches matches =
        client.ontologyDeclinedDefinitions().match(ontology.getId(), candidates(relabeled));

    assertFalse(matches.getMatches().getFirst().getDeclined());
    assertEquals(null, matches.getMatches().getFirst().getRecord());
    assertEquals(order.getConcept().getIri(), matches.getMatches().getFirst().getIri());
  }

  @Test
  void aCallerWithoutEditRightsCannotDeclineAndOneWithoutReadRightsCannotListOrMatch(
      final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "guarded");
    final OntologyChangeOperation order = concept(ontology, "Order", "A purchase");
    final OntologyChangeSet draft = draft(ns, ontology, List.of(order));
    final OpenMetadataClient consumer = SdkClients.user2Client();

    assertEquals(
        403,
        statusOf(
            () ->
                consumer
                    .ontologyDeclinedDefinitions()
                    .decline(ontology.getId(), decline(draft, null, order.getId()))));
    assertEquals(
        403,
        statusOf(() -> consumer.ontologyDeclinedDefinitions().list(ontology.getId(), null, null)));
    assertEquals(
        403,
        statusOf(
            () ->
                consumer.ontologyDeclinedDefinitions().match(ontology.getId(), candidates(order))));
    assertTrue(
        SdkClients.adminClient()
            .ontologyDeclinedDefinitions()
            .list(ontology.getId(), null, null)
            .getRecords()
            .isEmpty(),
        "a refused decline records nothing");
  }

  @Test
  void refusesAnOperationOfAnotherChangeSetAndAChangeSetOfAnotherOntology(final TestNamespace ns) {
    final OpenMetadataClient client = SdkClients.adminClient();
    final Ontology ontology = createOntology(ns, "scoped");
    final Ontology other = createOntology(ns, "elsewhere");
    final OntologyChangeOperation order = concept(ontology, "Order", "A purchase");
    final OntologyChangeSet draft = draft(ns, ontology, List.of(order));

    assertEquals(
        400,
        statusOf(
            () ->
                client
                    .ontologyDeclinedDefinitions()
                    .decline(ontology.getId(), decline(draft, null, UUID.randomUUID()))));
    assertEquals(
        400,
        statusOf(
            () ->
                client
                    .ontologyDeclinedDefinitions()
                    .decline(other.getId(), decline(draft, null, order.getId()))));
  }

  @Test
  void narrowingToAPropertyWithoutTheClassItNeedsIsRefusedWithTheClassIri(final TestNamespace ns) {
    final OpenMetadataClient client = SdkClients.adminClient();
    final Ontology ontology = createOntology(ns, "lost");
    final OntologyChangeOperation order = concept(ontology, "Order", "A purchase");
    final OntologyChangeOperation total = property(ontology, "total", order.getConcept().getIri());
    final OntologyChangeSet draft = draft(ns, ontology, List.of(order, total));
    final OntologyEditLeaseToken lease = lease(draft);

    final OpenMetadataException refusal =
        assertThrows(
            OpenMetadataException.class,
            () ->
                client
                    .ontologyChangeSets()
                    .replaceOperations(draft.getId(), narrowTo(lease, total)));

    assertEquals(400, refusal.getStatusCode());
    assertTrue(refusal.getMessage().contains(order.getConcept().getIri().toString()));
    assertEquals(
        2,
        client
            .ontologyChangeSets()
            .get(draft.getId().toString(), "operations")
            .getOperations()
            .size(),
        "the refused replacement leaves the draft as it was");
  }

  @Test
  void narrowingToAPropertyWhoseClassAlreadyExistsOrIsKeptIsAcceptedAndApplies(
      final TestNamespace ns) {
    final OpenMetadataClient client = SdkClients.adminClient();
    final Ontology ontology = createOntology(ns, "kept");
    final URI existing = URI.create("https://example.org/model/" + ns.shortPrefix() + "/Existing");
    declareClass(ontology, ns.prefix("Existing"), existing);
    final OntologyChangeOperation order = concept(ontology, "Order", "A purchase");
    final OntologyChangeOperation customer = concept(ontology, "Customer", "A buyer");
    final OntologyChangeOperation placedBy =
        property(ontology, "placedBy", order.getConcept().getIri());
    final OntologyChangeOperation onExisting = property(ontology, "tag", existing);
    final OntologyChangeSet draft =
        draft(ns, ontology, List.of(order, customer, placedBy, onExisting));
    final OntologyEditLeaseToken lease = lease(draft);

    final OntologyChangeSet narrowed =
        client
            .ontologyChangeSets()
            .replaceOperations(draft.getId(), narrowTo(lease, order, placedBy, onExisting));
    final OntologyChangeSet applied =
        client
            .ontologyChangeSets()
            .apply(draft.getId(), new ApplyOntologyChangeSet().withLease(lease));

    assertEquals(3, narrowed.getOperations().size());
    assertEquals(OntologyChangeSetState.APPLIED, applied.getState());
    assertEquals(3, applied.getApplicationResult().getOperationsApplied());
  }

  @Test
  void definitionsSentWithExplicitNullsAreMatchedAgainWithFreshIdsAndTheSameNulls(
      final TestNamespace ns) {
    final OpenMetadataClient client = SdkClients.adminClient();
    final Ontology ontology = createOntology(ns, "nulls");
    final OntologyChangeOperation order = concept(ontology, "Order", "A purchase");
    final OntologyChangeOperation total = property(ontology, "total", order.getConcept().getIri());
    final OntologyChangeSet draft = draftSentWithNulls(ns, ontology, List.of(order, total));
    client
        .ontologyDeclinedDefinitions()
        .decline(ontology.getId(), decline(draft, null, order.getId(), total.getId()));

    final OntologyChangeOperation freshOrder = concept(ontology, "Order", "A purchase");
    final OntologyChangeOperation freshTotal =
        property(ontology, "total", order.getConcept().getIri());
    final String withNulls = matchSentWithNulls(ontology, List.of(freshOrder, freshTotal));
    final String withoutThem =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST,
                DECLINED + ontology.getId() + "/declinedDefinitions/match",
                candidates(freshOrder, freshTotal));

    assertEquals(List.of(true, true), declinedFlags(withNulls));
    assertEquals(List.of(true, true), declinedFlags(withoutThem));
  }

  @Test
  void undoNarrowRedoAndApplyIsRefusedAtTheNarrowNamingTheClass(final TestNamespace ns) {
    final OpenMetadataClient client = SdkClients.adminClient();
    final Ontology ontology = createOntology(ns, "undone");
    final OntologyChangeOperation order = concept(ontology, "Order", "A purchase");
    final OntologyChangeOperation total = property(ontology, "total", order.getConcept().getIri());
    final OntologyChangeSet draft = draft(ns, ontology, List.of(order, total));
    final OntologyEditLeaseToken lease = lease(draft);
    final OntologyChangeSetCommand command = new OntologyChangeSetCommand().withLease(lease);
    client.ontologyChangeSets().undo(draft.getId(), command);

    final OpenMetadataException refusal =
        assertThrows(
            OpenMetadataException.class,
            () ->
                client
                    .ontologyChangeSets()
                    .replaceOperations(
                        draft.getId(),
                        new UpdateOntologyChangeSet()
                            .withLease(lease)
                            .withOperations(List.of(total))
                            .withUndoCursor(0)));

    assertEquals(400, refusal.getStatusCode());
    assertTrue(
        refusal
            .getMessage()
            .contains(
                "Ontology operations need classes that only removed operations create: "
                    + order.getConcept().getIri()
                    + "."),
        refusal.getMessage());
    final OntologyChangeSet unchanged =
        client.ontologyChangeSets().get(draft.getId().toString(), "operations");
    assertEquals(2, unchanged.getOperations().size());
    assertEquals(1, unchanged.getUndoCursor());
  }

  @Test
  void aClassKeptButUndoneIsRefusedWithTheMessageForAnUndoneClass(final TestNamespace ns) {
    final OpenMetadataClient client = SdkClients.adminClient();
    final Ontology ontology = createOntology(ns, "cursor");
    final OntologyChangeOperation order = concept(ontology, "Order", "A purchase");
    final OntologyChangeOperation total = property(ontology, "total", order.getConcept().getIri());
    final OntologyChangeSet draft = draft(ns, ontology, List.of(order, total));
    final OntologyEditLeaseToken lease = lease(draft);

    final OpenMetadataException refusal =
        assertThrows(
            OpenMetadataException.class,
            () ->
                client
                    .ontologyChangeSets()
                    .replaceOperations(
                        draft.getId(),
                        new UpdateOntologyChangeSet()
                            .withLease(lease)
                            .withOperations(List.of(total, order))
                            .withUndoCursor(1)));

    assertEquals(400, refusal.getStatusCode());
    assertTrue(
        refusal
            .getMessage()
            .contains(
                "Ontology operations need classes that only kept operations past the undo cursor"
                    + " create: "
                    + order.getConcept().getIri()
                    + ". Move the undo cursor past the operation that creates each class, or"
                    + " remove the operations that need it."),
        refusal.getMessage());
  }

  @Test
  void aPermanentDeleteOfAnOntologyRemovesItsDeclinedDefinitions(final TestNamespace ns) {
    assumeFalse(OssTestServer.isExternalMode(), "Counts the embedded server's rows");
    final OpenMetadataClient client = SdkClients.adminClient();
    final Ontology ontology = client.ontologies().create(request(ns).withName(ns.prefix("purged")));
    final OntologyChangeOperation order = concept(ontology, "Order", "A purchase");
    final OntologyChangeOperation customer = concept(ontology, "Customer", "A buyer");
    final OntologyChangeSet draft = draft(ns, ontology, List.of(order, customer));
    client
        .ontologyDeclinedDefinitions()
        .decline(ontology.getId(), decline(draft, null, order.getId(), customer.getId()));
    assertEquals(2, declinedRows(ontology));

    client
        .ontologies()
        .delete(ontology.getId().toString(), Map.of("recursive", "true", "hardDelete", "true"));

    assertEquals(0, declinedRows(ontology));
  }

  @Test
  void aSoftDeleteKeepsTheDeclinedDefinitionsAndARestoreServesThemAgain(final TestNamespace ns) {
    assumeFalse(OssTestServer.isExternalMode(), "Counts the embedded server's rows");
    final OpenMetadataClient client = SdkClients.adminClient();
    final Ontology ontology = createOntology(ns, "archived");
    final OntologyChangeOperation order = concept(ontology, "Order", "A purchase");
    final OntologyChangeSet draft = draft(ns, ontology, List.of(order));
    client
        .ontologyDeclinedDefinitions()
        .decline(ontology.getId(), decline(draft, null, order.getId()));

    client.ontologies().delete(ontology.getId().toString(), Map.of("recursive", "true"));
    assertEquals(1, declinedRows(ontology));
    client.ontologies().restore(ontology.getId());

    assertEquals(1, declinedRows(ontology));
    assertEquals(
        1,
        client
            .ontologyDeclinedDefinitions()
            .list(ontology.getId(), null, null)
            .getRecords()
            .size());
    assertTrue(
        client
            .ontologyDeclinedDefinitions()
            .match(ontology.getId(), candidates(concept(ontology, "Order", "A purchase")))
            .getMatches()
            .getFirst()
            .getDeclined());
  }

  private static final String DECLINED = "/v1/ontologies/";
  private static final List<String> CONCEPT_NULLS =
      List.of(
          "synonyms",
          "conceptMappings",
          "deleted",
          "provider",
          "abstract",
          "deprecated",
          "superClasses",
          "subClasses",
          "owners",
          "replacedBy");
  private static final List<String> PROPERTY_NULLS =
      List.of(
          "deleted",
          "provider",
          "enumValues",
          "isIdentifier",
          "characteristics",
          "propertyChain",
          "disjointWith",
          "superProperties",
          "deprecated",
          "owners",
          "unit",
          "replacedBy");

  private static int declinedRows(final Ontology ontology) {
    return Entity.getCollectionDAO()
        .ontologyDeclinedDefinitionDAO()
        .listAfter(ontology.getId().toString(), false, 0L, "", "", "", 100)
        .size();
  }

  /** The operations as a generator that writes every optional field as null sends them. */
  private static ArrayNode operationsWithNulls(final List<OntologyChangeOperation> operations) {
    final ArrayNode nodes = JsonUtils.getObjectMapper().createArrayNode();
    for (final OntologyChangeOperation operation : operations) {
      final ObjectNode node = (ObjectNode) JsonUtils.valueToTree(operation);
      if (node.has("concept")) {
        CONCEPT_NULLS.forEach(field -> ((ObjectNode) node.get("concept")).putNull(field));
      }
      if (node.has("property")) {
        PROPERTY_NULLS.forEach(field -> ((ObjectNode) node.get("property")).putNull(field));
      }
      nodes.add(node);
    }
    return nodes;
  }

  private static OntologyChangeSet draftSentWithNulls(
      final TestNamespace ns,
      final Ontology ontology,
      final List<OntologyChangeOperation> operations) {
    final var client = SdkClients.adminClient();
    final ObjectNode request =
        (ObjectNode)
            JsonUtils.valueToTree(
                new CreateOntologyChangeSet()
                    .withName(ns.prefix("draft") + UUID.randomUUID())
                    .withDisplayName("Proposed definitions")
                    .withDescription("Definitions proposed for review")
                    .withOntology(ontology.getFullyQualifiedName())
                    .withBaseWorkingRevision(
                        client.ontologies().state(ontology.getId()).getWorkingRevision()));
    request.set("operations", operationsWithNulls(operations));
    final String created =
        client.getHttpClient().executeForString(HttpMethod.POST, "/v1/ontologyChangeSets", request);
    return ns.trackRoot("ontologyChangeSet", JsonUtils.readValue(created, OntologyChangeSet.class));
  }

  private static String matchSentWithNulls(
      final Ontology ontology, final List<OntologyChangeOperation> operations) {
    final ObjectNode request = JsonUtils.getObjectNode();
    request.set("candidates", operationsWithNulls(operations));
    return SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.POST, DECLINED + ontology.getId() + "/declinedDefinitions/match", request);
  }

  private static List<Boolean> declinedFlags(final String matches) {
    final List<Boolean> flags = new java.util.ArrayList<>();
    JsonUtils.readTree(matches)
        .path("matches")
        .forEach(match -> flags.add(match.path("declined").asBoolean()));
    return flags;
  }

  private static UpdateOntologyChangeSet narrowTo(
      final OntologyEditLeaseToken lease, final OntologyChangeOperation... kept) {
    return new UpdateOntologyChangeSet()
        .withLease(lease)
        .withOperations(List.of(kept))
        .withUndoCursor(kept.length);
  }

  private static DeclineOntologyDefinitions decline(
      final OntologyChangeSet draft, final String reason, final UUID... operationIds) {
    return new DeclineOntologyDefinitions()
        .withChangeSetId(draft.getId())
        .withOperationIds(new java.util.LinkedHashSet<>(List.of(operationIds)))
        .withReason(reason);
  }

  private static MatchOntologyDeclinedDefinitions candidates(
      final OntologyChangeOperation... operations) {
    return new MatchOntologyDeclinedDefinitions().withCandidates(List.of(operations));
  }

  private static OntologyChangeOperation concept(
      final Ontology ontology, final String name, final String description) {
    final String shortName = name;
    return upsert(
        OntologyChangeOperationType.UPSERT_CONCEPT,
        new OntologyConcept()
            .withId(UUID.randomUUID())
            .withName(shortName)
            .withFullyQualifiedName(ontology.getFullyQualifiedName() + "." + shortName)
            .withDescription(description)
            .withOntology(ontology.getEntityReference())
            .withIri(iri(ontology, shortName))
            .withConceptType(OntologyConceptType.OWL_CLASS)
            .withVersion(0.1),
        null);
  }

  private static OntologyChangeOperation property(
      final Ontology ontology, final String name, final URI domain) {
    final String shortName = name;
    return upsert(
        OntologyChangeOperationType.UPSERT_PROPERTY,
        null,
        new OntologyProperty()
            .withId(UUID.randomUUID())
            .withName(shortName)
            .withFullyQualifiedName(ontology.getFullyQualifiedName() + "." + shortName)
            .withOntology(ontology.getEntityReference())
            .withIri(iri(ontology, shortName))
            .withKind(OntologyPropertyKind.DATA)
            .withDomain(List.of(domain))
            .withRange(List.of(STRING))
            .withVersion(0.1));
  }

  private static OntologyChangeOperation upsert(
      final OntologyChangeOperationType type,
      final OntologyConcept concept,
      final OntologyProperty property) {
    return new OntologyChangeOperation()
        .withId(UUID.randomUUID())
        .withOperationType(type)
        .withState(OntologyChangeOperationState.ACTIVE)
        .withConcept(concept)
        .withProperty(property);
  }

  private static URI iri(final Ontology ontology, final String name) {
    return URI.create(ontology.getIri() + "/" + name);
  }

  private static OntologyChangeSet draft(
      final TestNamespace ns,
      final Ontology ontology,
      final List<OntologyChangeOperation> operations) {
    final var client = SdkClients.adminClient();
    return ns.trackRoot(
        "ontologyChangeSet",
        client
            .ontologyChangeSets()
            .create(
                new CreateOntologyChangeSet()
                    .withName(ns.prefix("draft") + UUID.randomUUID())
                    .withDisplayName("Proposed definitions")
                    .withDescription("Definitions proposed for review")
                    .withOntology(ontology.getFullyQualifiedName())
                    .withBaseWorkingRevision(
                        client.ontologies().state(ontology.getId()).getWorkingRevision())
                    .withOperations(operations)));
  }

  private static OntologyEditLeaseToken lease(final OntologyChangeSet draft) {
    final OntologyEditLock lock =
        SdkClients.adminClient()
            .ontologyEditLocks()
            .acquire(
                new AcquireOntologyEditLock()
                    .withResourceType("ontologyChangeSet")
                    .withResourceId(draft.getId())
                    .withSessionId(UUID.randomUUID().toString())
                    .withLeaseSeconds(300));
    return new OntologyEditLeaseToken()
        .withSessionId(lock.getSessionId())
        .withVersion(lock.getVersion());
  }

  private static int statusOf(final Supplier<?> call) {
    return assertThrows(OpenMetadataException.class, call::get).getStatusCode();
  }
}
