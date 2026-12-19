package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.StreamSupport;
import org.apache.commons.lang3.RandomStringUtils;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.util.NamespaceCleanup;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.schema.api.AddTagToAssetsRequest;
import org.openmetadata.schema.api.classification.CreateClassification;
import org.openmetadata.schema.api.classification.CreateTag;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.entity.classification.Classification;
import org.openmetadata.schema.entity.classification.Tag;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.search.AggregationRequest;
import org.openmetadata.schema.type.AssetCertification;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.EntityHistory;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Paging;
import org.openmetadata.schema.type.PredefinedRecognizer;
import org.openmetadata.schema.type.ProviderType;
import org.openmetadata.schema.type.Recognizer;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.InvalidRequestException;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.fluent.Databases;
import org.openmetadata.sdk.models.ListParams;
import org.openmetadata.sdk.models.ListResponse;
import org.openmetadata.sdk.network.HttpClient;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;
import org.openmetadata.service.cache.CacheBundle;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.resources.settings.SettingsCache;
import org.openmetadata.service.util.BulkAssetsOperationResponse;

/**
 * Integration tests for Tag entity operations.
 *
 * <p>Extends BaseEntityIT to inherit common entity tests. Adds tag-specific tests for parent
 * classification, nested tags, and styling.
 *
 * <p>Migrated from: org.openmetadata.service.resources.tags.TagResourceTest
 */
@Execution(ExecutionMode.CONCURRENT)
public class TagResourceIT extends BaseEntityIT<Tag, CreateTag> {

  private static final TestNamespace CLASS_NAMESPACE = new TestNamespace("TagResourceIT");
  private static Classification sharedClassification;

  @BeforeAll
  static void createSharedClassification() {
    final CreateClassification classificationRequest =
        new CreateClassification()
            .withName(CLASS_NAMESPACE.shortPrefix("shared_classification"))
            .withDescription("Shared test classification for TagResourceIT");
    sharedClassification =
        CLASS_NAMESPACE.trackRoot(
            Entity.CLASSIFICATION,
            SdkClients.adminClient().classifications().create(classificationRequest));
  }

  @AfterAll
  static void deleteSharedClassification() {
    NamespaceCleanup.deleteRoots(CLASS_NAMESPACE.drainTrackedRoots());
  }

  // Disable tests that don't apply to Tags
  {
    supportsFollowers = false; // Tags don't support followers
    supportsTags = false; // Tags don't support tags on themselves
    supportsDataProductAssetsSearch = false;
    supportsListHistoryByTimestamp = true;
  }

  /** The tag picker searches this index, so a deleted tag must leave it. */
  @Test
  void test_hardDeletedTag_leavesTheTagSearchIndex(TestNamespace ns) {
    assertHardDeleteRemovesSearchDocument(ns);
  }

  // ===================================================================
  // ABSTRACT METHOD IMPLEMENTATIONS (Required by BaseEntityIT)
  // ===================================================================

  @Override
  protected CreateTag createMinimalRequest(final TestNamespace ns) {
    final CreateTag request = new CreateTag();
    request.setName(ns.shortPrefix("tag"));
    request.setClassification(sharedClassification.getFullyQualifiedName());
    request.setDescription("Test tag created by integration test");

    return request;
  }

  @Override
  protected CreateTag createRequest(final String name, final TestNamespace ns) {
    final CreateTag request = new CreateTag();
    request.setName(name);
    request.setClassification(sharedClassification.getFullyQualifiedName());
    request.setDescription("Test tag");

    return request;
  }

  private static CreateTag tagIn(String name, Classification classification) {
    return new CreateTag()
        .withName(name)
        .withClassification(classification.getFullyQualifiedName())
        .withDescription("Test tag");
  }

  private Classification createClassification(TestNamespace ns) {
    // Add unique suffix to avoid collisions when multiple tests create classifications
    String uniqueSuffix = java.util.UUID.randomUUID().toString().substring(0, 8);
    CreateClassification classificationRequest = new CreateClassification();
    classificationRequest.setName(ns.uniqueShortId() + "_" + "classification" + "_" + uniqueSuffix);
    classificationRequest.setDescription("Test classification for tags");
    return SdkClients.adminClient().classifications().create(classificationRequest);
  }

  @Override
  protected Tag createEntity(CreateTag createRequest) {
    return SdkClients.adminClient().tags().create(createRequest);
  }

  @Override
  protected Tag getEntity(String id) {
    return SdkClients.adminClient().tags().get(id);
  }

  @Override
  protected Tag getEntityByName(String fqn) {
    return SdkClients.adminClient().tags().getByName(fqn);
  }

  @Override
  protected Tag patchEntity(String id, Tag entity) {
    return SdkClients.adminClient().tags().update(id, entity);
  }

  @Override
  protected void deleteEntity(String id) {
    SdkClients.adminClient().tags().delete(id);
  }

  @Override
  protected void restoreEntity(String id) {
    SdkClients.adminClient().tags().restore(id);
  }

  @Override
  protected void hardDeleteEntity(String id) {
    java.util.Map<String, String> params = new java.util.HashMap<>();
    params.put("hardDelete", "true");
    SdkClients.adminClient().tags().delete(id, params);
  }

  @Override
  protected String getEntityType() {
    return "tag";
  }

  @Override
  protected void validateCreatedEntity(Tag entity, CreateTag createRequest) {
    assertEquals(createRequest.getName(), entity.getName());
    assertNotNull(entity.getClassification(), "Tag must have a classification");

    if (createRequest.getDescription() != null) {
      assertEquals(createRequest.getDescription(), entity.getDescription());
    }

    assertTrue(
        entity.getFullyQualifiedName().contains(entity.getName()), "FQN should contain tag name");
  }

  @Override
  protected ListResponse<Tag> listEntities(ListParams params) {
    return SdkClients.adminClient().tags().list(params);
  }

  @Override
  protected Tag getEntityWithFields(String id, String fields) {
    return SdkClients.adminClient().tags().get(id, fields);
  }

  @Override
  protected Tag getEntityByNameWithFields(String fqn, String fields) {
    return SdkClients.adminClient().tags().getByName(fqn, fields);
  }

  @Override
  protected Tag getEntityIncludeDeleted(String id) {
    return SdkClients.adminClient().tags().get(id, null, "deleted");
  }

  @Override
  protected EntityHistory getVersionHistory(UUID id) {
    return SdkClients.adminClient().tags().getVersionList(id);
  }

  @Override
  protected Tag getVersion(UUID id, Double version) {
    return SdkClients.adminClient().tags().getVersion(id.toString(), version);
  }

  // ===================================================================
  // TAG-SPECIFIC TESTS
  // ===================================================================

  @Test
  void post_tagWithoutClassification_4xx(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    // Classification is required field
    CreateTag request = new CreateTag();
    request.setName(ns.shortPrefix("tag_no_classification"));

    assertThrows(
        Exception.class,
        () -> createEntity(request),
        "Creating tag without classification should fail");
  }

  @Test
  void patch_tagWhileClassificationDisabled_doesNotStrandTag(TestNamespace ns) {
    Classification classification = createClassification(ns);
    Tag tag = createTagUnder(classification, ns, "tag_disable_inheritance");

    setClassificationDisabled(classification.getId().toString(), true);

    // While the parent Classification is disabled the Tag reports disabled by inheritance
    Tag disabledTag = getEntityByName(tag.getFullyQualifiedName());
    assertTrue(
        Boolean.TRUE.equals(disabledTag.getDisabled()),
        "Tag should report disabled while its Classification is disabled");

    // Any unrelated write to the Tag must not persist that inherited value
    disabledTag.setDescription("Updated while the parent Classification was disabled");
    patchEntity(disabledTag.getId().toString(), disabledTag);

    setClassificationDisabled(classification.getId().toString(), false);

    // Assert the precondition separately from the behaviour under test. If the re-enable did
    // not take effect the Tag is correctly still inheriting disabled, and conflating the two
    // makes the failure look like the fix regressed when it did not.
    Classification parentAfter =
        SdkClients.adminClient().classifications().get(classification.getId().toString());
    assertFalse(
        Boolean.TRUE.equals(parentAfter.getDisabled()),
        "precondition: Classification should be re-enabled, but disabled="
            + parentAfter.getDisabled());

    Tag reEnabledTag = getEntityByName(tag.getFullyQualifiedName());
    assertFalse(
        Boolean.TRUE.equals(reEnabledTag.getDisabled()),
        "Tag must be usable again once its Classification is re-enabled."
            + " If this fails the Tag was written while the parent was disabled by something"
            + " other than this test - the details below identify the writer."
            + " tag.version="
            + reEnabledTag.getVersion()
            + " tag.updatedBy="
            + reEnabledTag.getUpdatedBy()
            + " tag.changeDescription="
            + reEnabledTag.getChangeDescription());
  }

  @Test
  void patch_tagDisabledIndividually_survivesClassificationDisableCycle(TestNamespace ns) {
    Classification classification = createClassification(ns);
    Tag tag = createTagUnder(classification, ns, "tag_own_disable");

    // Disable the Tag on its own, while its Classification is enabled
    tag.setDisabled(true);
    patchEntity(tag.getId().toString(), tag);

    setClassificationDisabled(classification.getId().toString(), true);
    Tag disabledTag = getEntityByName(tag.getFullyQualifiedName());
    disabledTag.setDescription("Updated while the parent Classification was disabled");
    patchEntity(disabledTag.getId().toString(), disabledTag);
    setClassificationDisabled(classification.getId().toString(), false);

    Tag afterCycle = getEntityByName(tag.getFullyQualifiedName());
    assertTrue(
        Boolean.TRUE.equals(afterCycle.getDisabled()),
        "A Tag disabled on its own must stay disabled after a Classification disable cycle");
  }

  private Tag createTagUnder(Classification classification, TestNamespace ns, String name) {
    CreateTag request = new CreateTag();
    request.setName(ns.shortPrefix(name));
    request.setClassification(classification.getFullyQualifiedName());
    request.setDescription("Tag used to verify disabled inheritance handling");
    return createEntity(request);
  }

  private void setClassificationDisabled(String classificationId, boolean disabled) {
    Classification classification =
        SdkClients.adminClient().classifications().get(classificationId);
    classification.setDisabled(disabled);
    SdkClients.adminClient().classifications().update(classificationId, classification);
  }

  @Test
  void post_tagWithStyle_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Classification classification = createClassification(ns);

    CreateTag request = new CreateTag();
    request.setName(ns.shortPrefix("tag_with_style"));
    request.setClassification(classification.getFullyQualifiedName());
    request.setDescription("Tag with style");

