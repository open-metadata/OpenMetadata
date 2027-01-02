package org.openmetadata.service.jdbi3;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.service.Entity.ADMIN_USER_NAME;
import static org.openmetadata.service.context.center.MemoryExtractionState.NEVER_EXTRACTED;
import static org.openmetadata.service.jdbi3.FolderRepository.FOLDER_ENTITY;
import static org.openmetadata.service.util.EntityUtil.entityReferenceMatch;
import static org.openmetadata.service.util.EntityUtil.fieldAdded;
import static org.openmetadata.service.util.EntityUtil.fieldDeleted;
import static org.openmetadata.service.util.EntityUtil.isNullOrEmptyChangeDescription;

import com.google.common.collect.Lists;
import jakarta.ws.rs.core.SecurityContext;
import jakarta.ws.rs.core.UriInfo;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.sqlobject.transaction.Transaction;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.attachments.Asset;
import org.openmetadata.schema.entity.data.ContextFile;
import org.openmetadata.schema.entity.data.ContextFileContent;
import org.openmetadata.schema.entity.data.Folder;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.type.change.ChangeSource;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.attachments.AssetService;
import org.openmetadata.service.attachments.AssetServiceFactory;
import org.openmetadata.service.cache.ListCountCache;
import org.openmetadata.service.context.center.MemoryExtractionState;
import org.openmetadata.service.context.center.MemorySourceLifecycle;
import org.openmetadata.service.context.center.MemorySourceSharing;
import org.openmetadata.service.events.ChangeEventHandler;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.exception.CatalogExceptionMessage;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.exception.PreconditionFailedException;
import org.openmetadata.service.governance.approval.ApprovalGate.Edit;
import org.openmetadata.service.jdbi3.CoreRelationshipDAOs.EntityRelationshipRecord;
import org.openmetadata.service.jdbi3.EntityTimeSeriesDAO.OrderBy;
import org.openmetadata.service.jdbi3.KnowledgeAssetDAOs.ContextFileDAO.FolderCount;
import org.openmetadata.service.jdbi3.KnowledgeAssetDAOs.ContextFileDAO.FolderFile;
import org.openmetadata.service.resources.drive.ContextFileResource;
import org.openmetadata.service.resources.drive.ContextFileVisibility;
import org.openmetadata.service.search.vector.ContextFileBodyTextContributor;
import org.openmetadata.service.security.ChangeActor;
import org.openmetadata.service.security.DefaultAuthorizer;
import org.openmetadata.service.security.ImpersonationContext;
import org.openmetadata.service.security.ViewPermissionFilter;
import org.openmetadata.service.security.policyevaluator.ResourceContext;
import org.openmetadata.service.security.policyevaluator.RowDecisionGate;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.EntityUtil.RelationIncludes;
import org.openmetadata.service.util.FullyQualifiedName;
import org.openmetadata.service.util.RestUtil;

@Slf4j
@Repository(name = "ContextFileRepository")
public class ContextFileRepository extends EntityRepository<ContextFile> {
  public static final String CONTEXT_FILE_ENTITY = "contextFile";

  static {
    ContextFileBodyTextContributor.INSTANCE.register();
  }

  /**
   * The data assets a file is about, stored as asset --RELATED_TO--> file
   * (ADR:2026-12-07-documents-link-data-assets-through-related-entities).
   */
  public static final String FIELD_RELATED_ENTITIES = "relatedEntities";

  // The folder is kept out of the stored JSON, so a patch loads it to derive the file's FQN; the
  // linked assets live only as relationships, so a patch loads them to diff against. A PUT body
  // never carries them, so a PUT does not load them and leaves them as they are.
  private static final String PATCH_FIELDS = "folder," + FIELD_RELATED_ENTITIES;

  /**
   * The entity types a file can be about: the members of the search {@code dataAsset} alias in
   * {@code indexMapping.json}, less the knowledge and governance types it also holds (articles,
   * glossary terms, tags, data products) and columns, which are not entities. An allow-list, so a
   * picker searching every index cannot store a folder, memory, query or service as a data asset.
   * {@code ContextFileRepositoryTest} pins it to the alias
   * (ADR:2026-12-07-documents-link-data-assets-through-related-entities).
   */
  static final Set<String> LINKABLE_ASSET_TYPES =
      Set.of(
          Entity.AI_APPLICATION,
          Entity.AI_SKILL,
          Entity.API_COLLECTION,
          Entity.API_ENDPOINT,
          Entity.CHART,
          Entity.CONTAINER,
          Entity.DASHBOARD,
          Entity.DASHBOARD_DATA_MODEL,
          Entity.DATABASE,
          Entity.DATABASE_SCHEMA,
          Entity.DIRECTORY,
          Entity.FILE,
          Entity.LLM_MODEL,
          Entity.MCP_SERVER,
          Entity.METRIC,
          Entity.MLMODEL,
          Entity.PIPELINE,
          Entity.PROMPT_TEMPLATE,
          Entity.SEARCH_INDEX,
          Entity.SPREADSHEET,
          Entity.STORED_PROCEDURE,
          Entity.TABLE,
          Entity.TOPIC,
          Entity.WORKSHEET);

  private static final String NOT_AN_ASSET_MESSAGE =
      "A document's relatedEntities can only be data assets, not %s.";
  private static final String DUPLICATE_FILE_NAME_MESSAGE =
      "A file named '%s' already exists in this folder.";
  private static final String ARCHIVED_FILE_NAME_MESSAGE =
      "A file named '%s' is in the Archive. Restore it, or permanently delete it from the Archive, "
          + "before adding a file with this name.";
  private final AssetRepository assetRepository;
  private final ContextFileContentRepository contentRepository;
  private final CollectionDAO.ContextFileDAO contextFileDAO;

  /** Files read per query while checking which ones a caller may see. */
  private static final int VISIBILITY_READ_BATCH = 500;

  public ContextFileRepository(Jdbi jdbi) {
    super(
        ContextFileResource.COLLECTION_PATH,
        CONTEXT_FILE_ENTITY,
        ContextFile.class,
        jdbi.onDemand(CollectionDAO.class).contextFileDAO(),
        PATCH_FIELDS,
        "");
    supportsSearch = true;
    // NOTE: SearchIndexFactory registration handled by OpenMetadata core
    CollectionDAO dao = jdbi.onDemand(CollectionDAO.class);
    this.assetRepository = new AssetRepository(dao.assetDAO());
    this.contentRepository = new ContextFileContentRepository(jdbi);
    this.contextFileDAO = (CollectionDAO.ContextFileDAO) getDao();
    fieldFetchers.put(NEVER_EXTRACTED, this::fetchAndSetNeverExtracted);
    fieldFetchers.put(FIELD_RELATED_ENTITIES, this::fetchAndSetRelatedEntities);
  }

