package org.openmetadata.service.jdbi3;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.jdbi.v3.core.Jdbi;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.openmetadata.schema.attachments.Asset;
import org.openmetadata.schema.entity.context.MemoryShareConfig;
import org.openmetadata.schema.entity.context.MemoryVisibility;
import org.openmetadata.schema.entity.data.ContextFile;
import org.openmetadata.schema.entity.data.ContextFileContent;
import org.openmetadata.schema.entity.data.ExtractionStats;
import org.openmetadata.schema.entity.data.Folder;
import org.openmetadata.schema.entity.data.ProcessingStatus;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.type.change.ChangeSource;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.search.IndexMappingLoader;
import org.openmetadata.service.Entity;
import org.openmetadata.service.attachments.AssetService;
import org.openmetadata.service.attachments.AssetServiceFactory;
import org.openmetadata.service.cache.ListCountCache;
import org.openmetadata.service.events.lifecycle.OrderedLaneExecutor;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.CoreRelationshipDAOs.EntityRelationshipRecord;
import org.openmetadata.service.jdbi3.EntityRepository.Operation;
import org.openmetadata.service.search.SearchConstants;
import org.openmetadata.service.search.vector.VectorDocBuilder;
import org.openmetadata.service.search.vector.client.EmbeddingClient;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.EntityUtil.Fields;

@Isolated
class ContextFileRepositoryTest {
  private static final String NEVER_EXTRACTED = "neverExtracted";
  private ContextFileRepository repository;
  private final CollectionDAO.AssetDAO assets = mock(CollectionDAO.AssetDAO.class);
  private final CollectionDAO.ContextFileContentDAO contents =
      mock(CollectionDAO.ContextFileContentDAO.class);
  private final CollectionDAO.EntityRelationshipDAO relationships =
      mock(CollectionDAO.EntityRelationshipDAO.class);

  @BeforeEach
  void setUp() {
    CollectionDAO dao = mock(CollectionDAO.class);
    when(dao.contextFileDAO()).thenReturn(mock(CollectionDAO.ContextFileDAO.class));
    when(dao.contextFileContentDAO()).thenReturn(contents);
    when(dao.assetDAO()).thenReturn(assets);
    when(dao.relationshipDAO()).thenReturn(relationships);
    Entity.setCollectionDAO(dao);
    Jdbi jdbi = mock(Jdbi.class);
    when(jdbi.onDemand(CollectionDAO.class)).thenReturn(dao);
    repository = new ContextFileRepository(jdbi);
  }

