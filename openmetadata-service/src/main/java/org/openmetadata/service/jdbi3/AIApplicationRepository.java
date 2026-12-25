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

import com.google.common.base.Suppliers;
import com.google.common.collect.HashMultiset;
import jakarta.json.JsonPatch;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.entity.ai.AIApplication;
import org.openmetadata.schema.entity.ai.ModelConfiguration;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.type.change.ChangeSource;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.governance.approval.ApprovalGate.Edit;
import org.openmetadata.service.lineage.KnowledgeBaseLineageAuthorizer;
import org.openmetadata.service.lineage.KnowledgeBaseLineageSync;
import org.openmetadata.service.resources.ai.AIApplicationResource;
import org.openmetadata.service.resources.ai.RegistryWriteContract;
import org.openmetadata.service.security.ChangeActor;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.ResourceContext;
import org.openmetadata.service.util.EntityUtil.Fields;
import org.openmetadata.service.util.EntityUtil.RelationIncludes;
import org.openmetadata.service.util.FullyQualifiedName;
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
  protected void validatePatch(AIApplication original, AIApplication updated, JsonPatch patch) {
    super.validatePatch(original, updated, patch);
    RegistryWriteContract.APPLICATION.validatePatch(original, updated, patch);
    // Retained declarations belong to the application addressed by the request.
    updated.setFullyQualifiedName(original.getFullyQualifiedName());
  }

  @Override
  public void prepare(AIApplication aiApplication, boolean update) {
    if (!update) {
      requireVisibleName(aiApplication);
    }
    final Supplier<AIApplication> stored =
        Suppliers.memoize(() -> update ? storedApplication(aiApplication) : null);
    final Supplier<List<EntityReference>> retained =
        Suppliers.memoize(
            () ->
                Stream.ofNullable(stored.get())
                    .flatMap(AIApplicationRepository::declaredUses)
                    .toList());
    validateModelConfigurations(aiApplication, stored);
    final var primary = aiApplication.getPrimaryModel();
    if (primary != null && primary.getId() == null && primary.getFullyQualifiedName() != null) {
      aiApplication.setPrimaryModel(resolvePrimaryModel(primary.getFullyQualifiedName(), retained));
    }
    final var models = resolve(Entity.LLM_MODEL, modelReferences(aiApplication), retained);
    if (aiApplication.getPrimaryModel() != null) {
      aiApplication.setPrimaryModel(models.get(aiApplication.getPrimaryModel().getId()));
    }
    for (final var configuration : listOrEmpty(aiApplication.getModelConfigurations())) {
      if (Entity.LLM_MODEL.equals(configuration.getModel().getType())) {
        configuration.setModel(models.get(configuration.getModel().getId()));
      }
    }
    aiApplication.setPromptTemplates(
        resolveList(Entity.PROMPT_TEMPLATE, aiApplication.getPromptTemplates(), retained));
    aiApplication.setMcpServers(
        resolveList(Entity.MCP_SERVER, aiApplication.getMcpServers(), retained));
    AIAssetStatusSync.sync(aiApplication);
  }

  private static void validateModelConfigurations(
      final AIApplication app, final Supplier<AIApplication> stored) {
    // Older catalogs accepted external model types. Each stored declaration may be echoed once.
    final var retained =
        Suppliers.memoize(
            () ->
                HashMultiset.create(
                    Stream.ofNullable(stored.get())
                        .flatMap(a -> listOrEmpty(a.getModelConfigurations()).stream())
                        .toList()));
    for (final ModelConfiguration config : listOrEmpty(app.getModelConfigurations())) {
      if (config == null
          || config.getModel() == null
          || config.getModel().getId() == null
          || (!Entity.LLM_MODEL.equals(config.getModel().getType())
              && !retained.get().remove(config))) {
        throw new BadRequestException("Expected a " + Entity.LLM_MODEL + " reference with an id");
      }
    }
  }

  @Override
  protected void authorizeWrite(
      final AIApplication original,
      final AIApplication updated,
      final ChangeActor actor,
      final Edit edit) {
    authorizeDeclaredUses(original, updated, actor);
    if (!omitsKnowledgeBases(updated, edit)) {
      KnowledgeBaseLineageAuthorizer.authorize(
          original, updated, (operation, resource) -> authorizeAuthor(actor, operation, resource));
    }
  }

  // A PUT that omits the list keeps the stored one, while a PATCH that leaves none removed it.
  private static boolean omitsKnowledgeBases(final AIApplication updated, final Edit edit) {
    return edit != null && edit.kind() == Edit.Kind.PUT && updated.getKnowledgeBases() == null;
  }

  private static void authorizeDeclaredUses(
      final AIApplication original, final AIApplication updated, final ChangeActor actor) {
    final Set<UUID> retained =
        original == null
            ? Set.of()
            : declaredUses(original).map(EntityReference::getId).collect(Collectors.toSet());
    declaredUses(updated)
        .filter(ref -> !retained.contains(ref.getId()))
        .distinct()
        .forEach(
            ref ->
                authorizeAuthor(
                    actor,
                    new OperationContext(ref.getType(), MetadataOperation.VIEW_BASIC),
                    new ResourceContext<>(ref.getType(), ref.getId(), null, Include.NON_DELETED)));
  }

  private static Stream<EntityReference> declaredUses(final AIApplication app) {
    return Stream.of(
            modelReferences(app),
            listOrEmpty(app.getPromptTemplates()).stream(),
            listOrEmpty(app.getMcpServers()).stream())
        .flatMap(Function.identity())
        .filter(Objects::nonNull);
  }

  private static Stream<EntityReference> modelReferences(final AIApplication app) {
    return Stream.concat(
        Stream.ofNullable(app.getPrimaryModel()),
        listOrEmpty(app.getModelConfigurations()).stream()
            .filter(Objects::nonNull)
            .map(ModelConfiguration::getModel)
            .filter(ref -> ref != null && Entity.LLM_MODEL.equals(ref.getType())));
  }

  private static EntityReference resolvePrimaryModel(
      final String fqn, final Supplier<List<EntityReference>> retained) {
    EntityReference model;
    try {
      model = Entity.getEntityReferenceByName(Entity.LLM_MODEL, fqn, Include.ALL);
    } catch (EntityNotFoundException missing) {
      // The create/PUT shape identifies the model by name, even when echoing a deleted model.
      model =
          retained.get().stream()
              .filter(
                  ref ->
                      Entity.LLM_MODEL.equals(ref.getType())
                          && fqn.equals(ref.getFullyQualifiedName()))
              .findFirst()
              .orElseThrow(() -> missing);
    }
    return model;
  }

  private AIApplication storedApplication(final AIApplication app) {
    final String fqn =
        app.getFullyQualifiedName() == null
            ? FullyQualifiedName.quoteName(app.getName())
            : app.getFullyQualifiedName();
    return dao.findEntityByNames(List.of(fqn), Include.ALL).stream().findFirst().orElse(null);
  }

  private static Map<UUID, EntityReference> resolve(
      final String type,
      final Stream<EntityReference> references,
      final Supplier<List<EntityReference>> retained) {
    final var ids =
        references
            .map(
                ref -> {
                  if (ref == null || ref.getId() == null || !type.equals(ref.getType())) {
                    throw new BadRequestException("Expected a " + type + " reference with an id");
                  }
                  return ref.getId();
                })
            .distinct()
            .toList();
    final var resolved =
        Entity.getEntityReferencesByIds(type, ids, Include.NON_DELETED).stream()
            .collect(Collectors.toMap(EntityReference::getId, Function.identity()));
    if (ids.size() != resolved.size()) {
      // A deleted target can remain on its declaring app until it is restored or unlinked.
      // Keep its stored reference so an echo cannot change its metadata.
      retained.get().stream()
          .filter(ref -> type.equals(ref.getType()))
          .forEach(ref -> resolved.putIfAbsent(ref.getId(), ref));
      if (!resolved.keySet().containsAll(ids)) {
        throw new BadRequestException("Unknown or deleted " + type + " reference");
      }
    }
    return resolved;
  }

  private static List<EntityReference> resolveList(
      final String type,
      final List<EntityReference> references,
      final Supplier<List<EntityReference>> retained) {
    final var resolved = resolve(type, listOrEmpty(references).stream(), retained);
    return references == null
        ? null
        : references.stream().map(ref -> resolved.get(ref.getId())).toList();
  }

  @Override
  public void storeEntity(AIApplication aiApplication, boolean update) {
    store(aiApplication, update);
  }

  @Override
  public void storeRelationships(AIApplication aiApplication) {
    // Application uses are indexed in the same transaction as their source row; the lineage edges
    // of the knowledge bases follow it.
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
  protected void store(
      final AIApplication app, final boolean update, final Double expectedVersion) {
    writeApplications(
        List.of(app),
        () -> {
          // A concurrent writer may have removed a legacy declaration since preparation.
          // The locking read is needed only when the submitted app retains one.
          validateModelConfigurations(
              app,
              () ->
                  update
                      ? dao.jsonToEntity(
                          dao.findJsonByIdForUpdate(app.getId(), Include.ALL), app.getId())
                      : null);
          super.store(app, update, expectedVersion);
        });
  }

  @Override
  protected void storeMany(final List<AIApplication> apps) {
    writeApplications(apps, () -> super.storeMany(apps));
  }

  @Override
  protected void updateMany(final List<AIApplication> apps) {
    writeApplications(apps, () -> super.updateMany(apps));
  }

  private void writeApplications(final List<AIApplication> apps, final Runnable writeRows) {
    if (!apps.isEmpty()) {
      executeInTransaction(
          () -> {
            writeRows.run();
            // Bulk upserts can submit several versions of an ID. Read the winner under its row
            // lock.
            final var ids = apps.stream().map(AIApplication::getId).distinct().toList();
            final var stored = dao.findEntitiesByIds(ids, Include.ALL);
            // Target deletion locks the entity before its edges. Writers must take the same order.
            final var edges = new ArrayList<CollectionDAO.EntityRelationshipObject>();
            edges.addAll(
                lockUseTargets(stored, Entity.LLM_MODEL, AIApplicationRepository::modelReferences));
            edges.addAll(
                lockUseTargets(
                    stored, Entity.MCP_SERVER, app -> listOrEmpty(app.getMcpServers()).stream()));
            edges.addAll(
                lockUseTargets(
                    stored,
                    Entity.PROMPT_TEMPLATE,
                    app -> listOrEmpty(app.getPromptTemplates()).stream()));
            EntityDAO.updateInChunks(
                ids.stream().map(UUID::toString).toList(),
                batch ->
                    daoCollection
                        .aiApplicationDAO()
                        .clearApplicationUses(batch, Relationship.USES.ordinal()));
            bulkInsertRelationships(edges);
            return null;
          });
    }
  }

  private List<CollectionDAO.EntityRelationshipObject> lockUseTargets(
      final List<AIApplication> apps,
      final String type,
      final Function<AIApplication, Stream<EntityReference>> references) {
    final var edges = new ArrayList<CollectionDAO.EntityRelationshipObject>();
    for (final var app : apps) {
      references
          .apply(app)
          .filter(Objects::nonNull)
          .filter(ref -> type.equals(ref.getType()))
          .map(EntityReference::getId)
          .filter(Objects::nonNull)
          .distinct()
          .map(
              id ->
                  newRelationship(app.getId(), id, Entity.AI_APPLICATION, type, Relationship.USES))
          .forEach(edges::add);
    }
    if (!edges.isEmpty()) {
      final var targetDao = Entity.getEntityRepository(type).getDao();
      final var ids =
          edges.stream()
              .map(CollectionDAO.EntityRelationshipObject::getToId)
              .distinct()
              .sorted()
              .toList();
      final var existing =
          Set.copyOf(
              EntityDAO.queryInChunks(
                  ids, batch -> targetDao.lockExistingIds(targetDao.getTableName(), batch)));
      // A restore can carry an old configuration whose target has since been permanently deleted.
      edges.removeIf(edge -> !existing.contains(edge.getToId()));
    }
    return edges;
  }

  @Override
  protected void lockRowsForDelete(final List<AIApplication> apps) {
    EntityDAO.queryInChunks(
        entityListToStrings(apps), batch -> dao.lockIdsForUpdate(dao.getTableName(), batch));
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
      if (operation.isPut() && !consolidatingChanges) {
        RegistryDefinition.keepOmitted(entityType, original, updated);
      }
      returnChangedDefinitionToDraft();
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

    private void returnChangedDefinitionToDraft() {
      if (!isApprovedChange()
          && RegistryDefinition.outdatesApproval(entityType, original, updated)) {
        AIAssetStatusSync.returnToDraft(updated);
        trackOwnStageMove("governanceMetadata");
        recordChange(Entity.FIELD_ENTITY_STATUS, EntityStatus.APPROVED, EntityStatus.DRAFT);
      }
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
