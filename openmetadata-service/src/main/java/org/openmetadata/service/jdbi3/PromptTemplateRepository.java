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
import java.util.ArrayList;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.entity.ai.PromptTemplate;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.change.ChangeSource;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.resources.ai.PromptTemplateResource;
import org.openmetadata.service.resources.ai.RegistryWriteContract;

@Slf4j
@Repository
public class PromptTemplateRepository extends AIApplicationConsumerRepository<PromptTemplate> {
  private static final String TEMPLATE_UPDATE_FIELDS = "variables,examples";
  private static final String TEMPLATE_PATCH_FIELDS = "variables,examples";

  public PromptTemplateRepository() {
    super(
        new EntitySpec<>(
            PromptTemplateResource.COLLECTION_PATH,
            Entity.PROMPT_TEMPLATE,
            PromptTemplate.class,
            Entity.getCollectionDAO().promptTemplateDAO()),
        new MutableFields(TEMPLATE_PATCH_FIELDS, TEMPLATE_UPDATE_FIELDS),
        PromptTemplateResource.CONSUMERS);
    supportsSearch = true;
    defaultEntityStatus = EntityStatus.DRAFT;
  }

  @Override
  protected void validatePatch(PromptTemplate original, PromptTemplate updated, JsonPatch patch) {
    super.validatePatch(original, updated, patch);
    RegistryWriteContract.PROMPT.validatePatch(original, updated, patch);
    final var parent = updated.getParentTemplate();
    if (parent != null && !parent.equals(original.getParentTemplate())) {
      if (!Entity.PROMPT_TEMPLATE.equals(parent.getType())) {
        throw new BadRequestException("parentTemplate must reference a promptTemplate");
      }
      updated.setParentTemplate(
          Entity.getEntityReferenceById(Entity.PROMPT_TEMPLATE, parent.getId(), NON_DELETED));
    }
  }

  @Override
  public void prepare(PromptTemplate promptTemplate, boolean update) {
    if (!update) {
      requireVisibleName(promptTemplate);
    }
  }

  @Override
  protected List<String> getFieldsStrippedFromStorageJson() {
    return List.of(PromptTemplateResource.CONSUMERS.name());
  }

  @Override
  public void storeEntity(PromptTemplate promptTemplate, boolean update) {
    store(promptTemplate, update);
  }

  @Override
  public void storeEntities(List<PromptTemplate> entities) {
    List<String> fqns = new ArrayList<>(entities.size());
    List<String> jsons = new ArrayList<>(entities.size());
    for (PromptTemplate entity : entities) {
      fqns.add(entity.getFullyQualifiedName());
      jsons.add(serializeForStorage(entity));
    }
    dao.insertMany(dao.getTableName(), dao.getNameHashColumn(), fqns, jsons);
  }

  @Override
  public void storeRelationships(PromptTemplate promptTemplate) {
    // Relationships are stored as part of the JSON entity
  }

  @Override
  public EntityRepository<PromptTemplate>.EntityUpdater getUpdater(
      PromptTemplate original,
      PromptTemplate updated,
      Operation operation,
      ChangeSource changeSource) {
    if (operation.isPut()) {
      // These fields are editable on the entity and absent from the create/PUT request.
      updated.setParentTemplate(original.getParentTemplate());
      updated.setMetrics(original.getMetrics());
    }
    return new PromptTemplateUpdater(original, updated, operation);
  }

  public class PromptTemplateUpdater extends EntityUpdater {
    public PromptTemplateUpdater(
        PromptTemplate original, PromptTemplate updated, Operation operation) {
      super(original, updated, operation);
    }

    @Override
    public void entitySpecificUpdate(boolean consolidatingChanges) {
      if (operation.isPut() && !consolidatingChanges) {
        RegistryDefinition.keepOmitted(entityType, original, updated);
      }
      returnChangedDefinitionToDraft();
      compareAndUpdate(
          "parentTemplate",
          () ->
              recordChange(
                  "parentTemplate", original.getParentTemplate(), updated.getParentTemplate()));
      compareAndUpdate(
          "metrics", () -> recordChange("metrics", original.getMetrics(), updated.getMetrics()));
      compareAndUpdate(
          "templateContent",
          () ->
              recordChange(
                  "templateContent", original.getTemplateContent(), updated.getTemplateContent()));
      compareAndUpdate(
          "systemPrompt",
          () ->
              recordChange("systemPrompt", original.getSystemPrompt(), updated.getSystemPrompt()));
      compareAndUpdate(
          "variables",
          () -> recordChange("variables", original.getVariables(), updated.getVariables(), true));
      compareAndUpdate(
          "examples",
          () -> recordChange("examples", original.getExamples(), updated.getExamples(), true));
      compareAndUpdate(
          "templateType",
          () ->
              recordChange("templateType", original.getTemplateType(), updated.getTemplateType()));
      compareAndUpdate(
          "templateVersion",
          () ->
              recordChange(
                  "templateVersion", original.getTemplateVersion(), updated.getTemplateVersion()));
    }

    private void returnChangedDefinitionToDraft() {
      if (!isApprovedChange()
          && RegistryDefinition.outdatesApproval(entityType, original, updated)) {
        updated.setEntityStatus(EntityStatus.DRAFT);
        trackOwnStageMove();
        recordChange(Entity.FIELD_ENTITY_STATUS, EntityStatus.APPROVED, EntityStatus.DRAFT);
      }
    }
  }
}