  @AfterEach
  void tearDown() {
    Entity.cleanup();
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void assetMetadataIsRemovedOnlyAfterStorageDeletionSucceeds(boolean failure) {
    Asset asset = new Asset().withId(UUID.randomUUID().toString());
    AtomicReference<String> stored = new AtomicReference<>(JsonUtils.pojoToJson(asset));
    when(assets.getById(asset.getId())).thenAnswer(call -> stored.get());
    doAnswer(
            call -> {
              stored.set(null);
              return null;
            })
        .when(assets)
        .delete(asset.getId());
    AssetService storage = mock(AssetService.class);
    CompletableFuture<Void> deleted = new CompletableFuture<>();
    when(storage.delete(asset)).thenReturn(deleted);
    try (var factory = mockStatic(AssetServiceFactory.class)) {
      factory.when(AssetServiceFactory::getService).thenReturn(storage);

      repository.deleteAsset(asset);

      assertEquals(asset.getId(), repository.getAssetRepository().getById(asset.getId()).getId());
      if (failure) {
        deleted.completeExceptionally(new IllegalStateException("Storage unavailable"));
        assertEquals(asset.getId(), repository.getAssetRepository().getById(asset.getId()).getId());
      } else {
        deleted.complete(null);
        assertThrows(
            EntityNotFoundException.class,
            () -> repository.getAssetRepository().getById(asset.getId()));
      }
    }
  }

  @ParameterizedTest
  @EnumSource(
      value = Operation.class,
      names = {"PATCH", "PUT"})
  void updatesKeepStoredContentReferences(Operation operation) {
    ContextFile original = storedFile();
    ContextFile updated =
        JsonUtils.deepCopy(original, ContextFile.class)
            .withAssetId("another-asset")
            .withHeadContentId(UUID.randomUUID().toString())
            .withDescription("Updated description");

    repository.getUpdater(original, updated, operation, ChangeSource.MANUAL);

    assertEquals(original.getAssetId(), updated.getAssetId());
    assertEquals(original.getHeadContentId(), updated.getHeadContentId());
    assertEquals("Updated description", updated.getDescription());
  }

  @ParameterizedTest
  @EnumSource(
      value = Operation.class,
      names = {"PATCH", "PUT"})
  void updatesCannotClearStoredContentReferences(Operation operation) {
    ContextFile original = storedFile();
    ContextFile updated =
        new ContextFile()
            .withId(original.getId())
            .withName(original.getName())
            .withUpdatedBy(Entity.ADMIN_USER_NAME);

    repository.getUpdater(original, updated, operation, ChangeSource.MANUAL);

    assertEquals(original.getAssetId(), updated.getAssetId());
    assertEquals(original.getHeadContentId(), updated.getHeadContentId());
  }

  /**
   * A PUT body (CreateContextFile) has no shareConfig, so a PUT that leaves it out must keep the
   * stored sharing. Without the preserve-on-PUT branch, the null the mapper produces would be
   * diffed against a stored Private/Shared config, recorded as fieldDeleted, and persisted —
   * silently making the file org-wide.
   */
  @ParameterizedTest
  @EnumSource(
      value = MemoryVisibility.class,
      names = {"PRIVATE", "SHARED"})
  void aPutThatOmitsShareConfigKeepsTheStoredSharing(MemoryVisibility visibility) {
    ContextFile original = storedFile().withShareConfig(shareConfig(visibility));
    ContextFile updated = JsonUtils.deepCopy(original, ContextFile.class).withShareConfig(null);

    runEntitySpecificUpdate(original, updated, Operation.PUT);

    assertEquals(original.getShareConfig(), updated.getShareConfig());
  }

  /**
   * A PATCH that explicitly clears shareConfig (sets it to null) is a deliberate edit and must
   * still clear it — the preserve-on-PUT branch must not fire for PATCH.
   */
  @Test
  void aPatchThatClearsShareConfigStillClearsIt() {
    ContextFile original = storedFile().withShareConfig(shareConfig(MemoryVisibility.PRIVATE));
    ContextFile updated = JsonUtils.deepCopy(original, ContextFile.class).withShareConfig(null);

    withMemoryRepository(
        () -> {
          runEntitySpecificUpdate(original, updated, Operation.PATCH);
          assertNull(updated.getShareConfig());
        });
  }

  /**
   * A PUT that omits shareConfig must not record a change for it, so the update is a no-op for
   * sharing and no change event claims the file's visibility changed.
   */
  @Test
  void aPutThatOmitsShareConfigRecordsNoSharingChange() {
    ContextFile original = storedFile().withShareConfig(shareConfig(MemoryVisibility.PRIVATE));
    ContextFile updated = JsonUtils.deepCopy(original, ContextFile.class).withShareConfig(null);

    EntityRepository<ContextFile>.EntityUpdater updater =
        repository.getUpdater(original, updated, Operation.PUT, ChangeSource.MANUAL);
    updater.changeDescription = new ChangeDescription();
    updater.entitySpecificUpdate(false);

    assertTrue(updater.changeDescription.getFieldsDeleted().isEmpty());
    assertTrue(updater.changeDescription.getFieldsAdded().isEmpty());
    assertTrue(updater.changeDescription.getFieldsUpdated().isEmpty());
  }

  /**
   * A PATCH that changes shareConfig (e.g., Private -> Entity) still records the change and does
   * not preserve the stored value.
   */
  @Test
  void aPatchThatChangesShareConfigRecordsTheChange() {
    ContextFile original = storedFile().withShareConfig(shareConfig(MemoryVisibility.PRIVATE));
    ContextFile updated =
        JsonUtils.deepCopy(original, ContextFile.class)
            .withShareConfig(shareConfig(MemoryVisibility.ENTITY));

    withMemoryRepository(
        () -> {
          EntityRepository<ContextFile>.EntityUpdater updater =
              repository.getUpdater(original, updated, Operation.PATCH, ChangeSource.MANUAL);
          updater.changeDescription = new ChangeDescription();
          updater.entitySpecificUpdate(false);

          assertEquals(1, updater.changeDescription.getFieldsUpdated().size());
          assertEquals(
              "shareConfig", updater.changeDescription.getFieldsUpdated().getFirst().getName());
        });
  }

  /**
   * A PUT that omits shareConfig preserves it, so followSharing sees no org-wide transition and
   * does not call the memory sharing machinery. This is the memory-re-exposure half of the bug:
   * the accidental wipe was treated as a deliberate opening.
   */
  @ParameterizedTest
  @EnumSource(
      value = MemoryVisibility.class,
      names = {"PRIVATE", "SHARED"})
  void aPutThatOmitsShareConfigDoesNotTriggerMemorySharing(MemoryVisibility visibility) {
    ContextFile original = storedFile().withShareConfig(shareConfig(visibility));
    ContextFile updated = JsonUtils.deepCopy(original, ContextFile.class).withShareConfig(null);

    EntityRepository<ContextFile>.EntityUpdater updater =
        repository.getUpdater(original, updated, Operation.PUT, ChangeSource.MANUAL);
    updater.changeDescription = new ChangeDescription();
    updater.entitySpecificUpdate(false);

    // shareConfig was preserved, so no fieldDeleted for it
    assertTrue(updater.changeDescription.getFieldsDeleted().isEmpty());
  }

  @ParameterizedTest
  @EnumSource(
      value = Operation.class,
      names = {"PATCH", "PUT"})
  void metadataOnlyFilesCannotAcquireContentReferences(Operation operation) {
    ContextFile original =
        new ContextFile()
            .withId(UUID.randomUUID())
            .withName("notes")
            .withUpdatedBy(Entity.ADMIN_USER_NAME);
    ContextFile updated =
        JsonUtils.deepCopy(original, ContextFile.class)
            .withAssetId("another-asset")
            .withHeadContentId(UUID.randomUUID().toString());

    repository.getUpdater(original, updated, operation, ChangeSource.MANUAL);

    assertNull(updated.getAssetId());
    assertNull(updated.getHeadContentId());
  }

  @Test
  void aReadThatAsksForNeverExtractedComputesIt() {
    Fields fields = repository.getFields(NEVER_EXTRACTED);
    ContextFile uploadedWhileOff = uploadedWhileExtractionWasOff();
    ContextFile extracted = extractedIntoNoMemories();

    read(uploadedWhileOff, fields);
    read(extracted, fields);

    assertEquals(Boolean.TRUE, uploadedWhileOff.getNeverExtracted());
    assertEquals(Boolean.FALSE, extracted.getNeverExtracted());
  }

  @Test
  void aReadThatDoesNotAskLeavesNeverExtractedOut() {
    ContextFile file = uploadedWhileExtractionWasOff().withNeverExtracted(true);

    read(file, repository.getFields(""));

    assertNull(file.getNeverExtracted());
  }

  @Test
  void aListComputesNeverExtractedForEachFile() {
    ContextFile uploadedWhileOff = uploadedWhileExtractionWasOff();
    ContextFile extracted = extractedIntoNoMemories();

    repository.setFieldsInBulk(
        repository.getFields(NEVER_EXTRACTED), List.of(uploadedWhileOff, extracted));

    assertEquals(Boolean.TRUE, uploadedWhileOff.getNeverExtracted());
    assertEquals(Boolean.FALSE, extracted.getNeverExtracted());
  }

  @Test
  void neverExtractedIsNeitherStoredNorVersioned() {
    ContextFile file = uploadedWhileExtractionWasOff().withNeverExtracted(true);

    assertFalse(repository.storageJsonNode(file).has(NEVER_EXTRACTED));
    assertFalse(
        JsonUtils.readTree(repository.serializeForVersionHistory(file)).has(NEVER_EXTRACTED));
    assertTrue(repository.storageJsonNode(file).has("headContentId"));
  }

  @Test
  void linkedAssetsAreKeptOutOfTheStoredRow() {
    ContextFile file = storedFile().withRelatedEntities(List.of(asset(Entity.TABLE)));

    assertFalse(repository.storageJsonNode(file).has(ContextFileRepository.FIELD_RELATED_ENTITIES));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        Entity.USER,
        Entity.TEAM,
        Entity.DOMAIN,
        Entity.DATA_PRODUCT,
        ContextFileRepository.CONTEXT_FILE_ENTITY,
        FolderRepository.FOLDER_ENTITY,
        Entity.PAGE,
        Entity.CONTEXT_MEMORY,
        Entity.QUERY,
        Entity.TEST_CASE,
        Entity.DATABASE_SERVICE,
        Entity.GLOSSARY_TERM,
        Entity.TAG,
        Entity.TABLE_COLUMN,
        "relationshipType"
      })
  void onlyDataAssetsCanBeLinked(String type) {
    List<EntityReference> refs = List.of(asset(Entity.TABLE), asset(type));

    BadRequestException refused =
        assertThrows(BadRequestException.class, () -> ContextFileRepository.requireAssets(refs));

    assertEquals(
        "A document's relatedEntities can only be data assets, not " + type + ".",
        refused.getMessage());
  }

