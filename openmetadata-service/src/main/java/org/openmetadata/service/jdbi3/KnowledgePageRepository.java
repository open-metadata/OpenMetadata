package org.openmetadata.service.jdbi3;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.schema.type.EventType.ENTITY_FIELDS_CHANGED;
import static org.openmetadata.schema.type.Relationship.EDITED_BY;
import static org.openmetadata.schema.type.Relationship.HAS;
import static org.openmetadata.schema.type.Relationship.RELATED_TO;
import static org.openmetadata.service.Entity.FIELD_DOMAINS;
import static org.openmetadata.service.Entity.FIELD_PARENT;
import static org.openmetadata.service.Entity.USER;
import static org.openmetadata.service.Entity.getEntity;
import static org.openmetadata.service.Entity.getEntityReferencesByIds;
import static org.openmetadata.service.context.center.MemoryExtractionState.NEVER_EXTRACTED;
import static org.openmetadata.service.util.EntityUtil.entityReferenceMatch;
import static org.openmetadata.service.util.EntityUtil.getId;

import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import jakarta.ws.rs.core.UriInfo;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.sqlobject.transaction.Transaction;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.attachments.Asset;
import org.openmetadata.schema.attachments.AssetType;
import org.openmetadata.schema.entity.data.Article;
import org.openmetadata.schema.entity.data.Page;
import org.openmetadata.schema.entity.data.PageHierarchy;
import org.openmetadata.schema.entity.data.PageProcessingStatus;
import org.openmetadata.schema.entity.data.PageType;
import org.openmetadata.schema.entity.data.QuickLink;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.type.change.ChangeSource;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.authoring.CatalogItems;
import org.openmetadata.service.authoring.ContentDraftService;
import org.openmetadata.service.context.center.AiProviderHolder;
import org.openmetadata.service.context.center.MemoryExtractionState;
import org.openmetadata.service.context.center.MemorySourceLifecycle;
import org.openmetadata.service.context.center.PageContextProcessingEngine;
import org.openmetadata.service.context.center.PageContextProcessingEngineHolder;
import org.openmetadata.service.exception.PreconditionFailedException;
import org.openmetadata.service.llm.LLMClientHolder;
import org.openmetadata.service.resources.knowledge.KnowledgePageResource;
import org.openmetadata.service.search.PropagationDescriptor;
import org.openmetadata.service.search.SearchSortFilter;
import org.openmetadata.service.search.vector.PageBodyTextContributor;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.ChangeActor;
import org.openmetadata.service.security.DefaultAuthorizer;
import org.openmetadata.service.security.ViewPermissionFilter;
import org.openmetadata.service.security.listaccess.AccessScope;
import org.openmetadata.service.security.policyevaluator.ResourceContext;
import org.openmetadata.service.security.policyevaluator.RowDecisionGate;
import org.openmetadata.service.security.policyevaluator.SubjectContext;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.EntityUtil.RelationIncludes;
import org.openmetadata.service.util.FullyQualifiedName;
import org.openmetadata.service.util.PostCommitActionQueue;
import org.openmetadata.service.util.RestUtil;

@Slf4j
@Repository
public class KnowledgePageRepository extends EntityRepository<Page> {
  public static final String KNOWLEDGE_PAGE_ENTITY = "page";

  static {
    PageBodyTextContributor.INSTANCE.register();
  }

  private static final String KNOWLEDGE_PATCH_FIELDS = "page,relatedEntities,parent,children";
  private static final String KNOWLEDGE_UPDATE_FIELDS = "page,relatedEntities,parent,children";
  public static final String RELATED_ENTITIES = "relatedEntities";
  public static final String EDITORS = "editors";
  public static final String MEMORY_COUNT = "memoryCount";
  public static final String KNOWLEDGE_PAGE_TERM_SEARCH_INDEX = "page";
  private final CollectionDAO.KnowledgePageDAO daoExtension;
  private final CollectionDAO.AssetDAO assetDAO;

  /**
   * IMPORTANT: relatedEntities excludes domains and dataProducts as they use the HAS relationship
   * and are managed separately in EntityRepository. Always use filterOutDomainsAndDataProducts()
   * when working with relatedEntities to prevent duplicate assignments.
   */
  public KnowledgePageRepository(Jdbi jdbi) {
    super(
        KnowledgePageResource.COLLECTION_PATH,
        KNOWLEDGE_PAGE_ENTITY,
        Page.class,
        (jdbi.onDemand(CollectionDAO.class)).knowledgePageDAO(),
        KNOWLEDGE_PATCH_FIELDS,
        KNOWLEDGE_UPDATE_FIELDS);
    supportsSearch = true;
    approvalTaskReviewsEntityStatus = true;
    // NOTE: SearchIndexFactory registration handled by OpenMetadata core
    this.daoExtension = jdbi.onDemand(CollectionDAO.class).knowledgePageDAO();
    this.assetDAO = jdbi.onDemand(CollectionDAO.class).assetDAO();
    fieldFetchers.put(NEVER_EXTRACTED, this::fetchAndSetNeverExtracted);
  }

  @Override
  public List<PropagationDescriptor> getSearchPropagationDescriptors() {
    List<PropagationDescriptor> descriptors =
        new ArrayList<>(super.getSearchPropagationDescriptors());
    descriptors.add(
        new PropagationDescriptor(
            "parent", PropagationDescriptor.PropagationType.ENTITY_REFERENCE, null));
    return descriptors;
  }

  @Override
  public void setFields(
      Page knowledgePage, EntityUtil.Fields fields, RelationIncludes relationIncludes) {
    knowledgePage.setRelatedEntities(
        fields.contains(RELATED_ENTITIES)
            ? getRelatedEntities(knowledgePage)
            : knowledgePage.getRelatedEntities());
    knowledgePage.setEditors(
        fields.contains(EDITORS) ? getEditors(knowledgePage) : knowledgePage.getEditors());
    knowledgePage.setParent(
        fields.contains(FIELD_PARENT) ? getParent(knowledgePage) : knowledgePage.getParent());
    knowledgePage.setChildren(
        fields.contains("children") ? getChildren(knowledgePage) : knowledgePage.getChildren());
    if (fields.contains(MEMORY_COUNT)) {
      knowledgePage.setMemoryCount(
          findTo(
                  knowledgePage.getId(),
                  KNOWLEDGE_PAGE_ENTITY,
                  Relationship.MENTIONED_IN,
                  Entity.CONTEXT_MEMORY)
              .size());
    }
    fetchAndSetNeverExtracted(List.of(knowledgePage), fields);
    if (knowledgePage.getPageType().equals(PageType.ARTICLE)) {
      Article article = new Article();
      if (knowledgePage.getPage() != null) {
        article = JsonUtils.convertValue(knowledgePage.getPage(), Article.class);
      }
      article.setRelatedArticles(
          fields.contains(RELATED_ENTITIES)
              ? getRelatedArticles(knowledgePage)
              : article.getRelatedArticles());
      knowledgePage.setPage(article);
      knowledgePage.setAttachments(
          fields.contains("attachments")
              ? getAttachments(knowledgePage)
              : knowledgePage.getAttachments());
    }
  }

