package org.openmetadata.service.jdbi3;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import jakarta.json.JsonPatch;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyRelease;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.OntologyApprovalRule;
import org.openmetadata.schema.type.OntologyPackInstallation;
import org.openmetadata.schema.type.OntologyReference;
import org.openmetadata.schema.type.OntologyState;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.type.change.ChangeSource;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.exception.PreconditionFailedException;
import org.openmetadata.service.exception.TaskStateConflictException;
import org.openmetadata.service.jdbi3.CoreRelationshipDAOs.EntityRelationshipObject;
import org.openmetadata.service.jdbi3.CoreRelationshipDAOs.EntityRelationshipRecord;
import org.openmetadata.service.ontology.OntologyLayerValidator;
import org.openmetadata.service.ontology.OntologyPackInstallations;
import org.openmetadata.service.ontology.OntologyPublicationStatusResolver;
import org.openmetadata.service.search.OntologyTermSearch;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.EntityUtil.Fields;
import org.openmetadata.service.util.EntityUtil.RelationIncludes;
import org.openmetadata.service.util.FreshReadScope;
import org.openmetadata.service.util.PostCommitActionQueue;

@Repository
public class OntologyRepository extends OntologyEntityRepository<Ontology> {
  public static final String COLLECTION_PATH = "/v1/ontologies/";
  private static final String ARCHIVED_REVIEW_COMMENT = "Closed because the ontology was archived";

  private static final String PUBLICATION_STATUS = "publicationStatus";
  private static final String MAPPING_SOURCE = "mappingSource";
  private final OntologyPublicationStatusResolver publication;

  public OntologyRepository() {
    super(
        Entity.ONTOLOGY,
        Ontology.class,
        Entity.getCollectionDAO().ontologyEntityDAO(),
        COLLECTION_PATH,
        "iri,namespace,layer,prefixes,approvalRule");
    fieldFetchers.put(PUBLICATION_STATUS, this::fetchPublicationStatus);
    fieldFetchers.put(MAPPING_SOURCE, this::fetchMappingSources);
    getPatchFields().addField(allowedFields, MAPPING_SOURCE);
    putFields.addField(allowedFields, MAPPING_SOURCE);
    publication = new OntologyPublicationStatusResolver(Entity.getCollectionDAO());
  }

  @Override
  protected void postUpdate(Ontology original, Ontology updated) {
    super.postUpdate(original, updated);
    if (!Objects.equals(original.getOwners(), updated.getOwners())) {
      PostCommitActionQueue.runOrDefer(() -> refreshActiveTerms(updated.getId()));
    }
  }

  private void refreshActiveTerms(UUID ontologyId) {
    final var search = Entity.getSearchRepository();
    if (search != null) {
      final var state = daoCollection.ontologyStateDAO().get(ontologyId);
      if (state != null) {
        search.refreshOntologyTerms(OntologyTermSearch.releaseTerms(state.getActiveReleaseId()));
      }
    }
  }

  @Override
  public void setFields(
      final Ontology entity, final Fields fields, final RelationIncludes includes) {
    fetchPublicationStatus(List.of(entity), fields);
    fetchMappingSources(List.of(entity), fields);
  }

  @Override
  public void clearFields(final Ontology entity, final Fields fields) {
    if (!fields.contains(PUBLICATION_STATUS)) {
      entity.setPublicationStatus(null);
    }
    if (!fields.contains(MAPPING_SOURCE)) {
      entity.setMappingSource(null);
    }
  }

  @Override
  protected void validatePatch(
      final Ontology original, final Ontology updated, final JsonPatch patch) {
    super.validatePatch(original, updated, patch);
    if (!Objects.equals(original.getInstalledPacks(), updated.getInstalledPacks())) {
      throw new BadRequestException(
          "installedPacks is recorded by the server when a library pack installs");
    }
    if (JsonUtils.extractPatchedFields(patch).contains(PUBLICATION_STATUS)) {
      throw new BadRequestException(
          "Ontology publicationStatus is derived by the server from ontology releases");
    }
  }

  /** The mapping source is a relationship row, so a renamed or deleted database is never stale. */
  @Override
  protected List<String> getFieldsStrippedFromStorageJson() {
    return List.of(PUBLICATION_STATUS, MAPPING_SOURCE);
  }

  @Override
  protected List<String> getFieldsHiddenFromHistory() {
    return List.of(PUBLICATION_STATUS);
  }

  private void fetchPublicationStatus(final List<Ontology> ontologies, final Fields fields) {
    if (fields.contains(PUBLICATION_STATUS) && !ontologies.isEmpty()) {
      final var resolved = publication.resolve(ontologies);
      ontologies.forEach(ontology -> ontology.setPublicationStatus(resolved.get(ontology.getId())));
    }
  }