  @Test
  void theLinkableTypesAreTheDataAssetAliasLessKnowledgeAndGovernanceTypes() throws IOException {
    IndexMappingLoader.init();
    Set<String> aliasMembers = new TreeSet<>();
    IndexMappingLoader.getInstance()
        .getIndexMapping()
        .forEach(
            (type, mapping) -> {
              List<String> parents = mapping.getParentAliases(null);
              if (parents != null && parents.contains(SearchConstants.DATA_ASSET)) {
                aliasMembers.add(type);
              }
            });
    aliasMembers.removeAll(
        Set.of(
            Entity.PAGE,
            Entity.GLOSSARY_TERM,
            Entity.TAG,
            Entity.DATA_PRODUCT,
            Entity.TABLE_COLUMN));

    assertEquals(aliasMembers, new TreeSet<>(ContextFileRepository.LINKABLE_ASSET_TYPES));
  }

  @Test
  void anAssetThatDoesNotExistIsNotFound() {
    EntityReference table = asset(Entity.TABLE);
    EntityReference gone = asset(Entity.TABLE);
    List<EntityReference> refs = List.of(table, gone);
    try (var entity = mockStatic(Entity.class, CALLS_REAL_METHODS)) {
      entity
          .when(() -> Entity.getEntityReferencesByIds(eq(Entity.TABLE), anyList(), any()))
          .thenReturn(List.of(stored(table, false)));

      EntityNotFoundException missing =
          assertThrows(
              EntityNotFoundException.class,
              () -> ContextFileRepository.requireExistingAssets(refs));

      assertTrue(missing.getMessage().contains(gone.getId().toString()));
    }
  }

