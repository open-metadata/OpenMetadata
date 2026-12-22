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
import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.factories.GlossaryTestFactory;
import org.openmetadata.it.util.NamespaceCleanup;
import org.openmetadata.it.util.OntologyChangeSetTestSupport;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.context.CreateContextMemory;
import org.openmetadata.schema.api.data.AcquireOntologyEditLock;
import org.openmetadata.schema.api.data.ApplyOntologyChangeSet;
import org.openmetadata.schema.api.data.ConceptMapping;
import org.openmetadata.schema.api.data.CreateGlossaryTerm;
import org.openmetadata.schema.api.data.CreateOntologyChangeSet;
import org.openmetadata.schema.api.data.OntologyChangeSetCommand;
import org.openmetadata.schema.entity.context.ContextMemory;
import org.openmetadata.schema.entity.context.ContextMemoryStatus;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.data.OntologyChangeSet;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.type.OntologyChangeOperation;
import org.openmetadata.schema.type.OntologyChangeOperationResult;
import org.openmetadata.schema.type.OntologyChangeOperationResultStatus;
import org.openmetadata.schema.type.OntologyChangeOperationState;
import org.openmetadata.schema.type.OntologyChangeOperationType;
import org.openmetadata.schema.type.OntologyChangeSetState;
import org.openmetadata.schema.type.OntologyEditLeaseToken;
import org.openmetadata.schema.type.OntologyEditLock;
import org.openmetadata.schema.type.OntologyRelationship;
import org.openmetadata.schema.type.RelationProvenance;
import org.openmetadata.schema.type.TermRelation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.services.context.ContextMemoryService;

/** Integration coverage for durable drafts, undo/redo, edit leases, and atomic application. */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
public class OntologyChangeSetIT {
  private static final String ONTOLOGY_CHANGE_SET = "ontologyChangeSet";

  @AfterEach
  void cleanup(TestNamespace ns) {
    NamespaceCleanup.deleteRoots(ns.drainTrackedRoots());
  }

  @Test
  void appliesOnlyTheActiveDraftTimelineWhileHoldingItsLease(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = GlossaryTestFactory.createSimple(ns);
    GlossaryTerm term = createTerm(client, glossary, ns.prefix("governedConcept"));
    ConceptMapping mapping = mapping();
    OntologyChangeOperation operation = operation(term, mapping);
    OntologyChangeSet changeSet = createChangeSet(client, glossary, operation, ns);
    OntologyEditLeaseToken lease = acquire(client, changeSet, ns.prefix("editorSession"));
    OntologyChangeSetCommand command = new OntologyChangeSetCommand().withLease(lease);

    OntologyChangeSet undone = client.ontologyChangeSets().undo(changeSet.getId(), command);
    OntologyChangeSet redone = client.ontologyChangeSets().redo(changeSet.getId(), command);
    OntologyChangeSet applied =
        client
            .ontologyChangeSets()
            .apply(changeSet.getId(), new ApplyOntologyChangeSet().withLease(lease));

    assertEquals(0, undone.getUndoCursor());
    assertEquals(1, redone.getUndoCursor());
    assertEquals(OntologyChangeSetState.APPLIED, applied.getState());
    assertEquals(1, applied.getApplicationResult().getOperationsApplied());
    GlossaryTerm updated = client.glossaryTerms().get(term.getId().toString(), "conceptMappings");
    assertTrue(
        updated.getConceptMappings().stream()
            .anyMatch(value -> value.getConceptIri().equals(mapping.getConceptIri())));
    assertThrows(
        OpenMetadataException.class,
        () -> client.ontologyEditLocks().get(ONTOLOGY_CHANGE_SET, changeSet.getId()));
  }

  @Test
  void rejectsASecondEditorUntilTheActiveLeaseIsReleased(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = GlossaryTestFactory.createSimple(ns);
    OntologyChangeSet changeSet = createChangeSet(client, glossary, null, ns);
    acquire(client, changeSet, ns.prefix("firstEditor"));

    AcquireOntologyEditLock competing = lockRequest(changeSet, ns.prefix("secondEditor"));

    assertThrows(OpenMetadataException.class, () -> client.ontologyEditLocks().acquire(competing));
  }

