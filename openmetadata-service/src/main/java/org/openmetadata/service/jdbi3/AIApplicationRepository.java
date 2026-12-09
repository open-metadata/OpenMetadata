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

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.entity.ai.AIApplication;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.change.ChangeSource;
import org.openmetadata.service.Entity;
import org.openmetadata.service.lineage.KnowledgeBaseLineageSync;
import org.openmetadata.service.resources.ai.AIApplicationResource;
import org.openmetadata.service.util.EntityUtil.Fields;
import org.openmetadata.service.util.EntityUtil.RelationIncludes;
import org.openmetadata.service.util.PostCommitActionQueue;

@Slf4j
@Repository
public class AIApplicationRepository extends EntityRepository<AIApplication> {
  private static final String FIELD_MCP_SERVERS = "mcpServers";
  private static final String FIELD_PRIMARY_MODEL = "primaryModel";
  private static final String APPLICATION_UPDATE_FIELDS =
      "modelConfigurations,tools,dataSources,reviewers";
  private static final String APPLICATION_PATCH_FIELDS =
      "modelConfigurations,tools,dataSources,reviewers";

  public AIApplicationRepository() {
    super(
        AIApplicationResource.COLLECTION_PATH,
        Entity.AI_APPLICATION,
        AIApplication.class,
        Entity.getCollectionDAO().aiApplicationDAO(),
        APPLICATION_PATCH_FIELDS,
        APPLICATION_UPDATE_FIELDS);
    supportsSearch = true;
    // Registration drives an AI asset's stage: AIAssetStatusSync derives it from the registration
    // status when there is one, and the AI governance endpoints move it. Without one the asset
    // starts in Draft, which sits outside the registration approval flow, so saving it records no
    // approval.
    workflowsOwnEntityStatus = false;
  }

  @Override
  public void setFields(
      AIApplication aiApplication, Fields fields, RelationIncludes relationIncludes) {
    // No additional fields to set beyond base entity fields
  }

  @Override
  public void clearFields(AIApplication aiApplication, Fields fields) {
    // No additional fields to clear
  }

  @Override
  public void prepare(AIApplication aiApplication, boolean update) {
    // Entity references in modelConfigurations are stored as-is without validation
    // as they may reference external LLM models
    requireCompleteKnowledgeBases(aiApplication);
    AIAssetStatusSync.sync(aiApplication);
  }

  // A PATCH skips schema validation, which would otherwise refuse these. A knowledge base with no
  // id or type draws no edge and passes no EditLineage check, so it is refused rather than kept.
  private static void requireCompleteKnowledgeBases(AIApplication aiApplication) {
    for (EntityReference knowledgeBase : listOrEmpty(aiApplication.getKnowledgeBases())) {
      if (knowledgeBase.getId() == null || nullOrEmpty(knowledgeBase.getType())) {
        throw new IllegalArgumentException(
            String.format(
                "Every knowledge base of AI application '%s' needs an id and a type",
                aiApplication.getName()));
      }
    }
  }

  @Override
  public void storeEntity(AIApplication aiApplication, boolean update) {
    store(aiApplication, update);
  }

  // References are stored as part of the JSON entity; the knowledge bases also get lineage edges.
  @Override
  public void storeRelationships(AIApplication aiApplication) {
    syncKnowledgeBaseLineageAfterCommit(List.of(aiApplication));
  }

  /**
   * Lineage writes take their own locks in their own transaction, so the edges follow the
   * application's knowledge bases once its row has committed.
   * ADR:2026-12-09-the-server-draws-lineage-from-an-ai-applications-knowledge-bases
   */
  private void syncKnowledgeBaseLineageAfterCommit(List<AIApplication> aiApplications) {
    List<AIApplication> snapshot = List.copyOf(aiApplications);
    PostCommitActionQueue.runOrDefer(
        () ->
            new KnowledgeBaseLineageSync(
                    Entity.getLineageRepository(),
                    daoCollection.relationshipDAO(),
                    daoCollection.aiApplicationDAO())
                .sync(snapshot));
  }

  @Override
  public EntityRepository<AIApplication>.EntityUpdater getUpdater(
      AIApplication original,
      AIApplication updated,
      Operation operation,
      ChangeSource changeSource) {
    return new AIApplicationUpdater(original, updated, operation);
  }

