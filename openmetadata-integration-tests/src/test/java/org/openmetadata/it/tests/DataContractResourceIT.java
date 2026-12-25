package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.it.bootstrap.SharedEntities;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.DatabaseTestFactory;
import org.openmetadata.it.factories.StorageServiceTestFactory;
import org.openmetadata.it.factories.TableTestFactory;
import org.openmetadata.it.util.NamespaceCleanup;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.ServerCaches;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.schema.api.data.ContractSLA;
import org.openmetadata.schema.api.data.ContractSecurity;
import org.openmetadata.schema.api.data.CreateContainer;
import org.openmetadata.schema.api.data.CreateDataContract;
import org.openmetadata.schema.api.data.CreateDatabaseSchema;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.data.Policy;
import org.openmetadata.schema.entity.data.DataContract;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.datacontract.DataContractResult;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.tests.TestSuite;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.ContractExecutionStatus;
import org.openmetadata.schema.type.EntityHistory;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.type.SemanticsRule;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.fluent.builders.TestCaseBuilder;
import org.openmetadata.sdk.models.ListParams;
import org.openmetadata.sdk.models.ListResponse;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.resources.data.DataContractResource;
import org.openmetadata.service.util.FullyQualifiedName;

/**
 * Integration tests for DataContract entity operations.
 *
 * <p>DataContract entities define schema and quality guarantees for data assets.
 * They can be attached to tables, topics, dashboards, etc.
 *
 * <p>Migrated from: org.openmetadata.service.resources.data.DataContractResourceTest
 */
@Execution(ExecutionMode.CONCURRENT)
public class DataContractResourceIT extends BaseEntityIT<DataContract, CreateDataContract> {
  {
    supportsFollowers = false;
    supportsOwners = false;
    supportsTags = false;
    supportsDataProducts = false;
    supportsDataContract = false;
    supportsDomains = false;
    supportsPatchDomains = false;
    supportsSearchIndex = true;
    supportsBulkAPI = false;
    supportsRecognizerFeedback = false;
    supportsConversations = false;
    supportsAsyncDelete = false;
    supportsCustomExtension = false;
    supportsLineage = false;
    supportsLifeCycle = false;
    supportsCertification = false;
    supportsListHistoryByTimestamp = true;
  }

  @Override
  protected String getResourcePath() {
    return DataContractResource.COLLECTION_PATH;
  }

  @Override
  protected CreateDataContract createMinimalRequest(TestNamespace ns) {
    Table table = createTestTable(ns);
    return new CreateDataContract()
        .withName(ns.prefix("datacontract"))
        .withEntity(table.getEntityReference())
        .withDescription("Data contract for integration test");
  }

  @Override
  protected CreateDataContract createRequest(String name, TestNamespace ns) {
    Table table = createTestTable(ns);
    return new CreateDataContract()
        .withName(name)
        .withEntity(table.getEntityReference())
        .withDescription("Data contract created by integration test");
  }

  private Table createTestTable(TestNamespace ns) {
    return createTestTable(
        ns,
        List.of(
            new Column().withName("id").withDataType(ColumnDataType.BIGINT),
            new Column().withName("name").withDataType(ColumnDataType.VARCHAR).withDataLength(255),
            new Column()
                .withName("email")
                .withDataType(ColumnDataType.VARCHAR)
                .withDataLength(255)));
  }

  private static final TestNamespace CLASS_NAMESPACE = new TestNamespace("DataContractResourceIT");
  private static volatile Database sharedDatabase;
  private static volatile DatabaseSchema sharedSchema;

  @BeforeAll
  static void createSharedSchema() {
    SdkClients.adminClient();
    final String shortId = CLASS_NAMESPACE.uniqueShortId();
    final DatabaseService service =
        DatabaseServiceTestFactory.createPostgresWithName("dc_svc_" + shortId, CLASS_NAMESPACE);
    sharedDatabase =
        DatabaseTestFactory.createWithName(service.getFullyQualifiedName(), "dc_db_" + shortId);
    sharedSchema =
        DatabaseSchemaTestFactory.create(
            sharedDatabase.getFullyQualifiedName(), "dc_schema_" + shortId);
  }

  @AfterAll
  static void deleteSharedSchema() {
    sharedSchema = null;
    sharedDatabase = null;
    NamespaceCleanup.deleteRoots(CLASS_NAMESPACE.drainTrackedRoots());
  }

  private DatabaseSchema resolveSchema(TestNamespace ns) {
    DatabaseSchema schema = sharedSchema;
    return schema != null && ns.belongsTo(DataContractResourceIT.class)
        ? schema
        : DatabaseSchemaTestFactory.createSimple(ns, DatabaseServiceTestFactory.createPostgres(ns));
  }

  private Database resolveDatabase(TestNamespace ns) {
    Database database = sharedDatabase;
    return database != null && ns.belongsTo(DataContractResourceIT.class)
        ? database
        : DatabaseTestFactory.create(
            ns, DatabaseServiceTestFactory.createPostgres(ns).getFullyQualifiedName());
  }

