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
import static org.openmetadata.schema.type.Include.ALL;
import static org.openmetadata.service.Entity.DATA_PRODUCT;
import static org.openmetadata.service.Entity.DOMAIN;
import static org.openmetadata.service.Entity.FIELD_EXPERTS;
import static org.openmetadata.service.Entity.FIELD_OWNERS;
import static org.openmetadata.service.Entity.FIELD_PARENT;
import static org.openmetadata.service.exception.CatalogExceptionMessage.entityNameAlreadyExists;

import jakarta.ws.rs.core.SecurityContext;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.jdbi.v3.sqlobject.transaction.Transaction;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.data.EntityHierarchy;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.type.TagLabel.TagSource;
import org.openmetadata.schema.type.api.BulkAssets;
import org.openmetadata.schema.type.api.BulkOperationResult;
import org.openmetadata.schema.type.api.BulkResponse;
import org.openmetadata.schema.type.change.ChangeSource;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.cache.CacheBundle;
import org.openmetadata.service.cache.CachedRelationshipDao;
import org.openmetadata.service.governance.approval.ApprovalGate;
import org.openmetadata.service.jdbi3.AssetEditService.AssetEdit;
import org.openmetadata.service.jdbi3.AssetEditService.Selection;
import org.openmetadata.service.resources.domains.DomainResource;
import org.openmetadata.service.rules.RuleEngine;
import org.openmetadata.service.search.DefaultInheritedFieldEntitySearch;
import org.openmetadata.service.search.EntityBuilderConstant;
import org.openmetadata.service.search.InheritedFieldEntitySearch;
import org.openmetadata.service.search.InheritedFieldEntitySearch.InheritedFieldQuery;
import org.openmetadata.service.search.InheritedFieldEntitySearch.InheritedFieldResult;
import org.openmetadata.service.search.PropagationDescriptor;
import org.openmetadata.service.search.QueryFilterBuilder;
import org.openmetadata.service.security.ChangeActor;
import org.openmetadata.service.security.DefaultAuthorizer;
import org.openmetadata.service.security.ImpersonationContext;
import org.openmetadata.service.security.PatchRequester;
import org.openmetadata.service.security.policyevaluator.PolicyConditionUpdater;
import org.openmetadata.service.security.policyevaluator.SubjectCache;
import org.openmetadata.service.security.policyevaluator.SubjectContext;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.EntityUtil.Fields;
import org.openmetadata.service.util.EntityUtil.RelationIncludes;
import org.openmetadata.service.util.FullyQualifiedName;
import org.openmetadata.service.util.IntakeFormValidator;
import org.openmetadata.service.util.PostCommitActionQueue;

@Slf4j
public class DomainRepository extends EntityRepository<Domain> {
  private static final String UPDATE_FIELDS = "parent,children,experts";
  private static final String FIELD_CHILDREN_COUNT = "childrenCount";
  private static final String MULTIPLE_DOMAINS_RULE = "Multiple Domains are not allowed";
  private static final String DESCENDANT_WILDCARD = "%";
  private static final String NOT_A_DOMAIN_ASSET = "An asset of type %s cannot belong to a domain";

  private InheritedFieldEntitySearch inheritedFieldEntitySearch;
  private final ThreadLocal<DomainHardDeleteContext> domainHardDeleteSubtree = new ThreadLocal<>();
  // Domain id -> its direct assets, from entitySpecificCleanup to the close of the same delete's
  // lifecycle, which always removes the entry; holds only the domains of one in-flight delete.
  private final ThreadLocal<Map<UUID, List<EntityReference>>> assetsToReconcileByDeletedDomain =
      ThreadLocal.withInitial(HashMap::new);

  private record RetainedDataProductCascadePlan(
      Set<UUID> retainedDataProductIds, Map<UUID, List<UUID>> deletingParentsByDataProduct) {}

  /**
   * Per-thread context for a single root domain hard-delete cascade: the full subtree of domain ids
   * being deleted, the user that triggered the delete, and the set of shared data products detached
   * during the cascade that must be re-indexed once the cascade completes.
   */
  private static final class DomainHardDeleteContext {
    private final Set<UUID> deletingDomainIds;
    private final String updatedBy;
    private final Set<UUID> dataProductsToReindex = new HashSet<>();

    private DomainHardDeleteContext(Set<UUID> deletingDomainIds, String updatedBy) {
      this.deletingDomainIds = deletingDomainIds;
      this.updatedBy = updatedBy;
    }
  }

  public DomainRepository() {
    super(
        DomainResource.COLLECTION_PATH,
        DOMAIN,
        Domain.class,
        Entity.getCollectionDAO().domainDAO(),
        UPDATE_FIELDS,
        UPDATE_FIELDS);
    supportsSearch = true;
    renameAllowed = true;

    // Initialize inherited field search
    if (searchRepository != null) {
      inheritedFieldEntitySearch = new DefaultInheritedFieldEntitySearch(searchRepository);
    }

    // Register bulk field fetchers for efficient database operations
    fieldFetchers.put(FIELD_PARENT, this::fetchAndSetParents);
    fieldFetchers.put(FIELD_EXPERTS, this::fetchAndSetExperts);
    fieldFetchers.put(FIELD_CHILDREN_COUNT, this::fetchAndSetChildrenCount);
  }

  /**
   * Whether any of {@code domainIds} is one of {@code scopeDomainIds} or a subdomain (any depth) of
   * one. A data product owns the assets of its domain's whole subtree, matching what the domain's
   * Assets tab lists (ADR:2026-11-30-a-data-product-accepts-assets-from-its-domain-subtree). The
   * FQNs a caller already holds are reused from {@code knownFqns}; only the missing ones are looked
   * up, and only when no id matches exactly.
   */
  public static boolean isWithinAnyDomain(
      Set<UUID> domainIds, Set<UUID> scopeDomainIds, Map<UUID, String> knownFqns) {
    boolean within = !Collections.disjoint(domainIds, scopeDomainIds);
    if (!within && !domainIds.isEmpty() && !scopeDomainIds.isEmpty()) {
      Map<UUID, String> fqnById = withMissingFqns(knownFqns, domainIds, scopeDomainIds);
      within =
          domainIds.stream()
              .map(fqnById::get)
              .anyMatch(fqn -> isUnderAny(fqn, scopeDomainIds.stream().map(fqnById::get)));
    }
    return within;
  }

  private static boolean isUnderAny(String fqn, Stream<String> scopeFqns) {
    return fqn != null
        && scopeFqns.anyMatch(scope -> scope != null && FullyQualifiedName.isParent(fqn, scope));
  }

