package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.it.bootstrap.SharedEntities.*;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLMapper;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.openmetadata.it.bootstrap.SharedEntities;
import org.openmetadata.it.factories.AIRegistryAssetTestFactory;
import org.openmetadata.it.factories.DashboardServiceTestFactory;
import org.openmetadata.it.factories.MessagingServiceTestFactory;
import org.openmetadata.it.util.EntityRulesUtil;
import org.openmetadata.it.util.EntityValidation;
import org.openmetadata.it.util.GovernanceWorkflowActions;
import org.openmetadata.it.util.NamespaceCleanup;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.schema.api.data.CreateDashboard;
import org.openmetadata.schema.api.data.CreateDatabase;
import org.openmetadata.schema.api.data.CreateDatabaseSchema;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.data.CreateTopic;
import org.openmetadata.schema.api.domains.CreateDataProduct;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.domains.CreateDomain.DomainType;
import org.openmetadata.schema.api.domains.DataProductPortsView;
import org.openmetadata.schema.api.services.CreateDatabaseService;
import org.openmetadata.schema.api.tasks.CreateTask;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.data.Dashboard;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.data.Topic;
import org.openmetadata.schema.entity.domains.DataProduct;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.domains.odps.Details;
import org.openmetadata.schema.entity.domains.odps.ODPSDataProduct;
import org.openmetadata.schema.entity.domains.odps.ODPSProduct;
import org.openmetadata.schema.entity.domains.odps.ODPSProductDetails;
import org.openmetadata.schema.entity.services.DashboardService;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.services.MessagingService;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.entity.type.Style;
import org.openmetadata.schema.services.connections.database.MysqlConnection;
import org.openmetadata.schema.services.connections.database.common.basicAuth;
import org.openmetadata.schema.type.ApiStatus;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EntityHistory;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.TaskCategory;
import org.openmetadata.schema.type.TaskEntityStatus;
import org.openmetadata.schema.type.TaskEntityType;
import org.openmetadata.schema.type.api.BulkAssets;
import org.openmetadata.schema.type.api.BulkOperationResult;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.ForbiddenException;
import org.openmetadata.sdk.exceptions.InvalidRequestException;
import org.openmetadata.sdk.models.ListParams;
import org.openmetadata.sdk.models.ListResponse;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;

/**
 * Integration tests for DataProduct entity operations.
 *
 * <p>Extends BaseEntityIT to inherit common entity tests. Adds data product-specific tests for
 * assets, experts, and domain relationships.
 *
 * <p>Migrated from: org.openmetadata.service.resources.domains.DataProductResourceTest
 */
@Execution(ExecutionMode.CONCURRENT)
public class DataProductResourceIT extends BaseEntityIT<DataProduct, CreateDataProduct> {

  private static final TestNamespace CLASS_NAMESPACE = new TestNamespace("DataProductResourceIT");
  private static volatile Domain sharedDomain;

  @BeforeAll
  static void createSharedDomain() {
    final CreateDomain createDomain =
        new CreateDomain()
            .withName(CLASS_NAMESPACE.prefix("shared_domain"))
            .withDescription("Shared test domain for DataProductResourceIT")
            .withDomainType(DomainType.AGGREGATE);
    sharedDomain =
        CLASS_NAMESPACE.trackRoot(
            Entity.DOMAIN, SdkClients.adminClient().domains().create(createDomain));
  }

  @AfterAll
  static void deleteSharedDomain() {
    sharedDomain = null;
    NamespaceCleanup.deleteRoots(CLASS_NAMESPACE.drainTrackedRoots());
  }

  private Domain resolveDomain(final TestNamespace ns) {
    final Domain domain = sharedDomain;
    return domain != null && ns.belongsTo(DataProductResourceIT.class)
        ? domain
        : getOrCreateDomain(ns);
  }

  // DataProduct is itself a data product, so this field doesn't apply to it
  // DataProduct API doesn't expose include parameter for soft delete operations
  {
    supportsDataProducts = false;
    supportsCustomExtension = true;
    supportsPatchDomains = true; // Domain change is now supported with asset migration
    supportsSoftDelete = false;
    supportsListHistoryByTimestamp = true;
  }

  // ===================================================================
  // ABSTRACT METHOD IMPLEMENTATIONS (Required by BaseEntityIT)
  // ===================================================================

  @Override
  protected CreateDataProduct createMinimalRequest(final TestNamespace ns) {
    return new CreateDataProduct()
        .withName(ns.prefix("dataproduct"))
        .withDescription("Test data product created by integration test")
        .withDomains(List.of(resolveDomain(ns).getFullyQualifiedName()));
  }

  @Override
  protected CreateDataProduct createRequest(final String name, final TestNamespace ns) {
    return new CreateDataProduct()
        .withName(name)
        .withDescription("Test data product")
        .withDomains(List.of(resolveDomain(ns).getFullyQualifiedName()));
  }

  @Test
  void post_dataProductWithTheMarketplaceDrawerPayload_201(TestNamespace ns) throws Exception {
    // The exact body the marketplace's add-data-product drawer posts, empty collections included.
    Domain domain = getOrCreateDomain(ns);
    String name = ns.prefix("marketplace_dp");
    Map<String, Object> drawerPayload =
        Map.of(
            "name", name,
            "displayName", name,
            "description", "<p>Marketplace data product</p>",
            "extension", Map.of(),
            "experts", List.of(),
            "owners", List.of(),
            "style", Map.of(),
            "tags", List.of(),
            "domains", List.of(domain.getFullyQualifiedName()));

    HttpResponse<String> response =
        ChangeRequestITSupport.sendAsAdmin(
            "POST", "/v1/dataProducts", "application/json", JsonUtils.pojoToJson(drawerPayload));
    assertEquals(201, response.statusCode());
    DataProduct created = JsonUtils.readValue(response.body(), DataProduct.class);

    assertEquals(name, created.getName());
    assertEquals(
        List.of(domain.getId()),
        SdkClients.adminClient()
            .dataProducts()
            .get(created.getId().toString(), "domains")
            .getDomains()
            .stream()
            .map(EntityReference::getId)
            .toList());
  }

  @Test
  void patch_approvingADataProductClosesItsOpenApprovalTask(TestNamespace ns) {
    Domain domain = getOrCreateDomain(ns);
    DataProduct dataProduct =
        createEntity(
            new CreateDataProduct()
                .withName(ns.prefix("dp_approval_task"))
                .withDescription("Data product with an open approval task")
                .withDomains(List.of(domain.getFullyQualifiedName())));
    // Put in review by someone other than the approver, so the approval is a change of its own
    // rather than one consolidated into the same user's earlier edit
    GovernanceWorkflowActions.moveToStage(
        getEntityType(), dataProduct.getId(), EntityStatus.IN_REVIEW);
    DataProduct inReview = getEntity(dataProduct.getId().toString());
    Task approvalTask =
        SdkClients.adminClient()
            .tasks()
            .create(
                new CreateTask()
                    .withName(ns.prefix("dp_approval"))
                    .withCategory(TaskCategory.Approval)
                    .withType(TaskEntityType.RequestApproval)
                    .withAbout(
                        String.format(
                            "<#E::%s::%s>", getEntityType(), inReview.getFullyQualifiedName())));

    inReview.setEntityStatus(EntityStatus.APPROVED);
    patchEntity(inReview.getId().toString(), inReview);

    Task closed = SdkClients.adminClient().tasks().get(approvalTask.getId().toString());
    assertEquals(TaskEntityStatus.Cancelled, closed.getStatus());
    assertEquals("Approved the data product", closed.getResolution().getComment());
  }

  private Domain getOrCreateDomain(TestNamespace ns) {
    String domainName = ns.prefix("domain");
    Domain domain;
    try {
      domain = SdkClients.adminClient().domains().getByName(domainName);
    } catch (Exception e) {
      CreateDomain createDomain =
          new CreateDomain()
              .withName(domainName)
              .withDescription("Test domain for data products")
              .withDomainType(DomainType.AGGREGATE);
      domain = ns.trackRoot(Entity.DOMAIN, SdkClients.adminClient().domains().create(createDomain));
    }
    return domain;
  }

  @Override
  protected DataProduct createEntity(CreateDataProduct createRequest) {
    return SdkClients.adminClient().dataProducts().create(createRequest);
  }

  @Override
  protected DataProduct getEntity(String id) {
    return SdkClients.adminClient().dataProducts().get(id);
  }

  @Override
  protected DataProduct getEntityByName(String fqn) {
    return SdkClients.adminClient().dataProducts().getByName(fqn);
  }

  @Override
  protected DataProduct patchEntity(String id, DataProduct entity) {
    return SdkClients.adminClient().dataProducts().update(id, entity);
  }

  @Override
  protected void deleteEntity(String id) {
    SdkClients.adminClient().dataProducts().delete(id);
  }

  @Override
  protected void restoreEntity(String id) {
    SdkClients.adminClient().dataProducts().restore(id);
  }

  @Override
  protected void hardDeleteEntity(String id) {
    java.util.Map<String, String> params = new java.util.HashMap<>();
    params.put("hardDelete", "true");
    SdkClients.adminClient().dataProducts().delete(id, params);
  }

  @Override
  protected String getEntityType() {
    return "dataProduct";
  }

  @Override
  protected void validateCreatedEntity(DataProduct entity, CreateDataProduct createRequest) {
    assertEquals(createRequest.getName(), entity.getName());
    assertNotNull(entity.getDomains(), "DataProduct must have a domain");
    assertFalse(entity.getDomains().isEmpty(), "DataProduct must have at least one domain");

    if (createRequest.getDescription() != null) {
      assertEquals(createRequest.getDescription(), entity.getDescription());
    }

    assertTrue(
        entity.getFullyQualifiedName().contains(entity.getName()),
        "FQN should contain data product name");
  }

  @Override
  protected ListResponse<DataProduct> listEntities(ListParams params) {
    return SdkClients.adminClient().dataProducts().list(params);
  }

  @Override
  protected DataProduct getEntityWithFields(String id, String fields) {
    return SdkClients.adminClient().dataProducts().get(id, fields);
  }

  @Override
  protected DataProduct getEntityByNameWithFields(String fqn, String fields) {
    return SdkClients.adminClient().dataProducts().getByName(fqn, fields);
  }

  @Override
  protected DataProduct getEntityIncludeDeleted(String id) {
    return SdkClients.adminClient()
        .dataProducts()
        .get(id, "domains,owners,experts,assets,tags,followers", "deleted");
  }

  @Override
  protected EntityHistory getVersionHistory(UUID id) {
    return SdkClients.adminClient().dataProducts().getVersionList(id);
  }

  @Override
  protected DataProduct getVersion(UUID id, Double version) {
    return SdkClients.adminClient().dataProducts().getVersion(id.toString(), version);
  }

  // ===================================================================
  // DATA PRODUCT-SPECIFIC TESTS
  // ===================================================================

  @Test
  void put_addFollowerForAnotherUser_403(TestNamespace ns) {
    DataProduct dataProduct = createEntity(createMinimalRequest(ns));

    ForbiddenException exception =
        assertThrows(
            ForbiddenException.class,
            () -> addFollower(SdkClients.user2Client(), dataProduct.getId(), testUser3().getId()));

    assertEquals(403, exception.getStatusCode());
    assertFalse(hasFollower(dataProduct.getId(), testUser3().getId()));
  }

  @Test
  void delete_followerForSelf_200(TestNamespace ns) {
    DataProduct dataProduct = createEntity(createMinimalRequest(ns));
    OpenMetadataClient client = SdkClients.user2Client();
    UUID userId = testUser2().getId();

    addFollower(client, dataProduct.getId(), userId);
    assertTrue(hasFollower(dataProduct.getId(), userId));

    deleteFollower(client, dataProduct.getId(), userId);
    assertFalse(hasFollower(dataProduct.getId(), userId));
  }

  @Test
  void delete_followerForAnotherUserAsAdmin_200(TestNamespace ns) {
    DataProduct dataProduct = createEntity(createMinimalRequest(ns));
    OpenMetadataClient client = SdkClients.adminClient();
    UUID userId = testUser3().getId();

    addFollower(client, dataProduct.getId(), userId);
    assertTrue(hasFollower(dataProduct.getId(), userId));

    deleteFollower(client, dataProduct.getId(), userId);
    assertFalse(hasFollower(dataProduct.getId(), userId));
  }

  @Test
  void put_addFollowerWithNullUserId_400(TestNamespace ns) {
    DataProduct dataProduct = createEntity(createMinimalRequest(ns));

    InvalidRequestException exception =
        assertThrows(
            InvalidRequestException.class,
            () ->
                SdkClients.user2Client()
                    .getHttpClient()
                    .execute(
                        HttpMethod.PUT,
                        "/v1/dataProducts/" + dataProduct.getId() + "/followers",
                        "null",
                        ChangeEvent.class,
                        RequestOptions.builder()
                            .header("Content-Type", "application/json")
                            .build()));

    assertEquals(400, exception.getStatusCode());
    assertEquals("userId is required", exception.getMessage());
  }

  @Test
  void delete_removeFollowerForAnotherUser_403(TestNamespace ns) {
    DataProduct dataProduct = createEntity(createMinimalRequest(ns));
    addFollower(SdkClients.user3Client(), dataProduct.getId(), testUser3().getId());

    ForbiddenException exception =
        assertThrows(
            ForbiddenException.class,
            () ->
                deleteFollower(SdkClients.user2Client(), dataProduct.getId(), testUser3().getId()));

    assertEquals(403, exception.getStatusCode());
    assertTrue(hasFollower(dataProduct.getId(), testUser3().getId()));
  }

  private void addFollower(OpenMetadataClient client, UUID dataProductId, UUID userId) {
    client
        .getHttpClient()
        .execute(
            HttpMethod.PUT,
            "/v1/dataProducts/" + dataProductId + "/followers",
            userId,
            ChangeEvent.class);
  }

  private void deleteFollower(OpenMetadataClient client, UUID dataProductId, UUID userId) {
    client
        .getHttpClient()
        .execute(
            HttpMethod.DELETE,
            "/v1/dataProducts/" + dataProductId + "/followers/" + userId,
            null,
            ChangeEvent.class);
  }

  private boolean hasFollower(UUID dataProductId, UUID userId) {
    DataProduct dataProduct = getEntityWithFields(dataProductId.toString(), "followers");
    return dataProduct.getFollowers() != null
        && dataProduct.getFollowers().stream()
            .anyMatch(follower -> userId.equals(follower.getId()));
  }

  @Test
  void post_dataProductWithStyle_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Domain domain = getOrCreateDomain(ns);

    CreateDataProduct request =
        new CreateDataProduct()
            .withName(ns.prefix("dp_style"))
            .withDescription("Data product with style")
            .withDomains(List.of(domain.getFullyQualifiedName()))
            .withStyle(new Style().withColor("#40E0D0").withIconURL("https://icon.example.com"));