  @Test
  void keepsGlossaryDraftEvidenceWithoutAddingOntologyFieldsToTerms(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    ContextMemoryService memories = new ContextMemoryService(client.getHttpClient());
    ContextMemory memory =
        ns.trackRoot(
            "contextMemory",
            memories.create(
                new CreateContextMemory()
                    .withName(ns.prefix("revenueMemory"))
                    .withEntityStatus(ContextMemoryStatus.APPROVED)
                    .withDescription("Subscription revenue definition")
                    .withQuestion("What is monthly recurring revenue?")
                    .withAnswer("Recurring subscription revenue in a month.")));
    Glossary glossary = GlossaryTestFactory.createSimple(ns);
    UUID termId = UUID.randomUUID();
    GlossaryTerm proposedTerm =
        new GlossaryTerm()
            .withId(termId)
            .withName(ns.prefix("monthlyRecurringRevenue"))
            .withDescription("Recurring subscription revenue in a month")
            .withGlossary(glossary.getEntityReference())
            .withVersion(0.1);
    OntologyChangeOperation operation =
        new OntologyChangeOperation()
            .withId(UUID.randomUUID())
            .withOperationType(OntologyChangeOperationType.CREATE_TERM)
            .withTerm(proposedTerm)
            .withSourceMemoryIds(Set.of(memory.getId()))
            .withState(OntologyChangeOperationState.ACTIVE);
    OntologyChangeSet changeSet = createChangeSet(client, glossary, operation, ns);

    assertTrue(
        listedIds(client, "memorySourced=true&state=DRAFT").contains(changeSet.getId()),
        "a draft with memory evidence lists as memory-sourced");

    assertTrue(
        listOrEmpty(memories.get(memory.getId().toString(), "derivedEntities").getDerivedEntities())
            .isEmpty());

    OntologyEditLeaseToken lease = acquire(client, changeSet, ns.prefix("memoryEditor"));
    OntologyChangeSet applied =
        client
            .ontologyChangeSets()
            .apply(changeSet.getId(), new ApplyOntologyChangeSet().withLease(lease));

    assertEquals(OntologyChangeSetState.APPLIED, applied.getState());
    assertEquals(
        Set.of(memory.getId()),
        client
            .ontologyChangeSets()
            .get(changeSet.getId().toString())
            .getOperations()
            .getFirst()
            .getSourceMemoryIds());
    assertEquals(
        List.of(),
        listOrEmpty(
            memories.get(memory.getId().toString(), "derivedEntities").getDerivedEntities()));
    assertFalse(
        listedIds(client, "memorySourced=true&state=DRAFT").contains(changeSet.getId()),
        "an applied draft is no longer an open memory-sourced draft");

    memories.patch(
        memory.getId().toString(),
        JsonUtils.readTree(
            "[{\"op\":\"replace\",\"path\":\"/entityStatus\",\"value\":\"Rejected\"}]"));
    assertEquals(
        Set.of(memory.getId()),
        client
            .ontologyChangeSets()
            .get(changeSet.getId().toString())
            .getOperations()
            .getFirst()
            .getSourceMemoryIds());
    assertEquals(
        List.of(),
        listOrEmpty(
            memories.get(memory.getId().toString(), "derivedEntities").getDerivedEntities()));
  }

  @Test
  void cannotApplyAProposalAfterItsSourceMemoryIsRejected(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    ContextMemoryService memories = new ContextMemoryService(client.getHttpClient());
    ContextMemory memory =
        ns.trackRoot(
            "contextMemory",
            memories.create(
                new CreateContextMemory()
                    .withName(ns.prefix("retiredSource"))
                    .withEntityStatus(ContextMemoryStatus.APPROVED)
                    .withQuestion("What is the canonical orders table?")
                    .withAnswer("sales.orders is canonical.")));
    Glossary glossary = GlossaryTestFactory.createSimple(ns);
    UUID termId = UUID.randomUUID();
    OntologyChangeOperation operation =
        new OntologyChangeOperation()
            .withId(UUID.randomUUID())
            .withOperationType(OntologyChangeOperationType.CREATE_TERM)
            .withTerm(
                new GlossaryTerm()
                    .withId(termId)
                    .withName(ns.prefix("ordersTable"))
                    .withDescription("Canonical orders table")
                    .withGlossary(glossary.getEntityReference())
                    .withVersion(0.1))
            .withSourceMemoryIds(Set.of(memory.getId()))
            .withState(OntologyChangeOperationState.ACTIVE);
    OntologyChangeSet changeSet = createChangeSet(client, glossary, operation, ns);
    memories.patch(
        memory.getId().toString(),
        JsonUtils.readTree(
            "[{\"op\":\"replace\",\"path\":\"/entityStatus\",\"value\":\"Rejected\"}]"));
    OntologyEditLeaseToken lease = acquire(client, changeSet, ns.prefix("retiredSourceEditor"));

    assertThrows(
        OpenMetadataException.class,
        () ->
            client
                .ontologyChangeSets()
                .apply(changeSet.getId(), new ApplyOntologyChangeSet().withLease(lease)));
    assertEquals(
        OntologyChangeSetState.DRAFT,
        client.ontologyChangeSets().get(changeSet.getId()).getState());
    assertEquals(
        ContextMemoryStatus.REJECTED, memories.get(memory.getId().toString()).getEntityStatus());
  }