  public AssetRepository getAssetRepository() {
    return assetRepository;
  }

  public ContextFileContentRepository getContentRepository() {
    return contentRepository;
  }

  /** Reads the stored asset through the provider that owns its bytes, including on recovery. */
  public CompletableFuture<InputStream> readAsset(Asset asset) {
    return AssetServiceFactory.getService().read(asset);
  }

  @Override
  public void setFields(
      ContextFile file, EntityUtil.Fields fields, RelationIncludes relationIncludes) {
    file.setFolder(fields.contains("folder") ? getFolder(file) : file.getFolder());
    if (fields.contains("memoryCount")) {
      file.setMemoryCount(
          findTo(
                  file.getId(),
                  CONTEXT_FILE_ENTITY,
                  Relationship.MENTIONED_IN,
                  Entity.CONTEXT_MEMORY)
              .size());
    }
    file.setRelatedEntities(
        fields.contains(FIELD_RELATED_ENTITIES)
            ? linkedAssets(file.getId())
            : file.getRelatedEntities());
    fetchAndSetNeverExtracted(List.of(file), fields);
  }

  // Only the allow-listed types read back as links, so an edge of any other type (e.g. a type later
  // taken off the list) cannot fail every later PATCH of the file.
  private List<EntityReference> linkedAssets(UUID fileId) {
    return findFrom(fileId, CONTEXT_FILE_ENTITY, Relationship.RELATED_TO, null).stream()
        .filter(asset -> LINKABLE_ASSET_TYPES.contains(asset.getType()))
        .toList();
  }

  @Override
  public void clearFields(ContextFile file, EntityUtil.Fields fields) {
    file.setFolder(fields.contains("folder") ? file.getFolder() : null);
    file.setRelatedEntities(
        fields.contains(FIELD_RELATED_ENTITIES) ? file.getRelatedEntities() : null);
    if (!fields.contains("memoryCount")) {
      file.setMemoryCount(null);
    }
    if (!fields.contains(NEVER_EXTRACTED)) {
      file.setNeverExtracted(null);
    }
  }

  private void fetchAndSetNeverExtracted(List<ContextFile> files, EntityUtil.Fields fields) {
    if (fields.contains(NEVER_EXTRACTED)) {
      files.forEach(file -> file.setNeverExtracted(MemoryExtractionState.neverExtracted(file)));
    }
  }

  private void fetchAndSetRelatedEntities(List<ContextFile> files, EntityUtil.Fields fields) {
    if (fields.contains(FIELD_RELATED_ENTITIES)) {
      Map<String, List<EntityReference>> assetsByFileId = relatedEntitiesByFileId(files);
      files.forEach(
          file ->
              file.setRelatedEntities(
                  assetsByFileId.getOrDefault(file.getId().toString(), List.of())));
    }
  }

  Map<String, List<EntityReference>> relatedEntitiesByFileId(List<ContextFile> files) {
    List<CollectionDAO.EntityRelationshipObject> edges =
        daoCollection
            .relationshipDAO()
            .findFromBatch(
                entityListToStrings(files), Relationship.RELATED_TO.ordinal(), Include.NON_DELETED)
            .stream()
            .filter(edge -> LINKABLE_ASSET_TYPES.contains(edge.getFromEntity()))
            .toList();
    Map<UUID, EntityReference> assetsById = liveAssetsById(edges);
    Map<String, List<EntityReference>> assetsByFileId = new HashMap<>();
    edges.stream()
        .filter(edge -> assetsById.containsKey(UUID.fromString(edge.getFromId())))
        .forEach(
            edge ->
                assetsByFileId
                    .computeIfAbsent(edge.getToId(), fileId -> new ArrayList<>())
                    .add(assetsById.get(UUID.fromString(edge.getFromId()))));
    assetsByFileId.values().forEach(assets -> assets.sort(EntityUtil.compareEntityReference));
    return assetsByFileId;
  }

  private static Map<UUID, EntityReference> liveAssetsById(
      List<CollectionDAO.EntityRelationshipObject> edges) {
    List<EntityRelationshipRecord> assets =
        edges.stream()
            .map(
                edge ->
                    EntityRelationshipRecord.builder()
                        .id(UUID.fromString(edge.getFromId()))
                        .type(edge.getFromEntity())
                        .build())
            .toList();
    return Entity.getEntityRelationshipRepository()
        .getEntityReferences(assets, Include.NON_DELETED)
        .stream()
        .collect(
            Collectors.toMap(EntityReference::getId, Function.identity(), (first, same) -> first));
  }

  /**
   * neverExtracted is derived from the file's own state on every read that asks for it, and the
   * linked assets are relationships.
   */
  @Override
  protected List<String> getFieldsStrippedFromStorageJson() {
    return List.of(NEVER_EXTRACTED, FIELD_RELATED_ENTITIES);
  }

  @Override
  protected List<String> getFieldsHiddenFromHistory() {
    return List.of(NEVER_EXTRACTED);
  }

  @Override
  public void setFieldsInBulk(EntityUtil.Fields fields, List<ContextFile> entities) {
    if (entities == null || entities.isEmpty()) {
      return;
    }

    if (fields.contains("folder")) {
      var folderMap = batchFetchFromIdsAndRelationSingleRelation(entities, Relationship.CONTAINS);
      entities.forEach(file -> file.setFolder(folderMap.get(file.getId())));
    }

    if (fields.contains("memoryCount")) {
      // Batched: the per-entity path in setFields would be one query per file here.
      Map<UUID, Integer> countsByFileId =
          MemoryCountFetcher.countByEntityId(
              daoCollection, entityListToStrings(entities), CONTEXT_FILE_ENTITY);
      entities.forEach(file -> file.setMemoryCount(countsByFileId.getOrDefault(file.getId(), 0)));
    }

    fetchAndSetFields(entities, fields);
    setInheritedFields(entities, fields);
    entities.forEach(entity -> clearFieldsInternal(entity, fields));
  }

