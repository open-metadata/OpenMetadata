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
import static org.openmetadata.schema.type.EventType.ENTITY_UPDATED;
import static org.openmetadata.schema.type.Include.ALL;
import static org.openmetadata.schema.type.Include.NON_DELETED;
import static org.openmetadata.service.Entity.DATA_PRODUCT;
import static org.openmetadata.service.Entity.DOMAIN;
import static org.openmetadata.service.Entity.FIELD_DOMAINS;
import static org.openmetadata.service.Entity.FIELD_EXPERTS;
import static org.openmetadata.service.Entity.FIELD_OWNERS;
import static org.openmetadata.service.Entity.TEAM;
import static org.openmetadata.service.exception.CatalogExceptionMessage.entityNameAlreadyExists;
import static org.openmetadata.service.exception.CatalogExceptionMessage.notReviewer;
import static org.openmetadata.service.util.EntityUtil.fieldDeleted;
import static org.openmetadata.service.util.EntityUtil.mergedInheritedEntityRefs;
import static org.openmetadata.service.util.LineageUtil.addDomainLineage;
import static org.openmetadata.service.util.LineageUtil.removeDataProductsLineage;
import static org.openmetadata.service.util.LineageUtil.removeDomainLineage;

import com.google.common.collect.Lists;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.jdbi.v3.sqlobject.transaction.Transaction;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.domains.DataProductPortsView;
import org.openmetadata.schema.api.domains.PaginatedEntities;
import org.openmetadata.schema.entity.domains.DataProduct;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.type.ApiStatus;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.type.api.BulkAssets;
import org.openmetadata.schema.type.api.BulkOperationResult;
import org.openmetadata.schema.type.api.BulkResponse;
import org.openmetadata.schema.type.change.ChangeSource;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.events.lifecycle.EntityLifecycleEventDispatcher;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.FeedRepository.TaskWorkflow;
import org.openmetadata.service.jdbi3.FeedRepository.ThreadContext;
import org.openmetadata.service.resources.domains.DataProductResource;
import org.openmetadata.service.resources.feeds.MessageParser.EntityLink;
import org.openmetadata.service.rules.RuleEngine;
import org.openmetadata.service.rules.RuleValidationException;
import org.openmetadata.service.search.DefaultInheritedFieldEntitySearch;
import org.openmetadata.service.search.EntityBuilderConstant;
import org.openmetadata.service.search.InheritedFieldEntitySearch;
import org.openmetadata.service.search.InheritedFieldEntitySearch.InheritedFieldQuery;
import org.openmetadata.service.search.InheritedFieldEntitySearch.InheritedFieldResult;
import org.openmetadata.service.search.PropagationDescriptor;
import org.openmetadata.service.search.QueryFilterBuilder;
import org.openmetadata.service.search.SearchIndexRetryQueue;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.security.AuthorizationException;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.EntityUtil.Fields;
import org.openmetadata.service.util.EntityUtil.RelationIncludes;
import org.openmetadata.service.util.EntityWithType;
import org.openmetadata.service.util.FullyQualifiedName;
import org.openmetadata.service.util.IntakeFormValidator;
import org.openmetadata.service.util.LineageUtil;

@Slf4j
public class DataProductRepository extends EntityRepository<DataProduct> {
  private static final String UPDATE_FIELDS =
      "experts,domains"; // Domain can now be updated with asset migration

  // Identifies the "Data Product Domain Validation" rule by its operation, not its editable name.
  private static final String DATA_PRODUCT_DOMAIN_MATCH_OPERATION =
      "validateDataProductDomainMatch";

  // Max assets read in one batch while reconciling: parents whose children are discovered,
  // descendants whose domains/data products are hydrated, or direct assets whose inherited domains
  // are resolved.
  // Bounds peak heap to ~O(chunk * tree-depth) instead of O(widest level) — the same reason
  // bulkHardDeleteSubtree chunks each level (a database with hundreds of thousands of tables would
  // otherwise load the whole level into the heap in one shot).
  private static final int RECONCILE_CHUNK_SIZE = 200;

  /**
   * The assets a domain move re-homes, the old subdomains each of them directly holds, and the old
   * domains each asset's lineage counted toward (its own domains, else the inherited ones).
   */
  private record DomainMovePlan(
      List<CollectionDAO.EntityRelationshipRecord> moving,
      Map<UUID, List<EntityReference>> heldSubdomainsByAsset,
      List<EntityReference> inheritedSubdomains,
      Map<UUID, List<EntityReference>> lineageDomainsByAsset) {
    /** Every old subdomain a re-homed asset held or inherited; search drops them all. */
    List<EntityReference> subdomainsLeft() {
      return Stream.concat(
              heldSubdomainsByAsset.values().stream().flatMap(List::stream),
              inheritedSubdomains.stream())
          .distinct()
          .toList();
    }
  }

  private InheritedFieldEntitySearch inheritedFieldEntitySearch;

  public DataProductRepository() {
    this(true);
  }

  protected DataProductRepository(boolean registerEntity) {
    super(
        DataProductResource.COLLECTION_PATH,
        Entity.DATA_PRODUCT,
        DataProduct.class,
        Entity.getCollectionDAO().dataProductDAO(),
        UPDATE_FIELDS,
        UPDATE_FIELDS,
        Set.of(),
        registerEntity);
    supportsSearch = true;
    renameAllowed = true;

    // Initialize inherited field search
    if (searchRepository != null) {
      inheritedFieldEntitySearch = new DefaultInheritedFieldEntitySearch(searchRepository);
    }

    // Register bulk field fetchers for efficient database operations
    fieldFetchers.put("experts", this::fetchAndSetExperts);
  }

  @Override
  public List<PropagationDescriptor> getSearchPropagationDescriptors() {
    return relabeledByReference(super.getSearchPropagationDescriptors());
  }

  @Override
  public void setFields(DataProduct entity, Fields fields, RelationIncludes relationIncludes) {
    // Assets, inputPorts, outputPorts are accessed via dedicated paginated APIs:
    // GET /v1/dataProducts/{id}/assets
    // GET /v1/dataProducts/{id}/inputPorts
    // GET /v1/dataProducts/{id}/outputPorts
    // GET /v1/dataProducts/{id}/portsView
  }

  @Override
  public void setFieldsInBulk(Fields fields, List<DataProduct> entities) {
    fetchAndSetFields(entities, fields);
    setInheritedFields(entities, fields);
    for (DataProduct entity : entities) {
      clearFieldsInternal(entity, fields);
    }
  }

  private void fetchAndSetExperts(List<DataProduct> dataProducts, Fields fields) {
    if (!fields.contains("experts") || dataProducts == null || dataProducts.isEmpty()) {
      return;
    }
    setFieldFromMap(true, dataProducts, batchFetchExperts(dataProducts), DataProduct::setExperts);
  }

  @Override
  public void clearFields(DataProduct entity, Fields fields) {
    // Assets field is deprecated - use GET /v1/dataProducts/{id}/assets API
    entity.setAssets(null);
  }

  @Override
  public void prepare(DataProduct entity, boolean update) {
    // Parent, Experts, Owner, Assets are already validated
    IntakeFormValidator.validate(entity, Entity.DATA_PRODUCT);
  }

  @Override
  public void storeEntity(DataProduct entity, boolean update) {
    // Ports are stored as relationships via dedicated APIs, not in entity JSON
    store(entity, update);
  }

  @Override
  protected void clearEntitySpecificRelationshipsForMany(List<DataProduct> entities) {
    if (entities.isEmpty()) return;
    List<UUID> ids = entities.stream().map(DataProduct::getId).toList();
    deleteToMany(ids, Entity.DATA_PRODUCT, Relationship.CONTAINS, Entity.DOMAIN);
    deleteFromMany(ids, Entity.DATA_PRODUCT, Relationship.EXPERT, Entity.USER);
  }

  @Override
  public void storeRelationships(DataProduct entity) {
    for (EntityReference domain : listOrEmpty(entity.getDomains())) {
      addRelationship(
          domain.getId(),
          entity.getId(),
          Entity.DOMAIN,
          Entity.DATA_PRODUCT,
          Relationship.CONTAINS);
    }
    for (EntityReference expert : listOrEmpty(entity.getExperts())) {
      addRelationship(
          entity.getId(), expert.getId(), Entity.DATA_PRODUCT, Entity.USER, Relationship.EXPERT);
    }
    // Ports and assets are managed via dedicated bulk APIs:
    // PUT /v1/dataProducts/{name}/inputPorts/add
    // PUT /v1/dataProducts/{name}/outputPorts/add
    // PUT /v1/dataProducts/{name}/assets/add
  }

  public final EntityReference getDomain(Domain domain) {
    return getFromEntityRef(domain.getId(), Relationship.CONTAINS, DOMAIN, false);
  }

  /**
   * Detach this data product from a set of domains that are being hard-deleted, while it still
   * belongs to at least one surviving domain. Removes the containment relationships, then bumps the
   * version, writes version history and emits an {@code ENTITY_UPDATED} change event using the same
   * {@code domains} field shape as an explicit domain PATCH, so audit/version history and downstream
   * consumers (webhooks, alerts) stay consistent with a normal domain change.
   */
  public void detachFromDeletingDomains(
      UUID dataProductId, List<UUID> deletingDomainIds, String updatedBy) {
    DataProduct original = loadForDomainDetach(dataProductId);
    List<EntityReference> originalDomains = listOrEmpty(original.getDomains());
    removeDomainContainment(dataProductId, deletingDomainIds);
    List<EntityReference> updatedDomains = getDomains(original, ALL);
    List<EntityReference> removedDomains = subtractById(originalDomains, updatedDomains);
    if (!removedDomains.isEmpty()) {
      removeDomainLineageForDetached(dataProductId, removedDomains);
      persistDomainDetachVersion(original, updatedDomains, removedDomains, updatedBy);
    }
  }