  @Test
  void rollsBackEveryMutationWhenALaterOperationFails(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = GlossaryTestFactory.createSimple(ns);
    GlossaryTerm parent = createTerm(client, glossary, ns.prefix("atomicParent"));
    createChildTerm(client, glossary, parent, ns.prefix("atomicChild"));
    ConceptMapping mapping = mapping();
    OntologyChangeOperation upsert = operation(parent, mapping);
    OntologyChangeOperation invalidDelete = deleteOperation(parent);
    OntologyChangeSet changeSet =
        createChangeSetWithOperations(client, glossary, List.of(upsert, invalidDelete), ns);
    OntologyEditLeaseToken lease = acquire(client, changeSet, ns.prefix("atomicEditor"));

    OntologyChangeSet failed =
        client
            .ontologyChangeSets()
            .apply(changeSet.getId(), new ApplyOntologyChangeSet().withLease(lease));

    assertEquals(OntologyChangeSetState.APPLY_FAILED, failed.getState());
    assertEquals(
        List.of(
            OntologyChangeOperationResultStatus.ROLLED_BACK,
            OntologyChangeOperationResultStatus.FAILED),
        failed.getApplicationResult().getResults().stream()
            .map(OntologyChangeOperationResult::getStatus)
            .toList());
    GlossaryTerm unchanged =
        client.glossaryTerms().get(parent.getId().toString(), "conceptMappings");
    assertFalse(
        listOrEmpty(unchanged.getConceptMappings()).stream()
            .anyMatch(value -> value.getConceptIri().equals(mapping.getConceptIri())));
  }

  @Test
  void discardsADraftWhosePlannedGlossaryWasCreatedElsewhere(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    String glossaryName = ns.prefix("plannedGlossary");
    OntologyChangeSet changeSet =
        createNamedChangeSet(
            client,
            ns.prefix("plannedGlossaryDraft"),
            glossaryName,
            List.of(createGlossaryOperation(glossaryName)));
    ns.trackRoot(ONTOLOGY_CHANGE_SET, changeSet);
    Glossary claimed = GlossaryTestFactory.createWithName(ns, "plannedGlossary");
    OntologyEditLeaseToken lease = acquire(client, changeSet, ns.prefix("plannedEditor"));

    OntologyChangeSet failed =
        client
            .ontologyChangeSets()
            .apply(changeSet.getId(), new ApplyOntologyChangeSet().withLease(lease));
    OntologyChangeSet discarded =
        client
            .ontologyChangeSets()
            .discard(changeSet.getId(), new OntologyChangeSetCommand().withLease(lease));

    assertEquals(OntologyChangeSetState.APPLY_FAILED, failed.getState());
    assertEquals(OntologyChangeSetState.DISCARDED, discarded.getState());
    assertEquals(claimed.getId(), client.glossaries().getByName(glossaryName).getId());
  }

  @Test
  void applyingAnUndoneGlossaryCreationDoesNotLinkAMissingGlossary(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    String glossaryName = ns.prefix("undoneGlossary");
    OntologyChangeSet changeSet =
        ns.trackRoot(
            ONTOLOGY_CHANGE_SET,
            createNamedChangeSet(
                client,
                ns.prefix("undoneGlossaryDraft"),
                glossaryName,
                List.of(createGlossaryOperation(glossaryName))));
    OntologyEditLeaseToken lease = acquire(client, changeSet, ns.prefix("undoEditor"));

    OntologyChangeSet undone =
        client
            .ontologyChangeSets()
            .undo(changeSet.getId(), new OntologyChangeSetCommand().withLease(lease));
    OntologyChangeSet applied =
        client
            .ontologyChangeSets()
            .apply(changeSet.getId(), new ApplyOntologyChangeSet().withLease(lease));
    int glossaryLinks =
        TestSuiteBootstrap.getJdbi()
            .withHandle(
                handle ->
                    handle
                        .createQuery(
                            "SELECT COUNT(*) FROM entity_relationship "
                                + "WHERE fromId = :glossaryId AND toId = :changeSetId "
                                + "AND fromEntity = 'glossary' AND toEntity = 'ontologyChangeSet'")
                        .bind(
                            "glossaryId",
                            changeSet.getOperations().getFirst().getGlossary().getId().toString())
                        .bind("changeSetId", changeSet.getId().toString())
                        .mapTo(Integer.class)
                        .one());

    assertEquals(0, undone.getUndoCursor());
    assertEquals(OntologyChangeSetState.APPLIED, applied.getState());
    assertEquals(0, applied.getApplicationResult().getOperationsApplied());
    assertEquals(0, glossaryLinks);
    assertThrows(OpenMetadataException.class, () -> client.glossaries().getByName(glossaryName));
  }

  @Test
  void applyFailsInsteadOfOverwritingATermThatAlreadyExists(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = GlossaryTestFactory.createSimple(ns);
    GlossaryTerm existing = createTerm(client, glossary, ns.prefix("claimedTerm"));
    GlossaryTerm duplicate =
        new GlossaryTerm()
            .withId(UUID.randomUUID())
            .withName(existing.getName())
            .withDescription("A proposal drafted before the name was taken")
            .withGlossary(glossary.getEntityReference())
            .withVersion(0.1);
    OntologyChangeSet changeSet =
        createChangeSet(
            client,
            glossary,
            new OntologyChangeOperation()
                .withId(UUID.randomUUID())
                .withOperationType(OntologyChangeOperationType.CREATE_TERM)
                .withTerm(duplicate)
                .withState(OntologyChangeOperationState.ACTIVE),
            ns);
    OntologyEditLeaseToken lease = acquire(client, changeSet, ns.prefix("duplicateEditor"));

    OntologyChangeSet failed =
        client
            .ontologyChangeSets()
            .apply(changeSet.getId(), new ApplyOntologyChangeSet().withLease(lease));

    assertEquals(OntologyChangeSetState.APPLY_FAILED, failed.getState());
    assertEquals(
        existing.getDescription(),
        client.glossaryTerms().get(existing.getId().toString()).getDescription());
  }