  /**
   * Files by id with {@code fields}, read without their extracted text: for checks over many files
   * that never show it (e.g. counting the files a caller may see).
   */
  public List<ContextFile> getWithoutExtractedText(
      List<UUID> ids, EntityUtil.Fields fields, Include include) {
    List<ContextFile> files = contextFileDAO.findEntitiesWithoutExtractedText(ids, include);
    setFieldsInBulk(fields, files);
    return files;
  }

  /**
   * How many live files in each of {@code folderIds} the caller may see. Without a rule that could
   * refuse a file the listing allowed, files are counted by their sharing in SQL and only the Shared
   * files the caller does not own are read; with one, every file is checked.
   */
  public Map<UUID, Integer> countVisibleByFolder(
      List<UUID> folderIds,
      SecurityContext securityContext,
      ViewPermissionFilter rowCheck,
      List<MetadataOperation> operations) {
    List<String> ids = folderIds.stream().map(UUID::toString).toList();
    return rowsMayDiffer(securityContext, operations)
        ? countCheckedByFolder(ids, securityContext, rowCheck, operations)
        : countSharedByFolder(ids, securityContext);
  }

  /** As {@link #countVisibleByFolder}, over the files {@code filter} lists. */
  public int countVisible(
      ListFilter filter,
      SecurityContext securityContext,
      ViewPermissionFilter rowCheck,
      List<MetadataOperation> operations) {
    if (rowsMayDiffer(securityContext, operations)) {
      List<UUID> ids =
          contextFileDAO.listKeys(filter, Integer.MAX_VALUE, true).stream()
              .map(key -> UUID.fromString(key.id()))
              .toList();
      // The keys already follow the filter's include, so the read by id adds no condition.
      return visibleIds(ids, Include.ALL, securityContext, rowCheck, operations).size();
    }
    String cond = filter.getConditionForEntity(contextFileDAO.getTableName());
    Map<String, String> params = filter.getQueryParams();
    String userId = callerId(securityContext);
    int owns = Relationship.OWNS.ordinal();
    List<UUID> shared =
        contextFileDAO.listSharedFilesNotOwned(params, cond, userId, owns).stream()
            .map(UUID::fromString)
            .toList();
    return contextFileDAO.countOpenFiles(params, cond)
        + contextFileDAO.countOwnedRestrictedFiles(params, cond, userId, owns)
        + sharedWithCaller(shared, Include.ALL, securityContext).size();
  }

  private Map<UUID, Integer> countSharedByFolder(
      List<String> folderIds, SecurityContext securityContext) {
    int contains = Relationship.CONTAINS.ordinal();
    String userId = callerId(securityContext);
    Map<UUID, Integer> counts = new HashMap<>();
    addCounts(counts, contextFileDAO.countOpenFilesByFolder(folderIds, contains));
    addCounts(
        counts,
        contextFileDAO.countOwnedRestrictedFilesByFolder(
            folderIds, contains, userId, Relationship.OWNS.ordinal()));
    foldersOfFilesSharedWithCaller(folderIds, userId, securityContext)
        .forEach(folderId -> counts.merge(folderId, 1, Integer::sum));
    return counts;
  }

  private static void addCounts(Map<UUID, Integer> counts, List<FolderCount> byFolder) {
    byFolder.forEach(count -> counts.merge(count.folderId(), count.count(), Integer::sum));
  }

  /**
   * The folder of each Shared file in {@code folderIds} that the caller does not own and whose
   * sharing names them, once per file.
   */
  private List<UUID> foldersOfFilesSharedWithCaller(
      List<String> folderIds, String userId, SecurityContext securityContext) {
    List<FolderFile> shared =
        contextFileDAO.listSharedFilesNotOwnedByFolder(
            folderIds, Relationship.CONTAINS.ordinal(), userId, Relationship.OWNS.ordinal());
    Set<UUID> visible =
        sharedWithCaller(
            shared.stream().map(FolderFile::fileId).toList(), Include.ALL, securityContext);
    return shared.stream()
        .filter(file -> visible.contains(file.fileId()))
        .map(FolderFile::folderId)
        .toList();
  }

  private Map<UUID, Integer> countCheckedByFolder(
      List<String> folderIds,
      SecurityContext securityContext,
      ViewPermissionFilter rowCheck,
      List<MetadataOperation> operations) {
    List<CollectionDAO.EntityRelationshipObject> edges =
        daoCollection
            .relationshipDAO()
            .findToBatch(
                folderIds, Relationship.CONTAINS.ordinal(), FOLDER_ENTITY, CONTEXT_FILE_ENTITY);
    List<UUID> fileIds =
        edges.stream().map(edge -> UUID.fromString(edge.getToId())).distinct().toList();
    Set<UUID> visible =
        visibleIds(fileIds, Include.NON_DELETED, securityContext, rowCheck, operations);
    Map<UUID, Integer> counts = new HashMap<>();
    edges.stream()
        .filter(edge -> visible.contains(UUID.fromString(edge.getToId())))
        .forEach(edge -> counts.merge(UUID.fromString(edge.getFromId()), 1, Integer::sum));
    return counts;
  }

  /** Of {@code fileIds}, the ones the caller may read: the listing's row check, then sharing. */
  private Set<UUID> visibleIds(
      List<UUID> fileIds,
      Include include,
      SecurityContext securityContext,
      ViewPermissionFilter rowCheck,
      List<MetadataOperation> operations) {
    EntityUtil.Fields fields =
        ResourceContext.authorizationFields(
            this, getFields(ContextFileVisibility.guardFields(null)));
    Set<UUID> visible = new HashSet<>();
    for (List<UUID> batch : Lists.partition(fileIds, VISIBILITY_READ_BATCH)) {
      retainVisible(
              getWithoutExtractedText(batch, fields, include),
              securityContext,
              rowCheck,
              operations)
          .forEach(file -> visible.add(file.getId()));
    }
    return visible;
  }

  /**
   * Of {@code files}, loaded with at least their authorization fields, the ones the caller may
   * read: the listing's row check when a rule could refuse one, then sharing.
   */
  public List<ContextFile> retainVisible(
      List<ContextFile> files,
      SecurityContext securityContext,
      ViewPermissionFilter rowCheck,
      List<MetadataOperation> operations) {
    List<ContextFile> readable =
        rowsMayDiffer(securityContext, operations)
            ? rowCheck.retainPermitted(
                securityContext, CONTEXT_FILE_ENTITY, this, files, operations)
            : files;
    return ContextFileVisibility.filterVisible(readable, securityContext);
  }