  @Override
  public void setFieldsInBulk(EntityUtil.Fields fields, List<Page> entities) {
    if (nullOrEmpty(entities)) {
      return;
    }
    fetchAndSetParents(entities, fields);
    fetchAndSetRelatedEntities(entities, fields);
    fetchAndSetEditors(entities, fields);
    fetchAndSetMemoryCounts(entities, fields);
    fetchAndSetFields(entities, fields);
    setInheritedFields(entities, fields);
    for (Page entity : entities) {
      setArticleFields(entity, fields);
      clearFieldsInternal(entity, fields);
    }
  }

  /**
   * Batched memoryCount so a list response carries the same count a single GET does; the
   * per-entity path in setFields would be one query per page here.
   */
  private void fetchAndSetMemoryCounts(List<Page> entities, EntityUtil.Fields fields) {
    if (!fields.contains(MEMORY_COUNT)) {
      return;
    }
    Map<UUID, Integer> countsByPageId =
        MemoryCountFetcher.countByEntityId(
            daoCollection, entityListToStrings(entities), KNOWLEDGE_PAGE_ENTITY);
    entities.forEach(page -> page.setMemoryCount(countsByPageId.getOrDefault(page.getId(), 0)));
  }

  private void fetchAndSetNeverExtracted(List<Page> pages, EntityUtil.Fields fields) {
    if (fields.contains(NEVER_EXTRACTED)) {
      pages.forEach(page -> page.setNeverExtracted(MemoryExtractionState.neverExtracted(page)));
    }
  }

  private void fetchAndSetParents(List<Page> entities, EntityUtil.Fields fields) {
    if (!fields.contains(FIELD_PARENT)) {
      return;
    }
    Map<UUID, EntityReference> parentByPageId = batchFetchParents(entities);
    entities.forEach(page -> page.setParent(parentByPageId.get(page.getId())));
  }

  private Map<UUID, EntityReference> batchFetchParents(List<Page> entities) {
    Map<UUID, EntityReference> parentByPageId = new HashMap<>();
    List<CollectionDAO.EntityRelationshipObject> records =
        daoCollection
            .relationshipDAO()
            .findFromBatch(
                entityListToStrings(entities),
                Relationship.CONTAINS.ordinal(),
                KNOWLEDGE_PAGE_ENTITY,
                Include.NON_DELETED);
    Map<UUID, EntityReference> refById = new HashMap<>();
    for (CollectionDAO.EntityRelationshipObject record : records) {
      UUID pageId = UUID.fromString(record.getToId());
      UUID parentId = UUID.fromString(record.getFromId());
      EntityReference ref =
          refById.computeIfAbsent(
              parentId,
              id -> Entity.getEntityReferenceById(KNOWLEDGE_PAGE_ENTITY, id, Include.ALL));
      parentByPageId.put(pageId, ref);
    }
    return parentByPageId;
  }

  private void fetchAndSetRelatedEntities(List<Page> entities, EntityUtil.Fields fields) {
    if (!fields.contains(RELATED_ENTITIES)) {
      return;
    }
    Map<UUID, List<EntityReference>> relatedByPageId = batchFetchRelatedEntities(entities);
    entities.forEach(
        page ->
            page.setRelatedEntities(
                relatedByPageId.getOrDefault(page.getId(), Collections.emptyList())));
  }

  private Map<UUID, List<EntityReference>> batchFetchRelatedEntities(List<Page> entities) {
    Map<UUID, List<EntityReference>> relatedByPageId = new HashMap<>();
    List<CollectionDAO.EntityRelationshipObject> records =
        daoCollection
            .relationshipDAO()
            .findFromBatch(entityListToStrings(entities), HAS.ordinal(), Include.NON_DELETED);
    Map<String, EntityReference> refById = resolveReferencesByType(records);
    for (CollectionDAO.EntityRelationshipObject record : records) {
      EntityReference ref = refById.get(record.getFromId());
      if (ref == null || isDomainOrDataProduct(ref)) {
        continue;
      }
      relatedByPageId
          .computeIfAbsent(UUID.fromString(record.getToId()), id -> new ArrayList<>())
          .add(ref);
    }
    relatedByPageId.values().forEach(refs -> refs.sort(EntityUtil.compareEntityReference));
    return relatedByPageId;
  }

  private Map<String, EntityReference> resolveReferencesByType(
      List<CollectionDAO.EntityRelationshipObject> records) {
    Map<String, Set<UUID>> idsByType = new HashMap<>();
    for (CollectionDAO.EntityRelationshipObject record : records) {
      String fromType = record.getFromEntity();
      // Skip types that have no repository (e.g. search-index-only pseudo-types such as
      // tableColumn): resolving them throws EntityNotFoundException, and a single stray
      // relationship row would otherwise fail the whole list response.
      if (!Entity.hasEntityRepository(fromType)) {
        continue;
      }
      idsByType
          .computeIfAbsent(fromType, type -> new HashSet<>())
          .add(UUID.fromString(record.getFromId()));
    }
    Map<String, EntityReference> refById = new HashMap<>();
    idsByType.forEach(
        (type, ids) ->
            getEntityReferencesByIds(type, new ArrayList<>(ids), Include.NON_DELETED)
                .forEach(ref -> refById.put(ref.getId().toString(), ref)));
    return refById;
  }

  private boolean isDomainOrDataProduct(EntityReference ref) {
    return Entity.DOMAIN.equals(ref.getType()) || Entity.DATA_PRODUCT.equals(ref.getType());
  }

  private void fetchAndSetEditors(List<Page> entities, EntityUtil.Fields fields) {
    if (!fields.contains(EDITORS)) {
      return;
    }
    Map<UUID, List<EntityReference>> editorsByPageId = batchFetchEditors(entities);
    entities.forEach(
        page ->
            page.setEditors(editorsByPageId.getOrDefault(page.getId(), Collections.emptyList())));
  }

