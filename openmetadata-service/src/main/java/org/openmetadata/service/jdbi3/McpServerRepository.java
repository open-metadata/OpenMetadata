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

import jakarta.json.JsonPatch;
import java.util.List;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.ai.McpConnectionConfig;
import org.openmetadata.schema.entity.ai.McpServer;
import org.openmetadata.schema.entity.services.McpService;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.change.ChangeSource;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.resources.ai.McpServerResource;
import org.openmetadata.service.resources.ai.RegistryWriteContract;
import org.openmetadata.service.secrets.masker.McpServerMasker;
import org.openmetadata.service.util.EntityUtil.Fields;
import org.openmetadata.service.util.EntityUtil.RelationIncludes;
import org.openmetadata.service.util.FullyQualifiedName;

@Slf4j
@Repository
public class McpServerRepository extends AIApplicationConsumerRepository<McpServer> {
  private static final String SERVER_UPDATE_FIELDS =
      "tools,resources,prompts,governanceMetadata,reviewers";
  private static final String SERVER_PATCH_FIELDS =
      "usedByApplications,tools,resources,prompts,governanceMetadata,reviewers";
  private static final String CONNECTION_CONFIG = "connectionConfig";

  public McpServerRepository() {
    super(
        new EntitySpec<>(
            McpServerResource.COLLECTION_PATH,
            Entity.MCP_SERVER,
            McpServer.class,
            Entity.getCollectionDAO().mcpServerDAO()),
        new MutableFields(SERVER_PATCH_FIELDS, SERVER_UPDATE_FIELDS),
        McpServerResource.CONSUMERS);
    supportsSearch = true;
    // Registration drives an AI asset's stage: AIAssetStatusSync derives it from the registration
    // status when there is one, and the AI governance endpoints move it. Without one the asset
    // starts in Draft, which sits outside the registration approval flow, so saving it records no
    // approval.
    workflowsOwnEntityStatus = false;
  }

  @Override
  public void setFullyQualifiedName(McpServer mcpServer) {
    if (mcpServer.getService() != null) {
      mcpServer.setFullyQualifiedName(
          FullyQualifiedName.add(
              mcpServer.getService().getFullyQualifiedName(), mcpServer.getName()));
    } else {
      mcpServer.setFullyQualifiedName(mcpServer.getName());
    }
  }

  @Override
  public void setFields(McpServer mcpServer, Fields fields, RelationIncludes relationIncludes) {
    super.setFields(mcpServer, fields, relationIncludes);
    mcpServer.setService(getContainer(mcpServer.getId()));
  }

  @Override
  public void restorePatchAttributes(McpServer original, McpServer updated) {
    super.restorePatchAttributes(original, updated);
    updated.withService(original.getService());
  }

  /**
   * The connection is saved masked: its values are never used once saved, and a value never saved
   * cannot be read back. Every save passes here, so it is masked before the change is recorded.
   * ADR:2026-12-15-an-mcp-servers-connection-is-stored-masked
   */
  @Override
  protected void validatePatch(McpServer original, McpServer updated, JsonPatch patch) {
    super.validatePatch(original, updated, patch);
    RegistryWriteContract.SERVER.validatePatch(original, updated, patch);
  }

  @Override
  public void prepare(McpServer mcpServer, boolean update) {
    if (!update) {
      requireVisibleName(mcpServer);
    }
    if (mcpServer.getService() != null) {
      populateService(mcpServer);
    }
    McpServerMasker.maskConnectionConfig(mcpServer.getConnectionConfig());
    AIAssetStatusSync.sync(mcpServer);
  }

  @Override
  protected List<String> getFieldsStrippedFromStorageJson() {
    return List.of("service", McpServerResource.CONSUMERS.name());
  }

  @Override
  public void storeEntity(McpServer mcpServer, boolean update) {
    store(mcpServer, update);
  }

  @Override
  public void storeRelationships(McpServer mcpServer) {
    if (mcpServer.getService() != null) {
      addServiceRelationship(mcpServer, mcpServer.getService());
    }
  }

  @Override
  protected void deleteChildren(UUID id, boolean recursive, boolean hardDelete, String updatedBy) {
    super.deleteChildren(id, recursive, hardDelete, updatedBy);
    if (hardDelete) {
      McpExecutionRepository executionRepo =
          (McpExecutionRepository) Entity.getEntityTimeSeriesRepository(Entity.MCP_EXECUTION);
      executionRepo.deleteByServerId(id);
    }
  }

  @Override
  public EntityRepository<McpServer>.EntityUpdater getUpdater(
      McpServer original, McpServer updated, Operation operation, ChangeSource changeSource) {
    // The stored server can still hold plaintext: a row an older server wrote during an upgrade,
    // or one the entity cache kept across it (a PUT reads the original through the cache).
    // Masking it, change descriptions included, keeps the recorded change and the previous
    // version masked too. The connection as stored is kept for the comparison, so such a row still
    // differs from its masked save and is rewritten. Soft delete and restore save a copy of the
    // stored server that skipped prepare, so the server being saved is masked here too.
    // ADR:2026-12-15-an-mcp-servers-connection-is-stored-masked
    final McpConnectionConfig stored =
        original.getConnectionConfig() == null
            ? null
            : JsonUtils.deepCopy(original.getConnectionConfig(), McpConnectionConfig.class);
    McpServerMasker.mask(original);
    McpServerMasker.mask(updated);
    return new McpServerUpdater(original, updated, operation, stored);
  }