  /** Of the Shared files {@code fileIds}, the ones whose sharing names the caller. */
  private Set<UUID> sharedWithCaller(
      List<UUID> fileIds, Include include, SecurityContext securityContext) {
    Set<UUID> visible = new HashSet<>();
    for (List<UUID> batch : Lists.partition(fileIds, VISIBILITY_READ_BATCH)) {
      ContextFileVisibility.filterVisible(
              contextFileDAO.findEntitiesWithoutExtractedText(batch, include), securityContext)
          .forEach(file -> visible.add(file.getId()));
    }
    return visible;
  }

  private static boolean rowsMayDiffer(
      SecurityContext securityContext, List<MetadataOperation> operations) {
    return RowDecisionGate.mayDiffer(
        DefaultAuthorizer.getSubjectContext(securityContext), CONTEXT_FILE_ENTITY, operations);
  }

  /** The caller's user id, or an id no relationship holds when the caller is not a user. */
  private static String callerId(SecurityContext securityContext) {
    User user = DefaultAuthorizer.getSubjectContext(securityContext).user();
    return user == null || user.getId() == null ? "" : user.getId().toString();
  }

  /** A context file outside a folder has its bare name, dots included, as its FQN. */
  @Override
  protected boolean nestsUnderUnrelatedFqns() {
    return true;
  }

  @Override
  public void setFullyQualifiedName(ContextFile file) {
    if (file.getFolder() == null) {
      file.setFullyQualifiedName(file.getName());
    } else {
      Folder folder = Entity.getEntity(FOLDER_ENTITY, file.getFolder().getId(), "", Include.ALL);
      file.setFullyQualifiedName(
          FullyQualifiedName.add(folder.getFullyQualifiedName(), file.getName()));
    }
  }

  /** Names the container a create is authorized against. */
  @Override
  public EntityInterface<?> getParentEntity(ContextFile file, String fields) {
    return file.getFolder() == null
        ? null
        : Entity.getEntity(file.getFolder(), fields, Include.ALL);
  }

  /** Domains are written, not inherited: one without a domain is open to everyone. */
  @Override
  protected boolean requiresParentForInheritance(ContextFile file, EntityUtil.Fields fields) {
    return false;
  }

  @Override
  public void prepare(ContextFile file, boolean update) {
    if (file.getFolder() != null) {
      Folder folder = Entity.getEntity(file.getFolder(), "", Include.NON_DELETED);
      file.setFolder(folder.getEntityReference());
    }
    // Enforce name uniqueness at the create chokepoint so every create path (REST create, upload,
    // import) gets the actionable error rather than a raw DB unique-constraint 409. Skipped on
    // update: a same-name PUT resolves to the existing row (restore), and move validates itself.
    if (!update) {
      ContainerDomains.assign(file, file.getFolder());
      validateNoDuplicateFileName(file.getName(), file.getFolder(), null);
    }
    file.setRelatedEntities(
        distinctById(requireExistingAssets(requireAssets(file.getRelatedEntities()))));
  }

  /** {@code refs}, when every one names a data asset; anything else is refused. */
  static List<EntityReference> requireAssets(List<EntityReference> refs) {
    List<String> nonAssetTypes =
        listOrEmpty(refs).stream()
            .map(EntityReference::getType)
            .filter(type -> type == null || !LINKABLE_ASSET_TYPES.contains(type))
            .map(String::valueOf)
            .distinct()
            .toList();
    if (!nonAssetTypes.isEmpty()) {
      throw new BadRequestException(
          String.format(NOT_AN_ASSET_MESSAGE, String.join(", ", nonAssetTypes)));
    }
    return refs;
  }

  /**
   * {@code refs} with their names filled in. An asset that does not exist, or is deleted, is a 404
   * rather than a reference dropped in silence, so a link the caller asked for is never reported as
   * made when it was not. The links a file already has are read without deleted assets, so only a
   * reference the caller sent can fail here.
   */
  static List<EntityReference> requireExistingAssets(List<EntityReference> refs) {
    List<EntityReference> resolved = EntityUtil.populateEntityReferences(refs);
    listOrEmpty(refs).stream()
        .filter(ref -> !resolved.contains(ref) || Boolean.TRUE.equals(ref.getDeleted()))
        .findFirst()
        .ifPresent(
            missing -> {
              throw assetNotFound(missing);
            });
    return resolved;
  }

  private static EntityNotFoundException assetNotFound(EntityReference asset) {
    Object key = asset.getId() == null ? asset.getFullyQualifiedName() : asset.getId();
    return EntityNotFoundException.byMessage(
        CatalogExceptionMessage.entityNotFound(asset.getType(), String.valueOf(key)));
  }

  /** {@code refs} with each entity once, in the order first given. */
  static List<EntityReference> distinctById(List<EntityReference> refs) {
    return refs == null
        ? null
        : List.copyOf(
            refs.stream()
                .collect(
                    Collectors.toMap(
                        EntityReference::getId,
                        Function.identity(),
                        (first, same) -> first,
                        LinkedHashMap::new))
                .values());
  }

  /**
   * Links each asset through its own relationship row, so concurrent calls on one file never undo
   * each other; an asset already linked is skipped. Like a follow, it records a change event but
   * not a new version (ADR:2026-12-07-documents-link-data-assets-through-related-entities).
   */
  @Transaction
  public void linkRelatedEntities(String updatedBy, UUID fileId, List<EntityReference> assets) {
    ContextFile file = find(fileId, Include.NON_DELETED);
    List<EntityReference> added =
        assetsToLink(
            linkedAssets(fileId), requireExistingAssets(requireAssets(listOrEmpty(assets))));
    added.forEach(
        asset ->
            addRelationship(
                asset.getId(),
                fileId,
                asset.getType(),
                CONTEXT_FILE_ENTITY,
                Relationship.RELATED_TO));
    recordLinkChange(updatedBy, file, linkChange(file, added, List.of()));
  }

  /** Deletes only the requested assets' relationship rows; an asset not linked is skipped. */
  @Transaction
  public void unlinkRelatedEntities(String updatedBy, UUID fileId, List<EntityReference> assets) {
    ContextFile file = find(fileId, Include.NON_DELETED);
    List<EntityReference> removed = assetsToUnlink(linkedAssets(fileId), assets);
    removed.forEach(
        asset ->
            deleteRelationship(
                asset.getId(),
                asset.getType(),
                fileId,
                CONTEXT_FILE_ENTITY,
                Relationship.RELATED_TO));
    recordLinkChange(updatedBy, file, linkChange(file, List.of(), removed));
  }

