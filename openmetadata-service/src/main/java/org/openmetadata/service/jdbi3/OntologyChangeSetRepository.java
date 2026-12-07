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

package org.openmetadata.service.jdbi3;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.service.util.EntityUtil.objectMatch;

import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.core.UriInfo;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.OntologyChangeSet;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.OntologyChangeApplicationResult;
import org.openmetadata.schema.type.OntologyChangeOperation;
import org.openmetadata.schema.type.OntologyChangeOperationType;
import org.openmetadata.schema.type.OntologyChangeSetState;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.type.change.ChangeSource;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.ontology.OntologyChangeApplicationService;
import org.openmetadata.service.ontology.OntologyChangeEvidenceView;
import org.openmetadata.service.ontology.OntologyChangeSetValidator;
import org.openmetadata.service.ontology.OntologyDraftNarrowing;
import org.openmetadata.service.ontology.OntologyPackCatalog;
import org.openmetadata.service.ontology.OntologyPackInstallations;
import org.openmetadata.service.resources.ontology.OntologyChangeSetResource;
import org.openmetadata.service.util.EntityUtil.Fields;
import org.openmetadata.service.util.EntityUtil.RelationIncludes;
import org.openmetadata.service.util.RestUtil.PutResponse;

@Repository
public class OntologyChangeSetRepository extends EntityRepository<OntologyChangeSet> {
  private static final String OPERATIONS_FIELD = "operations";
  private static final List<StoredParentReference<OntologyChangeSet>> STORED_PARENT_REFERENCES =
      List.of(
          new StoredParentReference<>(
              OntologyChangeSet::getOntology, OntologyChangeSet::setOntology));

  private static final String UPDATE_FIELDS =
      "operations,undoCursor,state,reviewTask,applicationResult";

  public OntologyChangeSetRepository() {
    super(
        OntologyChangeSetResource.COLLECTION_PATH,
        Entity.ONTOLOGY_CHANGE_SET,
        OntologyChangeSet.class,
        Entity.getCollectionDAO().ontologyChangeSetDAO(),
        UPDATE_FIELDS,
        UPDATE_FIELDS);
  }

  @Override
  protected EntityReference getParentReference(final OntologyChangeSet entity) {
    return entity.getOntology();
  }

  @Override
  protected String getInheritableFields(final String parentType) {
    return Entity.ONTOLOGY.equals(parentType) ? "owners" : super.getInheritableFields(parentType);
  }

  @Override
  public EntityInterface<?> getParentEntity(final OntologyChangeSet entity, final String fields) {
    return entity.getOntology() == null
        ? null
        : Entity.getEntity(entity.getOntology(), fields, Include.ALL);
  }

  @Override
  protected void applyInheritance(
      final OntologyChangeSet entity, final Fields fields, final EntityInterface<?> parent) {
    if (entity.getOntology() != null) {
      inheritOwners(entity, fields, parent);
    } else {
      super.applyInheritance(entity, fields, parent);
    }
  }

  /**
   * The schema masks {@code operations} so that no change event holds them. A version of the draft
   * is its content, and the resource that serves it asks the draft read right.
   */
  @Override
  protected List<String> getMaskedFieldsShownInHistory() {
    return List.of(OPERATIONS_FIELD);
  }

  @Override
  public void setFields(
      final OntologyChangeSet entity,
      final Fields fields,
      final RelationIncludes relationIncludes) {}

  @Override
  public void clearFields(final OntologyChangeSet entity, final Fields fields) {}

  @Override
  public void prepare(final OntologyChangeSet entity, final boolean update) {
    entity.setFullyQualifiedName(entity.getName());
    entity.setState(entity.getState() == null ? OntologyChangeSetState.DRAFT : entity.getState());
    if (entity.getUpdatedAt() == null) {
      entity.setUpdatedAt(System.currentTimeMillis());
    }
    OntologyChangeSetValidator.normalizeAndValidate(entity);
    if (!update) {
      OntologyPackInstallations.requireCurrent(OntologyPackCatalog.bundled(), entity);
    }
    // Discarding must always succeed: a draft whose glossary was deleted, or whose planned
    // glossary has since been created elsewhere, would otherwise be impossible to clean up.
    if (entity.getState() != OntologyChangeSetState.DISCARDED) {
      if (entity.getOntology() != null) {
        entity.setOntology(
            Entity.getEntityReferenceById(
                Entity.ONTOLOGY, entity.getOntology().getId(), Include.NON_DELETED));
      } else {
        entity.setGlossaries(validateGlossaries(entity, update));
      }
    }
    validateStateResult(entity);
  }