  private void removeDomainLineageForDetached(
      UUID dataProductId, List<EntityReference> removedDomains) {
    for (EntityReference removedDomain : removedDomains) {
      removeDomainLineage(dataProductId, DATA_PRODUCT, removedDomain);
    }
  }

  private DataProduct loadForDomainDetach(UUID dataProductId) {
    DataProduct dataProduct = find(dataProductId, ALL, false);
    setFieldsInternal(dataProduct, getPutFields());
    setInheritedFields(dataProduct, getPutFields());
    return dataProduct;
  }

  private void removeDomainContainment(UUID dataProductId, List<UUID> deletingDomainIds) {
    for (UUID domainId : listOrEmpty(deletingDomainIds)) {
      deleteRelationship(domainId, DOMAIN, dataProductId, DATA_PRODUCT, Relationship.CONTAINS);
      deleteRelationship(domainId, DOMAIN, dataProductId, DATA_PRODUCT, Relationship.HAS);
    }
  }

  private List<EntityReference> subtractById(
      List<EntityReference> from, List<EntityReference> toRemove) {
    return from.stream()
        .filter(ref -> toRemove.stream().noneMatch(kept -> kept.getId().equals(ref.getId())))
        .toList();
  }

  private void persistDomainDetachVersion(
      DataProduct original,
      List<EntityReference> updatedDomains,
      List<EntityReference> removedDomains,
      String updatedBy) {
    DataProduct updated = JsonUtils.deepCopy(original, DataProduct.class);
    updated.setDomains(updatedDomains);
    updated.setVersion(EntityUtil.nextVersion(original.getVersion()));
    updated.setUpdatedAt(System.currentTimeMillis());
    updated.setUpdatedBy(updatedBy != null ? updatedBy : original.getUpdatedBy());

    ChangeDescription change = new ChangeDescription().withPreviousVersion(original.getVersion());
    fieldDeleted(change, FIELD_DOMAINS, JsonUtils.pojoToJson(removedDomains));
    updated.setChangeDescription(change);

    String versionExtension = EntityUtil.getVersionExtension(DATA_PRODUCT, original.getVersion());
    daoCollection
        .entityExtensionDAO()
        .insert(original.getId(), versionExtension, DATA_PRODUCT, JsonUtils.pojoToJson(original));
    storeEntity(updated, true);
    invalidate(updated);
    createAndInsertChangeEvent(original, updated, change, ENTITY_UPDATED);
  }

  /**
   * Re-index data products detached during a domain hard-delete cascade. If a post-commit search
   * deferral scope is active, use it. Otherwise record a durable retry row so the document is rebuilt
   * from committed DB state instead of mutating Elasticsearch inside the delete transaction.
   */
  public void reindexAfterDomainDetach(Set<UUID> dataProductIds) {
    if (nullOrEmpty(dataProductIds)) {
      return;
    }
    for (UUID dataProductId : dataProductIds) {
      if (searchRepository != null && SearchRepository.isSearchWriteDeferralActive()) {
        reindexDetachedProduct(dataProductId);
      } else {
        SearchIndexRetryQueue.enqueue(
            dataProductId.toString(),
            null,
            DATA_PRODUCT,
            "domainDetach: deferred reindex after domain hard-delete");
      }
    }
  }

  private void reindexDetachedProduct(UUID dataProductId) {
    try {
      DataProduct dataProduct = find(dataProductId, ALL, false);
      setFieldsInternal(dataProduct, getPutFields());
      searchRepository.updateEntityIndex(dataProduct);
    } catch (EntityNotFoundException e) {
      // A retained product can still be hard-deleted elsewhere in the same domain cascade.
      // This loop runs post-commit, so skip the vanished product and keep reindexing the rest.
      LOG.debug(
          "Skipping post-detach reindex for data product {} which no longer exists after the domain delete cascade",
          dataProductId);
    }
  }

  @Override
  public void setInheritedFields(DataProduct dataProduct, Fields fields) {
    boolean inheritOwners = fields.contains(FIELD_OWNERS) && nullOrEmpty(dataProduct.getOwners());
    boolean inheritExperts =
        fields.contains(FIELD_EXPERTS) && nullOrEmpty(dataProduct.getExperts());
    if (!inheritOwners && !inheritExperts) {
      return;
    }

    // Domains may not be part of requested response fields, but they are required to derive
    // inherited owners/experts.
    List<EntityReference> domains = getDomains(dataProduct);
    if (!nullOrEmpty(domains)) {
      List<EntityReference> owners = new ArrayList<>();
      List<EntityReference> experts = new ArrayList<>();

      for (EntityReference domainRef : domains) {
        Domain domain = Entity.getEntity(DOMAIN, domainRef.getId(), "owners,experts", ALL);
        owners = mergedInheritedEntityRefs(owners, domain.getOwners());
        experts = mergedInheritedEntityRefs(experts, domain.getExperts());
      }
      // inherit only if applicable and empty
      if (inheritOwners) {
        dataProduct.setOwners(owners);
      }
      if (inheritExperts) {
        dataProduct.setExperts(experts);
      }
    }
  }

  @Override
  public EntityRepository<DataProduct>.EntityUpdater getUpdater(
      DataProduct original, DataProduct updated, Operation operation, ChangeSource changeSource) {
    return new DataProductUpdater(original, updated, operation);
  }

  public BulkOperationResult bulkAddAssets(String domainName, BulkAssets request, String userName) {
    DataProduct dataProduct = getByName(null, domainName, getFields("id"));
    BulkOperationResult result =
        bulkAssetsOperation(
            dataProduct.getId(), DATA_PRODUCT, Relationship.HAS, request, true, userName);
    if (result.getStatus().equals(ApiStatus.SUCCESS)) {
      for (EntityReference ref : listOrEmpty(request.getAssets())) {
        LineageUtil.addDataProductsLineage(
            ref.getId(), ref.getType(), List.of(dataProduct.getEntityReference()));
      }
    }
    return result;
  }

  public BulkOperationResult bulkRemoveAssets(
      String domainName, BulkAssets request, String userName) {
    DataProduct dataProduct = getByName(null, domainName, getFields("id"));
    BulkOperationResult result =
        bulkAssetsOperation(
            dataProduct.getId(), DATA_PRODUCT, Relationship.HAS, request, false, userName);
    for (BulkResponse response : listOrEmpty(result.getSuccessRequest())) {
      EntityReference ref = (EntityReference) response.getRequest();
      LineageUtil.removeDataProductsLineage(
          ref.getId(), ref.getType(), List.of(dataProduct.getEntityReference()));
      deleteRelationship(
          dataProduct.getId(), DATA_PRODUCT, ref.getId(), ref.getType(), Relationship.OUTPUT_PORT);
    }
    return result;
  }

  public BulkOperationResult bulkAddInputPorts(
      String dataProductName, BulkAssets request, String updatedBy) {
    return bulkPortsOperation(dataProductName, request, Relationship.INPUT_PORT, true, updatedBy);
  }

  public BulkOperationResult bulkRemoveInputPorts(
      String dataProductName, BulkAssets request, String updatedBy) {
    return bulkPortsOperation(dataProductName, request, Relationship.INPUT_PORT, false, updatedBy);
  }

  public BulkOperationResult bulkAddOutputPorts(
      String dataProductName, BulkAssets request, String updatedBy) {
    return bulkPortsOperation(dataProductName, request, Relationship.OUTPUT_PORT, true, updatedBy);
  }

  public BulkOperationResult bulkRemoveOutputPorts(
      String dataProductName, BulkAssets request, String updatedBy) {
    return bulkPortsOperation(dataProductName, request, Relationship.OUTPUT_PORT, false, updatedBy);
  }

  @Transaction
  private BulkOperationResult bulkPortsOperation(
      String dataProductNameOrId,
      BulkAssets request,
      Relationship relationship,
      boolean isAdd,
      String updatedBy) {
    DataProduct dataProduct = resolveDataProduct(dataProductNameOrId);
    return executeBulkPortsOperation(dataProduct, request, relationship, isAdd, updatedBy);
  }

  private DataProduct resolveDataProduct(String nameOrId) {
    try {
      UUID id = UUID.fromString(nameOrId);
      return get(null, id, getFields("id"));
    } catch (IllegalArgumentException e) {
      return getByName(null, nameOrId, getFields("id"));
    }
  }