  @Test
  void appliesAProposalThatAnotherApprovedSourceStillGrounds(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    ContextMemoryService memories = new ContextMemoryService(client.getHttpClient());
    ContextMemory rejected =
        ns.trackRoot(
            "contextMemory", memories.create(memoryRequest(ns.prefix("rejectedCoSource"))));
    ContextMemory approved =
        ns.trackRoot(
            "contextMemory", memories.create(memoryRequest(ns.prefix("approvedCoSource"))));
    Glossary glossary = GlossaryTestFactory.createSimple(ns);
    UUID termId = UUID.randomUUID();
    OntologyChangeOperation operation =
        termFromMemory(glossary, termId, rejected, ns)
            .withSourceMemoryIds(Set.of(rejected.getId(), approved.getId()));
    OntologyChangeSet changeSet = createChangeSet(client, glossary, operation, ns);
    memories.patch(
        rejected.getId().toString(),
        JsonUtils.readTree(
            "[{\"op\":\"replace\",\"path\":\"/entityStatus\",\"value\":\"Rejected\"}]"));
    OntologyEditLeaseToken lease = acquire(client, changeSet, ns.prefix("coSourceEditor"));

    OntologyChangeSet applied =
        client
            .ontologyChangeSets()
            .apply(changeSet.getId(), new ApplyOntologyChangeSet().withLease(lease));

    assertEquals(OntologyChangeSetState.APPLIED, applied.getState());
    assertEquals(
        Set.of(rejected.getId(), approved.getId()),
        client
            .ontologyChangeSets()
            .get(changeSet.getId().toString())
            .getOperations()
            .getFirst()
            .getSourceMemoryIds());
  }

  @Test
  void cannotApplyADraftWhoseSourceMemoryWasDeleted(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    ContextMemoryService memories = new ContextMemoryService(client.getHttpClient());
    ContextMemory memory = memories.create(memoryRequest(ns.prefix("deletedSourceMemory")));
    Glossary glossary = GlossaryTestFactory.createSimple(ns);
    UUID termId = UUID.randomUUID();
    OntologyChangeSet changeSet =
        createChangeSet(client, glossary, termFromMemory(glossary, termId, memory, ns), ns);
    memories.delete(memory.getId().toString(), Map.of("hardDelete", "true"));
    OntologyEditLeaseToken lease = acquire(client, changeSet, ns.prefix("orphanEditor"));

    assertThrows(
        OpenMetadataException.class,
        () ->
            client
                .ontologyChangeSets()
                .apply(changeSet.getId(), new ApplyOntologyChangeSet().withLease(lease)));
    assertThrows(OpenMetadataException.class, () -> client.glossaryTerms().get(termId.toString()));
  }

  @Test
  void listsOnlyMemoryDraftsInTheRequestedStates(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    ContextMemoryService memories = new ContextMemoryService(client.getHttpClient());
    ContextMemory memory =
        ns.trackRoot("contextMemory", memories.create(memoryRequest(ns.prefix("listedMemory"))));
    Glossary glossary = GlossaryTestFactory.createSimple(ns);
    OntologyChangeSet memoryDraft =
        trackedNamedChangeSet(
            client,
            ns,
            "memoryDraft",
            glossary,
            List.of(termFromMemory(glossary, UUID.randomUUID(), memory, ns)));
    OntologyChangeSet manualDraft =
        trackedNamedChangeSet(client, ns, "manualDraft", glossary, List.of());
    OntologyChangeSet submittedMemoryDraft =
        trackedNamedChangeSet(
            client,
            ns,
            "submittedMemoryDraft",
            glossary,
            List.of(termFromMemory(glossary, UUID.randomUUID(), memory, ns)));
    OntologyEditLeaseToken lease =
        acquire(client, submittedMemoryDraft, ns.prefix("submittedEditor"));
    client
        .ontologyChangeSets()
        .submit(submittedMemoryDraft.getId(), new OntologyChangeSetCommand().withLease(lease));

    Set<UUID> drafts = listedIds(client, "memorySourced=true&state=DRAFT,SUBMITTED");
    Set<UUID> submitted = listedIds(client, "memorySourced=true&state=SUBMITTED");

    assertTrue(drafts.contains(memoryDraft.getId()));
    assertTrue(drafts.contains(submittedMemoryDraft.getId()));
    assertFalse(drafts.contains(manualDraft.getId()));
    assertTrue(submitted.contains(submittedMemoryDraft.getId()));
    assertFalse(submitted.contains(memoryDraft.getId()));

    int deletedEdges =
        TestSuiteBootstrap.getJdbi()
            .withHandle(
                handle ->
                    handle
                        .createUpdate(
                            "UPDATE entity_relationship SET deleted = TRUE "
                                + "WHERE fromId = :draftId AND toId = :memoryId "
                                + "AND fromEntity = 'ontologyChangeSet' "
                                + "AND toEntity = 'contextMemory'")
                        .bind("draftId", memoryDraft.getId().toString())
                        .bind("memoryId", memory.getId().toString())
                        .execute());
    assertEquals(1, deletedEdges);
    assertFalse(
        listedIds(client, "memorySourced=true&state=DRAFT,SUBMITTED")
            .contains(memoryDraft.getId()));
  }