  private Map<UUID, List<EntityReference>> batchFetchEditors(List<Page> entities) {
    Map<UUID, List<EntityReference>> editorsByPageId = new HashMap<>();
    List<CollectionDAO.EntityRelationshipObject> records =
        daoCollection
            .relationshipDAO()
            .findToBatch(
                entityListToStrings(entities),
                KNOWLEDGE_PAGE_ENTITY,
                USER,
                EDITED_BY.ordinal(),
                Include.NON_DELETED);
    Map<String, EntityReference> refById = new HashMap<>();
    getEntityReferencesByIds(
            USER,
            records.stream().map(r -> UUID.fromString(r.getToId())).distinct().toList(),
            Include.NON_DELETED)
        .forEach(ref -> refById.put(ref.getId().toString(), ref));
    for (CollectionDAO.EntityRelationshipObject record : records) {
      EntityReference ref = refById.get(record.getToId());
      if (ref != null) {
        editorsByPageId
            .computeIfAbsent(UUID.fromString(record.getFromId()), id -> new ArrayList<>())
            .add(ref);
      }
    }
    return editorsByPageId;
  }

  private void setArticleFields(Page knowledgePage, EntityUtil.Fields fields) {
    if (!PageType.ARTICLE.equals(knowledgePage.getPageType())) {
      return;
    }
    Article article = new Article();
    if (knowledgePage.getPage() != null) {
      article = JsonUtils.convertValue(knowledgePage.getPage(), Article.class);
    }
    article.setRelatedArticles(
        fields.contains(RELATED_ENTITIES)
            ? getRelatedArticles(knowledgePage)
            : article.getRelatedArticles());
    knowledgePage.setPage(article);
    knowledgePage.setAttachments(
        fields.contains("attachments")
            ? getAttachments(knowledgePage)
            : knowledgePage.getAttachments());
  }

  @Override
  protected Set<String> getNestedFqnEntityTypes() {
    return Set.of(Entity.PAGE);
  }

  /** A top-level page's FQN is its bare name, dots included. */
  @Override
  protected boolean nestsUnderUnrelatedFqns() {
    return true;
  }

  @Override
  public void setFullyQualifiedName(Page page) {
    if (page.getParent() == null) {
      page.setFullyQualifiedName(page.getName());
    } else {
      EntityReference parent = page.getParent();
      Page parentPage = Entity.getEntity(parent, "", Include.ALL);
      page.setFullyQualifiedName(
          FullyQualifiedName.add(parentPage.getFullyQualifiedName(), page.getName()));
    }
  }

  /** Names the container a create is authorized against. */
  @Override
  public EntityInterface<?> getParentEntity(Page page, String fields) {
    return page.getParent() == null
        ? null
        : Entity.getEntity(page.getParent(), fields, Include.ALL);
  }

  /** Domains are written, not inherited: one without a domain is open to everyone. */
  @Override
  protected boolean requiresParentForInheritance(Page page, EntityUtil.Fields fields) {
    return false;
  }

  @Override
  public void restorePatchAttributes(Page original, Page updated) {
    // Patch can't update Children
    super.restorePatchAttributes(original, updated);
    updated.withChildren(original.getChildren());
    if (hasMoved(original, updated)) {
      ContainerDomains.assign(updated, updated.getParent());
    }
  }

  private static boolean hasMoved(Page original, Page updated) {
    return !Objects.equals(getId(original.getParent()), getId(updated.getParent()));
  }

  private List<EntityReference> filterOutDomainsAndDataProducts(List<EntityReference> entities) {
    if (nullOrEmpty(entities)) {
      return Collections.emptyList();
    }
    return entities.stream()
        .filter(
            ref ->
                !Entity.DOMAIN.equals(ref.getType()) && !Entity.DATA_PRODUCT.equals(ref.getType()))
        .collect(Collectors.toList());
  }

  private List<EntityReference> getRelatedEntities(Page entity) {
    if (entity == null) {
      return Collections.emptyList();
    }
    List<EntityReference> allRelated = findFrom(entity.getId(), KNOWLEDGE_PAGE_ENTITY, HAS, null);
    return filterOutDomainsAndDataProducts(allRelated);
  }

  private List<EntityReference> getEditors(Page entity) {
    return entity == null
        ? Collections.emptyList()
        : findTo(entity.getId(), KNOWLEDGE_PAGE_ENTITY, EDITED_BY, USER);
  }

  private List<EntityReference> getRelatedArticles(Page entity) {
    return findFrom(entity.getId(), KNOWLEDGE_PAGE_ENTITY, RELATED_TO, KNOWLEDGE_PAGE_ENTITY);
  }

  private List<Asset> getAttachments(Page page) {
    List<String> json =
        assetDAO.getByFqnExact(AssetType.External.value(), page.getFullyQualifiedName());
    if (json == null || json.isEmpty()) {
      return Collections.emptyList();
    }
    return JsonUtils.readObjects(json, Asset.class);
  }

  @Override
  protected List<EntityReference> getChildren(Page knowledgePage) {
    return findTo(
        knowledgePage.getId(),
        KNOWLEDGE_PAGE_ENTITY,
        Relationship.PARENT_OF,
        KNOWLEDGE_PAGE_ENTITY);
  }

  @Override
  public void clearFields(Page entity, EntityUtil.Fields fields) {
    entity.withRelatedEntities(
        fields.contains(RELATED_ENTITIES) ? entity.getRelatedEntities() : null);
    entity.withEditors(fields.contains(EDITORS) ? entity.getEditors() : null);
    entity.setParent(fields.contains(FIELD_PARENT) ? entity.getParent() : null);
    entity.setChildren(fields.contains("children") ? entity.getChildren() : null);
    if (!fields.contains(MEMORY_COUNT)) {
      entity.setMemoryCount(null);
    }
    if (!fields.contains(NEVER_EXTRACTED)) {
      entity.setNeverExtracted(null);
    }
    if (entity.getPageType().equals(PageType.ARTICLE)) {
      Article article = new Article();
      if (entity.getPage() != null) {
        article = JsonUtils.convertValue(entity.getPage(), Article.class);
      }
      article.withRelatedArticles(
          fields.contains(RELATED_ENTITIES) ? article.getRelatedArticles() : null);
      entity.withPage(article);
    }
  }