  /** {@code assets} not in {@code linked}, each once. */
  static List<EntityReference> assetsToLink(
      List<EntityReference> linked, List<EntityReference> assets) {
    Set<UUID> linkedIds = idsOf(linked);
    return listOrEmpty(distinctById(assets)).stream()
        .filter(asset -> !linkedIds.contains(asset.getId()))
        .toList();
  }

  /** The links in {@code linked} that {@code assets} names. */
  static List<EntityReference> assetsToUnlink(
      List<EntityReference> linked, List<EntityReference> assets) {
    Set<UUID> requestedIds = idsOf(assets);
    return listOrEmpty(linked).stream().filter(ref -> requestedIds.contains(ref.getId())).toList();
  }

  private static Set<UUID> idsOf(List<EntityReference> refs) {
    return listOrEmpty(refs).stream().map(EntityReference::getId).collect(Collectors.toSet());
  }

  private static ChangeDescription linkChange(
      ContextFile file, List<EntityReference> added, List<EntityReference> removed) {
    ChangeDescription change = new ChangeDescription().withPreviousVersion(file.getVersion());
    if (!added.isEmpty()) {
      fieldAdded(change, FIELD_RELATED_ENTITIES, added);
    }
    if (!removed.isEmpty()) {
      fieldDeleted(change, FIELD_RELATED_ENTITIES, removed);
    }
    return change;
  }

  /**
   * Reindexes the file and records the change event the request would have, timed now: the
   * response is the file, so the event filter cannot take it from the body. The file is loaded with
   * what its search document carries first, or the full-document rewrite would blank those fields.
   */
  private void recordLinkChange(String updatedBy, ContextFile file, ChangeDescription change) {
    if (!isNullOrEmptyChangeDescription(change)) {
      hydrateForSearchIndex(List.of(file));
      file.setChangeDescription(change);
      file.setIncrementalChangeDescription(change);
      postUpdate(file, file);
      ChangeEvent event =
          ChangeEventHandler.entityChangeEvent(updatedBy, EventType.ENTITY_UPDATED, file)
              .withTimestamp(System.currentTimeMillis());
      daoCollection.changeEventDAO().insert(JsonUtils.pojoToJson(event));
    }
  }

  // Listing totals are cached per filter and dropped only on create or delete, but a link change
  // moves the file in or out of an asset's relatedEntityId listing.
  @Override
  protected void postUpdate(ContextFile original, ContextFile updated) {
    super.postUpdate(original, updated);
    if (changesRelatedEntities(updated.getIncrementalChangeDescription())) {
      ListCountCache.invalidate(entityType);
    }
  }

  private static boolean changesRelatedEntities(ChangeDescription change) {
    return change != null
        && Stream.concat(
                listOrEmpty(change.getFieldsAdded()).stream(),
                listOrEmpty(change.getFieldsDeleted()).stream())
            .anyMatch(field -> FIELD_RELATED_ENTITIES.equals(field.getName()));
  }

  @Override
  public void storeEntity(ContextFile file, boolean update) {
    EntityReference folder = file.getFolder();
    file.withFolder(null);
    store(file, update);
    file.withFolder(folder);
  }

  @Override
  protected void storeEntityWithVersion(ContextFile file, boolean update, Double expectedVersion) {
    EntityReference folder = file.getFolder();
    file.withFolder(null);
    try {
      store(file, update, expectedVersion);
    } finally {
      file.withFolder(folder);
    }
  }

  @Override
  protected void storeEntityWithVersion(
      ContextFile file, boolean update, Double expectedVersion, Long expectedUpdatedAt) {
    if (expectedUpdatedAt == null) {
      storeEntityWithVersion(file, update, expectedVersion);
    } else {
      EntityReference folder = file.getFolder();
      file.withFolder(null);
      try {
        int updatedRows =
            contextFileDAO.updateWithVersionAndTimestamp(
                file.getId().toString(),
                file.getFullyQualifiedName(),
                serializeForStorage(file),
                expectedVersion.toString(),
                expectedUpdatedAt);
        if (updatedRows == 0) {
          throw new PreconditionFailedException(
              "The entity has been modified by another user. Please refresh and retry.");
        }
        invalidate(file);
      } finally {
        file.withFolder(folder);
      }
    }
  }

  @Override
  public void storeRelationships(ContextFile file) {
    if (file.getFolder() != null) {
      addRelationship(
          file.getFolder().getId(),
          file.getId(),
          FOLDER_ENTITY,
          CONTEXT_FILE_ENTITY,
          Relationship.CONTAINS);
    }
  }

  // Memory cleanup runs in these hooks while the file -> memory MENTIONED_IN edges still exist; a
  // hard delete's cleanup() removes them before postDelete. Archiving keeps the memories, restoring
  // brings them back, and a permanent delete releases them.
  @Override
  @Transaction
  protected void softDeleteAdditionalChildren(UUID fileId, String deletedBy) {
    memorySourceLifecycle().archiveExtractedMemories(fileId, CONTEXT_FILE_ENTITY);
  }

  @Override
  @Transaction
  protected void hardDeleteAdditionalChildren(UUID fileId, String deletedBy) {
    memorySourceLifecycle().releaseExtractedMemories(fileId, CONTEXT_FILE_ENTITY);
  }

  /**
   * A permanent delete that leaves a memory a person decided (its release was refused) still drops
   * the memory's source edge when cleanup() runs. Capture such memories while that edge stands, and
   * reindex them once cleanup has committed, so the search document no longer names the deleted
   * file. A refresh inside {@link #hardDeleteAdditionalChildren} would re-embed the file before the
   * edge is gone.
   */
  @Override
  protected Runnable preparePostDeleteCleanup(List<ContextFile> files) {
    List<Runnable> reindexRefused =
        files.stream()
            .map(
                file ->
                    memorySourceLifecycle()
                        .reindexRefusedMemoriesAfterSourceDelete(file.getId(), CONTEXT_FILE_ENTITY))
            .toList();
    return () -> reindexRefused.forEach(Runnable::run);
  }

  // Runs for a single restore and for each file of a restored folder, once the file is live again.
  @Override
  @Transaction
  protected void restoreAdditionalChildren(UUID fileId, String restoredBy) {
    memorySourceLifecycle().restoreExtractedMemories(fileId, CONTEXT_FILE_ENTITY);
  }

  private MemorySourceLifecycle memorySourceLifecycle() {
    return new MemorySourceLifecycle(memoryRepository());
  }