  @Test
  void mappingUpsertDoesNotWipeUnloadedRelationships(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = GlossaryTestFactory.createSimple(ns);
    // Mapping edits must preserve relations that the field-scoped read did not load.
    GlossaryTerm related = createTerm(client, glossary, ns.prefix("relatedConcept"));
    String termName = ns.prefix("conceptWithRelation");
    GlossaryTerm term =
        client
            .glossaryTerms()
            .create(
                new CreateGlossaryTerm()
                    .withName(termName)
                    .withDescription("Concept carrying a term relationship")
                    .withGlossary(glossary.getFullyQualifiedName())
                    .withIri(URI.create("https://example.org/change-set/" + termName))
                    .withRelatedTerms(List.of(related.getFullyQualifiedName())));
    assertEquals(
        1,
        listOrEmpty(
                client
                    .glossaryTerms()
                    .get(term.getId().toString(), "relatedTerms")
                    .getRelatedTerms())
            .size(),
        "relatedTerms must be present before the change-set apply");

    ConceptMapping mapping = mapping();
    OntologyChangeSet changeSet = createChangeSet(client, glossary, operation(term, mapping), ns);
    OntologyEditLeaseToken lease = acquire(client, changeSet, ns.prefix("editorSession"));
    OntologyChangeSet applied =
        client
            .ontologyChangeSets()
            .apply(changeSet.getId(), new ApplyOntologyChangeSet().withLease(lease));
    assertEquals(OntologyChangeSetState.APPLIED, applied.getState());

    GlossaryTerm after =
        client.glossaryTerms().get(term.getId().toString(), "conceptMappings,relatedTerms");
    assertTrue(
        after.getConceptMappings().stream()
            .anyMatch(value -> value.getConceptIri().equals(mapping.getConceptIri())),
        "the upserted mapping must be applied");
    assertEquals(
        1,
        listOrEmpty(after.getRelatedTerms()).size(),
        "UPSERT_MAPPING must not wipe the term's relationship-backed relatedTerms");

    // A mapping edit must not record deletions for unloaded relationships.
    GlossaryTerm versioned =
        client.glossaryTerms().getVersion(term.getId().toString(), after.getVersion());
    ChangeDescription change = versioned.getChangeDescription();
    if (change != null) {
      Set<String> deletedFields =
          listOrEmpty(change.getFieldsDeleted()).stream()
              .map(FieldChange::getName)
              .collect(java.util.stream.Collectors.toSet());
      assertFalse(
          deletedFields.contains("relatedTerms"),
          "UPSERT_MAPPING must not record a fieldDeleted for relatedTerms: " + deletedFields);
      assertFalse(
          deletedFields.contains("reviewers"),
          "UPSERT_MAPPING must not record a fieldDeleted for reviewers: " + deletedFields);
    }
  }

  @Test
  void appliesAnAddRelationshipWithTheChosenType(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = GlossaryTestFactory.createSimple(ns);
    GlossaryTerm from = createTerm(client, glossary, ns.prefix("addRelFrom"));
    GlossaryTerm to = createTerm(client, glossary, ns.prefix("addRelTo"));
    OntologyChangeSet proposal =
        trackedNamedChangeSet(
            client,
            ns,
            "aiProposal",
            glossary,
            List.of(addRelationshipOperation(client, from, to, "relatedTo")));
    OntologyChangeSet accepted =
        trackedNamedChangeSet(
            client,
            ns,
            "acceptedProposal",
            glossary,
            List.of(addRelationshipOperation(client, from, to, "seeAlso")));
    OntologyEditLeaseToken lease = acquire(client, accepted, ns.prefix("addRelEditor"));

    OntologyChangeSet applied =
        client
            .ontologyChangeSets()
            .apply(accepted.getId(), new ApplyOntologyChangeSet().withLease(lease));

    assertEquals(OntologyChangeSetState.APPLIED, applied.getState());
    assertEquals(1, applied.getApplicationResult().getOperationsApplied());
    GlossaryTerm after = client.glossaryTerms().get(from.getId().toString(), "relatedTerms");
    assertEquals(
        List.of("seeAlso"),
        listOrEmpty(after.getRelatedTerms()).stream()
            .filter(relation -> relation.getTerm().getId().equals(to.getId()))
            .map(TermRelation::getRelationType)
            .toList());
    assertEquals(
        OntologyChangeSetState.DRAFT,
        client.ontologyChangeSets().get(proposal.getId().toString()).getState());
  }

