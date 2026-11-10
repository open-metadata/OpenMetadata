package org.openmetadata.service.jdbi3;

import static org.openmetadata.schema.type.EventType.ENTITY_NO_CHANGE;
import static org.openmetadata.schema.type.EventType.ENTITY_UPDATED;
import static org.openmetadata.schema.type.Include.ALL;
import static org.openmetadata.schema.type.Include.NON_DELETED;
import static org.openmetadata.service.Entity.FIELD_NAME;

import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.UriInfo;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import lombok.Getter;
import org.openmetadata.schema.api.data.BusinessProcessUsage;
import org.openmetadata.schema.entity.data.BusinessProcess;
import org.openmetadata.schema.type.BusinessProcessDocumentSummary;
import org.openmetadata.schema.type.BusinessProcessDraftSummary;
import org.openmetadata.schema.type.BusinessProcessElementLink;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.change.ChangeSource;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.businessprocess.BpmnGraph;
import org.openmetadata.service.businessprocess.BusinessProcessDocuments;
import org.openmetadata.service.businessprocess.ElementLinks;
import org.openmetadata.service.businessprocess.ElementLinks.Row;
import org.openmetadata.service.businessprocess.ElementLinks.Scope;
import org.openmetadata.service.exception.CatalogExceptionMessage;
import org.openmetadata.service.resources.businessprocesses.BusinessProcessResource;
import org.openmetadata.service.util.EntityUtil.Fields;
import org.openmetadata.service.util.EntityUtil.RelationIncludes;
import org.openmetadata.service.util.RestUtil.PutResponse;
import org.openmetadata.service.util.ValidatorUtil;

@Repository
public class BusinessProcessRepository extends EntityRepository<BusinessProcess> {
  static final String FIELD_DOCUMENT = "document";
  static final String FIELD_DRAFT = "draft";
  static final String FIELD_PUBLICATION_STATUS = "publicationStatus";
  private static final String FIELD_PROCESS_CATEGORY = "processCategory";

  /** A published document: its SHA-256, which is its ETag, and its bytes. */
  public record PublishedDocument(String sha256, byte[] bytes) {}

  private final BusinessProcessStore store = new BusinessProcessStore(this);

  @Getter
  private final BusinessProcessLifecycle lifecycle = new BusinessProcessLifecycle(this, store);

  public BusinessProcessRepository() {
    super(
        BusinessProcessResource.COLLECTION_PATH,
        Entity.BUSINESS_PROCESS,
        BusinessProcess.class,
        Entity.getCollectionDAO().businessProcessDAO(),
        FIELD_DOCUMENT,
        FIELD_DOCUMENT);
    supportsSearch = true;
    renameAllowed = true;
    fieldFetchers.put(FIELD_PUBLICATION_STATUS, this::fetchDocumentState);
  }

  @Override
  protected void setFields(
      BusinessProcess process, Fields fields, RelationIncludes relationIncludes) {
    fetchDocumentState(List.of(process), fields);
  }

  @Override
  protected void clearFields(BusinessProcess process, Fields fields) {
    process.setDocument(fields.contains(FIELD_DOCUMENT) ? process.getDocument() : null);
    process.setDraft(fields.contains(FIELD_DRAFT) ? process.getDraft() : null);
    process.setPublicationStatus(
        fields.contains(FIELD_PUBLICATION_STATUS) ? process.getPublicationStatus() : null);
  }

  /**
   * Fills the fields that come from the document and draft rows, in at most two reads for a whole
   * page. The publication status is derived from both rows, so asking for it loads both summaries:
   * a search document keeps them, and {@link #clearFields} drops the ones a reader did not ask for.
   */
  private void fetchDocumentState(List<BusinessProcess> processes, Fields fields) {
    boolean wantsStatus = fields.contains(FIELD_PUBLICATION_STATUS);
    List<UUID> ids = processes.stream().map(BusinessProcess::getId).toList();
    if (wantsStatus || fields.contains(FIELD_DOCUMENT)) {
      Map<UUID, BusinessProcessDocumentSummary> published = store.published(ids);
      processes.forEach(process -> process.setDocument(published.get(process.getId())));
    }
    if (wantsStatus || fields.contains(FIELD_DRAFT)) {
      Map<UUID, BusinessProcessDraftSummary> drafts = store.draftSummaries(ids);
      processes.forEach(process -> process.setDraft(drafts.get(process.getId())));
    }
    if (wantsStatus) {
      processes.forEach(
          process ->
              process.setPublicationStatus(
                  BusinessProcessDocuments.status(process.getDocument(), process.getDraft())));
    }
  }

  @Override
  protected List<String> getFieldsStrippedFromStorageJson() {
    return List.of(FIELD_DOCUMENT, FIELD_DRAFT, FIELD_PUBLICATION_STATUS);
  }

  @Override
  public void prepare(BusinessProcess process, boolean update) {
    // Nothing to resolve: the document is server-set and every reference is a common field.
  }

  @Override
  public void storeEntity(BusinessProcess process, boolean update) {
    store(process, update);
  }

  @Override
  public void storeEntities(List<BusinessProcess> processes) {
    storeMany(processes);
  }

  @Override
  public void storeRelationships(BusinessProcess process) {
    // Common relationships are stored by the base class.
  }

  @Override
  public void setFullyQualifiedName(BusinessProcess process) {
    process.setFullyQualifiedName(process.getName());
  }

  /** A hard delete waits for the writer that holds the row lock, and holds it while it sweeps. */
  @Override
  protected void lockRowsForDelete(List<BusinessProcess> processes) {
    List<String> ids = processes.stream().map(process -> process.getId().toString()).toList();
    EntityDAO.queryInChunks(ids, chunk -> dao.lockIdsForUpdate(dao.getTableName(), chunk));
  }