  private static Map<UUID, String> withMissingFqns(
      Map<UUID, String> knownFqns, Set<UUID> domainIds, Set<UUID> scopeDomainIds) {
    Map<UUID, String> fqnById = new HashMap<>(knownFqns);
    List<UUID> missingIds =
        Stream.concat(domainIds.stream(), scopeDomainIds.stream())
            .filter(id -> fqnById.get(id) == null)
            .distinct()
            .toList();
    if (!missingIds.isEmpty()) {
      Entity.getEntityReferencesByIds(DOMAIN, missingIds, ALL)
          .forEach(domain -> fqnById.put(domain.getId(), domain.getFullyQualifiedName()));
    }
    return fqnById;
  }

  @Override
  public List<PropagationDescriptor> getSearchPropagationDescriptors() {
    return relabeledByReference(super.getSearchPropagationDescriptors());
  }

  @Override
  public void setFields(Domain entity, Fields fields, RelationIncludes relationIncludes) {
    entity.withParent(resolveParentRef(entity));
    entity.withChildrenCount(
        fields.contains(FIELD_CHILDREN_COUNT)
            ? getChildrenCount(entity)
            : entity.getChildrenCount());
  }

  private Integer getChildrenCount(Domain entity) {
    return daoCollection.domainDAO().countNestedDomains(entity.getFullyQualifiedName());
  }

  private void fetchAndSetParents(List<Domain> domains, Fields fields) {
    // Parent is needed both when explicitly requested and as the source for owners/experts
    // inheritance. Batch-loading it here lets the base inheritance path dedup parent loads instead
    // of resolving each domain's parent with a separate query.
    boolean parentNeeded =
        fields.contains(FIELD_PARENT)
            || fields.contains(FIELD_OWNERS)
            || fields.contains(FIELD_EXPERTS);
    if (!parentNeeded || nullOrEmpty(domains)) {
      return;
    }
    setFieldFromMap(true, domains, batchFetchParents(domains), Domain::setParent);
  }

  private void fetchAndSetExperts(List<Domain> domains, Fields fields) {
    if (fields.contains(FIELD_EXPERTS) && !nullOrEmpty(domains)) {
      setFieldFromMap(true, domains, batchFetchExperts(domains), Domain::setExperts);
    }
  }

  private void fetchAndSetChildrenCount(List<Domain> entities, Fields fields) {
    if (fields.contains(FIELD_CHILDREN_COUNT) && !nullOrEmpty(entities)) {
      Map<UUID, Integer> childCountByDomainId = nestedDescendantCounts(entities);
      entities.forEach(
          entity -> entity.setChildrenCount(childCountByDomainId.getOrDefault(entity.getId(), 0)));
    }
  }

  /**
   * Nested (all-depth) descendant count for each domain on the page, computed with a single DB read
   * plus a single in-memory pass. Candidate descendant hashes are pulled once — scoped to the page's
   * longest common ancestor when there is one, else a full {@code fqnHash} scan — then attributed to
   * their ancestor domains. O(descendants × depth), so it stays linear even for a flat list of every
   * domain.
   */
  private Map<UUID, Integer> nestedDescendantCounts(List<Domain> pageDomains) {
    Map<UUID, String> hashByDomainId =
        pageDomains.stream()
            .collect(
                Collectors.toMap(
                    Domain::getId,
                    domain -> FullyQualifiedName.buildHash(domain.getFullyQualifiedName())));
    Map<String, Integer> descendantCountByHash =
        DomainHierarchyHashes.countDescendantsByAncestor(
            fetchCandidateDescendantHashes(hashByDomainId.values()), hashByDomainId.values());
    return hashByDomainId.entrySet().stream()
        .collect(
            Collectors.toMap(
                Map.Entry::getKey,
                entry -> descendantCountByHash.getOrDefault(entry.getValue(), 0)));
  }

  /**
   * Pull the candidate descendant hashes in a single query. When the page shares a common ancestor
   * (siblings, or domains under one top-level domain) this is a selective index range scan; only a
   * page spanning unrelated top-level domains falls back to a full {@code fqnHash} scan. Never a
   * query-per-parent fan-out.
   */
  private List<String> fetchCandidateDescendantHashes(Collection<String> domainHashes) {
    String commonAncestorHash = DomainHierarchyHashes.longestCommonAncestor(domainHashes);
    List<String> candidateHashes;
    if (commonAncestorHash.isEmpty()) {
      candidateHashes = daoCollection.domainDAO().listAllFqnHashes();
    } else {
      candidateHashes =
          daoCollection
              .domainDAO()
              .listFqnHashesByPrefix(descendantLikePattern(commonAncestorHash));
    }
    return candidateHashes;
  }

  private static String descendantLikePattern(String ancestorHash) {
    return ancestorHash + Entity.SEPARATOR + DESCENDANT_WILDCARD;
  }

  @Override
  public void clearFields(Domain entity, Fields fields) {
    entity.withParent(fields.contains(FIELD_PARENT) ? entity.getParent() : null);
    entity.withChildrenCount(
        fields.contains(FIELD_CHILDREN_COUNT) ? entity.getChildrenCount() : null);
  }

  @Override
  public void prepare(Domain entity, boolean update) {
    // Parent, Experts, Owner are already validated
    // A PUT update is found by its fully qualified name, which is otherwise built after prepare.
    setFullyQualifiedName(entity);
    IntakeFormValidator.validate(entity, Entity.DOMAIN, update);
  }

  @Override
  protected List<String> getFieldsStrippedFromStorageJson() {
    return List.of("parent");
  }

  @Override
  public void storeEntity(Domain entity, boolean update) {
    store(entity, update);
  }

  @Override
  public void storeEntities(List<Domain> entities) {
    storeMany(entities);
  }

  @Override
  protected void clearEntitySpecificRelationshipsForMany(List<Domain> entities) {
    if (entities.isEmpty()) return;
    List<UUID> ids = entities.stream().map(Domain::getId).toList();
    deleteToMany(ids, Entity.DOMAIN, Relationship.CONTAINS, Entity.DOMAIN);
  }

  @Override
  public void storeRelationships(Domain entity) {
    if (entity.getParent() != null) {
      addRelationship(
          entity.getParent().getId(), entity.getId(), DOMAIN, DOMAIN, Relationship.CONTAINS);
    }
    for (EntityReference expert : listOrEmpty(entity.getExperts())) {
      addRelationship(entity.getId(), expert.getId(), DOMAIN, Entity.USER, Relationship.EXPERT);
    }
  }

  @Override
  protected String getInheritableFields() {
    return FIELD_OWNERS + "," + FIELD_EXPERTS;
  }