  private void fetchMappingSources(final List<Ontology> ontologies, final Fields fields) {
    if (fields.contains(MAPPING_SOURCE)) {
      ontologies.forEach(
          ontology ->
              ontology.setMappingSource(
                  getToEntityRef(
                      ontology.getId(),
                      OntologyConceptBindingStore.MAPPING_SOURCE_RELATION,
                      Entity.DATABASE,
                      false)));
    }
  }

  /**
   * The mapping source names one database. Bindings written before it was set are never checked
   * here. The mapping health read lists the ones that sit elsewhere. A deleted database is refused
   * only where the mapping source is set, so it never blocks another edit of the ontology.
   */
  private static void resolveMappingSource(final Ontology entity) {
    final EntityReference source = entity.getMappingSource();
    if (source == null) {
      return;
    }
    if (!Entity.DATABASE.equals(source.getType())) {
      throw new BadRequestException("An ontology's mapping source must be a database");
    }
    if (source.getId() == null) {
      throw new BadRequestException("An ontology's mapping source needs mappingSource.id");
    }
    entity.setMappingSource(
        Entity.getEntityReferenceById(Entity.DATABASE, source.getId(), Include.ALL));
  }

  private static void requireLiveMappingSource(final EntityReference source) {
    if (source != null && Boolean.TRUE.equals(source.getDeleted())) {
      throw new BadRequestException("An ontology's mapping source must not be a deleted database");
    }
  }

  private static UUID mappingSourceId(final Ontology ontology) {
    return ontology.getMappingSource() == null ? null : ontology.getMappingSource().getId();
  }

  @Override
  public void prepare(final Ontology entity, final boolean update) {
    super.prepare(entity, update);
    if (!update) {
      requireLiveMappingSource(entity.getMappingSource());
    }
  }

  @Override
  public void storeRelationships(final Ontology entity) {
    super.storeRelationships(entity);
    if (entity.getMappingSource() != null) {
      addRelationship(
          entity.getId(),
          entity.getMappingSource().getId(),
          Entity.ONTOLOGY,
          Entity.DATABASE,
          OntologyConceptBindingStore.MAPPING_SOURCE_RELATION);
    }
  }

  @Override
  protected OntologyUpdater newUpdater(
      final Ontology original,
      final Ontology updated,
      final Operation operation,
      final ChangeSource source) {
    return new ReviewLockingUpdater(original, updated, operation, source);
  }

  /**
   * Releases inherit the ontology's reviewers and freeze its approval rule when a review starts, so
   * neither may change while a release is in review: a removed reviewer would fail every later
   * vote and a changed rule would move the threshold under an open task. Cancel the review and
   * resubmit it to change them. The check runs under the ontology state lock that starting,
   * deciding and cancelling a review also take.
   */
  private void requireNoOpenReview(final UUID ontologyId) {
    final List<String> versions =
        daoCollection
            .ontologyReleaseDAO()
            .listByStatus(ontologyId, EntityStatus.IN_REVIEW.value())
            .stream()
            .map(json -> JsonUtils.readValue(json, OntologyRelease.class))
            .map(
                release ->
                    release.getSemanticVersion() == null
                        ? release.getName()
                        : release.getSemanticVersion())
            .toList();
    if (versions.size() == 1) {
      throw TaskStateConflictException.of(
          "Reviewers and the approval rule are locked while release "
              + versions.getFirst()
              + " is in review");
    }
    if (!versions.isEmpty()) {
      throw TaskStateConflictException.of(
          "Reviewers and the approval rule are locked while releases "
              + String.join(", ", versions)
              + " are in review");
    }
  }

  /**
   * Orders a reviewer or rule change against a direct publish, which reads the reviewer list
   * under this same lock.
   */
  private void lockState(final UUID ontologyId) {
    daoCollection.ontologyStateDAO().initialize(ontologyId);
    daoCollection.ontologyStateDAO().lock(ontologyId);
  }

  /**
   * Whether any reviewer is listed on the ontology. Read under the ontology state lock so it
   * cannot change before a direct publish commits.
   */
  public boolean hasReviewers(final UUID ontologyId) {
    return !findFromRecords(ontologyId, Entity.ONTOLOGY, Relationship.REVIEWS, null).isEmpty();
  }

  /** The release awaiting a reviewer decision, if one is open on the ontology. */
  public Optional<OntologyRelease> findOpenReview(final UUID ontologyId) {
    return daoCollection
        .ontologyReleaseDAO()
        .listByStatus(ontologyId, EntityStatus.IN_REVIEW.value())
        .stream()
        .map(json -> JsonUtils.readValue(json, OntologyRelease.class))
        .findFirst();
  }