  private Table createTestTable(TestNamespace ns, List<Column> columns) {
    return createTestTableInSchema(ns, resolveSchema(ns), columns);
  }

  // Schema-level contract tests attach a DataContract to the table's DatabaseSchema, so each one
  // needs its own schema under sharedDatabase to avoid leaking inheritance to sibling tests.
  private Table createTestTableInIsolatedSchema(TestNamespace ns) {
    String shortId = ns.uniqueShortId();
    CreateDatabaseSchema schemaReq = new CreateDatabaseSchema();
    schemaReq.setName("dc_iso_schema_" + shortId);
    schemaReq.setDatabase(resolveDatabase(ns).getFullyQualifiedName());
    DatabaseSchema isolatedSchema = SdkClients.adminClient().databaseSchemas().create(schemaReq);
    return createTestTableInSchema(
        ns,
        isolatedSchema,
        List.of(
            new Column().withName("id").withDataType(ColumnDataType.BIGINT),
            new Column().withName("name").withDataType(ColumnDataType.VARCHAR).withDataLength(255),
            new Column()
                .withName("email")
                .withDataType(ColumnDataType.VARCHAR)
                .withDataLength(255)));
  }

  private Table createTestTableInSchema(
      TestNamespace ns, DatabaseSchema schema, List<Column> columns) {
    String shortId = ns.uniqueShortId();

    CreateTable tableRequest = new CreateTable();
    tableRequest.setName("dc_table_" + shortId);
    tableRequest.setDatabaseSchema(schema.getFullyQualifiedName());
    tableRequest.setColumns(columns);

    return SdkClients.adminClient().tables().create(tableRequest);
  }

  @Override
  protected DataContract createEntity(CreateDataContract createRequest) {
    return SdkClients.adminClient().dataContracts().create(createRequest);
  }

  @Override
  protected DataContract getEntity(String id) {
    return SdkClients.adminClient().dataContracts().get(id);
  }

  @Override
  protected DataContract getEntityByName(String fqn) {
    return SdkClients.adminClient().dataContracts().getByName(fqn);
  }

  @Override
  protected DataContract patchEntity(String id, DataContract entity) {
    return SdkClients.adminClient().dataContracts().update(id, entity);
  }

  @Override
  protected void deleteEntity(String id) {
    SdkClients.adminClient().dataContracts().delete(id);
  }

  @Override
  protected void restoreEntity(String id) {
    SdkClients.adminClient().dataContracts().restore(id);
  }

  @Override
  protected void hardDeleteEntity(String id) {
    Map<String, String> params = new HashMap<>();
    params.put("hardDelete", "true");
    SdkClients.adminClient().dataContracts().delete(id, params);
  }

  @Override
  protected String getEntityType() {
    return "dataContract";
  }

  @Override
  protected void validateCreatedEntity(DataContract entity, CreateDataContract createRequest) {
    assertEquals(createRequest.getName(), entity.getName());
    assertNotNull(entity.getEntity(), "DataContract must have an entity reference");
    assertEquals(createRequest.getEntity().getId(), entity.getEntity().getId());
    assertEquals(createRequest.getEntity().getType(), entity.getEntity().getType());
    if (createRequest.getDescription() != null) {
      assertEquals(createRequest.getDescription(), entity.getDescription());
    }
  }

  @Override
  protected ListResponse<DataContract> listEntities(ListParams params) {
    return SdkClients.adminClient().dataContracts().list(params);
  }

  @Override
  protected DataContract getEntityWithFields(String id, String fields) {
    return SdkClients.adminClient().dataContracts().get(id, fields);
  }

  @Override
  protected DataContract getEntityByNameWithFields(String fqn, String fields) {
    return SdkClients.adminClient().dataContracts().getByName(fqn, fields);
  }

  @Override
  protected DataContract getEntityIncludeDeleted(String id) {
    return SdkClients.adminClient().dataContracts().get(id, null, "deleted");
  }

  @Override
  protected EntityHistory getVersionHistory(UUID id) {
    return SdkClients.adminClient().dataContracts().getVersionList(id);
  }

  @Override
  protected DataContract getVersion(UUID id, Double version) {
    return SdkClients.adminClient().dataContracts().getVersion(id.toString(), version);
  }

  @Override
  @Test
  void post_entityWithDots_200(TestNamespace ns) {
    // DataContract FQN uses a different pattern that doesn't quote dots in names
    // Just verify that the entity can be created with dots in name
    String nameWithDots = ns.prefix("foo.bar");
    CreateDataContract createRequest = createRequest(nameWithDots, ns);
    DataContract created = createEntity(createRequest);
    assertNotNull(created.getId());
    assertEquals(nameWithDots, created.getName());
    assertEquals(
        createRequest.getEntity().getFullyQualifiedName() + ".dataContract_" + nameWithDots,
        created.getFullyQualifiedName());
  }