  @Override
  protected boolean requiresParentForInheritance(Domain entity, Fields fields) {
    boolean needsOwners = fields.contains(FIELD_OWNERS) && nullOrEmpty(entity.getOwners());
    boolean needsExperts = fields.contains(FIELD_EXPERTS) && nullOrEmpty(entity.getExperts());
    return needsOwners || needsExperts;
  }

  @Override
  public void fetchInheritableRelationships(List<Domain> entities, Fields fields) {
    // Base fetches owners (and domains); a subdomain also inherits experts from its parent, so the
    // parent must carry experts when loaded for inheritance.
    super.fetchInheritableRelationships(entities, fields);
    if (fields.contains(FIELD_EXPERTS)) {
      fetchAndSetExperts(entities, fields);
    }
  }

  @Override
  protected void applyInheritance(Domain entity, Fields fields, EntityInterface<?> parent) {
    inheritOwners(entity, fields, parent);
    inheritExperts(entity, fields, parent);
  }

  public BulkOperationResult bulkAddAssets(
      String domainName, BulkAssets request, PatchRequester requester) {
    Domain domain = getByName(null, domainName, getFields("id"));
    return editAssets(domain, request, true, requester);
  }

  public BulkOperationResult bulkRemoveAssets(
      String domainName, BulkAssets request, PatchRequester requester) {
    Domain domain = getByName(null, domainName, getFields("id"));
    return editAssets(domain, request, false, requester);
  }

  // Each asset moves through its own PATCH, as on the asset's own page. A dry run also reports the
  // impact of each move it would make: a move from another domain and the data products it drops. A
  // move an approval workflow would hold is reported as pending instead.
  private BulkOperationResult editAssets(
      Domain domain, BulkAssets request, boolean isAdd, PatchRequester requester) {
    AssetEdit edit = isAdd ? assignTo(domain.getEntityReference()) : removeFrom(domain.getId());
    BulkOperationResult result = applyAssetEdit(domain.getId(), request, isAdd, edit, requester);
    if (Boolean.TRUE.equals(request.getDryRun())) {
      result.setSuccessRequest(
          listOrEmpty(result.getSuccessRequest()).stream()
              .map(response -> withImpact(domain.getId(), response, isAdd))
              .toList());
    }
    return result;
  }

  private BulkResponse withImpact(UUID domainId, BulkResponse response, boolean isAdd) {
    return response.getRequest() instanceof EntityReference ref && !ApprovalGate.isPending(response)
        ? buildDryRunImpactResponse(domainId, ref, Relationship.HAS, isAdd)
        : response;
  }

  // With the single-domain rule on, the asset moves into the domain; with it off, the domain is
  // added beside the ones the asset holds itself, as on the asset's own page.
  private AssetEdit assignTo(EntityReference domain) {
    return (asset, selection) -> {
      requireDomainAsset(selection);
      if (singleDomainOnly()) {
        asset.setDomains(new ArrayList<>(List.of(domain)));
      } else if (!holdsDomain(asset, domain.getId())) {
        List<EntityReference> domains =
            new ArrayList<>(
                listOrEmpty(asset.getDomains()).stream()
                    .filter(held -> !Boolean.TRUE.equals(held.getInherited()))
                    .toList());
        domains.add(domain);
        asset.setDomains(domains);
      }
      asset.setDataProducts(
          dataProductsWithin(
              asset.getDataProducts(),
              asset.getDomains().stream().map(EntityReference::getId).collect(Collectors.toSet())));
    };
  }

  private static boolean singleDomainOnly() {
    return RuleEngine.getInstance().isRuleEnabled(MULTIPLE_DOMAINS_RULE);
  }

  // Only a domain the asset holds itself comes off; one it inherits from a parent stays, as on the
  // asset's own page.
  private AssetEdit removeFrom(UUID domainId) {
    return (asset, selection) -> {
      requireDomainAsset(selection);
      if (holdsDomain(asset, domainId)) {
        List<EntityReference> remaining =
            listOrEmpty(asset.getDomains()).stream()
                .filter(domain -> !domainId.equals(domain.getId()))
                .toList();
        asset.setDomains(new ArrayList<>(remaining));
        asset.setDataProducts(
            dataProductsWithin(
                asset.getDataProducts(),
                remaining.stream().map(EntityReference::getId).collect(Collectors.toSet())));
      }
    };
  }

  private static boolean holdsDomain(EntityInterface<?> asset, UUID domainId) {
    return listOrEmpty(asset.getDomains()).stream()
        .anyMatch(
            domain ->
                domainId.equals(domain.getId()) && !Boolean.TRUE.equals(domain.getInherited()));
  }

  private static void requireDomainAsset(Selection selection) {
    AssetEditService.requireAssetHolding(
        selection, EntityRepository::isSupportsDomains, NOT_A_DOMAIN_ASSET);
  }

  // The data products an asset keeps once it is in domainIds. An unchanged list is returned as is,
  // keeping the field out of the patch.
  private static List<EntityReference> dataProductsWithin(
      List<EntityReference> dataProducts, Set<UUID> domainIds) {
    Set<UUID> dropped =
        dataProductRepository().conflictingDataProducts(dataProducts, domainIds).stream()
            .map(EntityReference::getId)
            .collect(Collectors.toSet());
    return dropped.isEmpty()
        ? dataProducts
        : new ArrayList<>(
            dataProducts.stream()
                .filter(dataProduct -> !dropped.contains(dataProduct.getId()))
                .toList());
  }

  private static DataProductRepository dataProductRepository() {
    return (DataProductRepository) Entity.getEntityRepository(DATA_PRODUCT);
  }

  public ResultList<EntityReference> getDomainAssets(UUID domainId, int limit, int offset) {
    return getDomainAssets(domainId, limit, offset, null);
  }

  /** The assets, left out where {@code caller}'s search access policies deny them. */
  public ResultList<EntityReference> getDomainAssets(
      UUID domainId, int limit, int offset, SubjectContext caller) {
    Domain domain = get(null, domainId, getFields("id,fullyQualifiedName"));

    if (inheritedFieldEntitySearch == null) {
      LOG.warn("Search is unavailable for domain assets. Returning empty list.");
      return new ResultList<>(new ArrayList<>(), null, null, 0);
    }

    // Use the forDomain helper method with pagination
    InheritedFieldQuery query =
        InheritedFieldQuery.forDomain(domain.getFullyQualifiedName(), offset, limit)
            .forCaller(caller);

    InheritedFieldResult result =
        inheritedFieldEntitySearch.getEntitiesForField(
            query,
            () -> {
              LOG.warn(
                  "Search fallback for domain {} assets. Returning empty list.",
                  domain.getFullyQualifiedName());
              return new InheritedFieldResult(new ArrayList<>(), 0);
            });

    return new ResultList<>(result.entities(), null, null, result.total());
  }