    Tag tag = createEntity(request);
    assertNotNull(tag);
  }

  @Test
  void post_nestedTag_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Classification classification = createClassification(ns);

    // Create parent tag
    CreateTag parentRequest = new CreateTag();
    parentRequest.setName(ns.shortPrefix("parent_tag"));
    parentRequest.setClassification(classification.getFullyQualifiedName());
    parentRequest.setDescription("Parent tag");

    Tag parentTag = createEntity(parentRequest);
    assertNotNull(parentTag);

    // Create child tag
    CreateTag childRequest = new CreateTag();
    childRequest.setName(ns.shortPrefix("child_tag"));
    childRequest.setClassification(classification.getFullyQualifiedName());
    childRequest.setParent(parentTag.getFullyQualifiedName());
    childRequest.setDescription("Child tag");

    Tag childTag = createEntity(childRequest);
    assertNotNull(childTag);
    assertNotNull(childTag.getParent());
    assertEquals(parentTag.getId(), childTag.getParent().getId());
  }

  @Test
  void put_tagDescription_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Classification classification = createClassification(ns);

    CreateTag request = new CreateTag();
    request.setName(ns.shortPrefix("tag_update_desc"));
    request.setClassification(classification.getFullyQualifiedName());
    request.setDescription("Initial description");

    Tag tag = createEntity(request);
    assertEquals("Initial description", tag.getDescription());

    // Update description
    tag.setDescription("Updated description");
    Tag updated = patchEntity(tag.getId().toString(), tag);
    assertEquals("Updated description", updated.getDescription());
  }

  @Test
  void test_tagNameUniquenessWithinClassification(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Classification classification = createClassification(ns);

    // Create first tag
    String tagName = ns.shortPrefix("unique_tag");
    CreateTag request1 = new CreateTag();
    request1.setName(tagName);
    request1.setClassification(classification.getFullyQualifiedName());
    request1.setDescription("First tag");

    Tag tag1 = createEntity(request1);
    assertNotNull(tag1);

    // Attempt to create duplicate within same classification
    CreateTag request2 = new CreateTag();
    request2.setName(tagName);
    request2.setClassification(classification.getFullyQualifiedName());
    request2.setDescription("Duplicate tag");

    assertThrows(
        Exception.class,
        () -> createEntity(request2),
        "Creating duplicate tag in same classification should fail");
  }

  @Test
  void post_newTagsOnNonExistentParents_4xx(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Classification classification = createClassification(ns);

    // Attempt to create tag with non-existent parent
    CreateTag request = new CreateTag();
    request.setName(ns.shortPrefix("orphan_tag"));
    request.setClassification(classification.getFullyQualifiedName());
    request.setParent(classification.getFullyQualifiedName() + ".non_existent_parent");

    assertThrows(
        Exception.class,
        () -> createEntity(request),
        "Creating tag with non-existent parent should fail");
  }

  @Test
  void test_tagVersionHistory(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Classification classification = createClassification(ns);

    CreateTag request = new CreateTag();
    request.setName(ns.shortPrefix("tag_version"));
    request.setClassification(classification.getFullyQualifiedName());
    request.setDescription("Initial description");

    Tag tag = createEntity(request);
    Double initialVersion = tag.getVersion();

    // Update to create new version
    tag.setDescription("Updated description");
    Tag updated = patchEntity(tag.getId().toString(), tag);
    assertTrue(updated.getVersion() >= initialVersion);

    // Get version history
    EntityHistory history = getVersionHistory(tag.getId());
    assertNotNull(history);
    assertTrue(history.getVersions().size() >= 1);
  }

  @Test
  void test_tagSoftDeleteAndRestore(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Classification classification = createClassification(ns);

    CreateTag request = new CreateTag();
    request.setName(ns.shortPrefix("tag_delete"));
    request.setClassification(classification.getFullyQualifiedName());
    request.setDescription("Tag for soft delete test");

    Tag tag = createEntity(request);
    assertNotNull(tag.getId());

    // Soft delete
    deleteEntity(tag.getId().toString());

    // Should be able to get with include deleted
    Tag deleted = getEntityIncludeDeleted(tag.getId().toString());
    assertNotNull(deleted);
    assertTrue(deleted.getDeleted());

    // Restore
    restoreEntity(tag.getId().toString());
    Tag restored = getEntity(tag.getId().toString());
    assertNotNull(restored);
    assertFalse(restored.getDeleted());
  }

  @Test
  void test_tagHardDelete(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Classification classification = createClassification(ns);

    CreateTag request = new CreateTag();
    request.setName(ns.shortPrefix("tag_hard_delete"));
    request.setClassification(classification.getFullyQualifiedName());
    request.setDescription("Tag for hard delete test");

    Tag tag = createEntity(request);
    assertNotNull(tag.getId());

    // Hard delete
    hardDeleteEntity(tag.getId().toString());

    // Should not be retrievable
    assertThrows(Exception.class, () -> getEntity(tag.getId().toString()));
    assertThrows(Exception.class, () -> getEntityIncludeDeleted(tag.getId().toString()));
  }

  @Test
  void test_tagGetByName(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Classification classification = createClassification(ns);

    CreateTag request = new CreateTag();
    request.setName(ns.shortPrefix("tag_by_name"));
    request.setClassification(classification.getFullyQualifiedName());
    request.setDescription("Tag for getByName test");

    Tag tag = createEntity(request);

    // Get by FQN
    Tag fetched = getEntityByName(tag.getFullyQualifiedName());
    assertNotNull(fetched);
    assertEquals(tag.getId(), fetched.getId());
    assertEquals(tag.getName(), fetched.getName());
  }

  @Test
  void test_tagDisplayName(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Classification classification = createClassification(ns);

    CreateTag request = new CreateTag();
    request.setName(ns.shortPrefix("tag_display"));
    request.setClassification(classification.getFullyQualifiedName());
    request.setDisplayName("My Display Tag");
    request.setDescription("Tag for display name test");

    Tag tag = createEntity(request);
    assertEquals("My Display Tag", tag.getDisplayName());

    // Update display name
    tag.setDisplayName("Updated Display Name");
    Tag updated = patchEntity(tag.getId().toString(), tag);
    assertEquals("Updated Display Name", updated.getDisplayName());
  }

  @Test
  void test_tagFQNFormat(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Classification classification = createClassification(ns);

    CreateTag request = new CreateTag();
    String tagName = ns.shortPrefix("tag_fqn");
    request.setName(tagName);
    request.setClassification(classification.getFullyQualifiedName());
    request.setDescription("Tag for FQN format test");

    Tag tag = createEntity(request);

    // Verify FQN format: classification.tag
    String expectedFQN = classification.getFullyQualifiedName() + "." + tagName;
    assertEquals(expectedFQN, tag.getFullyQualifiedName());
  }

  @Test
  void test_listTagsPagination(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Classification classification = createClassification(ns);

    // Create multiple tags
    for (int i = 0; i < 5; i++) {
      CreateTag request = new CreateTag();
      request.setName(ns.shortPrefix("pagination_tag_" + i));
      request.setClassification(classification.getFullyQualifiedName());
      request.setDescription("Pagination tag " + i);
      createEntity(request);
    }

    // List with limit
    ListParams params = new ListParams();
    params.setLimit(2);
    ListResponse<Tag> response = listEntities(params);
    assertNotNull(response);
    assertTrue(response.getData().size() <= 2);
  }

  @Test
  void list_tagsWithUsageCount_countsTheAssetsTheGetCounts(TestNamespace ns) {
    Classification classification = createClassification(ns);
    CreateTag request =
        new CreateTag()
            .withName(ns.shortPrefix("it's \\ counted"))
            .withClassification(classification.getFullyQualifiedName())
            .withDescription("Tag whose usage count is listed");
    Tag tag = createEntity(request);
    createTableTaggedWith(ns, tag, "usage_count");

    ListResponse<Tag> listed =
        listEntities(
            new ListParams()
                .setFields("usageCount")
                .setParent(classification.getFullyQualifiedName())
                .setLimit(10));

    Tag listedTag =
        listed.getData().stream()
            .filter(t -> t.getId().equals(tag.getId()))
            .findFirst()
            .orElseThrow();
    assertEquals(1, listedTag.getUsageCount());
    assertEquals(1, getEntityWithFields(tag.getId().toString(), "usageCount").getUsageCount());
  }

  @Test
  void test_nestedTagFQN(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Classification classification = createClassification(ns);

    // Create parent tag
    CreateTag parentRequest = new CreateTag();
    parentRequest.setName(ns.shortPrefix("parent_fqn"));
    parentRequest.setClassification(classification.getFullyQualifiedName());
    parentRequest.setDescription("Parent tag for FQN test");
    Tag parentTag = createEntity(parentRequest);

    // Create child tag
    CreateTag childRequest = new CreateTag();
    String childName = ns.shortPrefix("child_fqn");
    childRequest.setName(childName);
    childRequest.setClassification(classification.getFullyQualifiedName());
    childRequest.setParent(parentTag.getFullyQualifiedName());
    childRequest.setDescription("Child tag for FQN test");
    Tag childTag = createEntity(childRequest);

    // Verify nested FQN format: classification.parent.child
    String expectedFQN = parentTag.getFullyQualifiedName() + "." + childName;
    assertEquals(expectedFQN, childTag.getFullyQualifiedName());
  }

  @Test
  void test_tagWithMutuallyExclusiveFlag(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    // Create a mutually exclusive classification
    String uniqueSuffix = java.util.UUID.randomUUID().toString().substring(0, 8);
    CreateClassification classificationRequest = new CreateClassification();
    classificationRequest.setName(ns.shortPrefix("mutualExclusive") + "_" + uniqueSuffix);
    classificationRequest.setDescription("Mutually exclusive classification");
    classificationRequest.setMutuallyExclusive(true);
    Classification classification = client.classifications().create(classificationRequest);

    // Create a tag under this classification
    CreateTag request = new CreateTag();
    request.setName(ns.shortPrefix("exclusive_tag"));
    request.setClassification(classification.getFullyQualifiedName());
    request.setDescription("Tag in mutually exclusive classification");

    Tag tag = createEntity(request);
    assertNotNull(tag);
    // The tag inherits mutually exclusive from classification
  }

  @Test
  void test_tagWithOwner(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Classification classification = createClassification(ns);

    CreateTag request = new CreateTag();
    request.setName(ns.shortPrefix("tag_with_owner"));
    request.setClassification(classification.getFullyQualifiedName());
    request.setDescription("Tag for owner test");

    Tag tag = createEntity(request);
    assertNotNull(tag);

    // Update with owner
    tag.setOwners(java.util.List.of(testUser1().getEntityReference()));
    Tag updated = patchEntity(tag.getId().toString(), tag);

    // Verify owner
    Tag fetched = client.tags().get(updated.getId().toString(), "owners");
    assertNotNull(fetched.getOwners());
    assertFalse(fetched.getOwners().isEmpty());
  }

  /**
   * A tag's owner finds it among their assets: the user profile's My Data tab searches every index
   * for documents whose {@code owners.id} is the user.
   */
  @Test
  void patch_tagOwner_listsTheTagAmongTheOwnersAssets(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Classification classification = createClassification(ns);
    Tag tag =
        createEntity(
            new CreateTag()
                .withName(ns.shortPrefix("owned_tag"))
                .withClassification(classification.getFullyQualifiedName())
                .withDescription("Tag a user owns"));
    UUID ownerId = testUser1().getId();

    tag.setOwners(List.of(testUser1().getEntityReference()));
    patchEntity(tag.getId().toString(), tag);

    // testUser1 is shared and owns many assets; narrow to this tag so paging cannot hide it.
    // `owners` is a nested field, so the owner term only matches inside a nested query, as the
    // UI's getTermQuery sends it for the owner's My Data tab.
    String ownedBy =
        "{\"query\":{\"bool\":{\"must\":[{\"nested\":{\"path\":\"owners\",\"query\":{\"term\":"
            + "{\"owners.id\":\""
            + ownerId
            + "\"}}}},{\"ids\":{\"values\":[\""
            + tag.getId()
            + "\"]}}]}}}";
    ObjectMapper mapper = new ObjectMapper();
    Awaitility.await("The owner's assets should include the tag")
        .atMost(Duration.ofSeconds(30))
        .pollInterval(Duration.ofMillis(500))
        .untilAsserted(
            () -> {
              JsonNode hits =
                  mapper
                      .readTree(
                          client
                              .search()
                              .query("*")
                              .index("all")
                              .queryFilter(ownedBy)
                              .size(100)
                              .execute())
                      .path("hits")
                      .path("hits");
              assertTrue(
                  StreamSupport.stream(hits.spliterator(), false)
                      .anyMatch(
                          hit ->
                              tag.getId()
                                  .toString()
                                  .equals(hit.path("_source").path("id").asText())),
                  "The tag should be listed among its owner's assets");
            });
  }

  /** A tag created with a domain keeps it, as the Add Tag form's domain picker sends it. */
  @Test
  void post_tagWithDomain_keepsTheDomain(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Domain domain =
        client
            .domains()
            .create(
                new CreateDomain()
                    .withName(ns.shortPrefix("tag_create_domain"))
                    .withDomainType(CreateDomain.DomainType.AGGREGATE)
                    .withDescription("Domain the new tag is created in"));
    Classification classification = createClassification(ns);

    Tag tag =
        createEntity(
            new CreateTag()
                .withName(ns.shortPrefix("tag_with_domain"))
                .withClassification(classification.getFullyQualifiedName())
                .withDescription("Tag created with a domain")
                .withDomains(List.of(domain.getFullyQualifiedName())));

    Tag fetched = client.tags().get(tag.getId().toString(), "domains");
    assertEquals(1, fetched.getDomains().size());
    assertEquals(domain.getId(), fetched.getDomains().get(0).getId());
    assertNotEquals(Boolean.TRUE, fetched.getDomains().get(0).getInherited());
  }

  /**
   * The tier picker lists {@code /tags?parent=<classification>&disabled=false}: a tag disabled on
   * its own drops out of that list and comes back once enabled again.
   */
  @Test
  void list_disabledFalse_leavesOutADisabledTagUntilItIsEnabled(TestNamespace ns) {
    Classification classification = createClassification(ns);
    Tag kept =
        createEntity(
            new CreateTag()
                .withName(ns.shortPrefix("tier_kept"))
                .withClassification(classification.getFullyQualifiedName())
                .withDescription("Enabled tag"));
    Tag toggled =
        createEntity(
            new CreateTag()
                .withName(ns.shortPrefix("tier_toggled"))
                .withClassification(classification.getFullyQualifiedName())
                .withDescription("Tag that is disabled and enabled again"));

    toggled.setDisabled(true);
    patchEntity(toggled.getId().toString(), toggled);
    assertEquals(Set.of(kept.getId()), enabledTagIds(classification.getFullyQualifiedName()));

    Tag disabled = getEntityByName(toggled.getFullyQualifiedName());
    disabled.setDisabled(false);
    patchEntity(disabled.getId().toString(), disabled);
    assertEquals(
        Set.of(kept.getId(), toggled.getId()),
        enabledTagIds(classification.getFullyQualifiedName()));
  }

  private Set<UUID> enabledTagIds(String classificationFqn) {
    return listEntities(
            new ListParams()
                .setParent(classificationFqn)
                .addQueryParam("disabled", "false")
                .setLimit(50))
        .getData()
        .stream()
        .map(Tag::getId)
        .collect(Collectors.toSet());
  }

  /**
   * The certification picker searches the tag index for its classification with {@code disabled:
   * false}: a tag disabled on its own, or every tag of a disabled classification, is left out, and
   * each comes back once enabled again.
   */
  @Test
  void search_pickerFilterLeavesOutDisabledTagsAndDisabledClassifications(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    ObjectMapper mapper = new ObjectMapper();
    Classification classification = createClassification(ns);
    Tag kept =
        createEntity(
            new CreateTag()
                .withName(ns.shortPrefix("picker_kept"))
                .withClassification(classification.getFullyQualifiedName())
                .withDescription("Enabled tag"));
    Tag toggled =
        createEntity(
            new CreateTag()
                .withName(ns.shortPrefix("picker_toggled"))
                .withClassification(classification.getFullyQualifiedName())
                .withDescription("Tag that is disabled and enabled again"));
    Set<UUID> both = Set.of(kept.getId(), toggled.getId());
    awaitPickerTags(client, mapper, classification.getName(), both);

    toggled.setDisabled(true);
    patchEntity(toggled.getId().toString(), toggled);
    awaitPickerTags(client, mapper, classification.getName(), Set.of(kept.getId()));

    Tag disabled = getEntityByName(toggled.getFullyQualifiedName());
    disabled.setDisabled(false);
    patchEntity(disabled.getId().toString(), disabled);
    awaitPickerTags(client, mapper, classification.getName(), both);

    setClassificationDisabled(classification.getId().toString(), true);
    awaitPickerTags(client, mapper, classification.getName(), Set.of());

    setClassificationDisabled(classification.getId().toString(), false);
    awaitPickerTags(client, mapper, classification.getName(), both);
  }

  private void awaitPickerTags(
      OpenMetadataClient client, ObjectMapper mapper, String classificationName, Set<UUID> ids) {
    String filter =
        "{\"query\":{\"bool\":{\"must\":[{\"term\":{\"classification.name.keyword\":\""
            + classificationName
            + "\"}},{\"term\":{\"disabled\":\"false\"}}]}}}";
    Awaitility.await("The picker should list exactly the enabled tags")
        .atMost(Duration.ofSeconds(30))
        .pollInterval(Duration.ofMillis(500))
        .untilAsserted(
            () -> {
              JsonNode hits =
                  mapper
                      .readTree(
                          client
                              .search()
                              .query("*")
                              .index("tag_search_index")
                              .queryFilter(filter)
                              .size(50)
                              .execute())
                      .path("hits")
                      .path("hits");
              Set<UUID> found =
                  StreamSupport.stream(hits.spliterator(), false)
                      .map(hit -> UUID.fromString(hit.path("_source").path("id").asText()))
                      .collect(Collectors.toSet());
              assertEquals(ids, found);
            });
  }

  /**
   * The Add Tag form takes a colon-separated name such as {@code ABC:DEF/SC:x}: the tag is created,
   * read back by its FQN (as its page does) and edited, while a name with a double colon is refused.
   */
  @Test
  void post_colonSeparatedName_isCreatedReadAndEdited_doubleColonIsRefused(TestNamespace ns) {
    Classification classification = createClassification(ns);
    String name = "ABC:DEF/SC:" + ns.shortPrefix("colon");

    Tag tag =
        createEntity(
            new CreateTag()
                .withName(name)
                .withClassification(classification.getFullyQualifiedName())
                .withDescription("Initial description for colon-separated tag"));
    Tag fetched = getEntityByName(tag.getFullyQualifiedName());
    assertEquals(name, fetched.getName());

    fetched.setDescription("Updated description for colon-separated tag");
    patchEntity(fetched.getId().toString(), fetched);
    assertEquals(
        "Updated description for colon-separated tag",
        getEntityByName(tag.getFullyQualifiedName()).getDescription());

    assertThrows(
        InvalidRequestException.class,
        () ->
            createEntity(
                new CreateTag()
                    .withName("ABC::DEF" + ns.shortPrefix("colon"))
                    .withClassification(classification.getFullyQualifiedName())
                    .withDescription("Double colons are not allowed")));
  }

  /**
   * The tag picker searches the tag index with what the user typed: a classification's display name
   * finds that classification's tags, though their own names do not contain it.
   */
  @Test
  void search_tagIndex_findsATagByItsClassificationDisplayName(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    String displayName = ns.shortPrefix("ClsShown") + "Display";
    Classification classification =
        client
            .classifications()
            .create(
                new CreateClassification()
                    .withName(ns.shortPrefix("cls_display"))
                    .withDisplayName(displayName)
                    .withDescription("Classification found by display name"));
    Tag tag =
        createEntity(
            new CreateTag()
                .withName(ns.shortPrefix("found_by_cls"))
                .withClassification(classification.getFullyQualifiedName())
                .withDescription("Tag found by its classification display name"));
    ObjectMapper mapper = new ObjectMapper();

    Awaitility.await("The tag should be found by its classification display name")
        .atMost(Duration.ofSeconds(30))
        .pollInterval(Duration.ofMillis(500))
        .untilAsserted(
            () -> {
              JsonNode hits =
                  mapper
                      .readTree(
                          client
                              .search()
                              .query("*" + displayName + "*")
                              .index("tag_search_index")
                              .size(50)
                              .execute())
                      .path("hits")
                      .path("hits");
              assertTrue(
                  StreamSupport.stream(hits.spliterator(), false)
                      .anyMatch(
                          hit ->
                              tag.getId()
                                  .toString()
                                  .equals(hit.path("_source").path("id").asText())),
                  "The tag should be among the hits");
            });
  }

  /**
   * A classification's tags table shows each tag's usage from one terms aggregation over every
   * index, restricted to its tags' FQNs: a tagged table counts for its tag, an unused tag has no
   * bucket.
   */
  @Test
  void aggregate_tagUsage_countsTheTaggedAssetAndNotTheUnusedTag(TestNamespace ns)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    ObjectMapper mapper = new ObjectMapper();
    Classification classification = createClassification(ns);
    Tag used = createTagUnder(classification, ns, "usage_used");
    Tag unused = createTagUnder(classification, ns, "usage_unused");
    createTableTaggedWith(ns, used, "usage_agg");
    String fieldValue =
        "("
            + escapeRegex(used.getFullyQualifiedName())
            + "|"
            + escapeRegex(unused.getFullyQualifiedName())
            + ")";
    String body =
        mapper.writeValueAsString(
            new AggregationRequest()
                .withIndex("all")
                .withFieldName("tags.tagFQN")
                .withFieldValue(fieldValue)
                .withSize(2)
                .withDeleted(false));

    Awaitility.await("The used tag should have a usage bucket")
        .atMost(Duration.ofSeconds(30))
        .pollInterval(Duration.ofMillis(500))
        .untilAsserted(
            () -> {
              JsonNode buckets =
                  mapper
                      .readTree(
                          client
                              .getHttpClient()
                              .executeForString(
                                  HttpMethod.POST,
                                  "/v1/search/aggregate",
                                  body,
                                  RequestOptions.builder().build()))
                      .path("aggregations")
                      .path("sterms#tags.tagFQN")
                      .path("buckets");
              Map<String, Long> counts = new LinkedHashMap<>();
              buckets.forEach(
                  b ->
                      counts.put(
                          b.path("key").asText().toLowerCase(Locale.ROOT),
                          b.path("doc_count").asLong()));
              assertTrue(
                  counts.getOrDefault(used.getFullyQualifiedName().toLowerCase(Locale.ROOT), 0L)
                      >= 1,
                  "Buckets: " + counts);
              assertFalse(
                  counts.containsKey(unused.getFullyQualifiedName().toLowerCase(Locale.ROOT)),
                  "Buckets: " + counts);
            });
  }

  private static String escapeRegex(String fqn) {
    return fqn.toLowerCase(Locale.ROOT).replaceAll("([^a-z0-9_])", "\\\\$1");
  }

  @Test
  void test_ownerInheritance(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    // Create classification with owner
    String uniqueSuffix = java.util.UUID.randomUUID().toString().substring(0, 8);
    CreateClassification classificationRequest = new CreateClassification();
    classificationRequest.setName(ns.shortPrefix("owner_inherit") + "_" + uniqueSuffix);
    classificationRequest.setDescription("Classification for owner inheritance test");
    classificationRequest.setOwners(java.util.List.of(testUser1().getEntityReference()));
    Classification classification = client.classifications().create(classificationRequest);

    // Verify classification has owner
    assertNotNull(classification.getOwners());
    assertEquals(1, classification.getOwners().size());

    // Create tag under classification (without explicit owner)
    CreateTag tagRequest = new CreateTag();
    tagRequest.setName(ns.shortPrefix("inherited_owner_tag"));
    tagRequest.setClassification(classification.getFullyQualifiedName());
    tagRequest.setDescription("Tag for owner inheritance test");

    Tag tag = createEntity(tagRequest);

    // Verify tag inherited owner from classification
    Tag fetchedTag = client.tags().get(tag.getId().toString(), "owners");
    assertNotNull(fetchedTag.getOwners());
    assertEquals(1, fetchedTag.getOwners().size());
    assertEquals(testUser1().getId(), fetchedTag.getOwners().get(0).getId());
    assertTrue(fetchedTag.getOwners().get(0).getInherited(), "Owner should be marked as inherited");
  }

  /**
   * An owner added to a classification after its tags exist shows on those tags too, as inherited:
   * the tag page reads it from the tag.
   */
  @Test
  void patch_classificationOwner_isInheritedByItsExistingTags(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Classification classification = createClassification(ns);
    Tag tag =
        createEntity(
            new CreateTag()
                .withName(ns.shortPrefix("owner_later"))
                .withClassification(classification.getFullyQualifiedName())
                .withDescription("Tag that exists before its classification has an owner"));

    Classification withOwner =
        client.classifications().get(classification.getId().toString(), "owners");
    withOwner.setOwners(List.of(testUser1().getEntityReference()));
    client.classifications().update(classification.getId().toString(), withOwner);

    List<EntityReference> owners = client.tags().get(tag.getId().toString(), "owners").getOwners();
    assertEquals(1, owners.size());
    assertEquals(testUser1().getId(), owners.get(0).getId());
    assertTrue(owners.get(0).getInherited(), "The owner is inherited from the classification");

    Classification withoutOwner =
        client.classifications().get(classification.getId().toString(), "owners");
    withoutOwner.setOwners(List.of());
    client.classifications().update(classification.getId().toString(), withoutOwner);

    assertTrue(client.tags().get(tag.getId().toString(), "owners").getOwners().isEmpty());
  }

  @Test
  void test_domainInheritance(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    // Create a domain for testing
    org.openmetadata.schema.api.domains.CreateDomain createDomain =
        new org.openmetadata.schema.api.domains.CreateDomain()
            .withName(ns.shortPrefix("domain_inherit"))
            .withDomainType(org.openmetadata.schema.api.domains.CreateDomain.DomainType.AGGREGATE)
            .withDescription("Test domain for inheritance");
    org.openmetadata.schema.entity.domains.Domain domain = client.domains().create(createDomain);

    // Create classification with domain
    String uniqueSuffix = java.util.UUID.randomUUID().toString().substring(0, 8);
    CreateClassification classificationRequest = new CreateClassification();
    classificationRequest.setName(ns.shortPrefix("domain_inherit") + "_" + uniqueSuffix);
    classificationRequest.setDescription("Classification for domain inheritance test");
    classificationRequest.setDomains(java.util.List.of(domain.getFullyQualifiedName()));
    Classification classification = client.classifications().create(classificationRequest);

    // Verify classification has domain
    Classification fetchedClassification =
        client.classifications().get(classification.getId().toString(), "domains");
    assertNotNull(fetchedClassification.getDomains());
    assertEquals(1, fetchedClassification.getDomains().size());

    // Create tag under classification (without explicit domain)
    CreateTag tagRequest = new CreateTag();
    tagRequest.setName(ns.shortPrefix("inherited_domain_tag"));
    tagRequest.setClassification(classification.getFullyQualifiedName());
    tagRequest.setDescription("Tag for domain inheritance test");

    Tag tag = createEntity(tagRequest);

    // Verify tag inherited domain from classification
    Tag fetchedTag = client.tags().get(tag.getId().toString(), "domains");
    assertNotNull(fetchedTag.getDomains());
    assertEquals(1, fetchedTag.getDomains().size());
    assertEquals(domain.getId(), fetchedTag.getDomains().get(0).getId());
    assertTrue(
        fetchedTag.getDomains().get(0).getInherited(), "Domain should be marked as inherited");
  }

  @Test
  void test_domainInheritancePropagatesToSearch(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    ObjectMapper mapper = new ObjectMapper();

    org.openmetadata.schema.entity.domains.Domain domainA =
        client
            .domains()
            .create(
                new org.openmetadata.schema.api.domains.CreateDomain()
                    .withName(ns.shortPrefix("search_domain_a"))
                    .withDomainType(
                        org.openmetadata.schema.api.domains.CreateDomain.DomainType.AGGREGATE)
                    .withDescription("Domain A for search propagation"));

    org.openmetadata.schema.entity.domains.Domain domainB =
        client
            .domains()
            .create(
                new org.openmetadata.schema.api.domains.CreateDomain()
                    .withName(ns.shortPrefix("search_domain_b"))
                    .withDomainType(
                        org.openmetadata.schema.api.domains.CreateDomain.DomainType.AGGREGATE)
                    .withDescription("Domain B for search propagation"));

    String uniqueSuffix = java.util.UUID.randomUUID().toString().substring(0, 8);
    Classification classification =
        client
            .classifications()
            .create(
                new CreateClassification()
                    .withName(ns.shortPrefix("domain_search") + "_" + uniqueSuffix)
                    .withDescription("Classification for domain search propagation")
                    .withDomains(List.of(domainA.getFullyQualifiedName())));

    Tag tag =
        createEntity(
            new CreateTag()
                .withName(ns.shortPrefix("domain_search_tag"))
                .withClassification(classification.getFullyQualifiedName())
                .withDescription("Tag for domain search propagation"));

    awaitTagSearchDomains(client, mapper, tag.getId(), Set.of(domainA.getFullyQualifiedName()));

    Classification updatedClassification =
        client.classifications().get(classification.getId().toString(), "domains");
    updatedClassification.setDomains(List.of(domainB.getEntityReference()));
    client
        .classifications()
        .update(updatedClassification.getId().toString(), updatedClassification);

    awaitTagSearchDomains(client, mapper, tag.getId(), Set.of(domainB.getFullyQualifiedName()));
  }

  @Test
  void test_searchTagByClassificationDisplayName(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    ObjectMapper mapper = new ObjectMapper();
    String uniqueSuffix = java.util.UUID.randomUUID().toString().substring(0, 8);
    String searchToken = ("xqz" + RandomStringUtils.randomAlphabetic(16)).toLowerCase(Locale.ROOT);
    String displayName = "PW Classification " + searchToken;

    Classification classification =
        client
            .classifications()
            .create(
                new CreateClassification()
                    .withName(ns.shortPrefix("display_name_search") + "_" + uniqueSuffix)
                    .withDisplayName(displayName)
                    .withDescription("Classification for display name search"));

    Tag tag =
        createEntity(
            new CreateTag()
                .withName(ns.shortPrefix("display_name_tag"))
                .withClassification(classification.getFullyQualifiedName())
                .withDescription("Tag for classification display name search"));

    Awaitility.await("Tag should be searchable by classification display name")
        .atMost(java.time.Duration.ofSeconds(90))
        .pollInterval(java.time.Duration.ofMillis(500))
        .untilAsserted(
            () -> {
              String response =
                  client.search().query(searchToken).index("tag_search_index").size(25).execute();
              JsonNode root = mapper.readTree(response);
              JsonNode hits = root.path("hits").path("hits");
              boolean found =
                  StreamSupport.stream(hits.spliterator(), false)
                      .anyMatch(
                          hit ->
                              tag.getId().toString().equals(hit.path("_id").asText())
                                  || tag.getId()
                                      .toString()
                                      .equals(hit.path("_source").path("id").asText()));
              assertTrue(
                  found,
                  "Expected tag to be present when searching by classification display name");
            });
  }

  @Test
  void test_disableClassification_disablesAllTags(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    // Create classification
    String uniqueSuffix = java.util.UUID.randomUUID().toString().substring(0, 8);
    CreateClassification classificationRequest = new CreateClassification();
    classificationRequest.setName(ns.shortPrefix("disable_test") + "_" + uniqueSuffix);
    classificationRequest.setDescription("Classification for disable test");
    Classification classification = client.classifications().create(classificationRequest);

    // Create two tags under this classification
    CreateTag tagRequest1 = new CreateTag();
    tagRequest1.setName(ns.shortPrefix("tag_disable_1"));
    tagRequest1.setClassification(classification.getFullyQualifiedName());
    tagRequest1.setDescription("First tag for disable test");
    Tag tag1 = createEntity(tagRequest1);

    CreateTag tagRequest2 = new CreateTag();
    tagRequest2.setName(ns.shortPrefix("tag_disable_2"));
    tagRequest2.setClassification(classification.getFullyQualifiedName());
    tagRequest2.setDescription("Second tag for disable test");
    Tag tag2 = createEntity(tagRequest2);

    // Verify tags are not disabled initially
    assertFalse(tag1.getDisabled() != null && tag1.getDisabled());
    assertFalse(tag2.getDisabled() != null && tag2.getDisabled());

    // Disable the classification
    classification.setDisabled(true);
    client.classifications().update(classification.getId().toString(), classification);

    // Verify tags are now disabled
    Tag fetchedTag1 = getEntity(tag1.getId().toString());
    Tag fetchedTag2 = getEntity(tag2.getId().toString());
    assertTrue(
        fetchedTag1.getDisabled(), "Tag1 should be disabled when classification is disabled");
    assertTrue(
        fetchedTag2.getDisabled(), "Tag2 should be disabled when classification is disabled");

    // Re-enable the classification
    classification.setDisabled(false);
    client.classifications().update(classification.getId().toString(), classification);

    // Verify tags are enabled again
    fetchedTag1 = getEntity(tag1.getId().toString());
    fetchedTag2 = getEntity(tag2.getId().toString());
    assertFalse(
        fetchedTag1.getDisabled(), "Tag1 should not be disabled after classification is enabled");
    assertFalse(
        fetchedTag2.getDisabled(), "Tag2 should not be disabled after classification is enabled");
  }

  @Test
  void test_putPreservesRecognizers_ingestionScenario(TestNamespace ns) {
    // A metadata connector re-creates a source tag with a bare PUT (name + classification +
    // description only, no recognizers). This must NOT wipe the tag's configured recognizers
    // nor turn off autoClassificationEnabled.
    Classification classification = createClassification(ns);

    CreateTag createTag = new CreateTag();
    createTag.setName(ns.shortPrefix("pii_tag"));
    createTag.setClassification(classification.getFullyQualifiedName());
    createTag.setDescription("Tag with recognizers");
    createTag.setAutoClassificationEnabled(true);
    createTag.setRecognizers(
        List.of(
            new Recognizer()
                .withName("email_pattern_recognizer")
                .withEnabled(true)
                .withRecognizerConfig(
                    new PredefinedRecognizer()
                        .withName(PredefinedRecognizer.Name.EMAIL_RECOGNIZER))));

    Tag tag = createEntity(createTag);
    Tag created = getEntityWithFields(tag.getId().toString(), "recognizers");
    assertNotNull(created.getRecognizers());
    assertEquals(1, created.getRecognizers().size());
    assertTrue(created.getAutoClassificationEnabled());

    // Byte-for-byte the ingestion sink's body: CreateTagRequest.model_dump_json() with no
    // exclude_none, so every unset field is serialized as its Pydantic default.
    String ingestionBody =
        "{\"classification\":\""
            + classification.getFullyQualifiedName()
            + "\",\"parent\":null,\"name\":\""
            + tag.getName()
            + "\",\"displayName\":null,\"description\":\"Updated by metadata ingestion\","
            + "\"style\":null,\"associatedTags\":null,\"provider\":null,\"mutuallyExclusive\":false,"
            + "\"domains\":null,\"owners\":null,\"reviewers\":null,\"recognizers\":null,"
            + "\"autoClassificationEnabled\":false,\"autoClassificationPriority\":50}";
    SdkClients.adminClient()
        .getHttpClient()
        .execute(HttpMethod.PUT, "/v1/tags", ingestionBody, Tag.class);

    Tag afterIngestion =
        getEntityWithFields(tag.getId().toString(), "recognizers,autoClassificationEnabled");
    int recognizerCount =
        afterIngestion.getRecognizers() == null ? -1 : afterIngestion.getRecognizers().size();
    assertEquals(
        1,
        recognizerCount,
        "Bare PUT from ingestion must not drop recognizers (-1 means the field was deleted);"
            + " autoClassificationEnabled is now "
            + afterIngestion.getAutoClassificationEnabled());
    assertTrue(
        afterIngestion.getAutoClassificationEnabled(),
        "Bare PUT from ingestion must not disable autoClassificationEnabled");

    // A PUT that does name recognizers is an intentional write and must still apply.
    CreateTag explicitUpsert =
        new CreateTag()
            .withName(tag.getName())
            .withClassification(classification.getFullyQualifiedName())
            .withDescription("Explicit recognizer update")
            .withRecognizers(
                List.of(
                    new Recognizer()
                        .withName("us_ssn_recognizer")
                        .withEnabled(true)
                        .withRecognizerConfig(
                            new PredefinedRecognizer()
                                .withName(PredefinedRecognizer.Name.US_SSN_RECOGNIZER))));
    SdkClients.adminClient()
        .getHttpClient()
        .execute(HttpMethod.PUT, "/v1/tags", explicitUpsert, Tag.class);

    Tag afterExplicitPut = getEntityWithFields(tag.getId().toString(), "recognizers");
    assertEquals(1, afterExplicitPut.getRecognizers().size());
    assertEquals(
        "us_ssn_recognizer",
        afterExplicitPut.getRecognizers().get(0).getName(),
        "PUT naming recognizers must replace them");

    // An explicit PATCH clearing recognizers must still delete them.
    afterExplicitPut.setRecognizers(null);
    patchEntity(afterExplicitPut.getId().toString(), afterExplicitPut);
    Tag afterPatch = getEntityWithFields(tag.getId().toString(), "recognizers");
    assertTrue(
        afterPatch.getRecognizers() == null || afterPatch.getRecognizers().isEmpty(),
        "Explicit PATCH clearing recognizers must still delete them");
  }

  @Test
  void test_recognizerFeedback_withRecognizerMetadata_targetsSpecificRecognizer(TestNamespace ns) {
    Classification classification = createClassification(ns);

    UUID emailRecognizerId = UUID.randomUUID();

    CreateTag createEmailTag = new CreateTag();
    createEmailTag.setName(ns.shortPrefix("email_tag"));
    createEmailTag.setClassification(classification.getFullyQualifiedName());
    createEmailTag.setDescription("Email address tag");
    createEmailTag.setRecognizers(
        java.util.List.of(
            new org.openmetadata.schema.type.Recognizer()
                .withId(emailRecognizerId)
                .withName("email_pattern_recognizer")
                .withEnabled(true)
                .withRecognizerConfig(
                    new org.openmetadata.schema.type.PredefinedRecognizer()
                        .withName(
                            org.openmetadata.schema.type.PredefinedRecognizer.Name
                                .EMAIL_RECOGNIZER))));

    Tag emailTag = createEntity(createEmailTag);

    org.openmetadata.schema.entity.services.DatabaseService dbService =
        createDatabaseService(ns, "mysql_service");
    org.openmetadata.schema.entity.data.Database database =
        createDatabase(ns, dbService.getFullyQualifiedName());
    org.openmetadata.schema.entity.data.DatabaseSchema schema =
        createDatabaseSchema(ns, database.getFullyQualifiedName());

    org.openmetadata.schema.type.TagLabelRecognizerMetadata recognizerMetadata =
        new org.openmetadata.schema.type.TagLabelRecognizerMetadata()
            .withRecognizerId(emailRecognizerId)
            .withRecognizerName("email_pattern_recognizer")
            .withScore(0.85);

    org.openmetadata.schema.type.TagLabelMetadata metadata =
        new org.openmetadata.schema.type.TagLabelMetadata().withRecognizer(recognizerMetadata);

    org.openmetadata.schema.type.TagLabel tagLabel =
        new org.openmetadata.schema.type.TagLabel()
            .withTagFQN(emailTag.getFullyQualifiedName())
            .withLabelType(org.openmetadata.schema.type.TagLabel.LabelType.GENERATED)
            .withSource(org.openmetadata.schema.type.TagLabel.TagSource.CLASSIFICATION)
            .withMetadata(metadata);

    org.openmetadata.schema.type.Column emailColumn =
        new org.openmetadata.schema.type.Column()
            .withName("email_column")
            .withDataType(org.openmetadata.schema.type.ColumnDataType.STRING)
            .withTags(java.util.List.of(tagLabel));

    org.openmetadata.schema.api.data.CreateTable createTable =
        new org.openmetadata.schema.api.data.CreateTable();
    createTable.setName(ns.shortPrefix("test_table"));
    createTable.setDatabaseSchema(schema.getFullyQualifiedName());
    createTable.setColumns(java.util.List.of(emailColumn));

    org.openmetadata.schema.entity.data.Table testTable =
        SdkClients.adminClient().tables().create(createTable);

    String entityLink =
        String.format("<#E::table::%s::columns::email_column>", testTable.getFullyQualifiedName());

    org.openmetadata.schema.type.RecognizerFeedback feedback =
        new org.openmetadata.schema.type.RecognizerFeedback()
            .withEntityLink(entityLink)
            .withTagFQN(emailTag.getFullyQualifiedName())
            .withFeedbackType(
                org.openmetadata.schema.type.RecognizerFeedback.FeedbackType.FALSE_POSITIVE)
            .withUserReason(
                org.openmetadata.schema.type.RecognizerFeedback.UserReason.NOT_SENSITIVE_DATA)
            .withUserComments("This is actually an internal identifier, not an email");

    org.openmetadata.service.jdbi3.RecognizerFeedbackRepository feedbackRepo =
        new org.openmetadata.service.jdbi3.RecognizerFeedbackRepository(
            org.openmetadata.service.Entity.getCollectionDAO());
    org.openmetadata.schema.type.RecognizerFeedback created =
        feedbackRepo.processFeedback(feedback, "admin");

    assertEquals(
        org.openmetadata.schema.type.RecognizerFeedback.Status.PENDING, created.getStatus());
    assertNotNull(created.getId());

    org.openmetadata.schema.type.RecognizerFeedback applied =
        feedbackRepo.applyFeedback(created, "admin");

    assertEquals(
        org.openmetadata.schema.type.RecognizerFeedback.Status.APPLIED, applied.getStatus());
    assertNotNull(applied.getResolution());

    org.openmetadata.service.jdbi3.TagRepository tagRepo =
        (org.openmetadata.service.jdbi3.TagRepository)
            org.openmetadata.service.Entity.getEntityRepository(
                org.openmetadata.service.Entity.TAG);
    Tag updatedTag =
        tagRepo.getByName(null, emailTag.getFullyQualifiedName(), tagRepo.getFields("recognizers"));

    assertNotNull(updatedTag.getRecognizers());
    org.openmetadata.schema.type.Recognizer emailRecognizer = null;
    for (org.openmetadata.schema.type.Recognizer r : updatedTag.getRecognizers()) {
      if (r.getId().equals(emailRecognizerId)) {
        emailRecognizer = r;
        break;
      }
    }

    assertNotNull(emailRecognizer);
    assertNotNull(emailRecognizer.getExceptionList());
    assertEquals(1, emailRecognizer.getExceptionList().size());

    org.openmetadata.schema.type.RecognizerException exception =
        emailRecognizer.getExceptionList().get(0);
    assertEquals(entityLink, exception.getEntityLink());
    assertEquals(created.getId(), exception.getFeedbackId());
    assertTrue(exception.getReason().contains("NOT_SENSITIVE_DATA"));
  }

  @Test
  void test_recognizerFeedback_withoutRecognizerMetadata_fallsBackToAllRecognizers(
      TestNamespace ns) {
    Classification classification = createClassification(ns);

    CreateTag createEmailTag = new CreateTag();
    createEmailTag.setName(ns.shortPrefix("email_tag_2"));
    createEmailTag.setClassification(classification.getFullyQualifiedName());
    createEmailTag.setDescription("Email address tag");
    createEmailTag.setRecognizers(
        java.util.List.of(
            new org.openmetadata.schema.type.Recognizer()
                .withName("email_recognizer")
                .withEnabled(true)
                .withRecognizerConfig(
                    new org.openmetadata.schema.type.PredefinedRecognizer()
                        .withName(
                            org.openmetadata.schema.type.PredefinedRecognizer.Name
                                .EMAIL_RECOGNIZER))));

    Tag emailTag = createEntity(createEmailTag);

    org.openmetadata.schema.entity.services.DatabaseService dbService =
        createDatabaseService(ns, "mysql_service_2");
    org.openmetadata.schema.entity.data.Database database =
        createDatabase(ns, dbService.getFullyQualifiedName());
    org.openmetadata.schema.entity.data.DatabaseSchema schema =
        createDatabaseSchema(ns, database.getFullyQualifiedName());

    org.openmetadata.schema.type.TagLabel tagLabel =
        new org.openmetadata.schema.type.TagLabel()
            .withTagFQN(emailTag.getFullyQualifiedName())
            .withLabelType(org.openmetadata.schema.type.TagLabel.LabelType.GENERATED)
            .withSource(org.openmetadata.schema.type.TagLabel.TagSource.CLASSIFICATION)
            .withMetadata(null);

    org.openmetadata.schema.type.Column column =
        new org.openmetadata.schema.type.Column()
            .withName("email_column_2")
            .withDataType(org.openmetadata.schema.type.ColumnDataType.STRING)
            .withTags(java.util.List.of(tagLabel));

    org.openmetadata.schema.api.data.CreateTable createTable2 =
        new org.openmetadata.schema.api.data.CreateTable();
    createTable2.setName(ns.shortPrefix("test_table_2"));
    createTable2.setDatabaseSchema(schema.getFullyQualifiedName());
    createTable2.setColumns(java.util.List.of(column));

    org.openmetadata.schema.entity.data.Table table2 =
        SdkClients.adminClient().tables().create(createTable2);

    String entityLink =
        String.format("<#E::table::%s::columns::email_column_2>", table2.getFullyQualifiedName());

    org.openmetadata.schema.type.RecognizerFeedback feedback =
        new org.openmetadata.schema.type.RecognizerFeedback()
            .withEntityLink(entityLink)
            .withTagFQN(emailTag.getFullyQualifiedName())
            .withFeedbackType(
                org.openmetadata.schema.type.RecognizerFeedback.FeedbackType.FALSE_POSITIVE)
            .withUserReason(org.openmetadata.schema.type.RecognizerFeedback.UserReason.TEST_DATA);

    org.openmetadata.service.jdbi3.RecognizerFeedbackRepository feedbackRepo =
        new org.openmetadata.service.jdbi3.RecognizerFeedbackRepository(
            org.openmetadata.service.Entity.getCollectionDAO());
    org.openmetadata.schema.type.RecognizerFeedback created =
        feedbackRepo.processFeedback(feedback, "admin");
    org.openmetadata.schema.type.RecognizerFeedback applied =
        feedbackRepo.applyFeedback(created, "admin");

    assertEquals(
        org.openmetadata.schema.type.RecognizerFeedback.Status.APPLIED, applied.getStatus());

    org.openmetadata.service.jdbi3.TagRepository tagRepo =
        (org.openmetadata.service.jdbi3.TagRepository)
            org.openmetadata.service.Entity.getEntityRepository(
                org.openmetadata.service.Entity.TAG);
    Tag updatedTag =
        tagRepo.getByName(null, emailTag.getFullyQualifiedName(), tagRepo.getFields("recognizers"));

    for (org.openmetadata.schema.type.Recognizer r : updatedTag.getRecognizers()) {
      assertNotNull(r.getExceptionList());
      boolean hasException =
          r.getExceptionList().stream().anyMatch(e -> e.getEntityLink().equals(entityLink));
      assertTrue(hasException);
    }
  }

  @Test
  void test_recognizerFeedback_withInvalidRecognizerId_fallsBackToAllRecognizers(TestNamespace ns) {
    Classification classification = createClassification(ns);

    UUID emailRecognizerId = UUID.randomUUID();

    CreateTag createEmailTag = new CreateTag();
    createEmailTag.setName(ns.shortPrefix("email_tag_3"));
    createEmailTag.setClassification(classification.getFullyQualifiedName());
    createEmailTag.setDescription("Email address tag");
    createEmailTag.setRecognizers(
        java.util.List.of(
            new org.openmetadata.schema.type.Recognizer()
                .withId(emailRecognizerId)
                .withName("email_pattern_recognizer")
                .withEnabled(true)
                .withRecognizerConfig(
                    new org.openmetadata.schema.type.PredefinedRecognizer()
                        .withName(
                            org.openmetadata.schema.type.PredefinedRecognizer.Name
                                .EMAIL_RECOGNIZER))));

    Tag emailTag = createEntity(createEmailTag);

    org.openmetadata.schema.entity.services.DatabaseService dbService =
        createDatabaseService(ns, "mysql_service_3");
    org.openmetadata.schema.entity.data.Database database =
        createDatabase(ns, dbService.getFullyQualifiedName());
    org.openmetadata.schema.entity.data.DatabaseSchema schema =
        createDatabaseSchema(ns, database.getFullyQualifiedName());

    UUID nonExistentRecognizerId = UUID.randomUUID();

    org.openmetadata.schema.type.TagLabelRecognizerMetadata invalidRecognizerMetadata =
        new org.openmetadata.schema.type.TagLabelRecognizerMetadata()
            .withRecognizerId(nonExistentRecognizerId)
            .withRecognizerName("nonexistent_recognizer")
            .withScore(0.85);

    org.openmetadata.schema.type.TagLabelMetadata invalidMetadata =
        new org.openmetadata.schema.type.TagLabelMetadata()
            .withRecognizer(invalidRecognizerMetadata);

    org.openmetadata.schema.type.TagLabel tagLabel =
        new org.openmetadata.schema.type.TagLabel()
            .withTagFQN(emailTag.getFullyQualifiedName())
            .withLabelType(org.openmetadata.schema.type.TagLabel.LabelType.GENERATED)
            .withSource(org.openmetadata.schema.type.TagLabel.TagSource.CLASSIFICATION)
            .withMetadata(invalidMetadata);

    org.openmetadata.schema.type.Column column =
        new org.openmetadata.schema.type.Column()
            .withName("email_column_3")
            .withDataType(org.openmetadata.schema.type.ColumnDataType.STRING)
            .withTags(java.util.List.of(tagLabel));

    org.openmetadata.schema.api.data.CreateTable createTable3 =
        new org.openmetadata.schema.api.data.CreateTable();
    createTable3.setName(ns.shortPrefix("test_table_3"));
    createTable3.setDatabaseSchema(schema.getFullyQualifiedName());
    createTable3.setColumns(java.util.List.of(column));

    org.openmetadata.schema.entity.data.Table table3 =
        SdkClients.adminClient().tables().create(createTable3);

    String entityLink =
        String.format("<#E::table::%s::columns::email_column_3>", table3.getFullyQualifiedName());

    org.openmetadata.schema.type.RecognizerFeedback feedback =
        new org.openmetadata.schema.type.RecognizerFeedback()
            .withEntityLink(entityLink)
            .withTagFQN(emailTag.getFullyQualifiedName())
            .withFeedbackType(
                org.openmetadata.schema.type.RecognizerFeedback.FeedbackType.FALSE_POSITIVE)
            .withUserReason(
                org.openmetadata.schema.type.RecognizerFeedback.UserReason.WRONG_DATA_TYPE);

    org.openmetadata.service.jdbi3.RecognizerFeedbackRepository feedbackRepo =
        new org.openmetadata.service.jdbi3.RecognizerFeedbackRepository(
            org.openmetadata.service.Entity.getCollectionDAO());
    org.openmetadata.schema.type.RecognizerFeedback created =
        feedbackRepo.processFeedback(feedback, "admin");
    org.openmetadata.schema.type.RecognizerFeedback applied =
        feedbackRepo.applyFeedback(created, "admin");

    assertEquals(
        org.openmetadata.schema.type.RecognizerFeedback.Status.APPLIED, applied.getStatus());

    org.openmetadata.service.jdbi3.TagRepository tagRepo =
        (org.openmetadata.service.jdbi3.TagRepository)
            org.openmetadata.service.Entity.getEntityRepository(
                org.openmetadata.service.Entity.TAG);
    Tag updatedTag =
        tagRepo.getByName(null, emailTag.getFullyQualifiedName(), tagRepo.getFields("recognizers"));

    for (org.openmetadata.schema.type.Recognizer r : updatedTag.getRecognizers()) {
      boolean hasException =
          r.getExceptionList() != null
              && r.getExceptionList().stream().anyMatch(e -> e.getEntityLink().equals(entityLink));
      assertTrue(hasException);
    }
  }

  private org.openmetadata.schema.entity.services.DatabaseService createDatabaseService(
      TestNamespace ns, String serviceName) {
    org.openmetadata.schema.api.services.CreateDatabaseService createService =
        new org.openmetadata.schema.api.services.CreateDatabaseService();
    createService.setName(ns.shortPrefix(serviceName));
    createService.setServiceType(
        org.openmetadata.schema.api.services.CreateDatabaseService.DatabaseServiceType.Mysql);
    return SdkClients.adminClient().databaseServices().create(createService);
  }

  private org.openmetadata.schema.entity.data.Database createDatabase(
      TestNamespace ns, String serviceFqn) {
    org.openmetadata.schema.api.data.CreateDatabase createDatabase =
        new org.openmetadata.schema.api.data.CreateDatabase();
    createDatabase.setName(ns.shortPrefix("test_database"));
    createDatabase.setService(serviceFqn);
    return SdkClients.adminClient().databases().create(createDatabase);
  }

  private org.openmetadata.schema.entity.data.DatabaseSchema createDatabaseSchema(
      TestNamespace ns, String databaseFqn) {
    org.openmetadata.schema.api.data.CreateDatabaseSchema createSchema =
        new org.openmetadata.schema.api.data.CreateDatabaseSchema();
    createSchema.setName(ns.shortPrefix("test_schema"));
    createSchema.setDatabase(databaseFqn);
    return SdkClients.adminClient().databaseSchemas().create(createSchema);
  }

  private ResultList<Recognizer> fetchRecognizers(
      String url, String after, String before, int limit) {
    HttpClient client = SdkClients.adminClient().getHttpClient();

    StringBuilder params = new StringBuilder();
    if (after != null) {
      params.append("after=").append(URLEncoder.encode(after, StandardCharsets.UTF_8));
    }
    if (before != null) {
      if (params.length() > 0) {
        params.append("&");
      }
      params.append("before=").append(URLEncoder.encode(before, StandardCharsets.UTF_8));
    }
    if (limit >= 0) {
      if (params.length() > 0) {
        params.append("&");
      }
      params.append("limit=").append(limit);
    }

    if (params.length() > 0) {
      url += "?" + params;
    }

    ResultList<LinkedHashMap> response =
        client.execute(HttpMethod.GET, url, null, ResultList.class);

    ObjectMapper mapper = new ObjectMapper();
    List<Recognizer> recognizers =
        response.getData().stream()
            .map(r -> mapper.<Recognizer>convertValue(r, Recognizer.class))
            .toList();

    Paging paging = response.getPaging();
    ResultList<Recognizer> resultList = new ResultList<>(recognizers).setPaging(paging);
    return resultList;
  }

  private ResultList<Recognizer> fetchRecognizersByTagId(
      UUID id, String after, String before, int limit) {
    return fetchRecognizers("/v1/tags/" + id + "/recognizers", after, before, limit);
  }

  private ResultList<Recognizer> fetchRecognizersByTagFQN(
      String fqn, String after, String before, int limit) {
    return fetchRecognizers("/v1/tags/name/" + fqn + "/recognizers", after, before, limit);
  }

  private void awaitTagSearchDomains(
      OpenMetadataClient client, ObjectMapper mapper, UUID tagId, Set<String> expectedDomainFqns) {
    Awaitility.await("Tag search document should have expected domains")
        .atMost(java.time.Duration.ofSeconds(30))
        .pollInterval(java.time.Duration.ofMillis(500))
        .untilAsserted(
            () -> {
              String response =
                  client.search().query("id:" + tagId).index("tag_search_index").size(5).execute();
              JsonNode root = mapper.readTree(response);
              JsonNode hits = root.path("hits").path("hits");
              assertTrue(
                  hits.isArray() && !hits.isEmpty(), "Tag should be present in tag_search_index");

              JsonNode source = null;
              for (JsonNode hit : hits) {
                if (tagId.toString().equals(hit.path("_id").asText())
                    || tagId.toString().equals(hit.path("_source").path("id").asText())) {
                  source = hit.path("_source");
                  break;
                }
              }
              assertNotNull(source, "Expected to find tag document in search hits");

              Set<String> actualDomainFqns =
                  StreamSupport.stream(source.path("domains").spliterator(), false)
                      .map(domainNode -> domainNode.path("fullyQualifiedName").asText())
                      .collect(java.util.stream.Collectors.toSet());
              assertEquals(expectedDomainFqns, actualDomainFqns);
            });
  }

  @Test
  void test_recognizerPaginationEndpoint(TestNamespace ns) {
    int DEFAULT_LIMIT = 10;
    Classification classification = createClassification(ns);

    CreateTag request =
        new CreateTag()
            .withName(ns.shortPrefix("tag_with_owner"))
            .withDescription("A test Tag")
            .withClassification(classification.getFullyQualifiedName())
            .withRecognizers(
                IntStream.range(0, 50)
                    .mapToObj(
                        i ->
                            new Recognizer()
                                .withName("Recognizer_" + i)
                                .withRecognizerConfig(
                                    new PredefinedRecognizer()
                                        .withName(PredefinedRecognizer.Name.EMAIL_RECOGNIZER)))
                    .toList());

    Tag tag = createEntity(request);

    ResultList<Recognizer> response = fetchRecognizersByTagId(tag.getId(), null, null, -1);

    assertEquals(tag.getRecognizers().size(), response.getPaging().getTotal());
    assertEquals(DEFAULT_LIMIT, response.getData().size());

    assertNotNull(response.getPaging());
    Assertions.assertNull(response.getPaging().getBefore());
    assertNotNull(response.getPaging().getAfter());

    assertEquals(tag.getRecognizers().getFirst(), response.getData().getFirst());
    assertEquals(tag.getRecognizers().get(DEFAULT_LIMIT - 1), response.getData().getLast());

    String after = response.getPaging().getAfter();

    response = fetchRecognizersByTagId(tag.getId(), after, null, DEFAULT_LIMIT * 2);

    assertEquals(tag.getRecognizers().size(), response.getPaging().getTotal());
    assertEquals(DEFAULT_LIMIT * 2, response.getData().size());
    assertNotNull(response.getPaging());

    assertNotNull(response.getPaging().getBefore());
    assertNotNull(response.getPaging().getAfter());

    assertEquals(tag.getRecognizers().get(DEFAULT_LIMIT), response.getData().getFirst());
    assertEquals(tag.getRecognizers().get((DEFAULT_LIMIT * 3) - 1), response.getData().getLast());
  }

  @Test
  void test_recognizerPaginationByFQN(TestNamespace ns) {
    Classification classification = createClassification(ns);

    CreateTag request =
        new CreateTag()
            .withName(ns.shortPrefix("tag_pagination_fqn"))
            .withDescription("Test tag for FQN pagination")
            .withClassification(classification.getFullyQualifiedName())
            .withRecognizers(
                IntStream.range(0, 25)
                    .mapToObj(
                        i ->
                            new Recognizer()
                                .withName("Recognizer_" + i)
                                .withRecognizerConfig(
                                    new PredefinedRecognizer()
                                        .withName(PredefinedRecognizer.Name.EMAIL_RECOGNIZER)))
                    .toList());

    Tag tag = createEntity(request);

    ResultList<Recognizer> response =
        fetchRecognizersByTagFQN(tag.getFullyQualifiedName(), null, null, 10);

    assertEquals(25, response.getPaging().getTotal());
    assertEquals(10, response.getData().size());
    assertEquals(tag.getRecognizers().getFirst(), response.getData().getFirst());
    assertNotNull(response.getPaging().getAfter());

    ResultList<Recognizer> secondPage =
        fetchRecognizersByTagFQN(
            tag.getFullyQualifiedName(), response.getPaging().getAfter(), null, 10);

    assertEquals(10, secondPage.getData().size());
    assertEquals(tag.getRecognizers().get(10), secondPage.getData().getFirst());
  }

  @Test
  void test_recognizerBackwardPagination(TestNamespace ns) {
    Classification classification = createClassification(ns);

    CreateTag request =
        new CreateTag()
            .withName(ns.shortPrefix("tag_backward_pagination"))
            .withDescription("Test tag for backward pagination")
            .withClassification(classification.getFullyQualifiedName())
            .withRecognizers(
                IntStream.range(0, 30)
                    .mapToObj(
                        i ->
                            new Recognizer()
                                .withName("Recognizer_" + i)
                                .withRecognizerConfig(
                                    new PredefinedRecognizer()
                                        .withName(PredefinedRecognizer.Name.EMAIL_RECOGNIZER)))
                    .toList());

    Tag tag = createEntity(request);

    ResultList<Recognizer> firstPage = fetchRecognizersByTagId(tag.getId(), null, null, 10);
    ResultList<Recognizer> secondPage =
        fetchRecognizersByTagId(tag.getId(), firstPage.getPaging().getAfter(), null, 10);

    String beforeCursor = secondPage.getPaging().getBefore();
    ResultList<Recognizer> backwardPage =
        fetchRecognizersByTagId(tag.getId(), null, beforeCursor, 10);

    assertEquals(10, backwardPage.getData().size());
    assertEquals(tag.getRecognizers().get(9), backwardPage.getData().getFirst());
    assertEquals(tag.getRecognizers().get(0), backwardPage.getData().getLast());
  }

  @Test
  void test_recognizerPaginationWithInvalidCursor_400(TestNamespace ns) {
    Classification classification = createClassification(ns);

    CreateTag request =
        new CreateTag()
            .withName(ns.shortPrefix("tag_invalid_cursor"))
            .withDescription("Test tag for invalid cursor")
            .withClassification(classification.getFullyQualifiedName())
            .withRecognizers(
                IntStream.range(0, 10)
                    .mapToObj(
                        i ->
                            new Recognizer()
                                .withName("Recognizer_" + i)
                                .withRecognizerConfig(
                                    new PredefinedRecognizer()
                                        .withName(PredefinedRecognizer.Name.EMAIL_RECOGNIZER)))
                    .toList());

    Tag tag = createEntity(request);

    String invalidCursor = "invalid_cursor_value";

    InvalidRequestException exception =
        assertThrows(
            InvalidRequestException.class,
            () -> fetchRecognizersByTagId(tag.getId(), invalidCursor, null, 10),
            "Invalid cursor should return HTTP 400");

    assertEquals(400, exception.getStatusCode());
  }

  @Test
  void test_recognizerPaginationWithNonExistentTag() {
    UUID nonExistentId = UUID.randomUUID();

    assertThrows(
        Exception.class,
        () -> {
          fetchRecognizersByTagId(nonExistentId, null, null, 10);
        });
  }

  @Test
  void test_recognizerPaginationWithZeroRecognizers(TestNamespace ns) {
    Classification classification = createClassification(ns);

    CreateTag request =
        new CreateTag()
            .withName(ns.shortPrefix("tag_no_recognizers"))
            .withDescription("Test tag with no recognizers")
            .withClassification(classification.getFullyQualifiedName())
            .withRecognizers(List.of());

    Tag tag = createEntity(request);

    ResultList<Recognizer> response = fetchRecognizersByTagId(tag.getId(), null, null, 10);

    assertEquals(0, response.getPaging().getTotal());
    assertEquals(0, response.getData().size());
    Assertions.assertNull(response.getPaging().getBefore());
    Assertions.assertNull(response.getPaging().getAfter());
  }

  @Test
  void test_recognizerPaginationWithLimitZero(TestNamespace ns) {
    Classification classification = createClassification(ns);

    CreateTag request =
        new CreateTag()
            .withName(ns.shortPrefix("tag_limit_zero"))
            .withDescription("Test tag for limit zero")
            .withClassification(classification.getFullyQualifiedName())
            .withRecognizers(
                IntStream.range(0, 15)
                    .mapToObj(
                        i ->
                            new Recognizer()
                                .withName("Recognizer_" + i)
                                .withRecognizerConfig(
                                    new PredefinedRecognizer()
                                        .withName(PredefinedRecognizer.Name.EMAIL_RECOGNIZER)))
                    .toList());

    Tag tag = createEntity(request);

    ResultList<Recognizer> response = fetchRecognizersByTagId(tag.getId(), null, null, 0);

    assertEquals(15, response.getPaging().getTotal());
    assertEquals(15, response.getData().size());
    Assertions.assertNull(response.getPaging().getBefore());
    Assertions.assertNull(response.getPaging().getAfter());
  }

  @Test
  void test_recognizerPaginationWithLimitOne(TestNamespace ns) {
    Classification classification = createClassification(ns);

    CreateTag request =
        new CreateTag()
            .withName(ns.shortPrefix("tag_limit_one"))
            .withDescription("Test tag for limit one")
            .withClassification(classification.getFullyQualifiedName())
            .withRecognizers(
                IntStream.range(0, 10)
                    .mapToObj(
                        i ->
                            new Recognizer()
                                .withName("Recognizer_" + i)
                                .withRecognizerConfig(
                                    new PredefinedRecognizer()
                                        .withName(PredefinedRecognizer.Name.EMAIL_RECOGNIZER)))
                    .toList());

    Tag tag = createEntity(request);

    ResultList<Recognizer> response = fetchRecognizersByTagId(tag.getId(), null, null, 1);

    assertEquals(10, response.getPaging().getTotal());
    assertEquals(1, response.getData().size());
    assertEquals(tag.getRecognizers().getFirst(), response.getData().getFirst());
    Assertions.assertNull(response.getPaging().getBefore());
    assertNotNull(response.getPaging().getAfter());
  }

  @Test
  void test_recognizerPaginationWithLimitExceedsTotal(TestNamespace ns) {
    Classification classification = createClassification(ns);

    CreateTag request =
        new CreateTag()
            .withName(ns.shortPrefix("tag_limit_exceeds"))
            .withDescription("Test tag for limit exceeds total")
            .withClassification(classification.getFullyQualifiedName())
            .withRecognizers(
                IntStream.range(0, 5)
                    .mapToObj(
                        i ->
                            new Recognizer()
                                .withName("Recognizer_" + i)
                                .withRecognizerConfig(
                                    new PredefinedRecognizer()
                                        .withName(PredefinedRecognizer.Name.EMAIL_RECOGNIZER)))
                    .toList());

    Tag tag = createEntity(request);

    ResultList<Recognizer> response = fetchRecognizersByTagId(tag.getId(), null, null, 100);

    assertEquals(5, response.getPaging().getTotal());
    assertEquals(5, response.getData().size());
    Assertions.assertNull(response.getPaging().getBefore());
    Assertions.assertNull(response.getPaging().getAfter());
  }

  @Test
  void test_recognizerPaginationCompleteCycle(TestNamespace ns) {
    Classification classification = createClassification(ns);

    CreateTag request =
        new CreateTag()
            .withName(ns.shortPrefix("tag_complete_cycle"))
            .withDescription("Test tag for complete pagination cycle")
            .withClassification(classification.getFullyQualifiedName())
            .withRecognizers(
                IntStream.range(0, 35)
                    .mapToObj(
                        i ->
                            new Recognizer()
                                .withName("Recognizer_" + i)
                                .withRecognizerConfig(
                                    new PredefinedRecognizer()
                                        .withName(PredefinedRecognizer.Name.EMAIL_RECOGNIZER)))
                    .toList());

    Tag tag = createEntity(request);

    List<Recognizer> allRecognizers = new ArrayList<>();

    ResultList<Recognizer> page = fetchRecognizersByTagId(tag.getId(), null, null, 10);
    allRecognizers.addAll(page.getData());

    while (page.getPaging().getAfter() != null) {
      page = fetchRecognizersByTagId(tag.getId(), page.getPaging().getAfter(), null, 10);
      allRecognizers.addAll(page.getData());
    }

    assertEquals(35, allRecognizers.size());
    assertEquals(tag.getRecognizers(), allRecognizers);
  }

  @Test
  void test_certificationTagNotLeakingIntoTagsField(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    org.openmetadata.schema.entity.classification.Classification certClassification =
        client.classifications().getByName("Certification", null);
    assertNotNull(certClassification, "Certification classification must exist");

    String certTagName = ns.shortPrefix("cert_leak_tag");
    CreateTag createCertTag = new CreateTag();
    createCertTag.setName(certTagName);
    createCertTag.setClassification(certClassification.getFullyQualifiedName());
    createCertTag.setDescription("Cert tag for leak test");
    Tag certTag = SdkClients.adminClient().tags().create(createCertTag);

    org.openmetadata.schema.entity.classification.Classification regularClassification =
        createClassification(ns);
    CreateTag createRegularTag = new CreateTag();
    createRegularTag.setName(ns.shortPrefix("regular_tag"));
    createRegularTag.setClassification(regularClassification.getFullyQualifiedName());
    createRegularTag.setDescription("Regular tag for leak test");
    Tag regularTag = SdkClients.adminClient().tags().create(createRegularTag);

    org.openmetadata.schema.entity.services.DatabaseService dbService =
        createDatabaseService(ns, "cert_leak_svc");
    org.openmetadata.schema.entity.data.Database db =
        createDatabase(ns, dbService.getFullyQualifiedName());
    DatabaseSchema schema = createDatabaseSchema(ns, db.getFullyQualifiedName());

    org.openmetadata.schema.type.TagLabel certTagLabel =
        new org.openmetadata.schema.type.TagLabel()
            .withTagFQN(certTag.getFullyQualifiedName())
            .withSource(org.openmetadata.schema.type.TagLabel.TagSource.CLASSIFICATION)
            .withLabelType(org.openmetadata.schema.type.TagLabel.LabelType.MANUAL);
    org.openmetadata.schema.type.TagLabel regularTagLabel =
        new org.openmetadata.schema.type.TagLabel()
            .withTagFQN(regularTag.getFullyQualifiedName())
            .withSource(org.openmetadata.schema.type.TagLabel.TagSource.CLASSIFICATION)
            .withLabelType(org.openmetadata.schema.type.TagLabel.LabelType.MANUAL);

    schema.setCertification(new AssetCertification().withTagLabel(certTagLabel));
    schema.setTags(List.of(regularTagLabel));
    DatabaseSchema tagged = client.databaseSchemas().update(schema.getId().toString(), schema);
    assertNotNull(tagged);

    // GET single entity: cert tag must not appear in `tags`
    DatabaseSchema fetched =
        client.databaseSchemas().get(tagged.getId().toString(), "tags,certification");
    assertNotNull(fetched.getCertification(), "Certification field must be populated");
    List<org.openmetadata.schema.type.TagLabel> singleTags = fetched.getTags();
    assertNotNull(singleTags);
    assertTrue(
        singleTags.stream()
            .noneMatch(t -> t.getTagFQN().startsWith(certClassification.getFullyQualifiedName())),
        "GET: cert tag must not appear in tags field");
    assertTrue(
        singleTags.stream().anyMatch(t -> t.getTagFQN().equals(regularTag.getFullyQualifiedName())),
        "GET: regular tag must still be present in tags field");

    // LIST entities (batch path): cert tag must not appear in `tags` of the listed entity
    org.openmetadata.sdk.models.ListParams listParams =
        new org.openmetadata.sdk.models.ListParams()
            .setDatabase(db.getFullyQualifiedName())
            .setFields("tags,certification");
    org.openmetadata.sdk.models.ListResponse<DatabaseSchema> listed =
        client.databaseSchemas().list(listParams);
    assertNotNull(listed.getData());
    DatabaseSchema listedSchema =
        listed.getData().stream()
            .filter(s -> s.getId().equals(schema.getId()))
            .findFirst()
            .orElse(null);
    assertNotNull(listedSchema, "Schema must appear in list result");
    List<org.openmetadata.schema.type.TagLabel> listTags = listedSchema.getTags();
    assertNotNull(listTags);
    assertTrue(
        listTags.stream()
            .noneMatch(t -> t.getTagFQN().startsWith(certClassification.getFullyQualifiedName())),
        "LIST (batch): cert tag must not appear in tags field");
    assertTrue(
        listTags.stream().anyMatch(t -> t.getTagFQN().equals(regularTag.getFullyQualifiedName())),
        "LIST (batch): regular tag must still be present in tags field");
  }

  @Test
  void test_certBatch_bulkFetchReturnsCorrectCertsPerEntity(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    org.openmetadata.schema.entity.classification.Classification certClassification =
        client.classifications().getByName("Certification", null);
    assertNotNull(certClassification, "Certification classification must exist");

    CreateTag createCertTag = new CreateTag();
    createCertTag.setName(ns.shortPrefix("cert_bulk_tag"));
    createCertTag.setClassification(certClassification.getFullyQualifiedName());
    createCertTag.setDescription("Cert tag for bulk fetch test");
    Tag certTag = SdkClients.adminClient().tags().create(createCertTag);

    org.openmetadata.schema.entity.classification.Classification regularClassification =
        createClassification(ns);
    CreateTag createRegularTag = new CreateTag();
    createRegularTag.setName(ns.shortPrefix("regular_bulk_tag"));
    createRegularTag.setClassification(regularClassification.getFullyQualifiedName());
    createRegularTag.setDescription("Non-cert tag for bulk fetch test");
    Tag regularTag = SdkClients.adminClient().tags().create(createRegularTag);

    org.openmetadata.schema.entity.services.DatabaseService dbService =
        createDatabaseService(ns, "cert_bulk_svc");
    org.openmetadata.schema.entity.data.Database db =
        createDatabase(ns, dbService.getFullyQualifiedName());

    DatabaseSchema schemaWithCert =
        createDatabaseSchemaNamed(ns, db.getFullyQualifiedName(), "cert_bulk_with");
    DatabaseSchema schemaWithoutCert =
        createDatabaseSchemaNamed(ns, db.getFullyQualifiedName(), "cert_bulk_without");
    DatabaseSchema schemaWithRegularTag =
        createDatabaseSchemaNamed(ns, db.getFullyQualifiedName(), "cert_bulk_regular");

    org.openmetadata.schema.type.TagLabel certTagLabel =
        new org.openmetadata.schema.type.TagLabel()
            .withTagFQN(certTag.getFullyQualifiedName())
            .withSource(org.openmetadata.schema.type.TagLabel.TagSource.CLASSIFICATION)
            .withLabelType(org.openmetadata.schema.type.TagLabel.LabelType.MANUAL);
    schemaWithCert.setCertification(new AssetCertification().withTagLabel(certTagLabel));
    client.databaseSchemas().update(schemaWithCert.getId().toString(), schemaWithCert);

    org.openmetadata.schema.type.TagLabel regularTagLabel =
        new org.openmetadata.schema.type.TagLabel()
            .withTagFQN(regularTag.getFullyQualifiedName())
            .withSource(org.openmetadata.schema.type.TagLabel.TagSource.CLASSIFICATION)
            .withLabelType(org.openmetadata.schema.type.TagLabel.LabelType.MANUAL);
    schemaWithRegularTag.setTags(List.of(regularTagLabel));
    client.databaseSchemas().update(schemaWithRegularTag.getId().toString(), schemaWithRegularTag);

    org.openmetadata.sdk.models.ListParams listParams =
        new org.openmetadata.sdk.models.ListParams()
            .setDatabase(db.getFullyQualifiedName())
            .setFields("certification");
    org.openmetadata.sdk.models.ListResponse<DatabaseSchema> listed =
        client.databaseSchemas().list(listParams);
    assertNotNull(listed.getData());

    DatabaseSchema listedWithCert =
        listed.getData().stream()
            .filter(s -> s.getId().equals(schemaWithCert.getId()))
            .findFirst()
            .orElse(null);
    DatabaseSchema listedWithoutCert =
        listed.getData().stream()
            .filter(s -> s.getId().equals(schemaWithoutCert.getId()))
            .findFirst()
            .orElse(null);
    DatabaseSchema listedWithRegularTag =
        listed.getData().stream()
            .filter(s -> s.getId().equals(schemaWithRegularTag.getId()))
            .findFirst()
            .orElse(null);

    assertNotNull(listedWithCert);
    assertNotNull(listedWithoutCert);
    assertNotNull(listedWithRegularTag);

    assertNotNull(listedWithCert.getCertification(), "cert-tagged schema: certification missing");
    assertEquals(
        certTag.getFullyQualifiedName(),
        listedWithCert.getCertification().getTagLabel().getTagFQN());

    assertNull(listedWithoutCert.getCertification(), "untagged schema: false-positive cert");
    assertNull(
        listedWithRegularTag.getCertification(),
        "non-cert tag from another classification leaked as certification");
  }

  private org.openmetadata.schema.entity.data.DatabaseSchema createDatabaseSchemaNamed(
      TestNamespace ns, String databaseFqn, String name) {
    org.openmetadata.schema.api.data.CreateDatabaseSchema createSchema =
        new org.openmetadata.schema.api.data.CreateDatabaseSchema();
    createSchema.setName(ns.shortPrefix(name));
    createSchema.setDatabase(databaseFqn);
    return SdkClients.adminClient().databaseSchemas().create(createSchema);
  }

  @Test
  void patch_systemTagProvider_rejected(TestNamespace ns) throws Exception {
    // #29974: a seeded system tag (its provider inherited from the system classification, see
    // TagResource) must not have its provider flipped to user via PATCH - that strips the delete
    // protection that keeps system tags from being removed.
    Tag goldTag = SdkClients.adminClient().tags().getByName("Certification.Gold");
    assertEquals(ProviderType.SYSTEM, goldTag.getProvider());

    JsonNode providerToUser =
        new ObjectMapper()
            .readTree("[{\"op\":\"replace\",\"path\":\"/provider\",\"value\":\"user\"}]");
    assertThrows(
        InvalidRequestException.class,
        () ->
            SdkClients.adminClient()
                .getHttpClient()
                .execute(
                    HttpMethod.PATCH, "/v1/tags/" + goldTag.getId(), providerToUser, Tag.class),
        "Changing the provider of a system tag should be rejected");

    Tag reloaded = SdkClients.adminClient().tags().getByName("Certification.Gold");
    assertEquals(
        ProviderType.SYSTEM, reloaded.getProvider(), "System provider must remain unchanged");
  }

  @Test
  void patch_systemTagParentOrClassification_rejected(TestNamespace ns) {
    // A system tag is matched by its FQN, so a new parent or classification renames it as much as
    // a new name does.
    Classification home = createClassification(ns);
    Classification elsewhere = createClassification(ns);
    Tag sibling = createEntity(tagIn(ns.shortPrefix("sibling"), home));
    CreateTag systemRequest = tagIn(ns.shortPrefix("seeded"), home);
    systemRequest.setProvider(ProviderType.SYSTEM);
    Tag systemTag = createEntity(systemRequest);

    for (JsonNode move :
        List.of(
            JsonUtils.valueToTree(
                List.of(
                    Map.of(
                        "op",
                        "add",
                        "path",
                        "/parent",
                        "value",
                        Map.of("id", sibling.getId().toString(), "type", Entity.TAG)))),
            JsonUtils.valueToTree(
                List.of(
                    Map.of(
                        "op",
                        "replace",
                        "path",
                        "/classification",
                        "value",
                        Map.of(
                            "id",
                            elsewhere.getId().toString(),
                            "type",
                            Entity.CLASSIFICATION)))))) {
      assertThrows(
          InvalidRequestException.class,
          () -> SdkClients.adminClient().tags().patch(systemTag.getId(), move),
          move.toString());
    }
    assertEquals(
        systemTag.getFullyQualifiedName(),
        SdkClients.adminClient().tags().get(systemTag.getId().toString()).getFullyQualifiedName());
  }

  private Tag createTagWithPatternRecognizer(TestNamespace ns, String name) {
    Map<String, Object> config = new LinkedHashMap<>();
    config.put("type", "pattern");
    config.put("patterns", List.of(Map.of("name", "id", "regex", "^id$", "score", 0.8)));
    config.put("regexFlags", Map.of("dotAll", true, "multiline", true, "ignoreCase", true));
    config.put("supportedLanguage", "any");
    CreateTag request =
        tagIn(ns.shortPrefix(name), createClassification(ns))
            .withRecognizers(
                List.of(new Recognizer().withName("Government_ID").withRecognizerConfig(config)));
    return createEntity(request);
  }

  @Test
  void patch_recognizerWithoutSupportedLanguage_rejected(TestNamespace ns) {
    // The ingestion client cannot parse a pattern recognizer without supportedLanguage, so
    // auto-classification would skip the tag while the run still passes.
    Tag tag = createTagWithPatternRecognizer(ns, "recognized");

    JsonNode dropLanguage =
        JsonUtils.valueToTree(
            List.of(
                Map.of(
                    "op", "remove", "path", "/recognizers/0/recognizerConfig/supportedLanguage")));
    InvalidRequestException error =
        assertThrows(
            InvalidRequestException.class,
            () -> SdkClients.adminClient().tags().patch(tag.getId(), dropLanguage));
    assertTrue(error.getMessage().contains("supportedLanguage"), error.getMessage());

    Tag reloaded = getEntityWithFields(tag.getId().toString(), "recognizers");
    Map<?, ?> storedConfig =
        JsonUtils.convertValue(
            reloaded.getRecognizers().getFirst().getRecognizerConfig(), Map.class);
    assertEquals("any", storedConfig.get("supportedLanguage"));
  }

  @Test
  void post_recognizerWithoutSupportedLanguage_rejected(TestNamespace ns) {
    Map<String, Object> config =
        Map.of("type", "pattern", "patterns", List.of(Map.of("name", "id", "regex", "^id$")));
    CreateTag request =
        tagIn(ns.shortPrefix("unlanguaged"), createClassification(ns))
            .withRecognizers(
                List.of(new Recognizer().withName("Government_ID").withRecognizerConfig(config)));

    InvalidRequestException error =
        assertThrows(InvalidRequestException.class, () -> createEntity(request));
    assertTrue(error.getMessage().contains("supportedLanguage"), error.getMessage());
  }

  // A tag as stored before the language rule: its recognizer config has no supportedLanguage.
  private Tag storeTagWithoutSupportedLanguage(TestNamespace ns) {
    Tag created = createTagWithPatternRecognizer(ns, "legacy");
    Tag legacy = getEntityWithFields(created.getId().toString(), "recognizers");
    Map<String, Object> legacyConfig =
        new LinkedHashMap<>(
            JsonUtils.convertValue(
                legacy.getRecognizers().getFirst().getRecognizerConfig(), Map.class));
    legacyConfig.remove("supportedLanguage");
    legacy.getRecognizers().getFirst().setRecognizerConfig(legacyConfig);
    Entity.getCollectionDAO().tagDAO().update(legacy);
    EntityRepository.invalidateCacheForEntity(
        Entity.TAG, legacy.getId(), legacy.getFullyQualifiedName());
    return legacy;
  }

  @Test
  void patch_tagStoredWithoutSupportedLanguage_staysEditable(TestNamespace ns) {
    // A recognizer stored before the language rule must not block unrelated edits to its tag.
    Tag legacy = storeTagWithoutSupportedLanguage(ns);
    JsonNode newDescription =
        JsonUtils.valueToTree(
            List.of(Map.of("op", "replace", "path", "/description", "value", "edited")));
    Tag patched = SdkClients.adminClient().tags().patch(legacy.getId(), newDescription);

    assertEquals("edited", patched.getDescription());
  }

  @Test
  void put_tagStoredWithoutSupportedLanguage_resentWithoutIds_accepted(TestNamespace ns) {
    // A PUT may resend the stored recognizers without their ids; unchanged configs still pass.
    Tag legacy = storeTagWithoutSupportedLanguage(ns);
    List<Recognizer> resent =
        legacy.getRecognizers().stream()
            .map(
                r ->
                    new Recognizer()
                        .withName(r.getName())
                        .withRecognizerConfig(r.getRecognizerConfig()))
            .toList();
    CreateTag putBody =
        new CreateTag()
            .withName(legacy.getName())
            .withClassification(legacy.getClassification().getFullyQualifiedName())
            .withDescription("edited")
            .withRecognizers(resent);

    Tag updated =
        SdkClients.adminClient()
            .getHttpClient()
            .execute(HttpMethod.PUT, "/v1/tags", putBody, Tag.class);

    assertEquals("edited", updated.getDescription());
  }

  @Test
  void post_tagWithParentFromAnotherClassification_rejected(TestNamespace ns) {
    Classification named = createClassification(ns);
    Classification other = createClassification(ns);
    Tag otherParent = createEntity(tagIn(ns.shortPrefix("otherParent"), other));
    CreateTag request = tagIn(ns.shortPrefix("child"), named);
    request.setParent(otherParent.getFullyQualifiedName());

    assertThrows(InvalidRequestException.class, () -> createEntity(request));
  }

  @Test
  void put_systemTagProvider_preserved(TestNamespace ns) throws Exception {
    // A PUT carrying a user provider must not downgrade a seeded system tag - the system provider
    // is preserved silently instead of stored as user.
    Tag goldTag = SdkClients.adminClient().tags().getByName("Certification.Gold");
    assertEquals(ProviderType.SYSTEM, goldTag.getProvider());

    CreateTag putBody =
        new CreateTag()
            .withName(goldTag.getName())
            .withClassification("Certification")
            .withDescription(goldTag.getDescription())
            .withProvider(ProviderType.USER);
    Tag updated =
        SdkClients.adminClient()
            .getHttpClient()
            .execute(HttpMethod.PUT, "/v1/tags", putBody, Tag.class);
    assertEquals(
        ProviderType.SYSTEM, updated.getProvider(), "PUT must not downgrade the system provider");

    // Reload to confirm the system provider was persisted, not just reflected in the response.
    Tag reloaded = SdkClients.adminClient().tags().getByName("Certification.Gold");
    assertEquals(
        ProviderType.SYSTEM, reloaded.getProvider(), "System provider must remain persisted");
  }

  @Test
  void test_certificationTagRenamePropagatesToEntityAndSearch(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    ObjectMapper mapper = new ObjectMapper();

    // Step 1: Get the existing Certification classification (seeded by the system)
    org.openmetadata.schema.entity.classification.Classification certClassification =
        client.classifications().getByName("Certification", null);
    assertNotNull(certClassification, "Certification classification must exist as a system entity");

    // Step 2: Create a new tag under Certification
    String originalTagName = ns.shortPrefix("cert_tag");
    CreateTag createTag = new CreateTag();
    createTag.setName(originalTagName);
    createTag.setClassification(certClassification.getFullyQualifiedName());
    createTag.setDescription("Tag for rename propagation test");
    Tag certTag = SdkClients.adminClient().tags().create(createTag);
    String originalTagFqn = certTag.getFullyQualifiedName();
    assertEquals("Certification." + originalTagName, originalTagFqn);

    // Step 3: Create the DB hierarchy and a DatabaseSchema
    org.openmetadata.schema.entity.services.DatabaseService dbService =
        createDatabaseService(ns, "cert_rename_svc");
    org.openmetadata.schema.entity.data.Database db =
        createDatabase(ns, dbService.getFullyQualifiedName());
    DatabaseSchema schema = createDatabaseSchema(ns, db.getFullyQualifiedName());

    // Step 4: Apply the certification tag to the DatabaseSchema via setCertification()
    org.openmetadata.schema.type.TagLabel tagLabel =
        new org.openmetadata.schema.type.TagLabel()
            .withTagFQN(originalTagFqn)
            .withSource(org.openmetadata.schema.type.TagLabel.TagSource.CLASSIFICATION)
            .withLabelType(org.openmetadata.schema.type.TagLabel.LabelType.MANUAL);

    schema.setCertification(new AssetCertification().withTagLabel(tagLabel));
    DatabaseSchema taggedSchema =
        client.databaseSchemas().update(schema.getId().toString(), schema);

    assertNotNull(taggedSchema);
    // Certification tags are stored in the `certification` field, not in `tags`.
    // Verify via a fresh fetch with fields=certification.
    DatabaseSchema schemaWithCert =
        client.databaseSchemas().get(taggedSchema.getId().toString(), "certification");
    assertNotNull(
        schemaWithCert.getCertification(),
        "Schema must have a certification after tag application");
    assertEquals(
        originalTagFqn,
        schemaWithCert.getCertification().getTagLabel().getTagFQN(),
        "Schema certification tagFQN must match the applied certification tag");

    // Step 5: Verify search finds the schema by the original tag FQN
    // Certification tags are indexed under certification.tagLabel.tagFQN, not tags.tagFQN
    String tagFilterBefore =
        String.format(
            "{\"query\":{\"bool\":{\"must\":[{\"term\":{\"certification.tagLabel.tagFQN\":\"%s\"}}]}}}",
            originalTagFqn);
    Awaitility.await("Schema should be searchable by original tag FQN")
        .atMost(30, TimeUnit.SECONDS)
        .pollInterval(Duration.ofMillis(250))
        .untilAsserted(
            () -> {
              String resp =
                  client
                      .search()
                      .query("*")
                      .index("database_schema_search_index")
                      .queryFilter(tagFilterBefore)
                      .size(10)
                      .execute();
              JsonNode hits = mapper.readTree(resp).path("hits").path("hits");
              assertTrue(
                  hits.isArray() && !hits.isEmpty(),
                  "Schema should be findable by original tag FQN before rename");
              boolean found = false;
              for (JsonNode hit : hits) {
                if (schema
                    .getFullyQualifiedName()
                    .equals(hit.path("_source").path("fullyQualifiedName").asText())) {
                  found = true;
                  break;
                }
              }
              assertTrue(found, "Schema should appear in search results under original tag FQN");
            });

    // Step 6: Rename the certification tag (change its name — this changes the FQN)
    String renamedTagName = ns.shortPrefix("cert_tag_renamed");
    certTag.setName(renamedTagName);
    Tag renamedTag = SdkClients.adminClient().tags().update(certTag.getId().toString(), certTag);
    assertEquals(renamedTagName, renamedTag.getName());
    String newTagFqn = renamedTag.getFullyQualifiedName();
    assertEquals("Certification." + renamedTagName, newTagFqn);

    // Step 7: Wait until certification tagFQN propagates to the entity
    // (name/FQN change must propagate to all referencing entities' certification field)
    Awaitility.await("Schema certification tagFQN should update after tag rename")
        .atMost(30, TimeUnit.SECONDS)
        .pollInterval(Duration.ofMillis(250))
        .untilAsserted(
            () -> {
              DatabaseSchema fetched =
                  client
                      .databaseSchemas()
                      .getByName(schema.getFullyQualifiedName(), "certification");
              assertNotNull(fetched, "Schema must be fetchable by name after tag rename");
              assertNotNull(
                  fetched.getCertification(),
                  "Schema must still have certification after tag rename");
              assertNotNull(
                  fetched.getCertification().getTagLabel(), "Certification must have a tagLabel");
              assertEquals(
                  newTagFqn,
                  fetched.getCertification().getTagLabel().getTagFQN(),
                  "Tag FQN on schema certification must be updated to new FQN after name rename");
            });

    // Step 8: Search must find the schema under the new tag FQN
    String tagFilterAfter =
        String.format(
            "{\"query\":{\"bool\":{\"must\":[{\"term\":{\"certification.tagLabel.tagFQN\":\"%s\"}}]}}}",
            newTagFqn);
    Awaitility.await("Schema should be searchable by new tag FQN after rename")
        .atMost(30, TimeUnit.SECONDS)
        .pollInterval(Duration.ofMillis(250))
        .untilAsserted(
            () -> {
              String resp =
                  client
                      .search()
                      .query("*")
                      .index("database_schema_search_index")
                      .queryFilter(tagFilterAfter)
                      .size(10)
                      .execute();
              JsonNode hits = mapper.readTree(resp).path("hits").path("hits");
              assertTrue(
                  hits.isArray() && !hits.isEmpty(),
                  "Schema should be findable by new tag FQN after name rename");
              boolean found = false;
              for (JsonNode hit : hits) {
                if (schema
                    .getFullyQualifiedName()
                    .equals(hit.path("_source").path("fullyQualifiedName").asText())) {
                  found = true;
                  break;
                }
              }
              assertTrue(
                  found,
                  "Schema should appear in search results under new tag FQN after name rename");
            });

    // Step 9: Delete the certification tag and verify the schema no longer has a certification
    SdkClients.adminClient().tags().delete(certTag.getId().toString());

    DatabaseSchema schemaAfterTagDelete =
        client.databaseSchemas().getByName(schema.getFullyQualifiedName(), "certification");
    assertNotNull(
        schemaAfterTagDelete, "Schema must still be fetchable after certification tag deletion");
    assertNull(
        schemaAfterTagDelete.getCertification(),
        "Schema must not have a certification after the certification tag is deleted");
  }

  @Test
  void test_ownerPropagationFromClassificationToTagSearchIndex(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    ObjectMapper mapper = new ObjectMapper();

    Classification classification = createClassification(ns);
    Tag tag =
        createEntity(
            new CreateTag()
                .withName(ns.shortPrefix("owner_prop_tag"))
                .withClassification(classification.getFullyQualifiedName())
                .withDescription("Tag for owner propagation test"));

    Classification fetched =
        client.classifications().get(classification.getId().toString(), "owners");
    fetched.setOwners(List.of(testUser1Ref()));
    client.classifications().update(fetched.getId().toString(), fetched);

    UUID tagId = tag.getId();
    Awaitility.await("Tag search index should reflect inherited owner from classification")
        .atMost(Duration.ofSeconds(30))
        .pollDelay(Duration.ZERO)
        .pollInterval(Duration.ofMillis(250))
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              String response =
                  client.search().query("id:" + tagId).index("tag_search_index").size(1).execute();
              JsonNode root = mapper.readTree(response);
              JsonNode hits = root.path("hits").path("hits");
              assertTrue(hits.isArray() && !hits.isEmpty(), "Tag should be in tag_search_index");

              JsonNode source = null;
              for (JsonNode hit : hits) {
                if (tagId.toString().equals(hit.path("_id").asText())
                    || tagId.toString().equals(hit.path("_source").path("id").asText())) {
                  source = hit.path("_source");
                  break;
                }
              }
              assertNotNull(source, "Tag document not found in search hits");

              JsonNode owners = source.path("owners");
              assertTrue(
                  owners.isArray() && !owners.isEmpty(),
                  "Owners should be propagated to tag search index");
              assertTrue(
                  StreamSupport.stream(owners.spliterator(), false)
                      .anyMatch(o -> testUser1().getId().toString().equals(o.path("id").asText())),
                  "Owner should match the user set on the classification");
            });
  }

  // ===================================================================
  // BULK REMOVE TAG FROM ASSETS — dryRun behavior (issue #27954)
  // ===================================================================

  @Test
  void test_bulkRemoveTagFromAssets_dryRunTrue_doesNotRemove(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Tag tag = createTagForBulk(ns, "dr_true");
    Table table = createTableTaggedWith(ns, tag, "dr_true");

    AddTagToAssetsRequest dryRunRemove =
        new AddTagToAssetsRequest()
            .withDryRun(true)
            .withAssets(List.of(table.getEntityReference()));
    String path = "/v1/tags/" + tag.getId() + "/assets/remove";
    client.getHttpClient().execute(HttpMethod.PUT, path, dryRunRemove, Void.class);

    UUID tableId = table.getId();
    String tagFqn = tag.getFullyQualifiedName();
    Awaitility.await("Tag must remain on asset throughout dryRun window")
        .pollDelay(Duration.ofSeconds(1))
        .pollInterval(Duration.ofSeconds(2))
        .atMost(Duration.ofSeconds(45))
        .during(Duration.ofSeconds(20))
        .until(() -> tableHasTag(client, tableId, tagFqn));
  }

  @Test
  void test_bulkRemoveTagFromAssets_dryRunFalse_removes(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Tag tag = createTagForBulk(ns, "dr_false");
    Table table = createTableTaggedWith(ns, tag, "dr_false");
    var tagCache = CacheBundle.getCachedTagUsageDao();
    if (tagCache != null) {
      tagCache.putTags(
          Entity.TABLE,
          table.getId(),
          JsonUtils.pojoToJson(table.getTags()),
          SettingsCache.isGlossaryTagPropagationEnabled());
    }

    AddTagToAssetsRequest realRemove =
        new AddTagToAssetsRequest()
            .withDryRun(false)
            .withAssets(List.of(table.getEntityReference()));
    String path = "/v1/tags/" + tag.getId() + "/assets/remove";
    client.getHttpClient().execute(HttpMethod.PUT, path, realRemove, Void.class);

    UUID tableId = table.getId();
    String tagFqn = tag.getFullyQualifiedName();
    Awaitility.await("Tag should be removed from asset when dryRun=false")
        .pollDelay(Duration.ZERO)
        .pollInterval(Duration.ofMillis(250))
        .atMost(Duration.ofSeconds(45))
        .untilAsserted(() -> assertFalse(tableHasTag(client, tableId, tagFqn)));
  }

  @Test
  void test_bulkAddTagToAssets_dryRunTrue_doesNotApply(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Tag tag = createTagForBulk(ns, "add_dr_true");
    Table table = createBareTable(ns, "add_dr_true");

    AddTagToAssetsRequest dryRunAdd =
        new AddTagToAssetsRequest()
            .withDryRun(true)
            .withAssets(List.of(table.getEntityReference()));
    String path = "/v1/tags/" + tag.getId() + "/assets/add";
    client.getHttpClient().execute(HttpMethod.PUT, path, dryRunAdd, Void.class);

    UUID tableId = table.getId();
    String tagFqn = tag.getFullyQualifiedName();
    Awaitility.await("Tag must NOT be applied to asset throughout dryRun window")
        .pollDelay(Duration.ofSeconds(1))
        .pollInterval(Duration.ofSeconds(2))
        .atMost(Duration.ofSeconds(45))
        .during(Duration.ofSeconds(20))
        .until(() -> !tableHasTag(client, tableId, tagFqn));
  }

  @Test
  void test_bulkAddTagToAssets_dryRunFalse_updatesCachedTable(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Tag tag = createTagForBulk(ns, "add_cached");
    Table table = createBareTable(ns, "add_cached");
    var tagCache = CacheBundle.getCachedTagUsageDao();
    if (tagCache != null) {
      tagCache.putTags(
          Entity.TABLE,
          table.getId(),
          JsonUtils.pojoToJson(List.of()),
          SettingsCache.isGlossaryTagPropagationEnabled());
    }

    AddTagToAssetsRequest request =
        new AddTagToAssetsRequest()
            .withDryRun(false)
            .withAssets(List.of(table.getEntityReference()));
    client
        .getHttpClient()
        .execute(HttpMethod.PUT, "/v1/tags/" + tag.getId() + "/assets/add", request, Void.class);

    Awaitility.await("Tag should be applied to asset when dryRun=false")
        .pollDelay(Duration.ZERO)
        .pollInterval(Duration.ofMillis(250))
        .atMost(Duration.ofSeconds(45))
        .untilAsserted(
            () -> assertTrue(tableHasTag(client, table.getId(), tag.getFullyQualifiedName())));
  }

  @Test
  void test_bulkAddTagsToAssets_partialFailure_onePassRestFail_reportsPartialSuccess(
      TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    // Mutually-exclusive classification with two sibling tags; an asset that
    // already carries one sibling fails the per-asset mutual-exclusion check
    // when the other sibling is bulk-added. One bare asset passes; the rest
    // fail → status must be PARTIAL_SUCCESS (the old `> 1` threshold reported
    // FAILURE, hiding the single passing asset).
    Classification classification =
        client
            .classifications()
            .create(
                new CreateClassification()
                    .withName(ns.shortPrefix("mx_cls_pf"))
                    .withDescription("Mutually-exclusive classification for partial-failure")
                    .withMutuallyExclusive(true));
    Tag conflictTag =
        client
            .tags()
            .create(
                new CreateTag()
                    .withName(ns.shortPrefix("mx_conf_pf"))
                    .withClassification(classification.getName())
                    .withDescription("conflicting sibling already on the failing assets"));
    Tag addingTag =
        client
            .tags()
            .create(
                new CreateTag()
                    .withName(ns.shortPrefix("mx_add_pf"))
                    .withClassification(classification.getName())
                    .withDescription("the tag being bulk-added"));
    TagLabel conflictLabel =
        new TagLabel()
            .withTagFQN(conflictTag.getFullyQualifiedName())
            .withSource(TagLabel.TagSource.CLASSIFICATION)
            .withLabelType(TagLabel.LabelType.MANUAL)
            .withState(TagLabel.State.CONFIRMED);

    Table passTable = createBareTable(ns, "mx_pass_pf");
    List<Table> failTables = new ArrayList<>();
    for (int i = 0; i < 3; i++) {
      Table t = createBareTable(ns, "mx_fail_pf" + i);
      Table fetched = client.tables().get(t.getId().toString(), "tags");
      fetched.setTags(List.of(conflictLabel));
      client.tables().update(t.getId().toString(), fetched);
      failTables.add(t);
    }

    // Each asset is saved on its own: the lone passing asset gets `addingTag` and
    // the failing ones keep their tags. The /v1/tags/{id}/assets/add endpoint is
    // *asynchronous* (EntityResource.bulkAddToAssetsAsync): the HTTP body is just a jobId ack,
    // and the final BulkOperationResult — whose status is computed by the shared
    // deriveBulkOperationStatus helper (the `> 0` fix) — is delivered via
    // websocket, not in the HTTP body. The Tag path's status fix is therefore
    // covered by EntityRepositoryBulkOperationStatusTest plus the synchronous
    // glossary ITs; this test verifies the Tag path's validation+apply behavior
    // via the observable side effect: exactly one asset passes and gets the tag.
    List<EntityReference> assets = new ArrayList<>();
    assets.add(passTable.getEntityReference());
    assets.addAll(failTables.stream().map(Table::getEntityReference).toList());

    AddTagToAssetsRequest add = new AddTagToAssetsRequest().withDryRun(false).withAssets(assets);
    String path = "/v1/tags/" + addingTag.getId() + "/assets/add";
    client.getHttpClient().execute(HttpMethod.PUT, path, add, Void.class);

    UUID passTableId = passTable.getId();
    String addingTagFqn = addingTag.getFullyQualifiedName();
    Awaitility.await("lone passing asset must receive the adding tag (1 validation pass)")
        .pollDelay(Duration.ZERO)
        .pollInterval(Duration.ofMillis(250))
        .atMost(Duration.ofSeconds(60))
        .untilAsserted(() -> assertTrue(tableHasTag(client, passTableId, addingTagFqn)));
    // The failing assets already carry the mutually-exclusive sibling, so they
    // must not receive addingTag.
    for (Table t : failTables) {
      assertFalse(
          tableHasTag(client, t.getId(), addingTagFqn),
          "failing assets must not receive the mutually-exclusive adding tag");
    }
  }

  @Test
  void test_bulkRemoveTagFromAssets_dryRunOmitted_defaultsToPreview(TestNamespace ns)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Tag tag = createTagForBulk(ns, "dr_omit");
    Table table = createTableTaggedWith(ns, tag, "dr_omit");

    String rawBody = "{\"assets\":[{\"id\":\"" + table.getId() + "\",\"type\":\"table\"}]}";
    String path = "/v1/tags/" + tag.getId() + "/assets/remove";
    client.getHttpClient().execute(HttpMethod.PUT, path, rawBody, Void.class);

    UUID tableId = table.getId();
    String tagFqn = tag.getFullyQualifiedName();
    Awaitility.await("Tag must remain on asset when dryRun is omitted (default preview)")
        .pollDelay(Duration.ofSeconds(1))
        .pollInterval(Duration.ofSeconds(2))
        .atMost(Duration.ofSeconds(45))
        .during(Duration.ofSeconds(20))
        .until(() -> tableHasTag(client, tableId, tagFqn));
  }

  private Tag createTagForBulk(TestNamespace ns, String suffix) {
    Classification classification = createClassification(ns);
    CreateTag createTag = new CreateTag();
    createTag.setName(ns.shortPrefix("br_" + suffix));
    createTag.setClassification(classification.getFullyQualifiedName());
    createTag.setDescription("Tag for bulk remove dryRun test");
    return createEntity(createTag);
  }

  private Table createBareTable(TestNamespace ns, String suffix) {
    OpenMetadataClient client = SdkClients.adminClient();
    org.openmetadata.schema.entity.services.DatabaseService dbService =
        createDatabaseService(ns, "br_svc_" + suffix);
    org.openmetadata.schema.entity.data.Database db =
        createDatabase(ns, dbService.getFullyQualifiedName());
    DatabaseSchema schema = createDatabaseSchema(ns, db.getFullyQualifiedName());

    org.openmetadata.schema.api.data.CreateTable createTable =
        new org.openmetadata.schema.api.data.CreateTable();
    createTable.setName(ns.shortPrefix("br_tbl_" + suffix));
    createTable.setDatabaseSchema(schema.getFullyQualifiedName());
    createTable.setColumns(
        List.of(
            new org.openmetadata.schema.type.Column()
                .withName("id")
                .withDataType(org.openmetadata.schema.type.ColumnDataType.BIGINT)));
    return client.tables().create(createTable);
  }

  private Table createTableTaggedWith(TestNamespace ns, Tag tag, String suffix) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createBareTable(ns, suffix);

    TagLabel tagLabel =
        new TagLabel()
            .withTagFQN(tag.getFullyQualifiedName())
            .withSource(TagLabel.TagSource.CLASSIFICATION)
            .withLabelType(TagLabel.LabelType.MANUAL)
            .withState(TagLabel.State.CONFIRMED);

    Table fetched = client.tables().get(table.getId().toString(), "tags");
    fetched.setTags(List.of(tagLabel));
    Table tagged = client.tables().update(table.getId().toString(), fetched);
    assertNotNull(tagged.getTags(), "Patched table should expose tags");
    assertTrue(
        tableHasTag(client, table.getId(), tag.getFullyQualifiedName()),
        "Patched table should already have the tag applied");
    return tagged;
  }

  private boolean tableHasTag(OpenMetadataClient client, UUID tableId, String tagFqn) {
    Table refreshed = client.tables().get(tableId.toString(), "tags");
    return refreshed.getTags() != null
        && refreshed.getTags().stream().anyMatch(t -> tagFqn.equals(t.getTagFQN()));
  }

  // ===================================================================
  // Issue #28696 (tag analogue): renaming a tag so the new name keeps the old
  // name as a PREFIX must rewrite that tag's FQN on linked assets and must NOT
  // corrupt a sibling tag under the same classification that merely shares the
  // textual prefix. Tag asset propagation runs through the shared, now
  // boundary-aware UPDATE_FQN_PREFIX_SCRIPT (propagateToRelatedEntities, gated
  // on the displayName change a UI rename sends) — single-pass, so the exact
  // rename was already fine; the sibling assertion is what the boundary fix
  // protects.
  // ===================================================================
  @Test
  void test_renameTagPrefixExtension_rewritesAssetTagButNotSibling(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    ObjectMapper mapper = new ObjectMapper();

    Classification classification = createClassification(ns);
    Tag tag =
        client
            .tags()
            .create(
                new CreateTag()
                    .withName("ptag")
                    .withClassification(classification.getFullyQualifiedName())
                    .withDescription("tag renamed via prefix extension (#28696)"));
    Tag sibling =
        client
            .tags()
            .create(
                new CreateTag()
                    .withName("ptagx")
                    .withClassification(classification.getFullyQualifiedName())
                    .withDescription("sibling tag sharing the textual prefix"));
    String oldTagFqn = tag.getFullyQualifiedName();
    String siblingFqn = sibling.getFullyQualifiedName();

    Table asset = createTableTaggedWith(ns, tag, "p");
    Table assetSibling = createTableTaggedWith(ns, sibling, "px");

    awaitTableTag(client, mapper, asset.getId().toString(), oldTagFqn);
    awaitTableTag(client, mapper, assetSibling.getId().toString(), siblingFqn);

    tag.setName("ptag renamed");
    tag.setDisplayName("Renamed Tag");
    Tag renamed = patchEntity(tag.getId().toString(), tag);
    String newTagFqn = renamed.getFullyQualifiedName();
    assertTrue(
        !oldTagFqn.equals(newTagFqn) && newTagFqn.startsWith(oldTagFqn),
        "rename must extend the FQN as a prefix: " + newTagFqn);

    // The renamed tag's FQN follows on the linked asset...
    awaitTableTag(client, mapper, asset.getId().toString(), newTagFqn);
    // ...and the prefix-sharing sibling tag is left untouched.
    awaitTableTag(client, mapper, assetSibling.getId().toString(), siblingFqn);
  }

  private void awaitTableTag(
      OpenMetadataClient client, ObjectMapper mapper, String tableId, String expectedTagFqn) {
    Awaitility.await("table search doc carries tag " + expectedTagFqn)
        .atMost(Duration.ofSeconds(60))
        .pollDelay(Duration.ZERO)
        .pollInterval(Duration.ofMillis(250))
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              String response =
                  client
                      .search()
                      .query("id:" + tableId)
                      .index("table_search_index")
                      .size(1)
                      .execute();
              JsonNode hits = mapper.readTree(response).path("hits").path("hits");
              assertTrue(hits.isArray() && !hits.isEmpty(), "table should be indexed");
              List<String> tagFqns = new ArrayList<>();
              for (JsonNode tag : hits.get(0).path("_source").path("tags")) {
                tagFqns.add(tag.path("tagFQN").asText());
              }
              assertTrue(
                  tagFqns.contains(expectedTagFqn),
                  "Expected tagFQN '"
                      + expectedTagFqn
                      + "' on table search doc but found "
                      + tagFqns);
            });
  }

  /** Rename, then edit the description in the same session: the rename survives consolidation. */
  @Test
  void test_renameAndUpdateDescriptionConsolidation(final TestNamespace ns) {
    final Tag entity = createEntity(createMinimalRequest(ns));
    final Tag updated = renameThenUpdateDescription(entity, "renamed_" + ns.uniqueShortId(), 1);
    assertEquals(
        updated.getFullyQualifiedName(),
        getEntityByName(updated.getFullyQualifiedName()).getFullyQualifiedName());
  }

  /** Three rename + description cycles in one session each resolve by the latest FQN. */
  @Test
  void test_multipleRenamesWithUpdatesConsolidation(final TestNamespace ns) {
    Tag entity = createEntity(createMinimalRequest(ns));
    for (int cycle = 1; cycle <= 3; cycle++) {
      final String previousFqn = entity.getFullyQualifiedName();
      entity =
          renameThenUpdateDescription(entity, "renamed_" + cycle + "_" + ns.uniqueShortId(), cycle);
      assertEquals(entity.getName(), getEntityByName(entity.getFullyQualifiedName()).getName());
      assertThrows(
          Exception.class, () -> getEntityByName(previousFqn), "Old FQN no longer resolves");
    }
  }

  // ===================================================================
  // BULK ADD/REMOVE TAG TO ASSETS — synchronous tag validation
  // PUT /v1/tags/{id}/assets/add and /assets/remove are documented to return
  // 404 when the tag id does not exist. The tag must be validated on the
  // request thread (before the background job is queued) so an unknown,
  // mistyped, or soft-deleted tag id fails fast instead of replying 200 + jobId.
  // ===================================================================

  @Test
  void bulkAddTagToAssets_unknownTag_returns404(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    AddTagToAssetsRequest request = tagAssetsRequest();
    OpenMetadataException error =
        assertThrows(
            OpenMetadataException.class,
            () ->
                client
                    .getHttpClient()
                    .execute(
                        HttpMethod.PUT,
                        "/v1/tags/" + UUID.randomUUID() + "/assets/add",
                        request,
                        Void.class));
    assertEquals(404, error.getStatusCode(), error.getMessage());
    // G7: the 404 body is the standard CatalogGenericExceptionMapper envelope
    // ({"message": "... is not found"}), the same shape GET /v1/tags/{id} returns.
    assertResponseBodySaysNotFound(error);
  }

  @Test
  void bulkRemoveTagFromAssets_unknownTag_returns404(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    AddTagToAssetsRequest request = tagAssetsRequest();
    OpenMetadataException error =
        assertThrows(
            OpenMetadataException.class,
            () ->
                client
                    .getHttpClient()
                    .execute(
                        HttpMethod.PUT,
                        "/v1/tags/" + UUID.randomUUID() + "/assets/remove",
                        request,
                        Void.class));
    assertEquals(404, error.getStatusCode(), error.getMessage());
    assertResponseBodySaysNotFound(error);
  }

  @Test
  void bulkAddTagToAssets_softDeletedTag_returns404(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Tag tag = createTagUnder(createClassification(ns), ns, "tag_soft_deleted_add");
    client.tags().delete(tag.getId().toString()); // default hardDelete=false -> soft delete

    AddTagToAssetsRequest request = tagAssetsRequest();
    OpenMetadataException error =
        assertThrows(
            OpenMetadataException.class,
            () ->
                client
                    .getHttpClient()
                    .execute(
                        HttpMethod.PUT,
                        "/v1/tags/" + tag.getId() + "/assets/add",
                        request,
                        Void.class));
    assertEquals(404, error.getStatusCode(), error.getMessage());
  }

  @Test
  void bulkRemoveTagFromAssets_softDeletedTag_returns404(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Tag tag = createTagUnder(createClassification(ns), ns, "tag_soft_deleted_remove");
    client.tags().delete(tag.getId().toString()); // default hardDelete=false -> soft delete

    AddTagToAssetsRequest request = tagAssetsRequest();
    OpenMetadataException error =
        assertThrows(
            OpenMetadataException.class,
            () ->
                client
                    .getHttpClient()
                    .execute(
                        HttpMethod.PUT,
                        "/v1/tags/" + tag.getId() + "/assets/remove",
                        request,
                        Void.class));
    assertEquals(404, error.getStatusCode(), error.getMessage());
  }

  @Test
  void bulkAddTagToAssets_validTag_returns200AndAppliesThenRemovesTag(TestNamespace ns)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Tag tag = createTagUnder(createClassification(ns), ns, "tag_assets_happy_path");
    Table table = createTable(ns);
    String tagFqn = tag.getFullyQualifiedName();

    AddTagToAssetsRequest addRequest =
        new AddTagToAssetsRequest()
            .withDryRun(false)
            .withAssets(List.of(table.getEntityReference()));

    BulkAssetsOperationResponse started =
        client
            .getHttpClient()
            .execute(
                HttpMethod.PUT,
                "/v1/tags/" + tag.getId() + "/assets/add",
                addRequest,
                BulkAssetsOperationResponse.class);
    assertNotNull(started.getJobId(), "200 response must carry a jobId");
    assertTrue(
        started.getMessage() != null && started.getMessage().contains("initiated"),
        "Unexpected started message: " + started.getMessage());

    Awaitility.await("bulk add applies the tag to the table")
        .atMost(Duration.ofSeconds(30))
        .pollInterval(Duration.ofMillis(500))
        .untilAsserted(
            () ->
                assertTrue(
                    tagFqnsOf(client.tables().get(table.getId().toString(), "tags"))
                        .contains(tagFqn),
                    "table tags should include " + tagFqn));

    BulkAssetsOperationResponse removed =
        client
            .getHttpClient()
            .execute(
                HttpMethod.PUT,
                "/v1/tags/" + tag.getId() + "/assets/remove",
                new AddTagToAssetsRequest()
                    .withDryRun(false)
                    .withAssets(List.of(table.getEntityReference())),
                BulkAssetsOperationResponse.class);
    assertNotNull(removed.getJobId(), "200 response must carry a jobId");

    Awaitility.await("bulk remove drops the tag from the table")
        .atMost(Duration.ofSeconds(30))
        .pollInterval(Duration.ofMillis(500))
        .untilAsserted(
            () ->
                assertFalse(
                    tagFqnsOf(client.tables().get(table.getId().toString(), "tags"))
                        .contains(tagFqn),
                    "table tags should no longer include " + tagFqn));
  }

  private static AddTagToAssetsRequest tagAssetsRequest() {
    return new AddTagToAssetsRequest()
        .withDryRun(false)
        .withAssets(
            List.of(new EntityReference().withId(UUID.randomUUID()).withType(Entity.TABLE)));
  }

  /**
   * Asserts the thrown {@link OpenMetadataException} carries the standard "not found" error body
   * produced by {@code CatalogGenericExceptionMapper} for an {@code EntityNotFoundException}.
   */
  private static void assertResponseBodySaysNotFound(OpenMetadataException error) {
    String body =
        error instanceof org.openmetadata.sdk.exceptions.ApiException apiError
            ? apiError.getResponseBody()
            : error.getMessage();
    assertNotNull(body, "404 response must carry a body");
    assertTrue(
        body.toLowerCase(Locale.ROOT).contains("not found"),
        "404 body should mention 'not found'; was: " + body);
  }

  private static Set<String> tagFqnsOf(Table table) {
    return listOrEmpty(table.getTags()).stream()
        .map(TagLabel::getTagFQN)
        .collect(Collectors.toSet());
  }

  private Table createTable(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    Database database =
        Databases.create().name(ns.prefix("db")).in(service.getFullyQualifiedName()).execute();
    DatabaseSchema schema = DatabaseSchemaTestFactory.create(ns, database.getFullyQualifiedName());
    CreateTable createTable =
        new CreateTable()
            .withName(ns.prefix("table"))
            .withDatabaseSchema(schema.getFullyQualifiedName())
            .withColumns(
                List.of(
                    new Column()
                        .withName("id")
                        .withDataType(ColumnDataType.BIGINT)
                        .withDescription("ID column")));
    return SdkClients.adminClient().tables().create(createTable);
  }
}