  private BulkOperationResult executeBulkPortsOperation(
      DataProduct dataProduct,
      BulkAssets request,
      Relationship relationship,
      boolean isAdd,
      String updatedBy) {
    BulkOperationResult result =
        new BulkOperationResult().withStatus(ApiStatus.SUCCESS).withDryRun(false);
    List<BulkResponse> success = new ArrayList<>();
    List<BulkResponse> failed = new ArrayList<>();

    List<EntityReference> assets = new ArrayList<>(listOrEmpty(request.getAssets()));
    EntityUtil.populateEntityReferences(assets);

    String fieldName = relationship == Relationship.INPUT_PORT ? "inputPorts" : "outputPorts";

    Relationship oppositeRelationship =
        relationship == Relationship.INPUT_PORT
            ? Relationship.OUTPUT_PORT
            : Relationship.INPUT_PORT;

    Set<UUID> oppositePortIds = Set.of();
    Set<UUID> dataProductAssetIds = Set.of();
    if (isAdd) {
      oppositePortIds =
          daoCollection
              .relationshipDAO()
              .findTo(dataProduct.getId(), DATA_PRODUCT, oppositeRelationship.ordinal())
              .stream()
              .map(CollectionDAO.EntityRelationshipRecord::getId)
              .collect(Collectors.toCollection(HashSet::new));
      if (relationship == Relationship.OUTPUT_PORT) {
        dataProductAssetIds =
            daoCollection
                .relationshipDAO()
                .findTo(dataProduct.getId(), DATA_PRODUCT, Relationship.HAS.ordinal())
                .stream()
                .map(CollectionDAO.EntityRelationshipRecord::getId)
                .collect(Collectors.toCollection(HashSet::new));
      }
    }

    for (EntityReference ref : assets) {
      result.setNumberOfRowsProcessed(result.getNumberOfRowsProcessed() + 1);

      if (isAdd) {
        if (!isPortEligibleType(ref.getType())) {
          String msg =
              String.format(
                  "Asset '%s' of type '%s' cannot be added as a port; ports must reference a data asset",
                  ref.getFullyQualifiedName(), ref.getType());
          failed.add(new BulkResponse().withRequest(ref).withMessage(msg));
          result.setNumberOfRowsFailed(result.getNumberOfRowsFailed() + 1);
          result.setStatus(ApiStatus.PARTIAL_SUCCESS);
          continue;
        }

        if (oppositePortIds.contains(ref.getId())) {
          String oppositePortType =
              oppositeRelationship == Relationship.INPUT_PORT ? "input" : "output";
          String msg =
              String.format(
                  "Asset '%s' is already an %s port of this data product; an asset cannot be both an input and an output port",
                  ref.getFullyQualifiedName(), oppositePortType);
          failed.add(new BulkResponse().withRequest(ref).withMessage(msg));
          result.setNumberOfRowsFailed(result.getNumberOfRowsFailed() + 1);
          result.setStatus(ApiStatus.PARTIAL_SUCCESS);
          continue;
        }

        if (relationship == Relationship.OUTPUT_PORT
            && !dataProductAssetIds.contains(ref.getId())) {
          String msg =
              String.format(
                  "Asset '%s' must belong to the data product before it can be added as an output port",
                  ref.getFullyQualifiedName());
          failed.add(new BulkResponse().withRequest(ref).withMessage(msg));
          result.setNumberOfRowsFailed(result.getNumberOfRowsFailed() + 1);
          result.setStatus(ApiStatus.PARTIAL_SUCCESS);
          continue;
        }

        addRelationship(
            dataProduct.getId(), ref.getId(), DATA_PRODUCT, ref.getType(), relationship);
      } else {
        deleteRelationship(
            dataProduct.getId(), DATA_PRODUCT, ref.getId(), ref.getType(), relationship);
      }

      success.add(new BulkResponse().withRequest(ref));
      result.setNumberOfRowsPassed(result.getNumberOfRowsPassed() + 1);

      EntityLifecycleEventDispatcher.getInstance()
          .onEntityUpdated(dataProduct.getEntityReference(), null);
    }

    result.withSuccessRequest(success).withFailedRequest(failed);

    if (success.isEmpty() && !failed.isEmpty()) {
      result.setStatus(ApiStatus.FAILURE);
    }

    if (!success.isEmpty()) {
      List<EntityReference> successAssets =
          success.stream().map(r -> (EntityReference) r.getRequest()).collect(Collectors.toList());
      ChangeDescription change =
          addBulkAddRemoveChangeDescription(dataProduct.getVersion(), isAdd, successAssets, null);
      if (!change.getFieldsAdded().isEmpty()) {
        change.getFieldsAdded().get(0).setName(fieldName);
      }
      if (!change.getFieldsDeleted().isEmpty()) {
        change.getFieldsDeleted().get(0).setName(fieldName);
      }
      ChangeEvent changeEvent =
          getChangeEvent(dataProduct, change, DATA_PRODUCT, dataProduct.getVersion(), updatedBy);
      Entity.getCollectionDAO().changeEventDAO().insert(JsonUtils.pojoToJson(changeEvent));
      DataProduct entityToUpdate = get(null, dataProduct.getId(), getFields("*"));
      entityToUpdate.setChangeDescription(change);
      entityToUpdate.setUpdatedBy(updatedBy);
      storeEntity(entityToUpdate, true);
      invalidate(entityToUpdate);
    }

    return result;
  }

  public ResultList<EntityReference> getDataProductAssets(
      UUID dataProductId, int limit, int offset) {
    DataProduct dataProduct = get(null, dataProductId, getFields("id,fullyQualifiedName"));

    if (inheritedFieldEntitySearch == null) {
      LOG.warn("Search is unavailable for data product assets. Returning empty list.");
      return new ResultList<>(new ArrayList<>(), null, null, 0);
    }

    // Use InheritedFieldQuery for data product assets
    InheritedFieldQuery query =
        InheritedFieldQuery.forDataProduct(dataProduct.getFullyQualifiedName(), offset, limit);

    InheritedFieldResult result =
        inheritedFieldEntitySearch.getEntitiesForField(
            query,
            () -> {
              LOG.warn(
                  "Search fallback for data product {} assets. Returning empty list.",
                  dataProduct.getFullyQualifiedName());
              return new InheritedFieldResult(new ArrayList<>(), 0);
            });

    return new ResultList<>(result.entities(), null, null, result.total());
  }

  public ResultList<EntityReference> getDataProductAssetsByName(
      String dataProductName, int limit, int offset) {
    DataProduct dataProduct = getByName(null, dataProductName, getFields("id,fullyQualifiedName"));
    return getDataProductAssets(dataProduct.getId(), limit, offset);
  }

  public Map<String, Integer> getAllDataProductsWithAssetsCount() {
    if (inheritedFieldEntitySearch == null) {
      LOG.warn("Search unavailable for data product asset counts");
      return new HashMap<>();
    }

    List<DataProduct> allDataProducts =
        listAll(getFields("fullyQualifiedName"), new ListFilter(null));
    Map<String, Integer> dataProductAssetCounts = new LinkedHashMap<>();

    for (DataProduct dataProduct : allDataProducts) {
      dataProductAssetCounts.put(dataProduct.getFullyQualifiedName(), 0);
    }

    String queryFilter =
        QueryFilterBuilder.buildGenericAssetsCountFilter("dataProducts.fullyQualifiedName", false);
    Map<String, Integer> exactCounts =
        inheritedFieldEntitySearch.getAggregatedCountsByField(
            "dataProducts.fullyQualifiedName",
            queryFilter,
            EntityBuilderConstant.MAX_AGGREGATE_SIZE);

    for (Map.Entry<String, Integer> entry : exactCounts.entrySet()) {
      dataProductAssetCounts.computeIfPresent(
          entry.getKey(), (ignored, current) -> entry.getValue());
    }

    return dataProductAssetCounts;
  }

  public ResultList<EntityWithType> getPaginatedInputPorts(
      UUID dataProductId, String fields, int limit, int offset) {
    return getPaginatedPorts(dataProductId, Relationship.INPUT_PORT, fields, limit, offset);
  }

  public ResultList<EntityWithType> getPaginatedInputPortsByName(
      String dataProductName, String fields, int limit, int offset) {
    DataProduct dataProduct = getByName(null, dataProductName, getFields("id"));
    return getPaginatedInputPorts(dataProduct.getId(), fields, limit, offset);
  }

  public ResultList<EntityWithType> getPaginatedOutputPorts(
      UUID dataProductId, String fields, int limit, int offset) {
    return getPaginatedPorts(dataProductId, Relationship.OUTPUT_PORT, fields, limit, offset);
  }

  public ResultList<EntityWithType> getPaginatedOutputPortsByName(
      String dataProductName, String fields, int limit, int offset) {
    DataProduct dataProduct = getByName(null, dataProductName, getFields("id"));
    return getPaginatedOutputPorts(dataProduct.getId(), fields, limit, offset);
  }

  // A port must reference a data asset: a real, non-time-series entity whose schema declares a
  // dataProducts field (same rule the assets API uses). Excludes pseudo-types like tableColumn.
  private static boolean isPortEligibleType(String entityType) {
    return entityType != null
        && Entity.hasEntityRepository(entityType)
        && !Entity.isTimeSeriesEntity(entityType)
        && Entity.entityHasField(entityType, Entity.FIELD_DATA_PRODUCTS);
  }

  private ResultList<EntityWithType> getPaginatedPorts(
      UUID dataProductId, Relationship relationship, String fields, int limit, int offset) {
    List<CollectionDAO.EntityRelationshipRecord> relationshipRecords =
        daoCollection
            .relationshipDAO()
            .findToWithOffset(
                dataProductId, DATA_PRODUCT, List.of(relationship.ordinal()), offset, limit);

    int total =
        daoCollection
            .relationshipDAO()
            .countFindTo(dataProductId, DATA_PRODUCT, List.of(relationship.ordinal()));

    if (relationshipRecords.isEmpty()) {
      return new ResultList<>(Collections.emptyList(), offset, total);
    }

    // Group by entity type for bulk fetching
    Map<String, List<EntityReference>> refsByType = new HashMap<>();
    for (CollectionDAO.EntityRelationshipRecord record : relationshipRecords) {
      EntityReference ref = new EntityReference().withId(record.getId()).withType(record.getType());
      refsByType.computeIfAbsent(record.getType(), k -> new ArrayList<>()).add(ref);
    }

    // Bulk fetch entities by type, keyed by each entity's own id. NON_DELETED filtering and the
    // absence of an ORDER BY mean getEntities may return fewer entities than requested and in a
    // different order, so keying by request-list index would misattribute or drop rows.
    // Use empty string if fields is null to avoid NPE
    String fieldsToFetch = fields != null ? fields : "";
    Map<UUID, EntityWithType> entitiesById = new HashMap<>();
    for (Map.Entry<String, List<EntityReference>> entry : refsByType.entrySet()) {
      String entityType = entry.getKey();
      List<EntityInterface> entitiesOfType =
          Entity.getEntities(entry.getValue(), fieldsToFetch, NON_DELETED);
      for (EntityInterface entity : entitiesOfType) {
        entitiesById.put(entity.getId(), new EntityWithType(entity, entityType));
      }
    }

    // Preserve original order from relationship records
    List<EntityWithType> entities = new ArrayList<>();
    for (CollectionDAO.EntityRelationshipRecord record : relationshipRecords) {
      EntityWithType entity = entitiesById.get(record.getId());
      if (entity != null) {
        entities.add(entity);
      }
    }

    return new ResultList<>(entities, offset, total);
  }

