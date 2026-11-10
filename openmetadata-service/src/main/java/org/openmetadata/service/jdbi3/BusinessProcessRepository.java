package org.openmetadata.service.jdbi3;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.openmetadata.schema.entity.data.BusinessProcess;
import org.openmetadata.schema.type.BusinessProcessDocumentSummary;
import org.openmetadata.schema.type.change.ChangeSource;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.CoreRelationshipDAOs.ExtensionRecordWithId;
import org.openmetadata.service.resources.businessprocesses.BusinessProcessResource;
import org.openmetadata.service.util.EntityUtil.Fields;
import org.openmetadata.service.util.EntityUtil.RelationIncludes;

@Repository
public class BusinessProcessRepository extends EntityRepository<BusinessProcess> {
  static final String FIELD_DOCUMENT = "document";
  public static final String CURRENT_DOCUMENT_EXTENSION = "businessProcess.currentDocument";
  public static final String CURRENT_DOCUMENT_SCHEMA = "businessProcessCurrentDocument";

  public BusinessProcessRepository() {
    super(
        BusinessProcessResource.COLLECTION_PATH,
        Entity.BUSINESS_PROCESS,
        BusinessProcess.class,
        Entity.getCollectionDAO().businessProcessDAO(),
        FIELD_DOCUMENT,
        FIELD_DOCUMENT);
    supportsSearch = true;
    fieldFetchers.put(FIELD_DOCUMENT, this::fetchAndSetDocuments);
  }

  @Override
  protected void setFields(
      BusinessProcess process, Fields fields, RelationIncludes relationIncludes) {
    fetchAndSetDocuments(List.of(process), fields);
  }

  @Override
  protected void clearFields(BusinessProcess process, Fields fields) {
    if (!fields.contains(FIELD_DOCUMENT)) {
      process.setDocument(null);
    }
  }

  @Override
  protected List<String> getFieldsStrippedFromStorageJson() {
    return List.of(FIELD_DOCUMENT);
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

  @Override
  public EntityUpdater getUpdater(
      BusinessProcess original,
      BusinessProcess updated,
      Operation operation,
      ChangeSource changeSource) {
    return new BusinessProcessUpdater(original, updated, operation);
  }

  private void fetchAndSetDocuments(List<BusinessProcess> processes, Fields fields) {
    if (!fields.contains(FIELD_DOCUMENT)) {
      return;
    }
    Map<UUID, BusinessProcessDocumentSummary> byId =
        daoCollection
            .entityExtensionDAO()
            .getExtensionBatch(
                processes.stream().map(process -> process.getId().toString()).toList(),
                CURRENT_DOCUMENT_EXTENSION)
            .stream()
            .collect(
                Collectors.toMap(
                    ExtensionRecordWithId::id,
                    row ->
                        JsonUtils.readValue(
                            row.extensionJson(), BusinessProcessDocumentSummary.class)));
    processes.forEach(process -> process.setDocument(byId.get(process.getId())));
  }

  private BusinessProcessDocumentSummary currentDocument(UUID id) {
    String json = daoCollection.entityExtensionDAO().getExtension(id, CURRENT_DOCUMENT_EXTENSION);
    return json == null ? null : JsonUtils.readValue(json, BusinessProcessDocumentSummary.class);
  }

  public class BusinessProcessUpdater extends EntityUpdater {
    public BusinessProcessUpdater(
        BusinessProcess original, BusinessProcess updated, Operation operation) {
      super(original, updated, operation);
    }

    @Override
    public void entitySpecificUpdate(boolean consolidatingChanges) {
      // Read inside the flush transaction so a client value can never move the pointer.
      updated.setDocument(currentDocument(original.getId()));
      recordChange(FIELD_DOCUMENT, original.getDocument(), updated.getDocument(), true);
    }
  }
}