  @Test
  void applyingDeleteRelationshipRemovesTheNamedTypedEdge(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = GlossaryTestFactory.createSimple(ns);
    GlossaryTerm termA = createTerm(client, glossary, ns.prefix("deleteRelFrom"));
    GlossaryTerm termB = createTerm(client, glossary, ns.prefix("deleteRelTo"));
    // addRelation returns the updated source term (bumped version + relatedTerms), avoiding an
    // extra GET whose window can race other parallel ITs in the lane.
    GlossaryTerm termACurrent =
        client.glossaryTerms().addRelation(termA.getId(), termB.getId(), "synonym");
    assertFalse(
        listOrEmpty(termACurrent.getRelatedTerms()).isEmpty(),
        "the relation must exist before the change set deletes it");

    OntologyChangeOperation deleteRel =
        deleteRelationshipOperation(termACurrent, termB, "synonym", "admin");
    OntologyChangeSet changeSet =
        createChangeSetWithOperations(client, glossary, List.of(deleteRel), ns);
    OntologyEditLeaseToken lease = acquire(client, changeSet, ns.prefix("deleteRelEditor"));

    OntologyChangeSet applied =
        client
            .ontologyChangeSets()
            .apply(changeSet.getId(), new ApplyOntologyChangeSet().withLease(lease));

    assertEquals(OntologyChangeSetState.APPLIED, applied.getState());
    assertEquals(1, applied.getApplicationResult().getOperationsApplied());
    GlossaryTerm after = client.glossaryTerms().get(termA.getId().toString(), "relatedTerms");
    assertFalse(
        listOrEmpty(after.getRelatedTerms()).stream()
            .anyMatch(relation -> relation.getTerm().getId().equals(termB.getId())),
        "the deleted typed relation must be gone after the change set applies");
  }

  @Test
  void applyingDeleteRelationshipWithAnUnregisteredTypeFailsAndKeepsTheEdge(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = GlossaryTestFactory.createSimple(ns);
    GlossaryTerm termA = createTerm(client, glossary, ns.prefix("keepFrom"));
    GlossaryTerm termB = createTerm(client, glossary, ns.prefix("keepTo"));
    // addRelation returns the updated source term with the bumped version the optimistic guard
    // needs.
    GlossaryTerm termACurrent =
        client.glossaryTerms().addRelation(termA.getId(), termB.getId(), "synonym");

    OntologyChangeOperation deleteRel =
        deleteRelationshipOperation(termACurrent, termB, "notARegisteredType", "admin");
    OntologyChangeSet changeSet =
        createChangeSetWithOperations(client, glossary, List.of(deleteRel), ns);
    OntologyEditLeaseToken lease = acquire(client, changeSet, ns.prefix("invalidTypeEditor"));

    OntologyChangeSet failed =
        client
            .ontologyChangeSets()
            .apply(changeSet.getId(), new ApplyOntologyChangeSet().withLease(lease));

    assertEquals(OntologyChangeSetState.APPLY_FAILED, failed.getState());
    assertEquals(0, failed.getApplicationResult().getOperationsApplied());
    assertEquals(1, failed.getApplicationResult().getOperationsFailed());
    assertEquals(
        OntologyChangeOperationResultStatus.FAILED,
        failed.getApplicationResult().getResults().getFirst().getStatus());
    GlossaryTerm after = client.glossaryTerms().get(termA.getId().toString(), "relatedTerms");
    assertTrue(
        listOrEmpty(after.getRelatedTerms()).stream()
            .anyMatch(
                relation ->
                    relation.getTerm().getId().equals(termB.getId())
                        && "synonym".equals(relation.getRelationType())),
        "the relation must stay in place when the named type does not resolve");
  }

