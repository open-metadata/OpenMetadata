package org.openmetadata.service.jdbi3;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import org.jdbi.v3.core.Jdbi;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.schema.attachments.Asset;
import org.openmetadata.schema.entity.data.ContextFile;
import org.openmetadata.schema.entity.data.ExtractionStats;
import org.openmetadata.schema.entity.data.Folder;
import org.openmetadata.schema.entity.data.ProcessingStatus;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.change.ChangeSource;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.search.IndexMappingLoader;
import org.openmetadata.service.Entity;
import org.openmetadata.service.attachments.AssetService;
import org.openmetadata.service.attachments.AssetServiceFactory;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.EntityRepository.Operation;
import org.openmetadata.service.search.PropagationDescriptor;
import org.openmetadata.service.search.SearchConstants;
import org.openmetadata.service.util.EntityUtil.Fields;

@Isolated
class ContextFileRepositoryTest {
  private static final String NEVER_EXTRACTED = "neverExtracted";
  private ContextFileRepository repository;
  private final CollectionDAO.AssetDAO assets = mock(CollectionDAO.AssetDAO.class);

  @BeforeEach
  void setUp() {
    CollectionDAO dao = mock(CollectionDAO.class);
    when(dao.contextFileDAO()).thenReturn(mock(CollectionDAO.ContextFileDAO.class));
    when(dao.contextFileContentDAO()).thenReturn(mock(CollectionDAO.ContextFileContentDAO.class));
    when(dao.assetDAO()).thenReturn(assets);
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

  @Test
  void aFileTakesOnlyItsFoldersDomain() {
    EntityReference finance = domain("Finance");
    Folder folder =
        new Folder()
            .withId(UUID.randomUUID())
            .withDomains(List.of(finance))
            .withOwners(List.of(new EntityReference().withId(UUID.randomUUID()).withType("user")))
            .withTags(List.of(new TagLabel().withTagFQN("PII.Sensitive")));
    ContextFile file = storedFile();

    repository.applyInheritance(file, repository.getFields("domains,owners,tags"), folder);

    assertEquals(
        List.of(finance.getId()), file.getDomains().stream().map(EntityReference::getId).toList());
    assertEquals(Boolean.TRUE, file.getDomains().getFirst().getInherited());
    assertNull(file.getOwners());
    assertNull(file.getTags());
  }

  @Test
  void aFilesOwnDomainWinsOverItsFolders() {
    EntityReference legal = domain("Legal");
    ContextFile file = storedFile().withDomains(List.of(legal));
    Folder folder = new Folder().withId(UUID.randomUUID()).withDomains(List.of(domain("Finance")));
    Fields fields = repository.getFields("domains");

    assertFalse(repository.requiresParentForInheritance(file, fields));
    repository.applyInheritance(file, fields, folder);

    assertEquals(List.of(legal), file.getDomains());
  }

  @Test
  void onlyADomainsReadLoadsTheFolder() {
    ContextFile file = storedFile();

    assertTrue(repository.requiresParentForInheritance(file, repository.getFields("domains")));
    assertFalse(repository.requiresParentForInheritance(file, repository.getFields("owners,tags")));
  }

  @Test
  void aFoldersOwnersDoNotReachItsFilesSearchEntries() {
    Jdbi jdbi = mock(Jdbi.class);
    CollectionDAO dao = mock(CollectionDAO.class);
    when(jdbi.onDemand(CollectionDAO.class)).thenReturn(dao);
    when(dao.folderDAO()).thenReturn(mock(CollectionDAO.FolderDAO.class));
    List<PropagationDescriptor> descriptors =
        new FolderRepository(jdbi).getSearchPropagationDescriptors();

    assertFalse(descriptor(descriptors, Entity.FIELD_OWNERS).reaches(Entity.CONTEXT_FILE));
    assertTrue(descriptor(descriptors, Entity.FIELD_DOMAINS).reaches(Entity.CONTEXT_FILE));
  }

  private static PropagationDescriptor descriptor(
      List<PropagationDescriptor> descriptors, String field) {
    return descriptors.stream()
        .filter(descriptor -> field.equals(descriptor.fieldName()))
        .findFirst()
        .orElseThrow();
  }

  private static EntityReference domain(String name) {
    return new EntityReference().withId(UUID.randomUUID()).withType(Entity.DOMAIN).withName(name);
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

  private ContextFile storedFile() {
    return new ContextFile()
        .withId(UUID.randomUUID())
        .withName("report")
        .withUpdatedBy(Entity.ADMIN_USER_NAME)
        .withAssetId("stored-asset")
        .withHeadContentId(UUID.randomUUID().toString());
  }
}
