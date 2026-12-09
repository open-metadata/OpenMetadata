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

import jakarta.ws.rs.BadRequestException;
import java.net.URI;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.openmetadata.schema.entity.data.OntologyChangeSet;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.type.OntologyBindingChange;
import org.openmetadata.schema.type.OntologyChangeOperation;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.PreconditionFailedException;
import org.openmetadata.service.jdbi3.OntologyConceptBindingStore;
import org.openmetadata.service.ontology.OntologyChangeOperationExecutor.OperationOutcome;
import org.openmetadata.service.ontology.OntologyConceptBindingService.Access;
import org.openmetadata.service.ontology.OntologyConceptBindingService.RevisionGuard;
import org.openmetadata.service.security.Authorizer;

/**
 * Applies the binding operations of a change set. Each one goes through the write path of the
 * bindings API as the caller who applies the set, inside the transaction and under the ontology
 * lock that the apply already holds, so it can name a class and properties that earlier operations
 * of the same set created. A refusal leaves that transaction as the bindings API would answer it.
 */
public final class OntologyBindingChangeExecutor {
  private final OntologyConceptBindingService bindings;
  private final OntologyConceptBindingStore store;

  public OntologyBindingChangeExecutor(
      final OntologyConceptBindingService bindings, final OntologyConceptBindingStore store) {
    this.bindings = bindings;
    this.store = store;
  }

  /** The write path the bindings API uses, deciding rights with the given authorizer. */
  public static OntologyBindingChangeExecutor production(final Authorizer authorizer) {
    final OntologyConceptBindingStore store =
        new OntologyConceptBindingStore(
            Entity.getCollectionDAO(), OntologyConceptBindingStore.registeredAssetTables());
    return new OntologyBindingChangeExecutor(
        new OntologyConceptBindingService(store, authorizer, Entity::getEntityRepository), store);
  }

  /**
   * Starts the binding writes of one attempt to apply a set as {@code caller}. A set is built
   * against the bindings it read, so the attempt keeps the binding revision each class had before
   * it wrote to that class and judges every operation on the class against that revision. The
   * set's own earlier writes to a class therefore never make its later ones stale.
   */
  public Function<OntologyChangeOperation, OperationOutcome> attempt(
      final Access caller, final OntologyChangeSet changeSet) {
    final Attempt attempt = new Attempt(caller, changeSet, new HashMap<>());
    return operation -> execute(attempt, operation);
  }

  /** A binding operation is only ever part of a set that an ontology scopes. */
  private record Attempt(
      Access caller, OntologyChangeSet changeSet, Map<UUID, Long> revisionsBefore) {
    private UUID ontologyId() {
      return changeSet.getOntology().getId();
    }
  }

  private OperationOutcome execute(final Attempt attempt, final OntologyChangeOperation operation) {
    final OntologyBindingChange change = operation.getBinding();
    final OntologyConcept concept = requireClass(attempt.ontologyId(), operation);
    final Function<URI, UUID> propertyIds = requireProperties(attempt.ontologyId(), operation);
    bindings.replace(
        attempt.caller(),
        concept.getId(),
        OntologyBindingChanges.assetBinding(
            change, propertyIds, OntologyDeclaredJoins.forSourceTable(change.getTableId())),
        revisionGuard(operation, concept.getId(), attempt.revisionsBefore()));
    return new OperationOutcome(concept.getEntityReference(), null);
  }

  private OntologyConcept requireClass(
      final UUID ontologyId, final OntologyChangeOperation operation) {
    final URI iri = operation.getBinding().getClassIri();
    return store.liveConcepts(ontologyId, List.of(iri)).stream()
        .filter(concept -> iri.toString().equals(concept.getIri().toString()))
        .findFirst()
        .orElseThrow(() -> undeclared(operation, "class", iri));
  }

  private Function<URI, UUID> requireProperties(
      final UUID ontologyId, final OntologyChangeOperation operation) {
    final List<URI> iris = OntologyBindingChanges.propertyIris(operation.getBinding());
    final Map<String, UUID> declared =
        store.liveProperties(ontologyId, iris).stream()
            .collect(
                Collectors.toMap(
                    property -> property.getIri().toString(),
                    OntologyProperty::getId,
                    (first, second) -> first));
    iris.stream()
        .filter(iri -> !declared.containsKey(iri.toString()))
        .findFirst()
        .ifPresent(
            iri -> {
              throw undeclared(operation, "property", iri);
            });
    return iri -> declared.get(iri.toString());
  }

  private static BadRequestException undeclared(
      final OntologyChangeOperation operation, final String kind, final URI iri) {
    return new BadRequestException(
        "Ontology operation '"
            + operation.getId()
            + "' needs the "
            + kind
            + " "
            + iri
            + ", which the ontology does not declare");
  }

  /**
   * An operation that carries a revision was built against that revision of the class. One that
   * carries none was built when the table was not yet bound to the class. Either way a class whose
   * bindings another writer has changed since answers 412 and names the binding, so a client can
   * rebuild that one operation. The first changed write of an attempt to a class records the
   * revision the class had before the attempt in {@code revisionsBefore}.
   */
  static RevisionGuard revisionGuard(
      final OntologyChangeOperation operation,
      final UUID conceptId,
      final Map<UUID, Long> revisionsBefore) {
    final Long built = OntologyBindingChanges.builtAgainst(operation);
    return (current, existing) -> {
      final long before = revisionsBefore.computeIfAbsent(conceptId, ignored -> current);
      final boolean stale = built == null ? existing != null : built != before;
      if (stale) {
        throw new PreconditionFailedException(staleMessage(operation, built, before));
      }
      return OntologyBindingRules.nextRevision(current, current);
    };
  }

  private static String staleMessage(
      final OntologyChangeOperation operation, final Long built, final long before) {
    final OntologyBindingChange change = operation.getBinding();
    return "The binding of class "
        + change.getClassIri()
        + " to table "
        + change.getTableId()
        + " changed since operation '"
        + operation.getId()
        + "' was built: the operation carries "
        + (built == null ? "no binding revision" : "binding revision " + built)
        + " and the class is at binding revision "
        + before;
  }
}