  @Override
  protected void createAndInsertChangeEvent(
      McpServer original,
      McpServer updated,
      ChangeDescription changeDescription,
      EventType eventType) {
    final McpServer eventEntity = JsonUtils.deepCopy(updated, McpServer.class);
    eventEntity.setChangeDescription(
        JsonUtils.deepCopy(changeDescription, ChangeDescription.class));
    McpServerMasker.mask(eventEntity);
    super.createAndInsertChangeEvent(
        original, eventEntity, eventEntity.getChangeDescription(), eventType);
  }

  @Override
  protected EntityReference getParentReference(McpServer entity) {
    return entity.getService();
  }

  @Override
  public EntityInterface<?> getParentEntity(McpServer entity, String fields) {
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

  private void populateService(McpServer mcpServer) {
    if (!Entity.MCP_SERVICE.equals(mcpServer.getService().getType())) {
      throw new BadRequestException("service must reference a " + Entity.MCP_SERVICE);
    }
    McpService service =
        (McpService) getCachedParentOrLoad(mcpServer.getService(), "", Include.NON_DELETED);
    mcpServer.setService(service.getEntityReference());
  }

  public class McpServerUpdater extends DirectConsumerUpdater {
    private final McpConnectionConfig storedConnection;

    public McpServerUpdater(McpServer original, McpServer updated, Operation operation) {
      this(original, updated, operation, original.getConnectionConfig());
    }

    McpServerUpdater(
        McpServer original,
        McpServer updated,
        Operation operation,
        McpConnectionConfig storedConnection) {
      super(original, updated, operation);
      this.storedConnection = storedConnection;
    }

    @Override
    public void entitySpecificUpdate(boolean consolidatingChanges) {
      super.entitySpecificUpdate(consolidatingChanges);
      if (operation.isPut() && !consolidatingChanges) {
        RegistryDefinition.keepOmitted(entityType, original, updated);
      }
      returnChangedDefinitionToDraft();
      recordChange("serverType", original.getServerType(), updated.getServerType());
      recordChange("transportType", original.getTransportType(), updated.getTransportType());
      recordChange("protocolVersion", original.getProtocolVersion(), updated.getProtocolVersion());
      recordChange(
          "developmentStage", original.getDevelopmentStage(), updated.getDevelopmentStage());
      recordChange("serverInfo", original.getServerInfo(), updated.getServerInfo(), true);
      // Compared as stored, so a row still in plaintext records a change and is saved masked; the
      // change itself is masked before anything keeps it.
      recordChange(CONNECTION_CONFIG, connectionBefore(), updated.getConnectionConfig(), true);
      McpServerMasker.maskChangeDescription(changeDescription);
      recordChange("capabilities", original.getCapabilities(), updated.getCapabilities(), true);
      recordChange("tools", original.getTools(), updated.getTools(), true);
      recordChange("resources", original.getResources(), updated.getResources(), true);
      recordChange("prompts", original.getPrompts(), updated.getPrompts(), true);
      recordChange(
          "governanceMetadata",
          original.getGovernanceMetadata(),
          updated.getGovernanceMetadata(),
          true);
      recordChange(
          "dataAccessSummary",
          original.getDataAccessSummary(),
          updated.getDataAccessSummary(),
          true);
      recordChange("usageMetrics", original.getUsageMetrics(), updated.getUsageMetrics(), true);
      recordChange(
          "securityMetrics", original.getSecurityMetrics(), updated.getSecurityMetrics(), true);
      recordChange("sourceCode", original.getSourceCode(), updated.getSourceCode());
      recordChange("deploymentUrl", original.getDeploymentUrl(), updated.getDeploymentUrl());
      recordChange("documentation", original.getDocumentation(), updated.getDocumentation());
    }

    private void returnChangedDefinitionToDraft() {
      if (!isApprovedChange()
          && RegistryDefinition.outdatesApproval(entityType, original, updated)) {
        AIAssetStatusSync.returnToDraft(updated);
        trackOwnStageMove("governanceMetadata");
        recordChange(Entity.FIELD_ENTITY_STATUS, EntityStatus.APPROVED, EntityStatus.DRAFT);
      }
    }

    /**
     * A patch of another field compares the connection too, so a row still in plaintext differs
     * from its masked save and is rewritten even when the patch changes nothing.
     */
    @Override
    protected boolean shouldCompare(final String fieldName) {
      return CONNECTION_CONFIG.equals(fieldName) || super.shouldCompare(fieldName);
    }

    /**
     * A session consolidation rebases original onto the pre-session version, and the save writes
     * that version back as its history row, so it is masked like the request's own original.
     */
    @Override
    protected McpServer getPreviousVersion(McpServer original) {
      return McpServerMasker.mask(super.getPreviousVersion(original));
    }

    /**
     * The stored connection belongs to this request's original only. Once a session consolidation
     * has rebased original onto the pre-session version, the diff starts from that version's.
     */
    private McpConnectionConfig connectionBefore() {
      return original == previous ? original.getConnectionConfig() : storedConnection;
    }
  }
}