    DataProduct dataProduct = createEntity(request);
    assertNotNull(dataProduct);
    assertNotNull(dataProduct.getStyle());
    assertEquals("#40E0D0", dataProduct.getStyle().getColor());
  }

  @Test
  void put_dataProductDescription_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Domain domain = getOrCreateDomain(ns);

    CreateDataProduct request =
        new CreateDataProduct()
            .withName(ns.prefix("dp_update_desc"))
            .withDescription("Initial description")
            .withDomains(List.of(domain.getFullyQualifiedName()));

    DataProduct dataProduct = createEntity(request);
    assertEquals("Initial description", dataProduct.getDescription());

    // Update description
    dataProduct.setDescription("Updated description");
    DataProduct updated = patchEntity(dataProduct.getId().toString(), dataProduct);
    assertEquals("Updated description", updated.getDescription());
  }

  @Test
  void test_dataProductNameUniquenessWithinDomain(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Domain domain = getOrCreateDomain(ns);

    // Create first data product
    String dpName = ns.prefix("unique_dp");
    CreateDataProduct request1 =
        new CreateDataProduct()
            .withName(dpName)
            .withDescription("First data product")
            .withDomains(List.of(domain.getFullyQualifiedName()));

    DataProduct dp1 = createEntity(request1);
    assertNotNull(dp1);

    // Attempt to create duplicate within same domain
    CreateDataProduct request2 =
        new CreateDataProduct()
            .withName(dpName)
            .withDescription("Duplicate data product")
            .withDomains(List.of(domain.getFullyQualifiedName()));

    assertThrows(
        Exception.class,
        () -> createEntity(request2),
        "Creating duplicate data product in same domain should fail");
  }

  @Test
  @org.junit.jupiter.api.Disabled(
      "Requires modifying system settings - EntityRulesUtil.toggleRule not working via API")
  void testDataProductAssets(TestNamespace ns) throws Exception {
    String domainValidationRule = "Data Product Domain Validation";
    EntityRulesUtil.toggleRule(SdkClients.adminClient(), domainValidationRule, false);

    try {
      Domain domain = getOrCreateDomain(ns);
      CreateDataProduct create =
          new CreateDataProduct()
              .withName(ns.prefix("dp_assets"))
              .withDescription("Data product for assets test")
              .withDomains(List.of(domain.getFullyQualifiedName()));
      DataProduct product = createEntity(create);

      Table table1 = createTestTable(ns, "table1", domain);

      BulkAssets addTable1 = new BulkAssets().withAssets(List.of(table1.getEntityReference()));
      bulkAddAssets(product.getFullyQualifiedName(), addTable1);

      table1 = SdkClients.adminClient().tables().get(table1.getId().toString(), "dataProducts");
      assertNotNull(table1.getDataProducts());
      assertTrue(
          table1.getDataProducts().stream().anyMatch(dp -> dp.getId().equals(product.getId())));

      BulkAssets removeTable1 = new BulkAssets().withAssets(List.of(table1.getEntityReference()));
      bulkRemoveAssets(product.getFullyQualifiedName(), removeTable1);

      table1 = SdkClients.adminClient().tables().get(table1.getId().toString(), "dataProducts");
      assertTrue(
          table1.getDataProducts() == null
              || table1.getDataProducts().stream()
                  .noneMatch(dp -> dp.getId().equals(product.getId())));
    } finally {
      EntityRulesUtil.toggleRule(SdkClients.adminClient(), domainValidationRule, true);
    }
  }

  @ParameterizedTest
  @CsvSource({
    "aiApplication, aiApplications, Copilot",
    "aiApplication, aiApplications, Agent",
    "llmModel, llmModels,",
    "mcpServer, mcpServers,",
    "promptTemplate, promptTemplates,",
    "aiSkill, aiSkills,"
  })
  void registryAssetAppearsInExploreAndCanJoinAndLeaveDataProduct(
      String type, String collection, String applicationType, TestNamespace ns) throws Exception {
    final String domain =
        ns.trackRoot(Entity.DOMAIN, createTestDomain(ns, ns.shortPrefix("domain")))
            .getFullyQualifiedName();
    final DataProduct product =
        ns.trackRoot(
            Entity.DATA_PRODUCT,
            createEntity(
                new CreateDataProduct()
                    .withName(ns.shortPrefix("product"))
                    .withDescription("Data product containing a registry asset")
                    .withDomains(List.of(domain))));
    final String name = "registry" + ns.shortPrefix();
    final var request = AIRegistryAssetTestFactory.createRequest(type, name, ns);
    request.put("domains", List.of(domain));
    request.put("tags", List.of(new TagLabel().withTagFQN("PII.Sensitive")));
    if (applicationType != null) {
      request.put("applicationType", applicationType);
    }
    final var client = SdkClients.adminClient();
    final String path = "/v1/" + collection;
    final JsonNode created =
        client.getHttpClient().execute(HttpMethod.POST, path, request, JsonNode.class);
    final UUID id = UUID.fromString(created.path("id").asText());
    ns.trackRoot(type, id);
    final var asset = new EntityReference().withType(type).withId(id);
    final BulkAssets selection = new BulkAssets().withAssets(List.of(asset));
    for (String index :
        List.of("all", "dataAsset", "aiApplication,llmModel,mcpServer,promptTemplate,aiSkill")) {
      Awaitility.await("registry asset in " + index)
          .atMost(Duration.ofSeconds(45))
          .untilAsserted(
              () -> {
                String response = client.search().query(name).index(index).execute();
                JsonNode hits = JsonUtils.readTree(response).path("hits").path("hits");
                assertTrue(
                    hits.valueStream()
                        .anyMatch(
                            hit -> id.toString().equals(hit.path("_source").path("id").asText())));
              });
    }

    final String membershipPath = path + "/" + id + "?fields=dataProducts";
    bulkAddAssets(product.getFullyQualifiedName(), selection);
    awaitOnlyAsset(product.getId(), id);
    JsonNode added =
        client.getHttpClient().execute(HttpMethod.GET, membershipPath, null, JsonNode.class);
    assertEquals(
        List.of(product.getId().toString()), added.path("dataProducts").findValuesAsText("id"));

    bulkRemoveAssets(product.getFullyQualifiedName(), selection);
    Awaitility.await("registry asset removed from data product")
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(
            () -> assertEquals(0, getAssets(product.getId(), 10, 0).getPaging().getTotal()));
    JsonNode removed =
        client.getHttpClient().execute(HttpMethod.GET, membershipPath, null, JsonNode.class);
    assertTrue(removed.path("dataProducts").findValuesAsText("id").isEmpty());
  }

  @Test
  void testDataProductExperts(TestNamespace ns) throws Exception {
    SharedEntities shared = SharedEntities.get();
    Domain domain = getOrCreateDomain(ns);

    CreateDataProduct create =
        new CreateDataProduct()
            .withName(ns.prefix("dp_experts"))
            .withDescription("Data product for experts test")
            .withDomains(List.of(domain.getFullyQualifiedName()))
            .withExperts(List.of(shared.USER1.getFullyQualifiedName()));
    DataProduct product = createEntity(create);

    EntityValidation.assertEntityReferences(List.of(shared.USER1_REF), product.getExperts());

    create.withExperts(
        List.of(shared.USER1.getFullyQualifiedName(), shared.USER2.getFullyQualifiedName()));
    DataProduct updated = SdkClients.adminClient().dataProducts().upsert(create);

    EntityValidation.assertEntityReferences(
        List.of(shared.USER1_REF, shared.USER2_REF), updated.getExperts());

    create.withExperts(List.of(shared.USER1.getFullyQualifiedName()));
    updated = SdkClients.adminClient().dataProducts().upsert(create);

    EntityValidation.assertEntityReferences(List.of(shared.USER1_REF), updated.getExperts());
  }

  @Test
  void test_listWithDomainFilter(TestNamespace ns) throws Exception {
    Domain domain1 = createTestDomain(ns, "domain1");
    Domain domain2 = createTestDomain(ns, "domain2");

    DataProduct p1 =
        createEntity(
            new CreateDataProduct()
                .withName(ns.prefix("dp1"))
                .withDescription("Product 1")
                .withDomains(List.of(domain1.getFullyQualifiedName())));

    DataProduct p2 =
        createEntity(
            new CreateDataProduct()
                .withName(ns.prefix("dp2"))
                .withDescription("Product 2")
                .withDomains(List.of(domain1.getFullyQualifiedName())));

    DataProduct p3 =
        createEntity(
            new CreateDataProduct()
                .withName(ns.prefix("dp3"))
                .withDescription("Product 3")
                .withDomains(List.of(domain2.getFullyQualifiedName())));

    DataProduct p4 =
        createEntity(
            new CreateDataProduct()
                .withName(ns.prefix("dp4"))
                .withDescription("Product 4")
                .withDomains(List.of(domain2.getFullyQualifiedName())));

    String nsPrefix = ns.prefix("");
    ListParams params = new ListParams().withDomain(domain1.getFullyQualifiedName()).withLimit(100);
    ListResponse<DataProduct> list = SdkClients.adminClient().dataProducts().list(params);
    List<DataProduct> filtered =
        list.getData().stream()
            .filter(dp -> dp.getName().contains(nsPrefix))
            .collect(java.util.stream.Collectors.toList());
    // Verify our specific products are in the list (may have more from parallel tests)
    assertTrue(
        filtered.size() >= 2, "Should find at least 2 data products in domain1 from this test");
    assertTrue(filtered.stream().anyMatch(s -> s.getName().equals(p1.getName())));
    assertTrue(filtered.stream().anyMatch(s -> s.getName().equals(p2.getName())));

    params = new ListParams().withDomain(domain2.getFullyQualifiedName()).withLimit(100);
    list = SdkClients.adminClient().dataProducts().list(params);
    filtered =
        list.getData().stream()
            .filter(dp -> dp.getName().contains(nsPrefix))
            .collect(java.util.stream.Collectors.toList());
    // Verify our specific products are in the list (may have more from parallel tests)
    assertTrue(
        filtered.size() >= 2, "Should find at least 2 data products in domain2 from this test");
    assertTrue(filtered.stream().anyMatch(s -> s.getName().equals(p3.getName())));
    assertTrue(filtered.stream().anyMatch(s -> s.getName().equals(p4.getName())));
  }

  @Test
  void test_inheritOwnerExpertsFromDomain(TestNamespace ns) throws Exception {
    SharedEntities shared = SharedEntities.get();

    CreateDomain parentDomainReq =
        new CreateDomain()
            .withName(ns.prefix("parent_domain"))
            .withDescription("Parent domain")
            .withDomainType(DomainType.AGGREGATE)
            .withOwners(List.of(shared.USER1_REF))
            .withExperts(List.of(shared.USER2.getFullyQualifiedName()));
    Domain parentDomain = SdkClients.adminClient().domains().create(parentDomainReq);
    parentDomain = SdkClients.adminClient().domains().get(parentDomain.getId().toString(), "*");

    CreateDataProduct create =
        new CreateDataProduct()
            .withName(ns.prefix("dp_inherit"))
            .withDescription("Data product with inherited owners/experts")
            .withDomains(List.of(parentDomain.getFullyQualifiedName()));
    DataProduct dataProduct = createEntity(create);
    dataProduct =
        SdkClients.adminClient()
            .dataProducts()
            .get(dataProduct.getId().toString(), "owners,experts");

    EntityValidation.assertEntityReferences(parentDomain.getOwners(), dataProduct.getOwners());
    EntityValidation.assertEntityReferences(parentDomain.getExperts(), dataProduct.getExperts());

    CreateDomain subDomainReq =
        new CreateDomain()
            .withName(ns.prefix("sub_domain"))
            .withDescription("Sub domain")
            .withDomainType(DomainType.AGGREGATE)
            .withParent(parentDomain.getFullyQualifiedName());
    Domain subDomain = SdkClients.adminClient().domains().create(subDomainReq);
    subDomain = SdkClients.adminClient().domains().get(subDomain.getId().toString(), "*");

    CreateDataProduct subDomainDataProductCreate =
        new CreateDataProduct()
            .withName(ns.prefix("dp_inherit_sub"))
            .withDescription("Data product in subdomain")
            .withDomains(List.of(subDomain.getFullyQualifiedName()));
    DataProduct subDomainDataProduct = createEntity(subDomainDataProductCreate);
    subDomainDataProduct =
        SdkClients.adminClient()
            .dataProducts()
            .get(subDomainDataProduct.getId().toString(), "owners,experts");

    EntityValidation.assertEntityReferences(
        parentDomain.getOwners(), subDomainDataProduct.getOwners());
    EntityValidation.assertEntityReferences(
        parentDomain.getExperts(), subDomainDataProduct.getExperts());
  }

  @Test
  @org.junit.jupiter.api.Disabled(
      "Requires modifying system settings - EntityRulesUtil.toggleRule not working via API")
  void testBulkAddAssets_DataProductDomainValidation(TestNamespace ns) throws Exception {
    Domain dataDomain = createTestDomain(ns, "data_domain");
    Domain engineeringDomain = createTestDomain(ns, "engineering_domain");

    CreateDataProduct createDataProduct =
        new CreateDataProduct()
            .withName(ns.prefix("dp_validation"))
            .withDescription("Data product for domain validation")
            .withDomains(List.of(dataDomain.getFullyQualifiedName()));
    DataProduct dataProduct = createEntity(createDataProduct);

    Table matchingTable = createTestTable(ns, "matching_table", dataDomain);
    Table nonMatchingTable = createTestTable(ns, "non_matching_table", engineeringDomain);

    BulkAssets matchingAssetsRequest =
        new BulkAssets().withAssets(List.of(matchingTable.getEntityReference()));
    BulkOperationResult successResult =
        bulkAddAssetsWithResult(dataProduct.getName(), matchingAssetsRequest);

    assertEquals(ApiStatus.SUCCESS, successResult.getStatus());
    assertEquals(1, successResult.getNumberOfRowsProcessed());
    assertEquals(1, successResult.getNumberOfRowsPassed());
    assertEquals(0, successResult.getNumberOfRowsFailed());

    BulkAssets nonMatchingAssetsRequest =
        new BulkAssets().withAssets(List.of(nonMatchingTable.getEntityReference()));
    InvalidRequestException failException =
        assertThrows(
            InvalidRequestException.class,
            () -> bulkAddAssetsWithResult(dataProduct.getName(), nonMatchingAssetsRequest));
    BulkOperationResult failResult =
        JsonUtils.readValue(failException.getResponseBody(), BulkOperationResult.class);

    assertEquals(ApiStatus.FAILURE, failResult.getStatus());
    assertEquals(1, failResult.getNumberOfRowsProcessed());
    assertEquals(0, failResult.getNumberOfRowsPassed());
    assertEquals(1, failResult.getNumberOfRowsFailed());
    assertEquals(1, failResult.getFailedRequest().size());
    assertTrue(failResult.getFailedRequest().get(0).getMessage().contains("Cannot assign asset"));

    bulkRemoveAssets(dataProduct.getFullyQualifiedName(), matchingAssetsRequest);

    BulkAssets mixedAssetsRequest =
        new BulkAssets()
            .withAssets(
                List.of(matchingTable.getEntityReference(), nonMatchingTable.getEntityReference()));
    BulkOperationResult mixedResult =
        bulkAddAssetsWithResult(dataProduct.getName(), mixedAssetsRequest);

    assertEquals(ApiStatus.PARTIAL_SUCCESS, mixedResult.getStatus());
    assertEquals(2, mixedResult.getNumberOfRowsProcessed());
    assertEquals(1, mixedResult.getNumberOfRowsPassed());
    assertEquals(1, mixedResult.getNumberOfRowsFailed());

    String originalRuleName = "Data Product Domain Validation";
    EntityRulesUtil.toggleRule(SdkClients.adminClient(), originalRuleName, false);

    try {
      BulkOperationResult disabledRuleResult =
          bulkAddAssetsWithResult(dataProduct.getName(), nonMatchingAssetsRequest);
      assertEquals(ApiStatus.SUCCESS, disabledRuleResult.getStatus());
      assertEquals(1, disabledRuleResult.getNumberOfRowsProcessed());
      assertEquals(1, disabledRuleResult.getNumberOfRowsPassed());
    } finally {
      EntityRulesUtil.toggleRule(SdkClients.adminClient(), originalRuleName, true);
    }

    BulkAssets removeAllRequest =
        new BulkAssets()
            .withAssets(
                List.of(matchingTable.getEntityReference(), nonMatchingTable.getEntityReference()));
    BulkOperationResult removeResult =
        bulkRemoveAssetsWithResult(dataProduct.getName(), removeAllRequest);

    assertEquals(ApiStatus.SUCCESS, removeResult.getStatus());
    assertEquals(2, removeResult.getNumberOfRowsProcessed());
    assertEquals(2, removeResult.getNumberOfRowsPassed());
  }

  @Test
  void test_domainChangeDetachesConflictingDataProducts(TestNamespace ns) throws Exception {
    Domain finance = createTestDomain(ns, "finance");
    Domain hr = createTestDomain(ns, "hr");

    DataProduct movingProduct =
        createEntity(
            new CreateDataProduct()
                .withName(ns.prefix("dp_moving"))
                .withDescription("Data product whose domain will move")
                .withDomains(List.of(finance.getFullyQualifiedName())));
    DataProduct stayingProduct =
        createEntity(
            new CreateDataProduct()
                .withName(ns.prefix("dp_staying"))
                .withDescription("Data product that stays in finance")
                .withDomains(List.of(finance.getFullyQualifiedName())));

    var schema = createSchemaWithDomain(ns, "schema_conflict", finance);
    EntityReference schemaRef = schema.getEntityReference();
    bulkAddAssets(
        movingProduct.getFullyQualifiedName(), new BulkAssets().withAssets(List.of(schemaRef)));
    bulkAddAssets(
        stayingProduct.getFullyQualifiedName(), new BulkAssets().withAssets(List.of(schemaRef)));

    var products = SdkClients.adminClient().dataProducts();
    var port = new BulkAssets().withAssets(List.of(schemaRef));
    products.outputPorts(movingProduct.getFullyQualifiedName()).add(port);
    products.outputPorts(stayingProduct.getFullyQualifiedName()).add(port);
    assertEquals(1, getOutputPorts(movingProduct.getId(), 10, 0).getPaging().getTotal());
    assertEquals(1, getOutputPorts(stayingProduct.getId(), 10, 0).getPaging().getTotal());

    moveDataProductDomain(movingProduct, hr);

    assertEquals(0, getOutputPorts(stayingProduct.getId(), 10, 0).getPaging().getTotal());
    assertEquals(
        schema.getId(),
        getEntityId(getOutputPorts(movingProduct.getId(), 10, 0).getData().getFirst()));

    List<EntityReference> schemaDataProducts =
        SdkClients.adminClient()
            .databaseSchemas()
            .get(schema.getId().toString(), "dataProducts")
            .getDataProducts();
    assertTrue(
        hasDataProduct(schemaDataProducts, movingProduct.getId()),
        "The moved data product now shares the schema's new domain and must be kept");
    assertFalse(
        hasDataProduct(schemaDataProducts, stayingProduct.getId()),
        "The data product left behind in finance must be detached from the moved schema");

    // The schema must stay writable — before the fix this edit failed domain validation with 400.
    var editableSchema =
        SdkClients.adminClient().databaseSchemas().get(schema.getId().toString(), "dataProducts");
    editableSchema.setDescription("edited after data product domain move");
    SdkClients.adminClient()
        .databaseSchemas()
        .update(editableSchema.getId().toString(), editableSchema);
  }

  @Test
  void test_domainChangeDetachesConflictingDataProductsOnInheritedDescendants(TestNamespace ns)
      throws Exception {
    Domain finance = createTestDomain(ns, "finance_desc");
    Domain hr = createTestDomain(ns, "hr_desc");

    DataProduct movingProduct =
        createEntity(
            new CreateDataProduct()
                .withName(ns.prefix("dp_moving_desc"))
                .withDescription("Data product on the parent schema")
                .withDomains(List.of(finance.getFullyQualifiedName())));
    DataProduct childProduct =
        createEntity(
            new CreateDataProduct()
                .withName(ns.prefix("dp_child"))
                .withDescription("Data product on the inheriting child table")
                .withDomains(List.of(finance.getFullyQualifiedName())));

    var schema = createSchemaWithDomain(ns, "schema_parent", finance);
    Table childTable = createChildTable(ns, "inheriting_child", schema, null);
    bulkAddAssets(
        movingProduct.getFullyQualifiedName(),
        new BulkAssets().withAssets(List.of(schema.getEntityReference())));
    bulkAddAssets(
        childProduct.getFullyQualifiedName(),
        new BulkAssets().withAssets(List.of(childTable.getEntityReference())));

    moveDataProductDomain(movingProduct, hr);

    List<EntityReference> childDataProducts =
        SdkClients.adminClient()
            .tables()
            .get(childTable.getId().toString(), "dataProducts")
            .getDataProducts();
    assertFalse(
        hasDataProduct(childDataProducts, childProduct.getId()),
        "A data product on an inherited-domain descendant must be detached when its ancestor moves");

    var editableChild =
        SdkClients.adminClient().tables().get(childTable.getId().toString(), "dataProducts");
    editableChild.setDescription("edited after ancestor domain move");
    SdkClients.adminClient().tables().update(editableChild.getId().toString(), editableChild);
  }

  @Test
  void test_subdomainAssetJoinsParentDomainDataProduct(TestNamespace ns) throws Exception {
    Domain sales = createTestDomain(ns, "sales_tree");
    Domain retail = createSubDomain(ns, "retail", createSubDomain(ns, "emea", sales));
    Domain salesOps =
        SdkClients.adminClient()
            .domains()
            .create(
                new CreateDomain()
                    .withName(sales.getName() + "ops")
                    .withDescription("Root domain sharing the parent's name prefix")
                    .withDomainType(DomainType.AGGREGATE));
    DataProduct product =
        createEntity(
            new CreateDataProduct()
                .withName(ns.prefix("dp_sales_tree"))
                .withDescription("Data product of the parent domain")
                .withDomains(List.of(sales.getFullyQualifiedName())));
    Table retailTable = createTestTable(ns, "retail_table", retail);
    Table salesOpsTable = createTestTable(ns, "sales_ops_table", salesOps);

    BulkOperationResult added =
        bulkAddAssetsWithResult(
            product.getFullyQualifiedName(),
            new BulkAssets().withAssets(List.of(retailTable.getEntityReference())));
    assertEquals(ApiStatus.SUCCESS, added.getStatus());
    Table stored =
        SdkClients.adminClient().tables().get(retailTable.getId().toString(), "dataProducts");
    assertTrue(hasDataProduct(stored.getDataProducts(), product.getId()));
    stored.setDescription("edited while holding a parent-domain data product");
    SdkClients.adminClient().tables().update(stored.getId().toString(), stored);

    assertThrows(
        InvalidRequestException.class,
        () ->
            bulkAddAssetsWithResult(
                product.getFullyQualifiedName(),
                new BulkAssets().withAssets(List.of(salesOpsTable.getEntityReference()))),
        "A domain whose name only shares the parent's prefix is not a subdomain");
  }

  @Test
  void test_domainChangeRehomesSubdomainAssets(TestNamespace ns) throws Exception {
    Domain sales = createTestDomain(ns, "sales_move");
    Domain emea = createSubDomain(ns, "emea_move", sales);
    Domain marketing = createTestDomain(ns, "marketing_move");
    DataProduct product =
        createEntity(
            new CreateDataProduct()
                .withName(ns.prefix("dp_sales_move"))
                .withDescription("Data product whose domain will move")
                .withDomains(List.of(sales.getFullyQualifiedName())));
    Table emeaTable = createTestTable(ns, "emea_table", emea);
    var emeaSchema = createSchemaWithDomain(ns, "emea_move_schema", emea);
    Table inheritingTable = createChildTable(ns, "emea_move_child", emeaSchema, null);
    bulkAddAssets(
        product.getFullyQualifiedName(),
        new BulkAssets()
            .withAssets(
                List.of(emeaTable.getEntityReference(), inheritingTable.getEntityReference())));
    Awaitility.await("inheriting asset indexed under the subdomain")
        .atMost(Duration.ofSeconds(30))
        .pollInterval(Duration.ofMillis(250))
        .untilAsserted(() -> assertTrue(domainAssetsContain(emea, inheritingTable.getId())));

    moveDataProductDomain(product, marketing);

    Awaitility.await("inheriting asset re-indexed out of the old subdomain")
        .atMost(Duration.ofSeconds(30))
        .pollInterval(Duration.ofMillis(250))
        .untilAsserted(
            () -> {
              assertFalse(domainAssetsContain(emea, inheritingTable.getId()));
              assertTrue(domainAssetsContain(marketing, inheritingTable.getId()));
            });

    Table moved =
        SdkClients.adminClient().tables().get(emeaTable.getId().toString(), "domains,dataProducts");
    assertEquals(
        List.of(marketing.getId()),
        listOrEmpty(moved.getDomains()).stream().map(EntityReference::getId).toList(),
        "A subdomain asset must leave the old domain's subtree, not gain a second domain");
    moved.setDescription("edited after its data product moved domain");
    SdkClients.adminClient().tables().update(moved.getId().toString(), moved);
  }

  @Test
  void test_domainWideningKeepsCoveredSubdomainAssets(TestNamespace ns) throws Exception {
    Domain sales = createTestDomain(ns, "sales_widen");
    Domain emea = createSubDomain(ns, "emea_widen", sales);
    Domain retail = createSubDomain(ns, "retail_widen", emea);
    DataProduct product =
        createEntity(
            new CreateDataProduct()
                .withName(ns.prefix("dp_emea_widen"))
                .withDescription("Data product widened to its parent domain")
                .withDomains(List.of(emea.getFullyQualifiedName())));
    Table retailTable = createTestTable(ns, "retail_widen_table", retail);
    bulkAddAssets(
        product.getFullyQualifiedName(),
        new BulkAssets().withAssets(List.of(retailTable.getEntityReference())));

    moveDataProductDomain(product, sales);

    Table kept =
        SdkClients.adminClient()
            .tables()
            .get(retailTable.getId().toString(), "domains,dataProducts");
    assertEquals(
        List.of(retail.getId()),
        listOrEmpty(kept.getDomains()).stream().map(EntityReference::getId).toList(),
        "An asset in a subdomain the new domain still covers keeps its own domain");
    assertTrue(hasDataProduct(kept.getDataProducts(), product.getId()));

    var retailSchema = createSchemaWithDomain(ns, "retail_widen_schema", retail);
    Table inheritingTable = createChildTable(ns, "retail_widen_child", retailSchema, null);
    moveDataProductDomain(product, emea);
    bulkAddAssets(
        product.getFullyQualifiedName(),
        new BulkAssets().withAssets(List.of(inheritingTable.getEntityReference())));

    moveDataProductDomain(product, sales);

    Table inheritor =
        SdkClients.adminClient()
            .tables()
            .get(inheritingTable.getId().toString(), "domains,dataProducts");
    assertEquals(
        List.of(retail.getId()),
        listOrEmpty(inheritor.getDomains()).stream().map(EntityReference::getId).toList(),
        "An asset inheriting a covered subdomain keeps inheriting it rather than being pinned");
    assertTrue(
        listOrEmpty(inheritor.getDomains()).stream()
            .allMatch(domain -> Boolean.TRUE.equals(domain.getInherited())));
  }

  @Test
  void test_domainPageMoveWithinSubtreeKeepsDataProduct(TestNamespace ns) throws Exception {
    Domain sales = createTestDomain(ns, "sales_page");
    Domain emea = createSubDomain(ns, "emea_page", sales);
    Domain retail = createSubDomain(ns, "retail_page", emea);
    DataProduct product =
        createEntity(
            new CreateDataProduct()
                .withName(ns.prefix("dp_sales_page"))
                .withDescription("Data product of the top domain")
                .withDomains(List.of(sales.getFullyQualifiedName())));
    Table retailTable = createTestTable(ns, "retail_page_table", retail);
    bulkAddAssets(
        product.getFullyQualifiedName(),
        new BulkAssets().withAssets(List.of(retailTable.getEntityReference())));

    BulkOperationResult moved =
        SdkClients.adminClient()
            .getHttpClient()
            .execute(
                HttpMethod.PUT,
                "/v1/domains/" + emea.getFullyQualifiedName() + "/assets/add",
                new BulkAssets().withAssets(List.of(retailTable.getEntityReference())),
                BulkOperationResult.class);
    assertEquals(ApiStatus.SUCCESS, moved.getStatus());

    Table stored =
        SdkClients.adminClient()
            .tables()
            .get(retailTable.getId().toString(), "domains,dataProducts");
    assertTrue(
        listOrEmpty(stored.getDomains()).stream().anyMatch(d -> d.getId().equals(emea.getId())));
    assertTrue(
        hasDataProduct(stored.getDataProducts(), product.getId()),
        "Moving an asset within the data product's domain subtree must keep the data product");
  }

  @Test
  void test_hardDeletingSubdomainDetachesParentDomainDataProduct(TestNamespace ns)
      throws Exception {
    Domain sales = createTestDomain(ns, "sales_delete");
    Domain emea = createSubDomain(ns, "emea_delete", sales);
    DataProduct product =
        createEntity(
            new CreateDataProduct()
                .withName(ns.prefix("dp_sales_delete"))
                .withDescription("Data product of the surviving parent domain")
                .withDomains(List.of(sales.getFullyQualifiedName())));
    Table emeaTable = createTestTable(ns, "emea_delete_table", emea);
    var emeaSchema = createSchemaWithDomain(ns, "emea_delete_schema", emea);
    Table inheritingTable = createChildTable(ns, "emea_delete_child", emeaSchema, null);
    bulkAddAssets(
        product.getFullyQualifiedName(),
        new BulkAssets()
            .withAssets(
                List.of(emeaTable.getEntityReference(), inheritingTable.getEntityReference())));

    SdkClients.adminClient()
        .dataProducts()
        .outputPorts(product.getFullyQualifiedName())
        .add(
            new BulkAssets()
                .withAssets(
                    List.of(emeaTable.getEntityReference(), inheritingTable.getEntityReference())));
    assertEquals(2, getOutputPorts(product.getId(), 10, 0).getPaging().getTotal());

    SdkClients.adminClient()
        .domains()
        .delete(emea.getId().toString(), Map.of("hardDelete", "true", "recursive", "true"));

    assertEquals(0, getOutputPorts(product.getId(), 10, 0).getPaging().getTotal());

    Table orphan =
        SdkClients.adminClient().tables().get(emeaTable.getId().toString(), "domains,dataProducts");
    assertFalse(
        hasDataProduct(orphan.getDataProducts(), product.getId()),
        "An asset left without a domain must not keep a data product it can no longer match");
    orphan.setDescription("edited after its subdomain was deleted");
    SdkClients.adminClient().tables().update(orphan.getId().toString(), orphan);

    Table inheritor =
        SdkClients.adminClient()
            .tables()
            .get(inheritingTable.getId().toString(), "domains,dataProducts");
    assertFalse(
        hasDataProduct(inheritor.getDataProducts(), product.getId()),
        "A descendant that inherited the deleted subdomain must lose the data product too");
    inheritor.setDescription("edited after its inherited subdomain was deleted");
    SdkClients.adminClient().tables().update(inheritor.getId().toString(), inheritor);
  }

  @Test
  void test_hardDeletingSubdomainKeepsDataProductTheContainerStillMatches(TestNamespace ns)
      throws Exception {
    Domain sales = createTestDomain(ns, "sales_fallback");
    Domain emea = createSubDomain(ns, "emea_fallback", sales);
    DataProduct product =
        createEntity(
            new CreateDataProduct()
                .withName(ns.prefix("dp_sales_fallback"))
                .withDescription("Data product the asset still matches through its schema")
                .withDomains(List.of(sales.getFullyQualifiedName())));
    var salesSchema = createSchemaWithDomain(ns, "sales_fallback_schema", sales);
    Table emeaTable = createChildTable(ns, "emea_fallback_table", salesSchema, emea);
    bulkAddAssets(
        product.getFullyQualifiedName(),
        new BulkAssets().withAssets(List.of(emeaTable.getEntityReference())));

    SdkClients.adminClient()
        .domains()
        .delete(emea.getId().toString(), Map.of("hardDelete", "true", "recursive", "true"));

    Table inheritor =
        SdkClients.adminClient().tables().get(emeaTable.getId().toString(), "domains,dataProducts");
    assertTrue(
        hasDataProduct(inheritor.getDataProducts(), product.getId()),
        "An asset that now inherits the data product's domain from its schema keeps it");
  }

  @Test
  void test_forgedDomainFqnCannotBypassTheDomainRule(TestNamespace ns) throws Exception {
    Domain sales = createTestDomain(ns, "sales_forged");
    Domain salesOps = createTestDomain(ns, "sales_forged_ops");
    DataProduct product =
        createEntity(
            new CreateDataProduct()
                .withName(ns.prefix("dp_sales_forged"))
                .withDescription("Data product a forged FQN must not reach")
                .withDomains(List.of(sales.getFullyQualifiedName())));
    Table opsTable = createTestTable(ns, "ops_forged_table", salesOps);

    Table forged =
        SdkClients.adminClient().tables().get(opsTable.getId().toString(), "domains,dataProducts");
    forged.setDomains(
        List.of(
            new EntityReference()
                .withId(salesOps.getId())
                .withType("domain")
                .withFullyQualifiedName(sales.getFullyQualifiedName() + ".forged")));
    forged.setDataProducts(List.of(product.getEntityReference()));

    // The rule must judge the asset's domain by its stored FQN, not the one in the request.
    InvalidRequestException rejected =
        assertThrows(
            InvalidRequestException.class,
            () -> SdkClients.adminClient().tables().update(forged.getId().toString(), forged));
    assertTrue(
        rejected.getMessage().contains("Data Product Domain Validation"), rejected.getMessage());
    assertFalse(
        hasDataProduct(
            SdkClients.adminClient()
                .tables()
                .get(opsTable.getId().toString(), "dataProducts")
                .getDataProducts(),
            product.getId()));
  }

  private boolean domainAssetsContain(Domain domain, UUID assetId) throws Exception {
    String response =
        SdkClients.adminClient()
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/domains/" + domain.getId() + "/assets?limit=100&offset=0",
                null,
                RequestOptions.builder().build());
    return response.contains("\"id\":\"" + assetId + "\"");
  }

  private Domain createSubDomain(TestNamespace ns, String suffix, Domain parent) {
    return SdkClients.adminClient()
        .domains()
        .create(
            new CreateDomain()
                .withName(ns.prefix(suffix))
                .withDescription("Test subdomain " + suffix)
                .withDomainType(DomainType.AGGREGATE)
                .withParent(parent.getFullyQualifiedName()));
  }

  @Test
  void test_domainChangeSkipsSoftDeletedAssetsAndDoesNotAbort(TestNamespace ns) throws Exception {
    Domain finance = createTestDomain(ns, "finance_soft");
    Domain hr = createTestDomain(ns, "hr_soft");

    DataProduct movingProduct =
        createEntity(
            new CreateDataProduct()
                .withName(ns.prefix("dp_moving_soft"))
                .withDescription("Data product with a soft-deleted asset")
                .withDomains(List.of(finance.getFullyQualifiedName())));

    var liveSchema = createSchemaWithDomain(ns, "schema_live", finance);
    var staleSchema = createSchemaWithDomain(ns, "schema_stale", finance);
    bulkAddAssets(
        movingProduct.getFullyQualifiedName(),
        new BulkAssets()
            .withAssets(
                List.of(liveSchema.getEntityReference(), staleSchema.getEntityReference())));

    // Soft-delete keeps the data-product relationship, so the stale schema still shows in the
    // product's asset list. Before the fix, resolving it during detach threw
    // EntityNotFoundException
    // and rolled back the whole domain change.
    SdkClients.adminClient()
        .databaseSchemas()
        .delete(
            staleSchema.getId().toString(), Map.of("hardDelete", "false", "recursive", "false"));

    assertDoesNotThrow(() -> moveDataProductDomain(movingProduct, hr));

    // The live asset was still migrated and stays writable.
    var editableSchema =
        SdkClients.adminClient()
            .databaseSchemas()
            .get(liveSchema.getId().toString(), "dataProducts");
    editableSchema.setDescription("edited after domain move with a soft-deleted sibling");
    SdkClients.adminClient()
        .databaseSchemas()
        .update(editableSchema.getId().toString(), editableSchema);
  }

  @Test
  void test_domainRemovalDetachesDataProductsFromAssets(TestNamespace ns) throws Exception {
    Domain finance = createTestDomain(ns, "finance_removal");

    DataProduct product =
        createEntity(
            new CreateDataProduct()
                .withName(ns.prefix("dp_removal"))
                .withDescription("Domains will be cleared")
                .withDomains(List.of(finance.getFullyQualifiedName())));

    var schema = createSchemaWithDomain(ns, "schema_removal", finance);
    bulkAddAssets(
        product.getFullyQualifiedName(),
        new BulkAssets().withAssets(List.of(schema.getEntityReference())));

    // Clearing the product's domains leaves the schema with no domains; an asset with a data
    // product but no domains fails validation, so the assignment must be detached.
    DataProduct current =
        SdkClients.adminClient().dataProducts().get(product.getId().toString(), "domains");
    current.setDomains(List.of());
    SdkClients.adminClient().dataProducts().update(current.getId().toString(), current);

    List<EntityReference> schemaDataProducts =
        SdkClients.adminClient()
            .databaseSchemas()
            .get(schema.getId().toString(), "dataProducts")
            .getDataProducts();
    assertFalse(
        hasDataProduct(schemaDataProducts, product.getId()),
        "A data product must be detached from an asset left with no domains");

    var editableSchema =
        SdkClients.adminClient().databaseSchemas().get(schema.getId().toString(), "dataProducts");
    editableSchema.setDescription("edited after domain removal");
    SdkClients.adminClient()
        .databaseSchemas()
        .update(editableSchema.getId().toString(), editableSchema);
  }

  @Test
  void test_domainRemovalKeepsDataProductsOnAssetsWithInheritedDomain(TestNamespace ns)
      throws Exception {
    Domain finance = createTestDomain(ns, "finance_inherited");
    Database database =
        SdkClients.adminClient()
            .databases()
            .create(
                new CreateDatabase()
                    .withName(ns.prefix("db_inherited"))
                    .withService(getOrCreateDatabaseService(ns).getFullyQualifiedName())
                    .withDomains(List.of(finance.getFullyQualifiedName())));
    // Neither the schema nor its table has a domain of its own: both inherit finance.
    DatabaseSchema schema =
        SdkClients.adminClient()
            .databaseSchemas()
            .create(
                new CreateDatabaseSchema()
                    .withName(ns.prefix("schema_inherited"))
                    .withDatabase(database.getFullyQualifiedName()));
    Table table = createChildTable(ns, "table_inherited", schema, null);

    DataProduct clearedProduct = createFinanceDataProduct(ns, "dp_cleared", finance);
    DataProduct schemaProduct = createFinanceDataProduct(ns, "dp_on_schema", finance);
    DataProduct tableProduct = createFinanceDataProduct(ns, "dp_on_table", finance);
    bulkAddAssets(
        clearedProduct.getFullyQualifiedName(),
        new BulkAssets().withAssets(List.of(schema.getEntityReference())));
    bulkAddAssets(
        schemaProduct.getFullyQualifiedName(),
        new BulkAssets().withAssets(List.of(schema.getEntityReference())));
    bulkAddAssets(
        tableProduct.getFullyQualifiedName(),
        new BulkAssets().withAssets(List.of(table.getEntityReference())));

    DataProduct current =
        SdkClients.adminClient().dataProducts().get(clearedProduct.getId().toString(), "domains");
    current.setDomains(List.of());
    SdkClients.adminClient().dataProducts().update(current.getId().toString(), current);

    // The schema and table still resolve finance by inheritance, so every assignment still passes
    // "Data Product Domain Validation" (a data product with no domains never conflicts).
    List<EntityReference> schemaDataProducts =
        SdkClients.adminClient()
            .databaseSchemas()
            .get(schema.getId().toString(), "dataProducts")
            .getDataProducts();
    assertTrue(
        hasDataProduct(schemaDataProducts, clearedProduct.getId()),
        "The cleared data product must stay on a schema that still inherits a domain");
    assertTrue(
        hasDataProduct(schemaDataProducts, schemaProduct.getId()),
        "An unrelated finance data product must stay on a schema that still inherits finance");
    List<EntityReference> tableDataProducts =
        SdkClients.adminClient()
            .tables()
            .get(table.getId().toString(), "dataProducts")
            .getDataProducts();
    assertTrue(
        hasDataProduct(tableDataProducts, tableProduct.getId()),
        "A finance data product must stay on a descendant table that still inherits finance");
  }

  @Test
  void test_updatesToAssetWithInheritedDomainAndDataProductPassDomainValidation(TestNamespace ns)
      throws Exception {
    Domain finance = createTestDomain(ns, "finance_inherited_update");
    var schema = createSchemaWithDomain(ns, "schema_inherited_update", finance);
    Table table = createChildTable(ns, "table_inherited_update", schema, null);
    DataProduct product = createFinanceDataProduct(ns, "dp_inherited_update", finance);

    bulkAddAssets(
        product.getFullyQualifiedName(),
        new BulkAssets().withAssets(List.of(table.getEntityReference())));

    Table current = SdkClients.adminClient().tables().get(table.getId().toString(), "dataProducts");
    assertTrue(
        hasDataProduct(current.getDataProducts(), product.getId()),
        "The data product must attach to a table whose domain is inherited");

    current.setDescription("edited with an inherited domain");
    current.setTags(
        List.of(
            new TagLabel()
                .withTagFQN("PII.Sensitive")
                .withSource(TagLabel.TagSource.CLASSIFICATION)
                .withLabelType(TagLabel.LabelType.MANUAL)));
    SdkClients.adminClient().tables().update(current.getId().toString(), current);

    Table updated =
        SdkClients.adminClient().tables().get(table.getId().toString(), "dataProducts,tags");
    assertEquals("edited with an inherited domain", updated.getDescription());
    assertTrue(hasDataProduct(updated.getDataProducts(), product.getId()));
    assertTrue(
        updated.getTags().stream().anyMatch(t -> "PII.Sensitive".equals(t.getTagFQN())),
        "The tag update must not be rejected by Data Product Domain Validation");
  }

  @Test
  void test_dataProductFromAnotherDomainIsStillRejectedOnInheritedDomainAsset(TestNamespace ns)
      throws Exception {
    Domain finance = createTestDomain(ns, "finance_inherited_reject");
    Domain hr = createTestDomain(ns, "hr_inherited_reject");
    var schema = createSchemaWithDomain(ns, "schema_inherited_reject", finance);
    Table table = createChildTable(ns, "table_inherited_reject", schema, null);
    DataProduct hrProduct = createFinanceDataProduct(ns, "dp_hr_reject", hr);

    assertThrows(
        InvalidRequestException.class,
        () ->
            bulkAddAssetsWithResult(
                hrProduct.getFullyQualifiedName(),
                new BulkAssets().withAssets(List.of(table.getEntityReference()))));

    assertFalse(
        hasDataProduct(
            SdkClients.adminClient()
                .tables()
                .get(table.getId().toString(), "dataProducts")
                .getDataProducts(),
            hrProduct.getId()),
        "An inherited domain must be compared, not ignored, so a mismatching product is rejected");
  }

  /**
   * The devrel repro: a table with a direct domain and a data product loses the direct domain and
   * falls back to the one it inherits from its schema; the data product is then added back from
   * the table page (field-only PATCH, as the UI sends it) and the table is edited.
   */
  @Test
  void test_dataProductOnTableThatFallsBackToInheritedDomain(TestNamespace ns) throws Exception {
    Domain banking = createTestDomain(ns, "banking_fallback");
    var schema = createSchemaWithDomain(ns, "schema_fallback", banking);
    Table table = createChildTable(ns, "table_fallback", schema, banking);
    DataProduct product = createFinanceDataProduct(ns, "dp_fallback", banking);
    String tableId = table.getId().toString();

    patchTable(
        tableId,
        "[{\"op\":\"add\",\"path\":\"/dataProducts\",\"value\":["
            + refJson(product.getId(), "dataProduct")
            + "]}]");
    patchTable(tableId, "[{\"op\":\"remove\",\"path\":\"/domains/0\"}]");

    Table afterRemoval = SdkClients.adminClient().tables().get(tableId, "domains,dataProducts");
    assertTrue(
        afterRemoval.getDomains().stream().allMatch(d -> Boolean.TRUE.equals(d.getInherited())),
        "The table must now inherit its domain from the schema");

    patchTable(
        tableId,
        "[{\"op\":\"add\",\"path\":\"/dataProducts\",\"value\":["
            + refJson(product.getId(), "dataProduct")
            + "]}]");
    patchTable(
        tableId,
        "[{\"op\":\"add\",\"path\":\"/tags\",\"value\":[{\"tagFQN\":\"PII.Sensitive\",\"source\":\"Classification\",\"labelType\":\"Manual\",\"state\":\"Confirmed\"}]}]");

    Table updated = SdkClients.adminClient().tables().get(tableId, "domains,dataProducts,tags");
    assertTrue(hasDataProduct(updated.getDataProducts(), product.getId()));
    assertTrue(updated.getTags().stream().anyMatch(t -> "PII.Sensitive".equals(t.getTagFQN())));
  }

  private static final String ADD_SENSITIVE_TAG =
      "{\"op\":\"add\",\"path\":\"/tags/0\",\"value\":{\"tagFQN\":\"PII.Sensitive\","
          + "\"source\":\"Classification\",\"labelType\":\"Manual\",\"state\":\"Confirmed\"}}";

  /** The tag-only JSON patch the table page sends, on a table that inherits its domain. */
  @Test
  void test_tagOnlyPatchOnInheritedDomainAssetWithDataProduct(TestNamespace ns) throws Exception {
    Domain domain = createTestDomain(ns, "domain_tag_only");
    var schema = createSchemaWithDomain(ns, "schema_tag_only", domain);
    Table table = createChildTable(ns, "table_tag_only", schema, null);
    DataProduct product = createFinanceDataProduct(ns, "dp_tag_only", domain);
    String tableId = table.getId().toString();

    bulkAddAssets(
        product.getFullyQualifiedName(),
        new BulkAssets().withAssets(List.of(table.getEntityReference())));

    patchTable(tableId, "[" + ADD_SENSITIVE_TAG + "]");

    Table updated = SdkClients.adminClient().tables().get(tableId, "domains,dataProducts,tags");
    assertTrue(updated.getTags().stream().anyMatch(t -> "PII.Sensitive".equals(t.getTagFQN())));
    assertTrue(hasDataProduct(updated.getDataProducts(), product.getId()));
    assertTrue(
        updated.getDomains().stream().allMatch(d -> Boolean.TRUE.equals(d.getInherited())),
        "The tag patch must not store the inherited domain as the table's own");
  }

  /** A patch that drops the inherited domain must still be validated against it. */
  @Test
  void test_tagPatchDroppingInheritedDomainPassesDomainValidation(TestNamespace ns)
      throws Exception {
    Domain domain = createTestDomain(ns, "domain_drop_inherited");
    var schema = createSchemaWithDomain(ns, "schema_drop_inherited", domain);
    Table table = createChildTable(ns, "table_drop_inherited", schema, null);
    DataProduct product = createFinanceDataProduct(ns, "dp_drop_inherited", domain);
    String tableId = table.getId().toString();
    bulkAddAssets(
        product.getFullyQualifiedName(),
        new BulkAssets().withAssets(List.of(table.getEntityReference())));

    patchTable(tableId, "[{\"op\":\"remove\",\"path\":\"/domains/0\"}," + ADD_SENSITIVE_TAG + "]");

    Table updated = SdkClients.adminClient().tables().get(tableId, "domains,dataProducts,tags");
    assertTrue(updated.getTags().stream().anyMatch(t -> "PII.Sensitive".equals(t.getTagFQN())));
    assertTrue(hasDataProduct(updated.getDataProducts(), product.getId()));
    assertTrue(
        updated.getDomains().stream().allMatch(d -> Boolean.TRUE.equals(d.getInherited())),
        "The table must keep inheriting its schema's domain");
  }

  /** A PUT carrying a data product on a table that takes its domain from its schema. */
  @Test
  void test_putOfTableWithDataProductAndInheritedDomainPassesDomainValidation(TestNamespace ns) {
    Domain domain = createTestDomain(ns, "domain_put_inherited");
    var schema = createSchemaWithDomain(ns, "schema_put_inherited", domain);
    DataProduct product = createFinanceDataProduct(ns, "dp_put_inherited", domain);
    CreateTable request =
        new CreateTable()
            .withName(ns.prefix("table_put_inherited"))
            .withDatabaseSchema(schema.getFullyQualifiedName())
            .withDataProducts(List.of(product.getFullyQualifiedName()));

    Table created = SdkClients.adminClient().tables().createOrUpdate(request);
    Table updated =
        SdkClients.adminClient().tables().createOrUpdate(request.withDescription("updated by PUT"));

    assertEquals(created.getId(), updated.getId());
    Table stored =
        SdkClients.adminClient().tables().get(created.getId().toString(), "domains,dataProducts");
    assertEquals("updated by PUT", stored.getDescription());
    assertTrue(hasDataProduct(stored.getDataProducts(), product.getId()));
    assertTrue(
        stored.getDomains().stream().allMatch(d -> Boolean.TRUE.equals(d.getInherited())),
        "The PUT must not store the inherited domain as the table's own");
  }

  @Test
  void test_putOfTableWithDataProductFromAnotherDomainIsRejected(TestNamespace ns) {
    Domain domain = createTestDomain(ns, "domain_put_other");
    Domain other = createTestDomain(ns, "other_put_other");
    var schema = createSchemaWithDomain(ns, "schema_put_other", domain);
    DataProduct product = createFinanceDataProduct(ns, "dp_put_other", other);
    CreateTable request =
        new CreateTable()
            .withName(ns.prefix("table_put_other"))
            .withDatabaseSchema(schema.getFullyQualifiedName())
            .withDataProducts(List.of(product.getFullyQualifiedName()));

    InvalidRequestException rejected =
        assertThrows(
            InvalidRequestException.class,
            () -> SdkClients.adminClient().tables().createOrUpdate(request));
    assertTrue(
        rejected.getMessage().contains("Data Product Domain Validation"), rejected.getMessage());
  }

  /** A PUT that sends no domain keeps the table's own, so its data products are checked on it. */
  @Test
  void test_putWithoutDomainsChecksDataProductsAgainstTheStoredOwnDomain(TestNamespace ns)
      throws Exception {
    Domain own = createTestDomain(ns, "own_put_stored");
    Domain parent = createTestDomain(ns, "parent_put_stored");
    var schema = createSchemaWithDomain(ns, "schema_put_stored", parent);
    Table table = createChildTable(ns, "table_put_stored", schema, own);
    DataProduct ownProduct = createFinanceDataProduct(ns, "dp_put_stored_own", own);
    DataProduct parentProduct = createFinanceDataProduct(ns, "dp_put_stored_parent", parent);
    CreateTable put =
        new CreateTable()
            .withName(table.getName())
            .withDatabaseSchema(schema.getFullyQualifiedName());

    SdkClients.adminClient()
        .tables()
        .createOrUpdate(put.withDataProducts(List.of(ownProduct.getFullyQualifiedName())));
    InvalidRequestException rejected =
        assertThrows(
            InvalidRequestException.class,
            () ->
                SdkClients.adminClient()
                    .tables()
                    .createOrUpdate(
                        put.withDataProducts(List.of(parentProduct.getFullyQualifiedName()))));

    assertTrue(
        rejected.getMessage().contains("Data Product Domain Validation"), rejected.getMessage());
    Table stored =
        SdkClients.adminClient().tables().get(table.getId().toString(), "domains,dataProducts");
    assertEquals(List.of(own.getId()), stored.getDomains().stream().map(d -> d.getId()).toList());
    assertTrue(hasDataProduct(stored.getDataProducts(), ownProduct.getId()));
    assertFalse(hasDataProduct(stored.getDataProducts(), parentProduct.getId()));
  }

  /** A bulk PUT of an existing table is checked per item against its inherited domain. */
  @Test
  void test_bulkPutChecksDataProductsAgainstTheInheritedDomain(TestNamespace ns) throws Exception {
    Domain domain = createTestDomain(ns, "domain_bulk_put");
    Domain other = createTestDomain(ns, "other_bulk_put");
    var schema = createSchemaWithDomain(ns, "schema_bulk_put", domain);
    Table table = createChildTable(ns, "table_bulk_put", schema, null);
    DataProduct sameProduct = createFinanceDataProduct(ns, "dp_bulk_put_same", domain);
    DataProduct otherProduct = createFinanceDataProduct(ns, "dp_bulk_put_other", other);

    BulkOperationResult rejected =
        SdkClients.adminClient()
            .tables()
            .bulkCreateOrUpdate(
                List.of(
                    new CreateTable()
                        .withName(table.getName())
                        .withDatabaseSchema(schema.getFullyQualifiedName())
                        .withDataProducts(List.of(otherProduct.getFullyQualifiedName()))));
    Table afterRejected =
        SdkClients.adminClient().tables().get(table.getId().toString(), "dataProducts");
    BulkOperationResult accepted =
        SdkClients.adminClient()
            .tables()
            .bulkCreateOrUpdate(
                List.of(
                    new CreateTable()
                        .withName(table.getName())
                        .withDatabaseSchema(schema.getFullyQualifiedName())
                        .withDataProducts(List.of(sameProduct.getFullyQualifiedName()))));

    assertEquals(1, rejected.getNumberOfRowsFailed(), JsonUtils.pojoToJson(rejected));
    assertTrue(
        JsonUtils.pojoToJson(rejected).contains("Data Product Domain Validation"),
        JsonUtils.pojoToJson(rejected));
    assertFalse(hasDataProduct(afterRejected.getDataProducts(), otherProduct.getId()));
    assertEquals(0, accepted.getNumberOfRowsFailed(), JsonUtils.pojoToJson(accepted));
    Table stored = SdkClients.adminClient().tables().get(table.getId().toString(), "dataProducts");
    assertTrue(hasDataProduct(stored.getDataProducts(), sameProduct.getId()));
  }

  /** A bulk PUT the rules reject leaves a soft-deleted table deleted, as a single PUT does. */
  @Test
  void test_bulkPutRejectedByTheRulesDoesNotRestoreADeletedTable(TestNamespace ns)
      throws Exception {
    Domain domain = createTestDomain(ns, "domain_bulk_restore");
    Domain other = createTestDomain(ns, "other_bulk_restore");
    var schema = createSchemaWithDomain(ns, "schema_bulk_restore", domain);
    Table table = createChildTable(ns, "table_bulk_restore", schema, null);
    DataProduct otherProduct = createFinanceDataProduct(ns, "dp_bulk_restore_other", other);
    SdkClients.adminClient()
        .tables()
        .delete(table.getId().toString(), Map.of("hardDelete", "false"));

    BulkOperationResult rejected =
        SdkClients.adminClient()
            .tables()
            .bulkCreateOrUpdate(
                List.of(
                    new CreateTable()
                        .withName(table.getName())
                        .withDatabaseSchema(schema.getFullyQualifiedName())
                        .withDataProducts(List.of(otherProduct.getFullyQualifiedName()))));

    assertEquals(1, rejected.getNumberOfRowsFailed(), JsonUtils.pojoToJson(rejected));
    Table stored =
        SdkClients.adminClient().tables().get(table.getId().toString(), "dataProducts", "all");
    assertTrue(Boolean.TRUE.equals(stored.getDeleted()), "The rejected item must stay deleted");
    assertFalse(hasDataProduct(stored.getDataProducts(), otherProduct.getId()));
  }

  /** Inheriting owners onto the patched copy must not store the schema's owner on the table. */
  @Test
  void test_removingDirectOwnerFallsBackToInheritedOwnerWithoutStoringIt(TestNamespace ns)
      throws Exception {
    CreateDatabaseSchema createSchema =
        new CreateDatabaseSchema()
            .withName(ns.prefix("schema_owner_fallback"))
            .withDatabase(
                getOrCreateDatabase(ns, getOrCreateDatabaseService(ns).getFullyQualifiedName())
                    .getFullyQualifiedName())
            .withOwners(List.of(testUser2().getEntityReference()));
    var schema = SdkClients.adminClient().databaseSchemas().create(createSchema);
    Table table =
        SdkClients.adminClient()
            .tables()
            .create(
                new CreateTable()
                    .withName(ns.prefix("table_owner_fallback"))
                    .withDatabaseSchema(schema.getFullyQualifiedName())
                    .withOwners(List.of(testUser3().getEntityReference())));
    String tableId = table.getId().toString();

    patchTable(tableId, "[{\"op\":\"remove\",\"path\":\"/owners/0\"}]");

    Table updated = SdkClients.adminClient().tables().get(tableId, "owners");
    assertEquals(1, updated.getOwners().size());
    assertEquals(testUser2().getId(), updated.getOwners().getFirst().getId());
    assertTrue(
        Boolean.TRUE.equals(updated.getOwners().getFirst().getInherited()),
        "The schema's owner must stay inherited, not be stored as the table's own owner");
    assertTrue(
        listOrEmpty(updated.getChangeDescription().getFieldsAdded()).stream()
            .noneMatch(f -> "owners".equals(f.getName())),
        "Removing the direct owner must not record the inherited owner as added");
  }

  private static String refJson(UUID id, String type) {
    return "{\"id\":\"" + id + "\",\"type\":\"" + type + "\"}";
  }

  private static void patchTable(String tableId, String patch) throws Exception {
    SdkClients.adminClient().tables().patch(tableId, new ObjectMapper().readTree(patch));
  }

  private DataProduct createFinanceDataProduct(TestNamespace ns, String suffix, Domain finance) {
    return createEntity(
        new CreateDataProduct()
            .withName(ns.prefix(suffix))
            .withDescription("Data product in finance")
            .withDomains(List.of(finance.getFullyQualifiedName())));
  }

  private void moveDataProductDomain(DataProduct dataProduct, Domain targetDomain) {
    DataProduct current =
        SdkClients.adminClient().dataProducts().get(dataProduct.getId().toString(), "domains");
    current.setDomains(List.of(targetDomain.getEntityReference()));
    SdkClients.adminClient().dataProducts().update(current.getId().toString(), current);
  }

  private boolean hasDataProduct(List<EntityReference> dataProducts, UUID dataProductId) {
    return dataProducts != null
        && dataProducts.stream().anyMatch(dp -> dp.getId().equals(dataProductId));
  }

  @Test
  @org.junit.jupiter.api.Disabled(
      "Requires modifying system settings - EntityRulesUtil.toggleRule not working via API")
  void test_getDataProductAssetsAPI(TestNamespace ns) throws Exception {
    String domainValidationRule = "Data Product Domain Validation";
    EntityRulesUtil.toggleRule(SdkClients.adminClient(), domainValidationRule, false);

    try {
      Domain domain = getOrCreateDomain(ns);
      CreateDataProduct create =
          new CreateDataProduct()
              .withName(ns.prefix("dp_assets_api"))
              .withDescription("Data product for assets API test")
              .withDomains(List.of(domain.getFullyQualifiedName()));
      DataProduct dataProduct = createEntity(create);

      Table table1 = createTestTable(ns, "assets_table1", domain);
      Table table2 = createTestTable(ns, "assets_table2", domain);
      Table table3 = createTestTable(ns, "assets_table3", domain);

      BulkAssets bulkAssets =
          new BulkAssets()
              .withAssets(List.of(table1.getEntityReference(), table2.getEntityReference()));
      bulkAddAssets(dataProduct.getFullyQualifiedName(), bulkAssets);

      ResultList<EntityReference> assets = getAssets(dataProduct.getId(), 10, 0);
      assertEquals(2, assets.getPaging().getTotal());
      assertEquals(2, assets.getData().size());
      assertTrue(assets.getData().stream().anyMatch(a -> a.getId().equals(table1.getId())));
      assertTrue(assets.getData().stream().anyMatch(a -> a.getId().equals(table2.getId())));

      ResultList<EntityReference> assetsByName =
          getAssetsByName(dataProduct.getFullyQualifiedName(), 10, 0);
      assertEquals(2, assetsByName.getPaging().getTotal());
      assertEquals(2, assetsByName.getData().size());

      ResultList<EntityReference> page1 = getAssets(dataProduct.getId(), 1, 0);
      assertEquals(2, page1.getPaging().getTotal());
      assertEquals(1, page1.getData().size());

      ResultList<EntityReference> page2 = getAssets(dataProduct.getId(), 1, 1);
      assertEquals(2, page2.getPaging().getTotal());
      assertEquals(1, page2.getData().size());
      assertNotEquals(page1.getData().get(0).getId(), page2.getData().get(0).getId());

      BulkAssets addTable3 = new BulkAssets().withAssets(List.of(table3.getEntityReference()));
      bulkAddAssets(dataProduct.getFullyQualifiedName(), addTable3);

      ResultList<EntityReference> allAssets = getAssets(dataProduct.getId(), 100, 0);
      assertEquals(3, allAssets.getPaging().getTotal());
      assertEquals(3, allAssets.getData().size());

      BulkAssets removeTable1 = new BulkAssets().withAssets(List.of(table1.getEntityReference()));
      bulkRemoveAssets(dataProduct.getFullyQualifiedName(), removeTable1);

      assets = getAssets(dataProduct.getId(), 100, 0);
      assertEquals(2, assets.getPaging().getTotal());
      assertEquals(2, assets.getData().size());
      assertTrue(assets.getData().stream().noneMatch(a -> a.getId().equals(table1.getId())));
      assertTrue(assets.getData().stream().anyMatch(a -> a.getId().equals(table2.getId())));
      assertTrue(assets.getData().stream().anyMatch(a -> a.getId().equals(table3.getId())));

      page1 = getAssets(dataProduct.getId(), 1, 0);
      assertEquals(2, page1.getPaging().getTotal());
      assertEquals(1, page1.getData().size());

      page2 = getAssets(dataProduct.getId(), 1, 1);
      assertEquals(2, page2.getPaging().getTotal());
      assertEquals(1, page2.getData().size());
      assertNotEquals(page1.getData().get(0).getId(), page2.getData().get(0).getId());

      BulkAssets removeRemaining =
          new BulkAssets()
              .withAssets(List.of(table2.getEntityReference(), table3.getEntityReference()));
      bulkRemoveAssets(dataProduct.getFullyQualifiedName(), removeRemaining);

      assets = getAssets(dataProduct.getId(), 100, 0);
      assertEquals(0, assets.getPaging().getTotal());
      assertEquals(0, assets.getData().size());
    } finally {
      EntityRulesUtil.toggleRule(SdkClients.adminClient(), domainValidationRule, true);
    }
  }

  @Test
  @org.junit.jupiter.api.Disabled(
      "Requires modifying system settings - EntityRulesUtil.toggleRule not working via API")
  void test_getAllDataProductsWithAssetsCount(TestNamespace ns) throws Exception {
    String domainValidationRule = "Data Product Domain Validation";
    EntityRulesUtil.toggleRule(SdkClients.adminClient(), domainValidationRule, false);

    try {
      Domain domain = createTestDomain(ns, "count_domain");

      DataProduct dataProduct1 =
          createEntity(
              new CreateDataProduct()
                  .withName(ns.prefix("dp_count1"))
                  .withDescription("Product 1 for count")
                  .withDomains(List.of(domain.getFullyQualifiedName())));
      DataProduct dataProduct2 =
          createEntity(
              new CreateDataProduct()
                  .withName(ns.prefix("dp_count2"))
                  .withDescription("Product 2 for count")
                  .withDomains(List.of(domain.getFullyQualifiedName())));

      Table table1 = createTestTable(ns, "count_table1", domain);
      Table table2 = createTestTable(ns, "count_table2", domain);
      Table table3 = createTestTable(ns, "count_table3", domain);

      bulkAddAssets(
          dataProduct1.getFullyQualifiedName(),
          new BulkAssets()
              .withAssets(List.of(table1.getEntityReference(), table2.getEntityReference())));
      bulkAddAssets(
          dataProduct2.getFullyQualifiedName(),
          new BulkAssets().withAssets(List.of(table3.getEntityReference())));

      Map<String, Integer> assetsCount = getAllDataProductsWithAssetsCount();

      assertNotNull(assetsCount);
      assertTrue(assetsCount.containsKey(dataProduct1.getFullyQualifiedName()));
      assertTrue(assetsCount.containsKey(dataProduct2.getFullyQualifiedName()));
      assertEquals(2, assetsCount.get(dataProduct1.getFullyQualifiedName()));
      assertEquals(1, assetsCount.get(dataProduct2.getFullyQualifiedName()));
    } finally {
      EntityRulesUtil.toggleRule(SdkClients.adminClient(), domainValidationRule, true);
    }
  }

  private Domain createTestDomain(TestNamespace ns, String suffix) {
    CreateDomain createDomain =
        new CreateDomain()
            .withName(ns.prefix(suffix))
            .withDescription("Test domain " + suffix)
            .withDomainType(DomainType.AGGREGATE);
    return SdkClients.adminClient().domains().create(createDomain);
  }

  private Table createTestTable(TestNamespace ns, String suffix, Domain domain) {
    DatabaseService service = getOrCreateDatabaseService(ns);
    org.openmetadata.schema.entity.data.Database database =
        getOrCreateDatabase(ns, service.getFullyQualifiedName());
    org.openmetadata.schema.entity.data.DatabaseSchema schema =
        getOrCreateDatabaseSchema(ns, database.getFullyQualifiedName());

    CreateTable createTable =
        new CreateTable()
            .withName(ns.prefix(suffix))
            .withDatabaseSchema(schema.getFullyQualifiedName())
            .withDomains(List.of(domain.getFullyQualifiedName()));
    return SdkClients.adminClient().tables().create(createTable);
  }

  private org.openmetadata.schema.entity.data.DatabaseSchema createSchemaWithDomain(
      TestNamespace ns, String suffix, Domain domain) {
    DatabaseService service = getOrCreateDatabaseService(ns);
    org.openmetadata.schema.entity.data.Database database =
        getOrCreateDatabase(ns, service.getFullyQualifiedName());
    org.openmetadata.schema.api.data.CreateDatabaseSchema create =
        new org.openmetadata.schema.api.data.CreateDatabaseSchema()
            .withName(ns.prefix(suffix))
            .withDatabase(database.getFullyQualifiedName())
            .withDomains(List.of(domain.getFullyQualifiedName()));
    return SdkClients.adminClient().databaseSchemas().create(create);
  }

  private Table createChildTable(
      TestNamespace ns,
      String suffix,
      org.openmetadata.schema.entity.data.DatabaseSchema schema,
      Domain domain) {
    CreateTable createTable =
        new CreateTable()
            .withName(ns.prefix(suffix))
            .withDatabaseSchema(schema.getFullyQualifiedName());
    if (domain != null) {
      createTable.withDomains(List.of(domain.getFullyQualifiedName()));
    }
    return SdkClients.adminClient().tables().create(createTable);
  }

  private Dashboard createTestDashboard(TestNamespace ns, String suffix, Domain domain) {
    DashboardService service = DashboardServiceTestFactory.createMetabase(ns);

    CreateDashboard createDashboard =
        new CreateDashboard()
            .withName(ns.prefix(suffix))
            .withService(service.getFullyQualifiedName())
            .withDomains(List.of(domain.getFullyQualifiedName()));
    return SdkClients.adminClient().dashboards().create(createDashboard);
  }

  private Topic createTestTopic(TestNamespace ns, String suffix, Domain domain) {
    MessagingService service = MessagingServiceTestFactory.createKafka(ns);

    CreateTopic createTopic =
        new CreateTopic()
            .withName(ns.prefix(suffix))
            .withService(service.getFullyQualifiedName())
            .withPartitions(1)
            .withDomains(List.of(domain.getFullyQualifiedName()));
    return SdkClients.adminClient().topics().create(createTopic);
  }

  private org.openmetadata.schema.entity.data.DatabaseSchema getOrCreateDatabaseSchema(
      TestNamespace ns, String databaseFqn) {
    String schemaName = ns.prefix("schema");
    try {
      return SdkClients.adminClient().databaseSchemas().getByName(databaseFqn + "." + schemaName);
    } catch (Exception e) {
      org.openmetadata.schema.api.data.CreateDatabaseSchema create =
          new org.openmetadata.schema.api.data.CreateDatabaseSchema()
              .withName(schemaName)
              .withDatabase(databaseFqn);
      return SdkClients.adminClient().databaseSchemas().create(create);
    }
  }

  private DatabaseService getOrCreateDatabaseService(TestNamespace ns) {
    String serviceName = ns.prefix("service");
    try {
      return SdkClients.adminClient().databaseServices().getByName(serviceName);
    } catch (Exception e) {
      MysqlConnection connection =
          new MysqlConnection()
              .withHostPort("localhost:3306")
              .withUsername("test")
              .withAuthType(new basicAuth().withPassword("test"));

      CreateDatabaseService create =
          new CreateDatabaseService()
              .withName(serviceName)
              .withServiceType(CreateDatabaseService.DatabaseServiceType.Mysql)
              .withConnection(
                  new org.openmetadata.schema.api.services.DatabaseConnection()
                      .withConfig(connection));
      return SdkClients.adminClient().databaseServices().create(create);
    }
  }

  private org.openmetadata.schema.entity.data.Database getOrCreateDatabase(
      TestNamespace ns, String serviceFqn) {
    String dbName = ns.prefix("database");
    try {
      return SdkClients.adminClient().databases().getByName(serviceFqn + "." + dbName);
    } catch (Exception e) {
      org.openmetadata.schema.api.data.CreateDatabase create =
          new org.openmetadata.schema.api.data.CreateDatabase()
              .withName(dbName)
              .withService(serviceFqn);
      return SdkClients.adminClient().databases().create(create);
    }
  }

  private void bulkAddAssets(String dataProductName, BulkAssets request) throws Exception {
    String path = "/v1/dataProducts/" + dataProductName + "/assets/add";
    SdkClients.adminClient().getHttpClient().execute(HttpMethod.PUT, path, request, Void.class);
  }

  private void bulkRemoveAssets(String dataProductName, BulkAssets request) throws Exception {
    String path = "/v1/dataProducts/" + dataProductName + "/assets/remove";
    SdkClients.adminClient().getHttpClient().execute(HttpMethod.PUT, path, request, Void.class);
  }

  private BulkOperationResult bulkAddAssetsWithResult(String dataProductName, BulkAssets request)
      throws Exception {
    String path = "/v1/dataProducts/" + dataProductName + "/assets/add";
    return SdkClients.adminClient()
        .getHttpClient()
        .execute(HttpMethod.PUT, path, request, BulkOperationResult.class);
  }

  private BulkOperationResult bulkRemoveAssetsWithResult(String dataProductName, BulkAssets request)
      throws Exception {
    String path = "/v1/dataProducts/" + dataProductName + "/assets/remove";
    return SdkClients.adminClient()
        .getHttpClient()
        .execute(HttpMethod.PUT, path, request, BulkOperationResult.class);
  }

  private ResultList<EntityReference> getAssets(UUID id, int limit, int offset) throws Exception {
    String path = "/v1/dataProducts/" + id + "/assets?limit=" + limit + "&offset=" + offset;
    String responseJson =
        SdkClients.adminClient().getHttpClient().executeForString(HttpMethod.GET, path, null, null);
    return JsonUtils.readValue(responseJson, new TypeReference<ResultList<EntityReference>>() {});
  }

  private ResultList<EntityReference> getAssetsByName(String name, int limit, int offset)
      throws Exception {
    String path = "/v1/dataProducts/name/" + name + "/assets?limit=" + limit + "&offset=" + offset;
    String responseJson =
        SdkClients.adminClient().getHttpClient().executeForString(HttpMethod.GET, path, null, null);
    return JsonUtils.readValue(responseJson, new TypeReference<ResultList<EntityReference>>() {});
  }

  private Map<String, Integer> getAllDataProductsWithAssetsCount() throws Exception {
    String path = "/v1/dataProducts/assets/counts";
    String responseJson =
        SdkClients.adminClient().getHttpClient().executeForString(HttpMethod.GET, path, null, null);
    return JsonUtils.readValue(responseJson, new TypeReference<Map<String, Integer>>() {});
  }

  private List<EntityReference> getEntityReferencesFromSearchIndex(
      UUID entityId, String indexName, String fieldName) throws Exception {
    String query = "id:" + entityId.toString();
    String searchResponse =
        SdkClients.adminClient().search().query(query).index(indexName).execute();

    JsonNode root = JsonUtils.readTree(searchResponse);
    JsonNode fieldNode = root.path("hits").path("hits").path(0).path("_source").path(fieldName);

    if (fieldNode.isMissingNode() || !fieldNode.isArray()) {
      return null;
    }

    return JsonUtils.readObjects(fieldNode.toString(), EntityReference.class);
  }

  private void assertSingleSearchDomain(UUID tableId, Domain expected, String message)
      throws Exception {
    assertSingleSearchDomain(tableId, expected, message, "table_search_index");
  }

  private void assertSingleSearchDomain(
      UUID entityId, Domain expected, String message, String indexName) throws Exception {
    List<EntityReference> searchDomains =
        getEntityReferencesFromSearchIndex(entityId, indexName, "domains");
    assertNotNull(searchDomains, message);
    assertEquals(1, searchDomains.size(), message);
    assertEquals(expected.getId(), searchDomains.getFirst().getId(), message);
  }

  private org.openmetadata.schema.entity.data.Database createDatabaseWithDomain(
      TestNamespace ns, String suffix, Domain domain) {
    DatabaseService service = getOrCreateDatabaseService(ns);
    org.openmetadata.schema.api.data.CreateDatabase create =
        new org.openmetadata.schema.api.data.CreateDatabase()
            .withName(ns.prefix(suffix))
            .withService(service.getFullyQualifiedName())
            .withDomains(List.of(domain.getFullyQualifiedName()));
    return SdkClients.adminClient().databases().create(create);
  }

  private org.openmetadata.schema.entity.data.DatabaseSchema createSchemaUnderDatabase(
      TestNamespace ns, String suffix, org.openmetadata.schema.entity.data.Database database) {
    org.openmetadata.schema.api.data.CreateDatabaseSchema create =
        new org.openmetadata.schema.api.data.CreateDatabaseSchema()
            .withName(ns.prefix(suffix))
            .withDatabase(database.getFullyQualifiedName());
    return SdkClients.adminClient().databaseSchemas().create(create);
  }

  // ===================================================================
  // RENAME + CONSOLIDATION TESTS
  // Tests that verify assets are preserved when:
  // 1. DataProduct is renamed
  // 2. Another field is updated within the same session (triggering consolidation)
  // ===================================================================

  @Test
  void test_renameDataProduct(TestNamespace ns) {
    Domain domain = getOrCreateDomain(ns);

    CreateDataProduct create =
        new CreateDataProduct()
            .withName(ns.prefix("dp_rename"))
            .withDescription("Data product for rename test")
            .withDomains(List.of(domain.getFullyQualifiedName()));
    DataProduct dataProduct = createEntity(create);

    String oldName = dataProduct.getName();
    String oldFqn = dataProduct.getFullyQualifiedName();
    String newName = "renamed-" + oldName;

    dataProduct.setName(newName);
    DataProduct renamed = patchEntity(dataProduct.getId().toString(), dataProduct);

    assertEquals(newName, renamed.getName());
    assertNotEquals(oldFqn, renamed.getFullyQualifiedName());

    DataProduct fetched = getEntityByName(renamed.getFullyQualifiedName());
    assertEquals(newName, fetched.getName());
  }

  @Test
  void test_renameDataProductWithAssets(TestNamespace ns) throws Exception {
    Domain domain = getOrCreateDomain(ns);
    CreateDataProduct create =
        new CreateDataProduct()
            .withName(ns.prefix("dp_rename_assets"))
            .withDescription("Data product for rename with assets test")
            .withDomains(List.of(domain.getFullyQualifiedName()));
    DataProduct dataProduct = createEntity(create);

    Table table = createTestTable(ns, "rename_table", domain);
    BulkAssets addTable = new BulkAssets().withAssets(List.of(table.getEntityReference()));
    bulkAddAssets(dataProduct.getFullyQualifiedName(), addTable);

    // Wait for asset to be added (may be async)
    UUID dataProductId = dataProduct.getId();
    Awaitility.await("Wait for asset to be added before rename")
        .pollDelay(Duration.ofMillis(100))
        .pollInterval(Duration.ofMillis(500))
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(
            () -> {
              ResultList<EntityReference> assets = getAssets(dataProductId, 10, 0);
              assertEquals(1, assets.getPaging().getTotal(), "Should have 1 asset before rename");
            });

    String oldName = dataProduct.getName();
    String newName = "renamed-" + oldName;

    dataProduct.setName(newName);
    DataProduct renamed = patchEntity(dataProduct.getId().toString(), dataProduct);
    assertEquals(newName, renamed.getName());

    // Wait for assets to be properly reflected after rename (may involve async processing)
    UUID renamedId = renamed.getId();
    UUID tableId = table.getId();
    Awaitility.await("Wait for asset to be present after rename")
        .pollDelay(Duration.ofMillis(100))
        .pollInterval(Duration.ofMillis(500))
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(
            () -> {
              ResultList<EntityReference> assets = getAssets(renamedId, 10, 0);
              assertEquals(
                  1, assets.getPaging().getTotal(), "Should still have 1 asset after rename");
              assertEquals(tableId, assets.getData().get(0).getId());
            });
  }

  /**
   * Test that reproduces the consolidation bug when:
   * 1. DataProduct is renamed
   * 2. Another field (description) is updated within the same session
   *
   * The consolidation logic would revert to the previous version which has the OLD name/FQN,
   * potentially causing asset relationships to be lost.
   *
   * Fix: Skip consolidation when name has changed.
   */
  @Test
  void test_renameAndUpdateDescriptionPreservesAssets(TestNamespace ns) throws Exception {
    Domain domain = getOrCreateDomain(ns);
    CreateDataProduct create =
        new CreateDataProduct()
            .withName(ns.prefix("dp_rename_consolidate"))
            .withDescription("Initial description")
            .withDomains(List.of(domain.getFullyQualifiedName()));
    DataProduct dataProduct = createEntity(create);

    Table table = createTestTable(ns, "consolidate_table", domain);
    BulkAssets addTable = new BulkAssets().withAssets(List.of(table.getEntityReference()));
    bulkAddAssets(dataProduct.getFullyQualifiedName(), addTable);

    // Wait for asset to be added (may be async)
    UUID dataProductId = dataProduct.getId();
    Awaitility.await("Wait for asset to be added before rename")
        .pollDelay(Duration.ofMillis(100))
        .pollInterval(Duration.ofMillis(500))
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(
            () -> {
              ResultList<EntityReference> assets = getAssets(dataProductId, 10, 0);
              assertEquals(1, assets.getPaging().getTotal(), "Should have 1 asset before rename");
            });

    String oldName = dataProduct.getName();
    String newName = "renamed-" + oldName;
    dataProduct.setName(newName);
    DataProduct renamed = patchEntity(dataProduct.getId().toString(), dataProduct);
    assertEquals(newName, renamed.getName());

    // Wait for assets to be properly reflected after rename
    UUID renamedId = renamed.getId();
    UUID tableId = table.getId();
    Awaitility.await("Wait for asset to be present after rename")
        .pollDelay(Duration.ofMillis(100))
        .pollInterval(Duration.ofMillis(500))
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(
            () -> {
              ResultList<EntityReference> assets = getAssets(renamedId, 10, 0);
              assertEquals(1, assets.getPaging().getTotal(), "Should have 1 asset after rename");
            });

    renamed.setDescription("Updated description after rename");
    DataProduct afterDescUpdate = patchEntity(renamed.getId().toString(), renamed);
    assertEquals("Updated description after rename", afterDescUpdate.getDescription());

    // Wait for assets after description update and consolidation
    UUID afterDescUpdateId = afterDescUpdate.getId();
    Awaitility.await("Wait for asset after consolidation")
        .pollDelay(Duration.ofMillis(100))
        .pollInterval(Duration.ofMillis(500))
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(
            () -> {
              ResultList<EntityReference> assets = getAssets(afterDescUpdateId, 10, 0);
              assertEquals(
                  1,
                  assets.getPaging().getTotal(),
                  "CRITICAL: Assets should still be present after rename + description update consolidation");
              assertEquals(
                  tableId,
                  assets.getData().get(0).getId(),
                  "Asset should be the same table after consolidation");
            });

    Table tableWithDataProducts =
        SdkClients.adminClient().tables().get(table.getId().toString(), "dataProducts");
    assertNotNull(tableWithDataProducts.getDataProducts());
    assertEquals(1, tableWithDataProducts.getDataProducts().size());
    assertEquals(
        afterDescUpdate.getFullyQualifiedName(),
        tableWithDataProducts.getDataProducts().get(0).getFullyQualifiedName(),
        "Table's dataProducts reference should have updated FQN after consolidation");
  }

  @Test
  void test_renameThenAddTagsPreservesAssets(final TestNamespace ns) throws Exception {
    final String tagFqn = personalDataTagLabel().getTagFQN();
    final DataProduct updated =
        renameThenUpdatePreservesAssets(
            ns, "dp_rename_tags", dp -> dp.setTags(List.of(personalDataTagLabel())));
    final DataProduct fetched = getEntityWithFields(updated.getId().toString(), "tags");
    assertTrue(fetched.getTags().stream().anyMatch(tag -> tagFqn.equals(tag.getTagFQN())));
  }

  @Test
  void test_renameThenChangeOwnerPreservesAssets(final TestNamespace ns) throws Exception {
    final DataProduct updated =
        renameThenUpdatePreservesAssets(
            ns, "dp_rename_owner", dp -> dp.setOwners(List.of(testUser2Ref())));
    final DataProduct fetched = getEntityWithFields(updated.getId().toString(), "owners");
    assertEquals(
        List.of(testUser2Ref().getId()),
        fetched.getOwners().stream().map(EntityReference::getId).toList());
  }

  /**
   * Renames a data product holding one table, applies {@code update} in the same session, and
   * asserts the table is still its only asset and points at the renamed FQN.
   */
  private DataProduct renameThenUpdatePreservesAssets(
      final TestNamespace ns, final String name, final Consumer<DataProduct> update)
      throws Exception {
    final Domain domain = getOrCreateDomain(ns);
    final DataProduct dataProduct = createDataProductInDomain(ns.prefix(name), domain);
    final Table table = createTestTable(ns, name + "_table", domain);
    bulkAddAssets(
        dataProduct.getFullyQualifiedName(),
        new BulkAssets().withAssets(List.of(table.getEntityReference())));
    awaitOnlyAsset(dataProduct.getId(), table.getId());

    dataProduct.setName("renamed-" + dataProduct.getName());
    final DataProduct renamed = patchEntity(dataProduct.getId().toString(), dataProduct);
    update.accept(renamed);
    final DataProduct updated = patchEntity(renamed.getId().toString(), renamed);

    assertEquals(dataProduct.getName(), updated.getName());
    awaitOnlyAsset(updated.getId(), table.getId());
    assertTablePointsAt(table, updated);
    return updated;
  }

  private DataProduct createDataProductInDomain(final String name, final Domain domain) {
    return createEntity(
        new CreateDataProduct()
            .withName(name)
            .withDescription("Rename consolidation")
            .withDomains(List.of(domain.getFullyQualifiedName())));
  }

  private void assertTablePointsAt(final Table table, final DataProduct dataProduct) {
    final Table tableWithDataProducts =
        SdkClients.adminClient().tables().get(table.getId().toString(), "dataProducts");
    assertEquals(
        List.of(dataProduct.getFullyQualifiedName()),
        tableWithDataProducts.getDataProducts().stream()
            .map(EntityReference::getFullyQualifiedName)
            .toList());
  }

  private void awaitOnlyAsset(final UUID dataProductId, final UUID assetId) {
    Awaitility.await("data product " + dataProductId + " holds only " + assetId)
        .pollInterval(Duration.ofMillis(500))
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(
            () -> {
              final ResultList<EntityReference> assets = getAssets(dataProductId, 10, 0);
              assertEquals(
                  List.of(assetId), assets.getData().stream().map(EntityReference::getId).toList());
            });
  }

  /**
   * Test multiple renames followed by updates within the same session.
   * This is a more complex scenario that tests the robustness of the consolidation fix.
   */
  @Test
  void test_multipleRenamesWithUpdatesPreservesAssets(TestNamespace ns) throws Exception {
    Domain domain = getOrCreateDomain(ns);
    CreateDataProduct create =
        new CreateDataProduct()
            .withName(ns.prefix("dp_multi_rename"))
            .withDescription("Initial description")
            .withDomains(List.of(domain.getFullyQualifiedName()));
    DataProduct dataProduct = createEntity(create);

    Table table = createTestTable(ns, "multi_rename_table", domain);
    BulkAssets addTable = new BulkAssets().withAssets(List.of(table.getEntityReference()));
    bulkAddAssets(dataProduct.getFullyQualifiedName(), addTable);

    // Wait for asset to be added (may be async)
    UUID dataProductId = dataProduct.getId();
    Awaitility.await("Wait for asset to be added")
        .pollDelay(Duration.ofMillis(100))
        .pollInterval(Duration.ofMillis(500))
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(
            () -> {
              ResultList<EntityReference> assets = getAssets(dataProductId, 10, 0);
              assertEquals(1, assets.getPaging().getTotal());
            });

    String[] names = {"renamed-first", "renamed-second", "renamed-third"};

    for (int i = 0; i < names.length; i++) {
      String newName = names[i] + "-" + UUID.randomUUID().toString().substring(0, 8);

      dataProduct.setName(newName);
      dataProduct = patchEntity(dataProduct.getId().toString(), dataProduct);
      assertEquals(newName, dataProduct.getName());

      final UUID dpId = dataProduct.getId();
      final int iteration = i + 1;
      Awaitility.await("Wait for assets after rename " + iteration)
          .pollDelay(Duration.ofMillis(100))
          .pollInterval(Duration.ofMillis(500))
          .atMost(Duration.ofSeconds(30))
          .untilAsserted(
              () -> {
                ResultList<EntityReference> a = getAssets(dpId, 10, 0);
                assertEquals(
                    1,
                    a.getPaging().getTotal(),
                    "Assets should be preserved immediately after rename " + iteration);
              });

      dataProduct.setDescription("Description after rename " + iteration);
      dataProduct = patchEntity(dataProduct.getId().toString(), dataProduct);

      Awaitility.await("Wait for assets after rename + update " + iteration)
          .pollDelay(Duration.ofMillis(100))
          .pollInterval(Duration.ofMillis(500))
          .atMost(Duration.ofSeconds(30))
          .untilAsserted(
              () -> {
                ResultList<EntityReference> a = getAssets(dpId, 10, 0);
                assertEquals(
                    1,
                    a.getPaging().getTotal(),
                    "Assets should be preserved after rename + update iteration " + iteration);
              });
    }

    Table tableWithDataProducts =
        SdkClients.adminClient().tables().get(table.getId().toString(), "dataProducts");
    assertNotNull(tableWithDataProducts.getDataProducts());
    assertEquals(1, tableWithDataProducts.getDataProducts().size());
    assertEquals(
        dataProduct.getFullyQualifiedName(),
        tableWithDataProducts.getDataProducts().get(0).getFullyQualifiedName());
  }

  // ===================================================================
  // DOMAIN CHANGE TESTS
  // Tests that verify domain change works correctly including:
  // 1. Basic domain change (no assets)
  // 2. Domain change with asset migration
  // 3. Domain change for input/output ports
  // ===================================================================

  @Test
  void test_changeDataProductDomain_noAssets(TestNamespace ns) {
    // Create two domains
    Domain domain1 = createTestDomain(ns, "domain_change_1");
    Domain domain2 = createTestDomain(ns, "domain_change_2");

    // Create data product in domain1
    CreateDataProduct create =
        new CreateDataProduct()
            .withName(ns.prefix("dp_domain_change"))
            .withDescription("Data product for domain change test")
            .withDomains(List.of(domain1.getFullyQualifiedName()));
    DataProduct dataProduct = createEntity(create);

    // Verify initial domain
    assertEquals(1, dataProduct.getDomains().size());
    assertEquals(domain1.getId(), dataProduct.getDomains().get(0).getId());

    // Change domain to domain2
    dataProduct.setDomains(List.of(domain2.getEntityReference()));
    DataProduct updated = patchEntity(dataProduct.getId().toString(), dataProduct);

    // Verify domain changed
    assertEquals(1, updated.getDomains().size());
    assertEquals(domain2.getId(), updated.getDomains().get(0).getId());

    // Fetch fresh and verify
    DataProduct fetched =
        SdkClients.adminClient().dataProducts().get(updated.getId().toString(), "domains");
    assertEquals(1, fetched.getDomains().size());
    assertEquals(domain2.getId(), fetched.getDomains().get(0).getId());
  }

  @Test
  void test_changeDataProductDomain_thenDeleteOriginalDomain_preservesDataProduct(
      TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Domain domain1 = createTestDomain(ns, "domain_delete_original_1");
    Domain domain2 = createTestDomain(ns, "domain_delete_original_2");

    DataProduct dataProduct =
        createEntity(
            new CreateDataProduct()
                .withName(ns.prefix("dp_delete_original_domain"))
                .withDescription("Data product moved before original domain deletion")
                .withDomains(List.of(domain1.getFullyQualifiedName())));

    dataProduct.setDomains(List.of(domain2.getEntityReference()));
    DataProduct updated = patchEntity(dataProduct.getId().toString(), dataProduct);
    assertEquals(1, updated.getDomains().size());
    assertEquals(domain2.getId(), updated.getDomains().getFirst().getId());

    client
        .domains()
        .delete(domain1.getId().toString(), Map.of("hardDelete", "true", "recursive", "true"));

    DataProduct fetched = client.dataProducts().get(dataProduct.getId().toString(), "domains");
    assertFalse(Boolean.TRUE.equals(fetched.getDeleted()));
    assertEquals(1, fetched.getDomains().size());
    assertEquals(domain2.getId(), fetched.getDomains().getFirst().getId());

    ListResponse<DataProduct> listed =
        client
            .dataProducts()
            .list(
                new ListParams()
                    .setFields("domains")
                    .withDomain(domain2.getFullyQualifiedName())
                    .withLimit(100));
    assertTrue(
        listed.getData().stream().anyMatch(dp -> dp.getId().equals(dataProduct.getId())),
        "Moved data product must remain visible under its target domain after original domain deletion");
  }

  @Test
  @ResourceLock("MULTI_DOMAIN_RULE")
  void test_deleteOneDomainForMultiDomainDataProduct_preservesDataProductUntilLastDomain(
      TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Domain domain1 = createTestDomain(ns, "multi_domain_delete_1");
    Domain domain2 = createTestDomain(ns, "multi_domain_delete_2");

    DataProduct dataProduct =
        createEntity(
            new CreateDataProduct()
                .withName(ns.prefix("dp_multi_domain_delete"))
                .withDescription("Data product shared by multiple domains")
                .withDomains(List.of(domain1.getFullyQualifiedName())));
    updateDataProductDomainsWithMultiDomainRuleDisabled(client, dataProduct, domain1, domain2);

    DataProduct sharedDataProduct =
        client.dataProducts().get(dataProduct.getId().toString(), "domains");
    Double versionBeforeDomainDelete = sharedDataProduct.getVersion();
    assertEquals(2, sharedDataProduct.getDomains().size());
    assertTrue(
        sharedDataProduct.getDomains().stream()
            .anyMatch(domain -> domain.getId().equals(domain1.getId())));
    assertTrue(
        sharedDataProduct.getDomains().stream()
            .anyMatch(domain -> domain.getId().equals(domain2.getId())));

    long eventsSince = System.currentTimeMillis();
    client
        .domains()
        .delete(domain1.getId().toString(), Map.of("hardDelete", "true", "recursive", "true"));

    DataProduct fetched = client.dataProducts().get(dataProduct.getId().toString(), "domains");
    assertFalse(Boolean.TRUE.equals(fetched.getDeleted()));
    assertEquals(1, fetched.getDomains().size());
    assertEquals(domain2.getId(), fetched.getDomains().getFirst().getId());
    assertTrue(fetched.getVersion() > versionBeforeDomainDelete);
    assertDomainDetachChangeEvent(
        client, dataProduct.getId(), versionBeforeDomainDelete, fetched.getVersion(), eventsSince);

    ListResponse<DataProduct> listed =
        client
            .dataProducts()
            .list(
                new ListParams()
                    .setFields("domains")
                    .withDomain(domain2.getFullyQualifiedName())
                    .withLimit(100));
    assertTrue(
        listed.getData().stream().anyMatch(dp -> dp.getId().equals(dataProduct.getId())),
        "Data product must remain visible under the surviving domain");

    client
        .domains()
        .delete(domain2.getId().toString(), Map.of("hardDelete", "true", "recursive", "true"));

    assertThrows(
        Exception.class,
        () -> client.dataProducts().get(dataProduct.getId().toString(), "domains"));
  }

  private void assertDomainDetachChangeEvent(
      OpenMetadataClient client,
      UUID dataProductId,
      Double previousVersion,
      Double currentVersion,
      long eventsSince) {
    Awaitility.await()
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(
            () -> {
              ListResponse<ChangeEvent> events =
                  client.changeEvents().listUpdated("dataProduct", eventsSince);
              assertTrue(
                  events.getData().stream()
                      .anyMatch(
                          event ->
                              dataProductId.equals(event.getEntityId())
                                  && previousVersion.equals(event.getPreviousVersion())
                                  && currentVersion.equals(event.getCurrentVersion())
                                  && event.getChangeDescription() != null
                                  && event.getChangeDescription().getFieldsDeleted() != null
                                  && event.getChangeDescription().getFieldsDeleted().stream()
                                      .anyMatch(field -> "domains".equals(field.getName()))),
                  "Domain detach should emit a data product change event");
            });
  }

  private DataProduct updateDataProductDomainsWithMultiDomainRuleDisabled(
      OpenMetadataClient client, DataProduct dataProduct, Domain... domains) {
    boolean originalRuleState = EntityRulesUtil.isMultiDomainRuleEnabled(client);
    EntityRulesUtil.toggleMultiDomainRule(client, false);
    try {
      DataProduct update = client.dataProducts().get(dataProduct.getId().toString(), "domains");
      update.setDomains(List.of(domains).stream().map(Domain::getEntityReference).toList());
      return client.dataProducts().update(dataProduct.getId().toString(), update);
    } finally {
      EntityRulesUtil.toggleMultiDomainRule(client, originalRuleState);
    }
  }

  @Test
  void test_changeDataProductDomain_withAssetMigration(TestNamespace ns) throws Exception {
    // Create two domains
    Domain domain1 = createTestDomain(ns, "domain_migrate_1");
    Domain domain2 = createTestDomain(ns, "domain_migrate_2");

    // Create data product in domain1
    CreateDataProduct create =
        new CreateDataProduct()
            .withName(ns.prefix("dp_domain_migrate"))
            .withDescription("Data product for domain migration test")
            .withDomains(List.of(domain1.getFullyQualifiedName()));
    DataProduct dataProduct = createEntity(create);

    // Create a table in domain1 and add it as asset to the data product
    Table table = createTestTable(ns, "migrate_asset", domain1);
    BulkAssets addTable = new BulkAssets().withAssets(List.of(table.getEntityReference()));
    bulkAddAssets(dataProduct.getFullyQualifiedName(), addTable);

    // Verify asset is linked
    Awaitility.await("Wait for asset to be linked")
        .pollInterval(Duration.ofMillis(250))
        .atMost(Duration.ofSeconds(15))
        .untilAsserted(
            () -> {
              ResultList<EntityReference> a = getAssets(dataProduct.getId(), 10, 0);
              assertEquals(1, a.getPaging().getTotal());
            });

    // Verify table is in domain1
    Table tableBeforeChange =
        SdkClients.adminClient().tables().get(table.getId().toString(), "domains");
    assertEquals(1, tableBeforeChange.getDomains().size());
    assertEquals(domain1.getId(), tableBeforeChange.getDomains().get(0).getId());

    // Change data product domain to domain2
    dataProduct.setDomains(List.of(domain2.getEntityReference()));
    DataProduct updated = patchEntity(dataProduct.getId().toString(), dataProduct);

    // Verify data product is now in domain2
    assertEquals(1, updated.getDomains().size());
    assertEquals(domain2.getId(), updated.getDomains().get(0).getId());

    // Verify asset is still linked
    ResultList<EntityReference> assets = getAssets(updated.getId(), 10, 0);
    assertEquals(
        1, assets.getPaging().getTotal(), "Asset should still be linked after domain change");

    // Verify table's domain was migrated to domain2
    Table tableAfterChange =
        SdkClients.adminClient().tables().get(table.getId().toString(), "domains");
    assertEquals(1, tableAfterChange.getDomains().size());
    assertEquals(
        domain2.getId(),
        tableAfterChange.getDomains().getFirst().getId(),
        "Asset should have been migrated to the new domain");

    long uniqueDomainIds =
        tableAfterChange.getDomains().stream().map(EntityReference::getId).distinct().count();
    assertEquals(
        tableAfterChange.getDomains().size(),
        uniqueDomainIds,
        "No duplicate domains should exist in the asset's domains list");

    assertEquals(
        domain2.getFullyQualifiedName(),
        tableAfterChange.getDomains().getFirst().getFullyQualifiedName(),
        "Domain FQN should match the new domain");

    Awaitility.await("Wait for search index to reflect domain migration")
        .atMost(Duration.ofSeconds(30))
        .pollDelay(Duration.ZERO)
        .pollInterval(Duration.ofMillis(250))
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              List<EntityReference> searchIndexDomains =
                  getEntityReferencesFromSearchIndex(
                      table.getId(), "table_search_index", "domains");
              assertNotNull(
                  searchIndexDomains, "Table should be present in search index with domains");
              assertEquals(
                  1,
                  searchIndexDomains.size(),
                  "Search index should show exactly 1 domain after migration");

              List<UUID> searchDomainIds =
                  searchIndexDomains.stream().map(EntityReference::getId).toList();
              long uniqueSearchDomainIds = searchDomainIds.stream().distinct().count();
              assertEquals(
                  searchDomainIds.size(),
                  uniqueSearchDomainIds,
                  "No duplicate domains should exist in search index");

              assertEquals(
                  domain2.getId(),
                  searchIndexDomains.getFirst().getId(),
                  "Search index should show the migrated domain2");
            });
  }

  @Test
  void test_changeDataProductDomain_propagatesInheritedDomainToChildTablesInSearch(TestNamespace ns)
      throws Exception {
    Domain finance = createTestDomain(ns, "dp_inherit_finance");
    Domain hr = createTestDomain(ns, "dp_inherit_hr");
    Domain marketing = createTestDomain(ns, "dp_inherit_marketing");

    // Schema with an explicit Finance domain, assigned as the data product's only asset
    org.openmetadata.schema.entity.data.DatabaseSchema schema =
        createSchemaWithDomain(ns, "dp_inherit_schema", finance);

    // Children under the schema: t1 inherits Finance, t2 is explicitly Finance, t3 is Marketing
    Table inheritedChild = createChildTable(ns, "dp_inherit_t1", schema, null);
    Table explicitSameDomainChild = createChildTable(ns, "dp_inherit_t2", schema, finance);
    Table explicitOtherDomainChild = createChildTable(ns, "dp_inherit_t3", schema, marketing);

    CreateDataProduct create =
        new CreateDataProduct()
            .withName(ns.prefix("dp_inherit"))
            .withDescription("Data product for inherited-domain search propagation test")
            .withDomains(List.of(finance.getFullyQualifiedName()));
    DataProduct dataProduct = createEntity(create);

    bulkAddAssets(
        dataProduct.getFullyQualifiedName(),
        new BulkAssets().withAssets(List.of(schema.getEntityReference())));

    Awaitility.await("Wait for schema asset to be linked")
        .pollInterval(Duration.ofMillis(250))
        .atMost(Duration.ofSeconds(15))
        .untilAsserted(
            () -> assertEquals(1, getAssets(dataProduct.getId(), 10, 0).getPaging().getTotal()));

    // Move the data product, and with it the schema asset, from Finance to HR
    dataProduct.setDomains(List.of(hr.getEntityReference()));
    patchEntity(dataProduct.getId().toString(), dataProduct);

    Awaitility.await("Wait for inherited-domain search propagation to child tables")
        .atMost(Duration.ofSeconds(30))
        .pollDelay(Duration.ZERO)
        .pollInterval(Duration.ofMillis(250))
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              assertSingleSearchDomain(
                  inheritedChild.getId(),
                  hr,
                  "Child table that inherits its domain should follow the data product to HR in search");
              assertSingleSearchDomain(
                  explicitSameDomainChild.getId(),
                  finance,
                  "Child table with an explicit Finance domain should stay in Finance in search");
              assertSingleSearchDomain(
                  explicitOtherDomainChild.getId(),
                  marketing,
                  "Child table with an explicit Marketing domain should keep it in search");
            });
  }

  @Test
  void test_changeDataProductDomain_multiLevelDescendantsFollowInSearch(TestNamespace ns)
      throws Exception {
    Domain finance = createTestDomain(ns, "dp_ml_finance");
    Domain hr = createTestDomain(ns, "dp_ml_hr");
    Domain marketing = createTestDomain(ns, "dp_ml_marketing");

    // Database (explicit Finance) is the asset; the schema and one table inherit through it, two
    // levels down, so the move must reach descendants keyed on database.id in search.
    org.openmetadata.schema.entity.data.Database database =
        createDatabaseWithDomain(ns, "dp_ml_db", finance);
    org.openmetadata.schema.entity.data.DatabaseSchema schema =
        createSchemaUnderDatabase(ns, "dp_ml_schema", database);
    Table inheritedTable = createChildTable(ns, "dp_ml_t1", schema, null);
    Table explicitTable = createChildTable(ns, "dp_ml_t2", schema, marketing);
    final DatabaseSchema nearerSchema =
        SdkClients.adminClient()
            .databaseSchemas()
            .create(
                new CreateDatabaseSchema()
                    .withName(ns.shortPrefix("dp_ml_nearer_schema"))
                    .withDatabase(database.getFullyQualifiedName())
                    .withDomains(List.of(marketing.getFullyQualifiedName())));
    final Table throughNearerSchema = createChildTable(ns, "dp_ml_t3", nearerSchema, null);

    CreateDataProduct create =
        new CreateDataProduct()
            .withName(ns.prefix("dp_ml"))
            .withDescription("Data product for multi-level domain propagation test")
            .withDomains(List.of(finance.getFullyQualifiedName()));
    DataProduct dataProduct = createEntity(create);

    bulkAddAssets(
        dataProduct.getFullyQualifiedName(),
        new BulkAssets().withAssets(List.of(database.getEntityReference())));

    Awaitility.await("Wait for database asset to be linked")
        .pollInterval(Duration.ofMillis(250))
        .atMost(Duration.ofSeconds(15))
        .untilAsserted(
            () -> assertEquals(1, getAssets(dataProduct.getId(), 10, 0).getPaging().getTotal()));

    dataProduct.setDomains(List.of(hr.getEntityReference()));
    patchEntity(dataProduct.getId().toString(), dataProduct);

    assertEquals(
        marketing.getId(),
        SdkClients.adminClient()
            .tables()
            .get(throughNearerSchema.getId().toString(), "domains")
            .getDomains()
            .getFirst()
            .getId());
    Awaitility.await("Wait for multi-level inherited-domain search propagation")
        .atMost(Duration.ofSeconds(30))
        .pollDelay(Duration.ZERO)
        .pollInterval(Duration.ofMillis(250))
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              assertSingleSearchDomain(
                  schema.getId(),
                  hr,
                  "Inheriting schema (child of the moved database) should follow to HR in search",
                  "database_schema_search_index");
              assertSingleSearchDomain(
                  inheritedTable.getId(),
                  hr,
                  "Inheriting grandchild table should follow to HR in search");
              assertSingleSearchDomain(
                  explicitTable.getId(),
                  marketing,
                  "Grandchild table with an explicit domain should keep it in search");
              assertSingleSearchDomain(
                  throughNearerSchema.getId(),
                  marketing,
                  "Grandchild table should keep the domain inherited from its schema");
            });
  }

  @Test
  void test_changeDataProductDomain_multipleAssets(TestNamespace ns) throws Exception {
    // Create two domains
    Domain domain1 = createTestDomain(ns, "domain_multi_1");
    Domain domain2 = createTestDomain(ns, "domain_multi_2");

    // Create data product in domain1
    CreateDataProduct create =
        new CreateDataProduct()
            .withName(ns.prefix("dp_domain_multi"))
            .withDescription("Data product for multiple asset migration")
            .withDomains(List.of(domain1.getFullyQualifiedName()));
    DataProduct dataProduct = createEntity(create);

    // Create multiple tables in domain1
    Table table1 = createTestTable(ns, "multi_asset_1", domain1);
    Table table2 = createTestTable(ns, "multi_asset_2", domain1);
    Table table3 = createTestTable(ns, "multi_asset_3", domain1);

    // Add all tables as assets
    BulkAssets addTables =
        new BulkAssets()
            .withAssets(
                List.of(
                    table1.getEntityReference(),
                    table2.getEntityReference(),
                    table3.getEntityReference()));
    bulkAddAssets(dataProduct.getFullyQualifiedName(), addTables);

    // Verify all assets are linked
    Awaitility.await("Wait for all assets to be linked")
        .pollInterval(Duration.ofMillis(250))
        .atMost(Duration.ofSeconds(15))
        .untilAsserted(
            () -> {
              ResultList<EntityReference> a = getAssets(dataProduct.getId(), 10, 0);
              assertEquals(3, a.getPaging().getTotal());
            });

    // Change data product domain to domain2
    dataProduct.setDomains(List.of(domain2.getEntityReference()));
    DataProduct updated = patchEntity(dataProduct.getId().toString(), dataProduct);

    // Verify data product is now in domain2
    assertEquals(domain2.getId(), updated.getDomains().get(0).getId());

    // Verify all assets are still linked
    ResultList<EntityReference> assets = getAssets(updated.getId(), 10, 0);
    assertEquals(3, assets.getPaging().getTotal(), "All assets should still be linked");

    // Verify all tables' domains were migrated to domain2
    for (Table table : List.of(table1, table2, table3)) {
      Table tableAfterChange =
          SdkClients.adminClient().tables().get(table.getId().toString(), "domains");
      assertEquals(1, tableAfterChange.getDomains().size());
      assertEquals(
          domain2.getId(),
          tableAfterChange.getDomains().get(0).getId(),
          "Asset " + table.getName() + " should have been migrated to the new domain");

      long uniqueDomainIds =
          tableAfterChange.getDomains().stream().map(EntityReference::getId).distinct().count();
      assertEquals(
          tableAfterChange.getDomains().size(),
          uniqueDomainIds,
          "No duplicate domains should exist for asset " + table.getName());

      assertEquals(
          domain2.getFullyQualifiedName(),
          tableAfterChange.getDomains().get(0).getFullyQualifiedName(),
          "Domain FQN should match the new domain for asset " + table.getName());
    }
  }

  @Test
  void test_renameDataProductWithTags(TestNamespace ns) {
    SharedEntities shared = SharedEntities.get();
    Domain domain = getOrCreateDomain(ns);

    CreateDataProduct create =
        new CreateDataProduct()
            .withName(ns.prefix("dp_rename_tags"))
            .withDescription("Data product for rename with tags test")
            .withDomains(List.of(domain.getFullyQualifiedName()))
            .withTags(List.of(shared.PERSONAL_DATA_TAG_LABEL));
    DataProduct dataProduct = createEntity(create);

    assertNotNull(dataProduct.getTags());
    assertEquals(1, dataProduct.getTags().size());
    assertEquals(
        shared.PERSONAL_DATA_TAG.getFullyQualifiedName(), dataProduct.getTags().get(0).getTagFQN());

    String oldName = dataProduct.getName();
    String oldFqn = dataProduct.getFullyQualifiedName();
    String newName = "renamed-" + oldName;

    dataProduct.setName(newName);
    DataProduct renamed = patchEntity(dataProduct.getId().toString(), dataProduct);

    assertEquals(newName, renamed.getName());
    assertNotEquals(oldFqn, renamed.getFullyQualifiedName());

    DataProduct fetchedWithTags = getEntityWithFields(renamed.getId().toString(), "tags");
    assertNotNull(fetchedWithTags.getTags(), "Tags should not be null after rename");
    assertEquals(1, fetchedWithTags.getTags().size(), "Tags should be preserved after rename");
    assertEquals(
        shared.PERSONAL_DATA_TAG.getFullyQualifiedName(),
        fetchedWithTags.getTags().get(0).getTagFQN(),
        "Tag FQN should remain unchanged after data product rename");
  }

  @Test
  void test_renameDataProductWithGlossaryTerms(TestNamespace ns) {
    SharedEntities shared = SharedEntities.get();
    Domain domain = getOrCreateDomain(ns);

    CreateDataProduct create =
        new CreateDataProduct()
            .withName(ns.prefix("dp_rename_glossary"))
            .withDescription("Data product for rename with glossary terms test")
            .withDomains(List.of(domain.getFullyQualifiedName()))
            .withTags(List.of(shared.GLOSSARY1_TERM1_LABEL));
    DataProduct dataProduct = createEntity(create);

    assertNotNull(dataProduct.getTags());
    assertEquals(1, dataProduct.getTags().size());
    assertEquals(
        shared.GLOSSARY1_TERM1.getFullyQualifiedName(), dataProduct.getTags().get(0).getTagFQN());
    assertEquals(TagLabel.TagSource.GLOSSARY, dataProduct.getTags().get(0).getSource());

    String oldName = dataProduct.getName();
    String oldFqn = dataProduct.getFullyQualifiedName();
    String newName = "renamed-" + oldName;

    dataProduct.setName(newName);
    DataProduct renamed = patchEntity(dataProduct.getId().toString(), dataProduct);

    assertEquals(newName, renamed.getName());
    assertNotEquals(oldFqn, renamed.getFullyQualifiedName());

    DataProduct fetchedWithTags = getEntityWithFields(renamed.getId().toString(), "tags");
    assertNotNull(fetchedWithTags.getTags(), "Glossary terms should not be null after rename");
    assertEquals(
        1, fetchedWithTags.getTags().size(), "Glossary terms should be preserved after rename");
    assertEquals(
        shared.GLOSSARY1_TERM1.getFullyQualifiedName(),
        fetchedWithTags.getTags().getFirst().getTagFQN(),
        "Glossary term FQN should remain unchanged after data product rename");
    assertEquals(
        TagLabel.TagSource.GLOSSARY,
        fetchedWithTags.getTags().getFirst().getSource(),
        "Tag source should remain GLOSSARY after rename");
  }

  @Test
  void test_renameDataProductWithMultipleTagsAndGlossaryTerms(TestNamespace ns) {
    SharedEntities shared = SharedEntities.get();
    Domain domain = getOrCreateDomain(ns);

    CreateDataProduct create =
        new CreateDataProduct()
            .withName(ns.prefix("dp_rename_mixed"))
            .withDescription("Data product for rename with mixed tags/glossary terms test")
            .withDomains(List.of(domain.getFullyQualifiedName()))
            .withTags(
                List.of(
                    shared.PERSONAL_DATA_TAG_LABEL,
                    shared.PII_SENSITIVE_TAG_LABEL,
                    shared.GLOSSARY1_TERM1_LABEL));
    DataProduct dataProduct = createEntity(create);

    assertNotNull(dataProduct.getTags());
    assertEquals(3, dataProduct.getTags().size());

    String oldName = dataProduct.getName();
    String newName = "renamed-" + oldName;

    dataProduct.setName(newName);
    DataProduct renamed = patchEntity(dataProduct.getId().toString(), dataProduct);

    DataProduct fetchedWithTags = getEntityWithFields(renamed.getId().toString(), "tags");
    assertNotNull(
        fetchedWithTags.getTags(), "Tags and glossary terms should not be null after rename");
    assertEquals(
        3,
        fetchedWithTags.getTags().size(),
        "All tags and glossary terms should be preserved after rename");

    List<String> tagFQNs = fetchedWithTags.getTags().stream().map(TagLabel::getTagFQN).toList();

    assertTrue(
        tagFQNs.contains(shared.PERSONAL_DATA_TAG.getFullyQualifiedName()),
        "Classification tag 1 should be preserved");
    assertTrue(
        tagFQNs.contains(shared.SENSITIVE_TAG.getFullyQualifiedName()),
        "Classification tag 2 should be preserved");
    assertTrue(
        tagFQNs.contains(shared.GLOSSARY1_TERM1.getFullyQualifiedName()),
        "Glossary term should be preserved");

    long classificationCount =
        fetchedWithTags.getTags().stream()
            .filter(t -> t.getSource() == TagLabel.TagSource.CLASSIFICATION)
            .count();
    long glossaryCount =
        fetchedWithTags.getTags().stream()
            .filter(t -> t.getSource() == TagLabel.TagSource.GLOSSARY)
            .count();

    assertEquals(2, classificationCount, "Should have 2 classification tags");
    assertEquals(1, glossaryCount, "Should have 1 glossary term");
  }

  @Test
  void test_changeDataProductDomain_andUpdateDescription(TestNamespace ns) throws Exception {
    // Create two domains
    Domain domain1 = createTestDomain(ns, "domain_desc_1");
    Domain domain2 = createTestDomain(ns, "domain_desc_2");

    // Create data product in domain1 with an asset
    CreateDataProduct create =
        new CreateDataProduct()
            .withName(ns.prefix("dp_domain_desc"))
            .withDescription("Initial description")
            .withDomains(List.of(domain1.getFullyQualifiedName()));
    DataProduct dataProduct = createEntity(create);

    Table table = createTestTable(ns, "desc_asset", domain1);
    BulkAssets addTable = new BulkAssets().withAssets(List.of(table.getEntityReference()));
    bulkAddAssets(dataProduct.getFullyQualifiedName(), addTable);

    // Change domain
    dataProduct.setDomains(List.of(domain2.getEntityReference()));
    DataProduct afterDomainChange = patchEntity(dataProduct.getId().toString(), dataProduct);
    assertEquals(domain2.getId(), afterDomainChange.getDomains().get(0).getId());

    // Update description (triggers consolidation)
    afterDomainChange.setDescription("Updated description after domain change");
    DataProduct afterDescUpdate =
        patchEntity(afterDomainChange.getId().toString(), afterDomainChange);
    assertEquals("Updated description after domain change", afterDescUpdate.getDescription());

    // Verify domain is still domain2 after consolidation
    assertEquals(domain2.getId(), afterDescUpdate.getDomains().get(0).getId());

    // Verify asset is still linked and in new domain
    ResultList<EntityReference> assets = getAssets(afterDescUpdate.getId(), 10, 0);
    assertEquals(1, assets.getPaging().getTotal());

    Table tableAfter = SdkClients.adminClient().tables().get(table.getId().toString(), "domains");
    assertEquals(1, tableAfter.getDomains().size(), "Asset should have exactly 1 domain");
    assertEquals(domain2.getId(), tableAfter.getDomains().get(0).getId());

    long uniqueDomainIds =
        tableAfter.getDomains().stream().map(EntityReference::getId).distinct().count();
    assertEquals(
        tableAfter.getDomains().size(),
        uniqueDomainIds,
        "No duplicate domains should exist after domain change and consolidation");

    assertEquals(
        domain2.getFullyQualifiedName(),
        tableAfter.getDomains().get(0).getFullyQualifiedName(),
        "Domain FQN should match the new domain after consolidation");

    Awaitility.await("Wait for search index to reflect domain consolidation")
        .atMost(Duration.ofSeconds(30))
        .pollDelay(Duration.ZERO)
        .pollInterval(Duration.ofMillis(250))
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              List<EntityReference> searchIndexDomains =
                  getEntityReferencesFromSearchIndex(
                      table.getId(), "table_search_index", "domains");
              assertNotNull(
                  searchIndexDomains,
                  "Table should be present in search index with domains after consolidation");
              assertEquals(
                  1,
                  searchIndexDomains.size(),
                  "Search index should show exactly 1 domain after consolidation");

              List<UUID> searchDomainIds =
                  searchIndexDomains.stream().map(EntityReference::getId).toList();
              long uniqueSearchDomainIds = searchDomainIds.stream().distinct().count();
              assertEquals(
                  searchDomainIds.size(),
                  uniqueSearchDomainIds,
                  "No duplicate domains in search index after domain change and consolidation");

              assertEquals(
                  domain2.getId(),
                  searchIndexDomains.get(0).getId(),
                  "Search index should reflect domain2 after consolidation");
            });
  }

  // ===================================================================
  // INPUT/OUTPUT PORTS API TESTS
  // Tests for the new paginated port endpoints
  // ===================================================================

  @Test
  void test_getInputPortsPaginated(TestNamespace ns) throws Exception {
    Domain domain = getOrCreateDomain(ns);

    CreateDataProduct create =
        new CreateDataProduct()
            .withName(ns.prefix("dp_input_ports"))
            .withDescription("Data product for input ports test")
            .withDomains(List.of(domain.getFullyQualifiedName()));
    DataProduct dataProduct = createEntity(create);

    Table table1 = createTestTable(ns, "input_port_1", domain);
    Table table2 = createTestTable(ns, "input_port_2", domain);
    Table table3 = createTestTable(ns, "input_port_3", domain);

    bulkAddInputPorts(
        dataProduct.getFullyQualifiedName(),
        new BulkAssets()
            .withAssets(
                List.of(
                    table1.getEntityReference(),
                    table2.getEntityReference(),
                    table3.getEntityReference())));

    ResultList<Map<String, Object>> allInputPorts = getInputPorts(dataProduct.getId(), 10, 0);
    assertEquals(3, allInputPorts.getPaging().getTotal());
    assertEquals(3, allInputPorts.getData().size());

    ResultList<Map<String, Object>> page1 = getInputPorts(dataProduct.getId(), 2, 0);
    assertEquals(3, page1.getPaging().getTotal());
    assertEquals(2, page1.getData().size());

    ResultList<Map<String, Object>> page2 = getInputPorts(dataProduct.getId(), 2, 2);
    assertEquals(3, page2.getPaging().getTotal());
    assertEquals(1, page2.getData().size());

    ResultList<Map<String, Object>> inputPortsByName =
        getInputPortsByName(dataProduct.getFullyQualifiedName(), 10, 0);
    assertEquals(3, inputPortsByName.getPaging().getTotal());
    assertEquals(3, inputPortsByName.getData().size());
  }

  @Test
  void test_getOutputPortsPaginated(TestNamespace ns) throws Exception {
    Domain domain = getOrCreateDomain(ns);

    CreateDataProduct create =
        new CreateDataProduct()
            .withName(ns.prefix("dp_output_ports"))
            .withDescription("Data product for output ports test")
            .withDomains(List.of(domain.getFullyQualifiedName()));
    DataProduct dataProduct = createEntity(create);

    Table table1 = createTestTable(ns, "output_port_1", domain);
    Table table2 = createTestTable(ns, "output_port_2", domain);

    bulkAddOutputPorts(
        dataProduct.getFullyQualifiedName(),
        new BulkAssets()
            .withAssets(List.of(table1.getEntityReference(), table2.getEntityReference())));

    ResultList<Map<String, Object>> allOutputPorts = getOutputPorts(dataProduct.getId(), 10, 0);
    assertEquals(2, allOutputPorts.getPaging().getTotal());
    assertEquals(2, allOutputPorts.getData().size());

    ResultList<Map<String, Object>> page1 = getOutputPorts(dataProduct.getId(), 1, 0);
    assertEquals(2, page1.getPaging().getTotal());
    assertEquals(1, page1.getData().size());

    ResultList<Map<String, Object>> page2 = getOutputPorts(dataProduct.getId(), 1, 1);
    assertEquals(2, page2.getPaging().getTotal());
    assertEquals(1, page2.getData().size());

    assertNotEquals(getEntityId(page1.getData().get(0)), getEntityId(page2.getData().get(0)));

    ResultList<Map<String, Object>> outputPortsByName =
        getOutputPortsByName(dataProduct.getFullyQualifiedName(), 10, 0);
    assertEquals(2, outputPortsByName.getPaging().getTotal());
    assertEquals(2, outputPortsByName.getData().size());
  }

  @Test
  void test_getPorts_survivingPortsKeepIdentityWhenOneDeleted(TestNamespace ns) throws Exception {
    Domain domain = getOrCreateDomain(ns);

    CreateDataProduct create =
        new CreateDataProduct()
            .withName(ns.prefix("dp_deleted_port"))
            .withDescription("Data product for deleted-port attribution test")
            .withDomains(List.of(domain.getFullyQualifiedName()));
    DataProduct dataProduct = createEntity(create);

    Table table1 = createTestTable(ns, "del_port_1", domain);
    Table table2 = createTestTable(ns, "del_port_2", domain);
    Table table3 = createTestTable(ns, "del_port_3", domain);

    bulkAddInputPorts(
        dataProduct.getFullyQualifiedName(),
        new BulkAssets()
            .withAssets(
                List.of(
                    table1.getEntityReference(),
                    table2.getEntityReference(),
                    table3.getEntityReference())));

    // Soft-delete a port. getPaginatedPorts fetches ports with NON_DELETED, so this row drops out
    // of the entity fetch while its relationship record remains — the exact condition under which
    // index-based mapping misattributed or silently dropped the surviving ports.
    SdkClients.adminClient().tables().delete(table2.getId().toString());

    ResultList<Map<String, Object>> inputPorts = getInputPorts(dataProduct.getId(), 10, 0);

    List<UUID> returnedIds = new ArrayList<>();
    for (Map<String, Object> port : inputPorts.getData()) {
      returnedIds.add(getEntityId(port));
    }

    // Each surviving port must be present exactly once and carry its own id — never the deleted
    // port's id and never a neighbour's data.
    assertEquals(2, returnedIds.size());
    assertTrue(returnedIds.contains(table1.getId()));
    assertTrue(returnedIds.contains(table3.getId()));
    assertFalse(returnedIds.contains(table2.getId()));
  }

  @Test
  void test_addPort_rejectsNonDataAssetEntity(TestNamespace ns) throws Exception {
    Domain domain = getOrCreateDomain(ns);

    CreateDataProduct create =
        new CreateDataProduct()
            .withName(ns.prefix("dp_port_type_guard"))
            .withDescription("Data product for port type validation test")
            .withDomains(List.of(domain.getFullyQualifiedName()));
    DataProduct dataProduct = createEntity(create);

    // A user is a real entity but not a data asset, so it cannot be a port.
    String userName = ns.shortPrefix("port_user");
    User user =
        SdkClients.adminClient()
            .users()
            .create(
                new CreateUser().withName(userName).withEmail(userName + "@test.openmetadata.org"));

    BulkAssets request = new BulkAssets().withAssets(List.of(user.getEntityReference()));
    InvalidRequestException failException =
        assertThrows(
            InvalidRequestException.class,
            () -> addInputPortsWithResult(dataProduct.getFullyQualifiedName(), request));
    BulkOperationResult failResult =
        JsonUtils.readValue(failException.getResponseBody(), BulkOperationResult.class);

    assertEquals(ApiStatus.FAILURE, failResult.getStatus());
    assertEquals(1, failResult.getNumberOfRowsFailed());
    assertEquals(1, failResult.getFailedRequest().size());
    assertTrue(
        failResult.getFailedRequest().get(0).getMessage().contains("cannot be added as a port"));

    // The rejected asset must not appear as a port, and the view must load without error.
    DataProductPortsView portsView = getPortsView(dataProduct.getId(), 10, 0, 10, 0);
    assertEquals(0, portsView.getInputPorts().getPaging().getTotal());
  }

  @Test
  void test_addPort_rejectsTableColumnPseudoType(TestNamespace ns) throws Exception {
    Domain domain = getOrCreateDomain(ns);

    CreateDataProduct create =
        new CreateDataProduct()
            .withName(ns.prefix("dp_tablecolumn_port"))
            .withDescription("Data product for tableColumn port validation test")
            .withDomains(List.of(domain.getFullyQualifiedName()));
    DataProduct dataProduct = createEntity(create);

    // tableColumn is a search-only pseudo type with no repository. It must be reported as a
    // per-row failure, not silently dropped (populateEntityReferences works on a copy).
    EntityReference columnRef =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType("tableColumn")
            .withFullyQualifiedName(ns.prefix("db.schema.table.column"));

    BulkAssets request = new BulkAssets().withAssets(List.of(columnRef));
    InvalidRequestException failException =
        assertThrows(
            InvalidRequestException.class,
            () -> addInputPortsWithResult(dataProduct.getFullyQualifiedName(), request));
    BulkOperationResult failResult =
        JsonUtils.readValue(failException.getResponseBody(), BulkOperationResult.class);

    assertEquals(ApiStatus.FAILURE, failResult.getStatus());
    assertEquals(1, failResult.getNumberOfRowsFailed());
    assertTrue(
        failResult.getFailedRequest().get(0).getMessage().contains("cannot be added as a port"));

    DataProductPortsView portsView = getPortsView(dataProduct.getId(), 10, 0, 10, 0);
    assertEquals(0, portsView.getInputPorts().getPaging().getTotal());
  }

  @Test
  void test_getPortsViewCombined(TestNamespace ns) throws Exception {
    Domain domain = getOrCreateDomain(ns);

    CreateDataProduct create =
        new CreateDataProduct()
            .withName(ns.prefix("dp_ports_view"))
            .withDescription("Data product for combined ports view test")
            .withDomains(List.of(domain.getFullyQualifiedName()));
    DataProduct dataProduct = createEntity(create);

    Table inputTable1 = createTestTable(ns, "view_input_1", domain);
    Table inputTable2 = createTestTable(ns, "view_input_2", domain);
    Table inputTable3 = createTestTable(ns, "view_input_3", domain);
    Table outputTable1 = createTestTable(ns, "view_output_1", domain);
    Table outputTable2 = createTestTable(ns, "view_output_2", domain);

    bulkAddInputPorts(
        dataProduct.getFullyQualifiedName(),
        new BulkAssets()
            .withAssets(
                List.of(
                    inputTable1.getEntityReference(),
                    inputTable2.getEntityReference(),
                    inputTable3.getEntityReference())));

    bulkAddOutputPorts(
        dataProduct.getFullyQualifiedName(),
        new BulkAssets()
            .withAssets(
                List.of(outputTable1.getEntityReference(), outputTable2.getEntityReference())));

    DataProductPortsView portsView = getPortsView(dataProduct.getId(), 10, 0, 10, 0);

    assertNotNull(portsView.getEntity());
    assertEquals(dataProduct.getId(), portsView.getEntity().getId());

    assertNotNull(portsView.getInputPorts());
    assertEquals(3, portsView.getInputPorts().getPaging().getTotal());
    assertEquals(3, portsView.getInputPorts().getData().size());

    assertNotNull(portsView.getOutputPorts());
    assertEquals(2, portsView.getOutputPorts().getPaging().getTotal());
    assertEquals(2, portsView.getOutputPorts().getData().size());

    DataProductPortsView paginatedView = getPortsView(dataProduct.getId(), 2, 0, 1, 0);

    assertEquals(3, paginatedView.getInputPorts().getPaging().getTotal());
    assertEquals(2, paginatedView.getInputPorts().getData().size());

    assertEquals(2, paginatedView.getOutputPorts().getPaging().getTotal());
    assertEquals(1, paginatedView.getOutputPorts().getData().size());

    DataProductPortsView portsViewByName =
        getPortsViewByName(dataProduct.getFullyQualifiedName(), 10, 0, 10, 0);

    assertEquals(dataProduct.getId(), portsViewByName.getEntity().getId());
    assertEquals(3, portsViewByName.getInputPorts().getPaging().getTotal());
    assertEquals(2, portsViewByName.getOutputPorts().getPaging().getTotal());
  }

  @Test
  void test_getPortsViewWithDifferentPagination(TestNamespace ns) throws Exception {
    Domain domain = getOrCreateDomain(ns);

    CreateDataProduct create =
        new CreateDataProduct()
            .withName(ns.prefix("dp_ports_pagination"))
            .withDescription("Data product for ports pagination test")
            .withDomains(List.of(domain.getFullyQualifiedName()));
    DataProduct dataProduct = createEntity(create);

    List<Table> inputTables = new java.util.ArrayList<>();
    for (int i = 0; i < 5; i++) {
      inputTables.add(createTestTable(ns, "pagination_input_" + i, domain));
    }

    List<Table> outputTables = new java.util.ArrayList<>();
    for (int i = 0; i < 3; i++) {
      outputTables.add(createTestTable(ns, "pagination_output_" + i, domain));
    }

    bulkAddInputPorts(
        dataProduct.getFullyQualifiedName(),
        new BulkAssets().withAssets(inputTables.stream().map(Table::getEntityReference).toList()));

    bulkAddOutputPorts(
        dataProduct.getFullyQualifiedName(),
        new BulkAssets().withAssets(outputTables.stream().map(Table::getEntityReference).toList()));

    DataProductPortsView view1 = getPortsView(dataProduct.getId(), 2, 0, 3, 0);
    assertEquals(5, view1.getInputPorts().getPaging().getTotal());
    assertEquals(2, view1.getInputPorts().getData().size());
    assertEquals(3, view1.getOutputPorts().getPaging().getTotal());
    assertEquals(3, view1.getOutputPorts().getData().size());

    DataProductPortsView view2 = getPortsView(dataProduct.getId(), 2, 2, 1, 1);
    assertEquals(5, view2.getInputPorts().getPaging().getTotal());
    assertEquals(2, view2.getInputPorts().getData().size());
    assertEquals(3, view2.getOutputPorts().getPaging().getTotal());
    assertEquals(1, view2.getOutputPorts().getData().size());

    DataProductPortsView view3 = getPortsView(dataProduct.getId(), 2, 4, 1, 2);
    assertEquals(5, view3.getInputPorts().getPaging().getTotal());
    assertEquals(1, view3.getInputPorts().getData().size());
    assertEquals(3, view3.getOutputPorts().getPaging().getTotal());
    assertEquals(1, view3.getOutputPorts().getData().size());
  }

  @Test
  void test_emptyPortsView(TestNamespace ns) throws Exception {
    Domain domain = getOrCreateDomain(ns);

    CreateDataProduct create =
        new CreateDataProduct()
            .withName(ns.prefix("dp_empty_ports"))
            .withDescription("Data product with no ports")
            .withDomains(List.of(domain.getFullyQualifiedName()));
    DataProduct dataProduct = createEntity(create);

    DataProductPortsView portsView = getPortsView(dataProduct.getId(), 10, 0, 10, 0);

    assertNotNull(portsView.getEntity());
    assertEquals(dataProduct.getId(), portsView.getEntity().getId());

    assertNotNull(portsView.getInputPorts());
    assertEquals(0, portsView.getInputPorts().getPaging().getTotal());
    assertEquals(0, portsView.getInputPorts().getData().size());

    assertNotNull(portsView.getOutputPorts());
    assertEquals(0, portsView.getOutputPorts().getPaging().getTotal());
    assertEquals(0, portsView.getOutputPorts().getData().size());
  }

  private void bulkAddInputPorts(String dataProductName, BulkAssets request) {
    SdkClients.adminClient().dataProducts().inputPorts(dataProductName).add(request);
  }

  private BulkOperationResult addInputPortsWithResult(String dataProductName, BulkAssets request)
      throws Exception {
    String path = "/v1/dataProducts/name/" + dataProductName + "/inputPorts/add";
    return SdkClients.adminClient()
        .getHttpClient()
        .execute(HttpMethod.PUT, path, request, BulkOperationResult.class);
  }

  private void bulkAddOutputPorts(String dataProductName, BulkAssets request) throws Exception {
    bulkAddAssets(dataProductName, request);
    SdkClients.adminClient().dataProducts().outputPorts(dataProductName).add(request);
  }

  @SuppressWarnings("unchecked")
  private ResultList<Map<String, Object>> getInputPorts(UUID id, int limit, int offset) {
    return (ResultList<Map<String, Object>>)
        SdkClients.adminClient().dataProducts().inputPorts(id).list(limit, offset);
  }

  @SuppressWarnings("unchecked")
  private ResultList<Map<String, Object>> getInputPorts(
      UUID id, String fields, int limit, int offset) {
    return (ResultList<Map<String, Object>>)
        SdkClients.adminClient().dataProducts().inputPorts(id).list(fields, limit, offset);
  }

  @SuppressWarnings("unchecked")
  private ResultList<Map<String, Object>> getInputPortsByName(String name, int limit, int offset) {
    return (ResultList<Map<String, Object>>)
        SdkClients.adminClient().dataProducts().inputPorts(name).list(limit, offset);
  }

  @SuppressWarnings("unchecked")
  private ResultList<Map<String, Object>> getOutputPorts(UUID id, int limit, int offset) {
    return (ResultList<Map<String, Object>>)
        SdkClients.adminClient().dataProducts().outputPorts(id).list(limit, offset);
  }

  @SuppressWarnings("unchecked")
  private ResultList<Map<String, Object>> getOutputPorts(
      UUID id, String fields, int limit, int offset) {
    return (ResultList<Map<String, Object>>)
        SdkClients.adminClient().dataProducts().outputPorts(id).list(fields, limit, offset);
  }

  @SuppressWarnings("unchecked")
  private ResultList<Map<String, Object>> getOutputPortsByName(String name, int limit, int offset) {
    return (ResultList<Map<String, Object>>)
        SdkClients.adminClient().dataProducts().outputPorts(name).list(limit, offset);
  }

  private UUID getEntityId(Map<String, Object> entity) {
    return UUID.fromString((String) entity.get("id"));
  }

  private DataProductPortsView getPortsView(
      UUID id, int inputLimit, int inputOffset, int outputLimit, int outputOffset) {
    return SdkClients.adminClient()
        .dataProducts()
        .portsView(id)
        .get(inputLimit, inputOffset, outputLimit, outputOffset);
  }

  private DataProductPortsView getPortsView(
      UUID id, String fields, int inputLimit, int inputOffset, int outputLimit, int outputOffset) {
    return SdkClients.adminClient()
        .dataProducts()
        .portsView(id)
        .get(fields, inputLimit, inputOffset, outputLimit, outputOffset);
  }

  private DataProductPortsView getPortsViewByName(
      String name, int inputLimit, int inputOffset, int outputLimit, int outputOffset) {
    return SdkClients.adminClient()
        .dataProducts()
        .portsView(name)
        .get(inputLimit, inputOffset, outputLimit, outputOffset);
  }

  // ===================================================================
  // ADDITIONAL PORT OPERATION TESTS
  // Tests for remove operations, by-ID operations, and edge cases
  // ===================================================================

  @Test
  void test_removeInputPorts(TestNamespace ns) throws Exception {
    Domain domain = getOrCreateDomain(ns);

    CreateDataProduct create =
        new CreateDataProduct()
            .withName(ns.prefix("dp_remove_input_ports"))
            .withDescription("Data product for remove input ports test")
            .withDomains(List.of(domain.getFullyQualifiedName()));
    DataProduct dataProduct = createEntity(create);

    Table table1 = createTestTable(ns, "remove_input_1", domain);
    Table table2 = createTestTable(ns, "remove_input_2", domain);
    Table table3 = createTestTable(ns, "remove_input_3", domain);

    // Add all ports
    bulkAddInputPorts(
        dataProduct.getFullyQualifiedName(),
        new BulkAssets()
            .withAssets(
                List.of(
                    table1.getEntityReference(),
                    table2.getEntityReference(),
                    table3.getEntityReference())));

    ResultList<Map<String, Object>> beforeRemove = getInputPorts(dataProduct.getId(), 10, 0);
    assertEquals(3, beforeRemove.getPaging().getTotal());

    // Remove one port
    SdkClients.adminClient()
        .dataProducts()
        .inputPorts(dataProduct.getFullyQualifiedName())
        .remove(new BulkAssets().withAssets(List.of(table2.getEntityReference())));

    ResultList<Map<String, Object>> afterRemove = getInputPorts(dataProduct.getId(), 10, 0);
    assertEquals(2, afterRemove.getPaging().getTotal());

    // Verify correct port was removed
    List<UUID> remainingIds = afterRemove.getData().stream().map(this::getEntityId).toList();
    assertTrue(remainingIds.contains(table1.getId()));
    assertFalse(remainingIds.contains(table2.getId()));
    assertTrue(remainingIds.contains(table3.getId()));
  }

  @Test
  void test_removeOutputPorts(TestNamespace ns) throws Exception {
    Domain domain = getOrCreateDomain(ns);

    CreateDataProduct create =
        new CreateDataProduct()
            .withName(ns.prefix("dp_remove_output_ports"))
            .withDescription("Data product for remove output ports test")
            .withDomains(List.of(domain.getFullyQualifiedName()));
    DataProduct dataProduct = createEntity(create);

    Table table1 = createTestTable(ns, "remove_output_1", domain);
    Table table2 = createTestTable(ns, "remove_output_2", domain);

    // Add ports
    bulkAddOutputPorts(
        dataProduct.getFullyQualifiedName(),
        new BulkAssets()
            .withAssets(List.of(table1.getEntityReference(), table2.getEntityReference())));

    assertEquals(2, getOutputPorts(dataProduct.getId(), 10, 0).getPaging().getTotal());

    // Remove one port
    SdkClients.adminClient()
        .dataProducts()
        .outputPorts(dataProduct.getFullyQualifiedName())
        .remove(new BulkAssets().withAssets(List.of(table1.getEntityReference())));

    ResultList<Map<String, Object>> afterRemove = getOutputPorts(dataProduct.getId(), 10, 0);
    assertEquals(1, afterRemove.getPaging().getTotal());
    assertEquals(table2.getId(), getEntityId(afterRemove.getData().get(0)));
  }

  @Test
  void test_listPortsById(TestNamespace ns) throws Exception {
    Domain domain = getOrCreateDomain(ns);

    CreateDataProduct create =
        new CreateDataProduct()
            .withName(ns.prefix("dp_list_by_id"))
            .withDescription("Data product for list ports by ID test")
            .withDomains(List.of(domain.getFullyQualifiedName()));
    DataProduct dataProduct = createEntity(create);

    Table table1 = createTestTable(ns, "list_by_id_1", domain);
    Table table2 = createTestTable(ns, "list_by_id_2", domain);

    // Add ports by name (bulk operations use name-based endpoints)
    bulkAddInputPorts(
        dataProduct.getFullyQualifiedName(),
        new BulkAssets().withAssets(List.of(table1.getEntityReference())));
    bulkAddOutputPorts(
        dataProduct.getFullyQualifiedName(),
        new BulkAssets().withAssets(List.of(table2.getEntityReference())));

    // List ports by ID (list operations support ID-based endpoints)
    ResultList<Map<String, Object>> inputPorts = getInputPorts(dataProduct.getId(), 10, 0);
    ResultList<Map<String, Object>> outputPorts = getOutputPorts(dataProduct.getId(), 10, 0);

    assertEquals(1, inputPorts.getPaging().getTotal());
    assertEquals(1, outputPorts.getPaging().getTotal());
    assertEquals(table1.getId(), getEntityId(inputPorts.getData().get(0)));
    assertEquals(table2.getId(), getEntityId(outputPorts.getData().get(0)));
  }

  @Test
  void test_paginationOffsetBeyondTotal(TestNamespace ns) throws Exception {
    Domain domain = getOrCreateDomain(ns);

    CreateDataProduct create =
        new CreateDataProduct()
            .withName(ns.prefix("dp_offset_beyond"))
            .withDescription("Data product for offset beyond total test")
            .withDomains(List.of(domain.getFullyQualifiedName()));
    DataProduct dataProduct = createEntity(create);

    Table table1 = createTestTable(ns, "offset_test_1", domain);
    Table table2 = createTestTable(ns, "offset_test_2", domain);

    bulkAddInputPorts(
        dataProduct.getFullyQualifiedName(),
        new BulkAssets()
            .withAssets(List.of(table1.getEntityReference(), table2.getEntityReference())));

    // Request with offset beyond total
    ResultList<Map<String, Object>> result = getInputPorts(dataProduct.getId(), 10, 100);
    assertEquals(2, result.getPaging().getTotal());
    assertEquals(0, result.getData().size());

    // Test via portsView as well
    DataProductPortsView portsView = getPortsView(dataProduct.getId(), 10, 100, 10, 100);
    assertEquals(2, portsView.getInputPorts().getPaging().getTotal());
    assertEquals(0, portsView.getInputPorts().getData().size());
  }

  @Test
  void test_bulkRemoveMultiplePorts(TestNamespace ns) throws Exception {
    Domain domain = getOrCreateDomain(ns);

    CreateDataProduct create =
        new CreateDataProduct()
            .withName(ns.prefix("dp_bulk_remove"))
            .withDescription("Data product for bulk remove ports test")
            .withDomains(List.of(domain.getFullyQualifiedName()));
    DataProduct dataProduct = createEntity(create);

    Table table1 = createTestTable(ns, "bulk_remove_1", domain);
    Table table2 = createTestTable(ns, "bulk_remove_2", domain);
    Table table3 = createTestTable(ns, "bulk_remove_3", domain);

    // Add all ports
    bulkAddInputPorts(
        dataProduct.getFullyQualifiedName(),
        new BulkAssets()
            .withAssets(
                List.of(
                    table1.getEntityReference(),
                    table2.getEntityReference(),
                    table3.getEntityReference())));

    assertEquals(3, getInputPorts(dataProduct.getId(), 10, 0).getPaging().getTotal());

    // Remove multiple ports at once
    SdkClients.adminClient()
        .dataProducts()
        .inputPorts(dataProduct.getFullyQualifiedName())
        .remove(
            new BulkAssets()
                .withAssets(List.of(table1.getEntityReference(), table3.getEntityReference())));

    ResultList<Map<String, Object>> afterRemove = getInputPorts(dataProduct.getId(), 10, 0);
    assertEquals(1, afterRemove.getPaging().getTotal());
    assertEquals(table2.getId(), getEntityId(afterRemove.getData().get(0)));
  }

  @Test
  void test_addPortsById(TestNamespace ns) throws Exception {
    Domain domain = getOrCreateDomain(ns);

    CreateDataProduct create =
        new CreateDataProduct()
            .withName(ns.prefix("dp_add_by_id"))
            .withDescription("Data product for add ports by ID test")
            .withDomains(List.of(domain.getFullyQualifiedName()));
    DataProduct dataProduct = createEntity(create);

    Table table1 = createTestTable(ns, "add_by_id_input", domain);
    Table table2 = createTestTable(ns, "add_by_id_output", domain);

    // Add input port by ID
    SdkClients.adminClient()
        .dataProducts()
        .inputPorts(dataProduct.getId())
        .add(new BulkAssets().withAssets(List.of(table1.getEntityReference())));

    // Add table2 as data product asset first, then as output port by ID
    bulkAddAssets(
        dataProduct.getFullyQualifiedName(),
        new BulkAssets().withAssets(List.of(table2.getEntityReference())));
    SdkClients.adminClient()
        .dataProducts()
        .outputPorts(dataProduct.getId())
        .add(new BulkAssets().withAssets(List.of(table2.getEntityReference())));

    // Verify ports were added
    ResultList<Map<String, Object>> inputPorts = getInputPorts(dataProduct.getId(), 10, 0);
    ResultList<Map<String, Object>> outputPorts = getOutputPorts(dataProduct.getId(), 10, 0);

    assertEquals(1, inputPorts.getPaging().getTotal());
    assertEquals(1, outputPorts.getPaging().getTotal());
    assertEquals(table1.getId(), getEntityId(inputPorts.getData().get(0)));
    assertEquals(table2.getId(), getEntityId(outputPorts.getData().get(0)));
  }

  @Test
  void test_removePortsById(TestNamespace ns) throws Exception {
    Domain domain = getOrCreateDomain(ns);

    CreateDataProduct create =
        new CreateDataProduct()
            .withName(ns.prefix("dp_remove_by_id"))
            .withDescription("Data product for remove ports by ID test")
            .withDomains(List.of(domain.getFullyQualifiedName()));
    DataProduct dataProduct = createEntity(create);

    Table table1 = createTestTable(ns, "remove_by_id_input1", domain);
    Table table2 = createTestTable(ns, "remove_by_id_input2", domain);
    Table table3 = createTestTable(ns, "remove_by_id_output1", domain);
    Table table4 = createTestTable(ns, "remove_by_id_output2", domain);

    // Add ports by name first
    bulkAddInputPorts(
        dataProduct.getFullyQualifiedName(),
        new BulkAssets()
            .withAssets(List.of(table1.getEntityReference(), table2.getEntityReference())));
    bulkAddOutputPorts(
        dataProduct.getFullyQualifiedName(),
        new BulkAssets()
            .withAssets(List.of(table3.getEntityReference(), table4.getEntityReference())));

    assertEquals(2, getInputPorts(dataProduct.getId(), 10, 0).getPaging().getTotal());
    assertEquals(2, getOutputPorts(dataProduct.getId(), 10, 0).getPaging().getTotal());

    // Remove input port by ID
    SdkClients.adminClient()
        .dataProducts()
        .inputPorts(dataProduct.getId())
        .remove(new BulkAssets().withAssets(List.of(table1.getEntityReference())));

    // Remove output port by ID
    SdkClients.adminClient()
        .dataProducts()
        .outputPorts(dataProduct.getId())
        .remove(new BulkAssets().withAssets(List.of(table3.getEntityReference())));

    // Verify correct ports were removed
    ResultList<Map<String, Object>> inputPorts = getInputPorts(dataProduct.getId(), 10, 0);
    ResultList<Map<String, Object>> outputPorts = getOutputPorts(dataProduct.getId(), 10, 0);

    assertEquals(1, inputPorts.getPaging().getTotal());
    assertEquals(1, outputPorts.getPaging().getTotal());
    assertEquals(table2.getId(), getEntityId(inputPorts.getData().get(0)));
    assertEquals(table4.getId(), getEntityId(outputPorts.getData().get(0)));
  }

  @Test
  void test_portsViewById(TestNamespace ns) throws Exception {
    Domain domain = getOrCreateDomain(ns);

    CreateDataProduct create =
        new CreateDataProduct()
            .withName(ns.prefix("dp_portsview_by_id"))
            .withDescription("Data product for ports view by ID test")
            .withDomains(List.of(domain.getFullyQualifiedName()));
    DataProduct dataProduct = createEntity(create);

    Table table1 = createTestTable(ns, "portsview_id_input", domain);
    Table table2 = createTestTable(ns, "portsview_id_output", domain);

    // Add table2 as data product asset (required for output port)
    bulkAddAssets(
        dataProduct.getFullyQualifiedName(),
        new BulkAssets().withAssets(List.of(table2.getEntityReference())));

    // Add ports using ID-based API
    SdkClients.adminClient()
        .dataProducts()
        .inputPorts(dataProduct.getId())
        .add(new BulkAssets().withAssets(List.of(table1.getEntityReference())));
    SdkClients.adminClient()
        .dataProducts()
        .outputPorts(dataProduct.getId())
        .add(new BulkAssets().withAssets(List.of(table2.getEntityReference())));

    // Get ports view by ID
    DataProductPortsView portsViewById =
        SdkClients.adminClient().dataProducts().portsView(dataProduct.getId()).get();

    assertEquals(1, portsViewById.getInputPorts().getPaging().getTotal());
    assertEquals(1, portsViewById.getOutputPorts().getPaging().getTotal());
    assertEquals(
        table1.getId(),
        getEntityId(portsViewById.getInputPorts().getData().get(0).getAdditionalProperties()));
    assertEquals(
        table2.getId(),
        getEntityId(portsViewById.getOutputPorts().getData().get(0).getAdditionalProperties()));

    // Get ports view by name and compare
    DataProductPortsView portsViewByName =
        SdkClients.adminClient()
            .dataProducts()
            .portsView(dataProduct.getFullyQualifiedName())
            .get();

    assertEquals(
        portsViewById.getInputPorts().getPaging().getTotal(),
        portsViewByName.getInputPorts().getPaging().getTotal());
    assertEquals(
        portsViewById.getOutputPorts().getPaging().getTotal(),
        portsViewByName.getOutputPorts().getPaging().getTotal());
  }

  @Test
  void test_portsWithFieldsParameter(TestNamespace ns) throws Exception {
    Domain domain = getOrCreateDomain(ns);

    CreateDataProduct create =
        new CreateDataProduct()
            .withName(ns.prefix("dp_ports_fields"))
            .withDescription("Data product for ports fields test")
            .withDomains(List.of(domain.getFullyQualifiedName()));
    DataProduct dataProduct = createEntity(create);

    Table table1 = createTestTable(ns, "ports_fields_input", domain);
    Table table2 = createTestTable(ns, "ports_fields_output", domain);

    bulkAddInputPorts(
        dataProduct.getFullyQualifiedName(),
        new BulkAssets().withAssets(List.of(table1.getEntityReference())));
    bulkAddOutputPorts(
        dataProduct.getFullyQualifiedName(),
        new BulkAssets().withAssets(List.of(table2.getEntityReference())));

    // Test without fields parameter - should not include owners/tags
    ResultList<Map<String, Object>> inputPortsNoFields = getInputPorts(dataProduct.getId(), 10, 0);
    assertEquals(1, inputPortsNoFields.getPaging().getTotal());
    Map<String, Object> portNoFields = inputPortsNoFields.getData().get(0);
    assertNotNull(portNoFields.get("id"));
    assertNotNull(portNoFields.get("name"));

    // Test with fields=owners - should include owners
    ResultList<Map<String, Object>> inputPortsWithOwners =
        getInputPorts(dataProduct.getId(), "owners", 10, 0);
    assertEquals(1, inputPortsWithOwners.getPaging().getTotal());
    Map<String, Object> portWithOwners = inputPortsWithOwners.getData().get(0);
    assertNotNull(portWithOwners.get("id"));

    // Test with fields=owners,tags - should include both
    ResultList<Map<String, Object>> inputPortsWithMultipleFields =
        getInputPorts(dataProduct.getId(), "owners,tags", 10, 0);
    assertEquals(1, inputPortsWithMultipleFields.getPaging().getTotal());

    // Test output ports with fields
    ResultList<Map<String, Object>> outputPortsWithFields =
        getOutputPorts(dataProduct.getId(), "owners,tags", 10, 0);
    assertEquals(1, outputPortsWithFields.getPaging().getTotal());

    // Test portsView with fields
    DataProductPortsView portsViewWithFields =
        getPortsView(dataProduct.getId(), "owners,tags", 10, 0, 10, 0);
    assertNotNull(portsViewWithFields.getInputPorts());
    assertEquals(1, portsViewWithFields.getInputPorts().getPaging().getTotal());
    assertNotNull(portsViewWithFields.getOutputPorts());
    assertEquals(1, portsViewWithFields.getOutputPorts().getPaging().getTotal());

    // Test portsView without fields
    DataProductPortsView portsViewNoFields = getPortsView(dataProduct.getId(), 10, 0, 10, 0);
    assertNotNull(portsViewNoFields.getInputPorts());
    assertEquals(1, portsViewNoFields.getInputPorts().getPaging().getTotal());
  }

  @Test
  void test_portsReturnEntityType(TestNamespace ns) throws Exception {
    Domain domain = getOrCreateDomain(ns);

    CreateDataProduct create =
        new CreateDataProduct()
            .withName(ns.prefix("dp_entity_type_test"))
            .withDescription("Data product to verify entityType is returned")
            .withDomains(List.of(domain.getFullyQualifiedName()));
    DataProduct dataProduct = createEntity(create);

    Table inputTable = createTestTable(ns, "entity_type_input", domain);
    Table outputTable = createTestTable(ns, "entity_type_output", domain);

    bulkAddInputPorts(
        dataProduct.getFullyQualifiedName(),
        new BulkAssets().withAssets(List.of(inputTable.getEntityReference())));

    bulkAddOutputPorts(
        dataProduct.getFullyQualifiedName(),
        new BulkAssets().withAssets(List.of(outputTable.getEntityReference())));

    // Verify entityType is returned in input ports response
    ResultList<Map<String, Object>> inputPorts = getInputPorts(dataProduct.getId(), 10, 0);
    assertEquals(1, inputPorts.getPaging().getTotal());
    Map<String, Object> inputPort = inputPorts.getData().get(0);
    assertNotNull(
        inputPort.get("entityType"), "entityType should be present in input port response");
    assertEquals(
        "table", inputPort.get("entityType"), "entityType should be 'table' for table entity");
    assertEquals(inputTable.getId(), getEntityId(inputPort));

    // Verify entityType is returned in output ports response
    ResultList<Map<String, Object>> outputPorts = getOutputPorts(dataProduct.getId(), 10, 0);
    assertEquals(1, outputPorts.getPaging().getTotal());
    Map<String, Object> outputPort = outputPorts.getData().get(0);
    assertNotNull(
        outputPort.get("entityType"), "entityType should be present in output port response");
    assertEquals(
        "table", outputPort.get("entityType"), "entityType should be 'table' for table entity");
    assertEquals(outputTable.getId(), getEntityId(outputPort));

    // Verify entityType is returned in portsView response
    DataProductPortsView portsView = getPortsView(dataProduct.getId(), 10, 0, 10, 0);
    assertNotNull(portsView.getInputPorts());
    assertEquals(1, portsView.getInputPorts().getData().size());
    Map<String, Object> portsViewInput =
        portsView.getInputPorts().getData().get(0).getAdditionalProperties();
    assertNotNull(
        portsViewInput.get("entityType"), "entityType should be present in portsView input");
    assertEquals("table", portsViewInput.get("entityType"));

    assertNotNull(portsView.getOutputPorts());
    assertEquals(1, portsView.getOutputPorts().getData().size());
    Map<String, Object> portsViewOutput =
        portsView.getOutputPorts().getData().get(0).getAdditionalProperties();
    assertNotNull(
        portsViewOutput.get("entityType"), "entityType should be present in portsView output");
    assertEquals("table", portsViewOutput.get("entityType"));
  }

  @Test
  void test_portsEntityTypeWithMultipleTables(TestNamespace ns) throws Exception {
    Domain domain = getOrCreateDomain(ns);

    CreateDataProduct create =
        new CreateDataProduct()
            .withName(ns.prefix("dp_multiple_tables_entity_type"))
            .withDescription("Data product to verify entityType with multiple tables")
            .withDomains(List.of(domain.getFullyQualifiedName()));
    DataProduct dataProduct = createEntity(create);

    Table table1 = createTestTable(ns, "multi_table_1", domain);
    Table table2 = createTestTable(ns, "multi_table_2", domain);
    Table table3 = createTestTable(ns, "multi_table_3", domain);

    bulkAddInputPorts(
        dataProduct.getFullyQualifiedName(),
        new BulkAssets()
            .withAssets(
                List.of(
                    table1.getEntityReference(),
                    table2.getEntityReference(),
                    table3.getEntityReference())));

    // Verify all ports have entityType set correctly
    ResultList<Map<String, Object>> inputPorts = getInputPorts(dataProduct.getId(), 10, 0);
    assertEquals(3, inputPorts.getPaging().getTotal());

    for (Map<String, Object> port : inputPorts.getData()) {
      assertNotNull(port.get("entityType"), "Each port should have entityType");
      assertEquals("table", port.get("entityType"), "All ports should have entityType 'table'");
      assertNotNull(port.get("id"), "Each port should have id");
      assertNotNull(port.get("name"), "Each port should have name");
    }
  }

  @Test
  void test_portsEntityTypeAcrossDifferentEntityTypes(TestNamespace ns) throws Exception {
    Domain domain = getOrCreateDomain(ns);

    CreateDataProduct create =
        new CreateDataProduct()
            .withName(ns.prefix("dp_mixed_entity_types"))
            .withDescription("Data product to verify entityType across different entity types")
            .withDomains(List.of(domain.getFullyQualifiedName()));
    DataProduct dataProduct = createEntity(create);

    // Create different entity types
    Table table = createTestTable(ns, "mixed_table", domain);
    Dashboard dashboard = createTestDashboard(ns, "mixed_dashboard", domain);
    Topic topic = createTestTopic(ns, "mixed_topic", domain);

    // Add table and dashboard as input ports
    bulkAddInputPorts(
        dataProduct.getFullyQualifiedName(),
        new BulkAssets()
            .withAssets(List.of(table.getEntityReference(), dashboard.getEntityReference())));

    // Add topic as output port
    bulkAddOutputPorts(
        dataProduct.getFullyQualifiedName(),
        new BulkAssets().withAssets(List.of(topic.getEntityReference())));

    // Verify input ports have correct entityType for each entity
    ResultList<Map<String, Object>> inputPorts = getInputPorts(dataProduct.getId(), 10, 0);
    assertEquals(2, inputPorts.getPaging().getTotal());

    boolean foundTable = false;
    boolean foundDashboard = false;

    for (Map<String, Object> port : inputPorts.getData()) {
      assertNotNull(port.get("entityType"), "Each port should have entityType");
      String entityType = (String) port.get("entityType");
      UUID portId = getEntityId(port);

      if (portId.equals(table.getId())) {
        assertEquals("table", entityType, "Table entity should have entityType 'table'");
        foundTable = true;
      } else if (portId.equals(dashboard.getId())) {
        assertEquals(
            "dashboard", entityType, "Dashboard entity should have entityType 'dashboard'");
        foundDashboard = true;
      }
    }

    assertTrue(foundTable, "Table should be found in input ports");
    assertTrue(foundDashboard, "Dashboard should be found in input ports");

    // Verify output ports have correct entityType for topic
    ResultList<Map<String, Object>> outputPorts = getOutputPorts(dataProduct.getId(), 10, 0);
    assertEquals(1, outputPorts.getPaging().getTotal());

    Map<String, Object> outputPort = outputPorts.getData().get(0);
    assertNotNull(outputPort.get("entityType"), "Output port should have entityType");
    assertEquals(
        "topic", outputPort.get("entityType"), "Topic entity should have entityType 'topic'");
    assertEquals(topic.getId(), getEntityId(outputPort));

    // Verify portsView also returns correct entityTypes
    DataProductPortsView portsView = getPortsView(dataProduct.getId(), 10, 0, 10, 0);

    // Verify input ports in portsView
    assertEquals(2, portsView.getInputPorts().getData().size());
    for (int i = 0; i < portsView.getInputPorts().getData().size(); i++) {
      Map<String, Object> port =
          portsView.getInputPorts().getData().get(i).getAdditionalProperties();
      assertNotNull(port.get("entityType"), "PortsView input should have entityType");
      String entityType = (String) port.get("entityType");
      assertTrue(
          entityType.equals("table") || entityType.equals("dashboard"),
          "EntityType should be 'table' or 'dashboard', got: " + entityType);
    }

    // Verify output ports in portsView
    assertEquals(1, portsView.getOutputPorts().getData().size());
    Map<String, Object> portsViewOutput =
        portsView.getOutputPorts().getData().get(0).getAdditionalProperties();
    assertNotNull(portsViewOutput.get("entityType"), "PortsView output should have entityType");
    assertEquals("topic", portsViewOutput.get("entityType"));
  }

  @Test
  void test_invalidFieldsValidation_inputPorts(TestNamespace ns) throws Exception {
    Domain domain = getOrCreateDomain(ns);

    CreateDataProduct create =
        new CreateDataProduct()
            .withName(ns.prefix("dp_invalid_fields_input"))
            .withDescription("Data product for invalid fields test")
            .withDomains(List.of(domain.getFullyQualifiedName()));
    DataProduct dataProduct = createEntity(create);

    Table table = createTestTable(ns, "invalid_fields_table", domain);

    bulkAddInputPorts(
        dataProduct.getFullyQualifiedName(),
        new BulkAssets().withAssets(List.of(table.getEntityReference())));

    InvalidRequestException exception =
        assertThrows(
            InvalidRequestException.class,
            () -> getInputPorts(dataProduct.getId(), "invalidField", 10, 0),
            "Should throw exception for invalid field");
    assertEquals(400, exception.getStatusCode(), "Should return 400 for invalid field");
    assertTrue(
        exception.getMessage().contains("Invalid field"),
        "Error message should mention invalid field");
  }

  @Test
  void test_invalidFieldsValidation_outputPorts(TestNamespace ns) throws Exception {
    Domain domain = getOrCreateDomain(ns);

    CreateDataProduct create =
        new CreateDataProduct()
            .withName(ns.prefix("dp_invalid_fields_output"))
            .withDescription("Data product for invalid fields test")
            .withDomains(List.of(domain.getFullyQualifiedName()));
    DataProduct dataProduct = createEntity(create);

    Table table = createTestTable(ns, "invalid_fields_output_table", domain);

    bulkAddOutputPorts(
        dataProduct.getFullyQualifiedName(),
        new BulkAssets().withAssets(List.of(table.getEntityReference())));

    InvalidRequestException exception =
        assertThrows(
            InvalidRequestException.class,
            () -> getOutputPorts(dataProduct.getId(), "nonExistentField", 10, 0),
            "Should throw exception for invalid field");
    assertEquals(400, exception.getStatusCode(), "Should return 400 for invalid field");
    assertTrue(
        exception.getMessage().contains("Invalid field"),
        "Error message should mention invalid field");
  }

  @Test
  void test_invalidFieldsValidation_portsView(TestNamespace ns) throws Exception {
    Domain domain = getOrCreateDomain(ns);

    CreateDataProduct create =
        new CreateDataProduct()
            .withName(ns.prefix("dp_invalid_fields_portsview"))
            .withDescription("Data product for invalid fields test")
            .withDomains(List.of(domain.getFullyQualifiedName()));
    DataProduct dataProduct = createEntity(create);

    InvalidRequestException exception =
        assertThrows(
            InvalidRequestException.class,
            () -> getPortsView(dataProduct.getId(), "badField,anotherBadField", 10, 0, 10, 0),
            "Should throw exception for invalid fields");
    assertEquals(400, exception.getStatusCode(), "Should return 400 for invalid fields");
    assertTrue(
        exception.getMessage().contains("Invalid field"),
        "Error message should mention invalid field");
  }

  @Test
  void test_validFieldsAccepted(TestNamespace ns) throws Exception {
    Domain domain = getOrCreateDomain(ns);

    CreateDataProduct create =
        new CreateDataProduct()
            .withName(ns.prefix("dp_valid_fields"))
            .withDescription("Data product for valid fields test")
            .withDomains(List.of(domain.getFullyQualifiedName()));
    DataProduct dataProduct = createEntity(create);

    Table inputTable = createTestTable(ns, "valid_fields_input", domain);
    Table outputTable = createTestTable(ns, "valid_fields_output", domain);

    bulkAddInputPorts(
        dataProduct.getFullyQualifiedName(),
        new BulkAssets().withAssets(List.of(inputTable.getEntityReference())));
    bulkAddOutputPorts(
        dataProduct.getFullyQualifiedName(),
        new BulkAssets().withAssets(List.of(outputTable.getEntityReference())));

    ResultList<Map<String, Object>> inputPorts =
        getInputPorts(dataProduct.getId(), "owners,tags,followers", 10, 0);
    assertEquals(1, inputPorts.getPaging().getTotal());

    ResultList<Map<String, Object>> outputPorts =
        getOutputPorts(dataProduct.getId(), "domains,votes,extension", 10, 0);
    assertEquals(1, outputPorts.getPaging().getTotal());

    DataProductPortsView portsView = getPortsView(dataProduct.getId(), "owners,tags", 10, 0, 10, 0);
    assertNotNull(portsView.getInputPorts());
    assertNotNull(portsView.getOutputPorts());
  }

  @Test
  void test_mixedValidInvalidFields(TestNamespace ns) throws Exception {
    Domain domain = getOrCreateDomain(ns);

    CreateDataProduct create =
        new CreateDataProduct()
            .withName(ns.prefix("dp_mixed_fields"))
            .withDescription("Data product for mixed fields test")
            .withDomains(List.of(domain.getFullyQualifiedName()));
    DataProduct dataProduct = createEntity(create);

    InvalidRequestException exception =
        assertThrows(
            InvalidRequestException.class,
            () -> getInputPorts(dataProduct.getId(), "owners,invalidField,tags", 10, 0),
            "Should throw exception when mix of valid and invalid fields");
    assertEquals(400, exception.getStatusCode(), "Should return 400 for invalid field");
    assertTrue(
        exception.getMessage().contains("invalidField"),
        "Error message should mention the invalid field name");
  }

  @Test
  void test_assetCannotBeBothInputAndOutputPort(TestNamespace ns) throws Exception {
    Domain domain = getOrCreateDomain(ns);

    CreateDataProduct create =
        new CreateDataProduct()
            .withName(ns.prefix("dp_port_exclusivity"))
            .withDescription("Data product for port exclusivity test")
            .withDomains(List.of(domain.getFullyQualifiedName()));
    DataProduct dataProduct = createEntity(create);

    Table table1 = createTestTable(ns, "excl_1", domain);
    Table table2 = createTestTable(ns, "excl_2", domain);
    Table table3 = createTestTable(ns, "excl_3", domain);

    // Add table1 and table2 as input ports
    bulkAddInputPorts(
        dataProduct.getFullyQualifiedName(),
        new BulkAssets()
            .withAssets(List.of(table1.getEntityReference(), table2.getEntityReference())));

    // Add table1 and table3 as data product assets (required for output ports)
    bulkAddAssets(
        dataProduct.getFullyQualifiedName(),
        new BulkAssets()
            .withAssets(List.of(table1.getEntityReference(), table3.getEntityReference())));

    // Try adding table1 (already input port) and table3 (new) as output ports via SDK directly
    BulkOperationResult result =
        SdkClients.adminClient()
            .dataProducts()
            .outputPorts(dataProduct.getFullyQualifiedName())
            .add(
                new BulkAssets()
                    .withAssets(List.of(table1.getEntityReference(), table3.getEntityReference())));

    // table1 should fail, table3 should succeed
    assertEquals(2, result.getNumberOfRowsProcessed());
    assertEquals(1, result.getNumberOfRowsPassed());
    assertEquals(1, result.getNumberOfRowsFailed());
    assertEquals(ApiStatus.PARTIAL_SUCCESS, result.getStatus());
    assertEquals(1, result.getSuccessRequest().size());
    assertEquals(
        table3.getId(),
        JsonUtils.convertValue(
                result.getSuccessRequest().get(0).getRequest(), EntityReference.class)
            .getId());
    assertEquals(1, result.getFailedRequest().size());
    assertEquals(
        table1.getId(),
        JsonUtils.convertValue(result.getFailedRequest().get(0).getRequest(), EntityReference.class)
            .getId());
    assertTrue(
        result
            .getFailedRequest()
            .get(0)
            .getMessage()
            .contains("is already an input port of this data product"));

    // Verify output ports only contain table3
    ResultList<Map<String, Object>> outputPorts = getOutputPorts(dataProduct.getId(), 10, 0);
    assertEquals(1, outputPorts.getPaging().getTotal());
    assertEquals(table3.getId(), getEntityId(outputPorts.getData().get(0)));

    // Verify input ports unchanged
    ResultList<Map<String, Object>> inputPorts = getInputPorts(dataProduct.getId(), 10, 0);
    assertEquals(2, inputPorts.getPaging().getTotal());
  }

  @Test
  void test_assetCannotBeAddedToInputIfAlreadyOutputPort(TestNamespace ns) throws Exception {
    Domain domain = getOrCreateDomain(ns);

    CreateDataProduct create =
        new CreateDataProduct()
            .withName(ns.prefix("dp_port_excl_reverse"))
            .withDescription("Data product for reverse port exclusivity test")
            .withDomains(List.of(domain.getFullyQualifiedName()));
    DataProduct dataProduct = createEntity(create);

    Table table = createTestTable(ns, "excl_rev_1", domain);

    // Add as output port (helper adds as data product asset first)
    bulkAddOutputPorts(
        dataProduct.getFullyQualifiedName(),
        new BulkAssets().withAssets(List.of(table.getEntityReference())));

    // Try adding same asset as input port — should fail with 400
    InvalidRequestException exception =
        assertThrows(
            InvalidRequestException.class,
            () ->
                SdkClients.adminClient()
                    .dataProducts()
                    .inputPorts(dataProduct.getFullyQualifiedName())
                    .add(new BulkAssets().withAssets(List.of(table.getEntityReference()))));
    BulkOperationResult result =
        JsonUtils.readValue(exception.getResponseBody(), BulkOperationResult.class);
    assertEquals(ApiStatus.FAILURE, result.getStatus());
    assertEquals(1, result.getNumberOfRowsFailed());
    assertEquals(0, result.getNumberOfRowsPassed());
    assertTrue(
        result
            .getFailedRequest()
            .get(0)
            .getMessage()
            .contains("is already an output port of this data product"));
  }

  @Test
  void test_assetCanBeMovedBetweenPortsAfterRemoval(TestNamespace ns) throws Exception {
    Domain domain = getOrCreateDomain(ns);

    CreateDataProduct create =
        new CreateDataProduct()
            .withName(ns.prefix("dp_port_move"))
            .withDescription("Data product for port move test")
            .withDomains(List.of(domain.getFullyQualifiedName()));
    DataProduct dataProduct = createEntity(create);

    Table table = createTestTable(ns, "move_1", domain);

    // Add as data product asset (required for output ports later)
    bulkAddAssets(
        dataProduct.getFullyQualifiedName(),
        new BulkAssets().withAssets(List.of(table.getEntityReference())));

    // Add as input port
    bulkAddInputPorts(
        dataProduct.getFullyQualifiedName(),
        new BulkAssets().withAssets(List.of(table.getEntityReference())));

    // Remove from input ports
    SdkClients.adminClient()
        .dataProducts()
        .inputPorts(dataProduct.getFullyQualifiedName())
        .remove(new BulkAssets().withAssets(List.of(table.getEntityReference())));

    // Now adding as output port should succeed
    BulkOperationResult result =
        SdkClients.adminClient()
            .dataProducts()
            .outputPorts(dataProduct.getFullyQualifiedName())
            .add(new BulkAssets().withAssets(List.of(table.getEntityReference())));

    assertEquals(ApiStatus.SUCCESS, result.getStatus());
    assertEquals(1, result.getNumberOfRowsPassed());

    ResultList<Map<String, Object>> outputPorts = getOutputPorts(dataProduct.getId(), 10, 0);
    assertEquals(1, outputPorts.getPaging().getTotal());
    assertEquals(table.getId(), getEntityId(outputPorts.getData().get(0)));
  }

  @Test
  void test_outputPortRequiresAssetBelongsToDataProduct(TestNamespace ns) throws Exception {
    Domain domain = getOrCreateDomain(ns);

    CreateDataProduct create =
        new CreateDataProduct()
            .withName(ns.prefix("dp_output_asset_check"))
            .withDescription("Data product for output port asset validation")
            .withDomains(List.of(domain.getFullyQualifiedName()));
    DataProduct dataProduct = createEntity(create);

    Table table = createTestTable(ns, "not_dp_asset", domain);

    // Try adding as output port without being a data product asset — should fail with 400
    InvalidRequestException exception =
        assertThrows(
            InvalidRequestException.class,
            () ->
                SdkClients.adminClient()
                    .dataProducts()
                    .outputPorts(dataProduct.getFullyQualifiedName())
                    .add(new BulkAssets().withAssets(List.of(table.getEntityReference()))));
    BulkOperationResult result =
        JsonUtils.readValue(exception.getResponseBody(), BulkOperationResult.class);
    assertEquals(ApiStatus.FAILURE, result.getStatus());
    assertEquals(1, result.getNumberOfRowsFailed());
    assertEquals(0, result.getNumberOfRowsPassed());
    assertTrue(
        result.getFailedRequest().get(0).getMessage().contains("must belong to the data product"));
  }

  @Test
  void test_outputPortSucceedsAfterAddingAsDataProductAsset(TestNamespace ns) throws Exception {
    Domain domain = getOrCreateDomain(ns);

    CreateDataProduct create =
        new CreateDataProduct()
            .withName(ns.prefix("dp_output_after_asset"))
            .withDescription("Data product for output port after asset add")
            .withDomains(List.of(domain.getFullyQualifiedName()));
    DataProduct dataProduct = createEntity(create);

    Table table = createTestTable(ns, "will_be_asset", domain);

    // First fails — not a data product asset, returns 400
    InvalidRequestException failException =
        assertThrows(
            InvalidRequestException.class,
            () ->
                SdkClients.adminClient()
                    .dataProducts()
                    .outputPorts(dataProduct.getFullyQualifiedName())
                    .add(new BulkAssets().withAssets(List.of(table.getEntityReference()))));
    BulkOperationResult failResult =
        JsonUtils.readValue(failException.getResponseBody(), BulkOperationResult.class);
    assertEquals(ApiStatus.FAILURE, failResult.getStatus());

    // Add as data product asset
    bulkAddAssets(
        dataProduct.getFullyQualifiedName(),
        new BulkAssets().withAssets(List.of(table.getEntityReference())));

    // Now succeeds
    BulkOperationResult successResult =
        SdkClients.adminClient()
            .dataProducts()
            .outputPorts(dataProduct.getFullyQualifiedName())
            .add(new BulkAssets().withAssets(List.of(table.getEntityReference())));

    assertEquals(ApiStatus.SUCCESS, successResult.getStatus());
    assertEquals(1, successResult.getNumberOfRowsPassed());
  }

  @Test
  void test_inputPortDoesNotRequireDataProductAsset(TestNamespace ns) throws Exception {
    Domain domain = getOrCreateDomain(ns);

    CreateDataProduct create =
        new CreateDataProduct()
            .withName(ns.prefix("dp_input_no_asset_req"))
            .withDescription("Data product for input port no asset requirement")
            .withDomains(List.of(domain.getFullyQualifiedName()));
    DataProduct dataProduct = createEntity(create);

    Table table = createTestTable(ns, "external_input", domain);

    // Input port should succeed without being a data product asset
    bulkAddInputPorts(
        dataProduct.getFullyQualifiedName(),
        new BulkAssets().withAssets(List.of(table.getEntityReference())));

    ResultList<Map<String, Object>> inputPorts = getInputPorts(dataProduct.getId(), 10, 0);
    assertEquals(1, inputPorts.getPaging().getTotal());
  }

  /**
   * The output port picker lists data assets with the query filter
   * getQueryFilterForDataProductPorts builds: the data product's assets, minus its input ports
   * by id. That only works once adding an asset has written the data product into its search
   * document.
   */
  @Test
  void test_outputPortPickerSearchListsOnlyDataProductAssets(TestNamespace ns) throws Exception {
    Domain domain = getOrCreateDomain(ns);
    DataProduct dataProduct =
        createEntity(
            new CreateDataProduct()
                .withName(ns.prefix("dp_output_picker"))
                .withDescription("Data product for the output port picker search")
                .withDomains(List.of(domain.getFullyQualifiedName())));
    Table member = createTestTable(ns, "picker_member", domain);
    Table inputPort = createTestTable(ns, "picker_input_port", domain);
    // In the same domain, but not in the data product.
    createTestTable(ns, "picker_outsider", domain);

    bulkAddAssets(
        dataProduct.getFullyQualifiedName(),
        new BulkAssets()
            .withAssets(List.of(member.getEntityReference(), inputPort.getEntityReference())));
    bulkAddInputPorts(
        dataProduct.getFullyQualifiedName(),
        new BulkAssets().withAssets(List.of(inputPort.getEntityReference())));

    String queryFilter =
        JsonUtils.pojoToJson(
            Map.of(
                "query",
                Map.of(
                    "bool",
                    Map.of(
                        "must",
                        List.of(
                            Map.of(
                                "term",
                                Map.of(
                                    "dataProducts.fullyQualifiedName",
                                    dataProduct.getFullyQualifiedName()))),
                        "must_not",
                        List.of(
                            Map.of("ids", Map.of("values", List.of(inputPort.getId().toString()))),
                            Map.of("term", Map.of("entityType", "tableColumn")))))));

    Awaitility.await("Output port picker lists the data product's assets")
        .atMost(Duration.ofSeconds(30))
        .pollInterval(Duration.ofMillis(250))
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              String response =
                  SdkClients.adminClient()
                      .search()
                      .query("*")
                      .index("dataAsset")
                      .queryFilter(queryFilter)
                      .size(50)
                      .execute();
              Set<String> ids = new HashSet<>();
              JsonUtils.readTree(response)
                  .path("hits")
                  .path("hits")
                  .forEach(hit -> ids.add(hit.path("_source").path("id").asText()));
              // Neither the input port nor the asset outside the data product is offered.
              assertEquals(Set.of(member.getId().toString()), ids);
            });
  }

  @Test
  void concurrentPortAddsKeepBothEditsAndVersions(final TestNamespace ns) throws Exception {
    final Domain domain = getOrCreateDomain(ns);
    final DataProduct product =
        createEntity(
            new CreateDataProduct()
                .withName(ns.prefix("parallel_ports"))
                .withDescription("Product with concurrent port edits")
                .withDomains(List.of(domain.getFullyQualifiedName())));
    final List<Table> ports =
        List.of(
            createTestTable(ns, "first_port", domain), createTestTable(ns, "second_port", domain));
    final CyclicBarrier start = new CyclicBarrier(ports.size());
    final List<Callable<BulkOperationResult>> edits =
        ports.stream()
            .<Callable<BulkOperationResult>>map(
                port ->
                    () -> {
                      start.await(15, TimeUnit.SECONDS);
                      return addInputPortsWithResult(
                          product.getFullyQualifiedName(),
                          new BulkAssets().withAssets(List.of(port.getEntityReference())));
                    })
            .toList();
    try (var workers = Executors.newFixedThreadPool(ports.size())) {
      for (var edit : workers.invokeAll(edits, 30, TimeUnit.SECONDS)) {
        assertEquals(1, edit.get().getNumberOfRowsPassed());
      }
    }
    assertEquals(2, getInputPorts(product.getId(), 10, 0).getPaging().getTotal());
    assertEquals(3, getVersionHistory(product.getId()).getVersions().size());
  }

  @Test
  void test_removingAssetFromDataProductRemovesItFromOutputPorts(TestNamespace ns)
      throws Exception {
    Domain domain = getOrCreateDomain(ns);

    CreateDataProduct create =
        new CreateDataProduct()
            .withName(ns.prefix("dp_remove_asset_output"))
            .withDescription("Data product for asset removal output port cleanup test")
            .withDomains(List.of(domain.getFullyQualifiedName()));
    DataProduct dataProduct = createEntity(create);

    Table table1 = createTestTable(ns, "output_asset_1", domain);
    Table table2 = createTestTable(ns, "output_asset_2", domain);

    // Add both tables as assets of the data product
    bulkAddAssets(
        dataProduct.getFullyQualifiedName(),
        new BulkAssets()
            .withAssets(List.of(table1.getEntityReference(), table2.getEntityReference())));

    // Add both tables as output ports
    SdkClients.adminClient()
        .dataProducts()
        .outputPorts(dataProduct.getFullyQualifiedName())
        .add(
            new BulkAssets()
                .withAssets(List.of(table1.getEntityReference(), table2.getEntityReference())));

    // Verify both are output ports
    ResultList<Map<String, Object>> outputPorts = getOutputPorts(dataProduct.getId(), 10, 0);
    assertEquals(2, outputPorts.getPaging().getTotal());

    // Remove table1 from data product assets
    bulkRemoveAssets(
        dataProduct.getFullyQualifiedName(),
        new BulkAssets().withAssets(List.of(table1.getEntityReference())));

    // table1 should also be removed from output ports
    outputPorts = getOutputPorts(dataProduct.getId(), 10, 0);
    assertEquals(1, outputPorts.getPaging().getTotal());
    assertEquals(table2.getId(), getEntityId(outputPorts.getData().get(0)));
  }

  @Test
  void test_deletingAssetRemovesItFromPorts(TestNamespace ns) throws Exception {
    Domain domain = getOrCreateDomain(ns);

    CreateDataProduct create =
        new CreateDataProduct()
            .withName(ns.prefix("dp_delete_asset_port"))
            .withDescription("Data product for asset deletion port cleanup test")
            .withDomains(List.of(domain.getFullyQualifiedName()));
    DataProduct dataProduct = createEntity(create);

    Table inputTable = createTestTable(ns, "del_input", domain);
    Table outputTable = createTestTable(ns, "del_output", domain);
    Table survivingTable = createTestTable(ns, "del_surviving", domain);

    // Add input ports
    bulkAddInputPorts(
        dataProduct.getFullyQualifiedName(),
        new BulkAssets()
            .withAssets(
                List.of(inputTable.getEntityReference(), survivingTable.getEntityReference())));

    // Add output port
    bulkAddOutputPorts(
        dataProduct.getFullyQualifiedName(),
        new BulkAssets().withAssets(List.of(outputTable.getEntityReference())));

    // Verify ports before deletion
    assertEquals(2, getInputPorts(dataProduct.getId(), 10, 0).getPaging().getTotal());
    assertEquals(1, getOutputPorts(dataProduct.getId(), 10, 0).getPaging().getTotal());

    // Hard delete the input table asset
    Map<String, String> hardDeleteParams = Map.of("hardDelete", "true");
    SdkClients.adminClient().tables().delete(inputTable.getId().toString(), hardDeleteParams);

    // Verify input port is cleaned up
    ResultList<Map<String, Object>> inputPorts = getInputPorts(dataProduct.getId(), 10, 0);
    assertEquals(1, inputPorts.getPaging().getTotal());
    assertEquals(survivingTable.getId(), getEntityId(inputPorts.getData().get(0)));

    // Hard delete the output table asset
    SdkClients.adminClient().tables().delete(outputTable.getId().toString(), hardDeleteParams);

    // Verify output port is cleaned up
    ResultList<Map<String, Object>> outputPorts = getOutputPorts(dataProduct.getId(), 10, 0);
    assertEquals(0, outputPorts.getPaging().getTotal());
  }

  @Test
  void softDeletedExpert_notReturnedInSingleGet(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Domain domain = getOrCreateDomain(ns);

    String userName = ns.shortPrefix("expert_user");
    User expert =
        client
            .users()
            .create(
                new CreateUser()
                    .withName(userName)
                    .withEmail(userName + "@test.openmetadata.org")
                    .withDescription("Expert user for soft-delete test"));

    CreateDataProduct create =
        new CreateDataProduct()
            .withName(ns.prefix("dp_softdel_expert"))
            .withDescription("DataProduct for soft-delete expert test")
            .withDomains(List.of(domain.getFullyQualifiedName()))
            .withExperts(List.of(expert.getFullyQualifiedName()));
    DataProduct dp = createEntity(create);

    client.users().delete(expert.getId().toString());

    DataProduct byId = client.dataProducts().get(dp.getId().toString(), "experts");
    assertTrue(
        byId.getExperts() == null || byId.getExperts().isEmpty(),
        "Soft-deleted expert must not appear in single GET by ID");

    DataProduct byName = client.dataProducts().getByName(dp.getFullyQualifiedName(), "experts");
    assertTrue(
        byName.getExperts() == null || byName.getExperts().isEmpty(),
        "Soft-deleted expert must not appear in single GET by name");
  }

  @Test
  void softDeletedExpert_notReturnedInListEndpoint(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Domain domain = getOrCreateDomain(ns);

    String userName = ns.shortPrefix("expert_list_user");
    User expert =
        client
            .users()
            .create(
                new CreateUser()
                    .withName(userName)
                    .withEmail(userName + "@test.openmetadata.org")
                    .withDescription("Expert user for bulk soft-delete test"));

    CreateDataProduct create =
        new CreateDataProduct()
            .withName(ns.prefix("dp_softdel_expert_list"))
            .withDescription("DataProduct for soft-delete expert list test")
            .withDomains(List.of(domain.getFullyQualifiedName()))
            .withExperts(List.of(expert.getFullyQualifiedName()));
    DataProduct dp = createEntity(create);

    client.users().delete(expert.getId().toString());

    ListParams params =
        new ListParams()
            .setFields("experts")
            .withDomain(domain.getFullyQualifiedName())
            .withLimit(100);
    ListResponse<DataProduct> list = client.dataProducts().list(params);
    DataProduct listed =
        list.getData().stream()
            .filter(p -> p.getId().equals(dp.getId()))
            .findFirst()
            .orElseThrow(() -> new AssertionError("DataProduct not found in list"));
    assertTrue(
        listed.getExperts() == null || listed.getExperts().isEmpty(),
        "Soft-deleted expert must not appear in list endpoint");
  }

  @Test
  void softDeletedOwner_notReturnedInListEndpoint(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Domain domain = getOrCreateDomain(ns);

    String userName = ns.shortPrefix("owner_list_user");
    User owner =
        client
            .users()
            .create(
                new CreateUser()
                    .withName(userName)
                    .withEmail(userName + "@test.openmetadata.org")
                    .withDescription("Owner user for soft-delete list test"));

    CreateDataProduct create =
        new CreateDataProduct()
            .withName(ns.prefix("dp_softdel_owner_list"))
            .withDescription("DataProduct for soft-delete owner list test")
            .withDomains(List.of(domain.getFullyQualifiedName()))
            .withOwners(List.of(owner.getEntityReference()));
    DataProduct dp = createEntity(create);

    client.users().delete(owner.getId().toString());

    ListParams params =
        new ListParams()
            .setFields("owners")
            .withDomain(domain.getFullyQualifiedName())
            .withLimit(100);
    ListResponse<DataProduct> list = client.dataProducts().list(params);
    DataProduct listed =
        list.getData().stream()
            .filter(p -> p.getId().equals(dp.getId()))
            .findFirst()
            .orElseThrow(() -> new AssertionError("DataProduct not found in list"));
    assertTrue(
        listed.getOwners() == null || listed.getOwners().isEmpty(),
        "Soft-deleted owner must not appear in list endpoint");
  }

  // ===================================================================
  // BULK REMOVE ASSETS — dryRun behavior (issue #27954)
  // ===================================================================

  @Test
  void test_bulkRemoveAssets_dryRunTrue_doesNotDetach(TestNamespace ns) throws Exception {
    Domain domain = createTestDomain(ns, "dr_true_domain");
    DataProduct dataProduct = createDataProductInDomain(ns, domain, "dr_true");
    Table table = createTestTable(ns, "dr_true_tbl", domain);

    addTableToDataProduct(dataProduct, table);

    BulkAssets dryRunRemove =
        new BulkAssets().withAssets(List.of(table.getEntityReference())).withDryRun(true);
    String removePath =
        "/v1/dataProducts/" + dataProduct.getFullyQualifiedName() + "/assets/remove";
    BulkOperationResult result =
        SdkClients.adminClient()
            .getHttpClient()
            .execute(HttpMethod.PUT, removePath, dryRunRemove, BulkOperationResult.class);

    assertNotNull(result);
    assertTrue(result.getDryRun(), "Result must propagate dryRun=true");
    assertEquals(1, result.getNumberOfRowsProcessed());
    assertEquals(1, result.getNumberOfRowsPassed());

    Table refreshed =
        SdkClients.adminClient().tables().get(table.getId().toString(), "dataProducts");
    assertNotNull(refreshed.getDataProducts(), "dataProducts field must be populated");
    assertTrue(
        refreshed.getDataProducts().stream().anyMatch(d -> dataProduct.getId().equals(d.getId())),
        "Table must still be attached to the data product after dryRun=true remove");
  }

  @Test
  void test_bulkRemoveAssets_dryRunFalse_detaches(TestNamespace ns) throws Exception {
    Domain domain = createTestDomain(ns, "dr_false_domain");
    DataProduct dataProduct = createDataProductInDomain(ns, domain, "dr_false");
    Table table = createTestTable(ns, "dr_false_tbl", domain);

    addTableToDataProduct(dataProduct, table);

    BulkAssets realRemove =
        new BulkAssets().withAssets(List.of(table.getEntityReference())).withDryRun(false);
    String removePath =
        "/v1/dataProducts/" + dataProduct.getFullyQualifiedName() + "/assets/remove";
    BulkOperationResult result =
        SdkClients.adminClient()
            .getHttpClient()
            .execute(HttpMethod.PUT, removePath, realRemove, BulkOperationResult.class);

    assertNotNull(result);
    assertFalse(Boolean.TRUE.equals(result.getDryRun()));
    assertEquals(1, result.getNumberOfRowsPassed());

    Table refreshed =
        SdkClients.adminClient().tables().get(table.getId().toString(), "dataProducts");
    assertTrue(
        refreshed.getDataProducts() == null
            || refreshed.getDataProducts().stream()
                .noneMatch(d -> dataProduct.getId().equals(d.getId())),
        "Table should no longer be attached to the data product when dryRun=false");
  }

  @Test
  void test_bulkAddAssets_dryRunTrue_doesNotAttach(TestNamespace ns) throws Exception {
    Domain domain = createTestDomain(ns, "add_dr_true_domain");
    DataProduct dataProduct = createDataProductInDomain(ns, domain, "add_dr_true");
    Table table = createTestTable(ns, "add_dr_true_tbl", domain);

    BulkAssets dryRunAdd =
        new BulkAssets().withAssets(List.of(table.getEntityReference())).withDryRun(true);
    String addPath = "/v1/dataProducts/" + dataProduct.getFullyQualifiedName() + "/assets/add";
    BulkOperationResult result =
        SdkClients.adminClient()
            .getHttpClient()
            .execute(HttpMethod.PUT, addPath, dryRunAdd, BulkOperationResult.class);

    assertNotNull(result);
    assertTrue(result.getDryRun(), "Result must propagate dryRun=true");
    assertEquals(1, result.getNumberOfRowsProcessed());
    assertEquals(1, result.getNumberOfRowsPassed());

    Table refreshed =
        SdkClients.adminClient().tables().get(table.getId().toString(), "dataProducts");
    assertTrue(
        refreshed.getDataProducts() == null
            || refreshed.getDataProducts().stream()
                .noneMatch(d -> dataProduct.getId().equals(d.getId())),
        "Table must NOT be attached to the data product on dryRun=true add");
  }

  @Test
  void test_bulkRemoveAssets_dryRunOmitted_defaultsToDetach(TestNamespace ns) throws Exception {
    Domain domain = createTestDomain(ns, "dr_omit_domain");
    DataProduct dataProduct = createDataProductInDomain(ns, domain, "dr_omit");
    Table table = createTestTable(ns, "dr_omit_tbl", domain);

    addTableToDataProduct(dataProduct, table);

    String rawBody = "{\"assets\":[{\"id\":\"" + table.getId() + "\",\"type\":\"table\"}]}";
    String removePath =
        "/v1/dataProducts/" + dataProduct.getFullyQualifiedName() + "/assets/remove";
    BulkOperationResult result =
        SdkClients.adminClient()
            .getHttpClient()
            .execute(HttpMethod.PUT, removePath, rawBody, BulkOperationResult.class);

    assertNotNull(result);
    assertFalse(
        Boolean.TRUE.equals(result.getDryRun()),
        "Omitted dryRun must deserialize to schema default=false (destructive)");
    assertEquals(1, result.getNumberOfRowsPassed());

    Table refreshed =
        SdkClients.adminClient().tables().get(table.getId().toString(), "dataProducts");
    assertTrue(
        refreshed.getDataProducts() == null
            || refreshed.getDataProducts().stream()
                .noneMatch(d -> dataProduct.getId().equals(d.getId())),
        "Table should be detached when dryRun is omitted (default destructive)");
  }

  private DataProduct createDataProductInDomain(TestNamespace ns, Domain domain, String suffix) {
    return SdkClients.adminClient()
        .dataProducts()
        .create(
            new CreateDataProduct()
                .withName(ns.prefix("br_dp_" + suffix))
                .withDomains(List.of(domain.getFullyQualifiedName()))
                .withDescription("Data product for bulk remove dryRun test"));
  }

  private void addTableToDataProduct(DataProduct dataProduct, Table table) throws Exception {
    BulkAssets addRequest =
        new BulkAssets().withAssets(List.of(table.getEntityReference())).withDryRun(false);
    String addPath = "/v1/dataProducts/" + dataProduct.getFullyQualifiedName() + "/assets/add";
    SdkClients.adminClient()
        .getHttpClient()
        .execute(HttpMethod.PUT, addPath, addRequest, BulkOperationResult.class);
  }

  // ===================================================================
  // Issue #28696 (data product analogue): a prefix-extension rename must keep
  // the linked asset's dataProducts[].fullyQualifiedName pointing at the new
  // FQN in search. Data products are flat and their reference update uses an
  // EXACT-match term query + script (==oldFqn -> newFqn), so this path is
  // idempotent and prefix-safe by construction (no sibling concern, no
  // double-apply); this confirms it empirically.
  // ===================================================================
  @Test
  void test_renameDataProductPrefixExtension_keepsAssetReference(TestNamespace ns)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    ObjectMapper mapper = new ObjectMapper();
    Domain domain = getOrCreateDomain(ns);

    String dpName = "dp_" + ns.shortPrefix();
    DataProduct dataProduct =
        createEntity(
            new CreateDataProduct()
                .withName(dpName)
                .withDisplayName("Revenue")
                .withDescription("Data product renamed via prefix extension (#28696)")
                .withDomains(List.of(domain.getFullyQualifiedName())));
    String oldFqn = dataProduct.getFullyQualifiedName();

    Table asset = createTestTable(ns, "dp_asset", domain);
    bulkAddAssets(
        dataProduct.getFullyQualifiedName(),
        new BulkAssets().withAssets(List.of(asset.getEntityReference())));

    awaitAssetDataProduct(client, mapper, asset.getId().toString(), oldFqn);

    dataProduct.setName(dpName + " Renamed");
    dataProduct.setDisplayName("Revenue Renamed");
    DataProduct renamed = patchEntity(dataProduct.getId().toString(), dataProduct);
    String newFqn = renamed.getFullyQualifiedName();
    assertNotEquals(oldFqn, newFqn);
    assertTrue(newFqn.startsWith(oldFqn), "rename must extend the FQN as a prefix: " + newFqn);

    awaitAssetDataProduct(client, mapper, asset.getId().toString(), newFqn);
  }

  private void awaitAssetDataProduct(
      OpenMetadataClient client, ObjectMapper mapper, String tableId, String expectedDpFqn) {
    Awaitility.await("asset " + tableId + " carries data product " + expectedDpFqn + " in search")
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
              List<String> dpFqns = new ArrayList<>();
              for (JsonNode dp : hits.get(0).path("_source").path("dataProducts")) {
                dpFqns.add(dp.path("fullyQualifiedName").asText());
              }
              assertTrue(
                  dpFqns.contains(expectedDpFqn),
                  "Expected data product FQN '"
                      + expectedDpFqn
                      + "' on table search doc but found "
                      + dpFqns);
            });
  }

  @Test
  void importFromODPS_matchesExistingProductByProductId(TestNamespace ns) {
    Domain domain = getOrCreateDomain(ns);
    String domainFqn = domain.getFullyQualifiedName();
    // Dotted productID (reverse-domain style, as our own export writes the FQN into
    // productID) — its entity name is stored as a quoted FQN, so re-import must quote
    // the lookup to match it instead of creating a duplicate.
    String productId = "odps.pid." + UUID.randomUUID().toString().replace("-", "").substring(0, 12);

    DataProduct first = putOdps(domainFqn, buildOdpsDoc(productId, "[DEV] " + productId));
    assertEquals(productId, first.getName(), "entity name should come from productID");
    assertEquals(
        "[DEV] " + productId, first.getDisplayName(), "displayName should come from ODPS name");

    DataProduct second = putOdps(domainFqn, buildOdpsDoc(productId, "[PROD] " + productId));
    assertEquals(
        first.getId(),
        second.getId(),
        "re-import with the same productID must update the existing product, not create a duplicate");
    assertEquals(productId, second.getName(), "entity name stays keyed to productID on re-import");
    assertEquals(
        "[PROD] " + productId,
        second.getDisplayName(),
        "displayName should be refreshed from the re-imported ODPS name");
  }

  @Test
  void importFromODPS_matchesExistingNonSlugProductByProductId(TestNamespace ns) {
    Domain domain = getOrCreateDomain(ns);
    String domainFqn = domain.getFullyQualifiedName();
    // A valid entityName that is NOT a slug (contains spaces), as a product created
    // via UI/API can be. Export writes this verbatim into productID, so re-import must
    // match it by the raw productID rather than the sanitized slug.
    String nonSlugId = "Customer 360 " + UUID.randomUUID().toString().substring(0, 8);

    DataProduct created =
        SdkClients.adminClient()
            .dataProducts()
            .create(
                new CreateDataProduct()
                    .withName(nonSlugId)
                    .withDescription("non-slug data product")
                    .withDomains(List.of(domainFqn)));

    DataProduct reimported = putOdps(domainFqn, buildOdpsDoc(nonSlugId, "[DEV] " + nonSlugId));

    assertEquals(
        created.getId(),
        reimported.getId(),
        "re-import of a non-slug productID must update the existing product, not create a duplicate");
  }

  @Test
  void exportToODPS_defaultsMissingTypeToDataset(TestNamespace ns) throws Exception {
    DataProduct untyped = createEntity(createRequest(ns.prefix("odps_untyped"), ns));
    String basePath = "/v1/dataProducts/%s/odps".formatted(untyped.getId());

    ODPSDataProduct fromJson =
        JsonUtils.readValue(getOdps(basePath, "application/json"), ODPSDataProduct.class);
    ODPSDataProduct fromYaml =
        new YAMLMapper()
            .readValue(
                getOdps("%s/yaml".formatted(basePath), "application/yaml"), ODPSDataProduct.class);

    assertEquals(ODPSProductDetails.OdpsType.DATASET, odpsType(fromJson));
    assertEquals(ODPSProductDetails.OdpsType.DATASET, odpsType(fromYaml));
  }

  @Test
  void exportToODPSYaml_writesTheDataProductType(TestNamespace ns) throws Exception {
    DataProduct typed =
        createEntity(
            createRequest(ns.prefix("odps_typed"), ns)
                .withDataProductType(CreateDataProduct.DataProductType.REPORTS));

    String yaml =
        getOdps("/v1/dataProducts/%s/odps/yaml".formatted(typed.getId()), "application/yaml");

    assertEquals(
        ODPSProductDetails.OdpsType.REPORTS,
        odpsType(new YAMLMapper().readValue(yaml, ODPSDataProduct.class)));
  }

  @Test
  void exportToODPSYaml_writesUpdatedAsIsoString(TestNamespace ns) throws Exception {
    DataProduct dataProduct = createEntity(createRequest(ns.prefix("odps_dates"), ns));

    JsonNode updated =
        new YAMLMapper()
            .readTree(
                getOdps(
                    "/v1/dataProducts/%s/odps/yaml".formatted(dataProduct.getId()),
                    "application/yaml"))
            .at("/product/details/en/updated");

    assertTrue(
        updated.isTextual(), "ODPS requires updated as a string, got: %s".formatted(updated));
    assertEquals(
        dataProduct.getUpdatedAt(),
        OffsetDateTime.parse(updated.asText()).toInstant().toEpochMilli());
  }

  private static ODPSProductDetails.OdpsType odpsType(ODPSDataProduct odps) {
    return odps.getProduct().getDetails().getAdditionalProperties().get("en").getType();
  }

  private String getOdps(String path, String accept) {
    return SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.GET, path, null, RequestOptions.builder().header("Accept", accept).build());
  }

  private DataProduct putOdps(String domainFqn, ODPSDataProduct odps) {
    return SdkClients.adminClient()
        .getHttpClient()
        .execute(
            HttpMethod.PUT,
            "/v1/dataProducts/odps?domain=" + domainFqn,
            JsonUtils.pojoToJson(odps),
            DataProduct.class,
            RequestOptions.builder().header("Content-Type", "application/json").build());
  }

  @Test
  void importFromODPS_resolvesGlossaryAndClassificationTags(TestNamespace ns) {
    SharedEntities shared = SharedEntities.get();
    Domain domain = getOrCreateDomain(ns);
    String glossaryTermFqn = shared.GLOSSARY1_TERM1.getFullyQualifiedName();
    String classificationTagFqn = shared.PERSONAL_DATA_TAG.getFullyQualifiedName();

    String productId = ns.prefix("odps_dp");
    String odpsBody =
        JsonUtils.pojoToJson(
            buildOdpsDoc(productId, "[DEV] " + productId, glossaryTermFqn, classificationTagFqn));

    DataProduct imported =
        SdkClients.adminClient()
            .getHttpClient()
            .execute(
                HttpMethod.POST,
                "/v1/dataProducts/odps?domain=" + domain.getFullyQualifiedName(),
                odpsBody,
                DataProduct.class,
                RequestOptions.builder().header("Content-Type", "application/json").build());

    DataProduct fetched = getEntityWithFields(imported.getId().toString(), "tags");
    assertNotNull(fetched.getTags(), "ODPS tags should be attached");
    assertEquals(2, fetched.getTags().size(), "both ODPS tags should be attached");
    assertEquals(
        TagLabel.TagSource.GLOSSARY,
        sourceOf(fetched, glossaryTermFqn),
        "a glossary-term FQN must attach as a GLOSSARY label, not fail as a missing classification tag");
    assertEquals(
        TagLabel.TagSource.CLASSIFICATION,
        sourceOf(fetched, classificationTagFqn),
        "a classification-tag FQN must stay a CLASSIFICATION label");
  }

  private TagLabel.TagSource sourceOf(DataProduct dataProduct, String tagFqn) {
    return dataProduct.getTags().stream()
        .filter(tag -> tagFqn.equals(tag.getTagFQN()))
        .map(TagLabel::getSource)
        .findFirst()
        .orElseThrow(() -> new AssertionError("Tag not found on data product: " + tagFqn));
  }

  private ODPSDataProduct buildOdpsDoc(String productId, String name, String... tagFqns) {
    ODPSProductDetails details = new ODPSProductDetails();
    details.setName(name);
    details.setProductID(productId);
    details.setDescription("Imported from ODPS");
    details.setTags(List.of(tagFqns));

    Details detailsByLang = new Details();
    detailsByLang.setAdditionalProperty("en", details);

    ODPSProduct product = new ODPSProduct();
    product.setDetails(detailsByLang);

    ODPSDataProduct odps = new ODPSDataProduct();
    odps.setVersion(ODPSDataProduct.OdpsApiVersion._4_1);
    odps.setProduct(product);
    return odps;
  }
}