  private static List<EntityReference> validateGlossaries(
      final OntologyChangeSet changeSet, final boolean update) {
    final Set<UUID> glossaryIds = new HashSet<>();
    final List<EntityReference> glossaries =
        listOrEmpty(changeSet.getGlossaries()).stream()
            .map(reference -> validateGlossary(changeSet, reference, update))
            .toList();
    if (glossaries.isEmpty()
        || glossaries.stream().anyMatch(ref -> !glossaryIds.add(ref.getId()))) {
      throw new BadRequestException("Ontology change sets require unique editable glossaries");
    }
    return glossaries;
  }

  private static EntityReference validateGlossary(
      final OntologyChangeSet changeSet, final EntityReference reference, final boolean update) {
    final Glossary planned = plannedGlossary(changeSet, reference.getId());
    if (planned == null) {
      return resolveGlossary(reference).getEntityReference();
    }
    if (!planned.getFullyQualifiedName().equals(reference.getFullyQualifiedName())
        || !planned.getName().equals(planned.getFullyQualifiedName())) {
      throw new BadRequestException("Planned glossary scope does not match its create operation");
    }
    // Only a new draft must not plan an existing glossary. Once saved, the name may be taken by
    // another draft's apply; the executor then fails this draft's apply, and it stays discardable.
    if (!update) {
      requireGlossaryNameAvailable(planned);
    }
    return planned.getEntityReference();
  }

  private static void requireGlossaryNameAvailable(final Glossary planned) {
    final GlossaryRepository repository =
        (GlossaryRepository) Entity.getEntityRepository(Entity.GLOSSARY);
    final boolean isTaken =
        repository
            .getByNameOrNull(
                null, planned.getFullyQualifiedName(), repository.getFields(""), Include.ALL, false)
            .isPresent();
    if (isTaken) {
      throw new BadRequestException("Glossary already exists: " + planned.getFullyQualifiedName());
    }
  }

  private static Glossary plannedGlossary(
      final OntologyChangeSet changeSet, final UUID glossaryId) {
    return listOrEmpty(changeSet.getOperations()).stream()
        .map(OntologyChangeOperation::getGlossary)
        .filter(glossary -> glossary != null && glossary.getId().equals(glossaryId))
        .findFirst()
        .orElse(null);
  }

  private static Glossary resolveGlossary(final EntityReference reference) {
    if (reference.getId() != null) {
      return Entity.getEntity(Entity.GLOSSARY, reference.getId(), "", Include.NON_DELETED);
    }
    return Entity.getEntityByName(
        Entity.GLOSSARY, reference.getFullyQualifiedName(), "", Include.NON_DELETED);
  }

  private static void validateStateResult(final OntologyChangeSet entity) {
    final OntologyChangeApplicationResult result = entity.getApplicationResult();
    if (entity.getState() == OntologyChangeSetState.APPLIED
        && (result == null || !Integer.valueOf(0).equals(result.getOperationsFailed()))) {
      throw new BadRequestException(
          "An applied ontology change set requires a successful application result");
    }
    if (entity.getState() == OntologyChangeSetState.APPLY_FAILED && result == null) {
      throw new BadRequestException("A failed ontology change set requires an application result");
    }
  }

  @Override
  public void storeEntity(final OntologyChangeSet entity, final boolean update) {
    store(entity, update);
  }

  @Override
  public void storeRelationships(final OntologyChangeSet entity) {
    if (entity.getOntology() != null) {
      addRelationship(
          entity.getOntology().getId(),
          entity.getId(),
          Entity.ONTOLOGY,
          Entity.ONTOLOGY_CHANGE_SET,
          Relationship.CONTAINS);
    }
    for (final EntityReference glossary : listOrEmpty(entity.getGlossaries())) {
      // A glossary the draft plans to create does not exist yet; it is linked once applied.
      if (plannedGlossary(entity, glossary.getId()) == null) {
        storeGlossaryRelationship(entity, glossary);
      }
    }
    storeSourceMemoryRelationships(entity);
  }