  @Test
  void applyingDeleteRelationshipRejectsANullRelationTypeNameInsteadOfDeletingEveryType(
      TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = GlossaryTestFactory.createSimple(ns);
    GlossaryTerm termA = createTerm(client, glossary, ns.prefix("nullNameFrom"));
    GlossaryTerm termB = createTerm(client, glossary, ns.prefix("nullNameTo"));
    // Add TWO typed relations to termA so we can prove the null-name variant deletes none of them.
    client.glossaryTerms().addRelation(termA.getId(), termB.getId(), "synonym");
    // The second addRelation returns the source term with the version bumped twice (0.1 -> 0.2 ->
    // 0.3); use that as the optimistic-guard baseVersion for the change set.
    GlossaryTerm termACurrent =
        client.glossaryTerms().addRelation(termA.getId(), termB.getId(), "broader");

    // Omit the optional EntityReference.name so the executor receives null and must reject it
    // (instead of falling through to the repository's null-means-all wildcard matching).
    OntologyChangeOperation deleteRel =
        new OntologyChangeOperation()
            .withId(UUID.randomUUID())
            .withOperationType(OntologyChangeOperationType.DELETE_RELATIONSHIP)
            .withTargetId(termA.getId())
            .withBaseVersion(termACurrent.getVersion())
            .withState(OntologyChangeOperationState.ACTIVE)
            .withRelationship(
                new OntologyRelationship()
                    .withId(UUID.randomUUID())
                    .withFromTerm(termA.getEntityReference())
                    .withToTerm(termB.getEntityReference())
                    .withRelationshipType(
                        new EntityReference()
                            .withId(UUID.randomUUID())
                            .withType("relationshipType")) // no name -> null at the executor
                    .withProvenance(RelationProvenance.MANUAL)
                    .withStatus(EntityStatus.APPROVED)
                    .withCreatedBy("admin")
                    .withCreatedAt(0L));
    OntologyChangeSet changeSet =
        createChangeSetWithOperations(client, glossary, List.of(deleteRel), ns);
    OntologyEditLeaseToken lease = acquire(client, changeSet, ns.prefix("nullNameEditor"));

    OntologyChangeSet failed =
        client
            .ontologyChangeSets()
            .apply(changeSet.getId(), new ApplyOntologyChangeSet().withLease(lease));

    assertEquals(OntologyChangeSetState.APPLY_FAILED, failed.getState());
    assertEquals(1, failed.getApplicationResult().getOperationsFailed());
    GlossaryTerm after = client.glossaryTerms().get(termA.getId().toString(), "relatedTerms");
    List<TermRelation> remaining =
        listOrEmpty(after.getRelatedTerms()).stream()
            .filter(relation -> relation.getTerm().getId().equals(termB.getId()))
            .toList();
    assertEquals(2, remaining.size(), "a null name must NOT delete every type of relation");
  }

  private static OntologyChangeOperation deleteRelationshipOperation(
      GlossaryTerm from, GlossaryTerm to, String relationType, String user) {
    return relationshipOperation(
        OntologyChangeOperationType.DELETE_RELATIONSHIP,
        from,
        to,
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType("relationshipType")
            .withName(relationType),
        user);
  }

  private static OntologyChangeOperation relationshipOperation(
      OntologyChangeOperationType operationType,
      GlossaryTerm from,
      GlossaryTerm to,
      EntityReference relationshipType,
      String user) {
    return new OntologyChangeOperation()
        .withId(UUID.randomUUID())
        .withOperationType(operationType)
        .withTargetId(from.getId())
        .withBaseVersion(from.getVersion())
        .withState(OntologyChangeOperationState.ACTIVE)
        .withRelationship(
            new OntologyRelationship()
                .withId(UUID.randomUUID())
                .withFromTerm(from.getEntityReference())
                .withToTerm(to.getEntityReference())
                .withRelationshipType(relationshipType)
                .withProvenance(RelationProvenance.MANUAL)
                .withStatus(EntityStatus.APPROVED)
                .withCreatedBy(user)
                .withCreatedAt(0L));
  }

  private static OntologyChangeOperation addRelationshipOperation(
      OpenMetadataClient client, GlossaryTerm from, GlossaryTerm to, String relationType) {
    return relationshipOperation(
        OntologyChangeOperationType.ADD_RELATIONSHIP,
        from,
        to,
        client.relationshipTypes().getByName(relationType).getEntityReference(),
        "admin");
  }

  private static Set<UUID> listedIds(OpenMetadataClient client, String query) {
    JsonNode page =
        client
            .getHttpClient()
            .execute(
                HttpMethod.GET, "/v1/ontologyChangeSets?limit=1000&" + query, null, JsonNode.class);
    Set<UUID> ids = new HashSet<>();
    page.path("data").forEach(changeSet -> ids.add(UUID.fromString(changeSet.path("id").asText())));
    return ids;
  }

  private static CreateContextMemory memoryRequest(String name) {
    return new CreateContextMemory()
        .withName(name)
        .withEntityStatus(ContextMemoryStatus.APPROVED)
        .withDescription("Memory behind an ontology draft")
        .withQuestion("What is an active subscriber?")
        .withAnswer("A customer with a paid subscription this month.");
  }

  private static OntologyChangeOperation termFromMemory(
      Glossary glossary, UUID termId, ContextMemory memory, TestNamespace ns) {
    return new OntologyChangeOperation()
        .withId(UUID.randomUUID())
        .withOperationType(OntologyChangeOperationType.CREATE_TERM)
        .withTerm(
            new GlossaryTerm()
                .withId(termId)
                .withName(ns.prefix("memoryTerm") + "_" + termId.toString().substring(0, 8))
                .withDescription("A customer with a paid subscription this month")
                .withGlossary(glossary.getEntityReference())
                .withVersion(0.1))
        .withSourceMemoryIds(Set.of(memory.getId()))
        .withState(OntologyChangeOperationState.ACTIVE);
  }

  private static OntologyChangeOperation createGlossaryOperation(String glossaryName) {
    return new OntologyChangeOperation()
        .withId(UUID.randomUUID())
        .withOperationType(OntologyChangeOperationType.CREATE_GLOSSARY)
        .withGlossary(
            new Glossary()
                .withId(UUID.randomUUID())
                .withName(glossaryName)
                .withFullyQualifiedName(glossaryName)
                .withDisplayName("Planned glossary")
                .withDescription("A glossary a memory draft plans to create")
                .withVersion(0.1))
        .withState(OntologyChangeOperationState.ACTIVE);
  }