  public DataProductPortsView getPortsView(
      UUID dataProductId,
      String fields,
      int inputLimit,
      int inputOffset,
      int outputLimit,
      int outputOffset) {
    DataProduct dataProduct = get(null, dataProductId, getFields("id,fullyQualifiedName"));
    return buildPortsView(dataProduct, fields, inputLimit, inputOffset, outputLimit, outputOffset);
  }

  public DataProductPortsView getPortsViewByName(
      String dataProductName,
      String fields,
      int inputLimit,
      int inputOffset,
      int outputLimit,
      int outputOffset) {
    DataProduct dataProduct = getByName(null, dataProductName, getFields("id,fullyQualifiedName"));
    return buildPortsView(dataProduct, fields, inputLimit, inputOffset, outputLimit, outputOffset);
  }

  @SuppressWarnings("unchecked")
  private DataProductPortsView buildPortsView(
      DataProduct dataProduct,
      String fields,
      int inputLimit,
      int inputOffset,
      int outputLimit,
      int outputOffset) {
    ResultList<EntityWithType> inputPorts =
        getPaginatedInputPorts(dataProduct.getId(), fields, inputLimit, inputOffset);
    ResultList<EntityWithType> outputPorts =
        getPaginatedOutputPorts(dataProduct.getId(), fields, outputLimit, outputOffset);

    return new DataProductPortsView()
        .withEntity(dataProduct.getEntityReference())
        .withInputPorts(
            new PaginatedEntities()
                .withData((List) inputPorts.getData())
                .withPaging(inputPorts.getPaging()))
        .withOutputPorts(
            new PaginatedEntities()
                .withData((List) outputPorts.getData())
                .withPaging(outputPorts.getPaging()));
  }

  /**
   * Locking the rows before the relationship sweep makes the delete, direct or through a domain
   * cascade, wait for a writer that has share-locked a data product to link an asset (see {@code
   * EntityRepository#lockDataProducts}), so the sweep removes the writer's edge instead of running
   * before it commits and leaving it behind.
   */
  @Override
  protected void lockRowsForDelete(List<DataProduct> dataProducts) {
    List<String> ids =
        dataProducts.stream().map(dataProduct -> dataProduct.getId().toString()).toList();
    EntityDAO.queryInChunks(ids, chunk -> dao.lockIdsForUpdate(dao.getTableName(), chunk));
  }

  @Transaction
  @Override
  protected BulkOperationResult bulkAssetsOperation(
      UUID entityId,
      String fromEntity,
      Relationship relationship,
      BulkAssets request,
      boolean isAdd,
      String userName) {
    boolean dryRun = Boolean.TRUE.equals(request.getDryRun());
    BulkOperationResult result =
        new BulkOperationResult().withStatus(ApiStatus.SUCCESS).withDryRun(dryRun);
    List<BulkResponse> success = new ArrayList<>();
    List<BulkResponse> failed = new ArrayList<>();

    ArrayList<EntityReference> assets = new ArrayList<>(listOrEmpty(request.getAssets()));
    EntityUtil.populateEntityReferences(assets);

    // Get the data product reference for validation
    DataProduct dataProduct = find(entityId, ALL);
    EntityReference dataProductRef = dataProduct.getEntityReference();

    // Group assets by type for efficient fetching
    Map<String, List<EntityReference>> assetsByType = new HashMap<>();
    for (EntityReference asset : assets) {
      assetsByType.computeIfAbsent(asset.getType(), k -> new ArrayList<>()).add(asset);
    }

    // Fetch all asset entities grouped by type so add-validation can still run during dryRun
    Map<UUID, EntityInterface> assetEntitiesMap = new HashMap<>();
    if (isAdd && !assets.isEmpty()) {
      for (Map.Entry<String, List<EntityReference>> entry : assetsByType.entrySet()) {
        List<EntityInterface> entitiesOfType =
            Entity.getEntities(entry.getValue(), "domains,dataProducts", ALL);
        // Key by each entity's own id; getEntities may reorder or drop rows relative to the
        // request list, so request-index zipping would validate the wrong asset.
        for (EntityInterface entity : entitiesOfType) {
          assetEntitiesMap.put(entity.getId(), entity);
        }
      }
    }

    for (EntityReference ref : assets) {
      result.setNumberOfRowsProcessed(result.getNumberOfRowsProcessed() + 1);

      try {
        if (isAdd) {
          EntityInterface assetEntity = assetEntitiesMap.get(ref.getId());
          if (assetEntity == null) {
            throw new IllegalStateException("Asset entity not found for ID: " + ref.getId());
          }
          validateAssetDataProductAssignment(assetEntity, dataProductRef);
        }

        if (dryRun) {
          success.add(new BulkResponse().withRequest(ref));
          result.setNumberOfRowsPassed(result.getNumberOfRowsPassed() + 1);
          continue;
        }

        if (isAdd) {
          // The edge and the share lock on this data product commit together, so a concurrent
          // hard delete either waits for the edge and sweeps it, or commits first and the add
          // fails here instead of leaving an edge to a deleted data product.
          flushInOneTransaction(
              () -> {
                lockDataProducts(List.of(dataProductRef));
                addRelationship(entityId, ref.getId(), fromEntity, ref.getType(), relationship);
              });
        } else {
          deleteRelationship(entityId, fromEntity, ref.getId(), ref.getType(), relationship);
        }

        // The asset's stored entity JSON has `dataProducts` stripped
        // (FIELDS_STORED_AS_RELATIONSHIPS) and re-derived from entity_relationship on read.
        // Drop every cached variant of the asset so the next read rebuilds it from the
        // freshly-written relationships.
        invalidateCacheForEntity(ref.getType(), ref.getId(), ref.getFullyQualifiedName());

        success.add(new BulkResponse().withRequest(ref));
        result.setNumberOfRowsPassed(result.getNumberOfRowsPassed() + 1);

        searchRepository.updateEntity(ref);
      } catch (RuleValidationException e) {
        LOG.warn(
            "Validation failed for asset {} in bulk operation: {}", ref.getId(), e.getMessage());
        failed.add(new BulkResponse().withRequest(ref).withMessage(e.getMessage()));
        result.setNumberOfRowsFailed(result.getNumberOfRowsFailed() + 1);
        result.setStatus(ApiStatus.PARTIAL_SUCCESS);
      } catch (Exception e) {
        LOG.error(
            "Unexpected error during bulk operation for asset {}: {}",
            ref.getId(),
            e.getMessage(),
            e);
        failed.add(
            new BulkResponse().withRequest(ref).withMessage("Internal error: " + e.getMessage()));
        result.setNumberOfRowsFailed(result.getNumberOfRowsFailed() + 1);
        result.setStatus(ApiStatus.PARTIAL_SUCCESS);
      }
    }

    result.withSuccessRequest(success).withFailedRequest(failed);

    // If all operations failed, mark as failure
    if (success.isEmpty() && !failed.isEmpty()) {
      result.setStatus(ApiStatus.FAILURE);
    }

    // Create a Change Event on successful operations (skip when dryRun makes no changes)
    if (!dryRun && !success.isEmpty()) {
      EntityInterface entityInterface = Entity.getEntity(fromEntity, entityId, "id", ALL);
      List<EntityReference> successfulAssets = new ArrayList<>();
      for (BulkResponse response : success) {
        successfulAssets.add((EntityReference) response.getRequest());
      }
      ChangeDescription change =
          addBulkAddRemoveChangeDescription(
              entityInterface.getVersion(), isAdd, successfulAssets, null);
      String eventUserName = userName != null ? userName : entityInterface.getUpdatedBy();
      ChangeEvent changeEvent =
          getChangeEvent(
              entityInterface, change, fromEntity, entityInterface.getVersion(), eventUserName);
      Entity.getCollectionDAO().changeEventDAO().insert(JsonUtils.pojoToJson(changeEvent));
    }

    return result;
  }

  /**
   * Validates that an asset can be assigned to a data product according to configured rules.
   * This method leverages the RuleEngine to validate domain matching rules that are enabled.
   *
   * @param assetEntity The asset entity interface (pre-fetched with domains,dataProducts)
   * @param dataProductRef The data product entity reference
   * @throws RuleValidationException if validation fails
   */
  private void validateAssetDataProductAssignment(
      EntityInterface assetEntity, EntityReference dataProductRef) {
    try {

      List<EntityReference> currentDataProducts = listOrEmpty(assetEntity.getDataProducts());
      List<EntityReference> updatedDataProducts = new ArrayList<>(currentDataProducts);
      updatedDataProducts.add(dataProductRef);

      assetEntity.setDataProducts(updatedDataProducts);
      RuleEngine.getInstance().evaluate(assetEntity, true, false);

    } catch (RuleValidationException e) {
      // Re-throw validation exceptions with context about the bulk operation
      throw new RuleValidationException(
          String.format(
              "Cannot assign asset '%s' (type: %s) to data product '%s': %s",
              assetEntity.getName(),
              assetEntity.getEntityReference().getType(),
              dataProductRef.getName(),
              e.getMessage()));
    } catch (Exception e) {
      LOG.warn(
          "Error during asset data product validation for asset {}: {}",
          assetEntity.getId(),
          e.getMessage());
    }
  }

  @Override
  public void restorePatchAttributes(DataProduct original, DataProduct updated) {
    super.restorePatchAttributes(original, updated);
    // Domain CAN now be changed - assets will be migrated to the new domain
  }