  public class AIApplicationUpdater extends EntityUpdater {
    public AIApplicationUpdater(
        AIApplication original, AIApplication updated, Operation operation) {
      super(original, updated, operation);
    }

    @Override
    public void entitySpecificUpdate(boolean consolidatingChanges) {
      compareAndUpdate(
          "applicationType",
          () ->
              recordChange(
                  "applicationType", original.getApplicationType(), updated.getApplicationType()));
      compareAndUpdate(
          "developmentStage",
          () ->
              recordChange(
                  "developmentStage",
                  original.getDevelopmentStage(),
                  updated.getDevelopmentStage()));
      compareAndUpdate(
          "modelConfigurations",
          () ->
              recordChange(
                  "modelConfigurations",
                  original.getModelConfigurations(),
                  updated.getModelConfigurations(),
                  true));
      updateModelReferences();
      compareAndUpdate(
          "promptTemplates",
          () ->
              recordChange(
                  "promptTemplates",
                  original.getPromptTemplates(),
                  updated.getPromptTemplates(),
                  true));
      compareAndUpdate(
          "tools", () -> recordChange("tools", original.getTools(), updated.getTools(), true));
      compareAndUpdate(
          "dataSources",
          () ->
              recordChange(
                  "dataSources", original.getDataSources(), updated.getDataSources(), true));
      compareAndUpdate(
          "knowledgeBases",
          () ->
              recordChange(
                  "knowledgeBases",
                  original.getKnowledgeBases(),
                  updated.getKnowledgeBases(),
                  true));
      compareAndUpdate(
          "upstreamApplications",
          () ->
              recordChange(
                  "upstreamApplications",
                  original.getUpstreamApplications(),
                  updated.getUpstreamApplications(),
                  true));
      compareAndUpdate(
          "downstreamApplications",
          () ->
              recordChange(
                  "downstreamApplications",
                  original.getDownstreamApplications(),
                  updated.getDownstreamApplications(),
                  true));
      compareAndUpdate(
          "framework",
          () -> recordChange("framework", original.getFramework(), updated.getFramework(), true));
      compareAndUpdate(
          "governanceMetadata",
          () ->
              recordChange(
                  "governanceMetadata",
                  original.getGovernanceMetadata(),
                  updated.getGovernanceMetadata(),
                  true));
      compareAndUpdate(
          "biasMetrics",
          () ->
              recordChange(
                  "biasMetrics", original.getBiasMetrics(), updated.getBiasMetrics(), true));
      compareAndUpdate(
          "performanceMetrics",
          () ->
              recordChange(
                  "performanceMetrics",
                  original.getPerformanceMetrics(),
                  updated.getPerformanceMetrics(),
                  true));
      compareAndUpdate(
          "qualityMetrics",
          () ->
              recordChange(
                  "qualityMetrics",
                  original.getQualityMetrics(),
                  updated.getQualityMetrics(),
                  true));
      compareAndUpdate(
          "safetyMetrics",
          () ->
              recordChange(
                  "safetyMetrics", original.getSafetyMetrics(), updated.getSafetyMetrics(), true));
      compareAndUpdate(
          "testSuites",
          () ->
              recordChange("testSuites", original.getTestSuites(), updated.getTestSuites(), true));
      compareAndUpdate(
          "sourceCode",
          () -> recordChange("sourceCode", original.getSourceCode(), updated.getSourceCode()));
      compareAndUpdate(
          "deploymentUrl",
          () ->
              recordChange(
                  "deploymentUrl", original.getDeploymentUrl(), updated.getDeploymentUrl()));
      compareAndUpdate(
          "documentation",
          () ->
              recordChange(
                  "documentation", original.getDocumentation(), updated.getDocumentation()));
      // Every save reconciles, not only one that changes the list: an application saved before the
      // server drew these edges, or whose edge write failed, gets its edges at its next save.
      syncKnowledgeBaseLineageAfterCommit(List.of(updated));
    }

    private void updateModelReferences() {
      compareAndUpdate(
          FIELD_PRIMARY_MODEL,
          () ->
              recordChange(
                  FIELD_PRIMARY_MODEL,
                  original.getPrimaryModel(),
                  updated.getPrimaryModel(),
                  true));
      compareAndUpdate(
          FIELD_MCP_SERVERS,
          () ->
              recordChange(
                  FIELD_MCP_SERVERS, original.getMcpServers(), updated.getMcpServers(), true));
    }
  }
}