  private static ContextMemoryRepository memoryRepository() {
    return (ContextMemoryRepository) Entity.getEntityRepository(Entity.CONTEXT_MEMORY);
  }

  @Override
  public void restorePatchAttributes(ContextFile original, ContextFile updated) {
    updated.withFolder(original.getFolder());
  }

  @Override
  public EntityUpdater getUpdater(
      ContextFile original, ContextFile updated, Operation operation, ChangeSource source) {
    return new ContextFileUpdater(original, updated, operation);
  }

  private EntityReference getFolder(ContextFile file) {
    return getFromEntityRef(file.getId(), Relationship.CONTAINS, FOLDER_ENTITY, false);
  }

  public ContextFile moveContextFile(UUID id, EntityReference newFolderRef, String user) {
    ContextFile original =
        Entity.getEntity(
            CONTEXT_FILE_ENTITY,
            id,
            "folder,owners,tags,domains,dataProducts",
            Include.NON_DELETED);
    ContextFile updated = JsonUtils.deepCopy(original, ContextFile.class);

    EntityReference resolvedFolder = null;
    if (newFolderRef != null && newFolderRef.getId() != null) {
      Folder folder =
          Entity.getEntity(FOLDER_ENTITY, newFolderRef.getId(), "", Include.NON_DELETED);
      resolvedFolder = folder.getEntityReference();
    }
    updated.setFolder(resolvedFolder);
    if (hasMoved(original, updated)) {
      ContainerDomains.assign(updated, resolvedFolder);
      authorizeDomainWrite(
          original,
          updated,
          ChangeActor.recorded(user, ImpersonationContext.getImpersonatedBy()),
          Edit.Kind.PUT);
    }
    validateNoDuplicateFileName(original.getName(), resolvedFolder, updated.getId());
    setFullyQualifiedName(updated);
    EntityUtil.recordWriter(updated, user);
    updated.setUpdatedAt(System.currentTimeMillis());

    ContextFileUpdater updater = new ContextFileUpdater(original, updated, Operation.PUT);
    updater.update();
    emitMoveChangeEvent(original, updated);
    return updated;
  }

  /**
   * A moved file takes its folder's domain, also when a bot, whose PUT keeps the stored one, moves
   * it.
   */
  @Override
  protected List<EntityReference> writtenDomains(
      ContextFile original, ContextFile updated, Operation operation, boolean byBot) {
    return super.writtenDomains(
        original, updated, operation, byBot && !hasMoved(original, updated));
  }

  private static boolean hasMoved(ContextFile original, ContextFile updated) {
    return !Objects.equals(
        EntityUtil.getId(original.getFolder()), EntityUtil.getId(updated.getFolder()));
  }

  private void emitMoveChangeEvent(ContextFile original, ContextFile updated) {
    if (updated.getChangeDescription() == null
        || isNullOrEmptyChangeDescription(updated.getChangeDescription())) {
      return;
    }
    try {
      ChangeEvent changeEvent =
          new ChangeEvent()
              .withId(UUID.randomUUID())
              .withEventType(EventType.ENTITY_UPDATED)
              .withEntityType(entityType)
              .withEntityId(updated.getId())
              .withEntityFullyQualifiedName(updated.getFullyQualifiedName())
              .withUserName(updated.getUpdatedBy())
              .withPreviousVersion(original.getVersion())
              .withCurrentVersion(updated.getVersion())
              .withTimestamp(System.currentTimeMillis())
              .withEntity(updated);
      Entity.getCollectionDAO().changeEventDAO().insert(JsonUtils.pojoToJson(changeEvent));
    } catch (Exception e) {
      LOG.error("Failed to insert change event for context file move", e);
    }
  }

  public class ContextFileUpdater extends EntityUpdater {
    // Captured before consolidation can rebase original or hand a pass the previous version.
    private final ContextFile requested;
    private final boolean wasOrgWide;
    private boolean sharingFollowed;

    public ContextFileUpdater(ContextFile original, ContextFile updated, Operation operation) {
      super(original, updated, operation);
      keepStoredContent(original, updated);
      // Consolidated edits still need distinct timestamps for conditional processing writes.
      if (original.getUpdatedAt() != null && updated.getUpdatedAt() != null) {
        updated.setUpdatedAt(Math.max(updated.getUpdatedAt(), original.getUpdatedAt() + 1));
      }
      requested = updated;
      wasOrgWide = ContextFileVisibility.isOrgWide(original);
    }

    private static void keepStoredContent(ContextFile original, ContextFile updated) {
      updated.setAssetId(original.getAssetId());
      updated.setHeadContentId(original.getHeadContentId());
    }

    @Override
    protected void resetForRetryAttempt() {
      sharingFollowed = false;
    }

    @Override
    public void entitySpecificUpdate(boolean consolidatingChanges) {
      recordChange("fileType", original.getFileType(), updated.getFileType());
      recordChange(
          "processingStatus", original.getProcessingStatus(), updated.getProcessingStatus());
      recordChange("processingError", original.getProcessingError(), updated.getProcessingError());
      recordChange(
          "extractionStats", original.getExtractionStats(), updated.getExtractionStats(), true);
      recordChange("extractedText", original.getExtractedText(), updated.getExtractedText());
      recordChange("pageCount", original.getPageCount(), updated.getPageCount());
      updateShareConfig();
      followSharing();
      updateFolder();
      updateRelatedEntities();
      moveContents();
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

    private void updateRelatedEntities() {
      // A PUT body (CreateContextFile) has no links, so a PUT that leaves them out keeps them.
      if (operation == Operation.PUT && updated.getRelatedEntities() == null) {
        updated.setRelatedEntities(original.getRelatedEntities());
      }
      updateFromRelationships(
          FIELD_RELATED_ENTITIES,
          CONTEXT_FILE_ENTITY,
          listOrEmpty(original.getRelatedEntities()),
          listOrEmpty(updated.getRelatedEntities()),
          Relationship.RELATED_TO,
          CONTEXT_FILE_ENTITY,
          original.getId());
    }

    /**
     * A PUT body (CreateContextFile) has no shareConfig, so a PUT that leaves it out keeps the
     * stored sharing; sharing is edited only through PATCH, which the resource guards with an
     * owner-only check. Without this, the null the mapper produces would be diffed against a stored
     * Private/Shared config, recorded as fieldDeleted, and persisted — silently making the file
     * org-wide.
     */
    private void updateShareConfig() {
      if (operation == Operation.PUT && updated.getShareConfig() == null) {
        updated.setShareConfig(original.getShareConfig());
      }
      recordChange("shareConfig", original.getShareConfig(), updated.getShareConfig(), true);
    }

    /**
     * Once per attempt, inside this write: when the file turns restricted or org-wide, its memories
     * follow (ADR:2026-09-29-context-file-memory-reuse). Other share edits leave them as they are.
     */
    private void followSharing() {
      boolean orgWide = ContextFileVisibility.isOrgWide(requested);
      if (!sharingFollowed && orgWide != wasOrgWide) {
        sharingFollowed = true;
        MemorySourceSharing sharing = new MemorySourceSharing(memoryRepository());
        if (orgWide) {
          sharing.followSourceOpening(requested);
        } else {
          sharing.followSourceRestriction(requested);
        }
      }
    }

    private void updateFolder() {
      EntityReference oldFolder = original.getFolder();
      EntityReference newFolder = updated.getFolder();
      if (!recordChange("folder", oldFolder, newFolder, true, entityReferenceMatch)) {
        return;
      }
      if (oldFolder != null) {
        deleteRelationship(
            oldFolder.getId(),
            FOLDER_ENTITY,
            updated.getId(),
            CONTEXT_FILE_ENTITY,
            Relationship.CONTAINS);
      }
      if (newFolder != null) {
        addRelationship(
            newFolder.getId(),
            updated.getId(),
            FOLDER_ENTITY,
            CONTEXT_FILE_ENTITY,
            Relationship.CONTAINS);
      }
    }
  }