  @Override
  protected void postUpdate(DataProduct original, DataProduct updated) {
    super.postUpdate(original, updated);
    if (original.getEntityStatus() == EntityStatus.IN_REVIEW) {
      if (updated.getEntityStatus() == EntityStatus.APPROVED) {
        closeApprovalTask(updated, "Approved the data product");
      } else if (updated.getEntityStatus() == EntityStatus.REJECTED) {
        closeApprovalTask(updated, "Rejected the data product");
      }
    }

    // TODO: It might happen that a task went from DRAFT to IN_REVIEW to DRAFT fairly quickly
    // Due to ChangesConsolidation, the postUpdate will be called as from DRAFT to DRAFT, but there
    // will be a Task created.
    // This if handles this case scenario, by guaranteeing that we are any Approval Task if the
    // Data Product goes back to DRAFT.
    if (original.getEntityStatus() != EntityStatus.DRAFT
        && updated.getEntityStatus() == EntityStatus.DRAFT) {
      try {
        closeApprovalTask(updated, "Closed due to data product going back to DRAFT.");
      } catch (EntityNotFoundException ignored) {
      }
    }
    // Note: Search index updates for renamed data products are handled in updateName()
    // within entitySpecificUpdate() to ensure we capture the correct old FQN before
    // change consolidation's revert() modifies the 'original' reference.
    // Similarly, search index updates for domain migration are handled in
    // updateDataProductDomains()
    // to capture the correct original domains before mutation.
  }

  private void updateAssetSearchIndexes(String oldFqn, String newFqn) {
    if (searchRepository != null) {
      searchRepository.deferIfFlushScopeActive(
          () -> searchRepository.getSearchClient().updateDataProductReferences(oldFqn, newFqn),
          "updateDataProductReferences",
          null,
          newFqn,
          DATA_PRODUCT);
    }
  }

  public class DataProductUpdater extends EntityUpdater {
    private boolean renameProcessed = false;
    private boolean domainChangeProcessed = false;
    // Capture original domains before they can be mutated by change consolidation's revert()
    private List<EntityReference> capturedOriginalDomains = null;
    private List<EntityReference> capturedUpdatedDomains = null;

    public DataProductUpdater(DataProduct original, DataProduct updated, Operation operation) {
      super(original, updated, operation);
    }

    @Override
    protected void resetForRetryAttempt() {
      renameProcessed = false;
      domainChangeProcessed = false;
      capturedOriginalDomains = null;
      capturedUpdatedDomains = null;
    }

    @Override
    public void updateReviewers() {
      super.updateReviewers();
      if (original.getReviewers() != null
          && updated.getReviewers() != null
          && !original.getReviewers().equals(updated.getReviewers())) {
        updateTaskWithNewReviewers(updated);
      }
    }

    public List<EntityReference> getCapturedOriginalDomains() {
      return capturedOriginalDomains;
    }

    public List<EntityReference> getCapturedUpdatedDomains() {
      return capturedUpdatedDomains;
    }

    @Transaction
    @Override
    public void entitySpecificUpdate(boolean consolidatingChanges) {
      compareAndUpdate("name", () -> updateName(updated));
      // These ODPS-aligned scalar fields are not handled by the base updater;
      // without recordChange they are reverted by change consolidation and a
      // PATCH that sets them returns 200 but never persists.
      recordChange("dataProductType", original.getDataProductType(), updated.getDataProductType());
      recordChange("visibility", original.getVisibility(), updated.getVisibility());
      recordChange(
          "portfolioPriority", original.getPortfolioPriority(), updated.getPortfolioPriority());
      // Ports are managed via dedicated bulk add/remove APIs, not via entity PATCH
      // Handle domain change with asset migration
      // Skip during consolidation to avoid incorrect intermediate migrations.
      // Asset migration should only happen on the final update, not during
      // intermediate consolidation steps which may temporarily revert state.
      if (!consolidatingChanges && shouldCompare("domains")) {
        updateDataProductDomains();
      }
    }

    private void updateDataProductDomains() {
      List<EntityReference> origDomains = listOrEmpty(original.getDomains());
      List<EntityReference> updatedDomains = listOrEmpty(updated.getDomains());

      if (EntityUtil.entityReferenceListMatch.test(origDomains, updatedDomains)) {
        return;
      }

      if (domainChangeProcessed) {
        return;
      }
      domainChangeProcessed = true;

      capturedOriginalDomains = new ArrayList<>(origDomains);
      capturedUpdatedDomains = new ArrayList<>(updatedDomains);

      LOG.info(
          "Data product {} domain changing from {} to {}",
          updated.getFullyQualifiedName(),
          origDomains.stream().map(EntityReference::getFullyQualifiedName).toList(),
          updatedDomains.stream().map(EntityReference::getFullyQualifiedName).toList());

      updateDataProductDomainContainment(origDomains, updatedDomains);

      List<CollectionDAO.EntityRelationshipRecord> assetRecords =
          daoCollection
              .relationshipDAO()
              .findTo(updated.getId(), DATA_PRODUCT, Relationship.HAS.ordinal());

      List<CollectionDAO.EntityRelationshipRecord> portRecords = new ArrayList<>();
      portRecords.addAll(
          daoCollection
              .relationshipDAO()
              .findTo(updated.getId(), DATA_PRODUCT, Relationship.INPUT_PORT.ordinal()));
      portRecords.addAll(
          daoCollection
              .relationshipDAO()
              .findTo(updated.getId(), DATA_PRODUCT, Relationship.OUTPUT_PORT.ordinal()));

      List<CollectionDAO.EntityRelationshipRecord> allRecords = new ArrayList<>();
      allRecords.addAll(assetRecords);
      allRecords.addAll(portRecords);

      if (!allRecords.isEmpty()) {
        LOG.info(
            "Migrating {} assets/ports to new domain(s) for data product {}",
            allRecords.size(),
            updated.getFullyQualifiedName());
        DomainMovePlan plan = planDomainMove(allRecords, origDomains, updatedDomains);
        batchMigrateAssetDomains(plan, origDomains, updatedDomains);

        if (searchRepository != null) {
          List<String> oldDomainFqns =
              Stream.concat(origDomains.stream(), plan.subdomainsLeft().stream())
                  .map(EntityReference::getFullyQualifiedName)
                  .distinct()
                  .toList();
          List<UUID> assetIds =
              plan.moving().stream().map(CollectionDAO.EntityRelationshipRecord::getId).toList();
          searchRepository.updateAssetDomainsByIds(assetIds, oldDomainFqns, updatedDomains);
          List<EntityReference> assetRefs =
              plan.moving().stream()
                  .map(
                      record ->
                          new EntityReference().withId(record.getId()).withType(record.getType()))
                  .toList();
          searchRepository.propagateInheritedDomainsToChildren(assetRefs, updatedDomains);
        }
      }
    }

    private void updateDataProductDomainContainment(
        List<EntityReference> oldDomains, List<EntityReference> newDomains) {
      List<EntityReference> addedDomains =
          diffLists(
              newDomains,
              oldDomains,
              EntityReference::getId,
              EntityReference::getId,
              Function.identity());
      List<EntityReference> removedDomains =
          diffLists(
              oldDomains,
              newDomains,
              EntityReference::getId,
              EntityReference::getId,
              Function.identity());

      for (EntityReference domain : removedDomains) {
        deleteRelationship(
            domain.getId(), DOMAIN, updated.getId(), DATA_PRODUCT, Relationship.CONTAINS);
      }
      for (EntityReference domain : addedDomains) {
        addRelationship(
            domain.getId(), updated.getId(), DOMAIN, DATA_PRODUCT, Relationship.CONTAINS);
      }
    }

    /**
     * Split the assets into those the move re-homes and those it leaves alone. A data product's
     * assets may sit anywhere in its old domains' subtrees: an asset in an old subdomain the new
     * domains still cover, whether held or inherited, keeps its domain; every other asset leaves the
     * old domains and each old subdomain it holds, and joins the new domains.
     */
    private DomainMovePlan planDomainMove(
        List<CollectionDAO.EntityRelationshipRecord> assets,
        List<EntityReference> oldDomains,
        List<EntityReference> newDomains) {
      Set<UUID> oldDomainIds = domainIds(oldDomains);
      Set<UUID> oldSubdomainIds = oldSubdomainIds(oldDomains, oldDomainIds);
      // Read before any HAS rewrite: lineage was counted against each asset's effective domains.
      Map<UUID, Set<UUID>> ownDomains = ownDomains(assets);
      Map<UUID, Set<UUID>> inheritedDomains = inheritedDomains(assets, ownDomains.keySet());
      // With no old subdomains there is nothing to keep or strip; with no new domains there is
      // nowhere to re-home to, so subdomain assets keep their domains.
      boolean keepSubdomains = oldSubdomainIds.isEmpty() || newDomains.isEmpty();
      Map<UUID, List<EntityReference>> lineageDomains =
          lineageDomainsByAsset(
              newDomains.isEmpty() ? List.of(ownDomains) : List.of(ownDomains, inheritedDomains),
              keepSubdomains ? oldDomainIds : union(oldDomainIds, oldSubdomainIds));
      return keepSubdomains
          ? new DomainMovePlan(assets, Map.of(), List.of(), lineageDomains)
          : planSubdomainMove(
              assets,
              restrictedTo(ownDomains, oldSubdomainIds),
              restrictedTo(inheritedDomains, oldSubdomainIds),
              domainIds(newDomains),
              lineageDomains);
    }

