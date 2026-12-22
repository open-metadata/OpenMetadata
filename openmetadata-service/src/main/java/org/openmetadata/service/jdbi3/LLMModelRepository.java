/*
 *  Copyright 2021 Collate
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

import static org.openmetadata.schema.type.Include.NON_DELETED;

import jakarta.json.JsonPatch;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.ai.LLMModel;
import org.openmetadata.schema.entity.ai.ModelType;
import org.openmetadata.schema.entity.services.LLMService;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.change.ChangeSource;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.resources.ai.LLMModelResource;
import org.openmetadata.service.resources.ai.RegistryWriteContract;
import org.openmetadata.service.util.EntityUtil.Fields;
import org.openmetadata.service.util.EntityUtil.RelationIncludes;
import org.openmetadata.service.util.FullyQualifiedName;

@Slf4j
@Repository
public class LLMModelRepository extends AIApplicationConsumerRepository<LLMModel> {
  private static final String FIELD_CAPABILITIES = "capabilities";
  private static final String FIELD_CERTIFICATIONS = "certifications";
  private static final String FIELD_DETECTION = "detection";
  private static final String FIELD_EVIDENCE = "evidence";
  private static final String FIELD_MODEL_TYPE = "modelType";
  private static final String FIELD_PROVIDER_MODEL_ID = "providerModelId";
  private static final String FIELD_REGULATORY_COMPLIANCE = "regulatoryCompliance";
  private static final String FIELD_REMEDIATION_ACTIONS = "remediationActions";
  private static final String MODEL_UPDATE_FIELDS = "reviewers";
  private static final String MODEL_PATCH_FIELDS = "usedByAgents,reviewers";

  public LLMModelRepository() {
    super(
        new EntitySpec<>(
            LLMModelResource.COLLECTION_PATH,
            Entity.LLM_MODEL,
            LLMModel.class,
            Entity.getCollectionDAO().llmModelDAO()),
        new MutableFields(MODEL_PATCH_FIELDS, MODEL_UPDATE_FIELDS),
        LLMModelResource.CONSUMERS);
    supportsSearch = true;
    // Registration drives an AI asset's stage: AIAssetStatusSync derives it from the registration
    // status when there is one, and the AI governance endpoints move it. Without one the asset
    // starts in Draft, which sits outside the registration approval flow, so saving it records no
    // approval.
    workflowsOwnEntityStatus = false;
  }

  @Override
  public void setFullyQualifiedName(LLMModel llmModel) {
    if (llmModel.getService() != null) {
      llmModel.setFullyQualifiedName(
          FullyQualifiedName.add(
              llmModel.getService().getFullyQualifiedName(), llmModel.getName()));
    } else {
      llmModel.setFullyQualifiedName(llmModel.getName());
    }
  }

  @Override
  public void setFields(LLMModel llmModel, Fields fields, RelationIncludes relationIncludes) {
    super.setFields(llmModel, fields, relationIncludes);
    llmModel.setService(getContainer(llmModel.getId()));
  }

  @Override
  public void setFieldsInBulk(Fields fields, List<LLMModel> entities) {
    fetchAndSetDefaultService(entities);
    fetchAndSetFields(entities, fields);
    setInheritedFields(entities, fields);

    for (LLMModel entity : entities) {
      clearFieldsInternal(entity, fields);
    }
  }

  private void fetchAndSetDefaultService(List<LLMModel> llmModels) {
    if (llmModels == null || llmModels.isEmpty()) {
      return;
    }

    Map<UUID, EntityReference> serviceMap = batchFetchServices(llmModels);

    for (LLMModel llmModel : llmModels) {
      llmModel.setService(serviceMap.get(llmModel.getId()));
    }
  }

  private Map<UUID, EntityReference> batchFetchServices(List<LLMModel> llmModels) {
    Map<UUID, EntityReference> serviceMap = new HashMap<>();
    if (llmModels == null || llmModels.isEmpty()) {
      return serviceMap;
    }

    List<CollectionDAO.EntityRelationshipObject> records =
        daoCollection
            .relationshipDAO()
            .findFromBatch(
                entityListToStrings(llmModels),
                org.openmetadata.schema.type.Relationship.CONTAINS.ordinal());

    for (CollectionDAO.EntityRelationshipObject record : records) {
      UUID llmModelId = UUID.fromString(record.getToId());
      EntityReference serviceRef =
          Entity.getEntityReferenceById(
              Entity.LLM_SERVICE, UUID.fromString(record.getFromId()), NON_DELETED);
      serviceMap.put(llmModelId, serviceRef);
    }

    return serviceMap;
  }

  @Override
  public void restorePatchAttributes(LLMModel original, LLMModel updated) {
    super.restorePatchAttributes(original, updated);
    updated.withService(original.getService());
  }

  @Override
  protected void validatePatch(LLMModel original, LLMModel updated, JsonPatch patch) {
    super.validatePatch(original, updated, patch);
    RegistryWriteContract.MODEL.validatePatch(original, updated, patch);
    if (original.getModelType() == null && updated.getModelType() == null) {
      updated.setModelType(ModelType.BaseModel);
    }
    if (original.getGovernanceStatus() != updated.getGovernanceStatus()
        && original.getEntityStatus() == updated.getEntityStatus()) {
      applyGovernanceStatusChange(original, updated);
    }
  }

  @Override
  public void prepare(LLMModel llmModel, boolean update) {
    if (!update) {
      requireVisibleName(llmModel);
    }
    if (llmModel.getService() != null) {
      populateService(llmModel);
    }
    if (!update && llmModel.getModelType() == null) {
      llmModel.setModelType(ModelType.BaseModel);
    }
    // On PUT the absent stage belongs to the stored model. Interpret the input only after loading
    // it.
    if (!update || llmModel.getEntityStatus() != null) {
      AIAssetStatusSync.sync(llmModel);
    }
  }

  @Override
  protected List<String> getFieldsStrippedFromStorageJson() {
    return List.of("service", LLMModelResource.CONSUMERS.name());
  }

  @Override
  public void storeEntity(LLMModel llmModel, boolean update) {
    store(llmModel, update);
  }

  @Override
  public void storeEntities(List<LLMModel> entities) {
    storeMany(entities);
  }

  @Override
  public void storeRelationships(LLMModel llmModel) {
    if (llmModel.getService() != null) {
      addServiceRelationship(llmModel, llmModel.getService());
    }
  }

  @Override
  public EntityRepository<LLMModel>.EntityUpdater getUpdater(
      LLMModel original, LLMModel updated, Operation operation, ChangeSource changeSource) {
    if (operation.isPut()) {
      if (updated.getModelType() == null) {
        updated.setModelType(
            Objects.requireNonNullElse(original.getModelType(), ModelType.BaseModel));
      }
      if (updated.getEntityStatus() == null) {
        retainOrUpdateGovernanceStatus(original, updated);
      }
    }
    return new LLMModelUpdater(original, updated, operation);
  }

  @Override
  protected EntityReference getParentReference(LLMModel entity) {
    return entity.getService();
  }

  @Override
  public EntityInterface<?> getParentEntity(LLMModel entity, String fields) {
    if (entity.getService() == null) {
      return null;
    }
    EntityReference service = entity.getService();
    EntityRepository<?> serviceRepository = Entity.getEntityRepository(service.getType());
    Fields parentFields = serviceRepository.getOnlySupportedFields(fields);
    return service.getId() != null
        ? serviceRepository.get(null, service.getId(), parentFields, Include.ALL, true)
        : serviceRepository.getByName(
            null, service.getFullyQualifiedName(), parentFields, Include.ALL, true);
  }

  private void retainOrUpdateGovernanceStatus(LLMModel original, LLMModel updated) {
    if (updated.getGovernanceStatus() == null
        || updated.getGovernanceStatus() == original.getGovernanceStatus()) {
      updated.setGovernanceStatus(original.getGovernanceStatus());
      updated.setEntityStatus(original.getEntityStatus());
    } else {
      applyGovernanceStatusChange(original, updated);
    }
  }

  private void applyGovernanceStatusChange(LLMModel original, LLMModel updated) {
    stageOwnership.requireAvailableStage(Entity.LLM_MODEL, original, null);
    updated.setEntityStatus(
        Objects.requireNonNullElse(
            AIAssetStatusSync.stageForGovernanceStatus(updated), EntityStatus.DRAFT));
  }

  private void populateService(LLMModel llmModel) {
    if (!Entity.LLM_SERVICE.equals(llmModel.getService().getType())) {
      throw new BadRequestException("service must reference a " + Entity.LLM_SERVICE);
    }
    var service =
        (LLMService) getCachedParentOrLoad(llmModel.getService(), "", Include.NON_DELETED);
    llmModel.setService(service.getEntityReference());
  }

  public class LLMModelUpdater extends DirectConsumerUpdater {
    public LLMModelUpdater(LLMModel original, LLMModel updated, Operation operation) {
      super(original, updated, operation);
    }

    @Override
    public void entitySpecificUpdate(boolean consolidatingChanges) {
      super.entitySpecificUpdate(consolidatingChanges);
      if (operation.isPut() && !consolidatingChanges) {
        RegistryDefinition.keepOmitted(entityType, original, updated);
      }
      returnChangedDefinitionToDraft();
      compareAndUpdate(
          "baseModel",
          () -> recordChange("baseModel", original.getBaseModel(), updated.getBaseModel()));
      updateModelIdentity();
      updateCapabilities();
      compareAndUpdate(
          "modelVersion",
          () ->
              recordChange("modelVersion", original.getModelVersion(), updated.getModelVersion()));
      compareAndUpdate(
          "modelProvider",
          () ->
              recordChange(
                  "modelProvider", original.getModelProvider(), updated.getModelProvider()));
      compareAndUpdate(
          "modelSpecifications",
          () ->
              recordChange(
                  "modelSpecifications",
                  original.getModelSpecifications(),
                  updated.getModelSpecifications(),
                  true));
      compareAndUpdate(
          "trainingMetadata",
          () ->
              recordChange(
                  "trainingMetadata",
                  original.getTrainingMetadata(),
                  updated.getTrainingMetadata(),
                  true));
      compareAndUpdate(
          "modelEvaluation",
          () ->
              recordChange(
                  "modelEvaluation",
                  original.getModelEvaluation(),
                  updated.getModelEvaluation(),
                  true));
      compareAndUpdate(
          "costMetrics",
          () ->
              recordChange(
                  "costMetrics", original.getCostMetrics(), updated.getCostMetrics(), true));
      compareAndUpdate(
          "deploymentInfo",
          () ->
              recordChange(
                  "deploymentInfo",
                  original.getDeploymentInfo(),
                  updated.getDeploymentInfo(),
                  true));
      compareAndUpdate(
          "governanceStatus",
          () ->
              recordChange(
                  "governanceStatus",
                  original.getGovernanceStatus(),
                  updated.getGovernanceStatus()));
      updateGovernanceEvidence();
      updateCompliance();
    }

    private void returnChangedDefinitionToDraft() {
      if (!isApprovedChange()
          && RegistryDefinition.outdatesApproval(entityType, original, updated)) {
        AIAssetStatusSync.returnToDraft(updated);
        trackOwnStageMove("governanceStatus");
        recordChange(Entity.FIELD_ENTITY_STATUS, EntityStatus.APPROVED, EntityStatus.DRAFT);
      }
    }

    private void updateModelIdentity() {
      compareAndUpdate(
          FIELD_MODEL_TYPE,
          () -> recordChange(FIELD_MODEL_TYPE, original.getModelType(), updated.getModelType()));
      compareAndUpdate(
          FIELD_PROVIDER_MODEL_ID,
          () ->
              recordChange(
                  FIELD_PROVIDER_MODEL_ID,
                  original.getProviderModelId(),
                  updated.getProviderModelId()));
    }

    private void updateCapabilities() {
      compareAndUpdate(
          FIELD_CAPABILITIES,
          () ->
              recordChange(
                  FIELD_CAPABILITIES, original.getCapabilities(), updated.getCapabilities(), true));
    }

    private void updateGovernanceEvidence() {
      compareAndUpdate(
          FIELD_DETECTION,
          () ->
              recordChange(FIELD_DETECTION, original.getDetection(), updated.getDetection(), true));
      compareAndUpdate(
          FIELD_EVIDENCE,
          () -> recordChange(FIELD_EVIDENCE, original.getEvidence(), updated.getEvidence(), true));
      compareAndUpdate(
          FIELD_REMEDIATION_ACTIONS,
          () ->
              recordChange(
                  FIELD_REMEDIATION_ACTIONS,
                  original.getRemediationActions(),
                  updated.getRemediationActions(),
                  true));
    }

    private void updateCompliance() {
      compareAndUpdate(
          FIELD_CERTIFICATIONS,
          () ->
              recordChange(
                  FIELD_CERTIFICATIONS,
                  original.getCertifications(),
                  updated.getCertifications(),
                  true));
      compareAndUpdate(
          FIELD_REGULATORY_COMPLIANCE,
          () ->
              recordChange(
                  FIELD_REGULATORY_COMPLIANCE,
                  original.getRegulatoryCompliance(),
                  updated.getRegulatoryCompliance(),
                  true));
    }
  }
}
