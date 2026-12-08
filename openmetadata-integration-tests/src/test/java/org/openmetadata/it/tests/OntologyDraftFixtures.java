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
import static org.openmetadata.it.tests.OntologyMappingFixtures.admin;

import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.openmetadata.it.util.RdfAccessFixtures;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.schema.api.data.AcquireOntologyEditLock;
import org.openmetadata.schema.api.data.ApplyOntologyChangeSet;
import org.openmetadata.schema.api.data.CreateOntologyChangeSet;
import org.openmetadata.schema.api.data.OntologyChangeSetCommand;
import org.openmetadata.schema.api.data.UpdateOntologyChangeSet;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyChangeSet;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.entity.data.OntologyShape;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.OntologyBindingChange;
import org.openmetadata.schema.type.OntologyChangeEvidence;
import org.openmetadata.schema.type.OntologyChangeEvidenceKind;
import org.openmetadata.schema.type.OntologyChangeOperation;
import org.openmetadata.schema.type.OntologyChangeOperationState;
import org.openmetadata.schema.type.OntologyChangeOperationType;
import org.openmetadata.schema.type.OntologyColumnBindingChange;
import org.openmetadata.schema.type.OntologyConceptType;
import org.openmetadata.schema.type.OntologyEditLeaseToken;
import org.openmetadata.schema.type.OntologyEditLock;
import org.openmetadata.schema.type.OntologyJoinChange;
import org.openmetadata.schema.type.OntologyJoinColumnPair;
import org.openmetadata.schema.type.OntologyPropertyKind;
import org.openmetadata.schema.type.OntologyShapeConstraint;
import org.openmetadata.schema.type.OntologyShapeSeverity;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.OpenMetadataException;

/** REST helpers shared by the tests of change sets that carry table bindings, shapes and evidence. */
final class OntologyDraftFixtures {
  static final String CHANGE_SETS = "/v1/ontologyChangeSets";
  private static final URI XSD_STRING = URI.create("http://www.w3.org/2001/XMLSchema#string");
  private static final String CHANGE_SET = "ontologyChangeSet";
  private static final String EVERY_RESOURCE = "All";
  private static final int LEASE_SECONDS = 60;

  private OntologyDraftFixtures() {}

  /**
   * A caller who holds every right on every resource but one. The tests give a role that denies
   * the right under test, so a refusal can come from that right alone.
   */
  static OpenMetadataClient callerWithout(
      final RdfAccessFixtures fixtures,
      final MetadataOperation denied,
      final String resource,
      final String condition) {
    return OntologyBindingFixtures.client(tokenWithout(fixtures, denied, resource, condition));
  }

  /** The token of such a caller, for a request that no SDK client sends. */
  static String tokenWithout(
      final RdfAccessFixtures fixtures,
      final MetadataOperation denied,
      final String resource,
      final String condition) {
    final var everything = fixtures.allowRole(MetadataOperation.ALL, EVERY_RESOURCE);
    final var without = fixtures.denyRole(denied, resource, condition);
    return fixtures.userToken("caller", List.of(everything.getId(), without.getId()));
  }

  static OntologyChangeSet draft(
      final OpenMetadataClient author,
      final TestNamespace ns,
      final Ontology ontology,
      final OntologyChangeOperation... operations) {
    return ns.trackRoot(
        CHANGE_SET,
        author
            .ontologyChangeSets()
            .create(
                new CreateOntologyChangeSet()
                    .withName(ns.prefix("draft") + UUID.randomUUID())
                    .withDisplayName("Proposed mapping")
                    .withDescription("Definitions with the tables that hold them")
                    .withOntology(ontology.getFullyQualifiedName())
                    .withBaseWorkingRevision(workingRevision(ontology))
                    .withOperations(List.of(operations))));
  }

  static long workingRevision(final Ontology ontology) {
    return admin().ontologies().state(ontology.getId()).getWorkingRevision();
  }

  /** The lease that every command on a draft carries. One caller holds one lease on a draft. */
  static OntologyEditLeaseToken lease(
      final OpenMetadataClient caller, final OntologyChangeSet draft) {
    final OntologyEditLock lock =
        caller
            .ontologyEditLocks()
            .acquire(
                new AcquireOntologyEditLock()
                    .withResourceType(CHANGE_SET)
                    .withResourceId(draft.getId())
                    .withSessionId(UUID.randomUUID().toString())
                    .withLeaseSeconds(LEASE_SECONDS));
    return new OntologyEditLeaseToken()
        .withSessionId(lock.getSessionId())
        .withVersion(lock.getVersion());
  }

  /**
   * Applies under a lease of the caller's own. A refused apply keeps its lease, so this gives the
   * lease up before it reports the refusal and another caller can apply the same draft.
   */
  static OntologyChangeSet apply(final OpenMetadataClient caller, final OntologyChangeSet draft) {
    final OntologyEditLeaseToken lease = lease(caller, draft);
    try {
      return apply(caller, draft, lease);
    } catch (final OpenMetadataException refused) {
      release(caller, draft, lease);
      throw refused;
    }
  }

  static OntologyChangeSet apply(
      final OpenMetadataClient caller,
      final OntologyChangeSet draft,
      final OntologyEditLeaseToken lease) {
    return caller
        .ontologyChangeSets()
        .apply(draft.getId(), new ApplyOntologyChangeSet().withLease(lease));
  }