  public ResultList<EntityReference> getDomainAssetsByName(
      String domainName, int limit, int offset) {
    return getDomainAssetsByName(domainName, limit, offset, null);
  }

  public ResultList<EntityReference> getDomainAssetsByName(
      String domainName, int limit, int offset, SubjectContext caller) {
    Domain domain = getByName(null, domainName, getFields("id,fullyQualifiedName"));
    return getDomainAssets(domain.getId(), limit, offset, caller);
  }

  /**
   * Asset counts for the domains the caller may list - their own for a domain-only user - counting
   * only assets the caller's search access policies allow.
   */
  public Map<String, Integer> getAllDomainsWithAssetsCount(SecurityContext securityContext) {
    if (inheritedFieldEntitySearch == null) {
      LOG.warn("Search unavailable for domain asset counts");
      return new HashMap<>();
    }

    Map<String, Integer> domainAssetCounts = new LinkedHashMap<>();
    for (String fullyQualifiedName : listableDomainFqns(securityContext)) {
      domainAssetCounts.put(fullyQualifiedName, 0);
    }

    String queryFilter =
        QueryFilterBuilder.buildDomainAssetsCountFilter("domains.fullyQualifiedName");
    Map<String, Integer> exactCounts =
        inheritedFieldEntitySearch.getAggregatedCountsByField(
            "domains.fullyQualifiedName",
            queryFilter,
            EntityBuilderConstant.MAX_AGGREGATE_SIZE,
            DefaultAuthorizer.getSubjectContext(securityContext));

    for (Map.Entry<String, Integer> entry : exactCounts.entrySet()) {
      String currentDomainFqn = entry.getKey();
      int count = entry.getValue();
      while (currentDomainFqn != null) {
        if (domainAssetCounts.containsKey(currentDomainFqn)) {
          domainAssetCounts.computeIfPresent(
              currentDomainFqn, (ignored, current) -> current + count);
        }
        int separatorIndex = currentDomainFqn.lastIndexOf('.');
        currentDomainFqn =
            separatorIndex > 0 ? currentDomainFqn.substring(0, separatorIndex) : null;
      }
    }

    return domainAssetCounts;
  }

  private List<String> listableDomainFqns(SecurityContext securityContext) {
    ListFilter filter = new ListFilter(null);
    EntityUtil.applyDomainSelfRestriction(securityContext, filter);
    return listAll(getFields("id"), filter).stream().map(Domain::getFullyQualifiedName).toList();
  }

  private BulkResponse buildDryRunImpactResponse(
      UUID targetDomainId, EntityReference ref, Relationship relationship, boolean isAdd) {
    BulkResponse response;
    try {
      List<EntityReference> ownDomains = findFrom(ref.getId(), ref.getType(), relationship, DOMAIN);
      List<EntityReference> otherDomains =
          ownDomains.stream().filter(domain -> !targetDomainId.equals(domain.getId())).toList();
      boolean inDomain = otherDomains.size() < ownDomains.size();
      List<EntityReference> movedFrom = isAdd && singleDomainOnly() ? otherDomains : List.of();
      List<EntityReference> affectedDataProducts =
          getAffectedDataProductsForDryRun(targetDomainId, ref, ownDomains, isAdd);
      boolean hasSideEffects = !movedFrom.isEmpty() || !affectedDataProducts.isEmpty();
      String message =
          buildDryRunImpactMessage(ref, inDomain, movedFrom, affectedDataProducts, isAdd);
      response =
          new BulkResponse()
              .withRequest(ref)
              .withMessage(message)
              .withHasSideEffects(hasSideEffects);
    } catch (Exception e) {
      // Dry-run is a best-effort preview — a single asset whose impact can't be
      // computed (e.g. a dangling relationship) must not abort the whole batch.
      // Surface the failure on that asset's response and keep going.
      LOG.warn("Failed to compute dry-run impact for asset {}", ref.getId(), e);
      response =
          new BulkResponse()
              .withRequest(ref)
              .withMessage("Impact could not be computed: " + e.getMessage())
              .withHasSideEffects(false);
    }
    return response;
  }

  // The data products the real run drops: the asset's own domains change as in assignTo/removeFrom,
  // and removing a domain the asset only inherits changes nothing.
  private List<EntityReference> getAffectedDataProductsForDryRun(
      UUID targetDomainId,
      EntityReference ref,
      List<EntityReference> ownDomainRefs,
      boolean isAdd) {
    Set<UUID> ownDomains =
        ownDomainRefs.stream().map(EntityReference::getId).collect(Collectors.toSet());
    boolean unchanged = !isAdd && !ownDomains.contains(targetDomainId);
    Set<UUID> domainsAfter = new HashSet<>(isAdd && singleDomainOnly() ? Set.of() : ownDomains);
    if (isAdd) {
      domainsAfter.add(targetDomainId);
    } else {
      domainsAfter.remove(targetDomainId);
    }
    return unchanged
        ? List.of()
        : dataProductRepository()
            .conflictingDataProducts(getDataProducts(ref.getId(), ref.getType()), domainsAfter);
  }

  private String buildDryRunImpactMessage(
      EntityReference ref,
      boolean inDomain,
      List<EntityReference> movedFrom,
      List<EntityReference> affectedDataProducts,
      boolean isAdd) {
    StringBuilder message = new StringBuilder();
    if (isAdd) {
      if (!movedFrom.isEmpty()) {
        message
            .append(ref.getType())
            .append(" '")
            .append(ref.getFullyQualifiedName())
            .append("' will be moved from domain '")
            .append(
                movedFrom.stream()
                    .map(EntityReference::getFullyQualifiedName)
                    .collect(Collectors.joining("', '")))
            .append("'.");
      } else if (inDomain) {
        message
            .append(ref.getType())
            .append(" '")
            .append(ref.getFullyQualifiedName())
            .append("' is already in this domain.");
      } else {
        message
            .append(ref.getType())
            .append(" '")
            .append(ref.getFullyQualifiedName())
            .append("' will be added to the domain.");
      }
      if (!affectedDataProducts.isEmpty()) {
        message.append(" The following data product relationships will be removed: ");
        message.append(
            affectedDataProducts.stream()
                .map(EntityReference::getFullyQualifiedName)
                .collect(Collectors.joining(", ")));
        message.append(".");
      }
    } else {
      message
          .append(ref.getType())
          .append(" '")
          .append(ref.getFullyQualifiedName())
          .append("' will be removed from the domain.");
      if (!affectedDataProducts.isEmpty()) {
        message.append(" The following data product relationships will also be removed: ");
        message.append(
            affectedDataProducts.stream()
                .map(EntityReference::getFullyQualifiedName)
                .collect(Collectors.joining(", ")));
        message.append(".");
      }
    }
    return message.toString();
  }