  private void storeGlossaryRelationship(
      final OntologyChangeSet changeSet, final EntityReference glossary) {
    addRelationship(
        glossary.getId(),
        changeSet.getId(),
        Entity.GLOSSARY,
        Entity.ONTOLOGY_CHANGE_SET,
        Relationship.CONTAINS);
  }

  private void storePlannedGlossaryRelationships(final OntologyChangeSet changeSet) {
    for (final OntologyChangeOperation operation :
        changeSet.getOperations().subList(0, changeSet.getUndoCursor())) {
      if (operation.getOperationType() == OntologyChangeOperationType.CREATE_GLOSSARY) {
        storeGlossaryRelationship(changeSet, operation.getGlossary().getEntityReference());
      }
    }
  }

  // Indexed edges let a memory find its open drafts without scanning every draft's operations.
  private void storeSourceMemoryRelationships(final OntologyChangeSet changeSet) {
    for (final UUID memoryId : sourceMemoryIds(changeSet)) {
      if (ContextMemoryRepository.memoryExists(memoryId)) {
        addRelationship(
            changeSet.getId(),
            memoryId,
            Entity.ONTOLOGY_CHANGE_SET,
            Entity.CONTEXT_MEMORY,
            Relationship.DERIVED_FROM);
      }
    }
  }

  private static Set<UUID> sourceMemoryIds(final OntologyChangeSet changeSet) {
    final Set<UUID> memoryIds = new LinkedHashSet<>();
    for (final OntologyChangeOperation operation : listOrEmpty(changeSet.getOperations())) {
      if (operation.getSourceMemoryIds() != null) {
        memoryIds.addAll(operation.getSourceMemoryIds());
      }
    }
    return memoryIds;
  }

  public PutResponse<OntologyChangeSet> replaceOperations(
      final UriInfo uriInfo,
      final String user,
      final UUID id,
      final List<OntologyChangeOperation> operations,
      final int undoCursor) {
    final OntologyChangeSet updated = editableCopy(id);
    final List<OntologyChangeOperation> stored = updated.getOperations();
    updated.setOperations(operations);
    updated.setUndoCursor(undoCursor);
    return persist(
        uriInfo,
        updated,
        user,
        () ->
            OntologyDraftNarrowing.requireNoLostClasses(
                updated, stored, OntologyChangeApplicationService::declaredConcepts));
  }

  public PutResponse<OntologyChangeSet> moveCursor(
      final UriInfo uriInfo, final String user, final UUID id, final int delta) {
    final OntologyChangeSet updated = editableCopy(id);
    final int cursor = updated.getUndoCursor() + delta;
    updated.setUndoCursor(cursor);
    return persist(uriInfo, updated, user);
  }

  public PutResponse<OntologyChangeSet> transition(
      final UriInfo uriInfo,
      final String user,
      final UUID id,
      final OntologyChangeSetState state,
      final OntologyChangeApplicationResult result) {
    final OntologyChangeSet updated = copy(id);
    validateTransition(updated.getState(), state);
    updated.setState(state);
    updated.setApplicationResult(result);
    return persist(uriInfo, updated, user);
  }

  private PutResponse<OntologyChangeSet> persist(
      final UriInfo uriInfo, final OntologyChangeSet updated, final String user) {
    return persist(uriInfo, updated, user, () -> {});
  }

  // The check runs once the replacement is validated, so a malformed set reports its own error.
  private PutResponse<OntologyChangeSet> persist(
      final UriInfo uriInfo,
      final OntologyChangeSet updated,
      final String user,
      final Runnable requirement) {
    prepareInternal(updated, true);
    requirement.run();
    return createOrUpdate(uriInfo, updated, user);
  }

  private OntologyChangeSet editableCopy(final UUID id) {
    final OntologyChangeSet changeSet = copy(id);
    if (changeSet.getState() != OntologyChangeSetState.DRAFT
        && changeSet.getState() != OntologyChangeSetState.APPLY_FAILED) {
      throw new BadRequestException(
          "Ontology change set '" + id + "' is not editable in state " + changeSet.getState());
    }
    return changeSet;
  }

