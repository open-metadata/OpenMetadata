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

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import jakarta.ws.rs.BadRequestException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.openmetadata.schema.entity.data.OntologyChangeSet;
import org.openmetadata.schema.type.OntologyChangeOperation;
import org.openmetadata.schema.type.OntologyChangeOperationState;
import org.openmetadata.schema.type.OntologyChangeOperationType;

public final class OntologyChangeSetValidator {
  private OntologyChangeSetValidator() {}

  public static void normalizeAndValidate(final OntologyChangeSet changeSet) {
    final List<OntologyChangeOperation> operations =
        List.copyOf(listOrEmpty(changeSet.getOperations()));
    final int cursor =
        changeSet.getUndoCursor() == null ? operations.size() : changeSet.getUndoCursor();
    if (cursor < 0 || cursor > operations.size()) {
      throw new BadRequestException(
          "Ontology change set undoCursor must be between 0 and " + operations.size());
    }
    if (changeSet.getOntology() != null) {
      NativeOntologyChanges.validate(changeSet, cursor);
    } else {
      validateOperations(operations, cursor, plannedTermIds(operations));
    }
    operations.forEach(OntologyChangeSetValidator::normalizeSupport);
    changeSet.setOperations(operations);
    changeSet.setUndoCursor(cursor);
  }

  /**
   * What an operation may carry beside its payload. A basis says where a shape comes from, so only
   * a shape operation takes one. The count of withheld evidence belongs to a read and is dropped,
   * so it is never stored. An empty evidence list is stored as no evidence, so the two never
   * differ in a recorded change.
   */
  private static void normalizeSupport(final OntologyChangeOperation operation) {
    if (operation.getBasis() != null
        && operation.getOperationType() != OntologyChangeOperationType.UPSERT_SHAPE) {
      throw invalid(operation, "only a shape operation carries a basis");
    }
    final boolean incomplete =
        listOrEmpty(operation.getEvidence()).stream()
            .anyMatch(
                entry -> entry == null || entry.getTableId() == null || entry.getKind() == null);
    if (incomplete) {
      throw invalid(operation, "every evidence entry names a table and a kind");
    }
    if (listOrEmpty(operation.getEvidence()).isEmpty()) {
      operation.setEvidence(null);
    }
    operation.setWithheldEvidenceCount(null);
  }

  private static void validateOperations(
      final List<OntologyChangeOperation> operations,
      final int cursor,
      final Set<UUID> plannedTermIds) {
    final Set<UUID> operationIds = new HashSet<>();
    final Set<UUID> availablePlannedTerms = new HashSet<>();
    final Set<UUID> availablePlannedGlossaries = new HashSet<>();
    final Set<UUID> plannedGlossaryIds = plannedGlossaryIds(operations);
    for (int index = 0; index < operations.size(); index++) {
      final OntologyChangeOperation operation = operations.get(index);
      validateOperation(operation, operationIds, plannedTermIds, availablePlannedTerms);
      validatePlannedGlossaryReference(operation, plannedGlossaryIds, availablePlannedGlossaries);
      operation.setState(
          index < cursor
              ? OntologyChangeOperationState.ACTIVE
              : OntologyChangeOperationState.UNDONE);
      makeCreatedTermAvailable(operation, availablePlannedTerms);
      if (operation.getOperationType() == OntologyChangeOperationType.CREATE_GLOSSARY
          && !availablePlannedGlossaries.add(operation.getGlossary().getId())) {
        throw invalid(operation, "glossary id is created more than once");
      }
    }
  }

  private static void validatePlannedGlossaryReference(
      final OntologyChangeOperation operation,
      final Set<UUID> plannedGlossaries,
      final Set<UUID> availableGlossaries) {
    if (operation.getOperationType() == OntologyChangeOperationType.CREATE_TERM
        && operation.getTerm().getGlossary() != null) {
      final UUID glossaryId = operation.getTerm().getGlossary().getId();
      if (glossaryId == null
          || (plannedGlossaries.contains(glossaryId)
              && !availableGlossaries.contains(glossaryId))) {
        throw invalid(operation, "term glossary must exist or be created earlier");
      }
    }
  }

  private static Set<UUID> plannedGlossaryIds(final List<OntologyChangeOperation> operations) {
    final Set<UUID> ids = new HashSet<>();
    for (final OntologyChangeOperation operation : operations) {
      if (operation != null
          && operation.getOperationType() == OntologyChangeOperationType.CREATE_GLOSSARY
          && operation.getGlossary() != null
          && operation.getGlossary().getId() != null) {
        ids.add(operation.getGlossary().getId());
      }
    }
    return ids;
  }