    /**
     * Asset id -> the left domains its lineage counted toward. Cleared domains leave only the ones
     * an asset holds (e.g. one inheriting D keeps inheriting it), so callers pass own domains only.
     */
    private static Map<UUID, List<EntityReference>> lineageDomainsByAsset(
        List<Map<UUID, Set<UUID>>> effectiveDomains, Set<UUID> leftDomainIds) {
      Map<UUID, Set<UUID>> leftByAsset = new HashMap<>();
      effectiveDomains.forEach(byAsset -> leftByAsset.putAll(restrictedTo(byAsset, leftDomainIds)));
      if (leftByAsset.isEmpty()) {
        return Map.of();
      }
      Map<UUID, EntityReference> domainsById = domainsById(List.of(leftByAsset), Set.of());
      return leftByAsset.entrySet().stream()
          .collect(
              Collectors.toMap(
                  Map.Entry::getKey,
                  left -> left.getValue().stream().map(domainsById::get).toList()));
    }

    private static Set<UUID> union(Set<UUID> first, Set<UUID> second) {
      Set<UUID> union = new HashSet<>(first);
      union.addAll(second);
      return union;
    }

    private DomainMovePlan planSubdomainMove(
        List<CollectionDAO.EntityRelationshipRecord> assets,
        Map<UUID, Set<UUID>> heldByAsset,
        Map<UUID, Set<UUID>> inheritedByAsset,
        Set<UUID> newDomainIds,
        Map<UUID, List<EntityReference>> lineageDomains) {
      Map<UUID, EntityReference> domainsById =
          domainsById(List.of(heldByAsset, inheritedByAsset), newDomainIds);
      Map<UUID, String> fqnById = new HashMap<>();
      domainsById.forEach((id, domain) -> fqnById.put(id, domain.getFullyQualifiedName()));
      Set<UUID> coveredAssetIds = coveredAssetIds(heldByAsset, newDomainIds, fqnById);
      coveredAssetIds.addAll(coveredAssetIds(inheritedByAsset, newDomainIds, fqnById));
      heldByAsset.keySet().removeAll(coveredAssetIds);
      inheritedByAsset.keySet().removeAll(coveredAssetIds);
      return new DomainMovePlan(
          assets.stream().filter(asset -> !coveredAssetIds.contains(asset.getId())).toList(),
          heldByAsset.entrySet().stream()
              .collect(
                  Collectors.toMap(
                      Map.Entry::getKey,
                      held -> held.getValue().stream().map(domainsById::get).toList())),
          inheritedByAsset.values().stream()
              .flatMap(Set::stream)
              .distinct()
              .map(domainsById::get)
              .toList(),
          lineageDomains);
    }

    private static Set<UUID> coveredAssetIds(
        Map<UUID, Set<UUID>> domainsByAsset, Set<UUID> newDomainIds, Map<UUID, String> fqnById) {
      return domainsByAsset.entrySet().stream()
          .filter(
              entry -> DomainRepository.isWithinAnyDomain(entry.getValue(), newDomainIds, fqnById))
          .map(Map.Entry::getKey)
          .collect(Collectors.toSet());
    }

    private static Map<UUID, EntityReference> domainsById(
        List<Map<UUID, Set<UUID>>> domainsByAsset, Set<UUID> newDomainIds) {
      Set<UUID> lookupIds = new HashSet<>(newDomainIds);
      domainsByAsset.forEach(byAsset -> byAsset.values().forEach(lookupIds::addAll));
      return Entity.getEntityReferencesByIds(DOMAIN, new ArrayList<>(lookupIds), ALL).stream()
          .collect(Collectors.toMap(EntityReference::getId, Function.identity(), (a, b) -> a));
    }

    private Set<UUID> oldSubdomainIds(List<EntityReference> oldDomains, Set<UUID> oldDomainIds) {
      Set<UUID> subdomainIds =
          oldDomains.stream()
              .flatMap(domain -> Arrays.stream(EntityUtil.domainAndSubDomainIds(domain).split(",")))
              .map(UUID::fromString)
              .collect(Collectors.toSet());
      subdomainIds.removeAll(oldDomainIds);
      return subdomainIds;
    }

    /** Asset id -> every domain it directly holds, for assets holding any. */
    private Map<UUID, Set<UUID>> ownDomains(List<CollectionDAO.EntityRelationshipRecord> assets) {
      return groupFromIdsByToId(
          daoCollection
              .relationshipDAO()
              .findFromBatch(
                  assets.stream().map(asset -> asset.getId().toString()).toList(),
                  Relationship.HAS.ordinal(),
                  DOMAIN,
                  ALL));
    }

    /** Effective domains of the assets that hold none of their own and can inherit one. */
    private Map<UUID, Set<UUID>> inheritedDomains(
        List<CollectionDAO.EntityRelationshipRecord> assets, Set<UUID> holdingAssetIds) {
      List<EntityReference> inheriting =
          assets.stream()
              .filter(
                  asset ->
                      !holdingAssetIds.contains(asset.getId())
                          && Entity.getEntityRepository(asset.getType()).isSupportsDomains())
              .map(asset -> new EntityReference().withId(asset.getId()).withType(asset.getType()))
              .toList();
      return inheriting.isEmpty() ? Map.of() : fetchEffectiveDomainIds(inheriting);
    }

    private static Map<UUID, Set<UUID>> restrictedTo(
        Map<UUID, Set<UUID>> domainsByAsset, Set<UUID> domainIds) {
      Map<UUID, Set<UUID>> restricted = new HashMap<>();
      domainsByAsset.forEach(
          (assetId, assetDomains) -> {
            Set<UUID> within = new HashSet<>(assetDomains);
            within.retainAll(domainIds);
            if (!within.isEmpty()) {
              restricted.put(assetId, within);
            }
          });
      return restricted;
    }

    private static Set<UUID> domainIds(List<EntityReference> domains) {
      return domains.stream().map(EntityReference::getId).collect(Collectors.toSet());
    }

    private void batchMigrateAssetDomains(
        DomainMovePlan plan, List<EntityReference> oldDomains, List<EntityReference> newDomains) {

      Map<String, List<UUID>> assetsByType = new HashMap<>();
      for (CollectionDAO.EntityRelationshipRecord record : plan.moving()) {
        assetsByType.computeIfAbsent(record.getType(), k -> new ArrayList<>()).add(record.getId());
      }

      removeLeftDomainLineage(plan);

      for (EntityReference oldDomain : oldDomains) {
        for (Map.Entry<String, List<UUID>> entry : assetsByType.entrySet()) {
          String assetType = entry.getKey();
          List<UUID> assetIds = entry.getValue();

          daoCollection
              .relationshipDAO()
              .bulkRemoveToRelationship(
                  oldDomain.getId(), assetIds, DOMAIN, assetType, Relationship.HAS.ordinal());
        }
      }

      removeHeldSubdomains(plan);

      for (EntityReference newDomain : newDomains) {
        for (Map.Entry<String, List<UUID>> entry : assetsByType.entrySet()) {
          String assetType = entry.getKey();
          List<UUID> assetIds = entry.getValue();

          daoCollection
              .relationshipDAO()
              .bulkInsertToRelationship(
                  newDomain.getId(), assetIds, DOMAIN, assetType, Relationship.HAS.ordinal());

          for (UUID assetId : assetIds) {
            addDomainLineage(assetId, assetType, newDomain);
          }
        }
      }

      // Drop every cache layer for each migrated asset - the bundle cache stores domains as a
      // field and would otherwise serve stale data. invalidateCacheForReferencedEntity pulls the
      // asset FQN from the relationship record's JSON so the by-name cache variant is evicted
      // too; otherwise GET-by-name would keep serving stale domain references until TTL.
      for (CollectionDAO.EntityRelationshipRecord record : plan.moving()) {
        EntityRepository.invalidateCacheForReferencedEntity(record);
      }
    }

    /** Each re-homed asset leaves only the domains its lineage counted toward, once each. */
    private void removeLeftDomainLineage(DomainMovePlan plan) {
      for (CollectionDAO.EntityRelationshipRecord asset : plan.moving()) {
        for (EntityReference domain :
            plan.lineageDomainsByAsset().getOrDefault(asset.getId(), List.of())) {
          removeDomainLineage(asset.getId(), asset.getType(), domain);
        }
      }
    }

    /** Only the subdomains each re-homed asset actually holds. */
    private void removeHeldSubdomains(DomainMovePlan plan) {
      for (CollectionDAO.EntityRelationshipRecord asset : plan.moving()) {
        for (EntityReference subdomain :
            plan.heldSubdomainsByAsset().getOrDefault(asset.getId(), List.of())) {
          deleteRelationship(
              subdomain.getId(), DOMAIN, asset.getId(), asset.getType(), Relationship.HAS);
        }
      }
    }

    private void updateName(DataProduct updated) {
      // Use getOriginalFqn() which was captured at EntityUpdater construction time.
      // This is reliable even after revert() reassigns 'original' to 'previous'.
      String oldFqn = getOriginalFqn();
      setFullyQualifiedName(updated);
      String newFqn = updated.getFullyQualifiedName();

      if (oldFqn.equals(newFqn)) {
        return;
      }

      // Only process the rename once per update operation.
      // entitySpecificUpdate is called multiple times during the update flow
      // (incrementalChange, revert, final updateInternal).
      if (renameProcessed) {
        return;
      }
      renameProcessed = true;

      DataProduct existing = findByNameOrNull(FullyQualifiedName.quoteName(updated.getName()), ALL);
      if (existing != null && !existing.getId().equals(updated.getId())) {
        throw new IllegalArgumentException(
            entityNameAlreadyExists(DATA_PRODUCT, updated.getName()));
      }

      LOG.info("Data product FQN changed from {} to {}", oldFqn, newFqn);

      recordChange("name", FullyQualifiedName.unquoteName(oldFqn), updated.getName());
      updateEntityLinks(oldFqn, newFqn);
      updateAssetSearchIndexes(oldFqn, newFqn);

      // Every asset that had this data product in its `dataProducts` reference list now holds a
      // stale FQN in its cache entry. Invalidate them so next read rebuilds with the new FQN.
      // Pull the asset FQN from the record JSON so both ID and by-name cache variants are evicted.
      List<CollectionDAO.EntityRelationshipRecord> assetRecords =
          daoCollection
              .relationshipDAO()
              .findTo(updated.getId(), DATA_PRODUCT, Relationship.HAS.ordinal());
      for (CollectionDAO.EntityRelationshipRecord record : assetRecords) {
        invalidateCacheForReferencedEntity(record);
      }
    }