  @Override
  protected void entitySpecificCleanup(ContextFile entityInterface) {
    List<ContextFileContent> contents =
        new ArrayList<>(contentRepository.listByContextFileId(entityInterface.getId()));
    if (contents.isEmpty()) {
      UUID headContentId = parseUuid(entityInterface.getHeadContentId());
      if (headContentId != null) {
        try {
          ContextFileContent headContent = contentRepository.getById(headContentId);
          if (headContent != null) {
            contents.add(headContent);
          }
        } catch (Exception ignored) {
          // Fall through to legacy asset cleanup when the content row was never persisted.
        }
      }
    }

    for (ContextFileContent content : contents) {
      deleteContentSnapshot(content);
    }

    if (contents.isEmpty()
        && entityInterface.getAssetId() != null
        && !entityInterface.getAssetId().isEmpty()) {
      deleteAsset(entityInterface.getAssetId());
    }
  }

  public ContextFileContent getContentById(String id) {
    UUID contentId = parseUuid(id);
    return contentId == null ? null : contentRepository.getById(contentId);
  }

  /** Reads the current extracted text shared by indexing and authorized passage reads. */
  public String getCanonicalText(ContextFile file) {
    String text = file.getExtractedText();
    try {
      final ContextFileContent content = getContentById(file.getHeadContentId());
      if (content != null
          && content.getContextFile() != null
          && file.getId().equals(content.getContextFile().getId())) {
        text = content.getExtractedText();
      }
    } catch (EntityNotFoundException e) {
      LOG.debug("Context file {} has no current content snapshot", file.getId(), e);
    }
    return Objects.toString(text, "");
  }

  /**
   * Whether any live document is a view of this stored asset. A file can reach the Context Center
   * from somewhere that has its own copy of the blob — a chat attachment — and that owner needs to
   * know whether deleting its copy would take a document's content with it.
   */
  public boolean existsForAsset(String assetId) {
    return assetId != null && contextFileDAO.countByAssetId(assetId) > 0;
  }

  /** The live documents that are views of this stored asset. */
  public List<ContextFile> findByAsset(String assetId) {
    if (assetId == null) {
      return List.of();
    }
    return contextFileDAO.findByAssetId(assetId).stream()
        .map(json -> JsonUtils.readValue(json, ContextFile.class))
        .toList();
  }

  public List<ContextFile> listByExtractedSourceHash(String sourceHash, UUID excludeId) {
    return JsonUtils.readObjects(
        contextFileDAO.listByExtractedSourceHash(sourceHash, excludeId.toString()),
        ContextFile.class);
  }

  public void validateNoDuplicateFileName(String fileName, EntityReference folder, UUID excludeId) {
    if (fileName == null || fileName.isBlank()) {
      return;
    }
    String folderId = folder == null ? null : folder.getId().toString();
    String excludedId = excludeId == null ? null : excludeId.toString();
    int count =
        contextFileDAO.countByFileNameInFolder(
            fileName.trim(), folderId, excludedId, Relationship.CONTAINS.ordinal());
    if (count > 0) {
      throw new BadRequestException(String.format(DUPLICATE_FILE_NAME_MESSAGE, fileName.trim()));
    }
    // A soft-deleted (archived) file keeps its name reserved so it can still be restored, so a
    // same-name create would otherwise fail the DB unique constraint with a generic "Entity already
    // exists". Detect it here and tell the user where to resolve it instead.
    int archivedCount =
        contextFileDAO.countArchivedByFileNameInFolder(
            fileName.trim(), folderId, excludedId, Relationship.CONTAINS.ordinal());
    if (archivedCount > 0) {
      throw new BadRequestException(String.format(ARCHIVED_FILE_NAME_MESSAGE, fileName.trim()));
    }
  }

