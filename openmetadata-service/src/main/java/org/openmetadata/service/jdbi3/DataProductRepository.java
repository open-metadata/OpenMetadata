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
import static org.openmetadata.service.Entity.FIELD_DATA_PRODUCTS;
import static org.openmetadata.service.Entity.FIELD_DOMAINS;
import static org.openmetadata.service.Entity.FIELD_EXPERTS;
import static org.openmetadata.service.Entity.FIELD_OWNERS;
import static org.openmetadata.service.exception.CatalogExceptionMessage.entityNameAlreadyExists;
import static org.openmetadata.service.util.EntityUtil.fieldDeleted;
import static org.openmetadata.service.util.EntityUtil.mergedInheritedEntityRefs;
import static org.openmetadata.service.util.LineageUtil.adjustDataProductsLineage;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.google.common.collect.Lists;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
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
import org.openmetadata.schema.governance.changeRequest.MutationOp;
import org.openmetadata.schema.governance.changeRequest.MutationOpType;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.type.api.BulkAssets;
import org.openmetadata.schema.type.api.BulkOperationResult;
import org.openmetadata.schema.type.api.BulkResponse;
import org.openmetadata.schema.type.change.ChangeSource;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.events.ChangeEventHandler;
import org.openmetadata.service.events.lifecycle.EntityLifecycleEventDispatcher;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.governance.approval.ApprovalGate;
import org.openmetadata.service.governance.approval.ChangeRequestService;
import org.openmetadata.service.governance.approval.StagedChange;
import org.openmetadata.service.jdbi3.AssetEditService.AssetEdit;
import org.openmetadata.service.jdbi3.AssetEditService.Selection;
import org.openmetadata.service.resources.domains.DataProductResource;
import org.openmetadata.service.rules.RuleEngine;
import org.openmetadata.service.search.DefaultInheritedFieldEntitySearch;
import org.openmetadata.service.search.EntityBuilderConstant;
import org.openmetadata.service.search.InheritedFieldEntitySearch;
import org.openmetadata.service.search.InheritedFieldEntitySearch.InheritedFieldQuery;
import org.openmetadata.service.search.InheritedFieldEntitySearch.InheritedFieldResult;
import org.openmetadata.service.search.PropagationDescriptor;
import org.openmetadata.service.search.QueryFilterBuilder;
import org.openmetadata.service.search.SearchIndexRetryQueue;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.security.ChangeActor;
import org.openmetadata.service.security.DefaultAuthorizer;
import org.openmetadata.service.security.PatchRequester;
import org.openmetadata.service.security.policyevaluator.SubjectContext;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.EntityUtil.Fields;
import org.openmetadata.service.util.EntityUtil.RelationIncludes;
import org.openmetadata.service.util.EntityWithType;
import org.openmetadata.service.util.FullyQualifiedName;
import org.openmetadata.service.util.IntakeFormValidator;
import org.openmetadata.service.util.LineageDomainCoordinator;
import org.openmetadata.service.util.LineageDomainInheritors;
import org.openmetadata.service.util.LineageDomainRollups;
import org.openmetadata.service.util.LineageDomainRollups.DomainMove;

@Slf4j
public class DataProductRepository extends EntityRepository<DataProduct> {
  private static final String UPDATE_FIELDS =
      "experts,domains"; // Domain can now be updated with asset migration

  // Identifies the "Data Product Domain Validation" rule by its operation, not its editable name.
  private static final String DATA_PRODUCT_DOMAIN_MATCH_OPERATION =
      "validateDataProductDomainMatch";
  private static final String NOT_A_DATA_PRODUCT_ASSET =
      "An asset of type %s cannot belong to a data product";
  // A change request names a data product's ports as these list fields of the data product.
  private static final String INPUT_PORTS = "inputPorts";
  private static final String OUTPUT_PORTS = "outputPorts";
  private static final Map<String, Relationship> PORT_FIELDS_BY_NAME =
      Map.of(INPUT_PORTS, Relationship.INPUT_PORT, OUTPUT_PORTS, Relationship.OUTPUT_PORT);

  // Max assets read in one batch while reconciling: parents whose children are discovered,
  // descendants whose domains/data products are hydrated, or direct assets whose inherited domains
  // are resolved.
  // Bounds peak heap to ~O(chunk * tree-depth) instead of O(widest level) — the same reason
  // bulkHardDeleteSubtree chunks each level (a database with hundreds of thousands of tables would
  // otherwise load the whole level into the heap in one shot).
  private static final int RECONCILE_CHUNK_SIZE = 200;

  /** The assets a domain move re-homes, and the old subdomains each of them directly holds. */
  private record DomainMovePlan(
      List<CollectionDAO.EntityRelationshipRecord> moving,
      Map<UUID, List<EntityReference>> heldSubdomainsByAsset,
      List<EntityReference> inheritedSubdomains) {
    /** Every old subdomain a re-homed asset held or inherited; search drops them all. */
    List<EntityReference> subdomainsLeft() {
      return Stream.concat(
              heldSubdomainsByAsset.values().stream().flatMap(List::stream),
              inheritedSubdomains.stream())
          .distinct()
          .toList();
    }
  }