    private void updateEntityLinks(String oldFqn, String newFqn) {
      daoCollection.fieldRelationshipDAO().renameByToFQN(oldFqn, newFqn);
      daoCollection.tagUsageDAO().updateTargetFQNHash(oldFqn, newFqn);
      EntityLink newAbout = new EntityLink(DATA_PRODUCT, newFqn);
      Entity.getFeedRepository()
          .updateLegacyThreadsAbout(newAbout.getLinkString(), updated.getId().toString());
    }
  }

  private void detachConflictingDataProductsAfterDomainChange(List<EntityReference> assets) {
    if (assets.isEmpty()) {
      return;
    }
    // Direct assets were just migrated to the data product's new domains. Reconcile each against
    // its own (updated) effective domains, and hand those domains down as the inherited set for its
    // subtree. Detached assets are reindexed once at the end (a single batched search write) rather
    // than one call per asset, which matters when a mass-detach touches many descendants.
    List<EntityReference> reindexQueue = new ArrayList<>();
    Map<UUID, Set<UUID>> directDomains = fetchEffectiveDomainIds(assets);
    reconcileConflicts(assets, directDomains, reindexQueue);
    // Roots are reconciled above; seeding them as visited stops a root reached again as another
    // root's descendant from being re-reconciled against inherited domains it doesn't use.
    reconcileInheritingDescendants(
        assets, directDomains, new HashSet<>(directDomains.keySet()), reindexQueue);
    deferReindex(reindexQueue);
  }

  private void deferReindex(List<EntityReference> reindexQueue) {
    if (searchRepository != null && !reindexQueue.isEmpty()) {
      // This runs inside the domain-change @Transaction. Defer the batched reindex until commit so
      // its re-reads see the committed (post-detach) rows rather than the in-flight transaction
      // state — matching updateEntitiesByReference's transactional contract.
      searchRepository.deferIfFlushScopeActive(
          () -> searchRepository.updateEntitiesByReference(reindexQueue),
          "detachConflictingDataProductsReindex",
          null,
          null,
          DATA_PRODUCT);
    }
  }

  /**
   * Reconcile every descendant of {@code parents} that inherits its domain (no domain of its own)
   * against the domains it inherits. A descendant with its own domain is unaffected and prunes its
   * subtree. Like bulkHardDeleteSubtree, parents are processed in bounded chunks and each chunk
   * recurses depth-first, so no query or hydration spans a whole tree level (e.g. a database with
   * hundreds of thousands of tables) — only one chunk's children at a time.
   */
  private void reconcileInheritingDescendants(
      List<EntityReference> parents,
      Map<UUID, Set<UUID>> inheritedByParent,
      Set<UUID> visited,
      List<EntityReference> reindexQueue) {
    for (List<EntityReference> chunk : Lists.partition(parents, RECONCILE_CHUNK_SIZE)) {
      Map<UUID, Set<UUID>> inheritedByChild = new HashMap<>();
      List<EntityReference> children =
          fetchUnvisitedChildren(chunk, inheritedByParent, visited, inheritedByChild);
      reconcileInheritingChildren(children, inheritedByChild, visited, reindexQueue);
    }
  }

  private void reconcileInheritingChildren(
      List<EntityReference> children,
      Map<UUID, Set<UUID>> inheritedByChild,
      Set<UUID> visited,
      List<EntityReference> reindexQueue) {
    for (List<EntityReference> chunk : Lists.partition(children, RECONCILE_CHUNK_SIZE)) {
      Map<UUID, Set<UUID>> ownDomains = batchFetchDomainIds(refIds(chunk));
      List<EntityReference> inheriting =
          chunk.stream()
              .filter(child -> ownDomains.getOrDefault(child.getId(), Set.of()).isEmpty())
              .toList();
      reconcileConflicts(inheriting, inheritedByChild, reindexQueue);
      reconcileInheritingDescendants(inheriting, inheritedByChild, visited, reindexQueue);
    }
  }

  /**
   * One query for the CONTAINS children of {@code parents}, returned as lightweight (id, type)
   * references; each child's inherited domains (its parent's) are recorded in {@code
   * inheritedByChild}. Children already in {@code visited} (reached via another parent or a cycle)
   * are skipped, so the walk always terminates.
   */
  private List<EntityReference> fetchUnvisitedChildren(
      List<EntityReference> parents,
      Map<UUID, Set<UUID>> inheritedByParent,
      Set<UUID> visited,
      Map<UUID, Set<UUID>> inheritedByChild) {
    List<EntityReference> children = new ArrayList<>();
    for (CollectionDAO.EntityRelationshipObject row :
        daoCollection
            .relationshipDAO()
            .findToBatchAllTypes(refIds(parents), Relationship.CONTAINS.ordinal(), NON_DELETED)) {
      UUID childId = UUID.fromString(row.getToId());
      if (visited.add(childId)) {
        children.add(new EntityReference().withId(childId).withType(row.getToEntity()));
        inheritedByChild.put(
            childId, inheritedByParent.getOrDefault(UUID.fromString(row.getFromId()), Set.of()));
      }
    }
    return children;
  }

  /**
   * Detach, in as few queries as possible, every data-product assignment on {@code assets} whose
   * domains no longer intersect the asset's effective domains. {@code effectiveDomainsByAsset}
   * supplies each asset's domains — its own for direct assets, the inherited set for descendants.
   */
  private void reconcileConflicts(
      List<EntityReference> assets,
      Map<UUID, Set<UUID>> effectiveDomainsByAsset,
      List<EntityReference> reindexQueue) {
    if (assets.isEmpty()) {
      return;
    }
    // One query: every data product assigned to any of these assets.
    List<CollectionDAO.EntityRelationshipObject> dpRows =
        daoCollection
            .relationshipDAO()
            .findFromBatch(refIds(assets), Relationship.HAS.ordinal(), DATA_PRODUCT, NON_DELETED);
    if (dpRows.isEmpty()) {
      return;
    }
    // One query: the domains of every data product referenced above (deduped).
    List<String> dataProductIds =
        dpRows.stream().map(CollectionDAO.EntityRelationshipObject::getFromId).distinct().toList();
    Map<UUID, Set<UUID>> dataProductDomains = batchFetchDataProductDomainIds(dataProductIds);
    // One query: the FQNs of every domain compared below, for the subdomain check.
    Map<UUID, String> domainFqns =
        domainFqns(
            Stream.concat(
                dataProductDomains.values().stream(), effectiveDomainsByAsset.values().stream()));

    Map<UUID, EntityReference> assetsById =
        assets.stream().collect(Collectors.toMap(EntityReference::getId, ref -> ref, (a, b) -> a));
    Map<UUID, List<EntityReference>> conflictsByAsset = new LinkedHashMap<>();
    for (CollectionDAO.EntityRelationshipObject row : dpRows) {
      UUID assetId = UUID.fromString(row.getToId());
      UUID dataProductId = UUID.fromString(row.getFromId());
      Set<UUID> effective = effectiveDomainsByAsset.getOrDefault(assetId, Set.of());
      if (conflicts(
          dataProductDomains.getOrDefault(dataProductId, Set.of()), effective, domainFqns)) {
        conflictsByAsset
            .computeIfAbsent(assetId, k -> new ArrayList<>())
            .add(new EntityReference().withId(dataProductId).withType(DATA_PRODUCT));
      }
    }
    // Detached assets need full references (with FQN): invalidateCacheForEntity only evicts the
    // by-name cache when the FQN is present, and descendant refs built from relationship rows carry
    // none. populateEntityReferences fills them in place, batching one lookup per entity type and
    // dropping any concurrently-deleted row.
    List<EntityReference> detachedAssets =
        conflictsByAsset.keySet().stream().map(assetsById::get).collect(Collectors.toList());
    EntityUtil.populateEntityReferences(detachedAssets);
    conflictsByAsset.forEach(
        (assetId, dataProducts) ->
            removeDataProductAssignments(assetsById.get(assetId), dataProducts, reindexQueue));
  }

  /**
   * The direct assets of a domain about to be hard-deleted whose data products must be reconciled
   * once its edges are gone ({@link #reconcileAssetsOfDeletedDomain}). Only a data product of an
   * ancestor domain that survives the delete can hold the domain's assets and outlive the cascade,
   * so this is empty unless the domain rule is on and such a data product exists — always empty
   * for a root domain.
   */
  List<EntityReference> assetsToReconcileAfterDomainDelete(
      String domainFqn, UUID domainId, Set<UUID> deletingDomainIds) {
    boolean needed =
        RuleEngine.getInstance().isOperationEnabled(DATA_PRODUCT_DOMAIN_MATCH_OPERATION)
            && survivingAncestorHoldsDataProduct(domainFqn, deletingDomainIds);
    return needed
        ? daoCollection
            .relationshipDAO()
            .findTo(domainId, DOMAIN, Relationship.HAS.ordinal())
            .stream()
            .map(record -> new EntityReference().withId(record.getId()).withType(record.getType()))
            .toList()
        : List.of();
  }

  private boolean survivingAncestorHoldsDataProduct(String domainFqn, Set<UUID> deletingDomainIds) {
    List<String> survivingAncestorIds =
        daoCollection
            .domainDAO()
            .findReferencesByFqns(FullyQualifiedName.getAncestors(domainFqn), ALL)
            .stream()
            .map(EntityReference::getId)
            .filter(id -> !deletingDomainIds.contains(id))
            .map(UUID::toString)
            .toList();
    return !survivingAncestorIds.isEmpty()
        && !daoCollection
            .relationshipDAO()
            .findToBatch(
                survivingAncestorIds, Relationship.CONTAINS.ordinal(), DOMAIN, DATA_PRODUCT)
            .isEmpty();
  }

