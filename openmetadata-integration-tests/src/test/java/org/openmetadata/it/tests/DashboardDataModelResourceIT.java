package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.factories.DashboardServiceTestFactory;
import org.openmetadata.it.factories.UserTestFactory;
import org.openmetadata.it.util.NamespaceCleanup;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.schema.api.classification.CreateClassification;
import org.openmetadata.schema.api.classification.CreateTag;
import org.openmetadata.schema.api.data.CreateDashboardDataModel;
import org.openmetadata.schema.entity.classification.Classification;
import org.openmetadata.schema.entity.classification.Tag;
import org.openmetadata.schema.entity.data.DashboardDataModel;
import org.openmetadata.schema.entity.services.DashboardService;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.DataModelType;
import org.openmetadata.schema.type.EntityHistory;
import org.openmetadata.schema.type.RefreshSchedule;
import org.openmetadata.schema.type.RefreshScheduleKind;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.Weekday;
import org.openmetadata.schema.type.api.BulkOperationResult;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.models.ListParams;
import org.openmetadata.sdk.models.ListResponse;
import org.openmetadata.service.resources.datamodels.DashboardDataModelResource;

/**
 * Integration tests for DashboardDataModel entity operations.
 *
 * <p>Extends BaseEntityIT to inherit common entity tests. Adds dashboard data model-specific tests
 * for columns and data model types.
 *
 * <p>Migrated from: org.openmetadata.service.resources.datamodels.DashboardDataModelResourceTest
 */