  static void release(
      final OpenMetadataClient caller,
      final OntologyChangeSet draft,
      final OntologyEditLeaseToken lease) {
    caller.ontologyEditLocks().release(CHANGE_SET, draft.getId(), lease.getSessionId());
  }

  /** Replaces the operations of a draft and leaves every one of them active. */
  static OntologyChangeSet replaceOperations(
      final OpenMetadataClient caller,
      final OntologyChangeSet draft,
      final OntologyEditLeaseToken lease,
      final List<OntologyChangeOperation> operations) {
    return caller
        .ontologyChangeSets()
        .replaceOperations(
            draft.getId(),
            new UpdateOntologyChangeSet()
                .withLease(lease)
                .withOperations(operations)
                .withUndoCursor(operations.size()));
  }

  static OntologyChangeSet discard(final OpenMetadataClient caller, final OntologyChangeSet draft) {
    return caller
        .ontologyChangeSets()
        .discard(draft.getId(), new OntologyChangeSetCommand().withLease(lease(caller, draft)));
  }

  static String path(final OntologyChangeSet draft) {
    return CHANGE_SETS + "/" + draft.getId();
  }

  static OntologyChangeSet read(final OpenMetadataClient reader, final OntologyChangeSet draft) {
    return reader.ontologyChangeSets().get(draft.getId().toString());
  }

  static OntologyChangeOperation creates(final OntologyConcept concept) {
    return operation(OntologyChangeOperationType.UPSERT_CONCEPT).withConcept(concept);
  }

  static OntologyChangeOperation creates(final OntologyProperty property) {
    return operation(OntologyChangeOperationType.UPSERT_PROPERTY).withProperty(property);
  }

  static OntologyChangeOperation creates(final OntologyShape shape) {
    return operation(OntologyChangeOperationType.UPSERT_SHAPE).withShape(shape);
  }

  static OntologyChangeOperation binds(final OntologyBindingChange binding) {
    return operation(OntologyChangeOperationType.UPSERT_BINDING).withBinding(binding);
  }

  private static OntologyChangeOperation operation(final OntologyChangeOperationType type) {
    return new OntologyChangeOperation()
        .withId(UUID.randomUUID())
        .withOperationType(type)
        .withState(OntologyChangeOperationState.ACTIVE);
  }

  /** A class that a draft proposes and that the ontology does not declare yet. */
  static OntologyConcept proposedClass(final Ontology ontology, final String name, final URI iri) {
    return new OntologyConcept()
        .withId(UUID.randomUUID())
        .withName(name)
        .withFullyQualifiedName(ontology.getFullyQualifiedName() + "." + name)
        .withOntology(ontology.getEntityReference())
        .withIri(iri)
        .withConceptType(OntologyConceptType.OWL_CLASS)
        .withVersion(0.1);
  }

  static OntologyProperty proposedDataProperty(
      final Ontology ontology, final String name, final URI iri, final URI domain) {
    return new OntologyProperty()
        .withId(UUID.randomUUID())
        .withName(name)
        .withFullyQualifiedName(ontology.getFullyQualifiedName() + "." + name)
        .withOntology(ontology.getEntityReference())
        .withIri(iri)
        .withKind(OntologyPropertyKind.DATA)
        .withDomain(List.of(domain))
        .withRange(List.of(XSD_STRING))
        .withVersion(0.1);
  }

  /** A shape that requires at least one value of {@code path} on every record of the class. */
  static OntologyShape proposedShape(
      final Ontology ontology, final String name, final URI targetClass, final URI path) {
    return new OntologyShape()
        .withId(UUID.randomUUID())
        .withName(name)
        .withDisplayName(name)
        .withDescription("Every record states the value")
        .withFullyQualifiedName(ontology.getFullyQualifiedName() + "." + name)
        .withOntology(ontology.getEntityReference())
        .withTargetConcept(targetClass)
        .withSeverity(OntologyShapeSeverity.VIOLATION)
        .withConstraints(
            List.of(new OntologyShapeConstraint().withId("stated").withPath(path).withMinCount(1)))
        .withVersion(0.1);
  }

  static OntologyBindingChange bindingOf(final URI classIri, final Table table) {
    return new OntologyBindingChange().withClassIri(classIri).withTableId(table.getId());
  }

  static OntologyColumnBindingChange boundColumn(final URI propertyIri, final String column) {
    return new OntologyColumnBindingChange()
        .withPropertyIri(propertyIri)
        .withColumnPath(List.of(column));
  }

  static OntologyJoinChange joinTo(final Table target, final String child, final String parent) {
    return new OntologyJoinChange()
        .withTargetAssetId(target.getId())
        .withOn(
            List.of(
                new OntologyJoinColumnPair()
                    .withChild(List.of(child))
                    .withParent(List.of(parent))));
  }

  static OntologyChangeEvidence evidence(final Table table, final OntologyChangeEvidenceKind kind) {
    return new OntologyChangeEvidence().withTableId(table.getId()).withKind(kind);
  }

  /** The refusal of a request, which must answer {@code status} with {@code message} in its text. */
  static OpenMetadataException assertRefused(
      final int status, final String message, final Runnable request) {
    final var refused = assertThrows(OpenMetadataException.class, request::run);
    assertEquals(status, refused.getStatusCode(), refused::getMessage);
    assertTrue(
        refused.getMessage().contains(message),
        () -> "expects '" + message + "' in " + refused.getMessage());
    return refused;
  }

  static void assertNotFound(final Runnable read) {
    assertEquals(404, assertThrows(OpenMetadataException.class, read::run).getStatusCode());
  }
}