  private static Set<UUID> reviewerIds(final List<EntityReference> reviewers) {
    return listOrEmpty(reviewers).stream()
        .filter(reviewer -> !Boolean.TRUE.equals(reviewer.getInherited()))
        .map(EntityReference::getId)
        .collect(Collectors.toSet());
  }

  private static OntologyApprovalRule approvalRule(final Ontology ontology) {
    return ontology.getApprovalRule() == null
        ? OntologyApprovalRule.AnyReviewer
        : ontology.getApprovalRule();
  }

  private final class ReviewLockingUpdater extends OntologyUpdater {
    ReviewLockingUpdater(
        final Ontology original,
        final Ontology updated,
        final Operation operation,
        final ChangeSource source) {
      super(original, updated, operation, source);
    }

    @Override
    protected void updateReviewers() {
      lockState(original.getId());
      if (!reviewerIds(original.getReviewers()).equals(reviewerIds(updated.getReviewers()))) {
        requireNoOpenReview(original.getId());
      }
      super.updateReviewers();
    }

    @Override
    protected void entitySpecificUpdate(final boolean consolidatingChanges) {
      updated.setInstalledPacks(original.getInstalledPacks());
      lockState(original.getId());
      if (!Objects.equals(approvalRule(original), approvalRule(updated))) {
        requireNoOpenReview(original.getId());
      }
      super.entitySpecificUpdate(consolidatingChanges);
      compareAndUpdate(MAPPING_SOURCE, this::updateMappingSource);
    }

    /**
     * The mapping source is operational metadata. A change writes its relationship row and records
     * no field change, so the ontology keeps its version and a release digest, which binds that
     * version, stays the same. A PUT that names no mapping source keeps the stored one, so a client
     * that does not know the field cannot clear it. A PATCH removes it. The change runs under the
     * ontology state lock that a binding write holds while it reads the mapping source.
     */
    private void updateMappingSource() {
      if (operation.isPut() && updated.getMappingSource() == null) {
        updated.setMappingSource(original.getMappingSource());
        return;
      }
      final UUID requested = mappingSourceId(updated);
      if (!Objects.equals(storedMappingSource(), requested)) {
        requireLiveMappingSource(updated.getMappingSource());
        replaceMappingSource(requested);
      }
    }

    private void replaceMappingSource(final UUID requested) {
      final Relationship relation = OntologyConceptBindingStore.MAPPING_SOURCE_RELATION;
      deleteFrom(original.getId(), Entity.ONTOLOGY, relation, Entity.DATABASE);
      if (requested != null) {
        addRelationship(original.getId(), requested, Entity.ONTOLOGY, Entity.DATABASE, relation);
      }
    }

    private UUID storedMappingSource() {
      return OntologyConceptBindingStore.mappingSource(daoCollection, original.getId());
    }
  }

  @Override
  protected void validateDefinition(final Ontology entity) {
    entity.setPublicationStatus(null);
    requireAbsoluteIri(entity.getNamespace(), "namespace");
    OntologyLayerValidator.validatePrefixes(entity.getPrefixes());
    resolveMappingSource(entity);
  }

  @Override
  protected List<EntityRelationshipRecord> prepareChildrenForHardDeleteCascade(
      final UUID parentId, final List<EntityRelationshipRecord> children, final String updatedBy) {
    requireNoRetainedReleases(parentId);
    return children;
  }

  @Override
  protected List<EntityRelationshipObject> prepareChildrenForHardDeleteCascade(
      final List<Ontology> parents,
      final List<EntityRelationshipObject> children,
      final String updatedBy) {
    parents.forEach(parent -> requireNoRetainedReleases(parent.getId()));
    return children;
  }

  @Override
  protected void entitySpecificCleanup(final Ontology entity) {
    requireNoRetainedReleases(entity.getId());
    daoCollection.ontologyDeclinedDefinitionDAO().deleteByOntology(entity.getId().toString());
  }

  /**
   * Archiving keeps the ontology's releases, so it withdraws their open review here: after the
   * children check and cascade, so a refused delete (non-recursive with children) leaves the review
   * open, and before the ontology is marked deleted, so the review closes the way Withdraw closes it.
   * A hard delete never gets this far with a review open: an in-review release is retained.
   */
  @Override
  protected void deleteChildren(
      final UUID id, final boolean recursive, final boolean hardDelete, final String updatedBy) {
    super.deleteChildren(id, recursive, hardDelete, updatedBy);
    if (!hardDelete) {
      withdrawOpenReviews(id, updatedBy);
    }
  }

