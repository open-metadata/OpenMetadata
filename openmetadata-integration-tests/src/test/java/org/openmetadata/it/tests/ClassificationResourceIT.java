package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.schema.api.classification.AutoClassificationConfig;
import org.openmetadata.schema.api.classification.CreateClassification;
import org.openmetadata.schema.api.classification.CreateTag;
import org.openmetadata.schema.api.data.CreateGlossary;
import org.openmetadata.schema.api.data.CreateGlossaryTerm;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.entity.classification.Classification;
import org.openmetadata.schema.entity.classification.Tag;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.EntityHistory;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.ProviderType;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.csv.CsvImportResult;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.InvalidRequestException;
import org.openmetadata.sdk.models.ListParams;
import org.openmetadata.sdk.models.ListResponse;
import org.openmetadata.sdk.network.HttpMethod;

/**
 * Integration tests for Classification entity operations.
 *
 * <p>Extends BaseEntityIT to inherit common entity tests. Adds classification-specific tests.
 *
 * <p>Migrated from: org.openmetadata.service.resources.tags.ClassificationResourceTest
 */
@Execution(ExecutionMode.CONCURRENT)
public class ClassificationResourceIT extends BaseEntityIT<Classification, CreateClassification> {

  // Disable tests that don't apply to Classification
  {
    supportsFollowers = false; // Classifications don't support followers
    supportsTags = false; // Classifications don't support tags field
    supportsDataProducts = false; // Classifications don't support dataProducts
    supportsListHistoryByTimestamp = true;
  }

  // ===================================================================
  // ABSTRACT METHOD IMPLEMENTATIONS (Required by BaseEntityIT)
  // ===================================================================

  @Override
  protected CreateClassification createMinimalRequest(TestNamespace ns) {
    CreateClassification request = new CreateClassification();
    request.setName(ns.prefix("classification"));
    request.setDescription("Test classification created by integration test");

    return request;
  }

  @Override
  protected CreateClassification createRequest(String name, TestNamespace ns) {
    CreateClassification request = new CreateClassification();
    request.setName(name);
    request.setDescription("Test classification");

    return request;
  }

  @Override
  protected Classification createEntity(CreateClassification createRequest) {
    return SdkClients.adminClient().classifications().create(createRequest);
  }

  @Override
  protected Classification getEntity(String id) {
    return SdkClients.adminClient().classifications().get(id);
  }

  @Override
  protected Classification getEntityByName(String fqn) {
    return SdkClients.adminClient().classifications().getByName(fqn);
  }

  @Override
  protected Classification patchEntity(String id, Classification entity) {
    return SdkClients.adminClient().classifications().update(id, entity);
  }

  @Override
  protected void deleteEntity(String id) {
    SdkClients.adminClient().classifications().delete(id);
  }

  @Override
  protected void restoreEntity(String id) {
    SdkClients.adminClient().classifications().restore(id);
  }

  @Override
  protected void hardDeleteEntity(String id) {
    java.util.Map<String, String> params = new java.util.HashMap<>();
    params.put("hardDelete", "true");
    SdkClients.adminClient().classifications().delete(id, params);
  }

  @Override
  protected String getEntityType() {
    return "classification";
  }

  @Override
  protected void validateCreatedEntity(Classification entity, CreateClassification createRequest) {
    assertEquals(createRequest.getName(), entity.getName());

    if (createRequest.getDescription() != null) {
      assertEquals(createRequest.getDescription(), entity.getDescription());
    }

    assertTrue(
        entity.getFullyQualifiedName().contains(entity.getName()),
        "FQN should contain classification name");
  }

  @Override
  protected ListResponse<Classification> listEntities(ListParams params) {
    return SdkClients.adminClient().classifications().list(params);
  }

  @Override
  protected Classification getEntityWithFields(String id, String fields) {
    return SdkClients.adminClient().classifications().get(id, fields);
  }

  @Override
  protected Classification getEntityByNameWithFields(String fqn, String fields) {
    return SdkClients.adminClient().classifications().getByName(fqn, fields);
  }

  @Override
  protected Classification getEntityIncludeDeleted(String id) {
    return SdkClients.adminClient().classifications().get(id, null, "deleted");
  }

  @Override
  protected EntityHistory getVersionHistory(UUID id) {
    return SdkClients.adminClient().classifications().getVersionList(id);
  }

  @Override
  protected Classification getVersion(UUID id, Double version) {
    return SdkClients.adminClient().classifications().getVersion(id.toString(), version);
  }

  // ===================================================================
  // CLASSIFICATION-SPECIFIC TESTS
  // ===================================================================

  @Test
  void post_classificationWithMutuallyExclusive_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateClassification request = new CreateClassification();
    request.setName(ns.prefix("classification_mutex"));
    request.setDescription("Mutually exclusive classification");
    request.setMutuallyExclusive(true);