  @Override
  protected void entitySpecificCleanup(String deletedBy, Domain domain) {
    super.entitySpecificCleanup(deletedBy, domain);
    // Captured while the asset edges still exist; reconciled when the delete lifecycle closes.
    // Outside a cascade (the root, after its subtree is gone) only this domain is still deleting.
    DomainHardDeleteContext context = domainHardDeleteSubtree.get();
    List<EntityReference> assets =
        dataProductRepository()
            .assetsToReconcileAfterDomainDelete(
                domain.getFullyQualifiedName(),
                domain.getId(),
                context == null ? Set.of(domain.getId()) : context.deletingDomainIds);
    if (!assets.isEmpty()) {
      assetsToReconcileByDeletedDomain.get().put(domain.getId(), assets);
    }
  }

  @Override
  protected Runnable preparePostDeleteCleanup(List<Domain> domains) {
    final List<EntityReference> referencers =
        domains.stream()
            .flatMap(domain -> domainReferencers(domain.getId()).stream())
            .map(DomainRepository::toAssetReference)
            .distinct()
            .toList();
    return () -> {
      searchRepository.refreshTestResultScopesAfterDomainChange(referencers);
      searchRepository.reindexDataContractsForDomainSources(referencers);
    };
  }

  private List<CollectionDAO.EntityRelationshipRecord> domainReferencers(UUID domainId) {
    return daoCollection.relationshipDAO().findTo(domainId, DOMAIN, Relationship.HAS.ordinal());
  }

  private static EntityReference toAssetReference(CollectionDAO.EntityRelationshipRecord record) {
    return new EntityReference().withId(record.getId()).withType(record.getType());
  }

  @Override
  protected void postDelete(Domain entity, boolean hardDelete) {
    super.postDelete(entity, hardDelete);
    // Domain delete is hard and recursive, so a condition naming this domain or a sub-domain can
    // no longer match; leaving the name would also let a domain created later with the same name
    // fall under the old rule. See ADR:2026-10-30-deleted-policy-condition-references-become-false.
    if (hardDelete) {
      PolicyConditionUpdater.updateAllPolicyConditions(
          condition ->
              PolicyConditionUpdater.removeByPrefixFromCondition(
                  condition,
                  entity.getFullyQualifiedName(),
                  PolicyConditionUpdater.DOMAIN_FUNCTIONS));
    }
  }

  @Override
  protected void deleteChildren(UUID id, boolean recursive, boolean hardDelete, String updatedBy) {
    boolean rootDomainHardDelete = hardDelete && domainHardDeleteSubtree.get() == null;
    if (rootDomainHardDelete) {
      domainHardDeleteSubtree.set(
          new DomainHardDeleteContext(collectDomainSubtreeIds(List.of(id)), updatedBy));
    }
    try {
      super.deleteChildren(id, recursive, hardDelete, updatedBy);
    } finally {
      if (rootDomainHardDelete) {
        DomainHardDeleteContext context = domainHardDeleteSubtree.get();
        domainHardDeleteSubtree.remove();
        reindexDetachedDataProducts(context);
      }
    }
  }

  // Cached domains and defaultDomain are matched by FQN, so a same-named domain created later would
  // otherwise grant a former member its assets.
  @Override
  protected DeleteLifecycle beginDeleteLifecycle(
      Domain domain, String deletedBy, boolean hardDelete) {
    ChangeActor actor = ChangeActor.recorded(deletedBy, ImpersonationContext.getImpersonatedBy());
    DeleteLifecycle usersLifecycle = evictingUsersLifecycle(domain, deletedBy, hardDelete);
    // Evict the cached `domains` snapshot on every asset that HAS this domain. Runs before the
    // domain's edges are removed by cleanup()/deleteAll (hard) or marked soft-deleted, while the
    // HAS rows still exist — so the referencers can still be enumerated. Without it the NON_DELETED
    // cache-hit path keeps serving the deleted domain reference for the entity TTL (see
    // EntityRepository#getDomains). Sub-domains deleted through the cascade fan out themselves.
    // The list is captured here and re-evicted in close() — after the delete commits — to close
    // the window a racing reader has to repopulate the cache from the still-visible row after the
    // 500 ms EntityCacheRepair fires.
    List<CollectionDAO.EntityRelationshipRecord> domainAssets =
        EntityRepository.invalidateCacheForReferencersOf(
            daoCollection, domain.getId(), Entity.DOMAIN, Relationship.HAS);
    // Closes after the domain's edges are deleted (or the delete failed and will roll back), so
    // the assets captured in entitySpecificCleanup are reconciled against what they now inherit,
    // and the captured entry never outlives this delete.
    return () -> {
      try (usersLifecycle) {
        List<EntityReference> assets =
            assetsToReconcileByDeletedDomain.get().remove(domain.getId());
        if (assets != null) {
          dataProductRepository().reconcileAssetsOfDeletedDomain(assets, actor);
        }
      } finally {
        EntityRepository.invalidateCachesForReferencedEntities(domainAssets);
      }
    };
  }

  private DeleteLifecycle evictingUsersLifecycle(
      Domain domain, String deletedBy, boolean hardDelete) {
    // A sub-domain deleted through its parent's cascade is covered by the parent's lifecycle
    boolean cascaded = domainHardDeleteSubtree.get() != null;
    DeleteLifecycle parentLifecycle = super.beginDeleteLifecycle(domain, deletedBy, hardDelete);
    if (cascaded) {
      return parentLifecycle;
    }
    return () -> {
      try (parentLifecycle) {
        dropUserContextsNowAndEverywhereAfterCommit();
      }
    };
  }

  // Cached user contexts hold domain FQNs, which a rename or delete changes. This pod drops them
  // now; every pod drops them once the change commits, as a peer told earlier could reload the
  // old rows. See ADR:2026-10-13-domain-rename-or-delete-drops-every-cached-user-context
  private static void dropUserContextsNowAndEverywhereAfterCommit() {
    SubjectCache.invalidateAllUserContexts();
    PostCommitActionQueue.runOrDefer(SubjectCache::invalidateAllUserContextsEverywhere);
  }

  @Override
  protected Runnable enterBulkHardDeleteCascade(List<Domain> domains) {
    if (domainHardDeleteSubtree.get() != null) {
      return () -> {};
    }
    DomainHardDeleteContext context =
        new DomainHardDeleteContext(
            collectDomainSubtreeIds(domains.stream().map(Domain::getId).toList()), null);
    domainHardDeleteSubtree.set(context);
    return () -> {
      domainHardDeleteSubtree.remove();
      reindexDetachedDataProducts(context);
    };
  }

