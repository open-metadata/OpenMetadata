package org.openmetadata.service.jdbi3;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.openmetadata.schema.entity.data.ProcessModel;
import org.openmetadata.schema.type.ProcessModelDocumentSummary;
import org.openmetadata.schema.type.change.ChangeSource;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.CoreRelationshipDAOs.ExtensionRecordWithId;
import org.openmetadata.service.resources.processmodels.ProcessModelResource;
import org.openmetadata.service.util.EntityUtil.Fields;
import org.openmetadata.service.util.EntityUtil.RelationIncludes;

@Repository
public class ProcessModelRepository extends EntityRepository<ProcessModel> {
  static final String FIELD_DOCUMENT = "document";
  public static final String CURRENT_DOCUMENT_EXTENSION = "processModel.currentDocument";
  public static final String CURRENT_DOCUMENT_SCHEMA = "processModelCurrentDocument";

  public ProcessModelRepository() {
    super(
        ProcessModelResource.COLLECTION_PATH,
        Entity.PROCESS_MODEL,
        ProcessModel.class,
        Entity.getCollectionDAO().processModelDAO(),
        FIELD_DOCUMENT,
        FIELD_DOCUMENT);
    supportsSearch = true;
    fieldFetchers.put(FIELD_DOCUMENT, this::fetchAndSetDocuments);
  }

  @Override
  protected void setFields(ProcessModel model, Fields fields, RelationIncludes relationIncludes) {
    fetchAndSetDocuments(List.of(model), fields);
  }

  @Override
  protected void clearFields(ProcessModel model, Fields fields) {
    if (!fields.contains(FIELD_DOCUMENT)) {
      model.setDocument(null);
    }
  }

  @Override
  protected List<String> getFieldsStrippedFromStorageJson() {
    return List.of(FIELD_DOCUMENT);
  }

  @Override
  public void prepare(ProcessModel model, boolean update) {
    // Nothing to resolve: the document is server-set and every reference is a common field.
  }

  @Override
  public void storeEntity(ProcessModel model, boolean update) {
    store(model, update);
  }

  @Override
  public void storeEntities(List<ProcessModel> models) {
    storeMany(models);
  }

  @Override
  public void storeRelationships(ProcessModel model) {
    // Common relationships are stored by the base class.
  }

  @Override
  public void setFullyQualifiedName(ProcessModel model) {
    model.setFullyQualifiedName(model.getName());
  }

  @Override
  public EntityUpdater getUpdater(
      ProcessModel original, ProcessModel updated, Operation operation, ChangeSource changeSource) {
    return new ProcessModelUpdater(original, updated, operation);
  }

  private void fetchAndSetDocuments(List<ProcessModel> models, Fields fields) {
    if (!fields.contains(FIELD_DOCUMENT)) {
      return;
    }
    Map<UUID, ProcessModelDocumentSummary> byId =
        daoCollection
            .entityExtensionDAO()
            .getExtensionBatch(
                models.stream().map(model -> model.getId().toString()).toList(),
                CURRENT_DOCUMENT_EXTENSION)
            .stream()
            .collect(
                Collectors.toMap(
                    ExtensionRecordWithId::id,
                    row ->
                        JsonUtils.readValue(
                            row.extensionJson(), ProcessModelDocumentSummary.class)));
    models.forEach(model -> model.setDocument(byId.get(model.getId())));
  }

  private ProcessModelDocumentSummary currentDocument(UUID id) {
    String json = daoCollection.entityExtensionDAO().getExtension(id, CURRENT_DOCUMENT_EXTENSION);
    return json == null ? null : JsonUtils.readValue(json, ProcessModelDocumentSummary.class);
  }

  public class ProcessModelUpdater extends EntityUpdater {
    public ProcessModelUpdater(ProcessModel original, ProcessModel updated, Operation operation) {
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