  @Test
  void aDeletedAssetIsNotFound() {
    EntityReference table = asset(Entity.TABLE);
    List<EntityReference> refs = List.of(table);
    try (var entity = mockStatic(Entity.class, CALLS_REAL_METHODS)) {
      entity
          .when(() -> Entity.getEntityReferencesByIds(eq(Entity.TABLE), anyList(), any()))
          .thenReturn(List.of(stored(table, true)));

      assertThrows(
          EntityNotFoundException.class, () -> ContextFileRepository.requireExistingAssets(refs));
    }
  }

  @Test
  void existingAssetsAreLinkedWithTheirNames() {
    EntityReference table = asset(Entity.TABLE);
    List<EntityReference> refs = List.of(table);
    try (var entity = mockStatic(Entity.class, CALLS_REAL_METHODS)) {
      entity
          .when(() -> Entity.getEntityReferencesByIds(eq(Entity.TABLE), anyList(), any()))
          .thenReturn(List.of(stored(table, false)));

      List<EntityReference> linked = ContextFileRepository.requireExistingAssets(refs);

      assertEquals(1, linked.size());
      assertEquals("orders", linked.get(0).getName());
      assertNull(ContextFileRepository.requireExistingAssets(null));
    }
  }

  @Test
  void assetsAndNoLinksPassTheAssetCheck() {
    List<EntityReference> assets = List.of(asset(Entity.TABLE), asset(Entity.DASHBOARD));

    assertEquals(assets, ContextFileRepository.requireAssets(assets));
    assertNull(ContextFileRepository.requireAssets(null));
  }