  @Override
  protected List<CollectionDAO.EntityRelationshipRecord> prepareChildrenForHardDeleteCascade(
      UUID parentId, List<CollectionDAO.EntityRelationshipRecord> children, String updatedBy) {
    List<String> dataProductIds =
        children.stream()
            .filter(child -> DATA_PRODUCT.equals(child.getType()))
            .map(child -> child.getId().toString())
            .distinct()
            .toList();
    if (dataProductIds.isEmpty()) {
      return children;
    }

    DomainHardDeleteContext context = requireContext();
    RetainedDataProductCascadePlan plan =
        retainedSharedDataProductCascadePlan(dataProductIds, context.deletingDomainIds);
    if (plan.retainedDataProductIds().isEmpty()) {
      return children;
    }
    detachRetainedDataProductsFromDeletingDomains(
        plan.retainedDataProductIds(), plan.deletingParentsByDataProduct(), context, updatedBy);

    return children.stream()
        .filter(
            child ->
                !DATA_PRODUCT.equals(child.getType())
                    || !plan.retainedDataProductIds().contains(child.getId()))
        .toList();
  }

  @Override
  protected List<CollectionDAO.EntityRelationshipObject> prepareChildrenForHardDeleteCascade(
      List<Domain> parents,
      List<CollectionDAO.EntityRelationshipObject> children,
      String updatedBy) {
    List<String> dataProductIds =
        children.stream()
            .filter(this::isDomainDataProductContainment)
            .map(CollectionDAO.EntityRelationshipObject::getToId)
            .distinct()
            .toList();
    if (dataProductIds.isEmpty()) {
      return children;
    }

    DomainHardDeleteContext context = requireContext();
    RetainedDataProductCascadePlan plan =
        retainedSharedDataProductCascadePlan(dataProductIds, context.deletingDomainIds);
    if (plan.retainedDataProductIds().isEmpty()) {
      return children;
    }
    detachRetainedDataProductsFromDeletingDomains(
        plan.retainedDataProductIds(), plan.deletingParentsByDataProduct(), context, updatedBy);

    return children.stream()
        .filter(
            child ->
                !isDomainDataProductContainment(child)
                    || !plan.retainedDataProductIds().contains(UUID.fromString(child.getToId())))
        .toList();
  }

  private boolean isDomainDataProductContainment(CollectionDAO.EntityRelationshipObject child) {
    return Relationship.CONTAINS.ordinal() == child.getRelation()
        && DOMAIN.equals(child.getFromEntity())
        && DATA_PRODUCT.equals(child.getToEntity());
  }

  private DomainHardDeleteContext requireContext() {
    DomainHardDeleteContext context = domainHardDeleteSubtree.get();
    if (context == null) {
      throw new IllegalStateException("Domain hard-delete subtree context is not initialized");
    }
    return context;
  }

  private Set<UUID> collectDomainSubtreeIds(List<UUID> rootIds) {
    Set<UUID> domainIds = new HashSet<>();
    ArrayDeque<UUID> queue = new ArrayDeque<>(rootIds);
    while (!queue.isEmpty()) {
      UUID domainId = queue.removeFirst();
      if (!domainIds.add(domainId)) {
        continue;
      }
      daoCollection
          .relationshipDAO()
          .findTo(domainId, DOMAIN, Relationship.CONTAINS.ordinal(), DOMAIN)
          .forEach(child -> queue.add(child.getId()));
    }
    return domainIds;
  }

  private RetainedDataProductCascadePlan retainedSharedDataProductCascadePlan(
      List<String> dataProductIds, Set<UUID> deletingDomainIds) {
    Map<UUID, List<UUID>> deletingParentsByDataProduct = new HashMap<>();
    Set<UUID> retainedDataProductIds = new HashSet<>();

    daoCollection
        .relationshipDAO()
        .findFromBatch(dataProductIds, Relationship.CONTAINS.ordinal(), DOMAIN, ALL)
        .forEach(
            relationship -> {
              UUID dataProductId = UUID.fromString(relationship.getToId());
              UUID domainId = UUID.fromString(relationship.getFromId());
              if (deletingDomainIds.contains(domainId)) {
                deletingParentsByDataProduct
                    .computeIfAbsent(dataProductId, id -> new ArrayList<>())
                    .add(domainId);
              } else {
                retainedDataProductIds.add(dataProductId);
              }
            });

    return new RetainedDataProductCascadePlan(retainedDataProductIds, deletingParentsByDataProduct);
  }

  private void detachRetainedDataProductsFromDeletingDomains(
      Set<UUID> retainedDataProductIds,
      Map<UUID, List<UUID>> deletingParentsByDataProduct,
      DomainHardDeleteContext context,
      String updatedBy) {
    DataProductRepository dataProductRepository =
        (DataProductRepository) Entity.getEntityRepository(DATA_PRODUCT);
    String detachUpdatedBy = updatedBy != null ? updatedBy : context.updatedBy;
    for (UUID dataProductId : retainedDataProductIds) {
      dataProductRepository.detachFromDeletingDomains(
          dataProductId, deletingParentsByDataProduct.get(dataProductId), detachUpdatedBy);
      context.dataProductsToReindex.add(dataProductId);
    }
  }

  private void reindexDetachedDataProducts(DomainHardDeleteContext context) {
    if (context != null && !context.dataProductsToReindex.isEmpty()) {
      DataProductRepository dataProductRepository =
          (DataProductRepository) Entity.getEntityRepository(DATA_PRODUCT);
      dataProductRepository.reindexAfterDomainDetach(context.dataProductsToReindex);
    }
  }

  @Override
  public EntityRepository<Domain>.EntityUpdater getUpdater(
      Domain original, Domain updated, Operation operation, ChangeSource changeSource) {
    return new DomainUpdater(original, updated, operation);
  }

  @Override
  public void restorePatchAttributes(Domain original, Domain updated) {
    super.restorePatchAttributes(original, updated);
    updated.withParent(original.getParent()); // Parent can't be changed
    updated.withChildren(original.getChildren()); // Children can't be changed
  }

  @Override
  protected Set<String> getNestedFqnEntityTypes() {
    return Set.of(DOMAIN);
  }

  @Override
  public void setFullyQualifiedName(Domain entity) {
    // Validate parent
    if (entity.getParent() == null) { // Top level domain
      entity.setFullyQualifiedName(FullyQualifiedName.build(entity.getName()));
    } else { // Sub domain
      EntityReference parent = entity.getParent();
      entity.setFullyQualifiedName(
          FullyQualifiedName.add(parent.getFullyQualifiedName(), entity.getName()));
    }
  }

  @Override
  protected EntityReference getParentReference(Domain entity) {
    return entity.getParent();
  }