  @Override
  public void prepare(Page knowledgePage, boolean update) {
    resolveParent(knowledgePage);
    if (!update) {
      requireLive(knowledgePage.getParent());
      ContainerDomains.assign(knowledgePage, knowledgePage.getParent());
    }
    prepareFolder(knowledgePage);
    linkShownItems(knowledgePage);

    // Validate Related Entities
    List<EntityReference> relatedEntities = knowledgePage.getRelatedEntities();
    if (!nullOrEmpty(relatedEntities)) {
      List<EntityReference> filtered = filterOutDomainsAndDataProducts(relatedEntities);
      knowledgePage.withRelatedEntities(filtered);
    }
    // Capture the return so unresolvable refs (e.g. search-index-only pseudo-types such as
    // tableColumn) are dropped before they are stored — otherwise they persist as HAS rows and
    // fail every later read that resolves them via getEntityRepository.
    knowledgePage.withRelatedEntities(
        EntityUtil.populateEntityReferences(knowledgePage.getRelatedEntities()));

    if (knowledgePage.getPageType().equals(PageType.ARTICLE)) {
      Article article = JsonUtils.convertValue(knowledgePage.getPage(), Article.class);

      // Validate Related Articles
      EntityUtil.populateEntityReferences(article.getRelatedArticles());

      knowledgePage.setPage(article);

      // A new article with a body queues extraction in postCreate; stamp Queued in this same create
      // so the status is persisted atomically rather than through a racing out-of-band write.
      if (!update && !nullOrEmpty(knowledgePage.getDescription()) && isExtractionEnabled()) {
        knowledgePage.setProcessingStatus(PageProcessingStatus.Queued);
      }
    }
  }

  /**
   * Makes what an article shows in its live blocks part of its data assets, so that a table, metric
   * or term can say which articles show it. Taking a block out leaves the link, because the same
   * asset may have been added by hand.
   */
  private static void linkShownItems(Page page) {
    List<EntityReference> assets = listOrEmpty(page.getRelatedEntities());
    Set<UUID> linked = assets.stream().map(EntityReference::getId).collect(Collectors.toSet());
    List<EntityReference> added =
        page.getPageType() == PageType.ARTICLE
            ? CatalogItems.shownIn(page.getDescription()).stream()
                .filter(item -> !linked.contains(item.getId()))
                .toList()
            : List.of();
    if (!added.isEmpty()) {
      page.setRelatedEntities(Stream.concat(assets.stream(), added.stream()).toList());
    }
  }

  /**
   * storeRelationships reads parent.getId() directly, so a parent given by name alone would write a
   * CONTAINS row with a null id and the page would lose its parent. One given by id alone would be
   * indexed as it is, and lists would have no name to show for it.
   */
  private void resolveParent(Page knowledgePage) {
    EntityReference parent = knowledgePage.getParent();
    if (parent != null && (parent.getId() == null || parent.getFullyQualifiedName() == null)) {
      Include include = parent.getId() == null ? Include.NON_DELETED : Include.ALL;
      knowledgePage.withParent(Entity.getEntityReference(parent, include));
    }
  }

  /**
   * Checked before anything is moved. A page placed under itself or under a page it holds would be
   * cut off from the tree, and archiving or deleting it would never end.
   */
  private void requirePossibleMove(Page original, Page updated) {
    EntityReference parent = updated.getParent();
    if (parent != null && hasMoved(original, updated)) {
      requireLive(parent);
      if (isSameOrUnder(parent.getId(), original.getId())) {
        throw new IllegalArgumentException(
            String.format(
                "Page '%s' cannot be moved under itself or a page inside it.",
                original.getFullyQualifiedName()));
      }
    }
  }

  private boolean isSameOrUnder(UUID pageId, UUID containerId) {
    Set<UUID> seen = new HashSet<>();
    UUID current = pageId;
    while (current != null && !current.equals(containerId) && seen.add(current)) {
      current = parentIdOf(current);
    }
    return containerId.equals(current);
  }

  private UUID parentIdOf(UUID pageId) {
    return daoCollection
        .relationshipDAO()
        .findFrom(
            pageId, KNOWLEDGE_PAGE_ENTITY, Relationship.CONTAINS.ordinal(), KNOWLEDGE_PAGE_ENTITY)
        .stream()
        .map(CollectionDAO.EntityRelationshipRecord::getId)
        .findFirst()
        .orElse(null);
  }

  /** What an archived page holds is archived with it, so nothing live may be put there. */
  private void requireLive(EntityReference parent) {
    if (parent != null && isArchived(parent)) {
      throw new IllegalArgumentException(
          "The parent page is archived. Restore it before putting pages in it.");
    }
  }

  /** A page restored on its own under an archived one would be live but missing from the tree. */
  @Override
  public void validateRestore(UUID pageId) {
    super.validateRestore(pageId);
    UUID parentId = parentIdOf(pageId);
    if (parentId != null
        && isArchived(new EntityReference().withId(parentId).withType(KNOWLEDGE_PAGE_ENTITY))) {
      throw new IllegalArgumentException(
          "The page this one is in is archived. Restore that page first.");
    }
  }

  /** A PUT to an archived page restores it as well. */
  @Override
  protected void validateBeforeRestore(Page original, Page updated) {
    validateRestore(original.getId());
  }

  private static boolean isArchived(EntityReference page) {
    Page stored = Entity.getEntity(page, "", Include.ALL);
    return Boolean.TRUE.equals(stored.getDeleted());
  }

  /**
   * A folder only holds pages: it carries an empty payload and sits at the top level or inside
   * another folder, never under an article or a quick link.
   */
  private void prepareFolder(Page knowledgePage) {
    if (PageType.FOLDER.equals(knowledgePage.getPageType())) {
      if (knowledgePage.getPage() == null) {
        knowledgePage.setPage(new HashMap<String, Object>());
      }
      EntityReference parent = knowledgePage.getParent();
      if (parent != null && !isFolder(parent)) {
        throw new IllegalArgumentException(
            String.format(
                "Folder '%s' can only be placed at the top level or inside another folder, not under page '%s'.",
                knowledgePage.getName(), parent.getFullyQualifiedName()));
      }
    }
  }

  private boolean isFolder(EntityReference pageReference) {
    return PageType.FOLDER.equals(find(pageReference.getId(), Include.NON_DELETED).getPageType());
  }