  @Test
  void linkingAndUnlinkingTwiceChangesNothing() {
    EntityReference table = asset(Entity.TABLE);
    EntityReference dashboard = asset(Entity.DASHBOARD);

    assertEquals(
        List.of(dashboard),
        ContextFileRepository.assetsToLink(List.of(table), List.of(table, dashboard, dashboard)));
    assertEquals(
        List.of(), ContextFileRepository.assetsToLink(List.of(table, dashboard), List.of(table)));
    assertEquals(
        List.of(table),
        ContextFileRepository.assetsToUnlink(List.of(table, dashboard), List.of(table)));
    assertEquals(
        List.of(), ContextFileRepository.assetsToUnlink(List.of(dashboard), List.of(table)));
  }

  @Test
  void anAssetNamedTwiceIsLinkedOnce() {
    EntityReference table = asset(Entity.TABLE);
    EntityReference dashboard = asset(Entity.DASHBOARD);

    assertEquals(
        List.of(table, dashboard),
        ContextFileRepository.distinctById(List.of(table, dashboard, table)));
    assertNull(ContextFileRepository.distinctById(null));
  }

  private static EntityReference asset(String type) {
    return new EntityReference().withId(UUID.randomUUID()).withType(type);
  }

  private static EntityReference stored(EntityReference asset, boolean deleted) {
    return new EntityReference()
        .withId(asset.getId())
        .withType(asset.getType())
        .withName("orders")
        .withFullyQualifiedName("mysql.shop.public.orders")
        .withDeleted(deleted);
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void indexingAfterProcessingUsesTheExtractedBody(boolean snapshotExistedAtUpload)
      throws Exception {
    final String extractedText = "Revenue is recognised when the service is delivered.";
    final ContextFile uploaded =
        storedFile()
            .withFullyQualifiedName("report")
            .withProcessingStatus(ProcessingStatus.Uploaded);
    final UUID contentId = UUID.fromString(uploaded.getHeadContentId());
    final ContextFileContent snapshot =
        new ContextFileContent().withId(contentId).withContextFile(uploaded.getEntityReference());
    when(contents.findEntityById(contentId, Include.NON_DELETED))
        .thenReturn(snapshotExistedAtUpload ? snapshot : null);

    try (var executor = new OrderedLaneExecutor((task, failure) -> {})) {
      final Map<String, Object> initialChunk = indexFirstChunk(executor, uploaded);
      assertFalse(initialChunk.get("textToLLMContext").toString().contains(extractedText));

      when(contents.findEntityById(contentId, Include.NON_DELETED))
          .thenReturn(snapshot.withExtractedText(extractedText));
      final ContextFile processed =
          JsonUtils.deepCopy(uploaded, ContextFile.class)
              .withProcessingStatus(ProcessingStatus.Processed)
              .withExtractedText(extractedText);
      final Map<String, Object> processedChunk = indexFirstChunk(executor, processed);

      assertTrue(
          processedChunk.get("textToLLMContext").toString().contains(extractedText),
          processedChunk::toString);
      assertNotEquals(initialChunk.get("fingerprint"), processedChunk.get("fingerprint"));
    }
  }

  private static Map<String, Object> indexFirstChunk(OrderedLaneExecutor executor, ContextFile file)
      throws Exception {
    final EmbeddingClient client = mock(EmbeddingClient.class);
    final FutureTask<Map<String, Object>> task =
        new FutureTask<>(() -> VectorDocBuilder.buildChunkFields(file, client).getFirst());
    executor.submit(file.getId(), task::run);
    return task.get(10, TimeUnit.SECONDS);
  }

  private void read(ContextFile file, Fields fields) {
    repository.setFieldsInternal(file, fields);
    repository.clearFieldsInternal(file, fields);
  }

  private static ContextFile uploadedWhileExtractionWasOff() {
    return new ContextFile()
        .withId(UUID.randomUUID())
        .withName("revenue-recognition.pdf")
        .withUpdatedBy(Entity.ADMIN_USER_NAME)
        .withHeadContentId(UUID.randomUUID().toString())
        .withExtractedText("Revenue is recognised when the service is delivered.")
        .withProcessingStatus(ProcessingStatus.Processed);
  }

  private static ContextFile extractedIntoNoMemories() {
    return uploadedWhileExtractionWasOff()
        .withExtractionStats(
            new ExtractionStats().withChunksTotal(1).withChunksProcessed(1).withPillsCreated(0));
  }

  @Test
  void aFoldersContentsLeaveOutItsFilesLinkedAssets() {
    Jdbi jdbi = mock(Jdbi.class);
    CollectionDAO dao = mock(CollectionDAO.class);
    when(jdbi.onDemand(CollectionDAO.class)).thenReturn(dao);
    when(dao.folderDAO()).thenReturn(mock(CollectionDAO.FolderDAO.class));
    FolderRepository folders = spy(new FolderRepository(jdbi));
    Folder folder = new Folder().withId(UUID.randomUUID());
    doReturn(List.of(asset(ContextFileRepository.CONTEXT_FILE_ENTITY)))
        .when(folders)
        .findTo(
            folder.getId(),
            FolderRepository.FOLDER_ENTITY,
            Relationship.CONTAINS,
            ContextFileRepository.CONTEXT_FILE_ENTITY);
    ContextFileRepository files = spy(repository);
    doReturn(List.of()).when(files).get(isNull(), anyList(), any(Fields.class), any());
    try (var entity = mockStatic(Entity.class, CALLS_REAL_METHODS)) {
      entity
          .when(() -> Entity.getEntityRepository(ContextFileRepository.CONTEXT_FILE_ENTITY))
          .thenReturn(files);

      folders.getChildFileEntities(folder);

      ArgumentCaptor<Fields> read = ArgumentCaptor.forClass(Fields.class);
      verify(files).get(isNull(), anyList(), read.capture(), any());
      assertFalse(read.getValue().contains(ContextFileRepository.FIELD_RELATED_ENTITIES));
      assertTrue(read.getValue().contains(Entity.FIELD_OWNERS));
    }
  }

  @Test
  void onlyDataAssetsAreReadBackAsLinks() {
    ContextFile file = storedFile();
    EntityReference table = asset(Entity.TABLE);
    EntityReference term = asset(Entity.GLOSSARY_TERM);
    when(relationships.findFromBatch(
            List.of(file.getId().toString()),
            Relationship.RELATED_TO.ordinal(),
            Include.NON_DELETED))
        .thenReturn(List.of(edge(table, file), edge(term, file)));
    EntityRelationshipRepository references = mock(EntityRelationshipRepository.class);
    when(references.getEntityReferences(anyList(), eq(Include.NON_DELETED)))
        .thenAnswer(
            call ->
                call.<List<EntityRelationshipRecord>>getArgument(0).stream()
                    .map(
                        record ->
                            new EntityReference()
                                .withId(record.getId())
                                .withType(record.getType())
                                .withName(record.getType()))
                    .toList());
    try (var entity = mockStatic(Entity.class, CALLS_REAL_METHODS)) {
      entity.when(Entity::getEntityRelationshipRepository).thenReturn(references);

      List<EntityReference> linked =
          repository.relatedEntitiesByFileId(List.of(file)).get(file.getId().toString());

      assertEquals(List.of(table.getId()), linked.stream().map(EntityReference::getId).toList());
    }
  }

  private static CollectionDAO.EntityRelationshipObject edge(
      EntityReference asset, ContextFile file) {
    return CollectionDAO.EntityRelationshipObject.builder()
        .fromId(asset.getId().toString())
        .fromEntity(asset.getType())
        .toId(file.getId().toString())
        .toEntity(ContextFileRepository.CONTEXT_FILE_ENTITY)
        .relation(Relationship.RELATED_TO.ordinal())
        .build();
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aLinkChangeDropsTheCachedListingTotals(boolean linksChanged) {
    ContextFile original = storedFile();
    ChangeDescription change = new ChangeDescription().withPreviousVersion(0.1);
    if (linksChanged) {
      EntityUtil.fieldAdded(
          change, ContextFileRepository.FIELD_RELATED_ENTITIES, List.of(asset(Entity.TABLE)));
    } else {
      EntityUtil.fieldUpdated(change, "description", "old", "new");
    }
    ContextFile updated =
        JsonUtils.deepCopy(original, ContextFile.class).withIncrementalChangeDescription(change);
    try (var counts = mockStatic(ListCountCache.class)) {
      repository.postUpdate(original, updated);

      counts.verify(
          () -> ListCountCache.invalidate(ContextFileRepository.CONTEXT_FILE_ENTITY),
          times(linksChanged ? 1 : 0));
    }
  }

  private ContextFile storedFile() {
    return new ContextFile()
        .withId(UUID.randomUUID())
        .withName("report")
        .withUpdatedBy(Entity.ADMIN_USER_NAME)
        .withAssetId("stored-asset")
        .withHeadContentId(UUID.randomUUID().toString());
  }

  private static MemoryShareConfig shareConfig(MemoryVisibility visibility) {
    return new MemoryShareConfig().withVisibility(visibility);
  }

  /**
   * Runs entitySpecificUpdate on a fresh updater with a real ChangeDescription, the way the update
   * flow does. The folders and related entities are left null so updateFolder and
   * updateRelatedEntities are no-ops, and shareConfig preservation keeps followSharing a no-op.
   */
  private void runEntitySpecificUpdate(
      ContextFile original, ContextFile updated, Operation operation) {
    EntityRepository<ContextFile>.EntityUpdater updater =
        repository.getUpdater(original, updated, operation, ChangeSource.MANUAL);
    updater.changeDescription = new ChangeDescription();
    updater.entitySpecificUpdate(false);
  }

  /**
   * Runs assertions with a mock ContextMemoryRepository registered, so followSharing — which a
   * PATCH that changes shareConfig triggers — can complete without a real memory store. The mock
   * returns no linked memories and no referencing memories, so the sharing follow is a no-op.
   */
  private void withMemoryRepository(Runnable assertions) {
    CollectionDAO.EntityExtensionDAO extensions = mock(CollectionDAO.EntityExtensionDAO.class);
    CollectionDAO memoryDao = mock(CollectionDAO.class);
    when(memoryDao.entityExtensionDAO()).thenReturn(extensions);
    when(memoryDao.isInTransaction()).thenReturn(true);
    ContextMemoryRepository memories = mock(ContextMemoryRepository.class);
    when(memories.getDaoCollection()).thenReturn(memoryDao);
    when(memories.findTo(any(), any(), any(Relationship.class), any())).thenReturn(List.of());
    when(memories.findTo(any(), any(), any(Relationship.class), any(), any()))
        .thenReturn(List.of());
    try (var entity = mockStatic(Entity.class, CALLS_REAL_METHODS)) {
      entity.when(() -> Entity.getEntityRepository(Entity.CONTEXT_MEMORY)).thenReturn(memories);
      assertions.run();
    }
  }
}