  private static final int ASSET_SCAN_PAGE_SIZE = 100;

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
    onlyReviewersDeleteInReview = true;
    approvalTaskReviewsEntityStatus = true;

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
    // A PUT update is found by its fully qualified name, which is otherwise built after prepare.
    setFullyQualifiedName(entity);
    IntakeFormValidator.validate(entity, Entity.DATA_PRODUCT, update);
  }

  @Override
  public void storeEntity(DataProduct entity, boolean update) {
    // Ports are stored as relationships via dedicated APIs, not in entity JSON
    store(entity, update);
  }

  @Override
  public Set<String> getRelationsReplacedByImport() {
    Set<String> replaced = new HashSet<>(super.getRelationsReplacedByImport());
    replaced.add(Entity.FIELD_EXPERTS);
    return Set.copyOf(replaced);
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
    // Before the domains are read, so no lineage write counts under the ones being removed.
    LineageDomainCoordinator.lockDomainMoves();
    DataProduct original = loadForDomainDetach(dataProductId);
    List<EntityReference> originalDomains = listOrEmpty(original.getDomains());
    removeDomainContainment(dataProductId, deletingDomainIds);
    List<EntityReference> updatedDomains = getDomains(original, ALL);
    List<EntityReference> removedDomains = subtractById(originalDomains, updatedDomains);
    if (!removedDomains.isEmpty()) {
      LineageDomainRollups.move(
          List.of(new DomainMove(original.getEntityReference(), originalDomains, updatedDomains)));
      persistDomainDetachVersion(original, updatedDomains, removedDomains, updatedBy);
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
    if (updatedBy != null) {
      EntityUtil.recordWriter(updated, updatedBy);
    }

    ChangeDescription change = new ChangeDescription().withPreviousVersion(original.getVersion());
    fieldDeleted(change, FIELD_DOMAINS, JsonUtils.pojoToJson(removedDomains));
    updated.setChangeDescription(change);

    storeVersions(List.of(original));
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

  public BulkOperationResult bulkAddAssets(
      String name, BulkAssets request, PatchRequester requester) {
    DataProduct dataProduct = getByName(null, name, getFields("id"));
    return editAssets(dataProduct, request, true, requester);
  }

  public BulkOperationResult bulkRemoveAssets(
      String name, BulkAssets request, PatchRequester requester) {
    DataProduct dataProduct = getByName(null, name, getFields("id"));
    BulkOperationResult result = editAssets(dataProduct, request, false, requester);
    if (!Boolean.TRUE.equals(request.getDryRun())) {
      for (EntityReference ref : AssetEditService.succeededAssets(result)) {
        deleteRelationship(
            dataProduct.getId(),
            DATA_PRODUCT,
            ref.getId(),
            ref.getType(),
            Relationship.OUTPUT_PORT);
      }
    }
    return result;
  }

  // Each asset is attached or detached through its own PATCH, as on the asset's own page.
  private BulkOperationResult editAssets(
      DataProduct dataProduct, BulkAssets request, boolean isAdd, PatchRequester requester) {
    AssetEdit edit = isAdd ? attach(dataProduct.getEntityReference()) : detach(dataProduct.getId());
    return applyAssetEdit(dataProduct.getId(), request, isAdd, edit, requester);
  }

  private static AssetEdit attach(EntityReference dataProduct) {
    return (asset, selection) -> {
      requireDataProductAsset(selection);
      if (!holdsDataProduct(asset, dataProduct.getId())) {
        List<EntityReference> dataProducts = new ArrayList<>(listOrEmpty(asset.getDataProducts()));
        dataProducts.add(dataProduct);
        asset.setDataProducts(dataProducts);
      }
    };
  }

  private static AssetEdit detach(UUID dataProductId) {
    return (asset, selection) -> {
      requireDataProductAsset(selection);
      if (holdsDataProduct(asset, dataProductId)) {
        asset.setDataProducts(
            new ArrayList<>(
                asset.getDataProducts().stream()
                    .filter(dataProduct -> !dataProductId.equals(dataProduct.getId()))
                    .toList()));
      }
    };
  }

  private static boolean holdsDataProduct(EntityInterface<?> asset, UUID dataProductId) {
    return listOrEmpty(asset.getDataProducts()).stream()
        .anyMatch(dataProduct -> dataProductId.equals(dataProduct.getId()));
  }

  private static void requireDataProductAsset(Selection selection) {
    AssetEditService.requireAssetHolding(
        selection, EntityRepository::isSupportsDataProducts, NOT_A_DATA_PRODUCT_ASSET);
  }

  public BulkOperationResult bulkAddInputPorts(
      String dataProductName, BulkAssets request, ChangeActor actor) {
    return bulkPortsOperation(dataProductName, request, Relationship.INPUT_PORT, true, actor);
  }

  public BulkOperationResult bulkRemoveInputPorts(
      String dataProductName, BulkAssets request, ChangeActor actor) {
    return bulkPortsOperation(dataProductName, request, Relationship.INPUT_PORT, false, actor);
  }

  public BulkOperationResult bulkAddOutputPorts(
      String dataProductName, BulkAssets request, ChangeActor actor) {
    return bulkPortsOperation(dataProductName, request, Relationship.OUTPUT_PORT, true, actor);
  }

  public BulkOperationResult bulkRemoveOutputPorts(
      String dataProductName, BulkAssets request, ChangeActor actor) {
    return bulkPortsOperation(dataProductName, request, Relationship.OUTPUT_PORT, false, actor);
  }

  private BulkOperationResult bulkPortsOperation(
      final String dataProductNameOrId,
      final BulkAssets request,
      final Relationship relationship,
      final boolean isAdd,
      final ChangeActor actor) {
    final UUID dataProductId = resolveDataProduct(dataProductNameOrId).getId();
    return executeInTransaction(
        () -> {
          // Lock before the first consistent read so the snapshot includes the prior port edit.
          if (dao.findJsonByIdForUpdate(dataProductId, NON_DELETED) == null) {
            throw EntityNotFoundException.byId(dataProductId.toString());
          }
          return executeBulkPortsOperation(dataProductId, request, relationship, isAdd, actor);
        });
  }

  private DataProduct resolveDataProduct(String nameOrId) {
    try {
      UUID id = UUID.fromString(nameOrId);
      return get(null, id, getFields("id"));
    } catch (IllegalArgumentException e) {
      return getByName(null, nameOrId, getFields("id"));
    }
  }

  // Every eligible port of the request is held, as one change request, when an approval workflow
  // gates the data product's ports for this user; otherwise they are written at once.
  private BulkOperationResult executeBulkPortsOperation(
      final UUID dataProductId,
      final BulkAssets request,
      final Relationship relationship,
      final boolean isAdd,
      final ChangeActor actor) {
    final List<EntityReference> assets = new ArrayList<>(listOrEmpty(request.getAssets()));
    EntityUtil.populateEntityReferences(assets);
    final List<PortRow> rows = checkPorts(dataProductId, assets, relationship, isAdd);
    final List<EntityReference> eligible =
        rows.stream().filter(PortRow::eligible).map(PortRow::ref).toList();
    final String held =
        eligible.isEmpty() ? null : holdPorts(dataProductId, eligible, relationship, isAdd, actor);
    if (held == null && !eligible.isEmpty()) {
      writePorts(dataProductId, eligible, relationship, isAdd, actor);
    }
    return portsResult(rows, held);
  }

  /** One port of a request, with the reason it cannot be made, or none. */
  private record PortRow(EntityReference ref, String failure) {
    boolean eligible() {
      return failure == null;
    }
  }

  /**
   * What adding a port is checked against: the ports of the other kind, which an asset cannot also
   * be, and, for an output port, the assets of the data product, one of which it must be.
   */
  private record PortRules(
      Relationship relationship, Set<UUID> oppositePorts, Set<UUID> ownAssets) {
    String failure(final EntityReference ref) {
      return Stream.<Function<EntityReference, String>>of(
              PortRules::notADataAsset, this::alreadyOpposite, this::notOwnAsset)
          .map(check -> check.apply(ref))
          .filter(Objects::nonNull)
          .findFirst()
          .orElse(null);
    }

    private static String notADataAsset(final EntityReference ref) {
      return isPortEligibleType(ref.getType())
          ? null
          : "Asset '%s' of type '%s' cannot be added as a port; ports must reference a data asset"
              .formatted(ref.getFullyQualifiedName(), ref.getType());
    }

    private String alreadyOpposite(final EntityReference ref) {
      final String opposite =
          oppositePort(relationship) == Relationship.INPUT_PORT ? "input" : "output";
      return oppositePorts.contains(ref.getId())
          ? "Asset '%s' is already an %s port of this data product; an asset cannot be both an input and an output port"
              .formatted(ref.getFullyQualifiedName(), opposite)
          : null;
    }

    private String notOwnAsset(final EntityReference ref) {
      return relationship == Relationship.OUTPUT_PORT && !ownAssets.contains(ref.getId())
          ? "Asset '%s' must belong to the data product before it can be added as an output port"
              .formatted(ref.getFullyQualifiedName())
          : null;
    }
  }

  private List<PortRow> checkPorts(
      final UUID dataProductId,
      final List<EntityReference> assets,
      final Relationship relationship,
      final boolean isAdd) {
    final PortRules rules = isAdd ? portRules(dataProductId, relationship, Set.of()) : null;
    return assets.stream().map(ref -> new PortRow(ref, isAdd ? rules.failure(ref) : null)).toList();
  }

  // {@code alsoOpposite} are ports of the other kind that are being added with this one.
  private PortRules portRules(
      final UUID dataProductId, final Relationship relationship, final Set<UUID> alsoOpposite) {
    final Set<UUID> oppositePorts = relatedIds(dataProductId, oppositePort(relationship));
    oppositePorts.addAll(alsoOpposite);
    final Set<UUID> ownAssets =
        relationship == Relationship.OUTPUT_PORT
            ? relatedIds(dataProductId, Relationship.HAS)
            : Set.of();
    return new PortRules(relationship, oppositePorts, ownAssets);
  }

  private Set<UUID> relatedIds(final UUID dataProductId, final Relationship relationship) {
    return daoCollection
        .relationshipDAO()
        .findTo(dataProductId, DATA_PRODUCT, relationship.ordinal())
        .stream()
        .map(CollectionDAO.EntityRelationshipRecord::getId)
        .collect(Collectors.toCollection(HashSet::new));
  }

  private static Relationship oppositePort(final Relationship relationship) {
    return relationship == Relationship.INPUT_PORT
        ? Relationship.OUTPUT_PORT
        : Relationship.INPUT_PORT;
  }

  private static String portField(final Relationship relationship) {
    return relationship == Relationship.INPUT_PORT ? INPUT_PORTS : OUTPUT_PORTS;
  }

  private String holdPorts(
      final UUID dataProductId,
      final List<EntityReference> ports,
      final Relationship relationship,
      final boolean isAdd,
      final ChangeActor actor) {
    // Most installs gate no data product; only then is the data product read and judged.
    return ApprovalGate.mayHold(DATA_PRODUCT, actor.userName())
        ? stagePorts(dataProductId, ports, relationship, isAdd, actor)
            .map(staged -> ApprovalGate.pendingMessage(ChangeRequestService.submit(staged).getId()))
            .orElse(null)
        : null;
  }

  // The data product as the gate judges it, its ports included, before and after the edit.
  private Optional<StagedChange> stagePorts(
      final UUID dataProductId,
      final List<EntityReference> ports,
      final Relationship relationship,
      final boolean isAdd,
      final ChangeActor actor) {
    final DataProduct dataProduct = get(null, dataProductId, getPatchFields(), NON_DELETED, false);
    final String field = portField(relationship);
    // An entity always serializes to a JSON object.
    final ObjectNode base = (ObjectNode) JsonUtils.valueToTree(dataProduct);
    final List<EntityReference> current = currentPorts(dataProductId, relationship);
    base.set(field, JsonUtils.valueToTree(current));
    final ObjectNode proposed = base.deepCopy();
    proposed.set(field, JsonUtils.valueToTree(proposedPorts(current, ports, isAdd)));
    return ApprovalGate.admitRelations(dataProduct, base, proposed, actor);
  }

  private static List<EntityReference> proposedPorts(
      final List<EntityReference> current, final List<EntityReference> ports, final boolean isAdd) {
    final Map<UUID, EntityReference> byId = new LinkedHashMap<>();
    current.forEach(ref -> byId.put(ref.getId(), ref));
    for (final EntityReference ref : ports) {
      if (isAdd) {
        byId.putIfAbsent(ref.getId(), ref);
      } else {
        byId.remove(ref.getId());
      }
    }
    return List.copyOf(byId.values());
  }

  private List<EntityReference> currentPorts(
      final UUID dataProductId, final Relationship relationship) {
    return EntityUtil.getEntityReferences(
        daoCollection
            .relationshipDAO()
            .findTo(dataProductId, DATA_PRODUCT, relationship.ordinal()));
  }

  private void writePorts(
      final UUID dataProductId,
      final List<EntityReference> ports,
      final Relationship relationship,
      final boolean isAdd,
      final ChangeActor actor) {
    final List<EntityReference> changed = changedPorts(dataProductId, ports, relationship, isAdd);
    if (!changed.isEmpty()) {
      final DataProduct stored = get(null, dataProductId, getPutFields(), NON_DELETED, false);
      linkPorts(stored, changed, relationship, isAdd);
      recordPortChange(
          stored,
          portChangeDescription(
              stored.getVersion(), Map.of(new PortChange(relationship, isAdd), changed)),
          new PortWriter(actor.userName(), actor.impersonatedBy()),
          false);
    }
  }

  private List<EntityReference> changedPorts(
      final UUID productId,
      final List<EntityReference> ports,
      final Relationship relationship,
      final boolean isAdd) {
    final Set<UUID> existing = relatedIds(productId, relationship);
    final List<EntityReference> changed = new ArrayList<>();
    for (final EntityReference port : ports) {
      final boolean changesSet = isAdd ? existing.add(port.getId()) : existing.remove(port.getId());
      if (changesSet) {
        changed.add(port);
      }
    }
    return changed;
  }

  private void linkPorts(
      final DataProduct dataProduct,
      final List<EntityReference> ports,
      final Relationship relationship,
      final boolean isAdd) {
    for (final EntityReference ref : ports) {
      if (isAdd) {
        addRelationship(
            dataProduct.getId(), ref.getId(), DATA_PRODUCT, ref.getType(), relationship);
      } else {
        deleteRelationship(
            dataProduct.getId(), DATA_PRODUCT, ref.getId(), ref.getType(), relationship);
      }
    }
    EntityLifecycleEventDispatcher.getInstance()
        .onEntityUpdated(dataProduct.getEntityReference(), null);
  }

  // Every port field a change adds to or removes from, as one change description.
  private ChangeDescription portChangeDescription(
      final Double version, final Map<PortChange, List<EntityReference>> changes) {
    final ChangeDescription combined = new ChangeDescription().withPreviousVersion(version);
    changes.forEach(
        (change, ports) -> {
          final ChangeDescription part =
              addBulkAddRemoveChangeDescription(version, change.isAdd(), ports, null);
          final String fieldName = portField(change.relationship());
          part.getFieldsAdded()
              .forEach(field -> combined.getFieldsAdded().add(field.withName(fieldName)));
          part.getFieldsDeleted()
              .forEach(field -> combined.getFieldsDeleted().add(field.withName(fieldName)));
        });
    return combined;
  }

  private record PortWriter(String updatedBy, String impersonatedBy) {}

  private void recordPortChange(
      final DataProduct dataProduct,
      final ChangeDescription change,
      final PortWriter writer,
      final boolean joinsFieldChange) {
    final Double previousVersion = dataProduct.getVersion();
    if (!joinsFieldChange) {
      startPortVersion(dataProduct);
    }
    joinPortChange(dataProduct, change, joinsFieldChange);
    dataProduct.setUpdatedBy(writer.updatedBy());
    dataProduct.setImpersonatedBy(writer.impersonatedBy());
    storeEntityWithVersion(dataProduct, true, previousVersion);
    final ChangeEvent changeEvent =
        getChangeEvent(dataProduct, change, DATA_PRODUCT, previousVersion);
    Entity.getCollectionDAO().changeEventDAO().insert(JsonUtils.pojoToJson(changeEvent));
  }

  private void startPortVersion(final DataProduct dataProduct) {
    storeVersions(List.of(dataProduct));
    dataProduct.setVersion(EntityUtil.nextVersion(dataProduct.getVersion()));
    dataProduct.setUpdatedAt(System.currentTimeMillis());
    dataProduct.setIncrementalChangeDescription(null);
  }

  // {@code joinsFieldChange}: the same approval has just published field changes at this version,
  // so the port changes join that version's change description rather than replace it.
  private static void joinPortChange(
      final DataProduct dataProduct,
      final ChangeDescription change,
      final boolean joinsFieldChange) {
    final ChangeDescription current = dataProduct.getChangeDescription();
    if (joinsFieldChange && current != null) {
      current.getFieldsAdded().addAll(change.getFieldsAdded());
      current.getFieldsDeleted().addAll(change.getFieldsDeleted());
    } else {
      dataProduct.setChangeDescription(change);
    }
  }

  private static boolean hasPortChanges(final ChangeDescription change) {
    return change != null
        && Stream.concat(
                listOrEmpty(change.getFieldsAdded()).stream(),
                listOrEmpty(change.getFieldsDeleted()).stream())
            .anyMatch(field -> PORT_FIELDS_BY_NAME.containsKey(field.getName()));
  }

  private static BulkOperationResult portsResult(final List<PortRow> rows, final String held) {
    final List<BulkResponse> passed =
        rows.stream().filter(PortRow::eligible).map(row -> passedRow(row.ref(), held)).toList();
    final List<BulkResponse> failed =
        rows.stream()
            .filter(row -> !row.eligible())
            .map(row -> new BulkResponse().withRequest(row.ref()).withMessage(row.failure()))
            .toList();
    return new BulkOperationResult()
        .withDryRun(false)
        .withNumberOfRowsProcessed(rows.size())
        .withNumberOfRowsPassed(passed.size())
        .withNumberOfRowsFailed(failed.size())
        .withNumberOfRowsPendingApproval(held == null ? 0 : passed.size())
        .withSuccessRequest(passed)
        .withFailedRequest(failed)
        .withStatus(deriveBulkOperationStatus(passed.size(), rows.size()));
  }

  private static BulkResponse passedRow(final EntityReference ref, final String held) {
    final BulkResponse response = new BulkResponse().withRequest(ref);
    return held == null
        ? response
        : response.withStatus(Response.Status.OK.getStatusCode()).withMessage(held);
  }

  @Override
  public Set<String> getStagedRelationFields() {
    return PORT_FIELDS_BY_NAME.keySet();
  }

  @Override
  public void addStagedRelations(
      final ObjectNode entityJson, final UUID entityId, final Set<String> fields) {
    fields.forEach(
        field ->
            entityJson.set(
                field,
                JsonUtils.valueToTree(currentPorts(entityId, PORT_FIELDS_BY_NAME.get(field)))));
  }

  // Only additions can have become impossible: a removal of a port that is gone does nothing. An
  // addition is checked against the ports as published and the other additions of the same request.
  @Override
  public void validateStagedRelations(final UUID entityId, final List<MutationOp> ops) {
    final Map<PortChange, List<EntityReference>> changes = portsByChange(ops);
    final List<String> failures = new ArrayList<>();
    changes.forEach(
        (change, ports) -> {
          if (change.isAdd()) {
            failures.addAll(stagedAddFailures(entityId, change.relationship(), ports, changes));
          }
        });
    if (!failures.isEmpty()) {
      throw new IllegalArgumentException(String.join("; ", failures));
    }
  }

  private List<String> stagedAddFailures(
      final UUID entityId,
      final Relationship relationship,
      final List<EntityReference> ports,
      final Map<PortChange, List<EntityReference>> changes) {
    final Set<UUID> addedOpposite =
        listOrEmpty(changes.get(new PortChange(oppositePort(relationship), true))).stream()
            .map(EntityReference::getId)
            .collect(Collectors.toSet());
    final PortRules rules = portRules(entityId, relationship, addedOpposite);
    final Set<UUID> existing = existingIds(ports);
    return ports.stream()
        .map(ref -> existing.contains(ref.getId()) ? rules.failure(ref) : missingAsset(ref))
        .filter(Objects::nonNull)
        .toList();
  }

  // A held addition names an asset by the reference saved at submission; it may be gone since.
  // The assets are looked up once per entity type.
  private static Set<UUID> existingIds(final List<EntityReference> refs) {
    return refs.stream()
        .collect(
            Collectors.groupingBy(
                EntityReference::getType,
                Collectors.mapping(EntityReference::getId, Collectors.toList())))
        .entrySet()
        .stream()
        .flatMap(
            byType ->
                Entity.getEntityReferencesByIds(byType.getKey(), byType.getValue(), NON_DELETED)
                    .stream())
        .map(EntityReference::getId)
        .collect(Collectors.toSet());
  }

  private static String missingAsset(final EntityReference ref) {
    return "Asset '%s' no longer exists and cannot be added as a port"
        .formatted(ref.getFullyQualifiedName());
  }

  @Override
  public void applyStagedRelations(
      final UUID entityId,
      final List<MutationOp> ops,
      final String requestedBy,
      final boolean withFieldChanges) {
    validateStagedRelations(entityId, ops);
    final DataProduct dataProduct = get(null, entityId, getPutFields(), NON_DELETED, false);
    final Map<PortChange, List<EntityReference>> changes = portsByChange(ops);
    changes.forEach(
        (change, ports) -> linkPorts(dataProduct, ports, change.relationship(), change.isAdd()));
    recordPortChange(
        dataProduct,
        portChangeDescription(dataProduct.getVersion(), changes),
        new PortWriter(requestedBy, null),
        withFieldChanges);
  }

  /** A kind of port change: which ports, and whether they are added or removed. */
  private record PortChange(Relationship relationship, boolean isAdd) {}

  private static Map<PortChange, List<EntityReference>> portsByChange(final List<MutationOp> ops) {
    final Map<PortChange, List<EntityReference>> byChange = new LinkedHashMap<>();
    for (final MutationOp op : ops) {
      byChange
          .computeIfAbsent(
              new PortChange(
                  PORT_FIELDS_BY_NAME.get(op.getField()), op.getOp() == MutationOpType.ADD),
              change -> new ArrayList<>())
          .add(JsonUtils.readValue(op.getValue(), EntityReference.class));
    }
    return byChange;
  }

  /** Scans all indexed assets of a Data Product for background jobs. */
  public void forEachAssetPage(
      final UUID dataProductId, final Consumer<List<EntityReference>> visit) throws IOException {
    if (inheritedFieldEntitySearch == null) {
      throw new IOException("Search is unavailable for Data Product assets");
    }
    final InheritedFieldQuery query =
        InheritedFieldQuery.forDataProduct(dataProductId.toString(), 0, ASSET_SCAN_PAGE_SIZE);
    inheritedFieldEntitySearch.forEachEntityPage(query, visit);
  }

  public ResultList<EntityReference> getDataProductAssets(
      UUID dataProductId, int limit, int offset) {
    return getDataProductAssets(dataProductId, limit, offset, null);
  }

  /** The assets, left out where {@code caller}'s search access policies deny them. */
  public ResultList<EntityReference> getDataProductAssets(
      UUID dataProductId, int limit, int offset, SubjectContext caller) {
    DataProduct dataProduct = get(null, dataProductId, getFields("id,fullyQualifiedName"));

    if (inheritedFieldEntitySearch == null) {
      LOG.warn("Search is unavailable for data product assets. Returning empty list.");
      return new ResultList<>(new ArrayList<>(), null, null, 0);
    }

    // Use InheritedFieldQuery for data product assets
    InheritedFieldQuery query =
        InheritedFieldQuery.forDataProduct(dataProduct.getId().toString(), offset, limit)
            .forCaller(caller);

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
    return getDataProductAssetsByName(dataProductName, limit, offset, null);
  }

  public ResultList<EntityReference> getDataProductAssetsByName(
      String dataProductName, int limit, int offset, SubjectContext caller) {
    DataProduct dataProduct = getByName(null, dataProductName, getFields("id,fullyQualifiedName"));
    return getDataProductAssets(dataProduct.getId(), limit, offset, caller);
  }

  /**
   * Asset counts for the data products the caller may list, counting only assets the caller's
   * search access policies allow.
   */
  public Map<String, Integer> getAllDataProductsWithAssetsCount(SecurityContext securityContext) {
    if (inheritedFieldEntitySearch == null) {
      LOG.warn("Search unavailable for data product asset counts");
      return new HashMap<>();
    }

    ListFilter listable = new ListFilter(null);
    EntityUtil.addDomainQueryParam(securityContext, listable, Entity.DATA_PRODUCT);
    List<DataProduct> allDataProducts = listAll(getFields("fullyQualifiedName"), listable);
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
            EntityBuilderConstant.MAX_AGGREGATE_SIZE,
            DefaultAuthorizer.getSubjectContext(securityContext));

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
      List<EntityInterface<?>> entitiesOfType =
          Entity.getEntities(entry.getValue(), fieldsToFetch, NON_DELETED);
      for (EntityInterface<?> entity : entitiesOfType) {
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

  @Override
  public void restorePatchAttributes(DataProduct original, DataProduct updated) {
    super.restorePatchAttributes(original, updated);
    // Domain CAN now be changed - assets will be migrated to the new domain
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
    protected boolean consolidateChanges(
        DataProduct original, DataProduct updated, Operation operation) {
      // The field updater cannot replay port edits, which live in dedicated relationships.
      return !hasPortChanges(original.getChangeDescription())
          && super.consolidateChanges(original, updated, operation);
    }

    @Override
    protected void resetForRetryAttempt() {
      renameProcessed = false;
      domainChangeProcessed = false;
      capturedOriginalDomains = null;
      capturedUpdatedDomains = null;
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
        List<DomainMove> domainMoves = batchMigrateAssetDomains(plan, origDomains, updatedDomains);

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
        new ContainerDomains(daoCollection, searchRepository)
            .moveContents(
                domainMoves,
                ChangeActor.recorded(updated.getUpdatedBy(), updated.getImpersonatedBy()));
      }

      // Moving the data product's domain re-homes its assets, which can strand any OTHER data
      // product still assigned to those assets (or to descendants that inherit their domain) whose
      // domain no longer matches — leaving the asset permanently failing "Data Product Domain
      // Validation" on every later edit. Detach those, mirroring the Domain page cleanup. Only when
      // the rule is enabled; with it off the mismatch is a legal configuration and is left as-is.
      if (!assetRecords.isEmpty()
          && RuleEngine.getInstance().isOperationEnabled(DATA_PRODUCT_DOMAIN_MATCH_OPERATION)) {
        detachConflictingDataProductsAfterDomainChange(
            findTo(updated.getId(), DATA_PRODUCT, Relationship.HAS, null),
            ChangeActor.recorded(updated.getUpdatedBy(), updated.getImpersonatedBy()));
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
      Set<UUID> oldSubdomainIds = oldSubdomainIds(oldDomains, domainIds(oldDomains));
      // With no old subdomains there is nothing to keep or strip; with no new domains there is
      // nowhere to re-home to, so subdomain assets keep their domains.
      return oldSubdomainIds.isEmpty() || newDomains.isEmpty()
          ? new DomainMovePlan(assets, Map.of(), List.of())
          : planSubdomainMove(assets, oldSubdomainIds, domainIds(newDomains));
    }

    private DomainMovePlan planSubdomainMove(
        List<CollectionDAO.EntityRelationshipRecord> assets,
        Set<UUID> oldSubdomainIds,
        Set<UUID> newDomainIds) {
      Map<UUID, Set<UUID>> ownDomains = ownDomains(assets);
      Map<UUID, Set<UUID>> heldByAsset = restrictedTo(ownDomains, oldSubdomainIds);
      Map<UUID, Set<UUID>> inheritedByAsset =
          restrictedTo(inheritedDomains(assets, ownDomains.keySet()), oldSubdomainIds);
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
              .toList());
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

    private List<DomainMove> batchMigrateAssetDomains(
        DomainMovePlan plan, List<EntityReference> oldDomains, List<EntityReference> newDomains) {

      Map<String, List<UUID>> assetsByType = new HashMap<>();
      for (CollectionDAO.EntityRelationshipRecord record : plan.moving()) {
        assetsByType.computeIfAbsent(record.getType(), k -> new ArrayList<>()).add(record.getId());
      }
      List<DomainMove> domainMoves =
          assetDomainMoves(
              plan.moving(),
              Stream.concat(oldDomains.stream(), plan.subdomainsLeft().stream()).toList(),
              newDomains);
      LineageDomainInheritors inheritors = LineageDomainInheritors.ofMoved(domainMoves);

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
        }
      }
      LineageDomainRollups.move(inheritors.followedBy(inheritingWhenBare(domainMoves)));
      inheritors.recordDriftWhenOverCap();
      ContainerDomains.mirrorInGraph(domainMoves);

      // Drop every cache layer for each migrated asset - the bundle cache stores domains as a
      // field and would otherwise serve stale data. invalidateCacheForReferencedEntity pulls the
      // asset FQN from the relationship record's JSON so the by-name cache variant is evicted
      // too; otherwise GET-by-name would keep serving stale domain references until TTL.
      for (CollectionDAO.EntityRelationshipRecord record : plan.moving()) {
        EntityRepository.invalidateCacheForReferencedEntity(record);
      }
      return domainMoves;
    }

    /** Only the subdomains each re-homed asset actually holds; lineage follows its DomainMove. */
    private void removeHeldSubdomains(DomainMovePlan plan) {
      for (CollectionDAO.EntityRelationshipRecord asset : plan.moving()) {
        for (EntityReference subdomain :
            plan.heldSubdomainsByAsset().getOrDefault(asset.getId(), List.of())) {
          deleteRelationship(
              subdomain.getId(), DOMAIN, asset.getId(), asset.getType(), Relationship.HAS);
        }
      }
    }

    // Read before the HAS rewrite below, which the move must not depend on.
    private List<DomainMove> assetDomainMoves(
        List<CollectionDAO.EntityRelationshipRecord> assetRecords,
        List<EntityReference> oldDomains,
        List<EntityReference> newDomains) {
      Set<UUID> leaving =
          oldDomains.stream().map(EntityReference::getId).collect(Collectors.toSet());
      List<EntityReference> assets =
          assetRecords.stream()
              .map(
                  record -> new EntityReference().withId(record.getId()).withType(record.getType()))
              .toList();
      Map<UUID, List<EntityReference>> before = LineageDomainRollups.domainsHeldBy(assets);
      return assets.stream()
          .map(
              asset -> {
                List<EntityReference> held = before.getOrDefault(asset.getId(), List.of());
                return new DomainMove(asset, held, domainsAfterMove(held, leaving, newDomains));
              })
          .toList();
    }

    // The rewrite stores the arriving domains as HAS rows, so an inherited domain stops applying:
    // the asset keeps its own domains that are not leaving and gains the arriving ones.
    private static List<EntityReference> domainsAfterMove(
        List<EntityReference> before, Set<UUID> leaving, List<EntityReference> arriving) {
      return Stream.concat(
              before.stream()
                  .filter(domain -> !Boolean.TRUE.equals(domain.getInherited()))
                  .filter(domain -> !leaving.contains(domain.getId())),
              arriving.stream())
          .toList();
    }

    // Read after the HAS rewrite: an asset a move to no domain leaves bare inherits again.
    private static List<DomainMove> inheritingWhenBare(List<DomainMove> moves) {
      Map<UUID, List<EntityReference>> inherited =
          LineageDomainRollups.domainsHeldBy(
              moves.stream()
                  .filter(move -> move.after().isEmpty())
                  .map(DomainMove::entity)
                  .toList());
      return moves.stream()
          .map(
              move ->
                  move.after().isEmpty()
                      ? new DomainMove(
                          move.entity(),
                          move.before(),
                          inherited.getOrDefault(move.entity().getId(), List.of()))
                      : move)
          .toList();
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
        EntityRepository.invalidateCacheForReferencedEntity(record);
      }
    }

    private void updateEntityLinks(String oldFqn, String newFqn) {
      daoCollection.fieldRelationshipDAO().renameByToFQN(oldFqn, newFqn);
      daoCollection.tagUsageDAO().updateTargetFQNHash(oldFqn, newFqn);
      Entity.getConversationRepository()
          .updateEntityReference(updated.getEntityReference(), oldFqn);
    }
  }

  private record DomainReconciliation(ChangeActor actor, List<EntityReference> reindexQueue) {}

  private void detachConflictingDataProductsAfterDomainChange(
      List<EntityReference> assets, ChangeActor actor) {
    if (assets.isEmpty()) {
      return;
    }
    // Direct assets were just migrated to the data product's new domains. Reconcile each against
    // its own (updated) effective domains, and hand those domains down as the inherited set for its
    // subtree. Detached assets are reindexed once at the end (a single batched search write) rather
    // than one call per asset, which matters when a mass-detach touches many descendants.
    var reconciliation = new DomainReconciliation(actor, new ArrayList<>());
    Map<UUID, Set<UUID>> directDomains = fetchEffectiveDomainIds(assets);
    reconcileConflicts(assets, directDomains, reconciliation);
    // Roots are reconciled above; seeding them as visited stops a root reached again as another
    // root's descendant from being re-reconciled against inherited domains it doesn't use.
    reconcileInheritingDescendants(
        assets, directDomains, new HashSet<>(directDomains.keySet()), reconciliation);
    deferReindex(reconciliation.reindexQueue());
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
      DomainReconciliation reconciliation) {
    for (List<EntityReference> chunk : Lists.partition(parents, RECONCILE_CHUNK_SIZE)) {
      Map<UUID, Set<UUID>> inheritedByChild = new HashMap<>();
      List<EntityReference> children =
          fetchUnvisitedChildren(chunk, inheritedByParent, visited, inheritedByChild);
      reconcileInheritingChildren(children, inheritedByChild, visited, reconciliation);
    }
  }

  private void reconcileInheritingChildren(
      List<EntityReference> children,
      Map<UUID, Set<UUID>> inheritedByChild,
      Set<UUID> visited,
      DomainReconciliation reconciliation) {
    for (List<EntityReference> chunk : Lists.partition(children, RECONCILE_CHUNK_SIZE)) {
      Map<UUID, Set<UUID>> ownDomains = batchFetchDomainIds(refIds(chunk));
      List<EntityReference> inheriting =
          chunk.stream()
              .filter(child -> ownDomains.getOrDefault(child.getId(), Set.of()).isEmpty())
              .toList();
      reconcileConflicts(inheriting, inheritedByChild, reconciliation);
      reconcileInheritingDescendants(inheriting, inheritedByChild, visited, reconciliation);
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
      DomainReconciliation reconciliation) {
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
    // Populate FQNs before invalidating both the ID and by-name caches.
    List<EntityReference> detachedAssets =
        conflictsByAsset.keySet().stream().map(assetsById::get).toList();
    EntityUtil.populateEntityReferences(detachedAssets);
    for (EntityReference asset : detachedAssets) {
      removeDataProductAssignments(
          asset, conflictsByAsset.get(asset.getId()), reconciliation.reindexQueue());
    }
    publishMembershipRemovals(detachedAssets, conflictsByAsset, reconciliation.actor());
  }

  private void publishMembershipRemovals(
      List<EntityReference> detachedAssets,
      Map<UUID, List<EntityReference>> conflictsByAsset,
      ChangeActor actor) {
    List<EntityReference> removedProducts =
        conflictsByAsset.values().stream().flatMap(List::stream).toList();
    EntityUtil.populateEntityReferences(removedProducts);
    Map<String, List<EntityReference>> assetsByType =
        detachedAssets.stream().collect(Collectors.groupingBy(EntityReference::getType));
    for (List<EntityReference> assets : assetsByType.values()) {
      for (List<EntityReference> chunk : Lists.partition(assets, RECONCILE_CHUNK_SIZE)) {
        List<EntityInterface<?>> snapshots =
            Entity.getEntities(chunk, FIELD_DATA_PRODUCTS + "," + FIELD_DOMAINS, NON_DELETED);
        List<String> events =
            snapshots.stream()
                .map(
                    asset ->
                        membershipRemovalEvent(asset, conflictsByAsset.get(asset.getId()), actor))
                .map(JsonUtils::pojoToJson)
                .toList();
        daoCollection.changeEventDAO().insertBatch(events);
      }
    }
  }

  private ChangeEvent membershipRemovalEvent(
      EntityInterface<?> asset, List<EntityReference> removed, ChangeActor actor) {
    // The relationship changed without creating a new version of the asset.
    ChangeDescription change = new ChangeDescription().withPreviousVersion(asset.getVersion());
    fieldDeleted(change, FIELD_DATA_PRODUCTS, JsonUtils.pojoToJson(removed));
    asset.setChangeDescription(change);
    return ChangeEventHandler.entityChangeEvent(actor.userName(), ENTITY_UPDATED, asset)
        .withTimestamp(System.currentTimeMillis())
        .withImpersonatedBy(actor.impersonatedBy());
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
  void reconcileAssetsOfDeletedDomain(List<EntityReference> assets, ChangeActor actor) {
    detachConflictingDataProductsAfterDomainChange(assets, actor);
  }

  /** Detaches, while the domain rule is on, the data products the moved items no longer match. */
  void detachDataProductsOutsideDomains(List<EntityReference> moved, ChangeActor actor) {
    if (RuleEngine.getInstance().isOperationEnabled(DATA_PRODUCT_DOMAIN_MATCH_OPERATION)) {
      detachConflictingDataProductsAfterDomainChange(moved, actor);
    }
  }

  /** The data products an asset must drop to end up in {@code domainIds}, by {@link #conflicts}. */
  List<EntityReference> conflictingDataProducts(
      List<EntityReference> dataProducts, Set<UUID> domainIds) {
    if (nullOrEmpty(dataProducts)) {
      return List.of();
    }
    Map<UUID, Set<UUID>> dataProductDomains = batchFetchDataProductDomainIds(refIds(dataProducts));
    return dataProducts.stream()
        .filter(
            dataProduct ->
                conflicts(
                    dataProductDomains.getOrDefault(dataProduct.getId(), Set.of()),
                    domainIds,
                    Map.of()))
        .toList();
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
    List<EntityInterface<?>> entities =
        Entity.getEntities(sameTypeAssets, FIELD_DOMAINS, NON_DELETED);
    for (EntityInterface<?> entity : entities) {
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
    List<UUID> removedProductIds = dataProducts.stream().map(EntityReference::getId).toList();
    var relationships = daoCollection.relationshipDAO();
    relationships.bulkRemoveFromRelationship(
        removedProductIds,
        asset.getId(),
        DATA_PRODUCT,
        asset.getType(),
        Relationship.HAS.ordinal());
    // Direct removal also drops the output port: an output must still belong to its product.
    relationships.bulkRemoveFromRelationship(
        removedProductIds,
        asset.getId(),
        DATA_PRODUCT,
        asset.getType(),
        Relationship.OUTPUT_PORT.ordinal());
    adjustDataProductsLineage(asset.getId(), asset.getType(), List.of(), removedProductIds);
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