  private static void validateOperation(
      final OntologyChangeOperation operation,
      final Set<UUID> operationIds,
      final Set<UUID> plannedTermIds,
      final Set<UUID> availablePlannedTerms) {
    if (operation == null || operation.getId() == null || !operationIds.add(operation.getId())) {
      throw new BadRequestException("Every ontology operation requires a unique id");
    }
    if (operation.getOperationType() == null) {
      throw invalid(operation, "operationType is required");
    }
    final PayloadKind expectedPayload = payloadKind(operation.getOperationType());
    validatePayload(operation, expectedPayload);
    validateOptimisticGuard(operation, plannedTermIds);
    validateTargetConsistency(operation);
    validatePlannedReferences(operation, plannedTermIds, availablePlannedTerms);
  }

  private static Set<UUID> plannedTermIds(final List<OntologyChangeOperation> operations) {
    final Set<UUID> termIds = new HashSet<>();
    for (final OntologyChangeOperation operation : operations) {
      if (isCompleteCreateTerm(operation) && !termIds.add(operation.getTerm().getId())) {
        throw invalid(operation, "term id is created more than once");
      }
    }
    return Set.copyOf(termIds);
  }

  private static boolean isCompleteCreateTerm(final OntologyChangeOperation operation) {
    return operation != null
        && operation.getOperationType() == OntologyChangeOperationType.CREATE_TERM
        && operation.getTerm() != null
        && operation.getTerm().getId() != null;
  }

  private static void validatePayload(
      final OntologyChangeOperation operation, final PayloadKind expectedPayload) {
    final int payloadCount = payloadCount(operation);
    final boolean isValid =
        expectedPayload == PayloadKind.NONE
            ? payloadCount == 0
            : payloadCount == 1 && hasPayload(operation, expectedPayload);
    if (!isValid) {
      throw invalid(operation, payloadRequirement(operation.getOperationType(), expectedPayload));
    }
  }

  private static String payloadRequirement(
      final OntologyChangeOperationType operationType, final PayloadKind payloadKind) {
    final String requirement =
        payloadKind == PayloadKind.NONE
            ? "operation " + operationType + " does not accept a payload"
            : "operation " + operationType + " requires exactly one " + payloadKind;
    return requirement;
  }

  static int payloadCount(final OntologyChangeOperation operation) {
    int count = operation.getTerm() == null ? 0 : 1;
    count += operation.getGlossary() == null ? 0 : 1;
    count += operation.getRelationship() == null ? 0 : 1;
    count += operation.getMapping() == null ? 0 : 1;
    count += operation.getAxiom() == null ? 0 : 1;
    count += operation.getConcept() == null ? 0 : 1;
    count += operation.getProperty() == null ? 0 : 1;
    count += operation.getBinding() == null ? 0 : 1;
    count += operation.getShape() == null ? 0 : 1;
    return count;
  }

  private static boolean hasPayload(
      final OntologyChangeOperation operation, final PayloadKind payloadKind) {
    final boolean isPresent =
        switch (payloadKind) {
          case NONE -> false;
          case GLOSSARY -> operation.getGlossary() != null;
          case TERM -> operation.getTerm() != null;
          case RELATIONSHIP -> operation.getRelationship() != null;
          case MAPPING -> operation.getMapping() != null;
        };
    return isPresent;
  }

  private static void validateOptimisticGuard(
      final OntologyChangeOperation operation, final Set<UUID> plannedTermIds) {
    final boolean isCreate =
        operation.getOperationType() == OntologyChangeOperationType.CREATE_TERM
            || operation.getOperationType() == OntologyChangeOperationType.CREATE_GLOSSARY;
    final boolean targetsPlannedTerm =
        operation.getTargetId() != null && plannedTermIds.contains(operation.getTargetId());
    if (isCreate && (operation.getTargetId() != null || operation.getBaseVersion() != null)) {
      throw invalid(operation, "targetId and baseVersion must be absent for create operations");
    }
    if (!isCreate && operation.getTargetId() == null) {
      throw invalid(operation, "targetId is required for non-create operations");
    }
    if (!isCreate && targetsPlannedTerm && operation.getBaseVersion() != null) {
      throw invalid(operation, "baseVersion must be absent for a term created in this change set");
    }
    if (!isCreate && !targetsPlannedTerm && operation.getBaseVersion() == null) {
      throw invalid(operation, "baseVersion is required for an existing target");
    }
  }