  @Override
  public EntityUpdater getUpdater(
      BusinessProcess original,
      BusinessProcess updated,
      Operation operation,
      ChangeSource changeSource) {
    return new BusinessProcessUpdater(original, updated, operation, changeSource);
  }

  /** The published document, or the one that {@code version} of the entity had. */
  public Optional<PublishedDocument> document(UUID id, String version) {
    BusinessProcessDocumentSummary summary =
        version == null ? store.published(id) : getVersion(id, version).getDocument();
    return Optional.ofNullable(summary)
        .map(
            stored ->
                new PublishedDocument(stored.getSha256(), store.content(id, stored.getSha256())));
  }

  /** The published document, parsed. Empty when nothing was published. */
  public Optional<BpmnGraph> graph(BusinessProcess process) {
    return document(process.getId(), null)
        .map(document -> BusinessProcessLifecycle.graph(document.bytes()));
  }

  /** Every published link, whoever may view the linked entity, sorted by element. */
  public List<BusinessProcessElementLink> links(UUID id) {
    return lifecycle.links(id, Scope.PUBLISHED);
  }

  /**
   * The business processes whose published links point at {@code target}, whoever may view them. A
   * soft-deleted business process is left out and comes back when it is restored.
   */
  public List<BusinessProcessUsage> usages(EntityReference target) {
    Map<UUID, Row> rows = store.rowsLinkingTo(target);
    return getReferences(List.copyOf(rows.keySet()), NON_DELETED).stream()
        .filter(process -> !rows.get(process.getId()).elementIds().isEmpty())
        .map(process -> ElementLinks.usage(process, rows.get(process.getId())))
        .toList();
  }

  PutResponse<BusinessProcess> unchanged(UriInfo uriInfo, BusinessProcess process) {
    return putResponse(uriInfo, process, ENTITY_NO_CHANGE);
  }

  /** Stores a publish as a new version of the entity, whose change names the document. */
  PutResponse<BusinessProcess> storePublishedVersion(
      UriInfo uriInfo, BusinessProcess original, String publishedBy, String impersonatedBy) {
    BusinessProcess updated = JsonUtils.deepCopy(original, BusinessProcess.class);
    updated.setUpdatedBy(publishedBy);
    updated.setUpdatedAt(System.currentTimeMillis());
    updated.setImpersonatedBy(impersonatedBy);
    EntityUpdater updater = getUpdater(original, updated, Operation.PUT, null, true);
    updater.updateWithOptimisticLocking();
    // The updater evicts before this transaction commits, where a reader could cache the old row
    // again. A key recorded here is evicted once more when the transaction ends.
    invalidateCacheForEntity(entityType, updated.getId(), updated.getFullyQualifiedName());
    if (updater.getChangeType() == ENTITY_UPDATED) {
      updated.setChangeDescription(updater.getIncrementalChangeDescription());
    }
    return putResponse(uriInfo, updated, updater.getChangeType());
  }

  private PutResponse<BusinessProcess> putResponse(
      UriInfo uriInfo, BusinessProcess process, EventType change) {
    setInheritedFields(process, new Fields(allowedFields));
    return new PutResponse<>(Response.Status.OK, withHref(uriInfo, process), change);
  }

  public class BusinessProcessUpdater extends EntityUpdater {
    public BusinessProcessUpdater(
        BusinessProcess original,
        BusinessProcess updated,
        Operation operation,
        ChangeSource changeSource) {
      super(original, updated, operation, changeSource);
    }

    @Override
    public void entitySpecificUpdate(boolean consolidatingChanges) {
      compareAndUpdate(FIELD_NAME, this::updateName);
      // Read inside the flush transaction, so a client value can never move the pointer. A
      // consolidation replays a stored version, which keeps the document it was stored with.
      if (!consolidatingChanges) {
        updated.setDocument(store.published(original.getId()));
      }
      updated.setDraft(null);
      updated.setPublicationStatus(null);
      recordChange(FIELD_DOCUMENT, original.getDocument(), updated.getDocument(), true);
      recordChange(
          FIELD_PROCESS_CATEGORY, original.getProcessCategory(), updated.getProcessCategory());
    }

    /**
     * The draft, the documents and the links are keyed by the entity's id and stay as they are.
     * What is keyed by its name moves to the new one.
     */
    private void updateName() {
      String oldName = getOriginalFqn();
      setFullyQualifiedName(updated);
      String newName = updated.getFullyQualifiedName();
      if (!oldName.equals(newName)) {
        requireValidName();
        requireUnusedName(newName);
        recordChange(FIELD_NAME, oldName, newName);
        daoCollection.fieldRelationshipDAO().renameByToFQN(oldName, newName);
        daoCollection.tagUsageDAO().updateTargetFQNHash(oldName, newName);
        Entity.getConversationRepository()
            .updateEntityReference(updated.getEntityReference(), oldName);
      }
    }

    /** A patch is not checked against the schema, and the name is also an XML id. */
    private void requireValidName() {
      String violations = ValidatorUtil.validateProperty(updated, FIELD_NAME);
      if (violations != null) {
        throw new IllegalArgumentException(violations);
      }
    }

    private void requireUnusedName(String name) {
      BusinessProcess named = findByNameOrNull(name, ALL);
      if (named != null && !named.getId().equals(updated.getId())) {
        throw new IllegalArgumentException(
            CatalogExceptionMessage.entityNameAlreadyExists(Entity.BUSINESS_PROCESS, name));
      }
    }
  }
}