  static Stream<Arguments> governedAssets() {
    return Stream.of(
        Arguments.of(
            "table",
            (Function<TestNamespace, EntityReference>)
                ns ->
                    TableTestFactory.createSimple(
                            ns, DatabaseSchemaTestFactory.createSimple(ns).getFullyQualifiedName())
                        .getEntityReference()),
        Arguments.of(
            "container",
            (Function<TestNamespace, EntityReference>)
                ns ->
                    SdkClients.adminClient()
                        .containers()
                        .create(
                            new CreateContainer()
                                .withName(ns.prefix("dc_container"))
                                .withService(
                                    StorageServiceTestFactory.createS3(ns).getFullyQualifiedName()))
                        .getEntityReference()));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("governedAssets")
  void testGetDataContractByEntityId(
      String entityType, Function<TestNamespace, EntityReference> createAsset, TestNamespace ns) {
    EntityReference asset = createAsset.apply(ns);
    DataContract contract =
        createEntity(
            new CreateDataContract()
                .withName(ns.prefix("by_entity_" + entityType))
                .withEntity(asset));
    DataContract fetched =
        SdkClients.adminClient().dataContracts().getByEntityId(asset.getId(), entityType);
    assertEquals(contract.getId(), fetched.getId(), "the contract bound to the " + entityType);
  }

  @Test
  void testTableKeepsSchemaContractStatusAfterValidationGivesItAnEmptyContract(TestNamespace ns) {
    Table table = createTestTableInIsolatedSchema(ns);
    DataContract schemaContract = createApprovedSchemaContract(ns, table);
    validateByEntity(table);
    DataContract effective =
        SdkClients.adminClient().dataContracts().getByEntityId(table.getId(), "table");
    assertNotEquals(Boolean.TRUE, effective.getInherited(), "validation stores an own contract");
    assertEquals(EntityStatus.APPROVED, effective.getEntityStatus());
    assertEquals(schemaContract.getDescription(), effective.getDescription());
  }

  @Test
  void testTableContractWithOwnRulesKeepsItsOwnStatusOverSchemaContract(TestNamespace ns) {
    Table table = createTestTableInIsolatedSchema(ns);
    createApprovedSchemaContract(ns, table);
    createEntity(
        new CreateDataContract()
            .withName(ns.prefix("table_contract"))
            .withEntity(table.getEntityReference())
            .withEntityStatus(EntityStatus.DRAFT)
            .withSemantics(
                List.of(
                    new SemanticsRule()
                        .withName("Description Required")
                        .withDescription("Ensures description is provided")
                        .withRule("{ \"!!\": { \"var\": \"description\" } }"))));
    DataContract effective =
        SdkClients.adminClient().dataContracts().getByEntityId(table.getId(), "table");
    assertEquals(EntityStatus.DRAFT, effective.getEntityStatus());
  }

  @Test
  void testTableKeepsRejectedStatusOfItsEmptyContractOverSchemaContract(TestNamespace ns) {
    Table table = createTestTableInIsolatedSchema(ns);
    createApprovedSchemaContract(ns, table);
    createEntity(
        new CreateDataContract()
            .withName(ns.prefix("table_contract"))
            .withEntity(table.getEntityReference())
            .withEntityStatus(EntityStatus.REJECTED));
    DataContract effective =
        SdkClients.adminClient().dataContracts().getByEntityId(table.getId(), "table");
    assertEquals(EntityStatus.REJECTED, effective.getEntityStatus());
  }

  @Test
  void testTableContractKeepsItsOwnDescriptionOverSchemaContract(TestNamespace ns) {
    Table table = createTestTableInIsolatedSchema(ns);
    createApprovedSchemaContract(ns, table);
    createEntity(
        new CreateDataContract()
            .withName(ns.prefix("table_contract"))
            .withEntity(table.getEntityReference())
            .withDescription("Rules specific to this table"));
    DataContract effective =
        SdkClients.adminClient().dataContracts().getByEntityId(table.getId(), "table");
    assertEquals("Rules specific to this table", effective.getDescription());
  }

  private DataContract createApprovedSchemaContract(TestNamespace ns, Table table) {
    return createEntity(
        new CreateDataContract()
            .withName(ns.prefix("schema_contract"))
            .withEntity(table.getDatabaseSchema())
            .withDescription("Contract governing every table in the schema")
            .withEntityStatus(EntityStatus.APPROVED));
  }

  private static void validateByEntity(Table table) {
    SdkClients.adminClient()
        .getHttpClient()
        .execute(
            HttpMethod.POST,
            "/v1/dataContracts/entity/validate",
            null,
            DataContractResult.class,
            RequestOptions.builder()
                .queryParam("entityId", table.getId().toString())
                .queryParam("entityType", "table")
                .build());
  }

  @Test
  void testEnforceUniqueDataContractPerEntity(TestNamespace ns) {
    Table table = createTestTable(ns);
    CreateDataContract request1 =
        new CreateDataContract()
            .withName(ns.prefix("contract1"))
            .withEntity(table.getEntityReference())
            .withDescription("First contract");
    createEntity(request1);
    CreateDataContract request2 =
        new CreateDataContract()
            .withName(ns.prefix("contract2"))
            .withEntity(table.getEntityReference())
            .withDescription("Second contract - should fail");
    assertEquals(
        400,
        assertThrows(OpenMetadataException.class, () -> createEntity(request2)).getStatusCode(),
        "a second contract for the same table");
  }

  @Test
  void testDataContractWithInvalidEntity(TestNamespace ns) {
    UUID fakeId = UUID.randomUUID();
    EntityReference fakeEntity = new EntityReference().withId(fakeId).withType("table");
    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("invalid_entity"))
            .withEntity(fakeEntity)
            .withDescription("Should fail");
    assertEquals(
        404,
        assertThrows(OpenMetadataException.class, () -> createEntity(request)).getStatusCode(),
        "a contract for a table that does not exist");
  }