  public ResultList<PageHierarchy> getHierarchyWithSearch(
      String parent,
      PageType pageType,
      SearchSortFilter sortFilter,
      int offset,
      int limit,
      SubjectContext caller) {
    String pageTypeValue = pageType != null ? pageType.value() : null;
    return searchRepository
        .getSearchClient()
        .listPageHierarchy(
            parent, pageTypeValue, sortFilter, offset, limit, AccessScope.forUser(caller));
  }

  public ResultList<PageHierarchy> getHierarchyWithSearchForActivePage(
      String activeFqn,
      PageType pageType,
      SearchSortFilter sortFilter,
      int offset,
      int limit,
      SubjectContext caller) {
    String pageTypeValue = pageType != null ? pageType.value() : null;
    return searchRepository
        .getSearchClient()
        .listPageHierarchyForActivePage(
            activeFqn, pageTypeValue, sortFilter, offset, limit, AccessScope.forUser(caller));
  }

  public List<PageHierarchy> listHierarchy(
      ListFilter filter, int limit, SecurityContext securityContext, Authorizer authorizer) {
    List<PageHierarchy> pageHierarchyList = new ArrayList<>();
    // Each page is checked only when a rule could refuse one the listing's check allowed.
    boolean rowsMayDiffer =
        RowDecisionGate.mayDiffer(
            DefaultAuthorizer.getSubjectContext(securityContext),
            Entity.PAGE,
            List.of(MetadataOperation.VIEW_BASIC));
    EntityUtil.Fields fields = getFields("parent,children");
    if (rowsMayDiffer) {
      fields = ResourceContext.authorizationFields(this, fields);
    }

    List<Page> pages = listAfter(null, fields, filter, limit, null).getData();
    if (rowsMayDiffer) {
      // Built from the pages the caller may view, so the tree and its child counts match what
      // opens.
      pages =
          new ViewPermissionFilter(authorizer)
              .retainPermitted(
                  securityContext, Entity.PAGE, this, pages, List.of(MetadataOperation.VIEW_BASIC));
    }
    Map<UUID, Page> lookUp = pages.stream().collect(Collectors.toMap(Page::getId, p -> p));
    List<Page> topLevelPages = pages.stream().filter(p -> p.getParent() == null).toList();

    for (Page page : topLevelPages) {
      pageHierarchyList.add(getHierarchy(lookUp, page));
    }

    return pageHierarchyList;
  }

  public PageHierarchy getHierarchy(Map<UUID, Page> lookUp, Page topLevelPage) {
    PageHierarchy topLevelHierarchy = getPageHierarchy(topLevelPage);
    int childrenCount = countChildren(lookUp, topLevelPage);
    topLevelHierarchy.withChildrenCount(childrenCount);
    return topLevelHierarchy;
  }

  private int countChildren(Map<UUID, Page> lookUp, Page parentPage) {
    int childCount = 0;
    // For each child reference, we check if the page exists in the lookup map
    for (EntityReference childRef : listOrEmpty(parentPage.getChildren())) {
      Page childPage = lookUp.get(childRef.getId());
      if (childPage != null) {
        childCount++;
      }
    }
    return childCount;
  }

  private PageHierarchy getPageHierarchy(Page page) {
    // Build a PageHierarchy object from the given Page object
    return new PageHierarchy()
        .withId(page.getId())
        .withPageType(page.getPageType())
        .withName(page.getName())
        .withDisplayName(page.getDisplayName())
        .withHref(page.getHref())
        .withFullyQualifiedName(page.getFullyQualifiedName())
        .withDescription(page.getDescription());
  }

  /**
   * editors is derived from EDITED_BY relationships, so it must never reach the stored json.
   * storeEntity() nulls relatedEntities, parent and children before store(), which mirrors
   * KNOWLEDGE_PATCH_FIELDS -- editors is absent from that list, so today it happens to be null at
   * store time and nothing persists it. That is a coincidence of the field list rather than a
   * guarantee: adding editors to the patch or update fields would start writing a snapshot of the
   * relationship into the entity json, where setFields would then serve it back to any caller that
   * did not ask for the field. neverExtracted is derived from the page's own state on every read.
   */
  @Override
  protected List<String> getFieldsStrippedFromStorageJson() {
    return List.of(EDITORS, NEVER_EXTRACTED);
  }

  @Override
  protected List<String> getFieldsHiddenFromHistory() {
    return List.of(NEVER_EXTRACTED);
  }

  @Override
  public void storeEntity(Page knowledgePage, boolean update) {
    // Related Entities
    List<EntityReference> relatedEntities = knowledgePage.getRelatedEntities();
    EntityReference parent = knowledgePage.getParent();
    List<EntityReference> children = knowledgePage.getChildren();
    knowledgePage.withRelatedEntities(null).withParent(null).withChildren(null);

    if (knowledgePage.getPageType().equals(PageType.ARTICLE)) {
      Article article = JsonUtils.convertValue(knowledgePage.getPage(), Article.class);
      List<EntityReference> relatedArticles = article.getRelatedArticles();
      article.withRelatedArticles(null);
      store(knowledgePage, update);
      article.withRelatedArticles(relatedArticles);
      knowledgePage.withRelatedEntities(relatedEntities).withParent(parent).withChildren(children);
      return;
    }

    store(knowledgePage, update);
    knowledgePage.withRelatedEntities(relatedEntities).withParent(parent).withChildren(children);
  }

  @Override
  protected void storeEntityWithVersion(
      Page page, boolean update, Double expectedVersion, Long expectedUpdatedAt) {
    Page stored =
        JsonUtils.deepCopy(page, Page.class)
            .withRelatedEntities(null)
            .withParent(null)
            .withChildren(null);
    if (stored.getPageType() == PageType.ARTICLE) {
      stored.setPage(
          JsonUtils.convertValue(stored.getPage(), Article.class).withRelatedArticles(null));
    }
    if (expectedUpdatedAt == null) {
      store(stored, update, expectedVersion);
    } else {
      int updatedRows =
          daoExtension.updateWithVersionAndTimestamp(
              stored.getId().toString(),
              stored.getFullyQualifiedName(),
              serializeForStorage(stored),
              expectedVersion.toString(),
              expectedUpdatedAt);
      if (updatedRows == 0) {
        throw new PreconditionFailedException(
            "The entity has been modified by another user. Please refresh and retry.");
      }
      invalidate(page);
    }
  }