  /**
   * After a hard-deleted domain's edges are gone, detach the data products its former assets (and
   * their inheriting descendants) no longer match, judged by each asset's effective domains — its
   * remaining own domains, or the ones it now inherits from its container.
   */
  void reconcileAssetsOfDeletedDomain(List<EntityReference> assets) {
    detachConflictingDataProductsAfterDomainChange(assets);
  }

  /**
   * Mirror of the "Data Product Domain Validation" rule (LogicOps#validateDataProductDomainMatch):
   * an asset with any data product but no domains always fails, so every assignment must go; a data
   * product with no domains never conflicts; otherwise a data product conflicts when none of the
   * asset's effective domains is one of its domains or a subdomain of one.
   */
  private static boolean conflicts(
      Set<UUID> dataProductDomainIds, Set<UUID> effectiveDomainIds, Map<UUID, String> domainFqns) {
    return effectiveDomainIds.isEmpty()
        || (!dataProductDomainIds.isEmpty()
            && !DomainRepository.isWithinAnyDomain(
                effectiveDomainIds, dataProductDomainIds, domainFqns));
  }

  private static Map<UUID, String> domainFqns(Stream<Set<UUID>> domainSets) {
    List<UUID> domainIds = domainSets.flatMap(Set::stream).distinct().toList();
    Map<UUID, String> fqnById = new HashMap<>();
    Entity.getEntityReferencesByIds(DOMAIN, domainIds, ALL)
        .forEach(domain -> fqnById.put(domain.getId(), domain.getFullyQualifiedName()));
    return fqnById;
  }

  private Map<UUID, Set<UUID>> batchFetchDomainIds(List<String> assetIds) {
    return groupFromIdsByToId(
        daoCollection
            .relationshipDAO()
            .findFromBatch(assetIds, Relationship.HAS.ordinal(), DOMAIN, NON_DELETED));
  }

  /**
   * Each direct asset's domains as the "Data Product Domain Validation" rule sees them: explicit, or
   * inherited from its container when it has none. Clearing a data product's domains writes no new
   * DOMAIN edge, so an asset that inherits its domain would otherwise read as domain-less and lose
   * every data product, down its whole subtree. Inheriting assets go through the regular read path
   * so each repository's own inheritance logic applies, in bounded chunks per entity type.
   */
  private Map<UUID, Set<UUID>> fetchEffectiveDomainIds(List<EntityReference> assets) {
    Map<UUID, Set<UUID>> domainsByAsset = batchFetchDomainIds(refIds(assets));
    assets.stream()
        .filter(asset -> !domainsByAsset.containsKey(asset.getId()))
        .collect(Collectors.groupingBy(EntityReference::getType))
        .values()
        .forEach(
            sameType ->
                Lists.partition(sameType, RECONCILE_CHUNK_SIZE)
                    .forEach(chunk -> putInheritedDomainIds(chunk, domainsByAsset)));
    return domainsByAsset;
  }

  private static void putInheritedDomainIds(
      List<EntityReference> sameTypeAssets, Map<UUID, Set<UUID>> domainsByAsset) {
    List<EntityInterface> entities = Entity.getEntities(sameTypeAssets, FIELD_DOMAINS, NON_DELETED);
    for (EntityInterface entity : entities) {
      domainsByAsset.put(
          entity.getId(),
          listOrEmpty(entity.getDomains()).stream()
              .map(EntityReference::getId)
              .collect(Collectors.toSet()));
    }
  }

  private Map<UUID, Set<UUID>> batchFetchDataProductDomainIds(List<String> dataProductIds) {
    return groupFromIdsByToId(
        daoCollection
            .relationshipDAO()
            .findFromBatch(dataProductIds, Relationship.CONTAINS.ordinal(), DOMAIN, NON_DELETED));
  }

  /** Group findFromBatch rows into toId (the entity) -> set of fromId (its related entities). */
  private static Map<UUID, Set<UUID>> groupFromIdsByToId(
      List<CollectionDAO.EntityRelationshipObject> rows) {
    Map<UUID, Set<UUID>> grouped = new HashMap<>();
    for (CollectionDAO.EntityRelationshipObject row : rows) {
      grouped
          .computeIfAbsent(UUID.fromString(row.getToId()), k -> new HashSet<>())
          .add(UUID.fromString(row.getFromId()));
    }
    return grouped;
  }

  private static List<String> refIds(List<EntityReference> refs) {
    return refs.stream().map(ref -> ref.getId().toString()).toList();
  }

  private void removeDataProductAssignments(
      EntityReference asset,
      List<EntityReference> dataProducts,
      List<EntityReference> reindexQueue) {
    daoCollection
        .relationshipDAO()
        .bulkRemoveFromRelationship(
            dataProducts.stream().map(EntityReference::getId).toList(),
            asset.getId(),
            DATA_PRODUCT,
            asset.getType(),
            Relationship.HAS.ordinal());
    removeDataProductsLineage(asset.getId(), asset.getType(), dataProducts);
    EntityRepository.invalidateCacheForEntity(
        asset.getType(), asset.getId(), asset.getFullyQualifiedName());
    // Reindexed in one batched search write by the caller once reconciliation completes.
    reindexQueue.add(asset);
  }

  private Map<UUID, List<EntityReference>> batchFetchExperts(List<DataProduct> dataProducts) {
    Map<UUID, List<EntityReference>> expertsMap = new HashMap<>();
    if (dataProducts == null || dataProducts.isEmpty()) {
      return expertsMap;
    }

    for (DataProduct dataProduct : dataProducts) {
      expertsMap.put(dataProduct.getId(), new ArrayList<>());
    }

    List<CollectionDAO.EntityRelationshipObject> records =
        daoCollection
            .relationshipDAO()
            .findToBatch(
                entityListToStrings(dataProducts), Relationship.EXPERT.ordinal(), Entity.USER);

    List<UUID> expertIds =
        records.stream().map(r -> UUID.fromString(r.getToId())).distinct().toList();
    Map<UUID, EntityReference> expertRefsById =
        Entity.getEntityReferencesByIds(Entity.USER, expertIds, Include.NON_DELETED).stream()
            .collect(Collectors.toMap(EntityReference::getId, Function.identity(), (a, b) -> a));

    for (CollectionDAO.EntityRelationshipObject record : records) {
      UUID dataProductId = UUID.fromString(record.getFromId());
      EntityReference expertRef = expertRefsById.get(UUID.fromString(record.getToId()));
      if (expertRef == null) {
        continue;
      }
      expertsMap.get(dataProductId).add(expertRef);
    }

    return expertsMap;
  }

  @Override
  public TaskWorkflow getTaskWorkflow(ThreadContext threadContext) {
    validateTaskThread(threadContext);
    return super.getTaskWorkflow(threadContext);
  }

  @Override
  protected void preDelete(DataProduct entity, String deletedBy) {
    if (EntityStatus.IN_REVIEW.equals(entity.getEntityStatus())) {
      checkUpdatedByReviewer(entity, deletedBy);
    }
  }

  public static void checkUpdatedByReviewer(DataProduct dataProduct, String updatedBy) {
    // Only list of allowed reviewers can change the status from DRAFT to APPROVED
    List<EntityReference> reviewers = dataProduct.getReviewers();
    if (!nullOrEmpty(reviewers)) {
      // Updating user must be one of the reviewers
      boolean isReviewer =
          reviewers.stream()
              .anyMatch(
                  e -> {
                    if (e.getType().equals(TEAM)) {
                      Team team =
                          Entity.getEntityByName(TEAM, e.getName(), "users", Include.NON_DELETED);
                      return team.getUsers().stream()
                          .anyMatch(
                              u ->
                                  u.getName().equals(updatedBy)
                                      || u.getFullyQualifiedName().equals(updatedBy));
                    } else {
                      return e.getName().equals(updatedBy)
                          || e.getFullyQualifiedName().equals(updatedBy);
                    }
                  });
      if (!isReviewer) {
        throw new AuthorizationException(notReviewer(updatedBy));
      }
    }
  }

  private void closeApprovalTask(DataProduct entity, String comment) {
    TaskRepository taskRepository = (TaskRepository) Entity.getEntityRepository(Entity.TASK);
    taskRepository.closeApprovalTaskForEntity(
        entity.getFullyQualifiedName(), entity.getUpdatedBy(), comment);
  }

  protected void updateTaskWithNewReviewers(DataProduct dataProduct) {
    dataProduct =
        Entity.getEntityByName(
            Entity.DATA_PRODUCT,
            dataProduct.getFullyQualifiedName(),
            "id,fullyQualifiedName,reviewers",
            Include.ALL);
    TaskRepository taskRepository = (TaskRepository) Entity.getEntityRepository(Entity.TASK);
    taskRepository.updateApprovalTaskAssignees(
        dataProduct.getFullyQualifiedName(),
        new ArrayList<>(dataProduct.getReviewers()),
        dataProduct.getUpdatedBy());
  }

  public org.openmetadata.schema.entity.data.DataContract getDataProductContract(
      UUID dataProductId) {
    try {
      DataContractRepository contractRepo =
          (DataContractRepository) Entity.getEntityRepository(Entity.DATA_CONTRACT);
      EntityReference dataProductRef =
          new EntityReference().withId(dataProductId).withType(Entity.DATA_PRODUCT);
      return contractRepo.loadEntityDataContract(dataProductRef);
    } catch (Exception e) {
      LOG.debug("No contract found for data product {}: {}", dataProductId, e.getMessage());
      return null;
    }
  }
}