  private static OntologyChangeSet trackedNamedChangeSet(
      OpenMetadataClient client,
      TestNamespace ns,
      String name,
      Glossary glossary,
      List<OntologyChangeOperation> operations) {
    return ns.trackRoot(
        ONTOLOGY_CHANGE_SET,
        createNamedChangeSet(
            client, ns.prefix(name), glossary.getFullyQualifiedName(), operations));
  }

  private static OntologyChangeSet createNamedChangeSet(
      OpenMetadataClient client,
      String name,
      String glossaryFqn,
      List<OntologyChangeOperation> operations) {
    return client
        .ontologyChangeSets()
        .create(
            new CreateOntologyChangeSet()
                .withName(name)
                .withDisplayName("Ontology draft")
                .withDescription("Ontology draft under review")
                .withGlossaries(Set.of(glossaryFqn))
                .withOperations(operations)
                .withUndoCursor(operations.size()));
  }

  private static GlossaryTerm createTerm(
      OpenMetadataClient client, Glossary glossary, String name) {
    return client
        .glossaryTerms()
        .create(
            new CreateGlossaryTerm()
                .withName(name)
                .withDescription("Concept governed through an ontology change set")
                .withGlossary(glossary.getFullyQualifiedName())
                .withIri(URI.create("https://example.org/change-set/" + name)));
  }

  private static GlossaryTerm createChildTerm(
      OpenMetadataClient client, Glossary glossary, GlossaryTerm parent, String name) {
    return client
        .glossaryTerms()
        .create(
            new CreateGlossaryTerm()
                .withName(name)
                .withDescription("Child concept that blocks a non-recursive delete")
                .withGlossary(glossary.getFullyQualifiedName())
                .withParent(parent.getFullyQualifiedName())
                .withIri(URI.create("https://example.org/change-set/" + name)));
  }

  private static ConceptMapping mapping() {
    return new ConceptMapping()
        .withConceptIri(URI.create("https://example.org/change-set/" + UUID.randomUUID()))
        .withMappingType(ConceptMapping.ConceptMappingType.CLOSE_MATCH);
  }

  private static OntologyChangeOperation operation(GlossaryTerm term, ConceptMapping mapping) {
    return new OntologyChangeOperation()
        .withId(UUID.randomUUID())
        .withOperationType(OntologyChangeOperationType.UPSERT_MAPPING)
        .withTargetId(term.getId())
        .withBaseVersion(term.getVersion())
        .withMapping(mapping)
        .withState(OntologyChangeOperationState.ACTIVE);
  }

  private static OntologyChangeOperation deleteOperation(GlossaryTerm term) {
    return new OntologyChangeOperation()
        .withId(UUID.randomUUID())
        .withOperationType(OntologyChangeOperationType.DELETE_TERM)
        .withTargetId(term.getId())
        .withBaseVersion(term.getVersion())
        .withState(OntologyChangeOperationState.ACTIVE);
  }

  private static OntologyChangeSet createChangeSet(
      OpenMetadataClient client,
      Glossary glossary,
      OntologyChangeOperation operation,
      TestNamespace ns) {
    List<OntologyChangeOperation> operations = operation == null ? List.of() : List.of(operation);
    return createChangeSetWithOperations(client, glossary, operations, ns);
  }

  private static OntologyChangeSet createChangeSetWithOperations(
      OpenMetadataClient client,
      Glossary glossary,
      List<OntologyChangeOperation> operations,
      TestNamespace ns) {
    CreateOntologyChangeSet request =
        new CreateOntologyChangeSet()
            .withName(ns.prefix("ontologyDraft"))
            .withDisplayName("Ontology draft")
            .withDescription("Concurrent-safe ontology authoring draft")
            .withGlossaries(Set.of(glossary.getFullyQualifiedName()))
            .withOperations(operations)
            .withUndoCursor(operations.size());
    OntologyChangeSet changeSet = client.ontologyChangeSets().create(request);
    return ns.trackRoot(ONTOLOGY_CHANGE_SET, changeSet);
  }

  private static OntologyEditLeaseToken acquire(
      OpenMetadataClient client, OntologyChangeSet changeSet, String sessionId) {
    OntologyEditLock lock = client.ontologyEditLocks().acquire(lockRequest(changeSet, sessionId));
    return new OntologyEditLeaseToken()
        .withSessionId(lock.getSessionId())
        .withVersion(lock.getVersion());
  }

  private static AcquireOntologyEditLock lockRequest(
      OntologyChangeSet changeSet, String sessionId) {
    return new AcquireOntologyEditLock()
        .withResourceType(ONTOLOGY_CHANGE_SET)
        .withResourceId(changeSet.getId())
        .withSessionId(OntologyChangeSetTestSupport.boundedSessionId(sessionId))
        .withLeaseSeconds(60);
  }
}