  /** Closing the review task runs the review's cancellation, which returns the release to Draft. */
  private void withdrawOpenReviews(final UUID ontologyId, final String user) {
    final TaskRepository tasks = (TaskRepository) Entity.getEntityRepository(Entity.TASK);
    daoCollection
        .ontologyReleaseDAO()
        .listByStatus(ontologyId, EntityStatus.IN_REVIEW.value())
        .stream()
        .map(json -> JsonUtils.readValue(json, OntologyRelease.class).getReviewTask())
        .filter(Objects::nonNull)
        .map(tasks::findCommittedTask)
        .filter(
            task -> task != null && TaskRepository.OPEN_TASK_STATUSES.contains(task.getStatus()))
        .forEach(
            task -> tasks.closeTask(tasks.hydrateStoredTask(task), user, ARCHIVED_REVIEW_COMMENT));
  }

  private void requireNoRetainedReleases(final UUID id) {
    if (daoCollection.ontologyReleaseDAO().hasReleases(id)) {
      throw new BadRequestException(
          "Ontology "
              + id
              + " has retained releases; archive it instead of permanently deleting it");
    }
  }

  public <R> R applyWorkingChanges(
      final UUID id, final long expectedRevision, final Supplier<R> work) {
    return underWorkingLock(id, expectedRevision, work);
  }

  /**
   * Runs {@code work} in one transaction under the ontology's lock, so every write it makes is
   * kept or none is, and no other writer interleaves. Unlike {@link #applyWorkingChanges}, it takes
   * the draft as it finds it.
   */
  public <R> R writeWorkingDraft(final UUID id, final Supplier<R> work) {
    return underWorkingLock(id, null, work);
  }

  private <R> R underWorkingLock(
      final UUID id, final Long expectedRevision, final Supplier<R> work) {
    return executeInTransaction(
        () -> {
          try (var ignored = FreshReadScope.enter()) {
            final OntologyStateDAO states = daoCollection.ontologyStateDAO();
            states.initialize(id);
            final OntologyState state = states.lock(id);
            if (expectedRevision != null
                && state.getWorkingRevision() != expectedRevision.longValue()) {
              throw new PreconditionFailedException(
                  "Ontology changed since this draft was created");
            }
            final Ontology root =
                JsonUtils.readValue(
                    dao.findJsonByIdForUpdate(id, Include.NON_DELETED), Ontology.class);
            return workingState.mutate(dao, List.of(root), work);
          }
        });
  }

  public OntologyState getState(final UUID id) {
    final OntologyState state = daoCollection.ontologyStateDAO().get(id);
    return state == null
        ? new OntologyState()
            .withOntologyId(id)
            .withWorkingRevision(0L)
            .withLastReleaseRevision(0L)
            .withActivationRevision(0L)
        : state;
  }

  public Ontology recordPackInstallation(
      final UUID id,
      final OntologyPackInstallation installation,
      final List<String> moduleOrder,
      final String user) {
    if (!FreshReadScope.isActive()) {
      throw new IllegalStateException("A library installation requires the ontology write scope");
    }
    final Ontology original =
        JsonUtils.readValue(dao.findJsonByIdForUpdate(id, Include.NON_DELETED), Ontology.class);
    final Ontology updated = JsonUtils.deepCopy(original, Ontology.class);
    updated.setInstalledPacks(
        OntologyPackInstallations.record(original.getInstalledPacks(), installation, moduleOrder));
    EntityUtil.recordWriter(updated, user);
    updated.setUpdatedAt(installation.getInstalledAt());
    new PackInstallationUpdater(original, updated).update();
    return updated;
  }

  public List<Ontology> listWithInstalledPacks(
      final int pageSize, final Function<List<Ontology>, List<Ontology>> filterPage) {
    if (pageSize <= 0) {
      throw new IllegalArgumentException("pageSize must be positive");
    }
    final List<Ontology> included = new ArrayList<>();
    String afterId = "";
    List<Ontology> page;
    do {
      page =
          daoCollection.ontologyEntityDAO().listJsonWithInstalledPacks(pageSize, afterId).stream()
              .map(json -> JsonUtils.readValue(json, Ontology.class))
              .toList();
      if (!page.isEmpty()) {
        included.addAll(filterPage.apply(page));
        afterId = page.getLast().getId().toString();
      }
    } while (page.size() == pageSize);
    return included;
  }

  private final class PackInstallationUpdater extends OntologyUpdater {
    private PackInstallationUpdater(final Ontology original, final Ontology updated) {
      super(original, updated, Operation.PUT, null);
    }

    @Override
    protected void entitySpecificUpdate(final boolean consolidatingChanges) {
      super.entitySpecificUpdate(consolidatingChanges);
      recordChange(
          "installedPacks", original.getInstalledPacks(), updated.getInstalledPacks(), true);
    }
  }

  public ResultList<OntologyReference> listReferences(
      final UUID id, final URI iri, final int limit, final String after) {
    return new OntologyReferenceIndex(daoCollection).list(id, iri, limit, after);
  }
}