  @Override
  public void storeRelationships(Page knowledgePage) {
    // Add Parent for this entity
    if (knowledgePage.getParent() != null) {
      addRelationship(
          knowledgePage.getParent().getId(),
          knowledgePage.getId(),
          KNOWLEDGE_PAGE_ENTITY,
          KNOWLEDGE_PAGE_ENTITY,
          Relationship.CONTAINS);
    }

    for (EntityReference child : listOrEmpty(knowledgePage.getChildren())) {
      addRelationship(
          knowledgePage.getId(),
          child.getId(),
          KNOWLEDGE_PAGE_ENTITY,
          KNOWLEDGE_PAGE_ENTITY,
          Relationship.CONTAINS);
    }
    // Add Related Entities
    for (EntityReference relatedEntity : listOrEmpty(knowledgePage.getRelatedEntities())) {
      addRelationship(
          relatedEntity.getId(),
          knowledgePage.getId(),
          relatedEntity.getType(),
          KNOWLEDGE_PAGE_ENTITY,
          HAS);
    }

    if (knowledgePage.getPageType().equals(PageType.ARTICLE)) {
      Article article = JsonUtils.convertValue(knowledgePage.getPage(), Article.class);
      for (EntityReference relatedArticle : listOrEmpty(article.getRelatedArticles())) {
        addRelationship(
            relatedArticle.getId(),
            knowledgePage.getId(),
            KNOWLEDGE_PAGE_ENTITY,
            KNOWLEDGE_PAGE_ENTITY,
            RELATED_TO);
      }
    }
  }

  public RestUtil.PutResponse<?> addKnowledgePageUsage(
      UriInfo uriInfo, String updatedBy, UUID knowledgePageId, List<EntityReference> entityIds) {
    Page page =
        getEntity(KNOWLEDGE_PAGE_ENTITY, knowledgePageId, RELATED_ENTITIES, Include.NON_DELETED);
    List<EntityReference> oldValue = page.getRelatedEntities();
    // Create Relationships
    List<EntityReference> validEntities = filterOutDomainsAndDataProducts(entityIds);
    validEntities.forEach(
        entityRef ->
            addRelationship(
                entityRef.getId(),
                knowledgePageId,
                entityRef.getType(),
                KNOWLEDGE_PAGE_ENTITY,
                HAS));

    // Populate Fields
    setFieldsInternal(page, new EntityUtil.Fields(allowedFields, RELATED_ENTITIES));
    Entity.withHref(uriInfo, page.getRelatedEntities());
    ChangeEvent changeEvent =
        getKnowledgeChangeEvent(
            updatedBy,
            RELATED_ENTITIES,
            oldValue,
            page.getRelatedEntities(),
            withHref(uriInfo, page));
    return new RestUtil.PutResponse<>(Response.Status.CREATED, changeEvent, ENTITY_FIELDS_CHANGED);
  }

  public RestUtil.PutResponse<?> removeKnowledgePageUsedIn(
      UriInfo uriInfo, String updatedBy, UUID knowledgePageId, List<EntityReference> entityIds) {
    Page page =
        getEntity(KNOWLEDGE_PAGE_ENTITY, knowledgePageId, RELATED_ENTITIES, Include.NON_DELETED);
    List<EntityReference> oldValue = page.getRelatedEntities();
    List<EntityReference> validEntities = filterOutDomainsAndDataProducts(entityIds);
    for (EntityReference ref : validEntities) {
      deleteRelationship(ref.getId(), ref.getType(), knowledgePageId, KNOWLEDGE_PAGE_ENTITY, HAS);
    }

    // Populate Fields
    setFieldsInternal(page, new EntityUtil.Fields(allowedFields, RELATED_ENTITIES));
    Entity.withHref(uriInfo, page.getRelatedEntities());
    ChangeEvent changeEvent =
        getKnowledgeChangeEvent(
            updatedBy,
            RELATED_ENTITIES,
            oldValue,
            page.getRelatedEntities(),
            withHref(uriInfo, page));
    return new RestUtil.PutResponse<>(Response.Status.CREATED, changeEvent, ENTITY_FIELDS_CHANGED);
  }

  private ChangeEvent getKnowledgeChangeEvent(
      String updatedBy, String fieldUpdated, Object oldValue, Object newValue, Page updatedPage) {
    FieldChange fieldChange =
        new FieldChange().withName(fieldUpdated).withNewValue(newValue).withOldValue(oldValue);
    ChangeDescription change =
        new ChangeDescription().withPreviousVersion(updatedPage.getVersion());
    change.getFieldsUpdated().add(fieldChange);
    return new ChangeEvent()
        .withEntity(updatedPage)
        .withChangeDescription(change)
        .withEventType(EventType.ENTITY_UPDATED)
        .withEntityType(entityType)
        .withEntityId(updatedPage.getId())
        .withEntityFullyQualifiedName(updatedPage.getFullyQualifiedName())
        .withUserName(updatedBy)
        .withTimestamp(System.currentTimeMillis())
        .withCurrentVersion(updatedPage.getVersion())
        .withPreviousVersion(updatedPage.getVersion());
  }

  @Override
  public EntityUpdater getUpdater(
      Page original, Page updated, Operation operation, ChangeSource source) {
    return new KnowledgePageUpdater(original, updated, operation);
  }

  public class KnowledgePageUpdater extends EntityUpdater {
    public KnowledgePageUpdater(Page original, Page updated, Operation operation) {
      super(original, updated, operation);
      // Consolidated edits still need distinct timestamps for conditional processing writes.
      if (original.getUpdatedAt() != null && updated.getUpdatedAt() != null) {
        updated.setUpdatedAt(Math.max(updated.getUpdatedAt(), original.getUpdatedAt() + 1));
      }
    }

    /**
     * A patch that moves the page names only its parent, and its domain follows. One that changes
     * the text names only that, and the catalog items the text shows become data assets.
     */
    @Override
    protected boolean shouldCompare(String fieldName) {
      return super.shouldCompare(fieldName)
          || (FIELD_DOMAINS.equals(fieldName) && hasMoved(original, updated))
          || (RELATED_ENTITIES.equals(fieldName) && hasNewAssets());
    }

    private boolean hasNewAssets() {
      Set<UUID> before =
          listOrEmpty(original.getRelatedEntities()).stream()
              .map(EntityReference::getId)
              .collect(Collectors.toSet());
      return listOrEmpty(updated.getRelatedEntities()).stream()
          .anyMatch(asset -> !before.contains(asset.getId()));
    }