    Classification classification = createEntity(request);
    assertNotNull(classification);
    assertTrue(classification.getMutuallyExclusive());
  }

  @Test
  void post_classificationWithProvider_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateClassification request = new CreateClassification();
    request.setName(ns.prefix("classification_provider"));
    request.setDescription("Classification with provider");

    Classification classification = createEntity(request);
    assertNotNull(classification);
  }

  @Test
  void put_classificationDescription_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateClassification request = new CreateClassification();
    request.setName(ns.prefix("classification_update_desc"));
    request.setDescription("Initial description");

    Classification classification = createEntity(request);
    assertEquals("Initial description", classification.getDescription());

    // Update description
    classification.setDescription("Updated description");
    Classification updated = patchEntity(classification.getId().toString(), classification);
    assertEquals("Updated description", updated.getDescription());
  }

  @Test
  void patch_classificationMutuallyExclusive_200_OK(TestNamespace ns) {
    Classification classification =
        createEntity(
            new CreateClassification()
                .withName(ns.prefix("classification_mutex_toggle"))
                .withDescription("Classification whose exclusivity is switched"));
    Tag tagA = createTag(classification, "a");
    Tag tagB = createTag(classification, "b");
    TableResourceIT tableResourceIT = new TableResourceIT();

    classification.setMutuallyExclusive(true);
    Classification exclusive = patchEntity(classification.getId().toString(), classification);
    assertTrue(exclusive.getMutuallyExclusive());
    assertTrue(exclusive.getVersion() > classification.getVersion());
    assertEquals(
        "mutuallyExclusive", exclusive.getChangeDescription().getFieldsUpdated().get(0).getName());
    InvalidRequestException bothTags =
        assertThrows(
            InvalidRequestException.class,
            () -> createTable(tableResourceIT, ns, "both_exclusive", tagA, tagB));
    assertTrue(bothTags.getMessage().contains("mutually exclusive"), bothTags.getMessage());

    exclusive.setMutuallyExclusive(false);
    Classification categorizing = patchEntity(exclusive.getId().toString(), exclusive);
    assertFalse(categorizing.getMutuallyExclusive());
    assertNotNull(createTable(tableResourceIT, ns, "both_categorizing", tagA, tagB));
  }

  @Test
  void put_classificationMutuallyExclusive_keepsStoredValue(TestNamespace ns) {
    Classification classification =
        createEntity(
            new CreateClassification()
                .withName(ns.prefix("classification_mutex_put"))
                .withDescription("Exclusive classification")
                .withMutuallyExclusive(true));

    // The body's mutuallyExclusive defaults to false, as it does for a client that leaves it out.
    CreateClassification putBody =
        new CreateClassification()
            .withName(classification.getName())
            .withDescription("Re-sent by PUT");
    Classification updated =
        SdkClients.adminClient()
            .getHttpClient()
            .execute(HttpMethod.PUT, "/v1/classifications", putBody, Classification.class);

    assertEquals("Re-sent by PUT", updated.getDescription());
    assertTrue(updated.getMutuallyExclusive(), "PUT must not switch mutual exclusivity off");
    assertTrue(getEntity(classification.getId().toString()).getMutuallyExclusive());
  }

  @Test
  void patch_classificationMutuallyExclusive_withConflictingAsset_400(TestNamespace ns)
      throws Exception {
    Classification classification =
        createEntity(
            new CreateClassification()
                .withName(ns.prefix("classification_mutex_conflict"))
                .withDescription("Classification with an asset carrying two of its tags"));
    String id = classification.getId().toString();
    Tag tagA = createTag(classification, "a");
    Tag tagB = createTag(classification, "b");
    Tag childOfA =
        SdkClients.adminClient()
            .tags()
            .create(
                new CreateTag()
                    .withName("a_child")
                    .withClassification(classification.getFullyQualifiedName())
                    .withParent(tagA.getFullyQualifiedName())
                    .withDescription("A nested tag, governed by its parent tag"));
    TableResourceIT tableResourceIT = new TableResourceIT();
    createTable(tableResourceIT, ns, "nested", tagA, childOfA);
    Table conflicting = createTable(tableResourceIT, ns, "conflict", tagA, tagB);

    classification.setMutuallyExclusive(true);
    InvalidRequestException error =
        assertThrows(InvalidRequestException.class, () -> patchEntity(id, classification));
    assertTrue(error.getMessage().contains("more than one of its tags: 1."), error.getMessage());
    assertFalse(getEntity(id).getMutuallyExclusive());

    // Once the extra tag is gone the switch goes through; the nested tag never conflicted.
    JsonNode keepOnlyTagA =
        JsonUtils.valueToTree(
            List.of(Map.of("op", "replace", "path", "/tags", "value", List.of(label(tagA)))));
    SdkClients.adminClient()
        .getHttpClient()
        .execute(HttpMethod.PATCH, "/v1/tables/" + conflicting.getId(), keepOnlyTagA, Table.class);
    assertTrue(patchEntity(id, classification).getMutuallyExclusive());
  }

  @Test
  void patch_classificationMutuallyExclusive_glossaryTermConflict_400(TestNamespace ns) {
    Classification classification =
        createEntity(
            new CreateClassification()
                .withName(ns.prefix("classification_mutex_term"))
                .withDescription("Classification whose tag a glossary term implies"));
    Tag tagA = createTag(classification, "a");
    Tag tagB = createTag(classification, "b");
    Glossary glossary =
        SdkClients.adminClient()
            .glossaries()
            .create(
                new CreateGlossary()
                    .withName(ns.shortPrefix("clf_mx_glossary"))
                    .withDescription("Glossary whose term implies a tag"));
    GlossaryTerm term =
        SdkClients.adminClient()
            .glossaryTerms()
            .create(
                new CreateGlossaryTerm()
                    .withName("term")
                    .withGlossary(glossary.getFullyQualifiedName())
                    .withDescription("Term that implies tag a")
                    .withTags(List.of(label(tagA))));
    TableResourceIT tableResourceIT = new TableResourceIT();
    tableResourceIT.createEntity(
        tableResourceIT
            .createRequest(ns.shortPrefix("clf_mx_term"), ns)
            .withTags(
                List.of(
                    label(tagB),
                    new TagLabel()
                        .withTagFQN(term.getFullyQualifiedName())
                        .withSource(TagLabel.TagSource.GLOSSARY))));

    classification.setMutuallyExclusive(true);
    InvalidRequestException error =
        assertThrows(
            InvalidRequestException.class,
            () -> patchEntity(classification.getId().toString(), classification));
    assertTrue(error.getMessage().contains("more than one of its tags: 1."), error.getMessage());
  }

  @Test
  void patch_classificationDescription_afterSwitchingExclusivityOff_200(TestNamespace ns) {
    Classification classification =
        createEntity(
            new CreateClassification()
                .withName(ns.prefix("classification_mutex_session"))
                .withDescription("Exclusive classification switched off in a session")
                .withMutuallyExclusive(true));
    String id = classification.getId().toString();
    Tag tagA = createTag(classification, "a");
    Tag tagB = createTag(classification, "b");

    classification.setMutuallyExclusive(false);
    Classification categorizing = patchEntity(id, classification);
    createTable(new TableResourceIT(), ns, "session", tagA, tagB);

    // Consolidation reverts this edit to the exclusive first version before replaying it; that
    // internal pass must not be read as switching exclusivity on.
    categorizing.setDescription("Edited in the same session");
    Classification edited = patchEntity(id, categorizing);
    assertEquals("Edited in the same session", edited.getDescription());
    assertFalse(edited.getMutuallyExclusive());
  }

  @Test
  void patch_systemClassificationMutuallyExclusive_400() {
    Classification tier = SdkClients.adminClient().classifications().getByName("Tier");
    assertTrue(tier.getMutuallyExclusive());

    tier.setMutuallyExclusive(false);
    InvalidRequestException error =
        assertThrows(
            InvalidRequestException.class, () -> patchEntity(tier.getId().toString(), tier));
    assertTrue(error.getMessage().contains("can not be modified"), error.getMessage());
    assertTrue(getEntity(tier.getId().toString()).getMutuallyExclusive());
  }

  private static Tag createTag(Classification classification, String name) {
    return SdkClients.adminClient()
        .tags()
        .create(
            new CreateTag()
                .withName(name)
                .withClassification(classification.getFullyQualifiedName())
                .withDescription("Tag " + name));
  }

  private static TagLabel label(Tag tag) {
    return new TagLabel().withTagFQN(tag.getFullyQualifiedName());
  }

  private static Table createTable(
      TableResourceIT tableResourceIT, TestNamespace ns, String suffix, Tag... tags) {
    return tableResourceIT.createEntity(
        tableResourceIT
            .createRequest(ns.shortPrefix("clf_mx_" + suffix), ns)
            .withTags(Arrays.stream(tags).map(ClassificationResourceIT::label).toList()));
  }

  @Test
  void test_classificationNameUniqueness(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    // Create first classification
    String name = ns.prefix("unique_classification");
    CreateClassification request1 = new CreateClassification();
    request1.setName(name);
    request1.setDescription("First classification");

    Classification classification1 = createEntity(request1);
    assertNotNull(classification1);

    // Attempt to create duplicate
    CreateClassification request2 = new CreateClassification();
    request2.setName(name);
    request2.setDescription("Duplicate classification");

    assertThrows(
        Exception.class,
        () -> createEntity(request2),
        "Creating duplicate classification should fail");
  }

  @Test
  void put_classificationInvalidRequest_400(TestNamespace ns) {
    // Classification with missing description
    CreateClassification createWithoutDesc = new CreateClassification();
    createWithoutDesc.setName(ns.prefix("invalid_no_desc"));

    assertThrows(
        InvalidRequestException.class,
        () -> createEntity(createWithoutDesc),
        "Creating classification without description should fail");

    // Classification with name too long
    String longName = "a".repeat(300);
    CreateClassification createWithLongName = new CreateClassification();
    createWithLongName.setName(longName);
    createWithLongName.setDescription("description");

    assertThrows(
        InvalidRequestException.class,
        () -> createEntity(createWithLongName),
        "Creating classification with long name should fail");
  }

  @Test
  void delete_systemClassification(TestNamespace ns) {
    // Get system classification "Tier"
    Classification tier = SdkClients.adminClient().classifications().getByName("Tier");
    assertNotNull(tier);
    assertEquals(ProviderType.SYSTEM, tier.getProvider());

    // Attempt to delete system classification should fail
    String tierId = tier.getId().toString();
    assertThrows(
        InvalidRequestException.class,
        () -> deleteEntity(tierId),
        "Deleting system classification should fail");
  }

  @Test
  void patch_systemClassificationProvider_rejected(TestNamespace ns) throws Exception {
    // #29974: flipping a system classification's provider to user via PATCH must be rejected -
    // otherwise it loses its delete protection and system metadata can be removed, leaving the
    // instance in a partially-deleted inconsistent state.
    Classification tier = SdkClients.adminClient().classifications().getByName("Tier");
    assertEquals(ProviderType.SYSTEM, tier.getProvider());

    JsonNode providerToUser =
        new ObjectMapper()
            .readTree("[{\"op\":\"replace\",\"path\":\"/provider\",\"value\":\"user\"}]");
    assertThrows(
        InvalidRequestException.class,
        () ->
            SdkClients.adminClient()
                .getHttpClient()
                .execute(
                    HttpMethod.PATCH,
                    "/v1/classifications/" + tier.getId(),
                    providerToUser,
                    Classification.class),
        "Changing the provider of a system classification should be rejected");

    Classification reloaded = SdkClients.adminClient().classifications().getByName("Tier");
    assertEquals(
        ProviderType.SYSTEM, reloaded.getProvider(), "System provider must remain unchanged");
  }

  @Test
  void put_systemClassificationProvider_preserved(TestNamespace ns) throws Exception {
    // A PUT carrying a user provider must not downgrade a system classification - the system
    // provider is preserved silently instead of stored as user.
    Classification tier = SdkClients.adminClient().classifications().getByName("Tier");
    assertEquals(ProviderType.SYSTEM, tier.getProvider());

    CreateClassification putBody =
        new CreateClassification()
            .withName(tier.getName())
            .withDescription(tier.getDescription())
            .withMutuallyExclusive(tier.getMutuallyExclusive())
            .withProvider(ProviderType.USER);
    Classification updated =
        SdkClients.adminClient()
            .getHttpClient()
            .execute(HttpMethod.PUT, "/v1/classifications", putBody, Classification.class);
    assertEquals(
        ProviderType.SYSTEM, updated.getProvider(), "PUT must not downgrade the system provider");

    // Reload to confirm the system provider was persisted, not just reflected in the response.
    Classification reloaded = SdkClients.adminClient().classifications().getByName("Tier");
    assertEquals(
        ProviderType.SYSTEM, reloaded.getProvider(), "System provider must remain persisted");
  }

  @Test
  void test_classificationOwnerPermissions(TestNamespace ns) {
    // Create classification without owners
    CreateClassification request = new CreateClassification();
    request.setName(ns.prefix("classification_owner_test"));
    request.setDescription("Classification for testing owner permissions");

    Classification classification = createEntity(request);
    assertNotNull(classification);
    assertTrue(
        classification.getOwners() == null || classification.getOwners().isEmpty(),
        "Classification should have no owners initially");

    // Update classification owners as admin using PATCH
    classification.setOwners(List.of(testUser1Ref()));
    Classification updated = patchEntity(classification.getId().toString(), classification);
    assertEquals(1, updated.getOwners().size(), "Classification should have one owner");
    assertEquals(testUser1().getId(), updated.getOwners().get(0).getId(), "Owner should be USER1");

    // Attempt to update owners as USER2 (should fail with forbidden)
    Classification fetchedClassification = getEntity(classification.getId().toString());
    fetchedClassification.setOwners(List.of(testUser2Ref()));

    String classificationId = fetchedClassification.getId().toString();
    assertThrows(
        Exception.class,
        () ->
            SdkClients.user2Client()
                .classifications()
                .update(classificationId, fetchedClassification),
        "USER2 should not be able to update owners");

    // Verify the above change did not modify owners
    Classification retrievedClassification =
        getEntityWithFields(classification.getId().toString(), "owners");
    assertEquals(
        1,
        retrievedClassification.getOwners().size(),
        "Classification should still have one owner");
    assertEquals(
        testUser1().getId(),
        retrievedClassification.getOwners().get(0).getId(),
        "Owner should still be USER1");
  }

  @Test
  void testClassificationTermCount(TestNamespace ns) {
    // Create a new classification
    CreateClassification createClassification = new CreateClassification();
    createClassification.setName(ns.prefix("classification_termcount"));
    createClassification.setDescription("Classification for testing term count");

    Classification classification = createEntity(createClassification);

    // Initially, termCount should be 0 when requested with termCount field
    Classification withTermCount =
        getEntityWithFields(classification.getId().toString(), "termCount");
    assertEquals(0, withTermCount.getTermCount(), "New classification should have 0 tags");

    // Create tags under this classification
    for (int i = 1; i <= 3; i++) {
      CreateTag createTag = new CreateTag();
      createTag.setName(ns.prefix("tag" + i));
      createTag.setDescription("Test tag " + i);
      createTag.setClassification(classification.getFullyQualifiedName());
      SdkClients.adminClient().tags().create(createTag);
    }

    // Now check termCount again
    withTermCount = getEntityWithFields(classification.getId().toString(), "termCount");
    assertEquals(3, withTermCount.getTermCount(), "Classification should have 3 tags");
  }

  /**
   * The Classifications page lists every classification with its term count: the seeded system
   * classifications come with their tags counted (Tier's five tiers, PII's three tags).
   */
  @Test
  void list_withTermCount_countsTheSeededSystemTags() {
    List<Classification> classifications =
        listEntities(new ListParams().setFields("termCount").setLimit(1000)).getData();

    assertTrue(termCountOf(classifications, "Tier") >= 5, "Tier lists its seeded tiers");
    assertTrue(termCountOf(classifications, "PII") >= 3, "PII lists its seeded tags");
  }

  private static int termCountOf(List<Classification> classifications, String name) {
    return classifications.stream()
        .filter(c -> name.equals(c.getName()))
        .findFirst()
        .map(Classification::getTermCount)
        .orElseThrow(() -> new AssertionError(name + " is not listed"));
  }

  @Test
  void test_entityStatusUpdateAndPatch(TestNamespace ns) {
    // Create a classification
    CreateClassification createClassification = new CreateClassification();
    createClassification.setName(ns.prefix("classification_status"));
    createClassification.setDescription("Classification for testing entity status");

    Classification classification = createEntity(createClassification);

    // Verify the classification is created with UNPROCESSED status
    assertEquals(
        EntityStatus.UNPROCESSED,
        classification.getEntityStatus(),
        "Classification should be created with UNPROCESSED status");

    // Update the entityStatus using PATCH operation
    classification.setEntityStatus(EntityStatus.IN_REVIEW);
    Classification updatedClassification =
        patchEntity(classification.getId().toString(), classification);

    // Verify the entityStatus was updated correctly
    assertEquals(
        EntityStatus.IN_REVIEW,
        updatedClassification.getEntityStatus(),
        "Classification should be updated to IN_REVIEW status");

    // Get the classification again to confirm the status is persisted
    Classification retrievedClassification = getEntity(updatedClassification.getId().toString());
    assertEquals(
        EntityStatus.IN_REVIEW,
        retrievedClassification.getEntityStatus(),
        "Retrieved classification should maintain IN_REVIEW status");
  }

  @Test
  void test_autoClassificationConfig_CRUD(TestNamespace ns) {
    // Create a classification without auto-classification config
    CreateClassification createClassification = new CreateClassification();
    createClassification.setName(ns.prefix("classification_autoconfig"));
    createClassification.setDescription("Classification for testing auto-classification config");

    Classification classification = createEntity(createClassification);

    // Verify no auto-classification config initially
    assertNull(
        classification.getAutoClassificationConfig(),
        "Classification should not have auto-classification config initially");

    // Add auto-classification config using PATCH
    org.openmetadata.schema.entity.classification.AutoClassificationConfig config =
        new org.openmetadata.schema.entity.classification.AutoClassificationConfig()
            .withEnabled(true)
            .withConflictResolution(
                org.openmetadata.schema.entity.classification.AutoClassificationConfig
                    .ConflictResolution.HIGHEST_CONFIDENCE)
            .withMinimumConfidence(0.7)
            .withRequireExplicitMatch(true);
    classification.setAutoClassificationConfig(config);

    Classification updatedClassification =
        patchEntity(classification.getId().toString(), classification);

    // Verify config was added
    assertNotNull(updatedClassification.getAutoClassificationConfig());
    assertTrue(updatedClassification.getAutoClassificationConfig().getEnabled());
    assertEquals(0.7, updatedClassification.getAutoClassificationConfig().getMinimumConfidence());

    // Update the config
    config.setMinimumConfidence(0.8);
    config.setConflictResolution(
        org.openmetadata.schema.entity.classification.AutoClassificationConfig.ConflictResolution
            .HIGHEST_PRIORITY);
    updatedClassification.setAutoClassificationConfig(config);

    Classification finalClassification =
        patchEntity(updatedClassification.getId().toString(), updatedClassification);

    // Verify updates
    assertEquals(0.8, finalClassification.getAutoClassificationConfig().getMinimumConfidence());
    assertEquals(
        org.openmetadata.schema.entity.classification.AutoClassificationConfig.ConflictResolution
            .HIGHEST_PRIORITY,
        finalClassification.getAutoClassificationConfig().getConflictResolution());

    // Read with autoClassificationConfig field
    Classification retrievedClassification =
        getEntityWithFields(finalClassification.getId().toString(), "autoClassificationConfig");
    assertNotNull(retrievedClassification.getAutoClassificationConfig());
    assertTrue(retrievedClassification.getAutoClassificationConfig().getEnabled());
  }

  @Test
  void test_createClassificationWithAutoConfig(TestNamespace ns) {
    // Create classification with auto-classification config upfront
    CreateClassification createClassification = new CreateClassification();
    createClassification.setName(ns.prefix("classification_with_autoconfig"));
    createClassification.setDescription("Classification created with auto-classification config");

    AutoClassificationConfig config =
        new AutoClassificationConfig()
            .withEnabled(true)
            .withConflictResolution(AutoClassificationConfig.ConflictResolution.MOST_SPECIFIC)
            .withMinimumConfidence(0.65)
            .withRequireExplicitMatch(false);
    createClassification.setAutoClassificationConfig(config);
    createClassification.setMutuallyExclusive(true);

    Classification classification = createEntity(createClassification);

    // Verify config was created
    assertNotNull(classification.getAutoClassificationConfig());
    assertTrue(classification.getAutoClassificationConfig().getEnabled());
    assertEquals(0.65, classification.getAutoClassificationConfig().getMinimumConfidence());
    assertEquals(
        org.openmetadata.schema.entity.classification.AutoClassificationConfig.ConflictResolution
            .MOST_SPECIFIC,
        classification.getAutoClassificationConfig().getConflictResolution());
    assertFalse(classification.getAutoClassificationConfig().getRequireExplicitMatch());
    assertTrue(classification.getMutuallyExclusive());
  }

  @Test
  void test_putPreservesAutoClassificationConfig_ingestionScenario(TestNamespace ns) {
    // A metadata connector re-creates a source classification with a bare PUT
    // (name + description only, no autoClassificationConfig). This must NOT wipe
    // an existing config - the regression that disabled auto-classification for
    // PII/PersonalData after every metadata ingestion.
    CreateClassification createClassification = new CreateClassification();
    createClassification.setName(ns.prefix("classification_put_preserve"));
    createClassification.setDescription("Classification with auto-classification enabled");
    createClassification.setAutoClassificationConfig(
        new AutoClassificationConfig().withEnabled(true).withMinimumConfidence(0.6));

    Classification classification = createEntity(createClassification);
    assertNotNull(classification.getAutoClassificationConfig());
    assertTrue(classification.getAutoClassificationConfig().getEnabled());

    // Simulate the ingestion sink's create_or_update: PUT /v1/classifications with a
    // CreateClassification carrying only name + description (no autoClassificationConfig).
    CreateClassification bareUpsert =
        new CreateClassification()
            .withName(classification.getName())
            .withDescription("Updated by metadata ingestion");
    SdkClients.adminClient()
        .getHttpClient()
        .execute(HttpMethod.PUT, "/v1/classifications", bareUpsert, Classification.class);

    // The config must survive the bare PUT
    Classification afterIngestion =
        getEntityWithFields(classification.getId().toString(), "autoClassificationConfig");
    assertNotNull(
        afterIngestion.getAutoClassificationConfig(),
        "Bare PUT from ingestion must not delete autoClassificationConfig");
    assertTrue(afterIngestion.getAutoClassificationConfig().getEnabled());

    // An explicit PATCH clearing the config must still delete it
    afterIngestion.setAutoClassificationConfig(null);
    patchEntity(afterIngestion.getId().toString(), afterIngestion);
    Classification afterPatch =
        getEntityWithFields(classification.getId().toString(), "autoClassificationConfig");
    assertNull(
        afterPatch.getAutoClassificationConfig(),
        "Explicit PATCH clearing the config must still delete it");
  }

  @Test
  void test_deleteAutoClassificationConfig(TestNamespace ns) {
    // Create classification with auto-classification config
    CreateClassification createClassification = new CreateClassification();
    createClassification.setName(ns.prefix("classification_delete_autoconfig"));
    createClassification.setDescription("Classification for testing auto-config deletion");

    AutoClassificationConfig config =
        new AutoClassificationConfig().withEnabled(true).withMinimumConfidence(0.6);
    createClassification.setAutoClassificationConfig(config);

    Classification classification = createEntity(createClassification);
    assertNotNull(classification.getAutoClassificationConfig());

    // Remove auto-classification config using PATCH
    classification.setAutoClassificationConfig(null);
    Classification updatedClassification =
        patchEntity(classification.getId().toString(), classification);

    // Verify config was removed
    assertNull(updatedClassification.getAutoClassificationConfig());

    // Verify it's still null when retrieved
    Classification retrievedClassification =
        getEntityWithFields(updatedClassification.getId().toString(), "autoClassificationConfig");
    assertNull(retrievedClassification.getAutoClassificationConfig());
  }

  // ===================================================================
  // RENAME CONSOLIDATION TESTS
  // These tests verify that child entities (tags) are preserved when a
  // classification is renamed and then other fields are updated within
  // the same session (which triggers change consolidation).
  // ===================================================================

  /**
   * Test that tags are preserved when a classification is renamed and then the description is
   * updated. This tests the consolidation logic to ensure it doesn't revert to a previous version
   * with the old FQN.
   */
  @Test
  void test_renameAndUpdateDescriptionPreservesTags(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    // Create a classification
    CreateClassification createClassification = new CreateClassification();
    createClassification.setName(ns.prefix("classification_rename_consolidate"));
    createClassification.setDescription("Initial description");
    Classification classification = createEntity(createClassification);

    // Add a tag under this classification
    CreateTag createTag = new CreateTag();
    createTag.setName(ns.prefix("tag_for_rename"));
    createTag.setDescription("Test tag");
    createTag.setClassification(classification.getFullyQualifiedName());
    org.openmetadata.schema.entity.classification.Tag tag = client.tags().create(createTag);

    // Verify termCount before rename
    Classification beforeRename =
        getEntityWithFields(classification.getId().toString(), "termCount");
    assertEquals(1, beforeRename.getTermCount(), "Should have 1 tag before rename");

    // Rename the classification
    String newName = "renamed-" + classification.getName();
    classification.setName(newName);
    Classification renamed = patchEntity(classification.getId().toString(), classification);
    assertEquals(newName, renamed.getName());

    // Verify tags after rename
    Classification afterRename = getEntityWithFields(renamed.getId().toString(), "termCount");
    assertEquals(1, afterRename.getTermCount(), "Should have 1 tag after rename");

    // Update description (triggers consolidation logic)
    renamed.setDescription("Updated description after rename");
    Classification afterDescUpdate = patchEntity(renamed.getId().toString(), renamed);
    assertEquals("Updated description after rename", afterDescUpdate.getDescription());

    // Verify tags are preserved after consolidation
    Classification afterConsolidation =
        getEntityWithFields(afterDescUpdate.getId().toString(), "termCount");
    assertEquals(
        1,
        afterConsolidation.getTermCount(),
        "CRITICAL: Tags should be preserved after rename + description update consolidation");

    // Verify the tag's classification reference has the updated FQN
    org.openmetadata.schema.entity.classification.Tag updatedTag =
        client.tags().get(tag.getId().toString(), "classification");
    assertEquals(
        afterDescUpdate.getFullyQualifiedName(),
        updatedTag.getClassification().getFullyQualifiedName(),
        "Tag's classification reference should have updated FQN after consolidation");
  }

  /**
   * Test multiple renames followed by updates within the same session. This is a more complex
   * scenario that tests the robustness of the consolidation fix.
   */
  @Test
  void test_multipleRenamesWithUpdatesPreservesTags(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateClassification createClassification = new CreateClassification();
    createClassification.setName(ns.prefix("classification_multi_rename"));
    createClassification.setDescription("Initial description");
    Classification classification = createEntity(createClassification);

    // Add a tag
    CreateTag createTag = new CreateTag();
    createTag.setName(ns.prefix("tag_multi_rename"));
    createTag.setDescription("Test tag");
    createTag.setClassification(classification.getFullyQualifiedName());
    org.openmetadata.schema.entity.classification.Tag tag = client.tags().create(createTag);

    Classification fetched = getEntityWithFields(classification.getId().toString(), "termCount");
    assertEquals(1, fetched.getTermCount());

    String[] names = {"renamed-first", "renamed-second", "renamed-third"};

    for (int i = 0; i < names.length; i++) {
      String newName = names[i] + "-" + UUID.randomUUID().toString().substring(0, 8);

      classification.setName(newName);
      classification = patchEntity(classification.getId().toString(), classification);
      assertEquals(newName, classification.getName());

      fetched = getEntityWithFields(classification.getId().toString(), "termCount");
      assertEquals(1, fetched.getTermCount(), "Tags should be preserved after rename " + (i + 1));

      classification.setDescription("Description after rename " + (i + 1));
      classification = patchEntity(classification.getId().toString(), classification);

      fetched = getEntityWithFields(classification.getId().toString(), "termCount");
      assertEquals(
          1,
          fetched.getTermCount(),
          "Tags should be preserved after rename + update iteration " + (i + 1));
    }

    // Verify the tag's classification reference has the final updated FQN
    org.openmetadata.schema.entity.classification.Tag updatedTag =
        client.tags().get(tag.getId().toString(), "classification");
    assertEquals(
        classification.getFullyQualifiedName(),
        updatedTag.getClassification().getFullyQualifiedName(),
        "Tag's classification reference should have final updated FQN");
  }

  @Test
  void test_classificationRename_tagActivityFeedsPreserved(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateClassification classificationRequest = createMinimalRequest(ns);
    Classification classification = createEntity(classificationRequest);
    String originalFqn = classification.getFullyQualifiedName();

    org.openmetadata.schema.api.classification.CreateTag tagRequest =
        new org.openmetadata.schema.api.classification.CreateTag();
    tagRequest.setName(ns.prefix("tag_feeds_test"));
    tagRequest.setClassification(classification.getFullyQualifiedName());
    tagRequest.setDescription("Tag for activity feed test");

    org.openmetadata.schema.entity.classification.Tag tag = client.tags().create(tagRequest);
    String originalTagFqn = tag.getFullyQualifiedName();

    String newName = ns.prefix("classification_renamed");
    classification.setName(newName);
    Classification renamedClassification =
        patchEntity(classification.getId().toString(), classification);

    assertNotEquals(originalFqn, renamedClassification.getFullyQualifiedName());
    assertEquals(newName, renamedClassification.getName());

    Awaitility.await("Wait for tag FQN to be updated after classification rename")
        .atMost(Duration.ofSeconds(30))
        .pollDelay(Duration.ofMillis(500))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              org.openmetadata.schema.entity.classification.Tag fetched =
                  client.tags().get(tag.getId().toString());
              assertNotEquals(originalTagFqn, fetched.getFullyQualifiedName());
              assertTrue(fetched.getFullyQualifiedName().startsWith(newName));
            });
  }

  @Test
  void test_classificationRename_tagAssetsPreservedInSearch(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateClassification classificationRequest = new CreateClassification();
    classificationRequest.setName(ns.prefix("cls"));
    classificationRequest.setDescription("Test classification");
    Classification classification = createEntity(classificationRequest);

    org.openmetadata.schema.api.classification.CreateTag tagRequest =
        new org.openmetadata.schema.api.classification.CreateTag();
    tagRequest.setName(ns.prefix("tag1"));
    tagRequest.setClassification(classification.getFullyQualifiedName());
    tagRequest.setDescription("Tag for asset search test");

    org.openmetadata.schema.entity.classification.Tag tag = client.tags().create(tagRequest);
    String originalTagFqn = tag.getFullyQualifiedName();

    TableResourceIT tableResourceIT = new TableResourceIT();
    CreateTable createTableRequest =
        tableResourceIT.createRequest(ns.prefix("tbl1"), ns).withTags(null);
    Table table = tableResourceIT.createEntity(createTableRequest);

    List<TagLabel> tagsToAdd = List.of(new TagLabel().withTagFQN(originalTagFqn));
    table.setTags(tagsToAdd);
    table = tableResourceIT.patchEntity(table.getId().toString(), table);
    assertNotNull(table.getTags());
    assertEquals(1, table.getTags().size());

    String newName = ns.prefix("cls_renamed");
    classification.setName(newName);
    Classification renamedClassification =
        patchEntity(classification.getId().toString(), classification);

    Awaitility.await("Wait for tag FQN to be updated after classification rename")
        .atMost(Duration.ofSeconds(30))
        .pollDelay(Duration.ofMillis(500))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .until(
            () -> {
              org.openmetadata.schema.entity.classification.Tag fetched =
                  client.tags().get(tag.getId().toString());
              return fetched.getFullyQualifiedName().startsWith(newName);
            });

    org.openmetadata.schema.entity.classification.Tag fetchedTag =
        client.tags().get(tag.getId().toString());
    assertTrue(fetchedTag.getFullyQualifiedName().startsWith(newName));
    String newTagFqn = fetchedTag.getFullyQualifiedName();

    // Apply the renamed tag to a new entity - this verifies tag_search_index is updated correctly.
    // If tag's classification reference in search index is not updated, this would fail with
    // "tag does not exist" error because tag lookup queries tag_search_index.
    CreateTable createTableRequest2 =
        tableResourceIT.createRequest(ns.prefix("tbl2"), ns).withTags(null);
    Table table2 = tableResourceIT.createEntity(createTableRequest2);

    List<TagLabel> tagsToAddAfterRename = List.of(new TagLabel().withTagFQN(newTagFqn));
    table2.setTags(tagsToAddAfterRename);
    table2 = tableResourceIT.patchEntity(table2.getId().toString(), table2);
    assertNotNull(table2.getTags());
    assertEquals(1, table2.getTags().size());
    assertEquals(newTagFqn, table2.getTags().get(0).getTagFQN());

    Classification fetchedClassification = getEntity(renamedClassification.getId().toString());
    assertEquals(newName, fetchedClassification.getName());
  }

  @Test
  void test_classificationRename_multipleTagsUpdated(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateClassification classificationRequest = createMinimalRequest(ns);
    Classification classification = createEntity(classificationRequest);
    String originalFqn = classification.getFullyQualifiedName();

    org.openmetadata.schema.api.classification.CreateTag tag1Request =
        new org.openmetadata.schema.api.classification.CreateTag();
    tag1Request.setName(ns.prefix("tag1"));
    tag1Request.setClassification(classification.getFullyQualifiedName());
    tag1Request.setDescription("First tag");

    org.openmetadata.schema.api.classification.CreateTag tag2Request =
        new org.openmetadata.schema.api.classification.CreateTag();
    tag2Request.setName(ns.prefix("tag2"));
    tag2Request.setClassification(classification.getFullyQualifiedName());
    tag2Request.setDescription("Second tag");

    org.openmetadata.schema.entity.classification.Tag tag1 = client.tags().create(tag1Request);
    org.openmetadata.schema.entity.classification.Tag tag2 = client.tags().create(tag2Request);

    String newName = ns.prefix("classification_multi_tags");
    classification.setName(newName);
    Classification renamedClassification =
        patchEntity(classification.getId().toString(), classification);

    Awaitility.await("Wait for both tag FQNs to be updated after classification rename")
        .atMost(Duration.ofSeconds(30))
        .pollDelay(Duration.ofMillis(500))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              org.openmetadata.schema.entity.classification.Tag fetchedTag1 =
                  client.tags().get(tag1.getId().toString());
              org.openmetadata.schema.entity.classification.Tag fetchedTag2 =
                  client.tags().get(tag2.getId().toString());
              assertTrue(fetchedTag1.getFullyQualifiedName().startsWith(newName));
              assertTrue(fetchedTag2.getFullyQualifiedName().startsWith(newName));
            });
  }

  // ===================================================================
  // Issue #28696 (classification analogue): renaming a classification so the new
  // name keeps the old name as a PREFIX must rewrite child tag FQNs on linked
  // assets correctly AND must NOT corrupt a sibling classification that merely
  // shares a textual prefix. Classification asset-tag propagation runs through
  // the shared, now boundary-aware UPDATE_FQN_PREFIX_SCRIPT
  // (propagateToRelatedEntities, gated on the displayName change a UI rename
  // sends). Unlike glossary it is single-pass, so the exact rename was already
  // fine; the sibling assertion is what the boundary fix protects.
  // ===================================================================
  @Test
  void test_renameClassificationPrefixExtension_rewritesChildTagsButNotSibling(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    ObjectMapper mapper = new ObjectMapper();
    TableResourceIT tableResourceIT = new TableResourceIT();

    // Dot-free classification name; sibling shares the prefix WITHOUT a '.' boundary.
    String nameA = "clf_" + ns.shortPrefix();
    Classification a =
        createEntity(
            new CreateClassification()
                .withName(nameA)
                .withDisplayName("Sensitivity")
                .withDescription("Classification renamed via prefix extension (#28696)"));
    Classification sibling =
        createEntity(
            new CreateClassification()
                .withName(nameA + "x")
                .withDescription("Sibling classification sharing the textual prefix"));

    Tag tagA =
        client
            .tags()
            .create(
                new CreateTag()
                    .withName("sensitive")
                    .withClassification(a.getFullyQualifiedName())
                    .withDescription("child tag of the renamed classification"));
    Tag tagSibling =
        client
            .tags()
            .create(
                new CreateTag()
                    .withName("foo")
                    .withClassification(sibling.getFullyQualifiedName())
                    .withDescription("child tag of the sibling classification"));
    String tagAFqn = tagA.getFullyQualifiedName();
    String siblingTagFqn = tagSibling.getFullyQualifiedName();

    Table assetA = createTableWithTag(tableResourceIT, ns, "a", tagAFqn);
    Table assetSibling = createTableWithTag(tableResourceIT, ns, "s", siblingTagFqn);

    awaitTableTag(client, mapper, assetA.getId().toString(), tagAFqn);
    awaitTableTag(client, mapper, assetSibling.getId().toString(), siblingTagFqn);

    a.setName(nameA + " Renamed");
    a.setDisplayName("Sensitivity Renamed");
    Classification renamed = patchEntity(a.getId().toString(), a);
    String newNameA = renamed.getFullyQualifiedName();
    assertNotEquals(nameA, newNameA);
    assertTrue(newNameA.startsWith(nameA), "rename must extend the name as a prefix: " + newNameA);

    // Child tag FQN on the linked asset follows the renamed classification...
    awaitTableTag(client, mapper, assetA.getId().toString(), newNameA + ".sensitive");
    // ...and the prefix-sharing sibling's asset tag is left untouched.
    awaitTableTag(client, mapper, assetSibling.getId().toString(), siblingTagFqn);
  }

  private Table createTableWithTag(
      TableResourceIT tableResourceIT, TestNamespace ns, String suffix, String tagFqn) {
    Table table =
        tableResourceIT.createEntity(
            tableResourceIT.createRequest(ns.shortPrefix("clf_tbl_" + suffix), ns).withTags(null));
    table.setTags(List.of(new TagLabel().withTagFQN(tagFqn)));
    return tableResourceIT.patchEntity(table.getId().toString(), table);
  }

  private void awaitTableTag(
      OpenMetadataClient client, ObjectMapper mapper, String tableId, String expectedTagFqn) {
    Awaitility.await("table search doc carries tag " + expectedTagFqn)
        .atMost(Duration.ofSeconds(60))
        .pollDelay(Duration.ofMillis(500))
        .pollInterval(Duration.ofSeconds(1))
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

  @Test
  void test_exportClassificationCsv_containsAllTags(TestNamespace ns) throws Exception {
    Classification classification = createEntity(createMinimalRequest(ns));

    CreateTag firstTagRequest = new CreateTag();
    firstTagRequest.setName(ns.prefix("exportTagA"));
    firstTagRequest.setDescription("Exportable tag A");
    firstTagRequest.setClassification(classification.getFullyQualifiedName());
    Tag firstTag = SdkClients.adminClient().tags().create(firstTagRequest);

    CreateTag secondTagRequest = new CreateTag();
    secondTagRequest.setName(ns.prefix("exportTagB"));
    secondTagRequest.setDescription("Exportable tag B");
    secondTagRequest.setClassification(classification.getFullyQualifiedName());
    Tag secondTag = SdkClients.adminClient().tags().create(secondTagRequest);

    String csv =
        SdkClients.adminClient()
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/classifications/name/" + classification.getFullyQualifiedName() + "/export",
                null);

    assertNotNull(csv);
    assertTrue(
        csv.contains("parent") && csv.contains("mutuallyExclusive"),
        "Exported CSV must contain the header row");
    assertTrue(csv.contains(firstTag.getName()), "Exported CSV must contain the first tag");
    assertTrue(csv.contains(secondTag.getName()), "Exported CSV must contain the second tag");
  }

  @Test
  void test_importClassificationCsv_createsTags(TestNamespace ns) throws Exception {
    Classification classification = createEntity(createMinimalRequest(ns));

    String tagName = ns.prefix("importedTag");
    String csv =
        "parent,name*,displayName,description,reviewers,owner,tagStatus,color,iconURL,domains,mutuallyExclusive\n"
            + ",%s,Imported Tag,An imported tag,,,,,,,\n".formatted(tagName);

    String importResult =
        SdkClients.adminClient()
            .getHttpClient()
            .executeForString(
                HttpMethod.PUT,
                "/v1/classifications/name/"
                    + classification.getFullyQualifiedName()
                    + "/import?dryRun=false",
                csv);

    assertNotNull(importResult);
    assertTrue(importResult.contains(tagName), "Import result must reference the imported tag");

    Tag importedTag =
        SdkClients.adminClient()
            .tags()
            .getByName(classification.getFullyQualifiedName() + "." + tagName);
    assertNotNull(importedTag, "Imported tag must be created");
    assertEquals("An imported tag", importedTag.getDescription());
  }

  @Test
  void test_importClassificationCsv_renamedRowCreatesNewTag(TestNamespace ns) throws Exception {
    Classification classification = createEntity(createMinimalRequest(ns));
    String header =
        "parent,name*,displayName,description,reviewers,owner,tagStatus,color,iconURL,domains,mutuallyExclusive\n";
    String importPath =
        "/v1/classifications/name/"
            + classification.getFullyQualifiedName()
            + "/import?dryRun=false";

    String originalName = ns.prefix("renameSource");
    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.PUT,
            importPath,
            header + ",%s,Original,First,,,,,,,\n".formatted(originalName));

    // Re-import with a changed name. A different name produces a different FQN,
    // so the row is created as a NEW tag rather than renaming the original one.
    String renamedName = ns.prefix("renameTarget");
    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.PUT,
            importPath,
            header + ",%s,Renamed,First,,,,,,,\n".formatted(renamedName));

    Tag originalTag =
        SdkClients.adminClient()
            .tags()
            .getByName(classification.getFullyQualifiedName() + "." + originalName);
    Tag renamedTag =
        SdkClients.adminClient()
            .tags()
            .getByName(classification.getFullyQualifiedName() + "." + renamedName);

    assertNotNull(originalTag, "Original tag must still exist after the renamed import");
    assertNotNull(renamedTag, "Renamed row must be created as a new tag");
    assertNotEquals(originalTag.getId(), renamedTag.getId());
  }

  @Test
  void test_importClassificationCsv_emptyOptionalFieldsPreserveExisting(TestNamespace ns)
      throws Exception {
    Classification classification = createEntity(createMinimalRequest(ns));
    String header =
        "parent,name*,displayName,description,reviewers,owner,tagStatus,color,iconURL,domains,mutuallyExclusive\n";
    String importPath =
        "/v1/classifications/name/"
            + classification.getFullyQualifiedName()
            + "/import?dryRun=false";
    String tagName = ns.prefix("mutexTag");

    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.PUT,
            importPath,
            header + ",%s,Mutex,desc,,,APPROVED,#123456,,,true\n".formatted(tagName));

    String tagFqn = classification.getFullyQualifiedName() + "." + tagName;
    Tag created = SdkClients.adminClient().tags().getByName(tagFqn);
    assertTrue(created.getMutuallyExclusive(), "Tag should be created as mutuallyExclusive");
    assertEquals(EntityStatus.APPROVED, created.getEntityStatus());
    assertEquals("#123456", created.getStyle().getColor());

    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.PUT,
            importPath,
            header + ",%s,Mutex,updated desc,,,,,,,\n".formatted(tagName));

    Tag updated = SdkClients.adminClient().tags().getByName(tagFqn);
    assertTrue(
        updated.getMutuallyExclusive(),
        "Empty mutuallyExclusive cell must not flip an existing true value to false");
    assertEquals(
        EntityStatus.APPROVED,
        updated.getEntityStatus(),
        "Empty status must preserve the existing value");
    assertEquals(
        "#123456", updated.getStyle().getColor(), "Empty style must preserve the existing value");
    assertEquals("updated desc", updated.getDescription());
  }

  /**
   * An import row is matched from stored JSON, which holds no reviewers, so the import loads them
   * before the reviewer rule decides who may move a tag out of review.
   */
  @Test
  void test_importClassificationCsv_onlyAReviewerApprovesATagInReview(TestNamespace ns) {
    Classification classification = createEntity(createMinimalRequest(ns));
    EntityReference admin =
        SdkClients.adminClient().users().getByName("admin").getEntityReference();
    Tag reviewedByOthers =
        tagInReview(classification, ns.prefix("reviewedByOthers"), testUser1Ref());
    Tag reviewedByAdmin = tagInReview(classification, ns.prefix("reviewedByAdmin"), admin);
    String csv =
        "parent,name*,displayName,description,reviewers,owner,tagStatus,color,iconURL,domains,mutuallyExclusive\n"
            + ",%s,,,,,APPROVED,,,,\n".formatted(reviewedByOthers.getName())
            + ",%s,,,,,APPROVED,,,,\n".formatted(reviewedByAdmin.getName());

    CsvImportResult result =
        JsonUtils.readValue(
            SdkClients.adminClient()
                .getHttpClient()
                .executeForString(
                    HttpMethod.PUT,
                    "/v1/classifications/name/"
                        + classification.getFullyQualifiedName()
                        + "/import?dryRun=false",
                    csv),
            CsvImportResult.class);

    assertEquals(1, result.getNumberOfRowsFailed(), result.getImportResultsCsv());
    assertTrue(
        result.getImportResultsCsv().contains("is not a reviewer"), result.getImportResultsCsv());
    assertEquals(EntityStatus.IN_REVIEW, stageOf(reviewedByOthers));
    assertEquals(EntityStatus.APPROVED, stageOf(reviewedByAdmin));
  }

  private static Tag tagInReview(
      Classification classification, String name, EntityReference reviewer) {
    Tag tag =
        SdkClients.adminClient()
            .tags()
            .create(
                new CreateTag()
                    .withName(name)
                    .withDescription("Tag that only its reviewer approves")
                    .withClassification(classification.getFullyQualifiedName())
                    .withReviewers(List.of(reviewer)));
    tag.setEntityStatus(EntityStatus.IN_REVIEW);
    return SdkClients.adminClient().tags().update(tag.getId().toString(), tag);
  }

  private static EntityStatus stageOf(Tag tag) {
    return SdkClients.adminClient().tags().get(tag.getId().toString()).getEntityStatus();
  }

  @Test
  void test_importClassificationCsv_systemClassificationRejected() {
    String csv =
        "parent,name*,displayName,description,reviewers,owner,tagStatus,color,iconURL,domains,mutuallyExclusive\n"
            + ",SystemImportedTag,System,Should be rejected,,,,,,,\n";

    Exception exception =
        assertThrows(
            Exception.class,
            () ->
                SdkClients.adminClient()
                    .getHttpClient()
                    .executeForString(
                        HttpMethod.PUT, "/v1/classifications/name/Tier/import?dryRun=true", csv));

    assertTrue(
        exception.getMessage().contains("can not be modified"),
        "System classification import must be rejected: " + exception.getMessage());
  }

  @Test
  void test_exportClassificationCsv_systemClassificationRejected() {
    Exception exception =
        assertThrows(
            Exception.class,
            () ->
                SdkClients.adminClient()
                    .getHttpClient()
                    .executeForString(
                        HttpMethod.GET, "/v1/classifications/name/Tier/export", null));

    assertTrue(
        exception.getMessage().contains("can not be modified"),
        "System classification export must be rejected: " + exception.getMessage());
  }

  @Test
  void test_importClassificationCsv_preservesNonCsvTagFields(TestNamespace ns) throws Exception {
    Classification classification = createEntity(createMinimalRequest(ns));
    String tagName = ns.prefix("autoClassTag");
    CreateTag tagRequest = new CreateTag();
    tagRequest.setName(tagName);
    tagRequest.setDescription("Tag with auto-classification");
    tagRequest.setClassification(classification.getFullyQualifiedName());
    tagRequest.setAutoClassificationEnabled(true);
    tagRequest.setAutoClassificationPriority(7);
    SdkClients.adminClient().tags().create(tagRequest);
    String tagFqn = classification.getFullyQualifiedName() + "." + tagName;

    String csv =
        SdkClients.adminClient()
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/classifications/name/" + classification.getFullyQualifiedName() + "/export",
                null);
    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.PUT,
            "/v1/classifications/name/"
                + classification.getFullyQualifiedName()
                + "/import?dryRun=false",
            csv);

    Tag reimported =
        SdkClients.adminClient()
            .getHttpClient()
            .execute(
                HttpMethod.GET,
                "/v1/tags/name/" + tagFqn + "?fields=autoClassificationEnabled",
                null,
                Tag.class);
    assertEquals(
        Boolean.TRUE,
        reimported.getAutoClassificationEnabled(),
        "CSV re-import must preserve autoClassificationEnabled (not in CSV columns)");
    assertEquals(
        7,
        reimported.getAutoClassificationPriority(),
        "CSV re-import must preserve autoClassificationPriority (not in CSV columns)");
  }
}