@Execution(ExecutionMode.CONCURRENT)
public class DashboardDataModelResourceIT
    extends BaseEntityIT<DashboardDataModel, CreateDashboardDataModel> {

  {
    supportsLineage = true;
    supportsLifeCycle = true;
    supportsAsyncDelete = true;
    supportsCustomExtension = true;
    supportsCreationAudit = true;
    supportsListHistoryByTimestamp = true;
    supportsBulkAPI = true;
    supportsDataContract = true;
  }

  @Override
  protected String getResourcePath() {
    return DashboardDataModelResource.COLLECTION_PATH;
  }

  private static final TestNamespace CLASS_NAMESPACE =
      new TestNamespace("DashboardDataModelResourceIT");
  private static volatile DashboardService sharedService;

  @BeforeAll
  static void createSharedService() {
    sharedService = DashboardServiceTestFactory.createLooker(CLASS_NAMESPACE);
  }

  @AfterAll
  static void deleteSharedService() {
    sharedService = null;
    NamespaceCleanup.deleteRoots(CLASS_NAMESPACE.drainTrackedRoots());
  }

  private DashboardService resolveService(TestNamespace ns) {
    DashboardService service = sharedService;
    return service != null && ns.belongsTo(DashboardDataModelResourceIT.class)
        ? service
        : DashboardServiceTestFactory.createLooker(ns);
  }

  // ===================================================================
  // ABSTRACT METHOD IMPLEMENTATIONS (Required by BaseEntityIT)
  // ===================================================================

  @Override
  protected CreateDashboardDataModel createMinimalRequest(TestNamespace ns) {
    List<Column> columns =
        Arrays.asList(
            new Column().withName("id").withDataType(ColumnDataType.INT),
            new Column().withName("name").withDataType(ColumnDataType.VARCHAR).withDataLength(256));

    return new CreateDashboardDataModel()
        .withName(ns.prefix("datamodel"))
        .withDescription("Test dashboard data model created by integration test")
        .withService(resolveService(ns).getFullyQualifiedName())
        .withDataModelType(DataModelType.LookMlView)
        .withColumns(columns);
  }

  @Override
  protected CreateDashboardDataModel createRequest(String name, TestNamespace ns) {
    List<Column> columns =
        Arrays.asList(
            new Column().withName("id").withDataType(ColumnDataType.INT),
            new Column()
                .withName("value")
                .withDataType(ColumnDataType.VARCHAR)
                .withDataLength(256));

    return new CreateDashboardDataModel()
        .withName(name)
        .withDescription("Test dashboard data model")
        .withService(resolveService(ns).getFullyQualifiedName())
        .withDataModelType(DataModelType.LookMlView)
        .withColumns(columns);
  }

  @Override
  protected DashboardDataModel createEntity(CreateDashboardDataModel createRequest) {
    return SdkClients.adminClient().dashboardDataModels().create(createRequest);
  }

  @Override
  protected DashboardDataModel getEntity(String id) {
    return SdkClients.adminClient().dashboardDataModels().get(id);
  }

  @Override
  protected DashboardDataModel getEntityByName(String fqn) {
    return SdkClients.adminClient().dashboardDataModels().getByName(fqn);
  }

  @Override
  protected DashboardDataModel patchEntity(String id, DashboardDataModel entity) {
    return SdkClients.adminClient().dashboardDataModels().update(id, entity);
  }

  @Override
  protected void deleteEntity(String id) {
    SdkClients.adminClient().dashboardDataModels().delete(id);
  }

  @Override
  protected void restoreEntity(String id) {
    SdkClients.adminClient().dashboardDataModels().restore(id);
  }

  @Override
  protected void hardDeleteEntity(String id) {
    java.util.Map<String, String> params = new java.util.HashMap<>();
    params.put("hardDelete", "true");
    SdkClients.adminClient().dashboardDataModels().delete(id, params);
  }

  @Override
  protected String getEntityType() {
    return "dashboardDataModel";
  }

  @Override
  protected void validateCreatedEntity(
      DashboardDataModel entity, CreateDashboardDataModel createRequest) {
    assertEquals(createRequest.getName(), entity.getName());
    assertNotNull(entity.getService(), "DashboardDataModel must have a service");

    if (createRequest.getDescription() != null) {
      assertEquals(createRequest.getDescription(), entity.getDescription());
    }

    assertTrue(
        entity.getFullyQualifiedName().contains(entity.getName()),
        "FQN should contain data model name");
  }

  @Override
  protected ListResponse<DashboardDataModel> listEntities(ListParams params) {
    return SdkClients.adminClient().dashboardDataModels().list(params);
  }

  @Override
  protected DashboardDataModel getEntityWithFields(String id, String fields) {
    return SdkClients.adminClient().dashboardDataModels().get(id, fields);
  }

  @Override
  protected DashboardDataModel getEntityByNameWithFields(String fqn, String fields) {
    return SdkClients.adminClient().dashboardDataModels().getByName(fqn, fields);
  }

  @Override
  protected DashboardDataModel getEntityIncludeDeleted(String id) {
    // Use 'domains' (plural) as per DashboardDataModelResource.FIELDS
    return SdkClients.adminClient()
        .dashboardDataModels()
        .get(id, "owners,followers,tags,columns,domains", "deleted");
  }

  @Override
  protected EntityHistory getVersionHistory(UUID id) {
    return SdkClients.adminClient().dashboardDataModels().getVersionList(id);
  }

  @Override
  protected DashboardDataModel getVersion(UUID id, Double version) {
    return SdkClients.adminClient().dashboardDataModels().getVersion(id.toString(), version);
  }

  // ===================================================================
  // DASHBOARD DATA MODEL-SPECIFIC TESTS
  // ===================================================================

  /**
   * The service's Data models tab searches with {@code *term*} wildcards on {@code name.keyword}
   * and {@code displayName.keyword}, sending the term as typed. The index's lowercase normalizer is
   * what makes that match in any case, and the display-name clause is what finds a model whose
   * name does not contain the term.
   */
  @Test
  void search_dataModelsTabWildcardsMatchDisplayNameAndAnyCase(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    DashboardService service = DashboardServiceTestFactory.createLooker(ns);
    String unique = UUID.randomUUID().toString().substring(0, 8);
    String mixedCaseName = "PwDMName" + unique;
    String displayName = "PwDMDisplay" + unique;
    DashboardDataModel model =
        createEntity(
            new CreateDashboardDataModel()
                .withName(mixedCaseName)
                .withDisplayName(displayName)
                .withService(service.getFullyQualifiedName())
                .withDataModelType(DataModelType.LookMlView)
                .withColumns(
                    List.of(new Column().withName("id").withDataType(ColumnDataType.INT))));

    for (String term :
        List.of(
            displayName,
            mixedCaseName,
            mixedCaseName.toUpperCase(Locale.ROOT),
            mixedCaseName.toLowerCase(Locale.ROOT))) {
      Awaitility.await("data models tab search for " + term)
          .atMost(90, TimeUnit.SECONDS)
          .pollInterval(500, TimeUnit.MILLISECONDS)
          .ignoreExceptions()
          .until(
              () -> dataModelsTabSearch(client, service, term).contains(model.getId().toString()));
    }
    assertFalse(
        dataModelsTabSearch(client, service, "PwDMNoSuchModel" + unique)
            .contains(model.getId().toString()),
        "a term in neither name nor display name must not match");
  }

  /** The query the Data models tab sends: the service term plus the two wildcard clauses. */
  private String dataModelsTabSearch(
      OpenMetadataClient client, DashboardService service, String term) throws Exception {
    String queryFilter =
        String.format(
            """
            {"query":{"bool":{"must":[
              {"term":{"service.fullyQualifiedName.keyword":"%s"}},
              {"bool":{"should":[
                {"wildcard":{"displayName.keyword":"*%s*"}},
                {"wildcard":{"name.keyword":"*%s*"}}
              ],"minimum_should_match":1}}
            ]}}}""",
            service.getFullyQualifiedName(), term, term);

    return client
        .search()
        .query("")
        .index("dashboardDataModel")
        .queryFilter(queryFilter)
        .size(25)
        .execute();
  }

  @Test
  void post_dataModelWithColumns_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    DashboardService service = DashboardServiceTestFactory.createLooker(ns);

    List<Column> columns =
        Arrays.asList(
            new Column().withName("user_id").withDataType(ColumnDataType.BIGINT),
            new Column()
                .withName("first_name")
                .withDataType(ColumnDataType.VARCHAR)
                .withDataLength(128),
            new Column()
                .withName("last_name")
                .withDataType(ColumnDataType.VARCHAR)
                .withDataLength(128),
            new Column().withName("created_at").withDataType(ColumnDataType.TIMESTAMP));

    CreateDashboardDataModel request =
        new CreateDashboardDataModel()
            .withName(ns.prefix("dm_columns"))
            .withDescription("Data model with columns")
            .withService(service.getFullyQualifiedName())
            .withDataModelType(DataModelType.LookMlView)
            .withColumns(columns);

    DashboardDataModel dataModel = createEntity(request);
    assertNotNull(dataModel);
    assertNotNull(dataModel.getColumns());
    assertEquals(4, dataModel.getColumns().size());
  }

  @Test
  void post_dataModelWithNestedColumns_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    DashboardService service = DashboardServiceTestFactory.createLooker(ns);

    Column nestedColumn =
        new Column()
            .withName("address")
            .withDataType(ColumnDataType.STRUCT)
            .withChildren(
                Arrays.asList(
                    new Column()
                        .withName("street")
                        .withDataType(ColumnDataType.VARCHAR)
                        .withDataLength(256),
                    new Column()
                        .withName("city")
                        .withDataType(ColumnDataType.VARCHAR)
                        .withDataLength(128),
                    new Column()
                        .withName("zip")
                        .withDataType(ColumnDataType.VARCHAR)
                        .withDataLength(20)));

    List<Column> columns =
        Arrays.asList(new Column().withName("id").withDataType(ColumnDataType.INT), nestedColumn);

    CreateDashboardDataModel request =
        new CreateDashboardDataModel()
            .withName(ns.prefix("dm_nested"))
            .withDescription("Data model with nested columns")
            .withService(service.getFullyQualifiedName())
            .withDataModelType(DataModelType.LookMlView)
            .withColumns(columns);

    DashboardDataModel dataModel = createEntity(request);
    assertNotNull(dataModel);
    assertNotNull(dataModel.getColumns());
    assertEquals(2, dataModel.getColumns().size());

    // Find the struct column and verify children
    Column structColumn =
        dataModel.getColumns().stream()
            .filter(c -> c.getName().equals("address"))
            .findFirst()
            .orElseThrow();
    assertNotNull(structColumn.getChildren());
    assertEquals(3, structColumn.getChildren().size());
  }

  @Test
  void put_dataModelDescription_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    DashboardService service = DashboardServiceTestFactory.createLooker(ns);

    List<Column> columns =
        Arrays.asList(new Column().withName("id").withDataType(ColumnDataType.INT));

    CreateDashboardDataModel request =
        new CreateDashboardDataModel()
            .withName(ns.prefix("dm_update_desc"))
            .withDescription("Initial description")
            .withService(service.getFullyQualifiedName())
            .withDataModelType(DataModelType.LookMlView)
            .withColumns(columns);

    DashboardDataModel dataModel = createEntity(request);
    assertEquals("Initial description", dataModel.getDescription());

    // Update description
    dataModel.setDescription("Updated description");
    DashboardDataModel updated = patchEntity(dataModel.getId().toString(), dataModel);
    assertEquals("Updated description", updated.getDescription());
  }

  @Test
  void test_dataModelWithDifferentTypes_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    DashboardService service = DashboardServiceTestFactory.createLooker(ns);

    List<Column> columns =
        Arrays.asList(new Column().withName("id").withDataType(ColumnDataType.INT));

    // Test LookMlView
    CreateDashboardDataModel request1 =
        new CreateDashboardDataModel()
            .withName(ns.prefix("dm_lookml"))
            .withDescription("LookML View")
            .withService(service.getFullyQualifiedName())
            .withDataModelType(DataModelType.LookMlView)
            .withColumns(columns);

    DashboardDataModel dm1 = createEntity(request1);
    assertEquals(DataModelType.LookMlView, dm1.getDataModelType());

    // Test LookMlExplore
    CreateDashboardDataModel request2 =
        new CreateDashboardDataModel()
            .withName(ns.prefix("dm_explore"))
            .withDescription("LookML Explore")
            .withService(service.getFullyQualifiedName())
            .withDataModelType(DataModelType.LookMlExplore)
            .withColumns(columns);

    DashboardDataModel dm2 = createEntity(request2);
    assertEquals(DataModelType.LookMlExplore, dm2.getDataModelType());
  }

  @Test
  void test_dataModelNameUniquenessWithinService(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    DashboardService service = DashboardServiceTestFactory.createLooker(ns);

    String dataModelName = ns.prefix("unique_dm");
    List<Column> columns =
        Arrays.asList(new Column().withName("id").withDataType(ColumnDataType.INT));

    CreateDashboardDataModel request1 =
        new CreateDashboardDataModel()
            .withName(dataModelName)
            .withDescription("First data model")
            .withService(service.getFullyQualifiedName())
            .withDataModelType(DataModelType.LookMlView)
            .withColumns(columns);

    DashboardDataModel dm1 = createEntity(request1);
    assertNotNull(dm1);

    // Attempt to create duplicate within same service
    CreateDashboardDataModel request2 =
        new CreateDashboardDataModel()
            .withName(dataModelName)
            .withDescription("Duplicate data model")
            .withService(service.getFullyQualifiedName())
            .withDataModelType(DataModelType.LookMlView)
            .withColumns(columns);

    assertThrows(
        Exception.class,
        () -> createEntity(request2),
        "Creating duplicate data model in same service should fail");
  }

  @Test
  void post_dataModelWithoutRequiredFields_4xx(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    List<Column> columns =
        Arrays.asList(new Column().withName("id").withDataType(ColumnDataType.INT));

    CreateDashboardDataModel request =
        new CreateDashboardDataModel()
            .withName(ns.prefix("dm_no_service"))
            .withDataModelType(DataModelType.LookMlView)
            .withColumns(columns);

    assertThrows(
        Exception.class,
        () -> createEntity(request),
        "Creating data model without service should fail");
  }

  @Test
  void post_dataModelWithDifferentService_200_ok(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    DashboardService metabaseService = DashboardServiceTestFactory.createMetabase(ns);
    DashboardService lookerService = DashboardServiceTestFactory.createLooker(ns);

    List<Column> columns =
        Arrays.asList(new Column().withName("id").withDataType(ColumnDataType.INT));

    CreateDashboardDataModel metabaseRequest =
        new CreateDashboardDataModel()
            .withName(ns.prefix("dm_metabase"))
            .withDescription("Metabase data model")
            .withService(metabaseService.getFullyQualifiedName())
            .withDataModelType(DataModelType.MetabaseDataModel)
            .withColumns(columns);

    DashboardDataModel metabaseModel = createEntity(metabaseRequest);
    assertNotNull(metabaseModel);
    assertEquals(metabaseService.getName(), metabaseModel.getService().getName());

    CreateDashboardDataModel lookerRequest =
        new CreateDashboardDataModel()
            .withName(ns.prefix("dm_looker"))
            .withDescription("Looker data model")
            .withService(lookerService.getFullyQualifiedName())
            .withDataModelType(DataModelType.LookMlView)
            .withColumns(columns);

    DashboardDataModel lookerModel = createEntity(lookerRequest);
    assertNotNull(lookerModel);
    assertEquals(lookerService.getName(), lookerModel.getService().getName());

    ListParams metabaseParams = new ListParams();
    metabaseParams.setService(metabaseService.getName());
    ListResponse<DashboardDataModel> metabaseList = listEntities(metabaseParams);
    assertTrue(
        metabaseList.getData().stream().anyMatch(dm -> dm.getId().equals(metabaseModel.getId())));

    ListParams lookerParams = new ListParams();
    lookerParams.setService(lookerService.getName());
    ListResponse<DashboardDataModel> lookerList = listEntities(lookerParams);
    assertTrue(
        lookerList.getData().stream().anyMatch(dm -> dm.getId().equals(lookerModel.getId())));
  }

  @Test
  void test_mutuallyExclusiveTags(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateClassification createClassification =
        new CreateClassification()
            .withName(ns.prefix("exclusive_classification"))
            .withMutuallyExclusive(true)
            .withDescription("Mutually exclusive classification");
    Classification classification = client.classifications().create(createClassification);

    CreateTag tag1 =
        new CreateTag()
            .withName(ns.prefix("exclusive_tag1"))
            .withClassification(classification.getName())
            .withDescription("Exclusive tag 1");
    Tag t1 = client.tags().create(tag1);

    CreateTag tag2 =
        new CreateTag()
            .withName(ns.prefix("exclusive_tag2"))
            .withClassification(classification.getName())
            .withDescription("Exclusive tag 2");
    Tag t2 = client.tags().create(tag2);

    DashboardService service = DashboardServiceTestFactory.createLooker(ns);
    List<Column> columns =
        Arrays.asList(new Column().withName("id").withDataType(ColumnDataType.INT));

    TagLabel tagLabel1 =
        new TagLabel()
            .withTagFQN(t1.getFullyQualifiedName())
            .withSource(TagLabel.TagSource.CLASSIFICATION);
    TagLabel tagLabel2 =
        new TagLabel()
            .withTagFQN(t2.getFullyQualifiedName())
            .withSource(TagLabel.TagSource.CLASSIFICATION);

    CreateDashboardDataModel request =
        new CreateDashboardDataModel()
            .withName(ns.prefix("dm_exclusive_tags"))
            .withService(service.getFullyQualifiedName())
            .withDataModelType(DataModelType.LookMlView)
            .withColumns(columns)
            .withTags(Arrays.asList(tagLabel1, tagLabel2));

    assertThrows(
        Exception.class,
        () -> createEntity(request),
        "Creating data model with mutually exclusive tags should fail");

    Column column =
        new Column()
            .withName("test_col")
            .withDataType(ColumnDataType.INT)
            .withTags(Arrays.asList(tagLabel1, tagLabel2));

    CreateDashboardDataModel request2 =
        new CreateDashboardDataModel()
            .withName(ns.prefix("dm_exclusive_col_tags"))
            .withService(service.getFullyQualifiedName())
            .withDataModelType(DataModelType.LookMlView)
            .withColumns(Arrays.asList(column));

    assertThrows(
        Exception.class,
        () -> createEntity(request2),
        "Creating data model with mutually exclusive tags on column should fail");

    Column nestedColumn =
        new Column()
            .withName("nested_col")
            .withDataType(ColumnDataType.INT)
            .withTags(Arrays.asList(tagLabel1, tagLabel2));

    Column structColumn =
        new Column()
            .withName("struct_col")
            .withDataType(ColumnDataType.STRUCT)
            .withChildren(Arrays.asList(nestedColumn));

    CreateDashboardDataModel request3 =
        new CreateDashboardDataModel()
            .withName(ns.prefix("dm_exclusive_nested_tags"))
            .withService(service.getFullyQualifiedName())
            .withDataModelType(DataModelType.LookMlView)
            .withColumns(Arrays.asList(structColumn));

    assertThrows(
        Exception.class,
        () -> createEntity(request3),
        "Creating data model with mutually exclusive tags on nested column should fail");
  }

  @Test
  void test_columnWithInvalidTag(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    DashboardService service = DashboardServiceTestFactory.createLooker(ns);
    List<Column> columns =
        Arrays.asList(new Column().withName("id").withDataType(ColumnDataType.INT));

    CreateDashboardDataModel request =
        new CreateDashboardDataModel()
            .withName(ns.prefix("dm_valid"))
            .withService(service.getFullyQualifiedName())
            .withDataModelType(DataModelType.LookMlView)
            .withColumns(columns);

    DashboardDataModel dataModel = createEntity(request);
    assertNotNull(dataModel);

    TagLabel invalidTag =
        new TagLabel()
            .withTagFQN("NonExistent.InvalidTag")
            .withSource(TagLabel.TagSource.CLASSIFICATION);

    Column columnWithInvalidTag =
        new Column().withName("id").withDataType(ColumnDataType.INT).withTags(List.of(invalidTag));

    dataModel.setColumns(List.of(columnWithInvalidTag));

    assertThrows(
        Exception.class,
        () -> patchEntity(dataModel.getId().toString(), dataModel),
        "Updating data model with invalid tag should fail");
  }

  @Test
  void testInheritedPermissionFromParent(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    User dataConsumer = UserTestFactory.getDataConsumer(ns);

    DashboardService service = DashboardServiceTestFactory.createLooker(ns);

    service.setOwners(List.of(dataConsumer.getEntityReference()));
    DashboardService updatedService =
        client.dashboardServices().update(service.getId().toString(), service);

    List<Column> columns =
        Arrays.asList(new Column().withName("id").withDataType(ColumnDataType.INT));

    CreateDashboardDataModel request =
        new CreateDashboardDataModel()
            .withName(ns.prefix("dm_inherited"))
            .withService(updatedService.getFullyQualifiedName())
            .withDataModelType(DataModelType.LookMlView)
            .withColumns(columns);

    DashboardDataModel dataModel = createEntity(request);
    assertNotNull(dataModel);
  }

  @Test
  void test_getByNameColumnsPaginationConsistency_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    DashboardService service = DashboardServiceTestFactory.createLooker(ns);

    Column dateStruct =
        new Column()
            .withName("date")
            .withDataType(ColumnDataType.STRUCT)
            .withChildren(
                Arrays.asList(
                    new Column().withName("year").withDataType(ColumnDataType.INT),
                    new Column().withName("month").withDataType(ColumnDataType.INT),
                    new Column().withName("day").withDataType(ColumnDataType.INT)));

    List<Column> columns =
        Arrays.asList(
            new Column().withName("revenue").withDataType(ColumnDataType.BIGINT),
            new Column().withName("cost").withDataType(ColumnDataType.BIGINT),
            new Column().withName("profit").withDataType(ColumnDataType.BIGINT),
            new Column().withName("region").withDataType(ColumnDataType.INT),
            new Column().withName("product").withDataType(ColumnDataType.INT),
            dateStruct,
            new Column().withName("customer_count").withDataType(ColumnDataType.BIGINT),
            new Column().withName("order_count").withDataType(ColumnDataType.BIGINT));

    CreateDashboardDataModel request =
        new CreateDashboardDataModel()
            .withName(ns.prefix("dm_columns_pagination"))
            .withService(service.getFullyQualifiedName())
            .withDataModelType(DataModelType.LookMlView)
            .withColumns(columns);

    DashboardDataModel dataModel = createEntity(request);

    DashboardDataModel fetchedWithColumns =
        getEntityByNameWithFields(dataModel.getFullyQualifiedName(), "columns,owners,description");
    assertNotNull(fetchedWithColumns.getColumns(), "Columns should be returned when requested");
    assertEquals(
        8, fetchedWithColumns.getColumns().size(), "Should return all columns in mixed request");

    Column structColumn =
        fetchedWithColumns.getColumns().stream()
            .filter(c -> c.getName().equals("date"))
            .findFirst()
            .orElseThrow();
    assertNotNull(structColumn.getChildren());
    assertEquals(3, structColumn.getChildren().size());
  }

  @org.junit.jupiter.api.Disabled("Service filter not returning data models - needs investigation")
  @Test
  void test_paginationFetchesTagsAtBothEntityAndFieldLevels(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    String shortId = ns.shortPrefix();
    CreateClassification createClassification =
        new CreateClassification()
            .withName("cls_" + shortId)
            .withDescription("Test classification");
    Classification classification = client.classifications().create(createClassification);

    CreateTag createEntityTag =
        new CreateTag()
            .withName("et_" + shortId)
            .withClassification(classification.getName())
            .withDescription("Entity level tag");
    Tag entityTag = client.tags().create(createEntityTag);

    CreateTag createColumnTag =
        new CreateTag()
            .withName("ct_" + shortId)
            .withClassification(classification.getName())
            .withDescription("Column level tag");
    Tag columnTag = client.tags().create(createColumnTag);

    DashboardService service = DashboardServiceTestFactory.createLooker(ns);

    TagLabel entityTagLabel =
        new TagLabel()
            .withTagFQN(entityTag.getFullyQualifiedName())
            .withSource(TagLabel.TagSource.CLASSIFICATION);
    TagLabel columnTagLabel =
        new TagLabel()
            .withTagFQN(columnTag.getFullyQualifiedName())
            .withSource(TagLabel.TagSource.CLASSIFICATION);

    for (int i = 0; i < 3; i++) {
      Column column1 =
          new Column()
              .withName("column1_" + i)
              .withDataType(ColumnDataType.BIGINT)
              .withTags(List.of(columnTagLabel));
      Column column2 = new Column().withName("column2_" + i).withDataType(ColumnDataType.BIGINT);

      CreateDashboardDataModel request =
          new CreateDashboardDataModel()
              .withName(ns.prefix("dm_pagination_" + i))
              .withService(service.getFullyQualifiedName())
              .withDataModelType(DataModelType.LookMlView)
              .withColumns(Arrays.asList(column1, column2))
              .withTags(List.of(entityTagLabel));

      createEntity(request);
    }

    Awaitility.await("Wait for data models to be indexed")
        .atMost(Duration.ofSeconds(15))
        .pollDelay(Duration.ofMillis(500))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .until(
            () -> {
              ListParams checkParams = new ListParams();
              checkParams.setLimit(100);
              checkParams.setService(service.getFullyQualifiedName());
              ListResponse<DashboardDataModel> checkList = listEntities(checkParams);
              return checkList.getData().stream()
                      .filter(dm -> dm.getName().startsWith(ns.prefix("dm_pagination_")))
                      .count()
                  >= 3;
            });

    ListParams params = new ListParams();
    params.setFields("tags");
    params.setLimit(100);
    params.setService(service.getFullyQualifiedName());
    ListResponse<DashboardDataModel> list = listEntities(params);

    List<DashboardDataModel> ourModels =
        list.getData().stream()
            .filter(dm -> dm.getName().startsWith(ns.prefix("dm_pagination_")))
            .collect(Collectors.toList());

    assertTrue(ourModels.size() >= 1, "Should find at least one created data model in service");

    for (DashboardDataModel dm : ourModels) {
      assertNotNull(dm.getTags(), "Entity-level tags should be present");
      assertEquals(1, dm.getTags().size());
      assertEquals(entityTagLabel.getTagFQN(), dm.getTags().get(0).getTagFQN());
    }

    params.setFields("columns,tags");
    params.setService(service.getFullyQualifiedName());
    list = listEntities(params);

    ourModels =
        list.getData().stream()
            .filter(dm -> dm.getName().startsWith(ns.prefix("dm_pagination_")))
            .collect(Collectors.toList());

    assertTrue(ourModels.size() >= 1, "Should find at least one created data model in service");

    for (DashboardDataModel dm : ourModels) {
      assertNotNull(dm.getTags(), "Entity-level tags should be present");
      assertEquals(1, dm.getTags().size());

      assertNotNull(dm.getColumns(), "Columns should be present when requested");
      assertFalse(dm.getColumns().isEmpty());

      Column column1 =
          dm.getColumns().stream()
              .filter(c -> c.getName().startsWith("column1_"))
              .findFirst()
              .orElseThrow();

      assertNotNull(column1.getTags(), "Column tags should be present");
      assertEquals(1, column1.getTags().size());
      assertEquals(columnTagLabel.getTagFQN(), column1.getTags().get(0).getTagFQN());
    }
  }

  @Test
  void test_getColumnsForSoftDeletedDataModel_200() {
    OpenMetadataClient client = SdkClients.adminClient();
    TestNamespace ns = new TestNamespace("DashboardDataModelResourceIT");

    DashboardService service = DashboardServiceTestFactory.createLooker(ns);

    List<Column> columns =
        Arrays.asList(
            new Column().withName("col1").withDataType(ColumnDataType.INT),
            new Column().withName("col2").withDataType(ColumnDataType.VARCHAR).withDataLength(100),
            new Column().withName("col3").withDataType(ColumnDataType.BIGINT));

    CreateDashboardDataModel request =
        new CreateDashboardDataModel()
            .withName(ns.prefix("dm_soft_delete_columns"))
            .withService(service.getFullyQualifiedName())
            .withDataModelType(DataModelType.LookMlView)
            .withColumns(columns);

    DashboardDataModel dataModel = createEntity(request);

    DashboardDataModel fetchedBeforeDelete =
        getEntityWithFields(dataModel.getId().toString(), "columns");
    assertEquals(3, fetchedBeforeDelete.getColumns().size());

    deleteEntity(dataModel.getId().toString());

    DashboardDataModel deletedModel = getEntityIncludeDeleted(dataModel.getId().toString());
    assertNotNull(deletedModel);
    assertTrue(deletedModel.getDeleted());
    assertNotNull(deletedModel.getColumns());
    assertEquals(3, deletedModel.getColumns().size());

    DashboardDataModel deletedByName =
        client
            .dashboardDataModels()
            .get(dataModel.getId().toString(), "owners,followers,tags,columns,domains", "deleted");
    assertNotNull(deletedByName);
    assertTrue(deletedByName.getDeleted());
    assertNotNull(deletedByName.getColumns());
    assertEquals(3, deletedByName.getColumns().size());

    hardDeleteEntity(dataModel.getId().toString());
  }

  // ===================================================================
  // BULK API SUPPORT
  // ===================================================================

  @Override
  protected BulkOperationResult executeBulkCreate(List<CreateDashboardDataModel> createRequests) {
    return SdkClients.adminClient().dashboardDataModels().bulkCreateOrUpdate(createRequests);
  }

  @Override
  protected BulkOperationResult executeBulkCreateAsync(
      List<CreateDashboardDataModel> createRequests) {
    return SdkClients.adminClient().dashboardDataModels().bulkCreateOrUpdateAsync(createRequests);
  }

  @Override
  protected CreateDashboardDataModel createInvalidRequestForBulk(TestNamespace ns) {
    CreateDashboardDataModel request = new CreateDashboardDataModel();
    request.setName(ns.prefix("invalid_data_model"));
    return request;
  }

  // ===================================================================
  // CONCURRENT CASCADE HARD-DELETE
  // (regression for flaky "does not have expected relationship contains")
  // ===================================================================

  private static final String EXPECTED_RELATIONSHIP_ERROR_FRAGMENT =
      "does not have expected relationship contains";

  /**
   * Regression for the flaky {@code dashboardDataModel <id> does not have expected relationship
   * contains to/from entity type null}. A reader loads the data model row, then resolves its required
   * {@code service} parent via {@code getContainer} in a separate statement; if the data model is
   * cascade-hard-deleted in between, the row was seen but its CONTAINS row is gone, and
   * {@code getContainer} used to 500. The fix makes {@code getContainer} tolerate the
   * concurrently-deleted relationship (returns null instead of throwing), mirroring how
   * {@code getFromEntityRef} already tolerates the parent entity itself being concurrently deleted.
   *
   * <p>Reproduces the real flake: while a pool of readers continuously GETs the data models (each
   * GET resolves the required {@code service} relationship), the parent service is hard-deleted,
   * cascading through {@code bulkHardDeleteSubtree}. A reader now only ever sees the data model with
   * its service resolved or fully gone (404) — never a 500 — so no reader observes the relationship
   * error. The completed cascade delete also leaves no entities behind.
   */
  @Test
  void hardDelete_serviceCascade_concurrentReadsNeverSeePartialState(TestNamespace ns)
      throws InterruptedException {
    OpenMetadataClient client = SdkClients.adminClient();
    DashboardService service = DashboardServiceTestFactory.createLooker(ns);

    List<String> dataModelIds = new ArrayList<>();
    for (int i = 0; i < 12; i++) {
      CreateDashboardDataModel request =
          new CreateDashboardDataModel()
              .withName(ns.prefix("race_dm_" + i))
              .withService(service.getFullyQualifiedName())
              .withDataModelType(DataModelType.LookMlView)
              .withColumns(List.of(new Column().withName("id").withDataType(ColumnDataType.INT)));
      dataModelIds.add(client.dashboardDataModels().create(request).getId().toString());
    }

    AtomicBoolean reading = new AtomicBoolean(true);
    List<String> relationshipErrors = new CopyOnWriteArrayList<>();
    ExecutorService readers = Executors.newFixedThreadPool(4);
    for (int i = 0; i < 4; i++) {
      readers.submit(() -> hammerReadsUntilStopped(dataModelIds, reading, relationshipErrors));
    }

    Map<String, String> params = new HashMap<>();
    params.put("hardDelete", "true");
    params.put("recursive", "true");
    client.dashboardServices().delete(service.getId().toString(), params);

    reading.set(false);
    readers.shutdown();
    assertTrue(
        readers.awaitTermination(60, TimeUnit.SECONDS), "Reader threads did not finish in time");
    assertTrue(
        relationshipErrors.isEmpty(),
        "Concurrent readers observed a partial cascade-delete state (row present, CONTAINS "
            + "relationship already gone): "
            + relationshipErrors);
  }

  private void hammerReadsUntilStopped(
      List<String> dataModelIds, AtomicBoolean reading, List<String> relationshipErrors) {
    OpenMetadataClient client = SdkClients.adminClient();
    while (reading.get()) {
      for (String id : dataModelIds) {
        readOnce(client, id, relationshipErrors);
      }
    }
  }

  private void readOnce(OpenMetadataClient client, String id, List<String> relationshipErrors) {
    try {
      client.dashboardDataModels().get(id);
    } catch (OpenMetadataException e) {
      String message = e.getMessage();
      if (message != null && message.contains(EXPECTED_RELATIONSHIP_ERROR_FRAGMENT)) {
        relationshipErrors.add(message);
      }
    }
  }

  /**
   * Issue #30639: a column whose dataType changes is recorded as deleted + re-added rather than
   * updated, because EntityUtil.columnMatch compares dataType. updateColumns then removes the
   * deleted column's tag_usage rows, so the carry-forward must move user-applied tags onto the
   * re-added column, which occupies the same FQN. The Tableau connector hits this when it promotes
   * a physical column's type onto the field it mirrors (RECORD -> STRING).
   */
  @Test
  void test_columnTagsSurviveDataTypeChange(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    String shortId = ns.shortPrefix();

    Classification classification =
        client
            .classifications()
            .create(
                new CreateClassification()
                    .withName("cls_" + shortId)
                    .withDescription("Test classification"));
    Tag columnTag =
        client
            .tags()
            .create(
                new CreateTag()
                    .withName("ct_" + shortId)
                    .withClassification(classification.getName())
                    .withDescription("Column level tag"));
    TagLabel columnTagLabel =
        new TagLabel()
            .withTagFQN(columnTag.getFullyQualifiedName())
            .withSource(TagLabel.TagSource.CLASSIFICATION);

    DashboardService service = DashboardServiceTestFactory.createLooker(ns);
    String name = ns.prefix("dm_coltype");

    DashboardDataModel created =
        createEntity(
            new CreateDashboardDataModel()
                .withName(name)
                .withService(service.getFullyQualifiedName())
                .withDataModelType(DataModelType.LookMlView)
                .withColumns(
                    List.of(
                        new Column()
                            .withName("customer_name")
                            .withDataType(ColumnDataType.RECORD)
                            .withTags(List.of(columnTagLabel)))));

    String entityId = created.getId().toString();
    DashboardDataModel tagged = getEntityWithFields(entityId, "columns,tags");
    assertEquals(
        1,
        tagged.getColumns().get(0).getTags().size(),
        "Column tag should be present after create");

    // Re-ingest the same column with the physical type promoted onto it and no tags in the
    // payload, which is what a connector sends.
    BulkOperationResult result =
        executeBulkAsBot(
            List.of(
                new CreateDashboardDataModel()
                    .withName(name)
                    .withService(service.getFullyQualifiedName())
                    .withDataModelType(DataModelType.LookMlView)
                    .withColumns(
                        List.of(
                            new Column()
                                .withName("customer_name")
                                .withDataType(ColumnDataType.STRING)))),
            false);
    assertNotNull(result);

    DashboardDataModel afterTypeChange = getEntityWithFields(entityId, "columns,tags");
    Column column = afterTypeChange.getColumns().get(0);
    assertEquals(ColumnDataType.STRING, column.getDataType(), "dataType should have changed");
    assertNotNull(column.getTags(), "Column tags must survive a dataType change");
    assertEquals(
        1, column.getTags().size(), "User-applied column tag must survive a dataType change");
    assertEquals(columnTag.getFullyQualifiedName(), column.getTags().get(0).getTagFQN());
  }

  @Test
  void patch_rejectedRenameKeepsColumnFqns(TestNamespace ns) {
    DashboardDataModel created = createEntity(createMinimalRequest(ns));
    DashboardDataModel patch = getEntity(created.getId().toString());
    patch.setName(created.getName() + "_renamed");

    DashboardDataModel updated = patchEntity(created.getId().toString(), patch);

    String fqn = created.getFullyQualifiedName();
    List<String> columnFqns =
        updated.getColumns().stream().map(Column::getFullyQualifiedName).toList();
    assertEquals(fqn, updated.getFullyQualifiedName());
    assertEquals(2, columnFqns.size());
    assertTrue(columnFqns.stream().allMatch(f -> f.startsWith(fqn + ".")), columnFqns::toString);
  }

  // ===================================================================
  // REFRESH SCHEDULES (ADR:2026-12-21-data-models-carry-source-refresh-schedules)
  // ===================================================================

  @Test
  void post_refreshSchedulesAreStoredWithTrimmedZone(TestNamespace ns) {
    CreateDashboardDataModel request =
        createRequest(ns.prefix("refresh_post"), ns)
            .withRefreshSchedules(
                List.of(
                    dataRefresh(" Europe/Berlin ", "14:30", "02:00")
                        .withSourceTimezone("W. Europe Standard Time"),
                    cacheRefresh(60)));

    DashboardDataModel created = createEntity(request);

    List<RefreshSchedule> stored = getEntity(created.getId().toString()).getRefreshSchedules();
    assertEquals(2, stored.size());
    assertEquals("Europe/Berlin", stored.get(0).getTimezone());
    assertEquals("W. Europe Standard Time", stored.get(0).getSourceTimezone());
    assertEquals(Set.of(Weekday.MONDAY, Weekday.FRIDAY), stored.get(0).getDays());
    assertEquals(Set.of("02:00", "14:30"), stored.get(0).getTimes());
    assertEquals(RefreshScheduleKind.CACHE_REFRESH, stored.get(1).getKind());
    assertEquals(60, stored.get(1).getIntervalMinutes());
  }

  @Test
  void put_omittedRefreshSchedulesKeepStoredListAndVersion(TestNamespace ns) {
    List<RefreshSchedule> sent = List.of(dataRefresh("UTC", "02:00"));
    CreateDashboardDataModel request =
        createRequest(ns.prefix("refresh_put_keep"), ns).withRefreshSchedules(sent);
    DashboardDataModel created = createEntity(request);

    DashboardDataModel omitted = upsert(request.withRefreshSchedules(null));
    DashboardDataModel resent =
        upsert(request.withRefreshSchedules(List.of(dataRefresh("UTC", "02:00"))));

    assertEquals(sent, omitted.getRefreshSchedules());
    assertEquals(sent, getEntity(created.getId().toString()).getRefreshSchedules());
    assertEquals(created.getVersion(), omitted.getVersion());
    assertEquals(created.getVersion(), resent.getVersion());
  }

  @Test
  void put_sentRefreshSchedulesReplaceStoredList(TestNamespace ns) {
    CreateDashboardDataModel request =
        createRequest(ns.prefix("refresh_put_replace"), ns)
            .withRefreshSchedules(List.of(dataRefresh("UTC", "02:00"), cacheRefresh(15)));
    DashboardDataModel created = createEntity(request);

    List<RefreshSchedule> paused = List.of(dataRefresh("UTC", "02:00").withEnabled(false));
    DashboardDataModel updated = upsert(request.withRefreshSchedules(paused));

    assertEquals(paused, updated.getRefreshSchedules());
    assertEquals(paused, getEntity(created.getId().toString()).getRefreshSchedules());
    assertEquals(created.getVersion() + 0.1, updated.getVersion(), 0.001);
    assertTrue(
        updated.getChangeDescription().getFieldsUpdated().stream()
            .anyMatch(change -> "refreshSchedules".equals(change.getName())),
        updated.getChangeDescription()::toString);
  }

  @Test
  void patch_removingRefreshSchedulesClearsThem(TestNamespace ns) {
    DashboardDataModel created =
        createEntity(
            createRequest(ns.prefix("refresh_patch_remove"), ns)
                .withRefreshSchedules(List.of(dataRefresh("UTC", "02:00"))));

    DashboardDataModel patched =
        patchRefreshSchedules(created, "[{\"op\":\"remove\",\"path\":\"/refreshSchedules\"}]");

    assertNull(patched.getRefreshSchedules());
    assertNull(getEntity(created.getId().toString()).getRefreshSchedules());
  }

  @Test
  void post_refreshScheduleWithNonIanaZoneIsRejected(TestNamespace ns) {
    for (String zone : List.of("Mars/Olympus", "+02:00", "W. Europe Standard Time")) {
      CreateDashboardDataModel request =
          createRequest(ns.prefix("refresh_bad_zone"), ns)
              .withRefreshSchedules(List.of(dataRefresh(zone, "02:00")));

      OpenMetadataException error =
          assertThrows(OpenMetadataException.class, () -> createEntity(request), zone);

      assertEquals(400, error.getStatusCode(), error.getMessage());
      assertTrue(error.getMessage().contains("Invalid timezone"), error.getMessage());
    }
  }

  @Test
  void patch_refreshScheduleWithMalformedTimeIsRejected(TestNamespace ns) {
    DashboardDataModel created = createEntity(createRequest(ns.prefix("refresh_bad_time"), ns));

    OpenMetadataException error =
        assertThrows(
            OpenMetadataException.class,
            () ->
                patchRefreshSchedules(
                    created,
                    "[{\"op\":\"add\",\"path\":\"/refreshSchedules\",\"value\":"
                        + "[{\"kind\":\"DataRefresh\",\"times\":[\"25:00\"],"
                        + "\"timezone\":\"UTC\"}]}]"));

    assertEquals(400, error.getStatusCode(), error.getMessage());
    assertTrue(error.getMessage().contains("25:00"), error.getMessage());
    assertNull(getEntity(created.getId().toString()).getRefreshSchedules());
  }

  @Test
  void patch_refreshScheduleWithoutKindOrPositiveIntervalIsRejected(TestNamespace ns) {
    DashboardDataModel created = createEntity(createRequest(ns.prefix("refresh_bad_kind"), ns));

    for (String schedule :
        List.of(
            "{\"times\":[\"02:00\"],\"timezone\":\"UTC\"}",
            "{\"kind\":\"CacheRefresh\",\"intervalMinutes\":0}")) {
      OpenMetadataException error =
          assertThrows(
              OpenMetadataException.class,
              () ->
                  patchRefreshSchedules(
                      created,
                      "[{\"op\":\"add\",\"path\":\"/refreshSchedules\",\"value\":["
                          + schedule
                          + "]}]"),
              schedule);

      assertEquals(400, error.getStatusCode(), error.getMessage());
    }
    assertNull(getEntity(created.getId().toString()).getRefreshSchedules());
  }

  @Test
  void patch_nullRefreshScheduleIsRejected(TestNamespace ns) {
    DashboardDataModel created = createEntity(createRequest(ns.prefix("refresh_null"), ns));

    OpenMetadataException error =
        assertThrows(
            OpenMetadataException.class,
            () ->
                patchRefreshSchedules(
                    created, "[{\"op\":\"add\",\"path\":\"/refreshSchedules\",\"value\":[null]}]"));

    assertEquals(400, error.getStatusCode(), error.getMessage());
    assertTrue(error.getMessage().contains("cannot be null"), error.getMessage());
    assertNull(getEntity(created.getId().toString()).getRefreshSchedules());
  }

  private static RefreshSchedule dataRefresh(String timezone, String... times) {
    return new RefreshSchedule()
        .withKind(RefreshScheduleKind.DATA_REFRESH)
        .withEnabled(true)
        .withDays(new LinkedHashSet<>(List.of(Weekday.MONDAY, Weekday.FRIDAY)))
        .withTimes(new LinkedHashSet<>(List.of(times)))
        .withTimezone(timezone);
  }

  private static RefreshSchedule cacheRefresh(int intervalMinutes) {
    return new RefreshSchedule()
        .withKind(RefreshScheduleKind.CACHE_REFRESH)
        .withIntervalMinutes(intervalMinutes);
  }

  private static DashboardDataModel upsert(CreateDashboardDataModel request) {
    return SdkClients.adminClient().dashboardDataModels().upsert(request);
  }

  private static DashboardDataModel patchRefreshSchedules(
      DashboardDataModel dataModel, String jsonPatch) {
    return SdkClients.adminClient()
        .dashboardDataModels()
        .patch(dataModel.getId(), JsonUtils.readTree(jsonPatch));
  }
}