  public ResultList<ContextFile> listByUpdatedAt(
      UriInfo uriInfo,
      EntityUtil.Fields fields,
      ListFilter filter,
      int limitParam,
      String before,
      String after,
      OrderBy orderBy) {
    int total = ListCountCache.getOrCompute(entityType, filter, () -> dao.listCount(filter));
    List<ContextFile> entities = new ArrayList<>();
    if (limitParam <= 0) {
      return getResultList(entities, null, null, total);
    }

    if (before != null && !before.isEmpty()) {
      UpdatedAtCursor cursor = parseUpdatedAtCursor(before);
      List<String> jsons =
          orderBy == OrderBy.ASC
              ? contextFileDAO.listBeforeByUpdatedAtAsc(
                  filter.getQueryParams(),
                  filter.getCondition(),
                  limitParam + 1,
                  cursor.updatedAt(),
                  cursor.id())
              : contextFileDAO.listBeforeByUpdatedAtDesc(
                  filter.getQueryParams(),
                  filter.getCondition(),
                  limitParam + 1,
                  cursor.updatedAt(),
                  cursor.id());
      entities = hydrateList(jsons, fields, uriInfo, filter);
      String beforeCursor = null;
      String afterCursor = null;
      if (entities.size() > limitParam) {
        entities.remove(0);
        beforeCursor = updatedAtCursorValue(entities.get(0));
      }
      if (!entities.isEmpty()) {
        afterCursor = updatedAtCursorValue(entities.get(entities.size() - 1));
      }
      return getResultList(entities, beforeCursor, afterCursor, total);
    }

    List<String> jsons;
    if (after == null || after.isEmpty()) {
      jsons =
          orderBy == OrderBy.ASC
              ? contextFileDAO.listByUpdatedAtAsc(
                  filter.getQueryParams(), filter.getCondition(), limitParam + 1)
              : contextFileDAO.listByUpdatedAtDesc(
                  filter.getQueryParams(), filter.getCondition(), limitParam + 1);
    } else {
      UpdatedAtCursor cursor = parseUpdatedAtCursor(after);
      jsons =
          orderBy == OrderBy.ASC
              ? contextFileDAO.listAfterByUpdatedAtAsc(
                  filter.getQueryParams(),
                  filter.getCondition(),
                  limitParam + 1,
                  cursor.updatedAt(),
                  cursor.id())
              : contextFileDAO.listAfterByUpdatedAtDesc(
                  filter.getQueryParams(),
                  filter.getCondition(),
                  limitParam + 1,
                  cursor.updatedAt(),
                  cursor.id());
    }

    entities = hydrateList(jsons, fields, uriInfo, filter);
    String beforeCursor =
        after == null || after.isEmpty() || entities.isEmpty()
            ? null
            : updatedAtCursorValue(entities.get(0));
    String afterCursor = null;
    if (entities.size() > limitParam) {
      entities.remove(limitParam);
      afterCursor = updatedAtCursorValue(entities.get(limitParam - 1));
    }
    return getResultList(entities, beforeCursor, afterCursor, total);
  }

  private List<ContextFile> hydrateList(
      List<String> jsons, EntityUtil.Fields fields, UriInfo uriInfo, ListFilter filter) {
    List<ContextFile> entities = JsonUtils.readObjects(jsons, ContextFile.class);
    setFieldsInBulk(fields, entities, filter);
    entities.forEach(entity -> withHref(uriInfo, entity));
    return entities;
  }

  private UpdatedAtCursor parseUpdatedAtCursor(String cursor) {
    Map<String, String> cursorMap = parseCursorMap(RestUtil.decodeCursor(cursor));
    String updatedAt = cursorMap.get("updatedAt");
    String id = cursorMap.get("id");
    if (updatedAt == null || updatedAt.isBlank() || id == null || id.isBlank()) {
      throw new BadRequestException("Invalid cursor for orderBy pagination");
    }
    try {
      return new UpdatedAtCursor(Long.parseLong(updatedAt), id);
    } catch (NumberFormatException e) {
      throw new BadRequestException("Invalid cursor for orderBy pagination");
    }
  }

  /** The cursor of a listing ordered by update time that stands on {@code file}. */
  public String updatedAtCursor(final ContextFile file) {
    return RestUtil.encodeCursor(updatedAtCursorValue(file));
  }

  private String updatedAtCursorValue(ContextFile file) {
    return JsonUtils.pojoToJson(
        Map.of("updatedAt", String.valueOf(file.getUpdatedAt()), "id", file.getId().toString()));
  }

  private record UpdatedAtCursor(long updatedAt, String id) {}

  /**
   * The Documents listing's filter. {@code relatedEntityId} keeps the files linked to that asset,
   * a condition only files have, so it is not on the shared {@link ListFilter}
   * (ADR:2026-12-07-documents-link-data-assets-through-related-entities).
   */
  public static class ContextFileListFilter extends ListFilter {
    public static final String RELATED_ENTITY_ID = "relatedEntityId";

    public ContextFileListFilter(Include include) {
      super(include);
    }

    @Override
    public String getCondition(String tableName) {
      String condition = super.getCondition(tableName);
      String relatedEntityCondition = getRelatedEntityCondition();
      return relatedEntityCondition.isEmpty()
          ? condition
          : condition + " AND " + relatedEntityCondition;
    }

    String getRelatedEntityCondition() {
      String relatedEntityId = getQueryParam(RELATED_ENTITY_ID);
      String condition = "";
      if (!nullOrEmpty(relatedEntityId)) {
        addQueryParam("relatedEntityIdParam", relatedEntityId);
        condition =
            String.format(
                "(id IN (SELECT entity_relationship.toId FROM entity_relationship "
                    + "WHERE entity_relationship.fromId = :relatedEntityIdParam "
                    + "AND entity_relationship.toEntity = '%s' "
                    + "AND entity_relationship.relation = %d))",
                CONTEXT_FILE_ENTITY, Relationship.RELATED_TO.ordinal());
      }
      return condition;
    }
  }

  private UUID parseUuid(String value) {
    if (value == null || value.isEmpty()) {
      return null;
    }
    try {
      return UUID.fromString(value);
    } catch (IllegalArgumentException ex) {
      return null;
    }
  }

  private void deleteContentSnapshot(ContextFileContent content) {
    if (content.getAssetId() != null && !content.getAssetId().isEmpty()) {
      deleteAsset(content.getAssetId());
    }

    contentRepository.delete(ADMIN_USER_NAME, content.getId(), false, true);
  }

  private void deleteAsset(String assetId) {
    Asset asset = null;
    try {
      asset = assetRepository.getById(assetId);
    } catch (Exception ignored) {
      // If the asset metadata is already gone, continue deleting any remaining references.
    }
    if (asset != null) {
      deleteAsset(asset);
    } else {
      assetRepository.delete(assetId);
    }
  }

  /** Collate overrides this to retain shared chat assets and select their original store. */
  public void deleteAsset(Asset asset) {
    AssetService assetService = AssetServiceFactory.getService();
    String assetId = asset.getId();
    if (assetService != null) {
      try {
        assetService
            .delete(asset)
            .thenRun(() -> assetRepository.delete(assetId))
            .exceptionally(
                ex -> {
                  LOG.error(
                      "Failed to delete asset {} from storage, metadata retained", assetId, ex);
                  return null;
                });
      } catch (RejectedExecutionException e) {
        LOG.warn(
            "Object delete queue is full for asset {}. Storage cleanup deferred and metadata retained",
            assetId,
            e);
      }
    } else {
      assetRepository.delete(assetId);
    }
  }
}