  private EntityReference resolveParentRef(Domain entity) {
    // fromEntityType MUST be null here: the cache-aware container fast-path in the 5-arg
    // getFromEntityRef only engages for a type-agnostic CONTAINS lookup. Passing DOMAIN would be
    // "clearer" but would bypass the relationship-container cache entirely, defeating the warm-read
    // optimization. A domain's only CONTAINS parent is its parent domain, so the lookup is
    // unambiguous today; if another entity type is ever allowed to CONTAIN a domain, the container
    // cache contract itself (not just this call) would need revisiting.
    return getFromEntityRef(entity.getId(), DOMAIN, Relationship.CONTAINS, null, false);
  }

  @Override
  public EntityInterface<?> getParentEntity(Domain entity, String fields) {
    return entity.getParent() != null
        ? Entity.getEntity(entity.getParent(), fields, Include.NON_DELETED)
        : null;
  }

  public ResultList<EntityHierarchy> buildHierarchy(
      String fieldsParam, int limit, String directChildrenOf, int offset) {
    return buildHierarchy(fieldsParam, limit, directChildrenOf, offset, null);
  }

  public ResultList<EntityHierarchy> buildHierarchy(
      String fieldsParam,
      int limit,
      String directChildrenOf,
      int offset,
      SecurityContext securityContext) {
    fieldsParam = EntityUtil.addField(fieldsParam, Entity.FIELD_PARENT);
    Fields fields = getFields(fieldsParam);
    ListFilter filter = new ListFilter(null);
    filter.addQueryParam("directChildrenOf", directChildrenOf);
    filter.addQueryParam("offset", String.valueOf(offset));
    filter.addQueryParam("hierarchyFilter", "true"); // Enable hierarchy filtering
    if (securityContext != null) {
      EntityUtil.applyDomainSelfRestriction(securityContext, filter);
    }
    ResultList<Domain> resultList = listAfter(null, fields, filter, limit, null);
    List<Domain> domains = resultList.getData();

    List<EntityHierarchy> hierarchyList =
        domains.stream()
            .map(domain -> JsonUtils.readValue(JsonUtils.pojoToJson(domain), EntityHierarchy.class))
            .collect(Collectors.toList());

    int total =
        resultList.getPaging() != null ? resultList.getPaging().getTotal() : hierarchyList.size();
    return new ResultList<>(hierarchyList, null, null, total);
  }

  public class DomainUpdater extends EntityUpdater {
    private boolean renameProcessed = false;

    public DomainUpdater(Domain original, Domain updated, Operation operation) {
      super(original, updated, operation);
    }

    @Override
    protected void resetForRetryAttempt() {
      renameProcessed = false;
    }

    @Transaction
    @Override
    public void entitySpecificUpdate(boolean consolidatingChanges) {
      compareAndUpdate("name", () -> updateName(updated));
      compareAndUpdate(
          "domainType",
          () -> recordChange("domainType", original.getDomainType(), updated.getDomainType()));
      // A displayName change rewrites the domain reference embedded in every owned asset's cached
      // `domains` snapshot. Fan out so the next read rebuilds with the new displayName instead of
      // serving the frozen snapshot until the entity TTL. (A rename is handled in updateName, which
      // fans out for the domain and its descendants.) Idempotent across consolidation replays.
      if (!Objects.equals(original.getDisplayName(), updated.getDisplayName())) {
        invalidateDomainReferencers(updated.getId());
      }
    }

    private void updateName(Domain updated) {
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

      Domain existing = findByNameOrNull(updated.getName(), ALL);
      if (existing != null && !existing.getId().equals(updated.getId())) {
        throw new IllegalArgumentException(entityNameAlreadyExists(DOMAIN, updated.getName()));
      }

      LOG.info("Domain FQN changed from {} to {}", oldFqn, newFqn);

      // Drop cache entries for every descendant before we rewrite the DB: child domains and any
      // data product under this domain. Must happen BEFORE updateFqn so the descendant lookup
      // matches the old FQN prefix. The publish() fan-out handles peer instances.
      // Capture the descendants so the post-write pass can re-evict any entry a racing reader
      // re-populated with the pre-rename row between this call and the DAO updateFqn below.
      // The pass below runs after updateFqn but inside this transaction — see
      // EntityRepository.invalidateCacheForRenameCascade for the residual pre-commit window.
      List<EntityDAO.EntityIdFqnPair> renamedDomains =
          EntityRepository.invalidateCacheForRenameCascade(Entity.DOMAIN, oldFqn);
      List<EntityDAO.EntityIdFqnPair> renamedDataProducts =
          EntityRepository.invalidateCacheForRenameCascade(Entity.DATA_PRODUCT, oldFqn);

      // Update all child domains' FQNs and FQN hashes
      daoCollection.domainDAO().updateFqn(oldFqn, newFqn);

      // Update data products' FQNs under this domain
      daoCollection.dataProductDAO().updateFqn(oldFqn, newFqn);

      recordChange("name", FullyQualifiedName.unquoteName(oldFqn), updated.getName());
      updateEntityLinks(oldFqn, newFqn, updated);
      updateSearchIndexes(oldFqn, newFqn, updated);
      updateTagUsage(oldFqn, newFqn);
      // By prefix, so conditions naming a sub-domain follow their parent's rename.
      PolicyConditionUpdater.updateAllPolicyConditions(
          condition ->
              PolicyConditionUpdater.renamePrefixInCondition(
                  condition, oldFqn, newFqn, PolicyConditionUpdater.DOMAIN_FUNCTIONS));

      // Any asset (table/dashboard/...) that carries this domain in its `domains` reference
      // now has a stale FQN embedded in its cache. Invalidate them so next read rebuilds with
      // the new FQN. Covers both the renamed domain and every descendant domain we just bulk-
      // updated above.
      invalidateDomainReferencers(updated.getId());
      for (Domain child : getNestedDomains(updated)) {
        invalidateDomainReferencers(child.getId());
      }

      EntityRepository.finishInvalidateCacheForRenameCascade(Entity.DOMAIN, renamedDomains);
      EntityRepository.finishInvalidateCacheForRenameCascade(
          Entity.DATA_PRODUCT, renamedDataProducts);
      // The domains and data products below this one have new names of their own
      searchRepository.rewriteChunksOfRenamed(Entity.DOMAIN, idsOf(renamedDomains));
      searchRepository.rewriteChunksOfRenamed(Entity.DATA_PRODUCT, idsOf(renamedDataProducts));
      // Cached authorization contexts hold the old FQN that hasDomain() matches on
      dropUserContextsNowAndEverywhereAfterCommit();
    }