  private static void validatePlannedReferences(
      final OntologyChangeOperation operation,
      final Set<UUID> plannedTermIds,
      final Set<UUID> availablePlannedTerms) {
    requirePlannedTermAvailable(
        operation, operation.getTargetId(), plannedTermIds, availablePlannedTerms);
    if (operation.getRelationship() != null) {
      requirePlannedTermAvailable(
          operation,
          operation.getRelationship().getFromTerm().getId(),
          plannedTermIds,
          availablePlannedTerms);
      requirePlannedTermAvailable(
          operation,
          operation.getRelationship().getToTerm().getId(),
          plannedTermIds,
          availablePlannedTerms);
    }
    if (operation.getTerm() != null && operation.getTerm().getParent() != null) {
      requirePlannedTermAvailable(
          operation,
          operation.getTerm().getParent().getId(),
          plannedTermIds,
          availablePlannedTerms);
    }
  }

  private static void requirePlannedTermAvailable(
      final OntologyChangeOperation operation,
      final UUID termId,
      final Set<UUID> plannedTermIds,
      final Set<UUID> availablePlannedTerms) {
    if (termId != null
        && plannedTermIds.contains(termId)
        && !availablePlannedTerms.contains(termId)) {
      throw invalid(operation, "a referenced term must be created by an earlier operation");
    }
  }

  private static void makeCreatedTermAvailable(
      final OntologyChangeOperation operation, final Set<UUID> availablePlannedTerms) {
    if (isCompleteCreateTerm(operation)) {
      availablePlannedTerms.add(operation.getTerm().getId());
    }
  }

  private static void validateTargetConsistency(final OntologyChangeOperation operation) {
    switch (operation.getOperationType()) {
      case CREATE_GLOSSARY -> validateCreatedGlossary(operation);
      case CREATE_TERM -> requireEntityId(operation, operation.getTerm().getId(), "term");
      case UPDATE_TERM -> requireTarget(operation, operation.getTerm().getId(), "updated term");
      case ADD_RELATIONSHIP, UPDATE_RELATIONSHIP, DELETE_RELATIONSHIP -> requireTarget(
          operation, operation.getRelationship().getFromTerm().getId(), "relationship source");
      case UPSERT_AXIOM -> throw invalid(operation, "axioms require an ontology");
      case DELETE_TERM, UPSERT_MAPPING, DELETE_MAPPING, DELETE_AXIOM -> {}
    }
  }

  private static void validateCreatedGlossary(final OntologyChangeOperation operation) {
    requireEntityId(operation, operation.getGlossary().getId(), "glossary");
    if (operation.getGlossary().getName() == null
        || operation.getGlossary().getName().isBlank()
        || operation.getGlossary().getFullyQualifiedName() == null
        || operation.getGlossary().getDescription() == null
        || operation.getGlossary().getDescription().isBlank()) {
      throw invalid(operation, "glossary name, fullyQualifiedName, and description are required");
    }
  }

  private static void requireTarget(
      final OntologyChangeOperation operation, final UUID entityId, final String targetName) {
    requireEntityId(operation, entityId, targetName);
    if (!operation.getTargetId().equals(entityId)) {
      throw invalid(operation, "targetId must match the " + targetName + " id");
    }
  }

  private static void requireEntityId(
      final OntologyChangeOperation operation, final UUID entityId, final String entityName) {
    if (entityId == null) {
      throw invalid(operation, entityName + " id is required");
    }
  }

  private static PayloadKind payloadKind(final OntologyChangeOperationType operationType) {
    final PayloadKind payloadKind =
        switch (operationType) {
          case CREATE_GLOSSARY -> PayloadKind.GLOSSARY;
          case CREATE_TERM, UPDATE_TERM -> PayloadKind.TERM;
          case DELETE_TERM -> PayloadKind.NONE;
          case ADD_RELATIONSHIP, UPDATE_RELATIONSHIP, DELETE_RELATIONSHIP -> PayloadKind
              .RELATIONSHIP;
          case UPSERT_MAPPING, DELETE_MAPPING -> PayloadKind.MAPPING;
          case UPSERT_CONCEPT,
              DELETE_CONCEPT,
              UPSERT_PROPERTY,
              DELETE_PROPERTY,
              UPSERT_AXIOM,
              DELETE_AXIOM -> throw new BadRequestException(
              "Axioms must be authored in an ontology, not a glossary change set");
          case UPSERT_BINDING, UPSERT_SHAPE -> throw new BadRequestException(
              "Bindings and shapes must be authored in an ontology, not a glossary change set");
        };
    return payloadKind;
  }

  static BadRequestException invalid(
      final OntologyChangeOperation operation, final String message) {
    return new BadRequestException(
        "Ontology operation '" + operation.getId() + "' is invalid: " + message);
  }

  private enum PayloadKind {
    NONE,
    GLOSSARY,
    TERM,
    RELATIONSHIP,
    MAPPING
  }
}