  @Test
  void testDataContractWithNullEntityReference(TestNamespace ns) {
    CreateDataContract request =
        new CreateDataContract().withName(ns.prefix("null_entity")).withDescription("Should fail");
    assertEquals(
        400,
        assertThrows(OpenMetadataException.class, () -> createEntity(request)).getStatusCode(),
        "a contract without an entity");
  }

  // #33486: the UI sends only id and type, so the stored reference must be built from the entity.
  @Test
  void testContractCreatedWithIdAndTypeStoresTheFullEntityReference(TestNamespace ns) {
    Table table = createTestTable(ns);
    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("id_type_entity"))
            .withEntity(new EntityReference().withId(table.getId()).withType("table"));
    DataContract created = createEntity(request);
    DataContract fetched = getEntity(created.getId().toString());
    assertEquals(table.getName(), created.getEntity().getName());
    assertEquals(table.getFullyQualifiedName(), created.getEntity().getFullyQualifiedName());
    assertEquals(table.getFullyQualifiedName(), fetched.getEntity().getFullyQualifiedName());
  }

  @Test
  void testContractWhoseEntityReferenceNamesAnotherEntityIsRejected(TestNamespace ns) {
    Table table = createTestTable(ns);
    Table otherTable = createTestTable(ns);
    EntityReference misnamed =
        table
            .getEntityReference()
            .withName(otherTable.getName())
            .withFullyQualifiedName(otherTable.getFullyQualifiedName());
    CreateDataContract request =
        new CreateDataContract().withName(ns.prefix("misnamed_entity")).withEntity(misnamed);
    OpenMetadataException error =
        assertThrows(OpenMetadataException.class, () -> createEntity(request));
    assertEquals(400, error.getStatusCode());
  }

  @Test
  void testListDataContracts(TestNamespace ns) {
    Table table = createTestTable(ns);
    DataContract approved =
        createEntity(
            new CreateDataContract()
                .withName(ns.prefix("list_approved"))
                .withEntity(table.getEntityReference())
                .withEntityStatus(EntityStatus.APPROVED));
    assertEquals(
        List.of(approved.getId()),
        listedWithStatus(approved, "Approved"),
        "the Approved list holds the contract");
    assertEquals(List.of(), listedWithStatus(approved, "Draft"), "the Draft list leaves it out");
  }

  // shortcut: the list ignores its documented `entity` filter, so this reads one status page of
  // 1000 and keeps only the given contract; scope by entity once the server applies that filter.
  private List<UUID> listedWithStatus(DataContract contract, String status) {
    ListParams params = new ListParams();
    params.setLimit(1000);
    params.addQueryParam("status", status);
    return listEntities(params).getData().stream()
        .map(DataContract::getId)
        .filter(contract.getId()::equals)
        .toList();
  }

  @Test
  void testSearchDataContracts(TestNamespace ns) {
    String searchToken = ns.prefix("contract_search");
    DataContract contractByName =
        createEntity(
            new CreateDataContract()
                .withName(searchToken + "_name")
                .withEntity(createTestTable(ns).getEntityReference()));
    DataContract contractByDisplayName =
        createEntity(
            new CreateDataContract()
                .withName(ns.prefix("different_name"))
                .withDisplayName(searchToken + " Display")
                .withEntity(createTestTable(ns).getEntityReference()));
    Set<UUID> both = Set.of(contractByName.getId(), contractByDisplayName.getId());
    assertEquals(both, searchedIds(searchToken), "matches by name and by display name");
    assertEquals(
        both, searchedIds(searchToken.toUpperCase(Locale.ROOT)), "matches ignore letter case");
    assertEquals(Set.of(), searchedIds(ns.prefix("no_match")), "a query nothing matches");
  }

  private Set<UUID> searchedIds(String query) {
    return searchDataContracts(query).getData().stream()
        .map(DataContract::getId)
        .collect(Collectors.toSet());
  }

  private ResultList<DataContract> searchDataContracts(String query) {
    OpenMetadataClient client = SdkClients.adminClient();
    RequestOptions options =
        RequestOptions.builder()
            .queryParam("q", query)
            .queryParam("limit", "50")
            .queryParam("offset", "0")
            .build();
    return client
        .getHttpClient()
        .execute(
            HttpMethod.GET,
            "/v1/dataContracts/search",
            null,
            DataContractResultList.class,
            options);
  }

  private static class DataContractResultList extends ResultList<DataContract> {}

  @Test
  void testCreateOrUpdateDataContract(TestNamespace ns) {
    Table table = createTestTable(ns);
    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("create_or_update"))
            .withEntity(table.getEntityReference())
            .withDescription("Initial creation");
    DataContract contract = SdkClients.adminClient().dataContracts().createOrUpdate(request);
    assertNotNull(contract);
    assertEquals("Initial creation", contract.getDescription());
    request.setDescription("Updated via createOrUpdate");
    DataContract updated = SdkClients.adminClient().dataContracts().createOrUpdate(request);
    assertEquals("Updated via createOrUpdate", updated.getDescription());
    assertEquals(contract.getId(), updated.getId());
  }

  @Test
  void testCreateStampsUpdatedByAndUpdatedAt(TestNamespace ns) {
    Table table = createTestTable(ns);
    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("created_fields"))
            .withEntity(table.getEntityReference())
            .withDescription("Created fields test");
    DataContract contract = createEntity(request);
    assertNotNull(contract.getUpdatedAt(), "updatedAt on create");
    assertEquals("admin", contract.getUpdatedBy());
  }

  /** One contract field a PATCH sets, and what a fresh GET must then read back. */
  private record PatchedField(
      String name,
      UnaryOperator<DataContract> change,
      Function<DataContract, Object> stored,
      Object expected) {
    @Override
    public String toString() {
      return name;
    }
  }

  static Stream<PatchedField> patchedFields() {
    return Stream.of(
        new PatchedField(
            "semantics",
            contract ->
                contract.withSemantics(
                    List.of(
                        new SemanticsRule()
                            .withName("Owner Required")
                            .withDescription("Entity must have an owner")
                            .withRule("{ \"!!\": { \"var\": \"owner\" } }"))),
            contract -> contract.getSemantics().stream().map(SemanticsRule::getName).toList(),
            List.of("Owner Required")),
        new PatchedField(
            "schema",
            contract ->
                contract.withSchema(
                    List.of(
                        new Column().withName("id").withDataType(ColumnDataType.BIGINT),
                        new Column().withName("name").withDataType(ColumnDataType.VARCHAR),
                        new Column().withName("email").withDataType(ColumnDataType.VARCHAR))),
            contract -> contract.getSchema().stream().map(Column::getName).toList(),
            List.of("id", "name", "email")),
        new PatchedField(
            "reviewers",
            contract -> contract.withReviewers(List.of(SharedEntities.get().USER1_REF)),
            contract -> contract.getReviewers().stream().map(EntityReference::getName).toList(),
            List.of("shared_user1")),
        new PatchedField(
            "sla",
            contract -> contract.withSla(new ContractSLA().withAvailabilityTime("10:00 UTC")),
            contract -> contract.getSla().getAvailabilityTime(),
            "10:00 UTC"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("patchedFields")
  void testPatchStoresContractField(PatchedField field, TestNamespace ns) {
    DataContract contract =
        createEntity(
            new CreateDataContract()
                .withName(ns.prefix("patch_" + field.name()))
                .withEntity(createTestTable(ns).getEntityReference()));
    patchEntity(contract.getId().toString(), field.change().apply(contract));
    assertEquals(
        field.expected(),
        field.stored().apply(getEntityWithFields(contract.getId().toString(), "reviewers")),
        "the stored " + field.name());
  }

  @Test
  void testDataContractWithAllFields(TestNamespace ns) {
    Table table = createTestTable(ns);
    SharedEntities shared = SharedEntities.get();
    List<SemanticsRule> semanticsRules =
        List.of(
            new SemanticsRule()
                .withName("Description Required")
                .withDescription("Must have description")
                .withRule("{ \"!!\": { \"var\": \"description\" } }"),
            new SemanticsRule()
                .withName("Has an owner")
                .withDescription("Must have an owner")
                .withRule("{ \"!!\": { \"var\": \"owners\" } }"));
    // Schema columns must match table columns (id, name, email)
    List<Column> schemaColumns =
        List.of(
            new Column()
                .withName("id")
                .withDataType(ColumnDataType.BIGINT)
                .withDescription("Primary key"),
            new Column()
                .withName("name")
                .withDataType(ColumnDataType.VARCHAR)
                .withDescription("Name column"));
    ContractSLA sla = new ContractSLA().withAvailabilityTime("09:00 UTC");
    ContractSecurity security =
        new ContractSecurity()
            .withDataClassification("Confidential")
            .withPolicies(
                List.of(
                    new Policy()
                        .withAccessPolicy("analyst-access")
                        .withIdentities(List.of("analyst@example.com"))));
    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("all_fields"))
            .withDisplayName("Complete Data Contract")
            .withEntity(table.getEntityReference())
            .withDescription("Data contract with all fields populated")
            .withEntityStatus(EntityStatus.APPROVED)
            .withSemantics(semanticsRules)
            .withSchema(schemaColumns)
            .withSla(sla)
            .withSecurity(security)
            .withReviewers(List.of(shared.USER1_REF));
    DataContract contract = createEntity(request);
    assertEquals("Complete Data Contract", contract.getDisplayName());
    assertEquals(EntityStatus.APPROVED, contract.getEntityStatus());
    assertEquals(
        List.of("Description Required", "Has an owner"),
        contract.getSemantics().stream().map(SemanticsRule::getName).toList());
    assertEquals(
        List.of("id", "name"), contract.getSchema().stream().map(Column::getName).toList());
    assertEquals("09:00 UTC", contract.getSla().getAvailabilityTime());
    ContractSecurity stored =
        SdkClients.adminClient().dataContracts().get(contract.getId().toString()).getSecurity();
    assertEquals("Confidential", stored.getDataClassification());
    assertEquals("analyst-access", stored.getPolicies().getFirst().getAccessPolicy());
    assertEquals(List.of("analyst@example.com"), stored.getPolicies().getFirst().getIdentities());
    assertEquals(
        List.of(shared.USER1_REF.getId()),
        contract.getReviewers().stream().map(EntityReference::getId).toList());
  }

  @Test
  void testListDataContractResultsLimitsBeforeDeserialization(TestNamespace ns) {
    final DataContract contract =
        SdkClients.adminClient().dataContracts().create(createMinimalRequest(ns));
    final long start = System.currentTimeMillis() - 10_000;
    addExecutionResult(contract, start + 1, ContractExecutionStatus.Success);
    // An older invalid payload exposes reads that deserialize beyond the requested SQL page. The
    // results API rejects a non-numeric executionTime, so only SQL can store this row.
    insertContractResultRow(
        contract, "{\"timestamp\":" + start + ",\"executionTime\":\"invalid\"}");
    try {
      final ContractExecutionResultList result =
          listExecutionResults(contract, 1, start, start + 1);
      assertEquals(
          List.of(start + 1),
          result.getData().stream().map(DataContractResult::getTimestamp).toList());
      assertEquals(1, result.getPaging().getTotal());
      assertEquals(
          500,
          assertThrows(
                  OpenMetadataException.class,
                  () -> listExecutionResults(contract, 0, start, start + 1))
              .getStatusCode());
    } finally {
      deleteContractResultRow(contract, start);
    }
  }

  private static final String RESULT_EXTENSION = "dataContract.dataContractResult";

  private static void insertContractResultRow(DataContract contract, String json) {
    TestSuiteBootstrap.getJdbi()
        .useHandle(
            handle ->
                handle
                    .createUpdate(
                        "INSERT INTO entity_extension_time_series"
                            + " (entityFQNHash, extension, jsonSchema, json)"
                            + " VALUES (:fqnHash, :extension, 'dataContractResult', "
                            + jsonValue()
                            + ")")
                    .bind("fqnHash", FullyQualifiedName.buildHash(contract.getFullyQualifiedName()))
                    .bind("extension", RESULT_EXTENSION)
                    .bind("json", json)
                    .execute());
  }

  private static void deleteContractResultRow(DataContract contract, long timestamp) {
    TestSuiteBootstrap.getJdbi()
        .useHandle(
            handle ->
                handle
                    .createUpdate(
                        "DELETE FROM entity_extension_time_series WHERE entityFQNHash = :fqnHash"
                            + " AND extension = :extension AND timestamp = :timestamp")
                    .bind("fqnHash", FullyQualifiedName.buildHash(contract.getFullyQualifiedName()))
                    .bind("extension", RESULT_EXTENSION)
                    .bind("timestamp", timestamp)
                    .execute());
  }

  private ContractExecutionResultList listExecutionResults(
      DataContract contract, int limit, long start, long end) {
    return SdkClients.adminClient()
        .getHttpClient()
        .execute(
            HttpMethod.GET,
            "/v1/dataContracts/" + contract.getId() + "/results",
            null,
            ContractExecutionResultList.class,
            RequestOptions.builder()
                .queryParam("limit", String.valueOf(limit))
                .queryParam("startTs", String.valueOf(start))
                .queryParam("endTs", String.valueOf(end))
                .build());
  }

  private static class ContractExecutionResultList extends ResultList<DataContractResult> {}

  private DataContractResult addExecutionResult(
      DataContract contract, long timestamp, ContractExecutionStatus status) {
    return SdkClients.adminClient()
        .dataContracts()
        .addResult(
            contract.getId(),
            new DataContractResult()
                .withId(UUID.randomUUID())
                .withDataContractFQN(contract.getFullyQualifiedName())
                .withTimestamp(timestamp)
                .withContractExecutionStatus(status));
  }

  /**
   * A contract left pointing at another contract's suite gets a suite of its own on its next
   * update. The other suite keeps its tests and stops linking back.
   * ADR:2026-10-26-a-data-contract-only-acts-on-the-test-suite-named-after-it
   */
  @Test
  void testUpdateReleasesAnotherContractsTestSuite(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table ownerTable = createTestTable(ns);
    TestCase ownerTest = rowCountTest(client, ns, ownerTable, "suite_owner_tc");
    DataContract owner =
        contractWithExpectations(ns, ownerTable, "suite_owner", List.of(ownerTest));
    Table borrowerTable = createTestTable(ns);
    CreateDataContract borrowerRequest =
        new CreateDataContract()
            .withName(ns.prefix("suite_borrower"))
            .withEntity(borrowerTable.getEntityReference())
            .withEntityStatus(EntityStatus.APPROVED);
    DataContract borrower = createEntity(borrowerRequest);
    TestCase borrowerTest = rowCountTest(client, ns, borrowerTable, "suite_borrower_tc");
    pointAtTestSuiteOf(borrower, owner, List.of(borrowerTest));
    DataContract updated =
        client
            .dataContracts()
            .createOrUpdate(
                borrowerRequest.withQualityExpectations(
                    List.of(borrowerTest.getEntityReference())));
    TestSuite borrowerSuite =
        client.testSuites().get(updated.getTestSuite().getId().toString(), "tests");
    assertEquals(updated.getId().toString(), borrowerSuite.getName());
    TestSuite ownerSuite =
        client.testSuites().get(owner.getTestSuite().getId().toString(), "tests,dataContract");
    assertEquals(
        List.of(ownerTest.getId()),
        ownerSuite.getTests().stream().map(EntityReference::getId).toList());
    assertEquals(owner.getId(), ownerSuite.getDataContract().getId());
    assertEquals(
        0,
        containsLinksBetween(ownerSuite, borrower),
        "the owner's suite must no longer link back to the borrowing contract");
  }

  /** Hard-deleting a contract left pointing at another contract's suite leaves that suite alone. */
  @Test
  void testHardDeleteLeavesAnotherContractsTestSuite(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table ownerTable = createTestTable(ns);
    TestCase ownerTest = rowCountTest(client, ns, ownerTable, "kept_owner_tc");
    DataContract owner = contractWithExpectations(ns, ownerTable, "kept_owner", List.of(ownerTest));
    DataContract borrower =
        createEntity(
            new CreateDataContract()
                .withName(ns.prefix("deleted_borrower"))
                .withEntity(createTestTable(ns).getEntityReference())
                .withEntityStatus(EntityStatus.APPROVED));
    pointAtTestSuiteOf(borrower, owner, List.of());
    hardDeleteEntity(borrower.getId().toString());
    TestSuite ownerSuite =
        client.testSuites().get(owner.getTestSuite().getId().toString(), "tests,dataContract");
    assertFalse(Boolean.TRUE.equals(ownerSuite.getDeleted()));
    assertEquals(
        List.of(ownerTest.getId()),
        ownerSuite.getTests().stream().map(EntityReference::getId).toList());
    assertEquals(owner.getId(), ownerSuite.getDataContract().getId());
    assertEquals(
        0,
        containsLinksBetween(ownerSuite, borrower),
        "the owner's suite must not link back to the deleted contract");
  }

  /** Live CONTAINS rows from {@code suite} to {@code contract}, read from the server's database. */
  private static int containsLinksBetween(TestSuite suite, DataContract contract) {
    return TestSuiteBootstrap.getJdbi()
        .withHandle(
            handle ->
                handle
                    .createQuery(
                        "SELECT COUNT(*) FROM entity_relationship WHERE fromId = :suiteId"
                            + " AND toId = :contractId AND relation = :contains AND deleted = FALSE")
                    .bind("suiteId", suite.getId().toString())
                    .bind("contractId", contract.getId().toString())
                    .bind("contains", Relationship.CONTAINS.ordinal())
                    .mapTo(Integer.class)
                    .one());
  }

  /**
   * A PATCH that changes nothing still stores the suite a contract gets in place of another
   * contract's, so its next update does not try to create that suite again.
   */
  @Test
  void testNoOpPatchStoresTheReleasedContractsOwnSuite(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table ownerTable = createTestTable(ns);
    TestCase ownerTest = rowCountTest(client, ns, ownerTable, "noop_owner_tc");
    DataContract owner = contractWithExpectations(ns, ownerTable, "noop_owner", List.of(ownerTest));
    Table borrowerTable = createTestTable(ns);
    TestCase borrowerTest = rowCountTest(client, ns, borrowerTable, "noop_borrower_tc");
    CreateDataContract borrowerRequest =
        new CreateDataContract()
            .withName(ns.prefix("noop_borrower"))
            .withDescription("unchanged")
            .withEntity(borrowerTable.getEntityReference())
            .withEntityStatus(EntityStatus.APPROVED);
    DataContract borrower = createEntity(borrowerRequest);
    pointAtTestSuiteOf(borrower, owner, List.of(borrowerTest));
    // Patched by another user, so the change is not folded into admin's editing session.
    SdkClients.ingestionBotClient()
        .dataContracts()
        .patch(
            borrower.getId(),
            JsonUtils.readTree(
                "[{\"op\": \"replace\", \"path\": \"/description\", \"value\": \"unchanged\"}]"));
    DataContract updated =
        client
            .dataContracts()
            .createOrUpdate(
                borrowerRequest.withQualityExpectations(
                    List.of(borrowerTest.getEntityReference())));
    TestSuite suite = client.testSuites().get(updated.getTestSuite().getId().toString(), "");
    assertEquals(borrower.getId().toString(), suite.getName());
  }

  /** A PUT for an entity type contracts do not support is a bad request, not a missing entity. */
  @Test
  void testPutForUnsupportedEntityTypeIsRejected(TestNamespace ns) {
    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("unsupported_put"))
            .withEntity(
                new EntityReference().withId(UUID.randomUUID()).withType("unsupportedType"));
    OpenMetadataException error =
        assertThrows(
            OpenMetadataException.class,
            () -> SdkClients.adminClient().dataContracts().createOrUpdate(request));
    assertEquals(400, error.getStatusCode());
  }

  private DataContract contractWithExpectations(
      TestNamespace ns, Table table, String name, List<TestCase> tests) {
    return createEntity(
        new CreateDataContract()
            .withName(ns.prefix(name))
            .withEntity(table.getEntityReference())
            .withEntityStatus(EntityStatus.APPROVED)
            .withQualityExpectations(tests.stream().map(TestCase::getEntityReference).toList()));
  }

  private static TestCase rowCountTest(
      OpenMetadataClient client, TestNamespace ns, Table table, String name) {
    return TestCaseBuilder.create(client)
        .name(ns.prefix(name))
        .forTable(table)
        .testDefinition("tableRowCountToEqual")
        .parameter("value", "100")
        .create();
  }

  /**
   * Stores {@code contract} with {@code expectations}, pointing at {@code owner}'s suite, with the
   * suite linked back to it. No API can produce this any more: create clears a borrowed suite. So
   * it rewrites the contract's row and adds the link with SQL. Interim (java-it.md, a seeded row):
   * the contract's row was served by the API, so it is evicted with ServerCaches.evict until the
   * kit's Seed can do that. The seed goes when a migration rewrites borrowed-suite rows, or when
   * the code that reads them is removed.
   */
  private static void pointAtTestSuiteOf(
      DataContract contract, DataContract owner, List<TestCase> expectations) {
    String id = contract.getId().toString();
    DataContract stored =
        JsonUtils.readValue(
            TestSuiteBootstrap.getJdbi()
                .withHandle(
                    handle ->
                        handle
                            .createQuery("SELECT json FROM data_contract_entity WHERE id = :id")
                            .bind("id", id)
                            .mapTo(String.class)
                            .one()),
            DataContract.class);
    String json =
        JsonUtils.pojoToJson(
            stored
                .withTestSuite(owner.getTestSuite())
                .withQualityExpectations(
                    expectations.stream().map(TestCase::getEntityReference).toList()));
    TestSuiteBootstrap.getJdbi()
        .useHandle(
            handle -> {
              handle
                  .createUpdate(
                      "UPDATE data_contract_entity SET json = " + jsonValue() + " WHERE id = :id")
                  .bind("json", json)
                  .bind("id", id)
                  .execute();
              handle
                  .createUpdate(
                      "INSERT INTO entity_relationship"
                          + " (fromId, toId, fromEntity, toEntity, relation, relationType)"
                          + " VALUES (:suiteId, :contractId, 'testSuite', 'dataContract',"
                          + " :contains, '')")
                  .bind("suiteId", owner.getTestSuite().getId().toString())
                  .bind("contractId", id)
                  .bind("contains", Relationship.CONTAINS.ordinal())
                  .execute();
            });
    ServerCaches.evict("dataContract", contract.getId(), contract.getFullyQualifiedName());
  }

  /** The SQL that stores the {@code :json} parameter in a JSON column of the running database. */
  private static String jsonValue() {
    return TestSuiteBootstrap.getConnectionType() == ConnectionType.POSTGRES
        ? "CAST(:json AS jsonb)"
        : "CAST(:json AS JSON)";
  }

  /**
   * A contract left pointing at another contract's suite, as a create could store before it cleared
   * the field, is refused by validate rather than running that suite.
   * ADR:2026-10-26-a-data-contract-only-acts-on-the-test-suite-named-after-it
   */
  @Test
  void testValidateRefusesToRunAnotherContractsTestSuite(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table ownerTable = createTestTable(ns);
    TestCase ownerTest = rowCountTest(client, ns, ownerTable, "refused_owner_tc");
    DataContract owner =
        contractWithExpectations(ns, ownerTable, "refused_owner", List.of(ownerTest));
    Table borrowerTable = createTestTable(ns);
    DataContract borrower =
        createEntity(
            new CreateDataContract()
                .withName(ns.prefix("refused_borrower"))
                .withEntity(borrowerTable.getEntityReference())
                .withEntityStatus(EntityStatus.APPROVED));
    TestCase borrowerTest = rowCountTest(client, ns, borrowerTable, "refused_borrower_tc");
    pointAtTestSuiteOf(borrower, owner, List.of(borrowerTest));
    DataContractResult refused = client.dataContracts().validate(borrower.getId());
    assertEquals(ContractExecutionStatus.Aborted, refused.getContractExecutionStatus());
    assertTrue(
        refused.getResult().contains("does not have a test suite defined"),
        "validating must not run another contract's suite: " + refused.getResult());
  }
}