    private static List<UUID> idsOf(List<EntityDAO.EntityIdFqnPair> renamed) {
      return renamed.stream().map(pair -> pair.id).toList();
    }

    private void invalidateDomainReferencers(UUID domainId) {
      // Pull the referencer FQN from the relationship record JSON so the by-name cache variant
      // is evicted alongside the by-id one. Without it, GET-by-name for assets that embed this
      // domain would keep returning the stale domain reference until TTL.
      List<CollectionDAO.EntityRelationshipRecord> referencers = domainReferencers(domainId);
      for (CollectionDAO.EntityRelationshipRecord record : referencers) {
        EntityRepository.invalidateCacheForReferencedEntity(record);
      }
      searchRepository.refreshTestResultScopesAfterDomainChange(
          referencers.stream().map(DomainRepository::toAssetReference).toList());
    }

    private void updateEntityLinks(String oldFqn, String newFqn, Domain updated) {
      // Update field relationships for feed
      daoCollection.fieldRelationshipDAO().renameByToFQN(oldFqn, newFqn);

      ConversationRepository conversations = Entity.getConversationRepository();
      conversations.updateEntityReference(updated.getEntityReference(), oldFqn);

      // Update feed entity links for all child domains
      List<Domain> childDomains = getNestedDomains(updated);
      for (Domain child : childDomains) {
        String childNewFqn = child.getFullyQualifiedName();
        String childOldFqn = oldFqn + childNewFqn.substring(newFqn.length());
        conversations.updateEntityReference(child.getEntityReference(), childOldFqn);
      }
    }

    private void updateSearchIndexes(String oldFqn, String newFqn, Domain updated) {
      LOG.info(
          "Updating search indexes after renaming domain from {} to {} using bulk operations",
          oldFqn,
          newFqn);

      // Update parent domain in search index with new FQN
      Domain parentWithFields = get(null, updated.getId(), getFields("parent,owners,experts"));
      parentWithFields.setFullyQualifiedName(newFqn);
      parentWithFields.setName(updated.getName());
      searchRepository.updateEntityIndex(parentWithFields);

      // Bulk update all domain entities' FQNs and parent.fullyQualifiedName in search
      // index
      // This updates domain_search_index for all nested domains
      searchRepository.updateDomainFqnByPrefix(oldFqn, newFqn);
      LOG.info("Bulk updated all domain FQNs in search index from {} to {}", oldFqn, newFqn);

      // Bulk update all asset domain references across all indices via global alias
      // This updates the domains[].fullyQualifiedName field in all assets
      searchRepository.updateAssetDomainFqnByPrefix(oldFqn, newFqn);
      LOG.info(
          "Bulk updated all asset domain references in search index from {} to {}", oldFqn, newFqn);

      // Vector chunks keep their own copy of the domain names their access filter reads
      searchRepository.refreshChunkAccessAfterRename(
          Entity.DOMAIN, updated.getId(), oldFqn, newFqn);
    }

    private void updateTagUsage(String oldFqn, String newFqn) {
      // Update exact match for the domain itself
      daoCollection.tagUsageDAO().updateTargetFQNHash(oldFqn, newFqn);

      // Update prefix matches for child domains (subdomains)
      daoCollection
          .tagUsageDAO()
          .renameByTargetFQNHash(TagSource.CLASSIFICATION.ordinal(), oldFqn, newFqn);
      daoCollection
          .tagUsageDAO()
          .renameByTargetFQNHash(TagSource.GLOSSARY.ordinal(), oldFqn, newFqn);
    }
  }

  private List<Domain> getNestedDomains(Domain domain) {
    List<String> jsons = daoCollection.domainDAO().getNestedDomains(domain.getFullyQualifiedName());
    return JsonUtils.readObjects(jsons, Domain.class);
  }

  private Map<UUID, EntityReference> batchFetchParents(List<Domain> domains) {
    var parentsMap = new HashMap<UUID, EntityReference>();
    if (nullOrEmpty(domains)) {
      return parentsMap;
    }

    var records =
        daoCollection
            .relationshipDAO()
            .findFromBatch(entityListToStrings(domains), Relationship.CONTAINS.ordinal());

    List<UUID> parentIds =
        records.stream().map(record -> UUID.fromString(record.getFromId())).distinct().toList();
    // Resolve with ALL to match the single-read cache-aware path (getFromEntityRef resolves the
    // container with ALL), so entries this batch warms into the container cache are consistent
    // with what a subsequent single read expects. Domains don't support soft delete, so ALL and
    // NON_DELETED are equivalent here today.
    Map<UUID, EntityReference> parentRefsById =
        Entity.getEntityReferencesByIds(DOMAIN, parentIds, ALL).stream()
            .collect(Collectors.toMap(EntityReference::getId, Function.identity(), (a, b) -> a));

    CachedRelationshipDao containerCache =
        isCacheableEntityType(DOMAIN) ? CacheBundle.getCachedRelationshipDao() : null;
    records.forEach(
        record -> {
          var parentRef = parentRefsById.get(UUID.fromString(record.getFromId()));
          if (parentRef != null) {
            UUID childId = UUID.fromString(record.getToId());
            parentsMap.put(childId, parentRef);
            // Warm the container cache so a later single read of this domain hits the cache
            // instead of the DB. The batch resolves the same CONTAINS parent that the 5-arg
            // getFromEntityRef caches; no-op when distributed caching is disabled.
            if (containerCache != null) {
              containerCache.putContainer(
                  DOMAIN, childId, Relationship.CONTAINS.ordinal(), parentRef);
            }
          }
        });

    return parentsMap;
  }

  private Map<UUID, List<EntityReference>> batchFetchExperts(List<Domain> domains) {
    var expertsMap = new HashMap<UUID, List<EntityReference>>();
    if (domains == null || domains.isEmpty()) {
      return expertsMap;
    }

    domains.forEach(domain -> expertsMap.put(domain.getId(), new ArrayList<>()));

    var records =
        daoCollection
            .relationshipDAO()
            .findToBatch(entityListToStrings(domains), Relationship.EXPERT.ordinal(), Entity.USER);

    List<UUID> expertIds =
        records.stream().map(r -> UUID.fromString(r.getToId())).distinct().toList();
    Map<UUID, EntityReference> expertRefsById =
        Entity.getEntityReferencesByIds(Entity.USER, expertIds, Include.NON_DELETED).stream()
            .collect(Collectors.toMap(EntityReference::getId, Function.identity(), (a, b) -> a));

    records.forEach(
        record -> {
          var domainId = UUID.fromString(record.getFromId());
          var expertRef = expertRefsById.get(UUID.fromString(record.getToId()));
          if (expertRef != null) {
            expertsMap.get(domainId).add(expertRef);
          }
        });

    return expertsMap;
  }
}