  private OntologyChangeSet copy(final UUID id) {
    final OntologyChangeSet current =
        get(null, id, getFields(UPDATE_FIELDS), Include.NON_DELETED, false);
    return JsonUtils.deepCopy(current, OntologyChangeSet.class);
  }

  private static void validateTransition(
      final OntologyChangeSetState original, final OntologyChangeSetState updated) {
    final boolean isAllowed =
        switch (original) {
          case DRAFT -> Set.of(
                  OntologyChangeSetState.SUBMITTED,
                  OntologyChangeSetState.APPLIED,
                  OntologyChangeSetState.APPLY_FAILED,
                  OntologyChangeSetState.DISCARDED)
              .contains(updated);
          case SUBMITTED -> Set.of(
                  OntologyChangeSetState.APPLIED,
                  OntologyChangeSetState.APPLY_FAILED,
                  OntologyChangeSetState.DISCARDED)
              .contains(updated);
          case APPLY_FAILED -> Set.of(
                  OntologyChangeSetState.DRAFT,
                  OntologyChangeSetState.APPLIED,
                  OntologyChangeSetState.APPLY_FAILED,
                  OntologyChangeSetState.DISCARDED)
              .contains(updated);
          case APPLIED, DISCARDED -> false;
        };
    if (!isAllowed) {
      throw new BadRequestException(
          "Ontology change set transition from " + original + " to " + updated + " is not allowed");
    }
  }

  @Override
  public EntityUpdater getUpdater(
      final OntologyChangeSet original,
      final OntologyChangeSet updated,
      final Operation operation,
      final ChangeSource changeSource) {
    return new OntologyChangeSetUpdater(original, updated, operation);
  }

  public class OntologyChangeSetUpdater extends EntityUpdater {
    OntologyChangeSetUpdater(
        final OntologyChangeSet original,
        final OntologyChangeSet updated,
        final Operation operation) {
      super(original, updated, operation);
    }

    @Override
    public void entitySpecificUpdate(final boolean consolidatingChanges) {
      if (!listOrEmpty(original.getGlossaries()).equals(listOrEmpty(updated.getGlossaries()))
          || !Objects.equals(
              original.getOntology() == null ? null : original.getOntology().getId(),
              updated.getOntology() == null ? null : updated.getOntology().getId())
          || !Objects.equals(original.getBaseWorkingRevision(), updated.getBaseWorkingRevision())
          || !Objects.equals(original.getSourcePack(), updated.getSourcePack())) {
        throw new BadRequestException("Ontology change set scope is immutable");
      }
      if (updated.getState() == OntologyChangeSetState.APPLIED
          && original.getState() != OntologyChangeSetState.APPLIED) {
        storePlannedGlossaryRelationships(updated);
      }
      if (!sourceMemoryIds(original).equals(sourceMemoryIds(updated))) {
        deleteFrom(
            updated.getId(),
            Entity.ONTOLOGY_CHANGE_SET,
            Relationship.DERIVED_FROM,
            Entity.CONTEXT_MEMORY);
        storeSourceMemoryRelationships(updated);
      }
      recordOperations();
      recordChange("undoCursor", original.getUndoCursor(), updated.getUndoCursor());
      recordChange("state", original.getState(), updated.getState());
      recordChange("reviewTask", original.getReviewTask(), updated.getReviewTask());
      recordChange(
          "applicationResult", original.getApplicationResult(), updated.getApplicationResult());
    }

    /**
     * A recorded change is read with every version and travels in change events, and neither has a
     * single reader to decide the tables of the evidence for. So it holds the operations without
     * their evidence, and an edit that changes evidence alone is stored without a new version.
     */
    private void recordOperations() {
      recordChange(
          OPERATIONS_FIELD,
          OntologyChangeEvidenceView.withoutEvidence(original.getOperations()),
          OntologyChangeEvidenceView.withoutEvidence(updated.getOperations()),
          true);
      recordChange(
          OPERATIONS_FIELD,
          original.getOperations(),
          updated.getOperations(),
          false,
          objectMatch,
          false);
    }
  }

  @Override
  protected List<StoredParentReference<OntologyChangeSet>> getStoredParentReferences() {
    return STORED_PARENT_REFERENCES;
  }
}