    @Override
    public void entitySpecificUpdate(boolean consolidatingChanges) {
      requirePossibleMove(original, updated);
      moveContents();
      // Update Related Terms
      updateRelatedEntities(original, updated);

      recordExtractionStats(original, updated);

      recordProcessingStatus(original, updated);

      // Updated Quick Link
      if (original.getPageType().equals(PageType.QUICK_LINK)) {
        QuickLink originalLink = JsonUtils.convertValue(original.getPage(), QuickLink.class);
        QuickLink updatedLink = JsonUtils.convertValue(updated.getPage(), QuickLink.class);
        recordChange("quickLink", originalLink, updatedLink);
      }

      // Updated Article
      if (original.getPageType().equals(PageType.ARTICLE)) {
        updateArticles(original, updated);
      }

      // Add Editor
      if (fieldsChanged() && updatingUser.getId() != null) {
        addRelationship(
            original.getId(), updatingUser.getId(), KNOWLEDGE_PAGE_ENTITY, USER, EDITED_BY);
      }

      updateParent(original, updated);
    }

    private void moveContents() {
      // Later passes replay the change against baselines the stored contents never saw.
      if (isIndexBaselinePass()) {
        new ContainerDomains(daoCollection, searchRepository)
            .moveContents(
                original,
                updated,
                ChangeActor.recorded(updated.getUpdatedBy(), updated.getImpersonatedBy()));
      }
    }

    /**
     * extractionStats is engine-managed: the extraction throttle stamps it, and it is absent from
     * CreatePage. Preserve the stored value when an update omits it so a body edit through PUT never
     * wipes it, and persist a fresh stamp with updateVersion=false (the same treatment lifeCycle
     * gets) so machine extraction does not churn the article's version history on every run.
     */
    private void recordExtractionStats(Page original, Page updated) {
      if (updated.getExtractionStats() == null) {
        updated.setExtractionStats(original.getExtractionStats());
      }
      recordChange(
          "extractionStats",
          original.getExtractionStats(),
          updated.getExtractionStats(),
          true,
          EntityUtil.objectMatch,
          false);
    }

    /**
     * processingStatus / processingError are machine-managed like extractionStats. An edit that
     * changes an article's body (re)queues extraction, so stamp Queued here — in the user's own
     * transaction — because a later out-of-band write would race the body change and could clobber
     * it. Any other update preserves the stored values when the request omits them (so a body edit
     * through PUT never wipes them), and both fields record with updateVersion=false so machine
     * status transitions never churn the article's version history. A status change carries its
     * own error, so a retried article does not keep its last failure's.
     */
    private void recordProcessingStatus(Page original, Page updated) {
      boolean bodyRequeued =
          PageType.ARTICLE.equals(updated.getPageType())
              && !Objects.equals(original.getDescription(), updated.getDescription())
              && isExtractionEnabled();
      if (bodyRequeued) {
        updated.setProcessingStatus(PageProcessingStatus.Queued);
        updated.setProcessingError(null);
      } else {
        if (updated.getProcessingStatus() == null) {
          updated.setProcessingStatus(original.getProcessingStatus());
        }
        if (updated.getProcessingError() == null
            && updated.getProcessingStatus() == original.getProcessingStatus()) {
          updated.setProcessingError(original.getProcessingError());
        }
      }
      recordChange(
          "processingStatus",
          original.getProcessingStatus(),
          updated.getProcessingStatus(),
          false,
          EntityUtil.objectMatch,
          false);
      recordChange(
          "processingError",
          original.getProcessingError(),
          updated.getProcessingError(),
          false,
          EntityUtil.objectMatch,
          false);
    }

    private void updateParent(Page original, Page updated) {
      UUID oldParentId = getId(original.getParent());
      UUID newParentId = getId(updated.getParent());
      final boolean parentChanged = !Objects.equals(oldParentId, newParentId);
      if (parentChanged) {
        if (oldParentId != null) {
          deleteRelationship(
              oldParentId,
              KNOWLEDGE_PAGE_ENTITY,
              original.getId(),
              KNOWLEDGE_PAGE_ENTITY,
              Relationship.CONTAINS);
        }
        if (newParentId != null) {
          setFullyQualifiedName(updated);
          daoExtension.updateFqn(original.getFullyQualifiedName(), updated.getFullyQualifiedName());
          addRelationship(
              newParentId,
              original.getId(),
              KNOWLEDGE_PAGE_ENTITY,
              KNOWLEDGE_PAGE_ENTITY,
              Relationship.CONTAINS);
        } else {
          setFullyQualifiedName(updated);
          daoExtension.updateFqn(original.getFullyQualifiedName(), updated.getFullyQualifiedName());
        }
        recordChange(
            "parent", original.getParent(), updated.getParent(), true, entityReferenceMatch);
      }
    }

    private void updateChildren(Page original, Page updated) {
      List<EntityReference> origChildren = listOrEmpty(original.getChildren());
      List<EntityReference> updatedChildren = listOrEmpty(updated.getChildren());
      updateToRelationships(
          "children",
          KNOWLEDGE_PAGE_ENTITY,
          original.getId(),
          Relationship.PARENT_OF,
          KNOWLEDGE_PAGE_ENTITY,
          origChildren,
          updatedChildren,
          false);
    }

    private void updateRelatedEntities(Page original, Page updated) {
      List<EntityReference> origRelatedEntities =
          filterOutDomainsAndDataProducts(listOrEmpty(original.getRelatedEntities()));
      List<EntityReference> updatedRelatedEntities =
          filterOutDomainsAndDataProducts(listOrEmpty(updated.getRelatedEntities()));
      List<EntityReference> added = new ArrayList<>();
      List<EntityReference> deleted = new ArrayList<>();
      if (!recordListChange(
          RELATED_ENTITIES,
          origRelatedEntities,
          updatedRelatedEntities,
          added,
          deleted,
          entityReferenceMatch)) {
        return; // No changes between original and updated.
      }
      // Remove relationships from original
      for (EntityReference ref : origRelatedEntities) {
        deleteRelationship(
            ref.getId(), ref.getType(), original.getId(), KNOWLEDGE_PAGE_ENTITY, HAS);
      }

      // Add relationships from updated
      for (EntityReference ref : updatedRelatedEntities) {
        addRelationship(ref.getId(), original.getId(), ref.getType(), KNOWLEDGE_PAGE_ENTITY, HAS);
      }
      updatedRelatedEntities.sort(EntityUtil.compareEntityReference);
      origRelatedEntities.sort(EntityUtil.compareEntityReference);
    }

    private void updateArticles(Page original, Page updated) {
      Article oldArticle = JsonUtils.convertValue(original.getPage(), Article.class);
      Article updateArticle = JsonUtils.convertValue(updated.getPage(), Article.class);

      // Related Articles
      List<EntityReference> origRelatedArticles = listOrEmpty(oldArticle.getRelatedArticles());
      List<EntityReference> updatedRelatedArticles =
          listOrEmpty(updateArticle.getRelatedArticles());
      updateFromRelationships(
          RELATED_ENTITIES,
          KNOWLEDGE_PAGE_ENTITY,
          origRelatedArticles,
          updatedRelatedArticles,
          RELATED_TO,
          KNOWLEDGE_PAGE_ENTITY,
          original.getId());
    }
  }

  @Override
  public void postUpdate(Page original, Page updated) {
    super.postUpdate(original, updated);

    if (isArticleBodyChanged(original, updated)) {
      schedulePillExtraction(updated.getId());
      PostCommitActionQueue.runOrDefer(() -> settleDraft(updated));
    }
  }

  /**
   * A draft that waited for approval becomes the article's text here, outside the request that
   * published it. The write has committed, so nothing here may fail it.
   */
  private void settleDraft(Page published) {
    try {
      new ContentDraftService(daoCollection, Clock.systemUTC())
          .settleIfPublished(KNOWLEDGE_PAGE_ENTITY, published.getId(), published.getDescription());
    } catch (RuntimeException e) {
      LOG.warn("Unable to settle the published draft of page {}", published.getId(), e);
    }
  }

  /** A folder has no text of its own, so a search by meaning would give agents an empty hit. */
  @Override
  public boolean isVectorEmbeddable(EntityInterface<?> entity) {
    return !(entity instanceof Page page && PageType.FOLDER.equals(page.getPageType()))
        && super.isVectorEmbeddable(entity);
  }

  @Override
  protected void postCreate(Page entity) {
    super.postCreate(entity);
    if (PageType.ARTICLE.equals(entity.getPageType()) && !nullOrEmpty(entity.getDescription())) {
      schedulePillExtraction(entity.getId());
    }
  }

  @Override
  protected void postDelete(Page entity, boolean hardDelete) {
    super.postDelete(entity, hardDelete);
    if (LLMClientHolder.isMemoryExtractionEnabled()) {
      try {
        PageContextProcessingEngineHolder.get().cancel(entity.getId());
      } catch (RuntimeException e) {
        LOG.warn("Unable to cancel memory extraction for deleted page {}", entity.getId(), e);
      }
    }
  }

  @Override
  protected void entitySpecificCleanup(Page page) {
    daoCollection.contentDraftDAO().delete(page.getId().toString());
    daoCollection.inlineReviewDAO().deleteByEntity(page.getId().toString());
  }

  // Memory cleanup runs in these hooks while the page -> memory MENTIONED_IN edges still exist; a
  // hard delete's cleanup() removes them before postDelete. Archiving keeps the memories, restoring
  // brings them back, and a permanent delete releases them. They run for every page of the subtree,
  // whose search documents have no field naming all their ancestors, so each page archives its own.
  @Override
  @Transaction
  protected void softDeleteAdditionalChildren(UUID pageId, String deletedBy) {
    memorySourceLifecycle().archiveExtractedMemories(pageId, KNOWLEDGE_PAGE_ENTITY);
    PostCommitActionQueue.runOrDefer(() -> deleteFromSearch(find(pageId, Include.ALL), false));
  }

  // The bulk restore has written the page's search documents by now, with its owners, domains and
  // tags. The page read here has none of those, so indexing it again would take them away.
  @Override
  @Transaction
  protected void restoreAdditionalChildren(UUID pageId, String restoredBy) {
    memorySourceLifecycle().restoreExtractedMemories(pageId, KNOWLEDGE_PAGE_ENTITY);
    PostCommitActionQueue.runOrDefer(() -> resumeExtraction(find(pageId, Include.ALL)));
  }

  /** Archiving cancelled the extraction a page was waiting for, and nothing else starts it again. */
  private void resumeExtraction(Page restored) {
    if (PageContextProcessingEngine.isInFlight(restored)) {
      schedulePillExtraction(restored.getId());
    }
  }

  @Override
  @Transaction
  protected void hardDeleteAdditionalChildren(UUID pageId, String deletedBy) {
    memorySourceLifecycle().releaseExtractedMemories(pageId, KNOWLEDGE_PAGE_ENTITY);
  }

  /**
   * A permanent delete releases a page's memories, but a memory a person decided (its release was
   * refused) keeps its source edge until cleanup() runs. Capture such memories while that edge
   * stands, and reindex them once cleanup has committed, so the search document no longer names the deleted page. A refresh inside {@link
   * #hardDeleteAdditionalChildren} would re-embed the page before the edge is gone.
   */
  @Override
  protected Runnable preparePostDeleteCleanup(List<Page> pages) {
    List<Runnable> reindexRefused =
        pages.stream()
            .map(
                page ->
                    memorySourceLifecycle()
                        .reindexRefusedMemoriesAfterSourceDelete(
                            page.getId(), KNOWLEDGE_PAGE_ENTITY))
            .toList();
    return () -> reindexRefused.forEach(Runnable::run);
  }

  private MemorySourceLifecycle memorySourceLifecycle() {
    return new MemorySourceLifecycle(
        (ContextMemoryRepository) Entity.getEntityRepository(Entity.CONTEXT_MEMORY));
  }

  /** True when an article's markdown body changed — the only edit that warrants re-extraction. */
  private boolean isArticleBodyChanged(Page original, Page updated) {
    return PageType.ARTICLE.equals(updated.getPageType())
        && !Objects.equals(original.getDescription(), updated.getDescription());
  }

  /**
   * Enqueues a delayed job, coalescing autosaves in the persistent background job table. A no-op
   * when extraction is unavailable, mirroring the file pipeline. A job the queue refuses leaves the
   * article Failed to retry; the write has committed, so nothing here may fail it.
   */
  private void schedulePillExtraction(UUID pageId) {
    if (isExtractionEnabled()) {
      try {
        PageContextProcessingEngineHolder.get().submit(pageId);
      } catch (RuntimeException e) {
        LOG.warn(
            "Unable to queue memory extraction for page {} or record that it failed", pageId, e);
      }
    }
  }

  /** The file pipeline's gate; the Queued stamps and the scheduler both ask it, so they agree. */
  private boolean isExtractionEnabled() {
    return AiProviderHolder.isExtractionAvailable();
  }
}
