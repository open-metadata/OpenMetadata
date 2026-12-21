package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLMapper;
import jakarta.json.Json;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import jakarta.ws.rs.core.UriInfo;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.it.bootstrap.SharedEntities;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.DatabaseTestFactory;
import org.openmetadata.it.factories.StorageServiceTestFactory;
import org.openmetadata.it.util.CustomPropertyTestSupport;
import org.openmetadata.it.util.NamespaceCleanup;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.schema.api.data.ContractSLA;
import org.openmetadata.schema.api.data.CreateContainer;
import org.openmetadata.schema.api.data.CreateDataContract;
import org.openmetadata.schema.api.data.CreateDatabaseSchema;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.data.CreateTableProfile;
import org.openmetadata.schema.api.data.RefreshFrequency;
import org.openmetadata.schema.api.domains.CreateDataProduct;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.domains.CreateDomain.DomainType;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.api.tests.CreateTestCase;
import org.openmetadata.schema.api.tests.CreateTestDefinition;
import org.openmetadata.schema.entity.data.Container;
import org.openmetadata.schema.entity.data.DataContract;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.datacontract.ContractValidation;
import org.openmetadata.schema.entity.datacontract.DataContractResult;
import org.openmetadata.schema.entity.datacontract.QualityValidation;
import org.openmetadata.schema.entity.datacontract.SemanticsValidation;
import org.openmetadata.schema.entity.datacontract.SlaValidation;
import org.openmetadata.schema.entity.datacontract.odcs.ODCSAuthoritativeDefinition;
import org.openmetadata.schema.entity.datacontract.odcs.ODCSDataContract;
import org.openmetadata.schema.entity.datacontract.odcs.ODCSDescription;
import org.openmetadata.schema.entity.datacontract.odcs.ODCSImportIssue;
import org.openmetadata.schema.entity.datacontract.odcs.ODCSImportIssueSeverity;
import org.openmetadata.schema.entity.datacontract.odcs.ODCSImportReport;
import org.openmetadata.schema.entity.datacontract.odcs.ODCSQualityRule;
import org.openmetadata.schema.entity.datacontract.odcs.ODCSQualityRuleOutcome;
import org.openmetadata.schema.entity.datacontract.odcs.ODCSSchemaElement;
import org.openmetadata.schema.entity.datacontract.odcs.ODCSSlaProperty;
import org.openmetadata.schema.entity.datacontract.odcs.ODCSTeam;
import org.openmetadata.schema.entity.datacontract.odcs.ODCSTeamMember;
import org.openmetadata.schema.entity.domains.DataProduct;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.services.StorageService;
import org.openmetadata.schema.entity.services.ingestionPipelines.IngestionPipeline;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineStatus;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineStatusType;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.tests.TestCaseParameterValue;
import org.openmetadata.schema.tests.TestDefinition;
import org.openmetadata.schema.tests.TestPlatform;
import org.openmetadata.schema.tests.TestSuite;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.ColumnProfile;
import org.openmetadata.schema.type.ContractExecutionStatus;
import org.openmetadata.schema.type.DmlOperationType;
import org.openmetadata.schema.type.EntityHistory;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.type.SemanticsRule;
import org.openmetadata.schema.type.SystemProfile;
import org.openmetadata.schema.type.TableProfile;
import org.openmetadata.schema.type.TestDefinitionEntityType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.ForbiddenException;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.fluent.DataContracts;
import org.openmetadata.sdk.fluent.DataContracts.FluentDataContract;
import org.openmetadata.sdk.fluent.builders.TestCaseBuilder;
import org.openmetadata.sdk.models.ListParams;
import org.openmetadata.sdk.models.ListResponse;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;
import org.openmetadata.service.datacontract.odcs.ODCSExportContext;
import org.openmetadata.service.datacontract.odcs.ODCSExportService;
import org.openmetadata.service.datacontract.odcs.ODCSProfiles;
import org.openmetadata.service.datacontract.odcs.ODCSPublishedSchema;
import org.openmetadata.service.jdbi3.DataContractRepository;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.limits.DefaultLimits;
import org.openmetadata.service.resources.data.DataContractResource;
import org.openmetadata.service.security.AuthRequest;
import org.openmetadata.service.security.AuthorizationLogic;
import org.openmetadata.service.security.DefaultAuthorizer;
import org.openmetadata.service.security.auth.CatalogSecurityContext;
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

  // ===================================================================
  // ABSTRACT METHOD IMPLEMENTATIONS (Required by BaseEntityIT)
  // ===================================================================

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
    java.util.Map<String, String> params = new java.util.HashMap<>();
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

  // ===================================================================
  // OVERRIDDEN TESTS - DataContract FQN doesn't quote dots in names
  // ===================================================================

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
    assertNotNull(created.getFullyQualifiedName());
  }

  // ===================================================================
  // DATA CONTRACT-SPECIFIC TESTS
  // ===================================================================

  @Test
  void testCreateDataContract(TestNamespace ns) {
    Table table = createTestTable(ns);

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("test_create"))
            .withEntity(table.getEntityReference())
            .withDescription("Test data contract creation");

    DataContract contract = createEntity(request);

    assertNotNull(contract);
    assertNotNull(contract.getId());
    assertEquals(request.getName(), contract.getName());
    assertEquals(request.getDescription(), contract.getDescription());
    assertNotNull(contract.getEntity());
    assertEquals(table.getId(), contract.getEntity().getId());
  }

  @Test
  void testGetDataContractByEntityId(TestNamespace ns) {
    Table table = createTestTable(ns);

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("test_get_by_entity"))
            .withEntity(table.getEntityReference())
            .withDescription("Test get by entity ID");

    DataContract contract = createEntity(request);

    DataContract fetched =
        SdkClients.adminClient().dataContracts().getByEntityId(table.getId(), "table");

    assertNotNull(fetched);
    assertEquals(contract.getId(), fetched.getId());
  }

  @Test
  void testTableInheritsApprovedSchemaContract(TestNamespace ns) {
    Table table = createTestTableInIsolatedSchema(ns);

    DataContract schemaContract =
        createEntity(
            new CreateDataContract()
                .withName(ns.prefix("schema_contract"))
                .withEntity(table.getDatabaseSchema())
                .withSla(new ContractSLA().withRefreshFrequency(minuteFrequency(15)))
                .withEntityStatus(EntityStatus.APPROVED));

    DataContract effective =
        SdkClients.adminClient().dataContracts().getByEntityId(table.getId(), "table");

    assertEquals(schemaContract.getName(), effective.getName());
    assertEquals(table.getId(), effective.getEntity().getId());
    assertTrue(effective.getInherited());
    assertEquals(minuteFrequency(15), effective.getSla().getRefreshFrequency());
    assertEquals(EntityStatus.APPROVED, effective.getEntityStatus());
  }

  @Test
  void testTableKeepsSchemaContractStatusAfterValidationGivesItAnEmptyContract(TestNamespace ns) {
    Table table = createTestTableInIsolatedSchema(ns);
    createApprovedSchemaContract(ns, table);

    validateByEntity(table);
    DataContract effective =
        SdkClients.adminClient().dataContracts().getByEntityId(table.getId(), "table");

    assertNotEquals(Boolean.TRUE, effective.getInherited(), "validation stores an own contract");
    assertEquals(EntityStatus.APPROVED, effective.getEntityStatus());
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
  void testTableShowsSchemaContractDescriptionAfterValidationGivesItAnEmptyContract(
      TestNamespace ns) {
    Table table = createTestTableInIsolatedSchema(ns);
    DataContract schemaContract = createApprovedSchemaContract(ns, table);

    validateByEntity(table);
    DataContract effective =
        SdkClients.adminClient().dataContracts().getByEntityId(table.getId(), "table");

    assertNotEquals(Boolean.TRUE, effective.getInherited(), "validation stores an own contract");
    assertEquals(schemaContract.getDescription(), effective.getDescription());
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

  @Test
  void testRunNowOnASchemaContractValidatesEveryTableItGoverns(TestNamespace ns) {
    Table first = createTestTableInIsolatedSchema(ns);
    Table second = siblingTable(first, ns.uniqueShortId());
    DataContract schemaContract =
        createEntity(
            new CreateDataContract()
                .withName(ns.prefix("schema_contract"))
                .withEntity(first.getDatabaseSchema())
                .withEntityStatus(EntityStatus.APPROVED)
                .withSemantics(
                    List.of(
                        new SemanticsRule()
                            .withName("Has one owner")
                            .withDescription("Exactly one owner")
                            .withRule("{\"==\":[{\"length\":{\"var\":\"owners\"}},1]}"))));

    SdkClients.adminClient().dataContracts().validate(schemaContract.getId());

    for (Table table : List.of(first, second)) {
      Awaitility.await("table " + table.getName() + " validated against the schema contract")
          .atMost(Duration.ofMinutes(2))
          .pollInterval(Duration.ofSeconds(1))
          .ignoreExceptions()
          .untilAsserted(
              () -> {
                DataContract own =
                    SdkClients.adminClient().dataContracts().getByEntityId(table.getId(), "table");
                assertNotEquals(Boolean.TRUE, own.getInherited(), "results need a stored contract");
                assertEquals(
                    ContractExecutionStatus.Failed,
                    SdkClients.adminClient()
                        .dataContracts()
                        .getLatestResult(own.getId())
                        .getContractExecutionStatus());
              });
    }
  }

  @Test
  void testRunNowOnASchemaContractSkipsTablesThatDidNotChange(TestNamespace ns) {
    Table table = createTestTableInIsolatedSchema(ns);
    DataContract schemaContract =
        createEntity(
            new CreateDataContract()
                .withName(ns.prefix("schema_contract"))
                .withEntity(table.getDatabaseSchema())
                .withEntityStatus(EntityStatus.APPROVED)
                .withSemantics(
                    List.of(
                        new SemanticsRule()
                            .withName("Has one owner")
                            .withDescription("Exactly one owner")
                            .withRule("{\"==\":[{\"length\":{\"var\":\"owners\"}},1]}"))));
    SdkClients.adminClient().dataContracts().validate(schemaContract.getId());
    String firstResult = awaitLatestResultOf(table, null);

    SdkClients.adminClient().dataContracts().validate(schemaContract.getId());
    SdkClients.adminClient().dataContracts().validate(schemaContract.getId());

    // A table validates in a second or two here, so a re-run would show inside this window.
    Awaitility.await("no new result for the unchanged table")
        .during(Duration.ofSeconds(10))
        .atMost(Duration.ofSeconds(15))
        .pollInterval(Duration.ofSeconds(1))
        .until(() -> firstResult.equals(latestResultIdOf(table)));

    SdkClients.adminClient()
        .tables()
        .update(
            table.getId().toString(),
            SdkClients.adminClient()
                .tables()
                .get(table.getId().toString())
                .withDescription("Changed after the last run"));
    SdkClients.adminClient().dataContracts().validate(schemaContract.getId());
    awaitLatestResultOf(table, firstResult);
  }

  /** Waits for the table's stored contract to hold a result other than {@code previous}. */
  private static String awaitLatestResultOf(Table table, String previous) {
    return Awaitility.await("a new result on table " + table.getName())
        .atMost(Duration.ofMinutes(2))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .until(() -> latestResultIdOf(table), id -> id != null && !id.equals(previous));
  }

  private static String latestResultIdOf(Table table) {
    DataContract stored =
        SdkClients.adminClient().dataContracts().getByEntityId(table.getId(), "table");
    // Before the background validator materializes the table's own results contract, getByEntityId
    // returns the inherited schema contract; wait for the table's own contract so we never capture
    // the parent contract's result id as firstResult.
    return Boolean.TRUE.equals(stored.getInherited())
        ? null
        : SdkClients.adminClient()
            .dataContracts()
            .getLatestResult(stored.getId())
            .getId()
            .toString();
  }

  private static Table siblingTable(Table table, String suffix) {
    CreateTable request =
        new CreateTable()
            .withName("dc_sibling_" + suffix)
            .withDatabaseSchema(table.getDatabaseSchema().getFullyQualifiedName())
            .withColumns(List.of(new Column().withName("id").withDataType(ColumnDataType.BIGINT)));
    return SdkClients.adminClient().tables().create(request);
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
  void testGetDataContractByEntityId_containerEntity_slimEntityLoad(TestNamespace ns) {
    // Pins the perf contract on `GET /v1/dataContracts/entity?entityType=container`.
    //
    // The handler used to call `Entity.getEntity(entityType, entityId, "*", ...)`
    // which eagerly hydrates every relationship (owners, tags, followers, domains,
    // dataProducts, extension) and deserialises the entity's full stored JSON. For
    // a Container with a heavyweight `dataModel` — common in the Tahoe POC where
    // a parquet-backed container carries multi-MB column-schema metadata — that
    // single call routinely exceeded the 60-second request timeout in production
    // and starved the connection pool, taking the API server with it.
    //
    // The handler now passes `"dataProducts"` (the only field the contract
    // inheritance path actually consumes via `getEffectiveDataContract`) instead
    // of `"*"`. This test exercises the Container path end-to-end so a future
    // regression that puts `"*"` back in the resource layer fails here.
    StorageService service = StorageServiceTestFactory.createS3(ns);
    CreateContainer containerRequest =
        new CreateContainer()
            .withName(ns.prefix("dc_container"))
            .withService(service.getFullyQualifiedName())
            .withDescription("Container under data-contract perf-pinning IT");
    Container container = SdkClients.adminClient().containers().create(containerRequest);

    CreateDataContract contractRequest =
        new CreateDataContract()
            .withName(ns.prefix("test_get_by_container_entity"))
            .withEntity(container.getEntityReference())
            .withDescription("Pin slim entity load on getByEntityId");
    DataContract created = createEntity(contractRequest);

    DataContract fetched =
        SdkClients.adminClient().dataContracts().getByEntityId(container.getId(), "container");

    assertNotNull(fetched, "Container should have been resolved as a valid entity type");
    assertEquals(
        created.getId(),
        fetched.getId(),
        "getByEntityId must return the contract bound to the Container, proving the slim"
            + " `dataProducts`-only entity load is sufficient for contract resolution");
  }

  @Test
  void testUpdateDataContract(TestNamespace ns) {
    Table table = createTestTable(ns);

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("test_update"))
            .withEntity(table.getEntityReference())
            .withDescription("Initial description");

    DataContract contract = createEntity(request);
    assertEquals("Initial description", contract.getDescription());

    contract.setDescription("Updated description");
    DataContract updated = patchEntity(contract.getId().toString(), contract);

    assertEquals("Updated description", updated.getDescription());
  }

  @Test
  void testDeleteDataContract(TestNamespace ns) {
    Table table = createTestTable(ns);

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("test_delete"))
            .withEntity(table.getEntityReference())
            .withDescription("Test deletion");

    DataContract contract = createEntity(request);
    String contractId = contract.getId().toString();

    deleteEntity(contractId);

    DataContract deleted = getEntityIncludeDeleted(contractId);
    assertTrue(deleted.getDeleted());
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

    assertThrows(
        Exception.class,
        () -> createEntity(request2),
        "Creating second contract for same entity should fail");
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

    assertThrows(
        Exception.class, () -> createEntity(request), "Contract with invalid entity should fail");
  }

  @Test
  void testDataContractWithNullEntityReference(TestNamespace ns) {
    CreateDataContract request =
        new CreateDataContract().withName(ns.prefix("null_entity")).withDescription("Should fail");

    assertThrows(
        Exception.class,
        () -> createEntity(request),
        "Contract without entity reference should fail");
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
  void testDataContractVersionHistory(TestNamespace ns) {
    Table table = createTestTable(ns);

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("version_test"))
            .withEntity(table.getEntityReference())
            .withDescription("Version test contract");

    DataContract contract = createEntity(request);
    Double initialVersion = contract.getVersion();

    contract.setDescription("Updated description");
    DataContract updated = patchEntity(contract.getId().toString(), contract);
    assertTrue(updated.getVersion() >= initialVersion);

    EntityHistory history = getVersionHistory(contract.getId());
    assertNotNull(history);
    assertNotNull(history.getVersions());
    assertTrue(history.getVersions().size() >= 1);

    DataContract version = getVersion(contract.getId(), initialVersion);
    assertNotNull(version);
  }

  @Test
  void testDataContractSoftDeleteAndRestore(TestNamespace ns) {
    Table table = createTestTable(ns);

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("soft_delete"))
            .withEntity(table.getEntityReference())
            .withDescription("Soft delete test");

    DataContract contract = createEntity(request);
    String contractId = contract.getId().toString();

    deleteEntity(contractId);
    DataContract deleted = getEntityIncludeDeleted(contractId);
    assertTrue(deleted.getDeleted());

    restoreEntity(contractId);
    DataContract restored = getEntity(contractId);
    assertFalse(restored.getDeleted() != null && restored.getDeleted());
  }

  @Test
  void testDataContractHardDelete(TestNamespace ns) {
    Table table = createTestTable(ns);

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("hard_delete"))
            .withEntity(table.getEntityReference())
            .withDescription("Hard delete test");

    DataContract contract = createEntity(request);
    String contractId = contract.getId().toString();

    hardDeleteEntity(contractId);

    assertThrows(
        Exception.class,
        () -> getEntityIncludeDeleted(contractId),
        "Hard deleted contract should not be retrievable");
  }

  @Test
  void testDataContractWithDisplayName(TestNamespace ns) {
    Table table = createTestTable(ns);

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("display_name"))
            .withDisplayName("My Data Contract Display Name")
            .withEntity(table.getEntityReference())
            .withDescription("Display name test");

    DataContract contract = createEntity(request);

    assertEquals("My Data Contract Display Name", contract.getDisplayName());
  }

  @Test
  void testDataContractGetById(TestNamespace ns) {
    Table table = createTestTable(ns);

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("get_by_id"))
            .withEntity(table.getEntityReference())
            .withDescription("Get by ID test");

    DataContract contract = createEntity(request);

    DataContract fetched = getEntity(contract.getId().toString());
    assertEquals(contract.getId(), fetched.getId());
    assertEquals(contract.getName(), fetched.getName());
  }

  @Test
  void testDataContractGetByName(TestNamespace ns) {
    Table table = createTestTable(ns);

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("get_by_name"))
            .withEntity(table.getEntityReference())
            .withDescription("Get by name test");

    DataContract contract = createEntity(request);

    assertNotNull(contract.getFullyQualifiedName());
    DataContract fetched = getEntityByName(contract.getFullyQualifiedName());
    assertEquals(contract.getId(), fetched.getId());
  }

  @Test
  void testListDataContracts(TestNamespace ns) {
    Table table1 = createTestTable(ns);
    Table table2 = createTestTable(ns);
    Table table3 = createTestTable(ns);

    // Create data contracts with different entity statuses
    DataContract approvedContract =
        createEntity(
            new CreateDataContract()
                .withName(ns.prefix("list_1"))
                .withEntity(table1.getEntityReference())
                .withEntityStatus(EntityStatus.APPROVED)
                .withDescription("List test 1 - Approved"));

    DataContract draftContract =
        createEntity(
            new CreateDataContract()
                .withName(ns.prefix("list_2"))
                .withEntity(table2.getEntityReference())
                .withEntityStatus(EntityStatus.DRAFT)
                .withDescription("List test 2 - Draft"));

    DataContract rejectedContract =
        createEntity(
            new CreateDataContract()
                .withName(ns.prefix("list_3"))
                .withEntity(table3.getEntityReference())
                .withEntityStatus(EntityStatus.REJECTED)
                .withDescription("List test 3 - Rejected"));

    // Test basic list without filters
    ListParams params = new ListParams();
    params.setLimit(100);
    ListResponse<DataContract> response = listEntities(params);

    assertNotNull(response);
    assertNotNull(response.getData());
    assertTrue(response.getData().size() >= 3);

    // Test filtering by status - Approved (include entity field to verify entity reference)
    // Use higher limit to account for concurrent test execution creating multiple contracts
    ListParams approvedParams = new ListParams();
    approvedParams.setLimit(1000);
    approvedParams.setFields("entity");
    approvedParams.addQueryParam("status", "Approved");
    ListResponse<DataContract> approvedResponse = listEntities(approvedParams);

    assertNotNull(approvedResponse);
    assertNotNull(approvedResponse.getData());
    // Verify our approved contract is in the results with correct status and entity
    boolean foundApprovedContract =
        approvedResponse.getData().stream()
            .anyMatch(
                contract ->
                    contract.getId().equals(approvedContract.getId())
                        && contract.getEntityStatus() == EntityStatus.APPROVED
                        && contract.getEntity() != null
                        && contract.getEntity().getId().equals(table1.getId()));
    assertTrue(
        foundApprovedContract,
        "Expected to find the approved contract with matching entity and status");

    // Test filtering by status - Draft (include entity field to verify entity reference)
    ListParams draftParams = new ListParams();
    draftParams.setLimit(1000);
    draftParams.setFields("entity");
    draftParams.addQueryParam("status", "Draft");
    ListResponse<DataContract> draftResponse = listEntities(draftParams);

    assertNotNull(draftResponse);
    assertNotNull(draftResponse.getData());
    // Verify our draft contract is in the results with correct status and entity
    boolean foundDraftContract =
        draftResponse.getData().stream()
            .anyMatch(
                contract ->
                    contract.getId().equals(draftContract.getId())
                        && contract.getEntityStatus() == EntityStatus.DRAFT
                        && contract.getEntity() != null
                        && contract.getEntity().getId().equals(table2.getId()));
    assertTrue(
        foundDraftContract, "Expected to find the draft contract with matching entity and status");

    // Test filtering by status - Rejected (include entity field to verify entity reference)
    ListParams rejectedParams = new ListParams();
    rejectedParams.setLimit(1000);
    rejectedParams.setFields("entity");
    rejectedParams.addQueryParam("status", "Rejected");
    ListResponse<DataContract> rejectedResponse = listEntities(rejectedParams);

    assertNotNull(rejectedResponse);
    assertNotNull(rejectedResponse.getData());
    boolean foundRejectedContract =
        rejectedResponse.getData().stream()
            .anyMatch(
                contract ->
                    contract.getId().equals(rejectedContract.getId())
                        && contract.getEntityStatus() == EntityStatus.REJECTED
                        && contract.getEntity() != null
                        && contract.getEntity().getId().equals(table3.getId()));
    assertTrue(
        foundRejectedContract,
        "Expected to find the rejected contract with matching entity and status");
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

    ResultList<DataContract> matches = searchDataContracts(searchToken);

    assertTrue(matches.getData().stream().anyMatch(c -> c.getId().equals(contractByName.getId())));
    assertTrue(
        matches.getData().stream().anyMatch(c -> c.getId().equals(contractByDisplayName.getId())));
    assertEquals(
        matches.getData().size(), searchDataContracts(searchToken.toUpperCase()).getData().size());
    assertTrue(searchDataContracts(ns.prefix("no_match")).getData().isEmpty());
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
  void testDataContractWithEntityStatus(TestNamespace ns) {
    Table table = createTestTable(ns);

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("entity_status"))
            .withEntity(table.getEntityReference())
            .withEntityStatus(EntityStatus.APPROVED)
            .withDescription("Entity status test");

    DataContract contract = createEntity(request);
    assertEquals(EntityStatus.APPROVED, contract.getEntityStatus());
  }

  @Test
  void testPatchDataContractEntityStatus(TestNamespace ns) {
    Table table = createTestTable(ns);

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("patch_status"))
            .withEntity(table.getEntityReference())
            .withEntityStatus(EntityStatus.APPROVED)
            .withDescription("Patch status test");

    DataContract contract = createEntity(request);
    assertEquals(EntityStatus.APPROVED, contract.getEntityStatus());

    contract.setEntityStatus(EntityStatus.DRAFT);
    DataContract updated = patchEntity(contract.getId().toString(), contract);
    assertEquals(EntityStatus.DRAFT, updated.getEntityStatus());
  }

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
  void testDataContractFqnFormat(TestNamespace ns) {
    Table table = createTestTable(ns);

    String contractName = ns.prefix("fqn_test");
    CreateDataContract request =
        new CreateDataContract()
            .withName(contractName)
            .withEntity(table.getEntityReference())
            .withDescription("FQN format test");

    DataContract contract = createEntity(request);

    assertNotNull(contract.getFullyQualifiedName());
    assertTrue(contract.getFullyQualifiedName().contains(contractName));
  }

  @Test
  void testDataContractCreatedByAndCreatedAt(TestNamespace ns) {
    Table table = createTestTable(ns);

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("created_fields"))
            .withEntity(table.getEntityReference())
            .withDescription("Created fields test");

    DataContract contract = createEntity(request);

    assertNotNull(contract.getUpdatedAt());
    assertNotNull(contract.getUpdatedBy());
  }

  @Test
  void testGetDataContractByEntityWithoutContract(TestNamespace ns) {
    Table table = createTestTable(ns);

    assertThrows(
        Exception.class,
        () -> SdkClients.adminClient().dataContracts().getByEntityId(table.getId(), "table"),
        "Getting contract for entity without contract should fail");
  }

  @Test
  void testDataContractPagination(TestNamespace ns) {
    ListParams params = new ListParams();
    params.setLimit(2);
    ListResponse<DataContract> page1 = listEntities(params);

    assertNotNull(page1);
    assertNotNull(page1.getData());
    assertNotNull(page1.getPaging());
  }

  // ===================================================================
  // DATA CONTRACT RESULTS TESTS
  // ===================================================================

  @Test
  void testCreateDataContractResult(TestNamespace ns) {
    Table table = createTestTable(ns);

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("result_test"))
            .withEntity(table.getEntityReference())
            .withDescription("Test data contract for results");

    DataContract contract = createEntity(request);

    // Create a contract result
    DataContractResult result =
        new DataContractResult()
            .withDataContractFQN(contract.getFullyQualifiedName())
            .withTimestamp(System.currentTimeMillis())
            .withContractExecutionStatus(ContractExecutionStatus.Running)
            .withResult("Validation in progress...")
            .withExecutionTime(1234L);

    DataContractResult created =
        SdkClients.adminClient().dataContracts().addResult(contract.getId(), result);

    assertNotNull(created);
    assertNotNull(created.getId());
    assertEquals(ContractExecutionStatus.Running, created.getContractExecutionStatus());
    assertEquals("Validation in progress...", created.getResult());
  }

  @Test
  void testGetLatestDataContractResult(TestNamespace ns) {
    Table table = createTestTable(ns);

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("latest_result"))
            .withEntity(table.getEntityReference())
            .withDescription("Test for latest result");

    DataContract contract = createEntity(request);

    // Create first result
    DataContractResult result1 =
        new DataContractResult()
            .withDataContractFQN(contract.getFullyQualifiedName())
            .withTimestamp(System.currentTimeMillis() - 10000)
            .withContractExecutionStatus(ContractExecutionStatus.Failed)
            .withResult("First result - failed")
            .withExecutionTime(500L);

    SdkClients.adminClient().dataContracts().addResult(contract.getId(), result1);

    // Create second result (newer)
    DataContractResult result2 =
        new DataContractResult()
            .withDataContractFQN(contract.getFullyQualifiedName())
            .withTimestamp(System.currentTimeMillis())
            .withContractExecutionStatus(ContractExecutionStatus.Success)
            .withResult("Second result - success")
            .withExecutionTime(600L);

    SdkClients.adminClient().dataContracts().addResult(contract.getId(), result2);

    // Get latest - should be the second result
    DataContractResult latest =
        SdkClients.adminClient().dataContracts().getLatestResult(contract.getId());

    assertNotNull(latest);
    assertEquals(ContractExecutionStatus.Success, latest.getContractExecutionStatus());
    assertEquals("Second result - success", latest.getResult());
  }

  @Test
  void testUpdateDataContractResult(TestNamespace ns) {
    Table table = createTestTable(ns);

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("update_result"))
            .withEntity(table.getEntityReference())
            .withDescription("Test for updating result");

    DataContract contract = createEntity(request);

    // Create initial result
    long timestamp = System.currentTimeMillis();
    DataContractResult result =
        new DataContractResult()
            .withDataContractFQN(contract.getFullyQualifiedName())
            .withTimestamp(timestamp)
            .withContractExecutionStatus(ContractExecutionStatus.Running)
            .withResult("Starting validation")
            .withExecutionTime(0L);

    DataContractResult created =
        SdkClients.adminClient().dataContracts().addResult(contract.getId(), result);

    // Update the result
    created
        .withContractExecutionStatus(ContractExecutionStatus.Success)
        .withResult("Validation completed")
        .withExecutionTime(5000L);

    DataContractResult updated =
        SdkClients.adminClient().dataContracts().addResult(contract.getId(), created);

    assertEquals(ContractExecutionStatus.Success, updated.getContractExecutionStatus());
    assertEquals("Validation completed", updated.getResult());
    assertEquals(5000L, updated.getExecutionTime());
  }

  @Test
  void testDeleteDataContractResult(TestNamespace ns) {
    Table table = createTestTable(ns);

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("delete_result"))
            .withEntity(table.getEntityReference())
            .withDescription("Test for deleting result");

    DataContract contract = createEntity(request);

    long timestamp = System.currentTimeMillis();
    DataContractResult result =
        new DataContractResult()
            .withDataContractFQN(contract.getFullyQualifiedName())
            .withTimestamp(timestamp)
            .withContractExecutionStatus(ContractExecutionStatus.Success)
            .withResult("Test result to delete")
            .withExecutionTime(100L);

    SdkClients.adminClient().dataContracts().addResult(contract.getId(), result);

    // Delete the result
    SdkClients.adminClient().dataContracts().deleteResult(contract.getId(), timestamp);

    // Verify deletion by trying to get contract's latest result
    // Either throws an exception or returns null - deletion is successful
    try {
      DataContractResult latest =
          SdkClients.adminClient().dataContracts().getLatestResult(contract.getId());
      // If it doesn't throw, the result should be from a different timestamp or null
      assertNull(latest, "Latest result should be null after deletion");
    } catch (Exception e) {
      // Expected - no results exist
      assertTrue(true);
    }
  }

  @Test
  void testDataContractResultWithAbortedStatus(TestNamespace ns) {
    Table table = createTestTable(ns);

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("aborted_result"))
            .withEntity(table.getEntityReference())
            .withDescription("Test for aborted result");

    DataContract contract = createEntity(request);

    DataContractResult result =
        new DataContractResult()
            .withDataContractFQN(contract.getFullyQualifiedName())
            .withTimestamp(System.currentTimeMillis())
            .withContractExecutionStatus(ContractExecutionStatus.Aborted)
            .withResult("Validation aborted by user")
            .withExecutionTime(2000L);

    DataContractResult created =
        SdkClients.adminClient().dataContracts().addResult(contract.getId(), result);

    assertEquals(ContractExecutionStatus.Aborted, created.getContractExecutionStatus());
  }

  // ===================================================================
  // SEMANTICS TESTS
  // ===================================================================

  @Test
  void testCreateDataContractWithSemantics(TestNamespace ns) {
    Table table = createTestTable(ns);

    List<SemanticsRule> semanticsRules =
        List.of(
            new SemanticsRule()
                .withName("Description Required")
                .withDescription("Ensures description is provided")
                .withRule("{ \"!!\": { \"var\": \"description\" } }"));

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("semantics_test"))
            .withEntity(table.getEntityReference())
            .withDescription("Data contract with semantics")
            .withSemantics(semanticsRules);

    DataContract contract = createEntity(request);

    assertNotNull(contract.getSemantics());
    assertEquals(1, contract.getSemantics().size());
    assertEquals("Description Required", contract.getSemantics().get(0).getName());
  }

  @Test
  void testPatchDataContractAddSemantics(TestNamespace ns) {
    Table table = createTestTable(ns);

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("patch_semantics"))
            .withEntity(table.getEntityReference())
            .withDescription("Data contract to add semantics");

    DataContract contract = createEntity(request);
    assertNull(contract.getSemantics());

    // Add semantics via patch
    List<SemanticsRule> semanticsRules =
        List.of(
            new SemanticsRule()
                .withName("Owner Required")
                .withDescription("Entity must have an owner")
                .withRule("{ \"!!\": { \"var\": \"owner\" } }"));

    contract.setSemantics(semanticsRules);
    DataContract updated = patchEntity(contract.getId().toString(), contract);

    assertNotNull(updated.getSemantics());
    assertEquals(1, updated.getSemantics().size());
  }

  @Test
  void testDataContractWithMultipleSemanticRules(TestNamespace ns) {
    Table table = createTestTable(ns);

    List<SemanticsRule> semanticsRules =
        List.of(
            new SemanticsRule()
                .withName("Description Required")
                .withDescription("Description must exist")
                .withRule("{ \"!!\": { \"var\": \"description\" } }"),
            new SemanticsRule()
                .withName("Single Owner")
                .withDescription("Only one owner allowed")
                .withRule("{\"==\":[{\"size\":{\"var\":\"owners\"}},1]}"),
            new SemanticsRule()
                .withName("Domain Required")
                .withDescription("Must belong to a domain")
                .withRule("{ \"!!\": { \"var\": \"domain\" } }"));

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("multi_semantics"))
            .withEntity(table.getEntityReference())
            .withDescription("Contract with multiple semantic rules")
            .withSemantics(semanticsRules);

    DataContract contract = createEntity(request);

    assertNotNull(contract.getSemantics());
    assertEquals(3, contract.getSemantics().size());
  }

  // ===================================================================
  // SCHEMA TESTS
  // ===================================================================

  @Test
  void testDataContractWithSchema(TestNamespace ns) {
    Table table = createTestTable(ns);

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
                .withDescription("User name"));

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("schema_test"))
            .withEntity(table.getEntityReference())
            .withDescription("Data contract with schema")
            .withSchema(schemaColumns);

    DataContract contract = createEntity(request);

    assertNotNull(contract.getSchema());
    assertEquals(2, contract.getSchema().size());
  }

  @Test
  void testPatchDataContractSchema(TestNamespace ns) {
    Table table = createTestTable(ns);

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("patch_schema"))
            .withEntity(table.getEntityReference())
            .withDescription("Data contract to update schema");

    DataContract contract = createEntity(request);

    // Add schema via patch - use columns that exist in the table (id, name, email)
    List<Column> schemaColumns =
        List.of(
            new Column()
                .withName("id")
                .withDataType(ColumnDataType.BIGINT)
                .withDescription("Primary key"),
            new Column()
                .withName("name")
                .withDataType(ColumnDataType.VARCHAR)
                .withDescription("Name column"),
            new Column()
                .withName("email")
                .withDataType(ColumnDataType.VARCHAR)
                .withDescription("Email column"));

    contract.setSchema(schemaColumns);
    DataContract updated = patchEntity(contract.getId().toString(), contract);

    assertNotNull(updated.getSchema());
    assertEquals(3, updated.getSchema().size());
  }

  // ===================================================================
  // ENTITY STATUS TESTS
  // ===================================================================

  @Test
  void testDataContractDefaultEntityStatus(TestNamespace ns) {
    Table table = createTestTable(ns);

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("default_status"))
            .withEntity(table.getEntityReference())
            .withDescription("Contract without explicit status");

    DataContract contract = createEntity(request);

    // A new contract starts in Draft until it is reviewed
    assertEquals(EntityStatus.UNPROCESSED, contract.getEntityStatus());
  }

  @Test
  void testDataContractDraftStatus(TestNamespace ns) {
    Table table = createTestTable(ns);

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("draft_status"))
            .withEntity(table.getEntityReference())
            .withEntityStatus(EntityStatus.DRAFT)
            .withDescription("Draft contract");

    DataContract contract = createEntity(request);

    assertEquals(EntityStatus.DRAFT, contract.getEntityStatus());
  }

  @Test
  void testDataContractRejectedStatus(TestNamespace ns) {
    Table table = createTestTable(ns);

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("rejected_status"))
            .withEntity(table.getEntityReference())
            .withEntityStatus(EntityStatus.REJECTED)
            .withDescription("Rejected contract");

    DataContract contract = createEntity(request);

    assertEquals(EntityStatus.REJECTED, contract.getEntityStatus());
  }

  @Test
  void testPatchDataContractStatusTransition(TestNamespace ns) {
    Table table = createTestTable(ns);

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("status_transition"))
            .withEntity(table.getEntityReference())
            .withEntityStatus(EntityStatus.DRAFT)
            .withDescription("Test status transitions");

    DataContract contract = createEntity(request);
    assertEquals(EntityStatus.DRAFT, contract.getEntityStatus());

    // Transition to APPROVED
    contract.setEntityStatus(EntityStatus.APPROVED);
    DataContract approved = patchEntity(contract.getId().toString(), contract);
    assertEquals(EntityStatus.APPROVED, approved.getEntityStatus());

    // Transition back to DRAFT
    approved.setEntityStatus(EntityStatus.DRAFT);
    DataContract draft = patchEntity(approved.getId().toString(), approved);
    assertEquals(EntityStatus.DRAFT, draft.getEntityStatus());
  }

  // ===================================================================
  // REVIEWER TESTS
  // ===================================================================

  @Test
  void testDataContractWithReviewers(TestNamespace ns) {
    Table table = createTestTable(ns);
    org.openmetadata.it.bootstrap.SharedEntities shared =
        org.openmetadata.it.bootstrap.SharedEntities.get();

    // Use shared user as reviewer
    List<EntityReference> reviewers = List.of(shared.USER1_REF);

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("reviewers_test"))
            .withEntity(table.getEntityReference())
            .withDescription("Contract with reviewers")
            .withReviewers(reviewers);

    DataContract contract = createEntity(request);

    assertNotNull(contract.getReviewers());
    assertEquals(1, contract.getReviewers().size());
  }

  @Test
  void testPatchDataContractAddReviewers(TestNamespace ns) {
    Table table = createTestTable(ns);

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("add_reviewers"))
            .withEntity(table.getEntityReference())
            .withDescription("Contract to add reviewers");

    DataContract contract = createEntity(request);

    // Add reviewers via patch (using the admin user as reviewer)
    // Get admin user reference from shared entities
    org.openmetadata.it.bootstrap.SharedEntities shared =
        org.openmetadata.it.bootstrap.SharedEntities.get();
    List<EntityReference> reviewers = List.of(shared.USER1_REF);

    contract.setReviewers(reviewers);
    DataContract updated = patchEntity(contract.getId().toString(), contract);

    assertNotNull(updated.getReviewers());
    assertTrue(updated.getReviewers().size() >= 1);
  }

  // ===================================================================
  // ENTITY TYPE TESTS
  // ===================================================================

  @Test
  void testDataContractEntityType(TestNamespace ns) {
    // Create a table and verify entity type in data contract
    Table table = createTestTable(ns);

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("entity_type"))
            .withEntity(table.getEntityReference())
            .withDescription("Test entity type");

    DataContract contract = createEntity(request);

    assertNotNull(contract.getEntity());
    assertEquals("table", contract.getEntity().getType());
    assertEquals(table.getId(), contract.getEntity().getId());
  }

  // ===================================================================
  // SLA TESTS
  // ===================================================================

  @Test
  void testDataContractWithSLA(TestNamespace ns) {
    Table table = createTestTable(ns);

    ContractSLA sla = new ContractSLA().withAvailabilityTime("09:00 UTC");

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("sla_test"))
            .withEntity(table.getEntityReference())
            .withDescription("Data contract with SLA")
            .withSla(sla);

    DataContract contract = createEntity(request);

    assertNotNull(contract.getSla());
    assertEquals("09:00 UTC", contract.getSla().getAvailabilityTime());
  }

  @Test
  void testPatchDataContractSLA(TestNamespace ns) {
    Table table = createTestTable(ns);

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("patch_sla"))
            .withEntity(table.getEntityReference())
            .withDescription("Contract to update SLA");

    DataContract contract = createEntity(request);

    // Add SLA via patch
    ContractSLA sla = new ContractSLA().withAvailabilityTime("10:00 UTC");

    contract.setSla(sla);
    DataContract updated = patchEntity(contract.getId().toString(), contract);

    assertNotNull(updated.getSla());
  }

  // ===================================================================
  // QUALITY EXPECTATION TESTS
  // ===================================================================

  // Note: Quality expectations in CreateDataContract are EntityReferences to TestCases
  // This is set up via test suite creation, not directly through data contracts
  // The tests below verify the field is present and works as expected

  @Test
  void testDataContractQualityExpectationsField(TestNamespace ns) {
    Table table = createTestTable(ns);

    // Quality expectations are EntityReferences to test cases
    // We just verify the contract can be created without them
    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("quality_field"))
            .withEntity(table.getEntityReference())
            .withDescription("Data contract without quality expectations");

    DataContract contract = createEntity(request);

    // Quality expectations will be null or empty initially
    // They are populated when test cases are associated
    assertNotNull(contract);
  }

  // ===================================================================
  // COMBINED TESTS
  // ===================================================================

  @Test
  void testDataContractWithAllFields(TestNamespace ns) {
    Table table = createTestTable(ns);
    org.openmetadata.it.bootstrap.SharedEntities shared =
        org.openmetadata.it.bootstrap.SharedEntities.get();

    List<SemanticsRule> semanticsRules =
        List.of(
            new SemanticsRule()
                .withName("Description Required")
                .withDescription("Must have description")
                .withRule("{ \"!!\": { \"var\": \"description\" } }"));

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
            .withReviewers(List.of(shared.USER1_REF));

    DataContract contract = createEntity(request);

    assertNotNull(contract);
    assertEquals("Complete Data Contract", contract.getDisplayName());
    assertEquals(EntityStatus.APPROVED, contract.getEntityStatus());
    assertNotNull(contract.getSemantics());
    assertNotNull(contract.getSchema());
    assertNotNull(contract.getSla());
    assertNotNull(contract.getReviewers());
  }

  @Test
  void testDataContractValidation(TestNamespace ns) {
    Table table = createTestTable(ns);

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("validation_test"))
            .withEntity(table.getEntityReference())
            .withDescription("Contract to validate");

    DataContract contract = createEntity(request);

    // Trigger validation
    DataContractResult result = SdkClients.adminClient().dataContracts().validate(contract.getId());

    assertNotNull(result);
    assertNotNull(result.getContractExecutionStatus());
  }

  @Test
  void testValidateLandsOnRequestedContractWithDuplicateActiveContracts(TestNamespace ns) {
    Table table = createTestTable(ns);
    DataContract first =
        createEntity(
            new CreateDataContract()
                .withName(ns.prefix("misroute_first"))
                .withEntity(table.getEntityReference())
                .withDescription("Contract whose semantic rule passes")
                .withSemantics(
                    List.of(
                        new SemanticsRule()
                            .withName("Has a name")
                            .withDescription("The table must have a name")
                            .withRule("{\"!!\":{\"var\":\"name\"}}")
                            .withEnabled(true))));
    deleteEntity(first.getId().toString());
    DataContract second =
        createEntity(
            new CreateDataContract()
                .withName(ns.prefix("misroute_second"))
                .withEntity(table.getEntityReference())
                .withDescription("Contract whose semantic rule fails")
                .withSemantics(
                    List.of(
                        new SemanticsRule()
                            .withName("Has another name")
                            .withDescription("The table must have a different name")
                            .withRule("{\"==\":[{\"var\":\"name\"},\"a_different_table\"]}")
                            .withEnabled(true))));
    // Restore does not rerun the create-time uniqueness check.
    restoreEntity(first.getId().toString());

    DataContractResult firstResult =
        SdkClients.adminClient().dataContracts().validate(first.getId());
    DataContractResult secondResult =
        SdkClients.adminClient().dataContracts().validate(second.getId());

    assertEquals(first.getFullyQualifiedName(), firstResult.getDataContractFQN());
    assertEquals(second.getFullyQualifiedName(), secondResult.getDataContractFQN());
    assertEquals(ContractExecutionStatus.Success, firstResult.getContractExecutionStatus());
    assertEquals(ContractExecutionStatus.Failed, secondResult.getContractExecutionStatus());
    assertEquals(1, firstResult.getSemanticsValidation().getPassed());
    assertEquals(1, secondResult.getSemanticsValidation().getFailed());

    DataContractResult firstLatest =
        SdkClients.adminClient().dataContracts().getLatestResult(first.getId());
    DataContractResult secondLatest =
        SdkClients.adminClient().dataContracts().getLatestResult(second.getId());
    assertNotNull(firstLatest);
    assertNotNull(secondLatest);
    assertEquals(firstResult.getId(), firstLatest.getId());
    assertEquals(secondResult.getId(), secondLatest.getId());
  }

  @Test
  void testDataContractResultSuccessToFailure(TestNamespace ns) {
    Table table = createTestTable(ns);

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("success_failure"))
            .withEntity(table.getEntityReference())
            .withDescription("Test result status changes");

    DataContract contract = createEntity(request);

    // Add success result
    DataContractResult successResult =
        new DataContractResult()
            .withDataContractFQN(contract.getFullyQualifiedName())
            .withTimestamp(System.currentTimeMillis() - 5000)
            .withContractExecutionStatus(ContractExecutionStatus.Success)
            .withResult("All checks passed")
            .withExecutionTime(1000L);

    SdkClients.adminClient().dataContracts().addResult(contract.getId(), successResult);

    // Add failure result (newer)
    DataContractResult failureResult =
        new DataContractResult()
            .withDataContractFQN(contract.getFullyQualifiedName())
            .withTimestamp(System.currentTimeMillis())
            .withContractExecutionStatus(ContractExecutionStatus.Failed)
            .withResult("Row count check failed")
            .withExecutionTime(1500L);

    SdkClients.adminClient().dataContracts().addResult(contract.getId(), failureResult);

    // Latest should be failure
    DataContractResult latest =
        SdkClients.adminClient().dataContracts().getLatestResult(contract.getId());

    assertEquals(ContractExecutionStatus.Failed, latest.getContractExecutionStatus());
  }

  @Test
  void testDataContractDeleteResultsBefore(TestNamespace ns) {
    Table table = createTestTable(ns);

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("delete_before"))
            .withEntity(table.getEntityReference())
            .withDescription("Test delete results before timestamp");

    DataContract contract = createEntity(request);

    long now = System.currentTimeMillis();

    // Add old result
    DataContractResult oldResult =
        new DataContractResult()
            .withDataContractFQN(contract.getFullyQualifiedName())
            .withTimestamp(now - 100000)
            .withContractExecutionStatus(ContractExecutionStatus.Success)
            .withResult("Old result")
            .withExecutionTime(100L);

    SdkClients.adminClient().dataContracts().addResult(contract.getId(), oldResult);

    // Add new result
    DataContractResult newResult =
        new DataContractResult()
            .withDataContractFQN(contract.getFullyQualifiedName())
            .withTimestamp(now)
            .withContractExecutionStatus(ContractExecutionStatus.Success)
            .withResult("New result")
            .withExecutionTime(200L);

    SdkClients.adminClient().dataContracts().addResult(contract.getId(), newResult);

    // Delete results before the new result's timestamp
    SdkClients.adminClient().dataContracts().deleteResultsBefore(contract.getId(), now - 50000);

    // Latest should still be the new result
    DataContractResult latest =
        SdkClients.adminClient().dataContracts().getLatestResult(contract.getId());

    assertEquals("New result", latest.getResult());
  }

  // ===================================================================
  // FLUENT API TESTS
  // ===================================================================

  @Test
  void testFluentCreateDataContract(TestNamespace ns) {
    Table table = createTestTable(ns);

    DataContracts.setDefaultClient(SdkClients.adminClient());

    DataContract contract =
        DataContracts.create()
            .name(ns.prefix("fluent_create"))
            .forEntity(table.getEntityReference())
            .withDescription("Created using fluent API")
            .withStatus(EntityStatus.APPROVED)
            .execute();

    assertNotNull(contract);
    assertNotNull(contract.getId());
    assertEquals(EntityStatus.APPROVED, contract.getEntityStatus());
    assertEquals("Created using fluent API", contract.getDescription());
  }

  @Test
  void testFluentFindAndLoad(TestNamespace ns) {
    Table table = createTestTable(ns);

    DataContracts.setDefaultClient(SdkClients.adminClient());

    // Create contract first
    DataContract created =
        DataContracts.create()
            .name(ns.prefix("fluent_find"))
            .forEntity(table.getEntityReference())
            .withDescription("Test fluent find")
            .execute();

    // Find and load using fluent API
    FluentDataContract loaded = DataContracts.find(created.getId()).includeAll().fetch();

    assertNotNull(loaded);
    assertEquals(created.getId(), loaded.getId());
    assertEquals(created.getFullyQualifiedName(), loaded.getFqn());
  }

  @Test
  void testFluentFindByName(TestNamespace ns) {
    Table table = createTestTable(ns);

    DataContracts.setDefaultClient(SdkClients.adminClient());

    DataContract created =
        DataContracts.create()
            .name(ns.prefix("fluent_find_name"))
            .forEntity(table.getEntityReference())
            .withDescription("Test fluent find by name")
            .execute();

    FluentDataContract loaded = DataContracts.findByName(created.getFullyQualifiedName()).fetch();

    assertNotNull(loaded);
    assertEquals(created.getId(), loaded.getId());
  }

  @Test
  void testFluentAddResult(TestNamespace ns) {
    Table table = createTestTable(ns);

    DataContracts.setDefaultClient(SdkClients.adminClient());

    DataContract contract =
        DataContracts.create()
            .name(ns.prefix("fluent_result"))
            .forEntity(table.getEntityReference())
            .withDescription("Test fluent add result")
            .execute();

    // Add result using fluent API
    DataContractResult result =
        DataContracts.forContract(contract.getId())
            .addResult()
            .success()
            .withMessage("All validations passed")
            .withExecutionTime(1500L)
            .execute();

    assertNotNull(result);
    assertEquals(ContractExecutionStatus.Success, result.getContractExecutionStatus());
    assertEquals("All validations passed", result.getResult());
    assertEquals(1500L, result.getExecutionTime());
  }

  @Test
  void testFluentResultStatuses(TestNamespace ns) {
    Table table = createTestTable(ns);

    DataContracts.setDefaultClient(SdkClients.adminClient());

    DataContract contract =
        DataContracts.create()
            .name(ns.prefix("fluent_statuses"))
            .forEntity(table.getEntityReference())
            .withDescription("Test fluent result statuses")
            .execute();

    // Test running status
    DataContractResult running =
        DataContracts.forContract(contract.getId())
            .addResult()
            .running()
            .withMessage("Validation in progress")
            .execute();
    assertEquals(ContractExecutionStatus.Running, running.getContractExecutionStatus());

    // Test failed status
    DataContractResult failed =
        DataContracts.forContract(contract.getId())
            .addResult()
            .failed()
            .withMessage("Validation failed")
            .execute();
    assertEquals(ContractExecutionStatus.Failed, failed.getContractExecutionStatus());

    // Test aborted status
    DataContractResult aborted =
        DataContracts.forContract(contract.getId())
            .addResult()
            .aborted()
            .withMessage("Validation aborted")
            .execute();
    assertEquals(ContractExecutionStatus.Aborted, aborted.getContractExecutionStatus());
  }

  @Test
  void testFluentValidate(TestNamespace ns) {
    Table table = createTestTable(ns);

    DataContracts.setDefaultClient(SdkClients.adminClient());

    DataContract contract =
        DataContracts.create()
            .name(ns.prefix("fluent_validate"))
            .forEntity(table.getEntityReference())
            .withDescription("Test fluent validate")
            .execute();

    // Validate using fluent API
    DataContractResult result = DataContracts.forContract(contract.getId()).validate();

    assertNotNull(result);
    assertNotNull(result.getContractExecutionStatus());
  }

  @Test
  void testFluentUpdateAndSave(TestNamespace ns) {
    Table table = createTestTable(ns);

    DataContracts.setDefaultClient(SdkClients.adminClient());

    DataContract contract =
        DataContracts.create()
            .name(ns.prefix("fluent_update"))
            .forEntity(table.getEntityReference())
            .withDescription("Initial description")
            .withStatus(EntityStatus.DRAFT)
            .execute();

    // Update using fluent API
    FluentDataContract loaded = DataContracts.find(contract.getId()).fetch();

    loaded.withDescription("Updated description").withStatus(EntityStatus.APPROVED).save();

    // Verify update
    DataContract updated = getEntity(contract.getId().toString());
    assertEquals("Updated description", updated.getDescription());
    assertEquals(EntityStatus.APPROVED, updated.getEntityStatus());
  }

  @Test
  void testFluentDelete(TestNamespace ns) {
    Table table = createTestTable(ns);

    DataContracts.setDefaultClient(SdkClients.adminClient());

    DataContract contract =
        DataContracts.create()
            .name(ns.prefix("fluent_delete"))
            .forEntity(table.getEntityReference())
            .withDescription("To be deleted")
            .execute();

    // Delete using fluent API
    DataContracts.find(contract.getId()).delete().confirm();

    // Verify deletion
    DataContract deleted = getEntityIncludeDeleted(contract.getId().toString());
    assertTrue(deleted.getDeleted());
  }

  @Test
  void testFluentHardDelete(TestNamespace ns) {
    Table table = createTestTable(ns);

    DataContracts.setDefaultClient(SdkClients.adminClient());

    DataContract contract =
        DataContracts.create()
            .name(ns.prefix("fluent_hard_delete"))
            .forEntity(table.getEntityReference())
            .withDescription("To be permanently deleted")
            .execute();

    // Hard delete using fluent API
    DataContracts.find(contract.getId()).delete().permanently().confirm();

    // Verify hard deletion
    assertThrows(
        Exception.class,
        () -> getEntityIncludeDeleted(contract.getId().toString()),
        "Hard deleted contract should not be retrievable");
  }

  @Test
  void testFluentList(TestNamespace ns) {
    Table table1 = createTestTable(ns);
    Table table2 = createTestTable(ns);

    DataContracts.setDefaultClient(SdkClients.adminClient());

    DataContracts.create()
        .name(ns.prefix("fluent_list_1"))
        .forEntity(table1.getEntityReference())
        .withDescription("List test 1")
        .execute();

    DataContracts.create()
        .name(ns.prefix("fluent_list_2"))
        .forEntity(table2.getEntityReference())
        .withDescription("List test 2")
        .execute();

    // List using fluent API
    List<FluentDataContract> contracts = DataContracts.list().limit(10).fetch();

    assertNotNull(contracts);
    assertTrue(contracts.size() >= 2);
  }

  @Test
  void testFluentGetLatestResult(TestNamespace ns) {
    Table table = createTestTable(ns);

    DataContracts.setDefaultClient(SdkClients.adminClient());

    DataContract contract =
        DataContracts.create()
            .name(ns.prefix("fluent_latest"))
            .forEntity(table.getEntityReference())
            .withDescription("Test get latest result")
            .execute();

    // Add results
    DataContracts.forContract(contract.getId())
        .addResult()
        .failed()
        .withMessage("First result - failed")
        .withTimestamp(System.currentTimeMillis() - 10000)
        .execute();

    DataContracts.forContract(contract.getId())
        .addResult()
        .success()
        .withMessage("Second result - success")
        .execute();

    // Get latest using fluent API
    DataContractResult latest = DataContracts.forContract(contract.getId()).getLatestResult();

    assertNotNull(latest);
    assertEquals(ContractExecutionStatus.Success, latest.getContractExecutionStatus());
  }

  @Test
  void testFluentWithSemantics(TestNamespace ns) {
    Table table = createTestTable(ns);

    DataContracts.setDefaultClient(SdkClients.adminClient());

    SemanticsRule rule =
        new SemanticsRule()
            .withName("Description Check")
            .withDescription("Validates description exists")
            .withRule("{ \"!!\": { \"var\": \"description\" } }");

    DataContract contract =
        DataContracts.create()
            .name(ns.prefix("fluent_semantics"))
            .forEntity(table.getEntityReference())
            .withDescription("Test fluent semantics")
            .withSemanticRule(rule)
            .execute();

    assertNotNull(contract.getSemantics());
    assertEquals(1, contract.getSemantics().size());
    assertEquals("Description Check", contract.getSemantics().get(0).getName());
  }

  @Test
  void testFluentWithMultipleSemanticRules(TestNamespace ns) {
    Table table = createTestTable(ns);

    DataContracts.setDefaultClient(SdkClients.adminClient());

    SemanticsRule rule1 =
        new SemanticsRule()
            .withName("Rule 1")
            .withDescription("First rule")
            .withRule("{ \"!!\": { \"var\": \"description\" } }");

    SemanticsRule rule2 =
        new SemanticsRule()
            .withName("Rule 2")
            .withDescription("Second rule")
            .withRule("{ \"!!\": { \"var\": \"owners\" } }");

    DataContract contract =
        DataContracts.create()
            .name(ns.prefix("fluent_multi_semantics"))
            .forEntity(table.getEntityReference())
            .withDescription("Test multiple semantic rules")
            .withSemanticRule(rule1)
            .withSemanticRule(rule2)
            .execute();

    assertNotNull(contract.getSemantics());
    assertEquals(2, contract.getSemantics().size());
  }

  @Test
  void testFluentWithSchema(TestNamespace ns) {
    Table table = createTestTable(ns);

    DataContracts.setDefaultClient(SdkClients.adminClient());

    List<Column> schemaColumns =
        List.of(
            new Column().withName("id").withDataType(ColumnDataType.BIGINT).withDescription("PK"),
            new Column()
                .withName("name")
                .withDataType(ColumnDataType.VARCHAR)
                .withDescription("Name"));

    DataContract contract =
        DataContracts.create()
            .name(ns.prefix("fluent_schema"))
            .forEntity(table.getEntityReference())
            .withDescription("Test fluent schema")
            .withSchema(schemaColumns)
            .execute();

    assertNotNull(contract.getSchema());
    assertEquals(2, contract.getSchema().size());
  }

  @Test
  void testFluentWithSLA(TestNamespace ns) {
    Table table = createTestTable(ns);

    DataContracts.setDefaultClient(SdkClients.adminClient());

    ContractSLA sla = new ContractSLA().withAvailabilityTime("08:00 UTC");

    DataContract contract =
        DataContracts.create()
            .name(ns.prefix("fluent_sla"))
            .forEntity(table.getEntityReference())
            .withDescription("Test fluent SLA")
            .withSla(sla)
            .execute();

    assertNotNull(contract.getSla());
    assertEquals("08:00 UTC", contract.getSla().getAvailabilityTime());
  }

  @Test
  void testFluentWithReviewers(TestNamespace ns) {
    Table table = createTestTable(ns);

    DataContracts.setDefaultClient(SdkClients.adminClient());
    org.openmetadata.it.bootstrap.SharedEntities shared =
        org.openmetadata.it.bootstrap.SharedEntities.get();

    DataContract contract =
        DataContracts.create()
            .name(ns.prefix("fluent_reviewers"))
            .forEntity(table.getEntityReference())
            .withDescription("Test fluent reviewers")
            .withReviewers(List.of(shared.USER1_REF))
            .execute();

    assertNotNull(contract.getReviewers());
    assertEquals(1, contract.getReviewers().size());
  }

  @Test
  void testFluentCreateOrUpdate(TestNamespace ns) {
    Table table = createTestTable(ns);

    DataContracts.setDefaultClient(SdkClients.adminClient());

    String contractName = ns.prefix("fluent_create_or_update");

    // Create
    DataContract created =
        DataContracts.create()
            .name(contractName)
            .forEntity(table.getEntityReference())
            .withDescription("Initial description")
            .createOrUpdate();

    assertNotNull(created);
    assertEquals("Initial description", created.getDescription());

    // Update via createOrUpdate
    DataContract updated =
        DataContracts.create()
            .name(contractName)
            .forEntity(table.getEntityReference())
            .withDescription("Updated description")
            .createOrUpdate();

    assertEquals(created.getId(), updated.getId());
    assertEquals("Updated description", updated.getDescription());
  }

  @Test
  void testFluentFindByEntity(TestNamespace ns) {
    Table table = createTestTable(ns);

    DataContracts.setDefaultClient(SdkClients.adminClient());

    DataContract contract =
        DataContracts.create()
            .name(ns.prefix("fluent_by_entity"))
            .forEntity(table.getEntityReference())
            .withDescription("Test find by entity")
            .execute();

    // Find by entity ID
    FluentDataContract loaded = DataContracts.findByEntity(table.getId(), "table").fetch();

    assertNotNull(loaded);
    assertEquals(contract.getId(), loaded.getId());
  }

  @Test
  void testFluentFromFluentEntity(TestNamespace ns) {
    Table table = createTestTable(ns);

    DataContracts.setDefaultClient(SdkClients.adminClient());

    DataContract contract =
        DataContracts.create()
            .name(ns.prefix("fluent_from_entity"))
            .forEntity(table.getEntityReference())
            .withDescription("Test fluent entity operations")
            .execute();

    // Use fluent entity to add result
    FluentDataContract loaded = DataContracts.find(contract.getId()).fetch();

    DataContractResult result =
        loaded
            .addResult()
            .success()
            .withMessage("Added from fluent entity")
            .withExecutionTime(500L)
            .execute();

    assertNotNull(result);
    assertEquals("Added from fluent entity", result.getResult());

    // Validate from fluent entity
    DataContractResult validated = loaded.validate();
    assertNotNull(validated);

    // Get latest result from fluent entity
    DataContractResult latest = loaded.getLatestResult();
    assertNotNull(latest);
  }

  // ===================================================================
  // ODCS EXPORT/IMPORT TESTS
  // ===================================================================

  @Test
  void testVersionedODCSImportMatrix(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    String property = ns.prefix("versionedCostCenter");
    CustomPropertyTestSupport.registerProperty(client, "dataContract", property, "string");
    try {
      for (String version : ODCSProfiles.supportedVersions()) {
        for (boolean yaml : List.of(false, true)) {
          Table table = createTestTable(ns);
          String ruleName = ns.prefix("versioned_not_null");
          DataContract fixture =
              new DataContract()
                  .withId(UUID.randomUUID())
                  .withName(ns.prefix("versioned_import"))
                  .withEntity(table.getEntityReference())
                  .withEntityStatus(EntityStatus.DRAFT)
                  .withSchema(table.getColumns())
                  .withOwners(List.of(client.users().getByName("admin").getEntityReference()))
                  .withExtension(Map.of(property, "A-42"))
                  .withSla(
                      new ContractSLA()
                          .withRefreshFrequency(
                              new RefreshFrequency()
                                  .withInterval(24)
                                  .withUnit(RefreshFrequency.Unit.HOUR)))
                  .withOdcsQualityRules(
                      List.of(
                          new ODCSQualityRule()
                              .withId("check-id")
                              .withName(ruleName)
                              .withColumn("id")
                              .withType(ODCSQualityRule.Type.LIBRARY)
                              .withMetric(ODCSQualityRule.OdcsQualityMetric.NULL_VALUES)
                              .withMustBe(0.0),
                          new ODCSQualityRule()
                              .withId("table-check-id")
                              .withName(ns.prefix("versioned_row_count"))
                              .withColumn(table.getName())
                              .withType(ODCSQualityRule.Type.LIBRARY)
                              .withMetric(ODCSQualityRule.OdcsQualityMetric.ROW_COUNT)
                              .withMustBeGreaterOrEqualTo(1.0)));
          ObjectNode source =
              (ObjectNode)
                  new ODCSExportService(contract -> List.of())
                      .export(fixture, version, ODCSExportContext.EMPTY)
                      .requireValid();
          if (version.equals("v2.2.1"))
            ((ObjectNode) source.at("/dataset/0"))
                .putArray("description")
                .add("First paragraph")
                .add("Second paragraph");
          source
              .withArray("customProperties")
              .addObject()
              .put("property", "externalMetadata")
              .putObject("value")
              .put("retained", true);
          String content = new YAMLMapper().writeValueAsString(source);
          JsonNode parsed =
              client
                  .getHttpClient()
                  .execute(
                      HttpMethod.POST,
                      "/v1/dataContracts/odcs/parse/yaml",
                      content,
                      JsonNode.class,
                      RequestOptions.builder().header("Content-Type", "application/yaml").build());
          assertEquals(table.getName(), parsed.path("schemaObjects").get(0).asText());
          ContractValidation preview =
              client.dataContracts().validateODCSYaml(content, table.getId(), "table");
          assertTrue(
              preview.getValid(), () -> preview.getOdcsImportReport().getIssues().toString());
          assertEquals(version, preview.getOdcsImportReport().getOdcsVersion());
          assertEquals(
              ODCSQualityRuleOutcome.Outcome.TEST_CASE,
              preview.getOdcsImportReport().getQualityRules().getFirst().getOutcome());
          assertThrows(
              OpenMetadataException.class,
              () -> client.dataContracts().getByEntityId(table.getId(), "table"));
          String testName =
              preview.getOdcsImportReport().getQualityRules().getFirst().getTestCaseName();
          assertThrows(
              OpenMetadataException.class,
              () -> client.testCases().getByName(table.getFullyQualifiedName() + "." + testName));
          RequestOptions options =
              RequestOptions.builder()
                  .queryParam("entityId", table.getId().toString())
                  .queryParam("entityType", "table")
                  .queryParam("createTestCases", "true")
                  .header("Content-Type", yaml ? "application/yaml" : "application/json")
                  .build();
          String route = "/v1/dataContracts/odcs" + (yaml ? "/yaml" : "");
          DataContract imported =
              client
                  .getHttpClient()
                  .execute(
                      HttpMethod.POST, route, yaml ? content : source, DataContract.class, options);
          assertEquals(EntityStatus.DRAFT, imported.getEntityStatus());
          assertEquals(table.getColumns().size(), imported.getSchema().size());
          assertEquals("admin", imported.getOwners().getFirst().getName());
          assertEquals(24, imported.getSla().getRefreshFrequency().getInterval());
          assertEquals("A-42", ((Map<?, ?>) imported.getExtension()).get(property));
          assertEquals(
              List.of("check-id", "table-check-id"),
              imported.getOdcsQualityRules().stream()
                  .map(ODCSQualityRule::getId)
                  .sorted()
                  .toList());
          assertEquals(2, imported.getQualityExpectations().size());
          assertEquals(version, imported.getOdcsPreservedFields().path("sourceVersion").asText());
          for (String mode : List.of("merge", "replace")) {
            RequestOptions upsert =
                RequestOptions.builder()
                    .queryParam("entityId", table.getId().toString())
                    .queryParam("entityType", "table")
                    .queryParam("createTestCases", "true")
                    .queryParam("mode", mode)
                    .header("Content-Type", yaml ? "application/yaml" : "application/json")
                    .build();
            DataContract updated =
                client
                    .getHttpClient()
                    .execute(
                        HttpMethod.PUT, route, yaml ? content : source, DataContract.class, upsert);
            assertEquals(imported.getId(), updated.getId());
            assertEquals(
                imported.getQualityExpectations().stream()
                    .map(EntityReference::getId)
                    .sorted()
                    .toList(),
                updated.getQualityExpectations().stream()
                    .map(EntityReference::getId)
                    .sorted()
                    .toList());
          }
          for (String targetVersion : ODCSProfiles.supportedVersions()) {
            JsonNode exported =
                new YAMLMapper()
                    .readTree(
                        client
                            .getHttpClient()
                            .executeForString(
                                HttpMethod.GET,
                                "/v1/dataContracts/"
                                    + imported.getId()
                                    + "/odcs/yaml?odcsVersion="
                                    + targetVersion,
                                null));
            assertEquals(List.of(), ODCSProfiles.validate(targetVersion, exported));
            assertTrue(exported.path("customProperties").toString().contains("externalMetadata"));
            if (version.equals("v2.2.1")) {
              if (targetVersion.equals("v2.2.1"))
                assertEquals(
                    source.at("/dataset/0/description"), exported.at("/dataset/0/description"));
              else
                assertEquals(
                    "First paragraph\nSecond paragraph",
                    exported
                        .at(
                            targetVersion.startsWith("v2")
                                ? "/dataset/0/description"
                                : "/schema/0/description")
                        .asText());
            }
          }
          client
              .dataContracts()
              .patch(
                  imported.getId(),
                  source
                      .arrayNode()
                      .add(
                          source
                              .objectNode()
                              .put("op", "replace")
                              .put("path", "/extension/" + property)
                              .put("value", "B-43")));
          JsonNode edited =
              new YAMLMapper()
                  .readTree(
                      client
                          .getHttpClient()
                          .executeForString(
                              HttpMethod.GET,
                              "/v1/dataContracts/"
                                  + imported.getId()
                                  + "/odcs/yaml?odcsVersion="
                                  + version,
                              null));
          assertTrue(edited.path("customProperties").toString().contains("B-43"));
          assertFalse(edited.path("customProperties").toString().contains("A-42"));
          client
              .dataContracts()
              .patch(
                  imported.getId(),
                  source
                      .arrayNode()
                      .add(
                          source
                              .objectNode()
                              .put("op", "remove")
                              .put("path", "/extension/" + property)));
          JsonNode deleted =
              new YAMLMapper()
                  .readTree(
                      client
                          .getHttpClient()
                          .executeForString(
                              HttpMethod.GET,
                              "/v1/dataContracts/"
                                  + imported.getId()
                                  + "/odcs/yaml?odcsVersion="
                                  + version,
                              null));
          assertFalse(deleted.path("customProperties").toString().contains(property));
          assertTrue(deleted.path("customProperties").toString().contains("externalMetadata"));
        }
      }
    } finally {
      CustomPropertyTestSupport.removeProperty(client, "dataContract", property);
    }
  }

  @Test
  void testVersionedODCSInvalidDocumentsHaveNoSideEffects(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    for (String version : ODCSProfiles.supportedVersions()) {
      Table table = createTestTable(ns);
      DataContract fixture =
          new DataContract()
              .withId(UUID.randomUUID())
              .withName(ns.prefix("invalid_profile"))
              .withEntity(table.getEntityReference())
              .withSchema(table.getColumns())
              .withOdcsQualityRules(
                  List.of(
                      new ODCSQualityRule()
                          .withName("must_not_exist")
                          .withType(ODCSQualityRule.Type.LIBRARY)
                          .withMetric(ODCSQualityRule.OdcsQualityMetric.ROW_COUNT)
                          .withMustBeGreaterThan(0.0)));
      ObjectNode invalid =
          (ObjectNode)
              new ODCSExportService(contract -> List.of())
                  .export(fixture, version, ODCSExportContext.EMPTY)
                  .requireValid();
      invalid.remove("version");
      String content = new YAMLMapper().writeValueAsString(invalid);
      ContractValidation preview =
          client.dataContracts().validateODCSYaml(content, table.getId(), "table");
      assertFalse(preview.getValid());
      assertFalse(preview.getOdcsImportReport().getCanImport());
      assertEquals(version, preview.getOdcsImportReport().getOdcsVersion());
      assertTrue(
          preview.getOdcsImportReport().getIssues().stream()
              .anyMatch(issue -> issue.getMessage().contains("version")));
      for (boolean yaml : List.of(false, true)) {
        for (HttpMethod method : List.of(HttpMethod.POST, HttpMethod.PUT)) {
          OpenMetadataException error =
              assertThrows(
                  OpenMetadataException.class,
                  () ->
                      client
                          .getHttpClient()
                          .execute(
                              method,
                              "/v1/dataContracts/odcs" + (yaml ? "/yaml" : ""),
                              yaml ? content : invalid,
                              DataContract.class,
                              RequestOptions.builder()
                                  .queryParam("entityId", table.getId().toString())
                                  .queryParam("entityType", "table")
                                  .queryParam("createTestCases", "true")
                                  .header(
                                      "Content-Type",
                                      yaml ? "application/yaml" : "application/json")
                                  .build()));
          assertEquals(400, error.getStatusCode());
        }
      }
      assertThrows(
          OpenMetadataException.class,
          () -> client.dataContracts().getByEntityId(table.getId(), "table"));
      assertThrows(
          OpenMetadataException.class,
          () ->
              client.testCases().getByName(table.getFullyQualifiedName() + ".odcs_must_not_exist"));
    }
  }

  @Test
  void testSchemaLessODCSInvalidQualityHasNoSideEffects(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    for (String version : List.of("v3.1.0", "v3.0.2", "v3.0.1", "v3.0.0")) {
      Table table = createTestTable(ns);
      DataContract fixture =
          new DataContract()
              .withId(UUID.randomUUID())
              .withName(ns.prefix("invalid_profile"))
              .withEntity(table.getEntityReference())
              .withSchema(table.getColumns())
              .withOdcsQualityRules(
                  List.of(
                      new ODCSQualityRule()
                          .withName("must_not_exist")
                          .withType(ODCSQualityRule.Type.LIBRARY)
                          .withMetric(ODCSQualityRule.OdcsQualityMetric.ROW_COUNT)
                          .withMustBeGreaterThan(0.0)));
      ObjectNode invalid =
          (ObjectNode)
              new ODCSExportService(contract -> List.of())
                  .export(fixture, version, ODCSExportContext.EMPTY)
                  .requireValid();
      invalid.remove("schema");
      invalid
          .withArray("quality")
          .addObject()
          .put("name", "must_not_exist")
          .put("type", "library")
          .put("metric", "nullValues")
          .put("column", "id")
          .put("mustBe", 0)
          .put("unexpectedField", "invalid");
      String content = new YAMLMapper().writeValueAsString(invalid);
      ContractValidation preview =
          client.dataContracts().validateODCSYaml(content, table.getId(), "table");
      assertFalse(preview.getValid());
      assertFalse(preview.getOdcsImportReport().getCanImport());
      assertEquals(version, preview.getOdcsImportReport().getOdcsVersion());
      assertTrue(
          preview.getOdcsImportReport().getIssues().stream()
              .anyMatch(issue -> issue.getMessage().contains("malformed")));
      OpenMetadataException parseError =
          assertThrows(
              OpenMetadataException.class,
              () ->
                  client
                      .getHttpClient()
                      .execute(
                          HttpMethod.POST,
                          "/v1/dataContracts/odcs/parse/yaml",
                          content,
                          JsonNode.class,
                          RequestOptions.builder()
                              .header("Content-Type", "application/yaml")
                              .build()));
      assertEquals(400, parseError.getStatusCode());
      for (boolean yaml : List.of(false, true)) {
        for (HttpMethod method : List.of(HttpMethod.POST, HttpMethod.PUT)) {
          OpenMetadataException error =
              assertThrows(
                  OpenMetadataException.class,
                  () ->
                      client
                          .getHttpClient()
                          .execute(
                              method,
                              "/v1/dataContracts/odcs" + (yaml ? "/yaml" : ""),
                              yaml ? content : invalid,
                              DataContract.class,
                              RequestOptions.builder()
                                  .queryParam("entityId", table.getId().toString())
                                  .queryParam("entityType", "table")
                                  .queryParam("createTestCases", "true")
                                  .header(
                                      "Content-Type",
                                      yaml ? "application/yaml" : "application/json")
                                  .build()));
          assertEquals(400, error.getStatusCode());
        }
      }
      assertEquals(
          404,
          assertThrows(
                  OpenMetadataException.class,
                  () -> client.dataContracts().getByEntityId(table.getId(), "table"))
              .getStatusCode());
      assertEquals(
          404,
          assertThrows(
                  OpenMetadataException.class,
                  () ->
                      client
                          .testCases()
                          .getByName(table.getFullyQualifiedName() + ".id.odcs_must_not_exist"))
              .getStatusCode());
    }
  }

  @Test
  void testExportDataContractToODCS(TestNamespace ns) {
    Table table = createTestTable(ns);

    List<Column> schema =
        List.of(
            new Column()
                .withName("id")
                .withDataType(ColumnDataType.BIGINT)
                .withDescription("ID column"),
            new Column()
                .withName("name")
                .withDataType(ColumnDataType.VARCHAR)
                .withDataLength(255)
                .withDescription("Name column"));

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("odcs_export"))
            .withEntity(table.getEntityReference())
            .withDescription("Test contract for ODCS export")
            .withSchema(schema);

    DataContract contract = createEntity(request);

    ODCSDataContract odcs = SdkClients.adminClient().dataContracts().exportToODCS(contract.getId());

    assertNotNull(odcs);
    assertEquals(ODCSDataContract.OdcsApiVersion.V_3_1_0, odcs.getApiVersion());
    assertEquals(ODCSDataContract.OdcsKind.DATA_CONTRACT, odcs.getKind());
    assertEquals(contract.getName(), odcs.getName());
    assertNotNull(odcs.getStatus());
    assertNotNull(odcs.getDescription());
    assertEquals("Test contract for ODCS export", odcs.getDescription().getPurpose());

    // ODCS v3.1.0: Schema is wrapped in object (table)
    assertNotNull(odcs.getSchema());
    assertEquals(1, odcs.getSchema().size());
    ODCSSchemaElement tableObject = odcs.getSchema().get(0);
    assertEquals(ODCSSchemaElement.LogicalType.OBJECT, tableObject.getLogicalType());
    assertEquals("table", tableObject.getPhysicalType());
    assertNotNull(tableObject.getProperties());
    assertEquals(2, tableObject.getProperties().size());
    assertEquals("id", tableObject.getProperties().get(0).getName());
    assertEquals("name", tableObject.getProperties().get(1).getName());
  }

  @Test
  void testExportDataContractToODCSYaml(TestNamespace ns) {
    Table table = createTestTable(ns);

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("odcs_yaml_export"))
            .withEntity(table.getEntityReference())
            .withDescription("Test contract for ODCS YAML export");

    DataContract contract = createEntity(request);

    String yamlContent =
        SdkClients.adminClient().dataContracts().exportToODCSYaml(contract.getId());

    assertNotNull(yamlContent);
    assertTrue(yamlContent.contains("apiVersion:"));
    assertTrue(yamlContent.contains("v3.1.0"));
    assertTrue(yamlContent.contains("kind:"));
    assertTrue(yamlContent.contains("DataContract"));
    assertTrue(yamlContent.contains("name:"));
    assertTrue(yamlContent.contains(contract.getName()));
  }

  @Test
  void testODCSExportScalarColumnWithChildren(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTestTable(ns);
    Column scalar =
        new Column()
            .withName("name")
            .withDataType(ColumnDataType.VARCHAR)
            .withDataLength(255)
            .withChildren(List.of(new Column().withName("child").withDataType(ColumnDataType.INT)));
    DataContract contract =
        createEntity(
            new CreateDataContract()
                .withName(ns.prefix("odcs_scalar_children"))
                .withEntity(table.getEntityReference())
                .withSchema(List.of(scalar)));
    YAMLMapper mapper = new YAMLMapper();
    for (String version : List.of("v3.1.0", "v3.0.2", "v3.0.1", "v3.0.0")) {
      for (String route :
          List.of(
              "/v1/dataContracts/" + contract.getId() + "/odcs",
              "/v1/dataContracts/" + contract.getId() + "/odcs/yaml",
              "/v1/dataContracts/name/" + contract.getFullyQualifiedName() + "/odcs",
              "/v1/dataContracts/name/" + contract.getFullyQualifiedName() + "/odcs/yaml")) {
        JsonNode document =
            mapper.readTree(
                client
                    .getHttpClient()
                    .executeForString(HttpMethod.GET, route + "?odcsVersion=" + version, null));
        assertEquals(List.of(), ODCSProfiles.validate(version, document));
        JsonNode property = document.at("/schema/0/properties/0");
        assertEquals("name", property.path("name").asText());
        assertEquals("string", property.path("logicalType").asText());
        assertEquals("VARCHAR", property.path("physicalType").asText());
        assertFalse(property.has("properties"));
      }
    }
    DataContract stored = client.dataContracts().get(contract.getId().toString(), "schema");
    assertEquals(ColumnDataType.VARCHAR, stored.getSchema().getFirst().getDataType());
    assertEquals("child", stored.getSchema().getFirst().getChildren().getFirst().getName());
  }

  @Test
  void testLegacyODCSChildBeforeParentArraysRetainNativeTypes(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    DataContract fixture = nestedArrayODCSFixture(ns);
    YAMLMapper mapper = new YAMLMapper();
    for (String version : List.of("v2.2.2", "v2.2.1")) {
      for (boolean yaml : List.of(false, true)) {
        ObjectNode source =
            (ObjectNode)
                new ODCSExportService(ignored -> List.of())
                    .export(fixture, version, ODCSExportContext.EMPTY)
                    .requireValid();
        ArrayNode columns = (ArrayNode) source.at("/dataset/0/columns");
        for (JsonNode column : columns) {
          if (column.path("logicalType").asText().equals("array")) {
            ((ObjectNode) column)
                .withObject("/items")
                .withArray("customProperties")
                .addObject()
                .put("property", "itemMarker")
                .put("value", column.path("column").asText());
          }
        }
        ArrayNode reversed = mapper.createArrayNode();
        for (int index = columns.size() - 1; index >= 0; index--) reversed.add(columns.get(index));
        ((ObjectNode) source.at("/dataset/0")).set("columns", reversed);
        RequestOptions options =
            RequestOptions.builder()
                .queryParam("entityId", fixture.getEntity().getId().toString())
                .queryParam("entityType", "table")
                .queryParam("createTestCases", "false")
                .queryParam("mode", "replace")
                .header("Content-Type", yaml ? "application/yaml" : "application/json")
                .build();
        DataContract imported =
            client
                .getHttpClient()
                .execute(
                    HttpMethod.PUT,
                    "/v1/dataContracts/odcs" + (yaml ? "/yaml" : ""),
                    yaml ? mapper.writeValueAsString(source) : source,
                    DataContract.class,
                    options);
        assertNativeNestedArraySchema(imported);
        assertNativeNestedArraySchema(
            client.dataContracts().get(imported.getId().toString(), "schema"));
        for (String target : ODCSProfiles.supportedVersions()) {
          JsonNode exported =
              mapper.readTree(
                  client
                      .getHttpClient()
                      .executeForString(
                          HttpMethod.GET,
                          "/v1/dataContracts/"
                              + imported.getId()
                              + "/odcs/yaml?odcsVersion="
                              + target,
                          null));
          assertEquals(List.of(), ODCSProfiles.validate(target, exported));
          assertTrue(exported.toString().contains("itemMarker"));
        }
      }
    }
  }

  private DataContract nestedArrayODCSFixture(TestNamespace ns) {
    Column leaf =
        new Column().withName("sku.code").withDataType(ColumnDataType.VARCHAR).withDataLength(30);
    Column nested =
        new Column()
            .withName("nested")
            .withDataType(ColumnDataType.ARRAY)
            .withArrayDataType(ColumnDataType.STRUCT)
            .withChildren(List.of(leaf));
    Column outer =
        new Column()
            .withName("items")
            .withDataType(ColumnDataType.ARRAY)
            .withArrayDataType(ColumnDataType.STRUCT)
            .withChildren(List.of(nested));
    Table table = createTestTable(ns, List.of(outer));
    return new DataContract()
        .withId(UUID.randomUUID())
        .withName(ns.prefix("legacy_nested_arrays"))
        .withEntity(table.getEntityReference())
        .withSchema(table.getColumns());
  }

  private static void assertNativeNestedArraySchema(DataContract contract) {
    Column outer = contract.getSchema().getFirst();
    Column nested = outer.getChildren().getFirst();
    assertEquals("items", outer.getName());
    assertEquals(ColumnDataType.ARRAY, outer.getDataType());
    assertEquals(ColumnDataType.STRUCT, outer.getArrayDataType());
    assertEquals("nested", nested.getName());
    assertEquals(ColumnDataType.ARRAY, nested.getDataType());
    assertEquals(ColumnDataType.STRUCT, nested.getArrayDataType());
    assertEquals("sku.code", nested.getChildren().getFirst().getName());
    assertEquals(ColumnDataType.VARCHAR, nested.getChildren().getFirst().getDataType());
  }

  @Test
  void testImportDataContractFromODCS(TestNamespace ns) {
    Table table = createTestTable(ns);

    ODCSDataContract odcs = new ODCSDataContract();
    odcs.setApiVersion(ODCSDataContract.OdcsApiVersion.V_3_0_2);
    odcs.setKind(ODCSDataContract.OdcsKind.DATA_CONTRACT);
    odcs.setId(UUID.randomUUID().toString());
    odcs.setName(ns.prefix("odcs_import_test"));
    odcs.setVersion("1.0.0");
    odcs.setStatus(ODCSDataContract.OdcsStatus.ACTIVE);

    ODCSDescription desc = new ODCSDescription();
    desc.setPurpose("Imported from ODCS");
    odcs.setDescription(desc);

    // ODCS v3.1.0: Schema is wrapped in object (table)
    ODCSSchemaElement tableObject = new ODCSSchemaElement();
    tableObject.setName(table.getName());
    tableObject.setLogicalType(ODCSSchemaElement.LogicalType.OBJECT);

    List<ODCSSchemaElement> properties = new java.util.ArrayList<>();
    ODCSSchemaElement col1 = new ODCSSchemaElement();
    col1.setName("id");
    col1.setLogicalType(ODCSSchemaElement.LogicalType.INTEGER);
    col1.setPrimaryKey(true);
    properties.add(col1);

    ODCSSchemaElement col2 = new ODCSSchemaElement();
    col2.setName("email");
    col2.setLogicalType(ODCSSchemaElement.LogicalType.STRING);
    properties.add(col2);

    tableObject.setProperties(properties);
    odcs.setSchema(List.of(tableObject));

    DataContract imported =
        SdkClients.adminClient().dataContracts().importFromODCS(odcs, table.getId(), "table");

    assertNotNull(imported);
    assertNotNull(imported.getId());
    assertEquals(odcs.getName(), imported.getName());
    assertEquals(EntityStatus.APPROVED, imported.getEntityStatus());
    assertNotNull(imported.getDescription());
    assertTrue(imported.getDescription().contains("Imported from ODCS"));

    assertNotNull(imported.getSchema());
    assertEquals(2, imported.getSchema().size());
    assertEquals("id", imported.getSchema().get(0).getName());
    assertEquals(ColumnDataType.INT, imported.getSchema().get(0).getDataType());
    assertEquals("email", imported.getSchema().get(1).getName());
  }

  @Test
  void testImportDataContractFromODCSYaml(TestNamespace ns) {
    Table table = createTestTable(ns);

    String contractName = ns.prefix("yaml_import_test");

    String yamlContent =
        "apiVersion: v3.0.2\n"
            + "kind: DataContract\n"
            + "id: "
            + UUID.randomUUID()
            + "\n"
            + "name: "
            + contractName
            + "\n"
            + "version: \"1.0.0\"\n"
            + "status: draft\n"
            + "description:\n"
            + "  purpose: Imported from YAML\n"
            + "schema:\n"
            + "  - name: id\n"
            + "    logicalType: integer\n"
            + "    primaryKey: true\n"
            + "  - name: name\n"
            + "    logicalType: string\n";

    DataContract imported =
        SdkClients.adminClient()
            .dataContracts()
            .importFromODCSYaml(yamlContent, table.getId(), "table");

    assertNotNull(imported);
    assertEquals(contractName, imported.getName());
    assertEquals(EntityStatus.DRAFT, imported.getEntityStatus());
    assertNotNull(imported.getSchema());
    assertEquals(2, imported.getSchema().size());
    assertEquals("id", imported.getSchema().get(0).getName());
    assertEquals("name", imported.getSchema().get(1).getName());
  }

  @Test
  void testODCSRoundTrip(TestNamespace ns) {
    Table table = createTestTable(ns);

    List<Column> schema =
        List.of(
            new Column()
                .withName("id")
                .withDataType(ColumnDataType.BIGINT)
                .withDescription("Primary key"),
            new Column()
                .withName("name")
                .withDataType(ColumnDataType.VARCHAR)
                .withDataLength(255)
                .withDescription("Name field"),
            new Column()
                .withName("email")
                .withDataType(ColumnDataType.VARCHAR)
                .withDataLength(255)
                .withDescription("Email field"));

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("round_trip"))
            .withEntity(table.getEntityReference())
            .withDescription("Round trip test contract")
            .withSchema(schema)
            .withEntityStatus(EntityStatus.APPROVED);

    DataContract original = createEntity(request);

    ODCSDataContract odcs = SdkClients.adminClient().dataContracts().exportToODCS(original.getId());

    assertNotNull(odcs);
    assertEquals(original.getName(), odcs.getName());
    assertEquals(ODCSDataContract.OdcsStatus.ACTIVE, odcs.getStatus());

    // ODCS v3.1.0: Schema is wrapped in object (table)
    assertEquals(1, odcs.getSchema().size());
    ODCSSchemaElement tableObject = odcs.getSchema().get(0);
    assertEquals(ODCSSchemaElement.LogicalType.OBJECT, tableObject.getLogicalType());
    assertNotNull(tableObject.getProperties());
    assertEquals(3, tableObject.getProperties().size());

    assertEquals(
        ODCSSchemaElement.LogicalType.INTEGER, tableObject.getProperties().get(0).getLogicalType());
    assertEquals(
        ODCSSchemaElement.LogicalType.STRING, tableObject.getProperties().get(1).getLogicalType());
    assertEquals(
        ODCSSchemaElement.LogicalType.STRING, tableObject.getProperties().get(2).getLogicalType());

    Table newTable = createTestTable(ns);
    odcs.setId(UUID.randomUUID().toString());
    odcs.setName(ns.prefix("reimported_" + UUID.randomUUID().toString().substring(0, 8)));

    DataContract reimported =
        SdkClients.adminClient().dataContracts().importFromODCS(odcs, newTable.getId(), "table");

    assertNotNull(reimported);
    assertEquals(original.getEntityStatus(), reimported.getEntityStatus());
    assertEquals(original.getSchema().size(), reimported.getSchema().size());
    assertEquals(original.getSchema().get(0).getName(), reimported.getSchema().get(0).getName());
  }

  @Test
  void testODCSSpecCompliantV310DocumentRoundTrips(TestNamespace ns) throws Exception {
    Table table = createTestTable(ns);

    // Every shape the published ODCS v3.1.0 schema mandates: team as an object with members,
    // customProperties as {property, value} arrays, a numeric SLA value and quality rules.
    String yamlContent =
        "apiVersion: v3.1.0\n"
            + "kind: DataContract\n"
            + "id: "
            + UUID.randomUUID()
            + "\n"
            + "name: "
            + ns.prefix("v310_round_trip")
            + "\n"
            + "version: \"1.0.0\"\n"
            + "status: active\n"
            + "description:\n"
            + "  purpose: Spec-compliant ODCS v3.1.0 document\n"
            + "team:\n"
            + "  members:\n"
            + "    - username: admin\n"
            + "      role: owner\n"
            + "schema:\n"
            + "  - name: "
            + table.getName()
            + "\n"
            + "    logicalType: object\n"
            + "    properties:\n"
            + "      - name: id\n"
            + "        logicalType: integer\n"
            + "      - name: email\n"
            + "        logicalType: string\n"
            + "quality:\n"
            + "  - id: row_count\n"
            + "    type: library\n"
            + "    metric: rowCount\n"
            + "    mustBeGreaterThan: 0\n"
            + "    customProperties:\n"
            + "      - property: engine\n"
            + "        value: soda\n"
            + "slaProperties:\n"
            + "  - property: latency\n"
            + "    value: 1\n"
            + "    unit: h\n"
            + "servers:\n"
            + "  - server: prod\n"
            + "    type: snowflake\n"
            + "    account: sample-account\n"
            + "    database: ecommerce\n"
            + "    schema: shopify\n"
            + "    customProperties:\n"
            + "      - property: account\n"
            + "        value: svc-account\n";

    DataContract imported =
        SdkClients.adminClient()
            .dataContracts()
            .importFromODCSYaml(yamlContent, table.getId(), "table", false);

    assertNotNull(imported);
    assertEquals(EntityStatus.APPROVED, imported.getEntityStatus());
    assertEquals(2, imported.getSchema().size());
    assertEquals(1, imported.getSla().getMaxLatency().getValue());
    assertTrue(
        imported.getOdcsQualityRules().stream()
            .anyMatch(
                rule ->
                    rule.getCustomProperties() != null
                        && rule.getCustomProperties().stream()
                            .anyMatch(property -> "engine".equals(property.getProperty()))));

    String exported = SdkClients.adminClient().dataContracts().exportToODCSYaml(imported.getId());

    assertTrue(exported.contains("team:"), exported);
    assertTrue(exported.contains("members:"), exported);
    assertTrue(
        java.util.regex.Pattern.compile("contractCreatedTs: \"?\\d{4}-\\d{2}-\\d{2}T[0-9:.]+Z\"?")
            .matcher(exported)
            .find(),
        exported);
    assertTrue(exported.contains("value: 1"), exported);
    assertFalse(exported.contains("value: '1'"), exported);
    assertTrue(exported.contains("quality:"), exported);
    assertEquals(
        "engine",
        new YAMLMapper()
            .readTree(exported)
            .at("/schema/0/quality/0/customProperties/0/property")
            .asText());
    assertFalse(exported.contains("[]"), exported);
  }

  @Test
  void testMinuteRefreshFrequencyCreateReadAndPatch(TestNamespace ns) {
    Table table = createTestTable(ns);
    OpenMetadataClient client = SdkClients.adminClient();
    DataContract contract =
        createEntity(
            new CreateDataContract()
                .withName(ns.prefix("minute_refresh"))
                .withEntity(table.getEntityReference())
                .withSla(new ContractSLA().withRefreshFrequency(minuteFrequency(15))));

    String contractId = contract.getId().toString();
    ContractSLA initialSla = client.dataContracts().get(contractId, "sla").getSla();
    assertEquals(minuteFrequency(15), initialSla.getRefreshFrequency());
    assertNull(initialSla.getColumnName());

    JsonNode patch =
        JsonUtils.readTree(
            Json.createPatchBuilder()
                .replace("/sla/refreshFrequency/interval", 0)
                .add("/sla/columnName", "id")
                .build()
                .toJsonArray()
                .toString());
    client.dataContracts().patch(contract.getId(), patch);
    ContractSLA edit = client.dataContracts().get(contractId, "sla").getSla();
    assertEquals(minuteFrequency(0), edit.getRefreshFrequency());
    assertEquals("id", edit.getColumnName());
  }

  @ParameterizedTest
  @ValueSource(strings = {"0.25", "15.5", "15.000000000000000001", "2147483648", "null"})
  void testInvalidRefreshIntervalIsRejectedByNativeRequests(String interval, TestNamespace ns) {
    Table table = createTestTable(ns);
    OpenMetadataClient client = SdkClients.adminClient();
    String name = ns.prefix("invalid_refresh");
    List<String> units = "null".equals(interval) ? List.of("minute") : List.of("minute", "hour");
    for (String unit : units) {
      String request =
          """
          {
            "name": "%s",
            "entity": {"id": "%s", "type": "table"},
            "sla": {"refreshFrequency": {"unit": "%s", "interval": %s}}
          }
          """
              .formatted(name, table.getId(), unit, interval);
      assertInvalidRefreshRequest(
          client, HttpMethod.POST, "/v1/dataContracts", request, "application/json");
      String yaml =
          """
          name: %s
          entity: {id: %s, type: table}
          sla:
            refreshFrequency:
              interval: %s
              unit: %s
          """
              .formatted(name, table.getId(), interval, unit);
      assertInvalidRefreshRequest(
          client, HttpMethod.PUT, "/v1/dataContracts", yaml, "application/yaml");
    }

    DataContract contract =
        createEntity(
            new CreateDataContract()
                .withName(name)
                .withEntity(table.getEntityReference())
                .withSla(new ContractSLA().withRefreshFrequency(minuteFrequency(15))));
    String path = "/v1/dataContracts/" + contract.getId();
    String minutePatch =
        """
        [{"op": "replace", "path": "/sla/refreshFrequency/interval", "value": %s}]
        """
            .formatted(interval);
    assertInvalidRefreshRequest(
        client, HttpMethod.PATCH, path, minutePatch, "application/json-patch+json");
    if (!"null".equals(interval)) {
      String hourPatch =
          """
          [
            {"op": "replace", "path": "/sla/refreshFrequency/unit", "value": "hour"},
            {"op": "replace", "path": "/sla/refreshFrequency/interval", "value": %s}
          ]
          """
              .formatted(interval);
      assertInvalidRefreshRequest(
          client, HttpMethod.PATCH, path, hourPatch, "application/json-patch+json");
    }

    assertEquals(
        minuteFrequency(15),
        client
            .dataContracts()
            .get(contract.getId().toString(), "sla")
            .getSla()
            .getRefreshFrequency());
  }

  private static void assertInvalidRefreshRequest(
      OpenMetadataClient client, HttpMethod method, String path, String body, String contentType) {
    RequestOptions options = RequestOptions.builder().header("Content-Type", contentType).build();
    OpenMetadataException error =
        assertThrows(
            OpenMetadataException.class,
            () -> client.getHttpClient().execute(method, path, body, DataContract.class, options));

    assertEquals(400, error.getStatusCode());
  }

  @Test
  void testMinuteFreshnessRoundTripsThroughVersionedODCS(TestNamespace ns) throws Exception {
    String timestamp = "updated_at";
    List<Column> columns =
        List.of(new Column().withName(timestamp).withDataType(ColumnDataType.TIMESTAMP));
    Table table = createTestTable(ns, columns);
    OpenMetadataClient client = SdkClients.adminClient();
    ContractSLA freshness =
        new ContractSLA().withRefreshFrequency(minuteFrequency(15)).withColumnName(timestamp);
    DataContract contract =
        createEntity(
            new CreateDataContract()
                .withName(ns.prefix("minute_export"))
                .withEntity(table.getEntityReference())
                .withSla(freshness));

    JsonNode clearSla = JsonUtils.readTree("[{\"op\":\"remove\",\"path\":\"/sla\"}]");
    for (String version : ODCSProfiles.supportedVersions()) {
      for (boolean yaml : List.of(false, true)) {
        String route = yaml ? "/odcs/yaml" : "/odcs";
        String exportPath =
            "/v1/dataContracts/" + contract.getId() + route + "?odcsVersion=" + version;
        String document = client.getHttpClient().executeForString(HttpMethod.GET, exportPath, null);
        JsonNode tree = new YAMLMapper().readTree(document);
        assertEquals(List.of(), ODCSProfiles.validate(version, tree));
        assertMinuteFreshnessProperty(version, tree.at("/slaProperties/0"), timestamp);

        DataContract cleared = client.dataContracts().patch(contract.getId(), clearSla);
        assertNull(cleared.getSla(), version);
        DataContract imported = reimportMinuteFreshness(client, table, route, document, yaml);
        assertEquals(contract.getId(), imported.getId(), version);
        DataContract stored = client.dataContracts().get(contract.getId().toString(), "sla");
        assertEquals(
            freshness.getRefreshFrequency(), stored.getSla().getRefreshFrequency(), version);
        assertEquals(
            FullyQualifiedName.add(table.getFullyQualifiedName(), timestamp),
            stored.getSla().getColumnName(),
            version);
      }
    }
  }

  private static void assertMinuteFreshnessProperty(
      String version, JsonNode property, String column) {
    assertEquals("freshness", property.path("property").asText(), version);
    JsonNode value = property.path("value");
    if (version.equals("v2.2.1")) {
      assertEquals("15", value.textValue(), version);
    } else {
      assertTrue(value.isNumber(), version);
      assertEquals(0, value.decimalValue().compareTo(BigDecimal.valueOf(15)), version);
    }
    assertEquals("minute", property.path("unit").asText(), version);
    assertEquals(
        column, property.path(version.startsWith("v2") ? "column" : "element").asText(), version);
  }

  private static DataContract reimportMinuteFreshness(
      OpenMetadataClient client, Table table, String route, String document, boolean yaml) {
    RequestOptions options =
        RequestOptions.builder()
            .queryParam("entityId", table.getId().toString())
            .queryParam("entityType", "table")
            .queryParam("createTestCases", "false")
            .queryParam("mode", "replace")
            .header("Content-Type", yaml ? "application/yaml" : "application/json")
            .build();
    return client
        .getHttpClient()
        .execute(
            HttpMethod.PUT, "/v1/dataContracts" + route, document, DataContract.class, options);
  }

  private static RefreshFrequency minuteFrequency(int interval) {
    return new RefreshFrequency().withInterval(interval).withUnit(RefreshFrequency.Unit.MINUTE);
  }

  @Test
  void testODCSExportWithSLA(TestNamespace ns) {
    Table table = createTestTable(ns);

    org.openmetadata.schema.api.data.ContractSLA sla =
        new org.openmetadata.schema.api.data.ContractSLA();
    org.openmetadata.schema.api.data.RefreshFrequency rf =
        new org.openmetadata.schema.api.data.RefreshFrequency();
    rf.setInterval(1);
    rf.setUnit(org.openmetadata.schema.api.data.RefreshFrequency.Unit.DAY);
    sla.setRefreshFrequency(rf);

    org.openmetadata.schema.api.data.MaxLatency ml =
        new org.openmetadata.schema.api.data.MaxLatency();
    ml.setValue(2);
    ml.setUnit(org.openmetadata.schema.api.data.MaxLatency.Unit.HOUR);
    sla.setMaxLatency(ml);

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("sla_export"))
            .withEntity(table.getEntityReference())
            .withDescription("Test contract with SLA")
            .withSla(sla);

    DataContract contract = createEntity(request);

    ODCSDataContract odcs = SdkClients.adminClient().dataContracts().exportToODCS(contract.getId());

    assertNotNull(odcs.getSlaProperties());
    assertTrue(odcs.getSlaProperties().size() >= 2);

    boolean hasFreshness =
        odcs.getSlaProperties().stream()
            .anyMatch(
                p ->
                    "freshness".equals(p.getProperty())
                        && Integer.valueOf(1).equals(p.getValue())); // ODCS uses "freshness"
    assertTrue(hasFreshness);

    boolean hasLatency =
        odcs.getSlaProperties().stream()
            .anyMatch(
                p ->
                    "latency".equals(p.getProperty())
                        && Integer.valueOf(2).equals(p.getValue())); // ODCS uses "latency"
    assertTrue(hasLatency);
  }

  // ===================================================================
  // SECURITY AND PERMISSIONS TESTS
  // ===================================================================

  @Test
  void testTableOwnerCanCreateDataContract(TestNamespace ns) {
    org.openmetadata.it.bootstrap.SharedEntities shared =
        org.openmetadata.it.bootstrap.SharedEntities.get();

    // Create table owned by USER1
    Table table = createTestTable(ns);
    table.setOwners(List.of(shared.USER1_REF));
    table = SdkClients.adminClient().tables().update(table.getId().toString(), table);

    // Create data contract request
    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("user1_contract"))
            .withEntity(table.getEntityReference())
            .withDescription("Contract created by table owner");

    // USER1 (owner) should be able to create data contract for their table
    DataContract contract = SdkClients.user1Client().dataContracts().create(request);

    assertNotNull(contract);
    assertEquals(request.getName(), contract.getName());
    assertEquals(table.getId(), contract.getEntity().getId());
  }

  @Test
  void testRegularUserCannotCreateDataContractForOthersTable(TestNamespace ns) {
    // Create table owned by admin (default owner)
    Table table = createTestTable(ns);

    // Create data contract request
    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("unauthorized_contract"))
            .withEntity(table.getEntityReference())
            .withDescription("Contract for admin's table");

    // USER2 should not be able to create data contract for admin's table
    assertThrows(
        Exception.class,
        () -> SdkClients.user2Client().dataContracts().create(request),
        "Regular user should not be able to create data contract for others' table");
  }

  @Test
  void testTableOwnerCanUpdateTheirDataContract(TestNamespace ns) {
    org.openmetadata.it.bootstrap.SharedEntities shared =
        org.openmetadata.it.bootstrap.SharedEntities.get();

    // Create table owned by USER1
    Table table = createTestTable(ns);
    table.setOwners(List.of(shared.USER1_REF));
    table = SdkClients.adminClient().tables().update(table.getId().toString(), table);

    // Create data contract as USER1
    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("user1_update_contract"))
            .withEntity(table.getEntityReference())
            .withDescription("Initial description");

    DataContract contract = SdkClients.user1Client().dataContracts().create(request);

    // Update as USER1 (owner) should work
    contract.setDescription("Updated description");
    contract.setEntityStatus(EntityStatus.APPROVED);

    DataContract updated =
        SdkClients.user1Client().dataContracts().update(contract.getId().toString(), contract);

    assertEquals("Updated description", updated.getDescription());
    assertEquals(EntityStatus.APPROVED, updated.getEntityStatus());
  }

  @Test
  void testRegularUserCannotUpdateOthersDataContract(TestNamespace ns) {
    org.openmetadata.it.bootstrap.SharedEntities shared =
        org.openmetadata.it.bootstrap.SharedEntities.get();

    // Create table owned by USER1
    Table table = createTestTable(ns);
    table.setOwners(List.of(shared.USER1_REF));
    table = SdkClients.adminClient().tables().update(table.getId().toString(), table);

    // Create data contract as USER1
    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("user1_protected_contract"))
            .withEntity(table.getEntityReference())
            .withDescription("Initial description");

    DataContract contract = SdkClients.user1Client().dataContracts().create(request);

    // USER2 should not be able to update USER1's data contract
    contract.setDescription("Unauthorized update");
    contract.setEntityStatus(EntityStatus.APPROVED);

    String contractId = contract.getId().toString();
    assertThrows(
        Exception.class,
        () -> SdkClients.user2Client().dataContracts().update(contractId, contract),
        "Regular user should not be able to update others' data contract");
  }

  @Test
  void testTableOwnerCanPatchTheirDataContract(TestNamespace ns) {
    org.openmetadata.it.bootstrap.SharedEntities shared =
        org.openmetadata.it.bootstrap.SharedEntities.get();

    // Create table owned by USER1
    Table table = createTestTable(ns);
    table.setOwners(List.of(shared.USER1_REF));
    table = SdkClients.adminClient().tables().update(table.getId().toString(), table);

    // Create data contract as USER1
    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("user1_patch_contract"))
            .withEntity(table.getEntityReference())
            .withDescription("Initial description");

    DataContract contract = SdkClients.user1Client().dataContracts().create(request);

    // Patch as USER1 (owner) should work
    contract.setEntityStatus(EntityStatus.APPROVED);

    DataContract patched =
        SdkClients.user1Client().dataContracts().update(contract.getId().toString(), contract);

    assertEquals(EntityStatus.APPROVED, patched.getEntityStatus());
  }

  @Test
  void testRegularUserCannotPatchOthersDataContract(TestNamespace ns) {
    org.openmetadata.it.bootstrap.SharedEntities shared =
        org.openmetadata.it.bootstrap.SharedEntities.get();

    // Create table owned by USER1
    Table table = createTestTable(ns);
    table.setOwners(List.of(shared.USER1_REF));
    table = SdkClients.adminClient().tables().update(table.getId().toString(), table);

    // Create data contract as USER1
    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("user1_nopatch_contract"))
            .withEntity(table.getEntityReference())
            .withDescription("Initial description");

    DataContract contract = SdkClients.user1Client().dataContracts().create(request);

    // USER2 should not be able to patch USER1's data contract
    contract.setEntityStatus(EntityStatus.APPROVED);

    String contractId = contract.getId().toString();
    assertThrows(
        Exception.class,
        () -> SdkClients.user2Client().dataContracts().update(contractId, contract),
        "Regular user should not be able to patch others' data contract");
  }

  @Test
  void testTableOwnerCanDeleteTheirDataContract(TestNamespace ns) {
    org.openmetadata.it.bootstrap.SharedEntities shared =
        org.openmetadata.it.bootstrap.SharedEntities.get();

    // Create table owned by USER1
    Table table = createTestTable(ns);
    table.setOwners(List.of(shared.USER1_REF));
    table = SdkClients.adminClient().tables().update(table.getId().toString(), table);

    // Create data contract as USER1
    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("user1_delete_contract"))
            .withEntity(table.getEntityReference())
            .withDescription("Contract to be deleted");

    DataContract contract = SdkClients.user1Client().dataContracts().create(request);
    String contractId = contract.getId().toString();

    // USER1 (owner) should be able to delete their data contract
    SdkClients.user1Client().dataContracts().delete(contractId);

    // Verify deletion
    DataContract deleted =
        SdkClients.adminClient().dataContracts().get(contractId, null, "deleted");
    assertTrue(deleted.getDeleted());
  }

  @Test
  void testRegularUserCannotDeleteOthersDataContract(TestNamespace ns) {
    org.openmetadata.it.bootstrap.SharedEntities shared =
        org.openmetadata.it.bootstrap.SharedEntities.get();

    // Create table owned by USER1
    Table table = createTestTable(ns);
    table.setOwners(List.of(shared.USER1_REF));
    table = SdkClients.adminClient().tables().update(table.getId().toString(), table);

    // Create data contract as USER1
    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("user1_nodelete_contract"))
            .withEntity(table.getEntityReference())
            .withDescription("Protected contract");

    DataContract contract = SdkClients.user1Client().dataContracts().create(request);
    String contractId = contract.getId().toString();

    // USER2 should not be able to delete USER1's data contract
    assertThrows(
        Exception.class,
        () -> SdkClients.user2Client().dataContracts().delete(contractId),
        "Regular user should not be able to delete others' data contract");
  }

  @Test
  void testAllUsersCanReadDataContracts(TestNamespace ns) {
    // Create table and data contract as admin
    Table table = createTestTable(ns);

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("public_readable_contract"))
            .withEntity(table.getEntityReference())
            .withDescription("Contract readable by all");

    DataContract contract = SdkClients.adminClient().dataContracts().create(request);

    // USER1 should be able to read the data contract
    DataContract retrievedByUser1 =
        SdkClients.user1Client().dataContracts().get(contract.getId().toString());
    assertEquals(contract.getId(), retrievedByUser1.getId());
    assertEquals(contract.getName(), retrievedByUser1.getName());

    // USER2 should also be able to read the data contract
    DataContract retrievedByUser2 =
        SdkClients.user2Client().dataContracts().get(contract.getId().toString());
    assertEquals(contract.getId(), retrievedByUser2.getId());
    assertEquals(contract.getName(), retrievedByUser2.getName());
  }

  // ===================================================================
  // ADDITIONAL ENTITY-SPECIFIC TESTS
  // ===================================================================

  @Test
  void testDataContractWithInvalidFields(TestNamespace ns) {
    Table table = createTestTable(ns);

    // Create schema with field that doesn't exist in the table
    List<Column> columns =
        List.of(
            new Column()
                .withName("non_existent_field")
                .withDescription("This field doesn't exist")
                .withDataType(ColumnDataType.STRING));

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("invalid_fields"))
            .withEntity(table.getEntityReference())
            .withSchema(columns);

    // Should throw error for non-existent field
    assertThrows(
        Exception.class,
        () -> SdkClients.adminClient().dataContracts().create(request),
        "Schema validation should fail for non-existent field");
  }

  @Test
  void testDataEntityStatusTransitions(TestNamespace ns) {
    Table table = createTestTable(ns);

    // Create Draft data contract
    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("status_transitions"))
            .withEntity(table.getEntityReference())
            .withEntityStatus(EntityStatus.DRAFT);

    DataContract contract = SdkClients.adminClient().dataContracts().create(request);
    assertEquals(EntityStatus.DRAFT, contract.getEntityStatus());

    // Update to Approved status
    contract.setEntityStatus(EntityStatus.APPROVED);
    DataContract updated =
        SdkClients.adminClient().dataContracts().update(contract.getId().toString(), contract);
    assertEquals(EntityStatus.APPROVED, updated.getEntityStatus());

    // Update to Deprecated status
    updated.setEntityStatus(EntityStatus.DEPRECATED);
    DataContract deprecated =
        SdkClients.adminClient().dataContracts().update(updated.getId().toString(), updated);
    assertEquals(EntityStatus.DEPRECATED, deprecated.getEntityStatus());
  }

  @Test
  void testPatchDataContractRemoveReviewers(TestNamespace ns) {
    Table table = createTestTable(ns);
    org.openmetadata.it.bootstrap.SharedEntities shared =
        org.openmetadata.it.bootstrap.SharedEntities.get();

    // Create contract with reviewers
    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("remove_reviewers"))
            .withEntity(table.getEntityReference())
            .withReviewers(List.of(shared.USER1_REF));

    DataContract contract = SdkClients.adminClient().dataContracts().create(request);
    assertNotNull(contract.getReviewers());
    assertEquals(1, contract.getReviewers().size());

    // Remove reviewers via patch
    contract.setReviewers(List.of());
    DataContract updated =
        SdkClients.adminClient().dataContracts().update(contract.getId().toString(), contract);

    assertTrue(updated.getReviewers() == null || updated.getReviewers().isEmpty());
  }

  @Test
  void testContractResultsPreserveMetadata(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    String propertyName = ns.prefix("contractNote");
    CustomPropertyTestSupport.registerStringProperty(client, "dataContract", propertyName);
    try {
      Map<String, String> extension = Map.of(propertyName, "Keep this note");
      CreateDataContract request =
          createMinimalRequest(ns)
              .withExtension(extension)
              .withReviewers(List.of(SharedEntities.get().USER1_REF));
      DataContract contract = client.dataContracts().create(request);
      // A subsequent edit gives session consolidation a previous version with the extension.
      request.setDescription("Reviewed contract");
      contract = client.dataContracts().createOrUpdate(request);
      assertTrue(contract.getVersion() > 0.1);

      DataContractResult result =
          new DataContractResult()
              .withDataContractFQN(contract.getFullyQualifiedName())
              .withTimestamp(System.currentTimeMillis())
              .withExecutionTime(100L);
      for (ContractExecutionStatus status :
          List.of(ContractExecutionStatus.Running, ContractExecutionStatus.Success)) {
        result =
            client
                .dataContracts()
                .addResult(contract.getId(), result.withContractExecutionStatus(status));
        DataContract stored =
            client.dataContracts().get(contract.getId().toString(), "extension,reviewers");
        assertEquals(
            extension, stored.getExtension(), "Recording a result must preserve custom properties");
        assertEquals("Reviewed contract", stored.getDescription());
        assertEquals(
            SharedEntities.get().USER1_REF.getId(), stored.getReviewers().getFirst().getId());
        assertEquals(result.getId(), stored.getLatestResult().getResultId());
        assertEquals(status, stored.getLatestResult().getStatus());
      }
    } finally {
      CustomPropertyTestSupport.removeProperty(client, "dataContract", propertyName);
    }
  }

  @Test
  void testCreateOrUpdateDataContractResult(TestNamespace ns) {
    Table table = createTestTable(ns);

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("result_lifecycle"))
            .withEntity(table.getEntityReference());

    DataContract contract = SdkClients.adminClient().dataContracts().create(request);

    // Create a contract result
    DataContractResult createResult =
        new DataContractResult()
            .withDataContractFQN(contract.getFullyQualifiedName())
            .withTimestamp(System.currentTimeMillis())
            .withContractExecutionStatus(ContractExecutionStatus.Running)
            .withResult("Triggering...")
            .withExecutionTime(1234L);

    DataContractResult result =
        SdkClients.adminClient().dataContracts().addResult(contract.getId(), createResult);

    assertNotNull(result);
    assertNotNull(result.getId());
    assertEquals(ContractExecutionStatus.Running, result.getContractExecutionStatus());
    assertEquals("Triggering...", result.getResult());

    // Update the same result
    result
        .withContractExecutionStatus(ContractExecutionStatus.Success)
        .withResult("Success result")
        .withExecutionTime(2000L);

    DataContractResult updated =
        SdkClients.adminClient().dataContracts().addResult(contract.getId(), result);

    assertEquals(ContractExecutionStatus.Success, updated.getContractExecutionStatus());
    assertEquals("Success result", updated.getResult());
    assertEquals(2000L, updated.getExecutionTime());
  }

  @Test
  void testListDataContractResults(TestNamespace ns) {
    final DataContract contract =
        SdkClients.adminClient().dataContracts().create(createMinimalRequest(ns));
    final long start = System.currentTimeMillis() - 10_000;
    for (long offset : List.of(0L, 3L, 1L, 4L, 2L, 11L, 10L, 9L, 8L, 7L, 6L, 5L)) {
      addExecutionResult(contract, start + offset, ContractExecutionStatus.Success);
    }

    final ContractExecutionResultList newest =
        listExecutionResults(contract, 2, start + 1, start + 3);
    assertEquals(
        List.of(start + 3, start + 2),
        newest.getData().stream().map(DataContractResult::getTimestamp).toList());
    assertEquals(2, newest.getPaging().getTotal());
    assertEquals(
        String.valueOf(start + 1),
        new String(
            Base64.getUrlDecoder().decode(newest.getPaging().getBefore()), StandardCharsets.UTF_8));
    assertEquals(
        String.valueOf(start + 3),
        new String(
            Base64.getUrlDecoder().decode(newest.getPaging().getAfter()), StandardCharsets.UTF_8));

    final ContractExecutionResultList fewer =
        listExecutionResults(contract, 10_000, start + 1, start + 3);
    assertEquals(
        List.of(start + 3, start + 2, start + 1),
        fewer.getData().stream().map(DataContractResult::getTimestamp).toList());
    assertEquals(3, fewer.getPaging().getTotal());

    final ContractExecutionResultList unlimited =
        listExecutionResults(contract, 0, start, start + 11);
    assertEquals(
        List.of(
            start + 11,
            start + 10,
            start + 9,
            start + 8,
            start + 7,
            start + 6,
            start + 5,
            start + 4,
            start + 3,
            start + 2,
            start + 1,
            start),
        unlimited.getData().stream().map(DataContractResult::getTimestamp).toList());
    assertEquals(12, unlimited.getPaging().getTotal());
  }

  @Test
  void testListDataContractResultsLimitsBeforeDeserialization(TestNamespace ns) {
    final DataContract contract =
        SdkClients.adminClient().dataContracts().create(createMinimalRequest(ns));
    final long start = System.currentTimeMillis() - 10_000;
    addExecutionResult(contract, start + 1, ContractExecutionStatus.Success);
    // An older invalid payload exposes reads that deserialize beyond the requested SQL page.
    final var dao = Entity.getCollectionDAO().entityExtensionTimeSeriesDao();
    dao.insert(
        contract.getFullyQualifiedName(),
        DataContractRepository.RESULT_EXTENSION,
        DataContractRepository.RESULT_SCHEMA,
        "{\"timestamp\":" + start + ",\"executionTime\":\"invalid\"}");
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
      dao.deleteAtTimestamp(
          contract.getFullyQualifiedName(), DataContractRepository.RESULT_EXTENSION, start);
    }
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

  @Test
  void testGetContractResultUsesRequestedExecution(TestNamespace ns) {
    final DataContract contract =
        SdkClients.adminClient()
            .dataContracts()
            .create(
                new CreateDataContract()
                    .withName(ns.prefix("execution_identity"))
                    .withEntity(createTestTable(ns).getEntityReference()));
    final long timestamp = System.currentTimeMillis();
    final DataContractResult earlier =
        addExecutionResult(contract, timestamp, ContractExecutionStatus.Failed);
    final DataContractResult latest =
        addExecutionResult(contract, timestamp + 1, ContractExecutionStatus.Success);

    assertEquals(
        latest.getId(),
        SdkClients.adminClient().dataContracts().getLatestResult(contract.getId()).getId());
    final DataContractResult requested = getExecutionResult(contract.getId(), earlier.getId());
    assertEquals(earlier.getId(), requested.getId());
    assertEquals(ContractExecutionStatus.Failed, requested.getContractExecutionStatus());
    assertEquals(latest.getId(), getExecutionResult(contract.getId(), latest.getId()).getId());
  }

  @Test
  void testGetContractResultRejectsUnknownOrOtherContractExecution(TestNamespace ns) {
    final DataContract contract =
        SdkClients.adminClient()
            .dataContracts()
            .create(
                new CreateDataContract()
                    .withName(ns.prefix("result_scope"))
                    .withEntity(createTestTable(ns).getEntityReference()));
    final DataContract otherContract =
        SdkClients.adminClient()
            .dataContracts()
            .create(
                new CreateDataContract()
                    .withName(ns.prefix("other_result_scope"))
                    .withEntity(createTestTable(ns).getEntityReference()));
    final DataContractResult result =
        addExecutionResult(contract, System.currentTimeMillis(), ContractExecutionStatus.Success);
    addExecutionResult(otherContract, System.currentTimeMillis(), ContractExecutionStatus.Success);

    assertEquals(
        404,
        assertThrows(
                OpenMetadataException.class,
                () -> getExecutionResult(contract.getId(), UUID.randomUUID()))
            .getStatusCode());
    assertEquals(
        404,
        assertThrows(
                OpenMetadataException.class,
                () -> getExecutionResult(otherContract.getId(), result.getId()))
            .getStatusCode());
  }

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

  private DataContractResult getExecutionResult(UUID contractId, UUID resultId) {
    return SdkClients.adminClient()
        .getHttpClient()
        .execute(
            HttpMethod.GET,
            "/v1/dataContracts/" + contractId + "/results/" + resultId,
            null,
            DataContractResult.class);
  }

  @Test
  void testDataContractIsDeletedWhenTableIsDeleted(TestNamespace ns) {
    Table table = createTestTable(ns);

    // Create a data contract for the table
    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("cascade_delete"))
            .withEntity(table.getEntityReference());

    DataContract contract = SdkClients.adminClient().dataContracts().create(request);

    // Verify the data contract was created
    assertNotNull(contract);
    DataContract retrieved =
        SdkClients.adminClient().dataContracts().get(contract.getId().toString());
    assertNotNull(retrieved);

    // Delete the table (hard delete)
    java.util.Map<String, String> params = new java.util.HashMap<>();
    params.put("hardDelete", "true");
    params.put("recursive", "true");
    SdkClients.adminClient().tables().delete(table.getId().toString(), params);

    // Verify that the data contract is also deleted
    assertThrows(
        Exception.class,
        () -> SdkClients.adminClient().dataContracts().get(contract.getId().toString()),
        "Contract should be deleted when table is deleted");
  }

  @Test
  void testCreateOrUpdateDataContractFromODCS(TestNamespace ns) {
    Table table = createTestTable(ns);

    // Create ODCS data contract
    ODCSDataContract odcs = new ODCSDataContract();
    odcs.setApiVersion(ODCSDataContract.OdcsApiVersion.V_3_0_2);
    odcs.setKind(ODCSDataContract.OdcsKind.DATA_CONTRACT);
    odcs.setId(UUID.randomUUID().toString());
    odcs.setName(ns.prefix("upsert_odcs"));
    odcs.setVersion("1.0.0");
    odcs.setStatus(ODCSDataContract.OdcsStatus.DRAFT);

    // Create initial contract using createOrUpdate
    DataContract created =
        SdkClients.adminClient()
            .dataContracts()
            .createOrUpdateFromODCS(odcs, table.getId(), "table");
    assertNotNull(created);
    assertEquals(EntityStatus.DRAFT, created.getEntityStatus());

    // Update the contract via ODCS using createOrUpdate
    odcs.setStatus(ODCSDataContract.OdcsStatus.ACTIVE);
    ODCSDescription desc = new ODCSDescription();
    desc.setPurpose("Updated via ODCS");
    odcs.setDescription(desc);

    DataContract updated =
        SdkClients.adminClient()
            .dataContracts()
            .createOrUpdateFromODCS(odcs, table.getId(), "table");
    assertNotNull(updated);
    assertEquals(EntityStatus.APPROVED, updated.getEntityStatus());
    assertTrue(updated.getDescription().contains("Updated via ODCS"));
  }

  @Test
  void testODCSImportAndReimportPreservesAndUpdatesReviewers(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTestTable(ns);
    EntityReference user1 = shared().USER1_REF;
    EntityReference user2 = shared().USER2_REF;

    String initialYaml =
        String.format(
            """
            apiVersion: v3.1.0
            kind: DataContract
            id: %s
            name: %s
            version: 1.0.0
            status: draft
            team:
              members:
                - username: %s
                  role: owner
                - username: %s
                  role: reviewer
            schema:
              - name: %s
                logicalType: object
                properties:
                  - name: id
                    logicalType: integer
            """,
            UUID.randomUUID(),
            ns.prefix("reviewer_odcs"),
            user1.getName(),
            user2.getName(),
            table.getName());

    DataContract imported =
        client.dataContracts().importFromODCSYaml(initialYaml, table.getId(), "table", false);
    assertEquals(
        List.of(user1.getId()), imported.getOwners().stream().map(EntityReference::getId).toList());
    assertEquals(
        List.of(user2.getId()),
        imported.getReviewers().stream().map(EntityReference::getId).toList());

    DataContract fetched =
        client.dataContracts().getByEntityId(table.getId(), "table", "owners,reviewers");
    assertEquals(
        List.of(user2.getId()),
        fetched.getReviewers().stream().map(EntityReference::getId).toList());

    // Re-import in merge mode without reviewers: existing reviewers and owners must be preserved
    String reimportWithoutTeam =
        String.format(
            """
            apiVersion: v3.1.0
            kind: DataContract
            id: %s
            name: %s
            version: 1.0.1
            status: active
            schema:
              - name: %s
                logicalType: object
                properties:
                  - name: id
                    logicalType: integer
            """,
            imported.getId(), ns.prefix("reviewer_odcs"), table.getName());

    DataContract merged =
        client
            .dataContracts()
            .createOrUpdateFromODCSYaml(
                reimportWithoutTeam, table.getId(), "table", "merge", false);
    assertEquals(
        List.of(user1.getId()), merged.getOwners().stream().map(EntityReference::getId).toList());
    assertEquals(
        List.of(user2.getId()),
        merged.getReviewers().stream().map(EntityReference::getId).toList());

    // Export back to ODCS and verify reviewer role is emitted
    ODCSDataContract exported = client.dataContracts().exportToODCS(merged.getId());
    assertTrue(
        exported.getTeam().getMembers().stream()
            .anyMatch(
                member ->
                    user2.getName().equals(member.getUsername())
                        && "reviewer".equals(member.getRole())));
  }

  @Test
  void testImportedContractExportsAcrossVersionsWithRenamedTargetAndDescriptions(TestNamespace ns)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTestTable(ns);
    String yaml =
        """
        apiVersion: v3.1.0
        kind: DataContract
        id: %s
        name: %s
        version: 1.0.0
        status: active
        schema:
          - name: customers
            logicalType: object
            description: Imported customer dataset description
            properties:
              - name: id
                logicalType: integer
                physicalType: BIGINT
                quality:
                  - type: library
                    name: id_not_null
                    metric: nullValues
                    mustBe: 0
            quality:
              - type: library
                name: customers_table_not_empty
                metric: rowCount
                mustBeGreaterOrEqualTo: 1
                customProperties:
                  - property: testCaseLabel
                    value: retained source metadata
        """
            .formatted(UUID.randomUUID(), ns.prefix("imported_export"));
    DataContract imported =
        client
            .dataContracts()
            .createOrUpdateFromODCSYaml(yaml, table.getId(), "table", "merge", true);
    JsonNode preserved = imported.getOdcsPreservedFields().deepCopy();
    YAMLMapper mapper = new YAMLMapper();
    for (String version : List.of("v3.1.0", "v3.0.2", "v3.0.1", "v3.0.0", "v2.2.2", "v2.2.1")) {
      for (String route :
          List.of(
              "/v1/dataContracts/" + imported.getId() + "/odcs",
              "/v1/dataContracts/" + imported.getId() + "/odcs/yaml",
              "/v1/dataContracts/name/" + imported.getFullyQualifiedName() + "/odcs",
              "/v1/dataContracts/name/" + imported.getFullyQualifiedName() + "/odcs/yaml")) {
        JsonNode document =
            mapper.readTree(
                client
                    .getHttpClient()
                    .executeForString(HttpMethod.GET, route + "?odcsVersion=" + version, null));
        assertEquals(version, document.path("apiVersion").asText());
        assertTrue(document.toString().contains("retained source metadata"));
        if (version.startsWith("v2")) {
          assertEquals(table.getName(), document.at("/dataset/0/table").asText());
          assertEquals(1, document.at("/dataset/0/columns").size());
          assertEquals(2, document.at("/dataset/0/quality").size());
          JsonNode description = document.at("/dataset/0/description");
          assertEquals(version.equals("v2.2.1"), description.isArray());
          assertEquals(
              "Imported customer dataset description",
              description.isArray() ? description.get(0).asText() : description.asText());
        } else {
          assertEquals(table.getName(), document.at("/schema/0/name").asText());
          assertEquals(1, document.at("/schema/0/properties").size());
          assertEquals(1, document.at("/schema/0/quality").size());
          assertEquals(1, document.at("/schema/0/properties/0/quality").size());
          assertEquals(
              version.equals("v3.1.0") ? "metric" : "rule",
              document.at("/schema/0/quality/0").has("metric") ? "metric" : "rule");
        }
      }
    }
    assertEquals(
        preserved,
        client.dataContracts().get(imported.getId().toString()).getOdcsPreservedFields());
  }

  @Test
  void testRepairedSqlAssertionsAndDottedColumnsSurviveStoredVersionedExports(TestNamespace ns)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table =
        createTestTable(
            ns, List.of(new Column().withName("customer.id").withDataType(ColumnDataType.STRING)));
    String yaml =
        """
        apiVersion: v3.1.0
        kind: DataContract
        id: %s
        name: %s
        version: 1.0.0
        status: active
        schema:
          - name: %s
            logicalType: object
            quality:
              - type: sql
                name: sql_response
                query: SELECT 'OK'
                mustBe: OK
              - type: sql
                name: precise_response
                query: SELECT ratio
                mustBe: 0.12345678901234567890123456789
            properties:
              - name: customer.id
                logicalType: string
                quality:
                  - type: library
                    name: required_id
                    metric: nullValues
                    mustBe: 0
        """
            .formatted(UUID.randomUUID(), ns.prefix("repaired_sql"), table.getName());
    DataContract imported =
        client.dataContracts().importFromODCSYaml(yaml, table.getId(), "table", false);
    YAMLMapper mapper = new YAMLMapper();
    mapper.enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
    JsonNode expected = mapper.readTree(yaml).at("/schema/0/quality");
    for (String version : List.of("v3.1.0", "v3.0.2", "v3.0.1", "v3.0.0", "v2.2.2", "v2.2.1")) {
      for (String route :
          List.of(
              "/v1/dataContracts/" + imported.getId() + "/odcs",
              "/v1/dataContracts/" + imported.getId() + "/odcs/yaml",
              "/v1/dataContracts/name/" + imported.getFullyQualifiedName() + "/odcs",
              "/v1/dataContracts/name/" + imported.getFullyQualifiedName() + "/odcs/yaml")) {
        JsonNode document =
            mapper.readTree(
                client
                    .getHttpClient()
                    .executeForString(HttpMethod.GET, route + "?odcsVersion=" + version, null));
        boolean legacy = version.startsWith("v2");
        JsonNode rules = document.at(legacy ? "/dataset/0/quality" : "/schema/0/quality");
        assertEquals(legacy ? 3 : 2, rules.size());
        for (int index = 0; index < 2; index++) {
          JsonNode rule = rules.get(index);
          if (legacy) {
            for (JsonNode property : rule.path("customProperties"))
              if ("odcsRule".equals(property.path("property").asText()))
                rule = property.path("value");
          } else if ("custom".equals(rule.path("type").asText())) {
            rule = mapper.readTree(rule.path("implementation").asText()).path("odcsRule");
          }
          assertEquals(expected.get(index).path("mustBe"), rule.path("mustBe"), version);
        }
        JsonNode columns = document.at(legacy ? "/dataset/0/columns" : "/schema/0/properties");
        assertEquals(1, columns.size());
        assertEquals(
            legacy ? "\"customer.id\"" : "customer.id",
            columns.get(0).path(legacy ? "column" : "name").asText());
        if (legacy) assertEquals("\"customer.id\"", rules.get(2).path("column").asText());
        else assertEquals(1, columns.get(0).path("quality").size());
      }
    }
    DataContract stored = client.dataContracts().get(imported.getId().toString());
    // The import stores a rule whose assertion no native number holds as a custom odcs wrapper,
    // and the export embeds such a wrapper whole, so the edit replaces it with a native SQL rule.
    ODCSQualityRule edited =
        new ODCSQualityRule()
            .withName("precise_response")
            .withType(ODCSQualityRule.Type.SQL)
            .withQuery("SELECT ratio")
            .withMustBe(7.0);
    client
        .dataContracts()
        .createOrUpdate(
            new CreateDataContract()
                .withName(stored.getName())
                .withEntity(table.getEntityReference())
                .withSchema(stored.getSchema())
                .withOdcsQualityRules(List.of(edited)));
    JsonNode updated = mapper.readTree(client.dataContracts().exportToODCSYaml(stored.getId()));
    assertEquals(1, updated.at("/schema/0/quality").size());
    assertEquals(7, updated.at("/schema/0/quality/0/mustBe").asInt());
    assertFalse(updated.toString().contains("sql_response"));
  }

  @Test
  void testLegacyRootSqlAssertionsArePreservedAtTheirExportScopes(TestNamespace ns)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTestTable(ns);
    String yaml =
        """
        apiVersion: v3.1.0
        kind: DataContract
        id: %s
        name: %s
        version: 1.0.0
        status: active
        schema:
          - name: %s
            logicalType: object
            properties:
              - name: email
                logicalType: string
                physicalType: VARCHAR
        quality:
          - name: root_response
            type: sql
            query: SELECT 'OK'
            mustBe: OK
          - name: column_response
            type: sql
            column: email
            query: SELECT 'PASS'
            mustBe: PASS
        """
            .formatted(UUID.randomUUID(), ns.prefix("legacy_root_sql"), table.getName());
    DataContract contract =
        client.dataContracts().importFromODCSYaml(yaml, table.getId(), "table", false);
    JsonNode document =
        new YAMLMapper().readTree(client.dataContracts().exportToODCSYaml(contract.getId()));
    assertFalse(document.has("quality"));
    assertEquals("OK", document.at("/schema/0/quality/0/mustBe").asText());
    assertEquals("PASS", document.at("/schema/0/properties/0/quality/0/mustBe").asText());
    assertFalse(document.at("/schema/0/properties/0/quality/0").has("column"));
  }

  @Test
  void testNativeCustomPropertiesExportAsValidOdcsAcrossAllRoutes(TestNamespace ns)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    String costCenter = ns.prefix("exportCostCenter");
    String retentionDays = ns.prefix("exportRetentionDays");
    String qualityTarget = ns.prefix("exportQualityTarget");
    Map<String, String> types =
        Map.of(costCenter, "string", retentionDays, "integer", qualityTarget, "number");
    try {
      for (Map.Entry<String, String> property : types.entrySet()) {
        CustomPropertyTestSupport.registerProperty(
            client, "dataContract", property.getKey(), property.getValue());
      }
      Table table = createTestTable(ns);
      TestCase check =
          client
              .testCases()
              .create(
                  new CreateTestCase()
                      .withName(ns.prefix("native_id_not_null"))
                      .withEntityLink(
                          "<#E::table::" + table.getFullyQualifiedName() + "::columns::id>")
                      .withTestDefinition("columnValuesToBeNotNull"));
      Map<String, Object> values =
          Map.of(costCenter, "ANALYTICS-042", retentionDays, 90, qualityTarget, 99.5);
      CreateDataContract request =
          new CreateDataContract()
              .withName(ns.prefix("native_export"))
              .withEntity(table.getEntityReference())
              .withSchema(table.getColumns())
              .withQualityExpectations(List.of(check.getEntityReference()))
              .withOwners(List.of(client.users().getByName("admin").getEntityReference()))
              .withSla(
                  new ContractSLA()
                      .withRefreshFrequency(
                          new RefreshFrequency()
                              .withInterval(24)
                              .withUnit(RefreshFrequency.Unit.HOUR)))
              .withExtension(values);
      DataContract created = client.dataContracts().create(request);
      DataContract stored =
          client
              .dataContracts()
              .get(created.getId().toString(), "extension,schema,qualityExpectations");
      assertEquals(values.keySet(), ((Map<?, ?>) stored.getExtension()).keySet());
      assertTrue(nullOrEmpty(stored.getOdcsQualityRules()));
      assertNull(stored.getOdcsPreservedFields());

      for (String route :
          List.of(
              "/v1/dataContracts/" + created.getId() + "/odcs",
              "/v1/dataContracts/" + created.getId() + "/odcs/yaml",
              "/v1/dataContracts/name/" + created.getFullyQualifiedName() + "/odcs",
              "/v1/dataContracts/name/" + created.getFullyQualifiedName() + "/odcs/yaml")) {
        OpenMetadataException unsupported =
            assertThrows(
                OpenMetadataException.class,
                () ->
                    client
                        .getHttpClient()
                        .executeForString(HttpMethod.GET, route + "?odcsVersion=v99.0.0", null));
        assertEquals(400, unsupported.getStatusCode());
      }

      YAMLMapper mapper = new YAMLMapper();
      List<JsonNode> exported =
          List.of(
              mapper.readTree(client.dataContracts().exportToODCSYaml(created.getId())),
              mapper.readTree(
                  client.dataContracts().exportToODCSYamlByFqn(created.getFullyQualifiedName())),
              mapper.readTree(
                  client
                      .getHttpClient()
                      .executeForString(
                          HttpMethod.GET, "/v1/dataContracts/" + created.getId() + "/odcs", null)),
              mapper.readTree(
                  client
                      .getHttpClient()
                      .executeForString(
                          HttpMethod.GET,
                          "/v1/dataContracts/name/" + created.getFullyQualifiedName() + "/odcs",
                          null)));
      for (JsonNode document : exported) {
        assertEquals(List.of(), ODCSPublishedSchema.validate(document));
        Map<String, JsonNode> properties = new HashMap<>();
        document
            .path("customProperties")
            .forEach(
                property ->
                    properties.put(property.path("property").asText(), property.path("value")));
        assertEquals("ANALYTICS-042", properties.get(costCenter).asText());
        assertTrue(properties.get(retentionDays).isIntegralNumber());
        assertEquals(90, properties.get(retentionDays).asInt());
        assertEquals(99.5, properties.get(qualityTarget).asDouble());
        assertFalse(document.at("/schema/0/properties/0/quality/0").has("column"));
      }
      for (String version : List.of("v3.1.0", "v3.0.2", "v3.0.1", "v3.0.0", "v2.2.2", "v2.2.1")) {
        for (String route :
            List.of(
                "/v1/dataContracts/" + created.getId() + "/odcs",
                "/v1/dataContracts/" + created.getId() + "/odcs/yaml",
                "/v1/dataContracts/name/" + created.getFullyQualifiedName() + "/odcs",
                "/v1/dataContracts/name/" + created.getFullyQualifiedName() + "/odcs/yaml")) {
          JsonNode document =
              mapper.readTree(
                  client
                      .getHttpClient()
                      .executeForString(
                          HttpMethod.GET,
                          route + "?odcsVersion=" + version + "&fields=schema",
                          null));
          assertEquals(version, document.path("apiVersion").asText());
          assertEquals(3, document.path("customProperties").size());
          for (JsonNode property : document.path("customProperties")) {
            String name = property.path("property").asText();
            if (name.equals(costCenter))
              assertEquals("ANALYTICS-042", property.path("value").asText());
            if (name.equals(retentionDays)) assertEquals(90, property.path("value").asInt());
            if (name.equals(qualityTarget)) assertEquals(99.5, property.path("value").asDouble());
          }
          assertEquals(24, document.at("/slaProperties/0/value").asInt());
          if (version.startsWith("v2")) {
            assertFalse(document.has("schema"));
            assertEquals(created.getId().toString(), document.path("uuid").asText());
            assertEquals(table.getName(), document.at("/dataset/0/table").asText());
            assertEquals("admin", document.at("/stakeholders/0/username").asText());
            assertEquals(
                "columnValuesToBeNotNull",
                document.at("/dataset/0/quality/0/templateName").asText());
          } else {
            assertEquals(
                "admin",
                version.equals("v3.1.0")
                    ? document.at("/team/members/0/username").asText()
                    : document.at("/team/0/username").asText());
            assertEquals(
                version.equals("v3.1.0") ? "nullValues" : "nullCount",
                document
                    .at(
                        version.equals("v3.1.0")
                            ? "/schema/0/properties/0/quality/0/metric"
                            : "/schema/0/properties/0/quality/0/rule")
                    .asText());
          }
        }
      }
      for (String version : List.of("v2.2.0", "v3.2.0")) {
        OpenMetadataException unsupported =
            assertThrows(
                OpenMetadataException.class,
                () ->
                    client
                        .getHttpClient()
                        .executeForString(
                            HttpMethod.GET,
                            "/v1/dataContracts/" + created.getId() + "/odcs?odcsVersion=" + version,
                            null));
        assertEquals(400, unsupported.getStatusCode());
      }
      String externalProperty = ns.prefix("externalOnly");
      ObjectNode reimportDocument = (ObjectNode) exported.getFirst().deepCopy();
      reimportDocument
          .withArray("customProperties")
          .addObject()
          .put("property", externalProperty)
          .put("value", "preserved external value");
      DataContract reimported =
          client
              .dataContracts()
              .createOrUpdateFromODCSYaml(
                  mapper.writeValueAsString(reimportDocument),
                  table.getId(),
                  "table",
                  "merge",
                  false);
      assertNotNull(reimported.getOdcsPreservedFields());
      DataContract nativeImport =
          client.dataContracts().get(reimported.getId().toString(), "extension");
      assertEquals(values, nativeImport.getExtension());
      JsonNode explicitVersion =
          mapper.readTree(
              client
                  .getHttpClient()
                  .executeForString(
                      HttpMethod.GET,
                      "/v1/dataContracts/"
                          + created.getId()
                          + "/odcs?odcsVersion=v3.1.0&fields=schema",
                      null));
      assertEquals(4, explicitVersion.path("customProperties").size());

      request.setExtension(Map.of(costCenter, "UPDATED"));
      DataContract updated = client.dataContracts().createOrUpdate(request);
      JsonNode changed = mapper.readTree(client.dataContracts().exportToODCSYaml(updated.getId()));
      assertEquals(2, changed.path("customProperties").size());
      assertEquals("UPDATED", changed.at("/customProperties/0/value").asText());
      request.setExtension(Map.of());
      client.dataContracts().createOrUpdate(request);
      JsonNode cleared = mapper.readTree(client.dataContracts().exportToODCSYaml(created.getId()));
      assertEquals(1, cleared.path("customProperties").size());
      assertEquals(externalProperty, cleared.at("/customProperties/0/property").asText());
      assertEquals("preserved external value", cleared.at("/customProperties/0/value").asText());
      JsonNode jsonCleared =
          mapper.readTree(
              client
                  .getHttpClient()
                  .executeForString(
                      HttpMethod.GET, "/v1/dataContracts/" + created.getId() + "/odcs", null));
      assertEquals(cleared.path("customProperties"), jsonCleared.path("customProperties"));
      assertEquals(List.of(), ODCSPublishedSchema.validate(cleared));
    } finally {
      for (String property : types.keySet()) {
        CustomPropertyTestSupport.removeProperty(client, "dataContract", property);
      }
    }
  }

  @Test
  void testGenericODCSMetadataSurvivesImportUpdateAndBothYamlExports(TestNamespace ns)
      throws Exception {
    Table table = createTestTable(ns);
    String yaml =
        """
        apiVersion: v3.1.0
        kind: DataContract
        id: %s
        name: %s
        version: '1.0.0'
        status: active
        customProperties:
          - property: enabled
            value: false
          - property: externalSection
            value:
              nested: [1, null, false, {unknown: preserved}]
              preciseAmount: 1234567890.1234567890123456789
        schema:
          - name: %s
            logicalType: object
            properties:
              - name: email
                logicalType: string
                physicalType: VARCHAR
                primaryKeyPosition: 2
                customProperties:
                  - property: externalSettings
                    value: {settings: [true, 1.25]}
        """
            .formatted(UUID.randomUUID(), ns.prefix("generic_odcs"), table.getName());
    DataContract imported =
        SdkClients.adminClient()
            .dataContracts()
            .importFromODCSYaml(yaml, table.getId(), "table", false);
    assertNotNull(imported.getOdcsPreservedFields());
    DataContract edited = editDescriptionAsNonODCSClient(table, imported);
    assertNotNull(edited.getOdcsPreservedFields());
    assertTrue(edited.getVersion() > imported.getVersion());

    YAMLMapper mapper = new YAMLMapper();
    JsonNode original = mapper.readTree(yaml);
    String yamlById = SdkClients.adminClient().dataContracts().exportToODCSYaml(edited.getId());
    JsonNode byId = mapper.readTree(yamlById);
    JsonNode precise =
        new YAMLMapper()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .readTree(yamlById);
    assertEquals(
        "1234567890.1234567890123456789",
        precise.at("/customProperties/1/value/preciseAmount").decimalValue().toPlainString());
    JsonNode byName =
        mapper.readTree(
            SdkClients.adminClient()
                .dataContracts()
                .exportToODCSYamlByFqn(edited.getFullyQualifiedName()));
    assertEquals(original.get("customProperties"), byId.get("customProperties"));
    assertEquals(
        original.at("/schema/0/properties/0/customProperties"),
        byId.at("/schema/0/properties/0/customProperties"));
    assertEquals("Description edited outside of ODCS", byId.at("/description/purpose").asText());
    assertEquals(byId, byName);
    ODCSDataContract jsonById =
        SdkClients.adminClient().dataContracts().exportToODCS(edited.getId());
    ODCSDataContract jsonByName =
        SdkClients.adminClient().dataContracts().exportToODCSByFqn(edited.getFullyQualifiedName());
    assertEquals(jsonById.getAdditionalProperties(), jsonByName.getAdditionalProperties());
    assertEquals(
        original.at("/schema/0/properties/0/customProperties"),
        mapper.valueToTree(jsonById).at("/schema/0/properties/0/customProperties"));

    CreateDataContract clear =
        new CreateDataContract()
            .withName(edited.getName())
            .withEntity(table.getEntityReference())
            .withSchema(edited.getSchema())
            .withOdcsPreservedFields(mapper.createObjectNode());
    DataContract cleared = SdkClients.adminClient().dataContracts().createOrUpdate(clear);
    JsonNode exported =
        mapper.readTree(SdkClients.adminClient().dataContracts().exportToODCSYaml(cleared.getId()));
    assertFalse(exported.has("futureSection"));
    assertFalse(exported.has("customProperties"));
  }

  @Test
  void testIncompatibleStoredRuleBlocksAllExportRoutesWithoutLosingIt(TestNamespace ns) {
    Table table = createTestTable(ns);
    // Unknown imported fields travel in a source-metadata annotation and never block export
    // (ADR:2026-11-09-odcs-imports-validate-declared-published-profiles); a native rule v3.1.0
    // cannot express, on a contract with no import metadata, blocks every route.
    OpenMetadataClient client = SdkClients.adminClient();
    DataContract contract =
        client
            .dataContracts()
            .createOrUpdate(
                new CreateDataContract()
                    .withName(ns.prefix("incompatible_odcs"))
                    .withEntity(table.getEntityReference())
                    .withOdcsQualityRules(
                        List.of(
                            new ODCSQualityRule()
                                .withName("legacy_rule")
                                .withType(ODCSQualityRule.Type.LIBRARY)
                                .withMetric(ODCSQualityRule.OdcsQualityMetric.UNIQUE_VALUES)
                                .withMustBe(1.0))));
    for (String route :
        List.of(
            "/v1/dataContracts/" + contract.getId() + "/odcs",
            "/v1/dataContracts/" + contract.getId() + "/odcs/yaml",
            "/v1/dataContracts/name/" + contract.getFullyQualifiedName() + "/odcs",
            "/v1/dataContracts/name/" + contract.getFullyQualifiedName() + "/odcs/yaml")) {
      OpenMetadataException error =
          assertThrows(
              OpenMetadataException.class,
              () -> client.getHttpClient().executeForString(HttpMethod.GET, route, null));
      assertEquals(400, error.getStatusCode());
      assertTrue(error.getMessage().contains("Cannot export ODCS"), error.getMessage());
      assertTrue(error.getMessage().contains("metric"), error.getMessage());
    }
    DataContract stored = client.dataContracts().get(contract.getId().toString());
    assertEquals(
        ODCSQualityRule.OdcsQualityMetric.UNIQUE_VALUES,
        stored.getOdcsQualityRules().getFirst().getMetric());
  }

  @Test
  void testODCSQualityRulesSurviveNonODCSUpdate(TestNamespace ns) {
    Table table = createTestTable(ns);
    DataContract imported = importODCSWithPassthrough(ns, table);

    assertFalse(
        nullOrEmpty(imported.getOdcsQualityRules()),
        "ODCS import did not persist odcsQualityRules");

    DataContract refetched = editDescriptionAsNonODCSClient(table, imported);
    assertFalse(
        nullOrEmpty(refetched.getOdcsQualityRules()),
        "odcsQualityRules were stripped by a non-ODCS update");

    ODCSDataContract exported =
        SdkClients.adminClient().dataContracts().exportToODCS(refetched.getId());
    ODCSSchemaElement exportedColumn = findExportedProperty(exported, "email");
    assertNotNull(exportedColumn);
    assertFalse(
        nullOrEmpty(exportedColumn.getQuality()),
        "ODCS export lost the quality block after a non-ODCS update");
    assertTrue(
        exportedColumn.getQuality().stream()
            .allMatch(rule -> "email_not_null".equals(rule.getName())),
        "ODCS export returned a quality rule that was never imported");
  }

  private DataContract editDescriptionAsNonODCSClient(Table table, DataContract imported) {
    // A non-ODCS client (for example the UI contract editor) edits the contract. It has no
    // knowledge of the ODCS passthrough fields, so its payload omits them.
    CreateDataContract edit =
        new CreateDataContract()
            .withName(imported.getName())
            .withEntity(table.getEntityReference())
            .withDescription("Description edited outside of ODCS")
            .withEntityStatus(imported.getEntityStatus())
            .withSchema(imported.getSchema());
    DataContract updated = SdkClients.adminClient().dataContracts().createOrUpdate(edit);

    DataContract refetched = getEntity(updated.getId().toString());
    assertEquals("Description edited outside of ODCS", refetched.getDescription());
    return refetched;
  }

  @Test
  void testODCSElementExtensionsSurviveNonODCSUpdate(TestNamespace ns) {
    Table table = createTestTable(ns);
    DataContract imported = importODCSWithPassthrough(ns, table);

    assertFalse(
        nullOrEmpty(imported.getOdcsElementExtensions()),
        "ODCS import did not persist odcsElementExtensions");

    DataContract refetched = editDescriptionAsNonODCSClient(table, imported);
    assertFalse(
        nullOrEmpty(refetched.getOdcsElementExtensions()),
        "odcsElementExtensions were stripped by a non-ODCS update");

    ODCSDataContract exported =
        SdkClients.adminClient().dataContracts().exportToODCS(refetched.getId());
    ODCSSchemaElement exportedColumn = findExportedProperty(exported, "email");
    assertNotNull(exportedColumn);
    assertTrue(
        exportedColumn.getTransformSourceObjects().contains("[cdc.cds.CONTACT].[$.data.EMAIL]"),
        "ODCS export lost transformSourceObjects after a non-ODCS update");
    assertFalse(
        nullOrEmpty(exportedColumn.getAuthoritativeDefinitions()),
        "ODCS export lost authoritativeDefinitions after a non-ODCS update");
    assertTrue(
        exportedColumn.getAuthoritativeDefinitions().stream()
            .allMatch(
                definition ->
                    URI.create("http://localhost:8585/glossary/Finance-Glossary.Email")
                        .equals(definition.getUrl())),
        "ODCS export returned an authoritativeDefinition that was never imported");
  }

  @Test
  void testODCSQualityRuleReplacementIsPersistedAndVersioned(TestNamespace ns) {
    Table table = createTestTable(ns);
    DataContract imported = importODCSWithPassthrough(ns, table);
    Double importedVersion = imported.getVersion();

    ODCSQualityRule replacementRule = new ODCSQualityRule();
    replacementRule.setName("email_unique");
    replacementRule.setType(ODCSQualityRule.Type.LIBRARY);
    replacementRule.setMetric(ODCSQualityRule.OdcsQualityMetric.UNIQUE_VALUES);
    replacementRule.setColumn("email");

    CreateDataContract edit =
        new CreateDataContract()
            .withName(imported.getName())
            .withEntity(table.getEntityReference())
            .withDescription(imported.getDescription())
            .withEntityStatus(imported.getEntityStatus())
            .withOdcsQualityRules(List.of(replacementRule));
    SdkClients.adminClient().dataContracts().createOrUpdate(edit);

    DataContract refetched = getEntityByName(imported.getFullyQualifiedName());
    assertFalse(
        nullOrEmpty(refetched.getOdcsQualityRules()),
        "Replacing odcsQualityRules over PUT wiped them instead");
    assertTrue(
        refetched.getOdcsQualityRules().stream()
            .allMatch(rule -> "email_unique".equals(rule.getName())),
        "Replacing odcsQualityRules over PUT was silently dropped");
    assertTrue(
        refetched.getVersion() > importedVersion,
        "Replacing odcsQualityRules did not bump the contract version");
    assertNotNull(refetched.getChangeDescription());
    assertTrue(
        refetched.getChangeDescription().getFieldsUpdated().stream()
            .anyMatch(field -> "odcsQualityRules".equals(field.getName())),
        "Replacing odcsQualityRules produced no change description entry");
  }

  @Test
  void testODCSReplaceModeClearsPassthrough(TestNamespace ns) {
    Table table = createTestTable(ns);
    DataContract imported = importODCSWithPassthrough(ns, table);
    assertFalse(
        nullOrEmpty(imported.getOdcsQualityRules()),
        "ODCS import did not persist odcsQualityRules");
    assertFalse(
        nullOrEmpty(imported.getOdcsElementExtensions()),
        "ODCS import did not persist odcsElementExtensions");

    // Re-importing in replace mode with a document that declares neither is the documented way to
    // clear the passthrough, and is the only write path that still can. The document is identical
    // to the imported one apart from the passthrough, so nothing else can drive the write.
    ODCSDataContract stripped = new ODCSDataContract();
    stripped.setApiVersion(ODCSDataContract.OdcsApiVersion.V_3_1_0);
    stripped.setKind(ODCSDataContract.OdcsKind.DATA_CONTRACT);
    stripped.setId(imported.getId().toString());
    stripped.setName(imported.getName());
    stripped.setVersion("1.0.0");
    stripped.setStatus(ODCSDataContract.OdcsStatus.ACTIVE);

    ODCSDescription sameDescription = new ODCSDescription();
    sameDescription.setPurpose("Contract imported from ODCS");
    stripped.setDescription(sameDescription);

    ODCSSchemaElement plainEmail = new ODCSSchemaElement();
    plainEmail.setName("email");
    plainEmail.setLogicalType(ODCSSchemaElement.LogicalType.STRING);
    ODCSSchemaElement tableObject = new ODCSSchemaElement();
    tableObject.setName(table.getName());
    tableObject.setLogicalType(ODCSSchemaElement.LogicalType.OBJECT);
    tableObject.setProperties(List.of(plainEmail));
    stripped.setSchema(List.of(tableObject));

    SdkClients.adminClient()
        .dataContracts()
        .createOrUpdateFromODCS(stripped, table.getId(), "table", "replace");

    DataContract refetched = getEntityByName(imported.getFullyQualifiedName());
    assertTrue(
        nullOrEmpty(refetched.getOdcsQualityRules()),
        "PUT /odcs?mode=replace did not clear odcsQualityRules");
    assertTrue(
        nullOrEmpty(refetched.getOdcsElementExtensions()),
        "PUT /odcs?mode=replace did not clear odcsElementExtensions");
  }

  @Test
  void testExplicitEmptyPassthroughOverPutClears(TestNamespace ns) {
    Table table = createTestTable(ns);
    DataContract imported = importODCSWithPassthrough(ns, table);
    assertFalse(
        nullOrEmpty(imported.getOdcsQualityRules()),
        "ODCS import did not persist odcsQualityRules");
    assertFalse(
        nullOrEmpty(imported.getOdcsElementExtensions()),
        "ODCS import did not persist odcsElementExtensions");

    // Omitting the passthrough carries it forward; sending it empty is how a client that does know
    // about it asks for it to be dropped.
    CreateDataContract clear =
        new CreateDataContract()
            .withName(imported.getName())
            .withEntity(table.getEntityReference())
            .withDescription(imported.getDescription())
            .withEntityStatus(imported.getEntityStatus())
            .withOdcsQualityRules(List.of())
            .withOdcsElementExtensions(List.of());
    SdkClients.adminClient().dataContracts().createOrUpdate(clear);

    DataContract refetched = getEntityByName(imported.getFullyQualifiedName());
    assertTrue(
        nullOrEmpty(refetched.getOdcsQualityRules()),
        "An explicitly empty odcsQualityRules did not clear the stored rules");
    assertTrue(
        nullOrEmpty(refetched.getOdcsElementExtensions()),
        "An explicitly empty odcsElementExtensions did not clear the stored extensions");
  }

  private DataContract importODCSWithPassthrough(TestNamespace ns, Table table) {
    ODCSDataContract odcs = new ODCSDataContract();
    odcs.setApiVersion(ODCSDataContract.OdcsApiVersion.V_3_1_0);
    odcs.setKind(ODCSDataContract.OdcsKind.DATA_CONTRACT);
    odcs.setId(UUID.randomUUID().toString());
    odcs.setName(ns.prefix("odcs_passthrough"));
    odcs.setVersion("1.0.0");
    odcs.setStatus(ODCSDataContract.OdcsStatus.ACTIVE);

    ODCSDescription description = new ODCSDescription();
    description.setPurpose("Contract imported from ODCS");
    odcs.setDescription(description);

    ODCSAuthoritativeDefinition glossaryLink = new ODCSAuthoritativeDefinition();
    glossaryLink.setUrl(URI.create("http://localhost:8585/glossary/Finance-Glossary.Email"));
    glossaryLink.setType("businessDefinition");

    ODCSSchemaElement emailProperty = new ODCSSchemaElement();
    emailProperty.setName("email");
    emailProperty.setLogicalType(ODCSSchemaElement.LogicalType.STRING);
    emailProperty.setAuthoritativeDefinitions(List.of(glossaryLink));
    emailProperty.setTransformSourceObjects(List.of("[cdc.cds.CONTACT].[$.data.EMAIL]"));

    ODCSQualityRule emailNotNull = new ODCSQualityRule();
    emailNotNull.setName("email_not_null");
    emailNotNull.setType(ODCSQualityRule.Type.LIBRARY);
    emailNotNull.setMetric(ODCSQualityRule.OdcsQualityMetric.NULL_VALUES);
    emailNotNull.setMustBe(0.0);
    emailProperty.setQuality(List.of(emailNotNull));

    ODCSSchemaElement tableObject = new ODCSSchemaElement();
    tableObject.setName(table.getName());
    tableObject.setLogicalType(ODCSSchemaElement.LogicalType.OBJECT);
    tableObject.setProperties(List.of(emailProperty));
    tableObject.setPrimaryKey(null);
    tableObject.setPrimaryKeyPosition(null);
    tableObject.setRequired(null);
    tableObject.setUnique(null);
    tableObject.setPartitionKeyPosition(null);
    odcs.setSchema(List.of(tableObject));

    return SdkClients.adminClient().dataContracts().importFromODCS(odcs, table.getId(), "table");
  }

  private static List<ODCSQualityRule> exportedQualityRules(ODCSDataContract contract) {
    List<ODCSQualityRule> rules = new ArrayList<>();
    for (ODCSSchemaElement object : contract.getSchema()) {
      collectExportedQualityRules(object, rules);
    }
    return rules;
  }

  private static void collectExportedQualityRules(
      ODCSSchemaElement element, List<ODCSQualityRule> rules) {
    if (element.getQuality() != null) {
      rules.addAll(element.getQuality());
    }
    if (element.getProperties() != null) {
      element.getProperties().forEach(child -> collectExportedQualityRules(child, rules));
    }
  }

  private static ODCSSchemaElement findExportedProperty(ODCSDataContract odcs, String name) {
    return nullOrEmpty(odcs.getSchema()) ? null : findExportedProperty(odcs.getSchema(), name);
  }

  private static ODCSSchemaElement findExportedProperty(
      List<ODCSSchemaElement> elements, String name) {
    ODCSSchemaElement found = null;
    for (ODCSSchemaElement element : elements) {
      if (name.equals(element.getName())) {
        found = element;
      } else if (element.getProperties() != null) {
        found = findExportedProperty(element.getProperties(), name);
      }
      if (found != null) {
        break;
      }
    }
    return found;
  }

  @Test
  void testExportDataContractToODCSByFqn(TestNamespace ns) {
    Table table = createTestTable(ns);

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("export_by_fqn"))
            .withEntity(table.getEntityReference())
            .withDescription("Test export by FQN");

    DataContract contract = SdkClients.adminClient().dataContracts().create(request);

    // Export using FQN instead of ID
    ODCSDataContract odcs =
        SdkClients.adminClient()
            .dataContracts()
            .exportToODCSByFqn(contract.getFullyQualifiedName());

    assertNotNull(odcs);
    assertEquals(contract.getName(), odcs.getName());
  }

  @Test
  void testLatestResultOnlyUpdatedForNewerResults(TestNamespace ns) {
    Table table = createTestTable(ns);

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("latest_result_test"))
            .withEntity(table.getEntityReference());

    DataContract contract = SdkClients.adminClient().dataContracts().create(request);

    long now = System.currentTimeMillis();

    // Add newer result first
    DataContractResult newerResult =
        new DataContractResult()
            .withDataContractFQN(contract.getFullyQualifiedName())
            .withTimestamp(now)
            .withContractExecutionStatus(ContractExecutionStatus.Success)
            .withResult("Newer result")
            .withExecutionTime(100L);

    SdkClients.adminClient().dataContracts().addResult(contract.getId(), newerResult);

    // Try to add an older result
    DataContractResult olderResult =
        new DataContractResult()
            .withDataContractFQN(contract.getFullyQualifiedName())
            .withTimestamp(now - 10000)
            .withContractExecutionStatus(ContractExecutionStatus.Failed)
            .withResult("Older result")
            .withExecutionTime(50L);

    SdkClients.adminClient().dataContracts().addResult(contract.getId(), olderResult);

    // Latest should still be the newer result
    DataContractResult latest =
        SdkClients.adminClient().dataContracts().getLatestResult(contract.getId());

    assertNotNull(latest);
    assertEquals("Newer result", latest.getResult());
    assertEquals(ContractExecutionStatus.Success, latest.getContractExecutionStatus());
  }

  @Test
  void testPatchDataContractUpdateReviewers(TestNamespace ns) {
    Table table = createTestTable(ns);
    org.openmetadata.it.bootstrap.SharedEntities shared =
        org.openmetadata.it.bootstrap.SharedEntities.get();

    // Create contract with one reviewer
    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("update_reviewers"))
            .withEntity(table.getEntityReference())
            .withReviewers(List.of(shared.USER1_REF));

    DataContract contract = SdkClients.adminClient().dataContracts().create(request);
    assertEquals(1, contract.getReviewers().size());

    // Update to different reviewer - note: using admin user as USER2_REF might not exist
    contract.setReviewers(List.of(shared.USER1_REF));
    DataContract updated =
        SdkClients.adminClient().dataContracts().update(contract.getId().toString(), contract);

    assertNotNull(updated.getReviewers());
    assertEquals(1, updated.getReviewers().size());
  }

  @Test
  void testDataContractWithMultipleInvalidFields(TestNamespace ns) {
    Table table = createTestTable(ns);

    // Create schema with multiple fields that don't exist in the table
    List<Column> columns =
        List.of(
            new Column()
                .withName("field1_does_not_exist")
                .withDataType(ColumnDataType.STRING)
                .withDescription("Invalid field 1"),
            new Column()
                .withName("field2_also_missing")
                .withDataType(ColumnDataType.INT)
                .withDescription("Invalid field 2"));

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("multiple_invalid"))
            .withEntity(table.getEntityReference())
            .withSchema(columns);

    // Should throw error for multiple non-existent fields
    assertThrows(
        Exception.class,
        () -> SdkClients.adminClient().dataContracts().create(request),
        "Schema validation should fail for multiple non-existent fields");
  }

  @Test
  void testPatchDataContractMultipleFields(TestNamespace ns) {
    Table table = createTestTable(ns);

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("patch_multiple"))
            .withEntity(table.getEntityReference())
            .withDescription("Initial description")
            .withEntityStatus(EntityStatus.DRAFT);

    DataContract contract = SdkClients.adminClient().dataContracts().create(request);

    // Patch multiple fields at once
    contract.setDescription("Updated description");
    contract.setEntityStatus(EntityStatus.APPROVED);
    contract.setDisplayName("Updated Display Name");

    DataContract updated =
        SdkClients.adminClient().dataContracts().update(contract.getId().toString(), contract);

    assertEquals("Updated description", updated.getDescription());
    assertEquals(EntityStatus.APPROVED, updated.getEntityStatus());
    assertEquals("Updated Display Name", updated.getDisplayName());
  }

  // ===================================================================
  // ODCS v3.1.0 SPECIFIC TESTS
  // ===================================================================

  @Test
  void testExportDataContractWithTimestampType(TestNamespace ns) {
    List<Column> tableColumns =
        List.of(
            new Column().withName("id").withDataType(ColumnDataType.BIGINT),
            new Column().withName("created_at").withDataType(ColumnDataType.TIMESTAMP),
            new Column().withName("updated_at").withDataType(ColumnDataType.TIMESTAMPZ));
    Table table = createTestTable(ns, tableColumns);

    List<Column> schema =
        List.of(
            new Column()
                .withName("id")
                .withDataType(ColumnDataType.BIGINT)
                .withDescription("ID column"),
            new Column()
                .withName("created_at")
                .withDataType(ColumnDataType.TIMESTAMP)
                .withDescription("Creation timestamp"),
            new Column()
                .withName("updated_at")
                .withDataType(ColumnDataType.TIMESTAMPZ)
                .withDescription("Update timestamp with timezone"));

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("timestamp_export"))
            .withEntity(table.getEntityReference())
            .withDescription("Test contract with timestamp types")
            .withSchema(schema);

    DataContract contract = createEntity(request);

    ODCSDataContract odcs = SdkClients.adminClient().dataContracts().exportToODCS(contract.getId());

    assertNotNull(odcs);
    assertEquals(ODCSDataContract.OdcsApiVersion.V_3_1_0, odcs.getApiVersion());

    // ODCS v3.1.0: Schema is wrapped in object (table)
    assertNotNull(odcs.getSchema());
    assertEquals(1, odcs.getSchema().size());
    ODCSSchemaElement tableObject = odcs.getSchema().get(0);
    assertNotNull(tableObject.getProperties());
    assertEquals(3, tableObject.getProperties().size());

    assertEquals(
        ODCSSchemaElement.LogicalType.TIMESTAMP,
        tableObject.getProperties().get(1).getLogicalType());
    assertEquals(
        ODCSSchemaElement.LogicalType.TIMESTAMP,
        tableObject.getProperties().get(2).getLogicalType());
  }

  @Test
  void testExportDataContractWithTimeType(TestNamespace ns) {
    List<Column> tableColumns =
        List.of(
            new Column().withName("id").withDataType(ColumnDataType.BIGINT),
            new Column().withName("start_time").withDataType(ColumnDataType.TIME));
    Table table = createTestTable(ns, tableColumns);

    List<Column> schema =
        List.of(
            new Column()
                .withName("id")
                .withDataType(ColumnDataType.BIGINT)
                .withDescription("ID column"),
            new Column()
                .withName("start_time")
                .withDataType(ColumnDataType.TIME)
                .withDescription("Start time of event"));

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("time_export"))
            .withEntity(table.getEntityReference())
            .withDescription("Test contract with time type")
            .withSchema(schema);

    DataContract contract = createEntity(request);

    ODCSDataContract odcs = SdkClients.adminClient().dataContracts().exportToODCS(contract.getId());

    assertNotNull(odcs);

    // ODCS v3.1.0: Schema is wrapped in object (table)
    assertNotNull(odcs.getSchema());
    assertEquals(1, odcs.getSchema().size());
    ODCSSchemaElement tableObject = odcs.getSchema().get(0);
    assertNotNull(tableObject.getProperties());
    assertEquals(2, tableObject.getProperties().size());

    assertEquals(
        ODCSSchemaElement.LogicalType.TIME, tableObject.getProperties().get(1).getLogicalType());
  }

  @Test
  void testImportDataContractWithTimestampType(TestNamespace ns) {
    List<Column> tableColumns =
        List.of(
            new Column().withName("event_timestamp").withDataType(ColumnDataType.TIMESTAMP),
            new Column().withName("event_time").withDataType(ColumnDataType.TIME));
    Table table = createTestTable(ns, tableColumns);

    ODCSDataContract odcs = new ODCSDataContract();
    odcs.setApiVersion(ODCSDataContract.OdcsApiVersion.V_3_1_0);
    odcs.setKind(ODCSDataContract.OdcsKind.DATA_CONTRACT);
    odcs.setId(UUID.randomUUID().toString());
    odcs.setName(ns.prefix("timestamp_import"));
    odcs.setVersion("1.0.0");
    odcs.setStatus(ODCSDataContract.OdcsStatus.ACTIVE);

    // ODCS v3.1.0: Schema is wrapped in object (table)
    ODCSSchemaElement tableObject = new ODCSSchemaElement();
    tableObject.setName(table.getName());
    tableObject.setLogicalType(ODCSSchemaElement.LogicalType.OBJECT);

    List<ODCSSchemaElement> properties = new java.util.ArrayList<>();

    ODCSSchemaElement timestampCol = new ODCSSchemaElement();
    timestampCol.setName("event_timestamp");
    timestampCol.setLogicalType(ODCSSchemaElement.LogicalType.TIMESTAMP);
    properties.add(timestampCol);

    ODCSSchemaElement timeCol = new ODCSSchemaElement();
    timeCol.setName("event_time");
    timeCol.setLogicalType(ODCSSchemaElement.LogicalType.TIME);
    properties.add(timeCol);

    tableObject.setProperties(properties);
    odcs.setSchema(List.of(tableObject));

    DataContract imported =
        SdkClients.adminClient().dataContracts().importFromODCS(odcs, table.getId(), "table");

    assertNotNull(imported);
    assertNotNull(imported.getSchema());
    assertEquals(2, imported.getSchema().size());
    assertEquals("event_timestamp", imported.getSchema().get(0).getName());
    assertEquals(ColumnDataType.TIMESTAMP, imported.getSchema().get(0).getDataType());
    assertEquals("event_time", imported.getSchema().get(1).getName());
    assertEquals(ColumnDataType.TIME, imported.getSchema().get(1).getDataType());
  }

  @Test
  void testSmartMergePreservesExistingFields(TestNamespace ns) {
    Table table = createTestTable(ns);

    List<Column> existingSchema =
        List.of(
            new Column()
                .withName("id")
                .withDataType(ColumnDataType.BIGINT)
                .withDescription("ID column"),
            new Column().withName("name").withDataType(ColumnDataType.VARCHAR).withDataLength(255));

    org.openmetadata.schema.api.data.RefreshFrequency rf =
        new org.openmetadata.schema.api.data.RefreshFrequency();
    rf.setInterval(1);
    rf.setUnit(org.openmetadata.schema.api.data.RefreshFrequency.Unit.DAY);

    org.openmetadata.schema.api.data.Retention retention =
        new org.openmetadata.schema.api.data.Retention();
    retention.setPeriod(90);
    retention.setUnit(org.openmetadata.schema.api.data.Retention.Unit.DAY);

    ContractSLA existingSla = new ContractSLA();
    existingSla.setRefreshFrequency(rf);
    existingSla.setRetention(retention);

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("smart_merge"))
            .withEntity(table.getEntityReference())
            .withDescription("Original description")
            .withSchema(existingSchema)
            .withSla(existingSla)
            .withEntityStatus(EntityStatus.APPROVED);

    DataContract existing = createEntity(request);

    ODCSDataContract odcs = new ODCSDataContract();
    odcs.setApiVersion(ODCSDataContract.OdcsApiVersion.V_3_1_0);
    odcs.setKind(ODCSDataContract.OdcsKind.DATA_CONTRACT);
    odcs.setId(UUID.randomUUID().toString());
    odcs.setName(ns.prefix("smart_merge"));
    odcs.setVersion("1.0.0");
    odcs.setStatus(ODCSDataContract.OdcsStatus.DRAFT);

    ODCSDescription desc = new ODCSDescription();
    desc.setPurpose("Updated description via smart merge");
    odcs.setDescription(desc);

    List<ODCSSlaProperty> slaProps = new java.util.ArrayList<>();
    ODCSSlaProperty maxLatency = new ODCSSlaProperty();
    maxLatency.setProperty("maxLatency");
    maxLatency.setValue("2");
    maxLatency.setUnit("hour");
    slaProps.add(maxLatency);
    odcs.setSlaProperties(slaProps);

    DataContract merged =
        SdkClients.adminClient()
            .dataContracts()
            .createOrUpdateFromODCS(odcs, table.getId(), "table");

    assertNotNull(merged);
    assertTrue(merged.getDescription().contains("Updated description via smart merge"));
    assertEquals(EntityStatus.DRAFT, merged.getEntityStatus());
    assertNotNull(merged.getSchema());
    assertEquals(2, merged.getSchema().size());
    assertNotNull(merged.getSla());
    assertEquals(90, merged.getSla().getRetention().getPeriod());
    assertEquals(2, merged.getSla().getMaxLatency().getValue());
  }

  @Test
  void testODCSVersionBackwardsCompatibility(TestNamespace ns) {
    List<Column> tableColumns =
        List.of(new Column().withName("date_col").withDataType(ColumnDataType.DATE));
    Table table = createTestTable(ns, tableColumns);

    ODCSDataContract odcs = new ODCSDataContract();
    odcs.setApiVersion(ODCSDataContract.OdcsApiVersion.V_3_0_2);
    odcs.setKind(ODCSDataContract.OdcsKind.DATA_CONTRACT);
    odcs.setId(UUID.randomUUID().toString());
    odcs.setName(ns.prefix("v302_compat"));
    odcs.setVersion("1.0.0");
    odcs.setStatus(ODCSDataContract.OdcsStatus.ACTIVE);

    ODCSDescription desc = new ODCSDescription();
    desc.setPurpose("Testing v3.0.2 backwards compatibility");
    odcs.setDescription(desc);

    List<ODCSSchemaElement> schema = new java.util.ArrayList<>();
    ODCSSchemaElement col = new ODCSSchemaElement();
    col.setName("date_col");
    col.setLogicalType(ODCSSchemaElement.LogicalType.DATE);
    schema.add(col);
    odcs.setSchema(schema);

    DataContract imported =
        SdkClients.adminClient().dataContracts().importFromODCS(odcs, table.getId(), "table");

    assertNotNull(imported);
    assertEquals(ns.prefix("v302_compat"), imported.getName());
    assertEquals(EntityStatus.APPROVED, imported.getEntityStatus());
    assertNotNull(imported.getSchema());
    assertEquals(1, imported.getSchema().size());
    assertEquals(ColumnDataType.DATE, imported.getSchema().get(0).getDataType());
  }

  @Test
  void testExportDataContractWithSecurity(TestNamespace ns) {
    Table table = createTestTable(ns);

    org.openmetadata.schema.api.data.ContractSecurity security =
        new org.openmetadata.schema.api.data.ContractSecurity();
    security.setDataClassification("confidential");

    List<org.openmetadata.schema.api.data.Policy> policies = new java.util.ArrayList<>();
    org.openmetadata.schema.api.data.Policy policy = new org.openmetadata.schema.api.data.Policy();
    policy.setAccessPolicy("data-consumer");
    policy.setIdentities(List.of("team-a", "team-b"));
    policies.add(policy);
    security.setPolicies(policies);

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("security_export"))
            .withEntity(table.getEntityReference())
            .withDescription("Test contract with security")
            .withSecurity(security);

    DataContract contract = createEntity(request);

    ODCSDataContract odcs = SdkClients.adminClient().dataContracts().exportToODCS(contract.getId());

    assertNotNull(odcs.getRoles());
    assertFalse(odcs.getRoles().isEmpty());

    boolean hasClassificationRole =
        odcs.getRoles().stream()
            .anyMatch(r -> r.getRole() != null && r.getRole().contains("classification"));
    assertTrue(hasClassificationRole);
  }

  @Test
  void testImportDataContractWithSLA(TestNamespace ns) {
    Table table = createTestTable(ns);

    ODCSDataContract odcs = new ODCSDataContract();
    odcs.setApiVersion(ODCSDataContract.OdcsApiVersion.V_3_1_0);
    odcs.setKind(ODCSDataContract.OdcsKind.DATA_CONTRACT);
    odcs.setId(UUID.randomUUID().toString());
    odcs.setName(ns.prefix("sla_import"));
    odcs.setVersion("1.0.0");
    odcs.setStatus(ODCSDataContract.OdcsStatus.ACTIVE);

    List<ODCSSlaProperty> slaProps = new java.util.ArrayList<>();

    ODCSSlaProperty refreshFreq = new ODCSSlaProperty();
    refreshFreq.setProperty("refreshFrequency");
    refreshFreq.setValue("6");
    refreshFreq.setUnit("hour");
    slaProps.add(refreshFreq);

    ODCSSlaProperty maxLatency = new ODCSSlaProperty();
    maxLatency.setProperty("maxLatency");
    maxLatency.setValue("30");
    maxLatency.setUnit("minute");
    slaProps.add(maxLatency);

    ODCSSlaProperty retention = new ODCSSlaProperty();
    retention.setProperty("retention");
    retention.setValue("365");
    retention.setUnit("day");
    slaProps.add(retention);

    odcs.setSlaProperties(slaProps);

    DataContract imported =
        SdkClients.adminClient().dataContracts().importFromODCS(odcs, table.getId(), "table");

    assertNotNull(imported);
    assertNotNull(imported.getSla());
    assertEquals(6, imported.getSla().getRefreshFrequency().getInterval());
    assertEquals(
        org.openmetadata.schema.api.data.RefreshFrequency.Unit.HOUR,
        imported.getSla().getRefreshFrequency().getUnit());
    assertEquals(30, imported.getSla().getMaxLatency().getValue());
    assertEquals(365, imported.getSla().getRetention().getPeriod());
  }

  @Test
  void testImportDataContractMinimal(TestNamespace ns) {
    Table table = createTestTable(ns);

    ODCSDataContract odcs = new ODCSDataContract();
    odcs.setApiVersion(ODCSDataContract.OdcsApiVersion.V_3_1_0);
    odcs.setKind(ODCSDataContract.OdcsKind.DATA_CONTRACT);
    odcs.setId(UUID.randomUUID().toString());
    odcs.setName(ns.prefix("minimal_import"));
    odcs.setVersion("1.0.0");
    odcs.setStatus(ODCSDataContract.OdcsStatus.ACTIVE);

    ODCSDescription desc = new ODCSDescription();
    desc.setPurpose("Minimal test import");
    odcs.setDescription(desc);

    DataContract imported =
        SdkClients.adminClient().dataContracts().importFromODCS(odcs, table.getId(), "table");

    assertNotNull(imported);
    assertEquals(ns.prefix("minimal_import"), imported.getName());
    assertEquals(EntityStatus.APPROVED, imported.getEntityStatus());
  }

  @Test
  void testCreateOrUpdateFromODCSYaml(TestNamespace ns) {
    Table table = createTestTable(ns);

    String contractName = ns.prefix("yaml_upsert");

    String yamlContent =
        "apiVersion: v3.1.0\n"
            + "kind: DataContract\n"
            + "id: "
            + UUID.randomUUID()
            + "\n"
            + "name: "
            + contractName
            + "\n"
            + "version: \"1.0.0\"\n"
            + "status: draft\n"
            + "description:\n"
            + "  purpose: Initial YAML contract\n"
            + "schema:\n"
            + "  - name: id\n"
            + "    logicalType: integer\n"
            + "    primaryKey: true\n";

    DataContract created =
        SdkClients.adminClient()
            .dataContracts()
            .createOrUpdateFromODCSYaml(yamlContent, table.getId(), "table");

    assertNotNull(created);
    assertEquals(contractName, created.getName());
    assertEquals(EntityStatus.DRAFT, created.getEntityStatus());
    assertTrue(created.getDescription().contains("Initial YAML contract"));

    String updatedYaml =
        "apiVersion: v3.1.0\n"
            + "kind: DataContract\n"
            + "id: "
            + UUID.randomUUID()
            + "\n"
            + "name: "
            + contractName
            + "\n"
            + "version: \"1.0.0\"\n"
            + "status: active\n"
            + "description:\n"
            + "  purpose: Updated YAML contract\n";

    DataContract updated =
        SdkClients.adminClient()
            .dataContracts()
            .createOrUpdateFromODCSYaml(updatedYaml, table.getId(), "table");

    assertNotNull(updated);
    assertEquals(EntityStatus.APPROVED, updated.getEntityStatus());
    assertTrue(updated.getDescription().contains("Updated YAML contract"));
    assertNotNull(updated.getSchema());
    assertEquals(1, updated.getSchema().size());
  }

  @Test
  void testODCSRoundTripWithAllFields(TestNamespace ns) {
    List<Column> tableColumns =
        List.of(
            new Column().withName("id").withDataType(ColumnDataType.BIGINT),
            new Column().withName("created_at").withDataType(ColumnDataType.TIMESTAMP),
            new Column()
                .withName("email")
                .withDataType(ColumnDataType.VARCHAR)
                .withDataLength(255));
    Table table = createTestTable(ns, tableColumns);

    List<Column> schema =
        List.of(
            new Column()
                .withName("id")
                .withDataType(ColumnDataType.BIGINT)
                .withDescription("Primary key"),
            new Column()
                .withName("created_at")
                .withDataType(ColumnDataType.TIMESTAMP)
                .withDescription("Creation timestamp"),
            new Column()
                .withName("email")
                .withDataType(ColumnDataType.VARCHAR)
                .withDataLength(255)
                .withDescription("User email"));

    org.openmetadata.schema.api.data.ContractSLA sla =
        new org.openmetadata.schema.api.data.ContractSLA();
    org.openmetadata.schema.api.data.RefreshFrequency rf =
        new org.openmetadata.schema.api.data.RefreshFrequency();
    rf.setInterval(24);
    rf.setUnit(org.openmetadata.schema.api.data.RefreshFrequency.Unit.HOUR);
    sla.setRefreshFrequency(rf);

    org.openmetadata.schema.api.data.MaxLatency ml =
        new org.openmetadata.schema.api.data.MaxLatency();
    ml.setValue(1);
    ml.setUnit(org.openmetadata.schema.api.data.MaxLatency.Unit.HOUR);
    sla.setMaxLatency(ml);

    org.openmetadata.schema.api.data.Retention ret =
        new org.openmetadata.schema.api.data.Retention();
    ret.setPeriod(90);
    ret.setUnit(org.openmetadata.schema.api.data.Retention.Unit.DAY);
    sla.setRetention(ret);

    org.openmetadata.schema.api.data.ContractSecurity security =
        new org.openmetadata.schema.api.data.ContractSecurity();
    security.setDataClassification("internal");

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("full_roundtrip"))
            .withEntity(table.getEntityReference())
            .withDescription("Comprehensive round-trip test")
            .withSchema(schema)
            .withSla(sla)
            .withSecurity(security)
            .withEntityStatus(EntityStatus.APPROVED);

    DataContract original = createEntity(request);

    ODCSDataContract odcs = SdkClients.adminClient().dataContracts().exportToODCS(original.getId());

    assertNotNull(odcs);
    assertEquals(ODCSDataContract.OdcsApiVersion.V_3_1_0, odcs.getApiVersion());
    assertEquals(original.getName(), odcs.getName());

    // ODCS v3.1.0: Schema is wrapped in object (table)
    assertEquals(1, odcs.getSchema().size());
    ODCSSchemaElement tableObject = odcs.getSchema().get(0);
    assertNotNull(tableObject.getProperties());
    assertEquals(3, tableObject.getProperties().size());
    assertEquals(
        ODCSSchemaElement.LogicalType.TIMESTAMP,
        tableObject.getProperties().get(1).getLogicalType());

    assertNotNull(odcs.getSlaProperties());
    assertTrue(odcs.getSlaProperties().size() >= 3);
    assertNotNull(odcs.getRoles());

    Table newTable = createTestTable(ns, tableColumns);
    odcs.setId(UUID.randomUUID().toString());
    odcs.setName(ns.prefix("reimported_full_" + UUID.randomUUID().toString().substring(0, 8)));

    DataContract reimported =
        SdkClients.adminClient().dataContracts().importFromODCS(odcs, newTable.getId(), "table");

    assertNotNull(reimported);
    assertEquals(EntityStatus.APPROVED, reimported.getEntityStatus());
    assertEquals(3, reimported.getSchema().size());
    assertEquals(ColumnDataType.TIMESTAMP, reimported.getSchema().get(1).getDataType());
    assertNotNull(reimported.getSla());
    assertEquals(24, reimported.getSla().getRefreshFrequency().getInterval());
    assertEquals(1, reimported.getSla().getMaxLatency().getValue());
    assertEquals(90, reimported.getSla().getRetention().getPeriod());
  }

  @Test
  void testImportFromInvalidODCS(TestNamespace ns) {
    Table table = createTestTable(ns);

    ODCSDataContract odcs = new ODCSDataContract();

    assertThrows(
        Exception.class,
        () -> SdkClients.adminClient().dataContracts().importFromODCS(odcs, table.getId(), "table"),
        "Import should fail for ODCS contract with missing required fields");
  }

  @Test
  void testImportFromODCSYamlInvalid(TestNamespace ns) {
    Table table = createTestTable(ns);

    String invalidYaml = "this is not valid yaml: [[[";

    assertThrows(
        Exception.class,
        () ->
            SdkClients.adminClient()
                .dataContracts()
                .importFromODCSYaml(invalidYaml, table.getId(), "table"),
        "Import should fail for invalid YAML content");
  }

  @Test
  void testImportODCSWithNonExistentEntity(TestNamespace ns) {
    UUID nonExistentId = UUID.randomUUID();

    String validYaml =
        """
        apiVersion: v3.1.0
        kind: DataContract
        id: orphan-contract
        name: Orphan Contract
        version: "1.0.0"
        status: active
        """;

    assertThrows(
        Exception.class,
        () ->
            SdkClients.adminClient()
                .dataContracts()
                .importFromODCSYaml(validYaml, nonExistentId, "table"),
        "Import should fail for non-existent entity");
  }

  @Test
  void testExportODCSForNonExistentContract(TestNamespace ns) {
    UUID nonExistentId = UUID.randomUUID();

    assertThrows(
        Exception.class,
        () -> SdkClients.adminClient().dataContracts().exportToODCS(nonExistentId),
        "Export should fail for non-existent contract");
  }

  @Test
  void testImportODCSWithMissingApiVersionIsRejected(TestNamespace ns) {
    Table table = createTestTable(ns);

    String yamlWithoutVersion =
        "kind: DataContract\n"
            + "id: "
            + UUID.randomUUID()
            + "\n"
            + "name: "
            + ns.prefix("missing_version")
            + "\n"
            + "version: '1.0.0'\n"
            + "status: active\n";

    OpenMetadataException error =
        assertThrows(
            OpenMetadataException.class,
            () ->
                SdkClients.adminClient()
                    .dataContracts()
                    .importFromODCSYaml(yamlWithoutVersion, table.getId(), "table"));
    assertEquals(400, error.getStatusCode());
    assertTrue(error.getMessage().contains("apiVersion"));
    assertThrows(
        OpenMetadataException.class,
        () -> SdkClients.adminClient().dataContracts().getByEntityId(table.getId(), "table"));
  }

  @Test
  void testImportODCSWithMissingStatus(TestNamespace ns) {
    Table table = createTestTable(ns);

    String invalidYaml =
        """
        apiVersion: v3.1.0
        kind: DataContract
        id: missing-status-contract
        name: Missing Status Contract
        version: "1.0.0"
        """;

    assertThrows(
        Exception.class,
        () ->
            SdkClients.adminClient()
                .dataContracts()
                .importFromODCSYaml(invalidYaml, table.getId(), "table"),
        "Import should fail for missing status");
  }

  @Test
  void testImportODCSWithInvalidKind(TestNamespace ns) {
    Table table = createTestTable(ns);

    String invalidYaml =
        """
        apiVersion: v3.1.0
        kind: ServiceContract
        id: invalid-kind-contract
        name: Invalid Kind Contract
        version: "1.0.0"
        status: active
        """;

    assertThrows(
        Exception.class,
        () ->
            SdkClients.adminClient()
                .dataContracts()
                .importFromODCSYaml(invalidYaml, table.getId(), "table"),
        "Import should fail for invalid kind");
  }

  @Test
  void testSmartMergeWithSchemaUpdate(TestNamespace ns) {
    List<Column> tableColumns =
        List.of(
            new Column().withName("id").withDataType(ColumnDataType.BIGINT),
            new Column().withName("name").withDataType(ColumnDataType.VARCHAR).withDataLength(255),
            new Column().withName("email").withDataType(ColumnDataType.VARCHAR).withDataLength(255),
            new Column().withName("created_at").withDataType(ColumnDataType.TIMESTAMP));
    Table table = createTestTable(ns, tableColumns);

    List<Column> existingSchema =
        List.of(
            new Column()
                .withName("id")
                .withDataType(ColumnDataType.BIGINT)
                .withDescription("ID column"),
            new Column().withName("name").withDataType(ColumnDataType.VARCHAR).withDataLength(255));

    org.openmetadata.schema.api.data.ContractSLA existingSla =
        new org.openmetadata.schema.api.data.ContractSLA();
    org.openmetadata.schema.api.data.Retention retention =
        new org.openmetadata.schema.api.data.Retention();
    retention.setPeriod(30);
    retention.setUnit(org.openmetadata.schema.api.data.Retention.Unit.DAY);
    existingSla.setRetention(retention);

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("merge_schema"))
            .withEntity(table.getEntityReference())
            .withDescription("Original description")
            .withSchema(existingSchema)
            .withSla(existingSla)
            .withEntityStatus(EntityStatus.APPROVED);

    DataContract existing = createEntity(request);

    ODCSDataContract odcs = new ODCSDataContract();
    odcs.setApiVersion(ODCSDataContract.OdcsApiVersion.V_3_1_0);
    odcs.setKind(ODCSDataContract.OdcsKind.DATA_CONTRACT);
    odcs.setId(UUID.randomUUID().toString());
    odcs.setName(ns.prefix("merge_schema"));
    odcs.setVersion("1.0.0");
    odcs.setStatus(ODCSDataContract.OdcsStatus.ACTIVE);

    List<ODCSSchemaElement> newSchema = new java.util.ArrayList<>();
    ODCSSchemaElement col1 = new ODCSSchemaElement();
    col1.setName("id");
    col1.setLogicalType(ODCSSchemaElement.LogicalType.INTEGER);
    newSchema.add(col1);

    ODCSSchemaElement col2 = new ODCSSchemaElement();
    col2.setName("email");
    col2.setLogicalType(ODCSSchemaElement.LogicalType.STRING);
    newSchema.add(col2);

    ODCSSchemaElement col3 = new ODCSSchemaElement();
    col3.setName("created_at");
    col3.setLogicalType(ODCSSchemaElement.LogicalType.TIMESTAMP);
    newSchema.add(col3);

    odcs.setSchema(newSchema);

    DataContract merged =
        SdkClients.adminClient()
            .dataContracts()
            .createOrUpdateFromODCS(odcs, table.getId(), "table");

    assertNotNull(merged);
    assertEquals(3, merged.getSchema().size());
    assertEquals("id", merged.getSchema().get(0).getName());
    assertEquals("email", merged.getSchema().get(1).getName());
    assertEquals("created_at", merged.getSchema().get(2).getName());
    assertEquals(ColumnDataType.TIMESTAMP, merged.getSchema().get(2).getDataType());
    assertNotNull(merged.getSla());
    assertEquals(30, merged.getSla().getRetention().getPeriod());
  }

  @Test
  void testExportODCSYamlByFqn(TestNamespace ns) {
    Table table = createTestTable(ns);

    List<Column> schema =
        List.of(
            new Column()
                .withName("id")
                .withDataType(ColumnDataType.BIGINT)
                .withDescription("Primary key"));

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("yaml_fqn_export"))
            .withEntity(table.getEntityReference())
            .withDescription("YAML export by FQN test")
            .withSchema(schema);

    DataContract contract = SdkClients.adminClient().dataContracts().create(request);

    String yamlContent =
        SdkClients.adminClient()
            .dataContracts()
            .exportToODCSYamlByFqn(contract.getFullyQualifiedName());

    assertNotNull(yamlContent);
    assertTrue(yamlContent.contains("apiVersion:"));
    assertTrue(yamlContent.contains("v3.1.0"));
    assertTrue(yamlContent.contains("kind:"));
    assertTrue(yamlContent.contains("DataContract"));
    assertTrue(yamlContent.contains("name:"));
    assertTrue(yamlContent.contains(contract.getName()));
  }

  // ODCS IMPORT -> OPENMETADATA FORMAT RETRIEVAL TESTS

  @Test
  void testImportODCSAndRetrieveAsOpenMetadataFormat(TestNamespace ns) {
    // Create table with columns matching the ODCS schema
    List<Column> tableColumns =
        List.of(
            new Column().withName("id").withDataType(ColumnDataType.BIGINT),
            new Column()
                .withName("email")
                .withDataType(ColumnDataType.VARCHAR)
                .withDataLength(255));
    Table table = createTestTable(ns, tableColumns);

    ODCSDataContract odcs = new ODCSDataContract();
    odcs.setApiVersion(ODCSDataContract.OdcsApiVersion.V_3_1_0);
    odcs.setKind(ODCSDataContract.OdcsKind.DATA_CONTRACT);
    odcs.setId(UUID.randomUUID().toString());
    odcs.setName(ns.prefix("odcs_to_om_basic"));
    odcs.setVersion("1.0.0");
    odcs.setStatus(ODCSDataContract.OdcsStatus.ACTIVE);

    ODCSDescription desc = new ODCSDescription();
    desc.setPurpose("Test ODCS to OpenMetadata conversion");
    desc.setLimitations("Some limitations");
    desc.setUsage("For testing purposes");
    odcs.setDescription(desc);

    List<ODCSSchemaElement> schema = new java.util.ArrayList<>();
    ODCSSchemaElement col1 = new ODCSSchemaElement();
    col1.setName("id");
    col1.setLogicalType(ODCSSchemaElement.LogicalType.INTEGER);
    col1.setPrimaryKey(true);
    col1.setDescription("Primary identifier");
    schema.add(col1);

    ODCSSchemaElement col2 = new ODCSSchemaElement();
    col2.setName("email");
    col2.setLogicalType(ODCSSchemaElement.LogicalType.STRING);
    col2.setRequired(true);
    col2.setDescription("User email address");
    schema.add(col2);

    odcs.setSchema(schema);

    DataContract imported =
        SdkClients.adminClient().dataContracts().importFromODCS(odcs, table.getId(), "table");

    DataContract retrieved =
        SdkClients.adminClient()
            .dataContracts()
            .get(imported.getId().toString(), "schema,sla,security,semantics");

    assertNotNull(retrieved);
    assertEquals(odcs.getName(), retrieved.getName());
    assertEquals(EntityStatus.APPROVED, retrieved.getEntityStatus());
    assertNotNull(retrieved.getDescription());
    assertTrue(retrieved.getDescription().contains("Test ODCS to OpenMetadata conversion"));

    assertNotNull(retrieved.getSchema());
    assertEquals(2, retrieved.getSchema().size());

    Column idCol = retrieved.getSchema().get(0);
    assertEquals("id", idCol.getName());
    assertEquals(ColumnDataType.INT, idCol.getDataType());
    assertEquals("Primary identifier", idCol.getDescription());

    Column emailCol = retrieved.getSchema().get(1);
    assertEquals("email", emailCol.getName());
    // ODCS logicalType STRING maps to ColumnDataType.STRING
    assertEquals(ColumnDataType.STRING, emailCol.getDataType());
    assertEquals("User email address", emailCol.getDescription());
  }

  @Test
  void testImportODCSWithSLAAndRetrieveAsOpenMetadataFormat(TestNamespace ns) {
    Table table = createTestTable(ns);

    ODCSDataContract odcs = new ODCSDataContract();
    odcs.setApiVersion(ODCSDataContract.OdcsApiVersion.V_3_1_0);
    odcs.setKind(ODCSDataContract.OdcsKind.DATA_CONTRACT);
    odcs.setId(UUID.randomUUID().toString());
    odcs.setName(ns.prefix("odcs_to_om_sla"));
    odcs.setVersion("1.0.0");
    odcs.setStatus(ODCSDataContract.OdcsStatus.ACTIVE);

    List<ODCSSlaProperty> slaProperties = new java.util.ArrayList<>();

    ODCSSlaProperty freshness = new ODCSSlaProperty();
    freshness.setProperty("freshness");
    freshness.setValue("24");
    freshness.setUnit("hour");
    slaProperties.add(freshness);

    ODCSSlaProperty retention = new ODCSSlaProperty();
    retention.setProperty("retention");
    retention.setValue("90");
    retention.setUnit("day");
    slaProperties.add(retention);

    ODCSSlaProperty latency = new ODCSSlaProperty();
    latency.setProperty("latency");
    latency.setValue("5");
    latency.setUnit("minute");
    slaProperties.add(latency);

    odcs.setSlaProperties(slaProperties);

    DataContract imported =
        SdkClients.adminClient().dataContracts().importFromODCS(odcs, table.getId(), "table");

    DataContract retrieved =
        SdkClients.adminClient().dataContracts().get(imported.getId().toString(), "sla");

    assertNotNull(retrieved);
    assertNotNull(retrieved.getSla());

    assertNotNull(retrieved.getSla().getRefreshFrequency());
    assertEquals(24, retrieved.getSla().getRefreshFrequency().getInterval());
    assertEquals(
        org.openmetadata.schema.api.data.RefreshFrequency.Unit.HOUR,
        retrieved.getSla().getRefreshFrequency().getUnit());

    assertNotNull(retrieved.getSla().getRetention());
    assertEquals(90, retrieved.getSla().getRetention().getPeriod());
    assertEquals(
        org.openmetadata.schema.api.data.Retention.Unit.DAY,
        retrieved.getSla().getRetention().getUnit());

    assertNotNull(retrieved.getSla().getMaxLatency());
    assertEquals(5, retrieved.getSla().getMaxLatency().getValue());
    assertEquals(
        org.openmetadata.schema.api.data.MaxLatency.Unit.MINUTE,
        retrieved.getSla().getMaxLatency().getUnit());
  }

  @Test
  void testImportODCSYamlWithFullFieldsAndRetrieveAsOpenMetadataFormat(TestNamespace ns) {
    // Create table with columns matching the ODCS schema
    List<Column> tableColumns =
        List.of(
            new Column().withName("id").withDataType(ColumnDataType.BIGINT),
            new Column().withName("created_at").withDataType(ColumnDataType.TIMESTAMP),
            new Column().withName("amount").withDataType(ColumnDataType.DOUBLE),
            new Column().withName("is_active").withDataType(ColumnDataType.BOOLEAN));
    Table table = createTestTable(ns, tableColumns);

    String contractName = ns.prefix("odcs_yaml_full_to_om");

    String yamlContent =
        "apiVersion: v3.1.0\n"
            + "kind: DataContract\n"
            + "id: "
            + UUID.randomUUID()
            + "\n"
            + "name: "
            + contractName
            + "\n"
            + "version: \"2.0.0\"\n"
            + "status: active\n"
            + "description:\n"
            + "  purpose: Full ODCS contract for OpenMetadata conversion test\n"
            + "  limitations: Test limitations\n"
            + "  usage: Testing ODCS to OpenMetadata mapping\n"
            + "schema:\n"
            + "  - name: id\n"
            + "    logicalType: integer\n"
            + "    primaryKey: true\n"
            + "    description: Primary identifier\n"
            + "  - name: created_at\n"
            + "    logicalType: timestamp\n"
            + "    description: Creation timestamp\n"
            + "  - name: amount\n"
            + "    logicalType: number\n"
            + "    description: Transaction amount\n"
            + "  - name: is_active\n"
            + "    logicalType: boolean\n"
            + "    description: Active flag\n"
            + "slaProperties:\n"
            + "  - property: freshness\n"
            + "    value: \"12\"\n"
            + "    unit: hour\n"
            + "  - property: retention\n"
            + "    value: \"365\"\n"
            + "    unit: day\n"
            + "team:\n"
            + "  - username: data_steward\n"
            + "    role: steward\n"
            + "    name: Data Steward\n";

    DataContract imported =
        SdkClients.adminClient()
            .dataContracts()
            .importFromODCSYaml(yamlContent, table.getId(), "table");

    DataContract retrieved =
        SdkClients.adminClient()
            .dataContracts()
            .get(imported.getId().toString(), "schema,sla,security,semantics");

    assertNotNull(retrieved);
    assertEquals(contractName, retrieved.getName());
    assertEquals(EntityStatus.APPROVED, retrieved.getEntityStatus());
    assertNotNull(retrieved.getDescription());
    assertTrue(
        retrieved.getDescription().contains("Full ODCS contract for OpenMetadata conversion test"));

    assertNotNull(retrieved.getSchema());
    assertEquals(4, retrieved.getSchema().size());

    assertEquals("id", retrieved.getSchema().get(0).getName());
    assertEquals(ColumnDataType.INT, retrieved.getSchema().get(0).getDataType());

    assertEquals("created_at", retrieved.getSchema().get(1).getName());
    assertEquals(ColumnDataType.TIMESTAMP, retrieved.getSchema().get(1).getDataType());

    assertEquals("amount", retrieved.getSchema().get(2).getName());
    assertEquals(
        ColumnDataType.NUMBER,
        retrieved.getSchema().get(2).getDataType()); // ODCS "number" maps to NUMBER

    assertEquals("is_active", retrieved.getSchema().get(3).getName());
    assertEquals(ColumnDataType.BOOLEAN, retrieved.getSchema().get(3).getDataType());

    assertNotNull(retrieved.getSla());
    assertNotNull(retrieved.getSla().getRefreshFrequency());
    assertEquals(12, retrieved.getSla().getRefreshFrequency().getInterval());
    assertNotNull(retrieved.getSla().getRetention());
    assertEquals(365, retrieved.getSla().getRetention().getPeriod());
  }

  @Test
  void testImportODCSWithTimezoneAndRetrieveAsOpenMetadataFormat(TestNamespace ns) {
    // Create table with columns matching the ODCS schema
    List<Column> tableColumns =
        List.of(
            new Column().withName("event_time").withDataType(ColumnDataType.TIMESTAMP),
            new Column().withName("start_time").withDataType(ColumnDataType.TIME));
    Table table = createTestTable(ns, tableColumns);

    ODCSDataContract odcs = new ODCSDataContract();
    odcs.setApiVersion(ODCSDataContract.OdcsApiVersion.V_3_1_0);
    odcs.setKind(ODCSDataContract.OdcsKind.DATA_CONTRACT);
    odcs.setId(UUID.randomUUID().toString());
    odcs.setName(ns.prefix("odcs_timezone_to_om"));
    odcs.setVersion("1.0.0");
    odcs.setStatus(ODCSDataContract.OdcsStatus.ACTIVE);

    List<ODCSSchemaElement> schema = new java.util.ArrayList<>();

    ODCSSchemaElement timestampCol = new ODCSSchemaElement();
    timestampCol.setName("event_time");
    timestampCol.setLogicalType(ODCSSchemaElement.LogicalType.TIMESTAMP);
    timestampCol.setDescription("Event timestamp with timezone");

    org.openmetadata.schema.entity.datacontract.odcs.ODCSLogicalTypeOptions options =
        new org.openmetadata.schema.entity.datacontract.odcs.ODCSLogicalTypeOptions();
    options.setTimezone(true);
    options.setDefaultTimezone("America/New_York");
    timestampCol.setLogicalTypeOptions(options);

    schema.add(timestampCol);

    ODCSSchemaElement timeCol = new ODCSSchemaElement();
    timeCol.setName("start_time");
    timeCol.setLogicalType(ODCSSchemaElement.LogicalType.TIME);
    timeCol.setDescription("Start time");
    schema.add(timeCol);

    odcs.setSchema(schema);

    DataContract imported =
        SdkClients.adminClient().dataContracts().importFromODCS(odcs, table.getId(), "table");

    DataContract retrieved =
        SdkClients.adminClient().dataContracts().get(imported.getId().toString(), "schema");

    assertNotNull(retrieved);
    assertNotNull(retrieved.getSchema());
    assertEquals(2, retrieved.getSchema().size());

    Column eventTimeCol = retrieved.getSchema().get(0);
    assertEquals("event_time", eventTimeCol.getName());
    assertEquals(ColumnDataType.TIMESTAMP, eventTimeCol.getDataType());

    Column startTimeCol = retrieved.getSchema().get(1);
    assertEquals("start_time", startTimeCol.getName());
    assertEquals(ColumnDataType.TIME, startTimeCol.getDataType());
  }

  @Test
  void testImportODCSWithDraftStatusAndRetrieveAsOpenMetadataFormat(TestNamespace ns) {
    Table table = createTestTable(ns);

    ODCSDataContract odcs = new ODCSDataContract();
    odcs.setApiVersion(ODCSDataContract.OdcsApiVersion.V_3_1_0);
    odcs.setKind(ODCSDataContract.OdcsKind.DATA_CONTRACT);
    odcs.setId(UUID.randomUUID().toString());
    odcs.setName(ns.prefix("odcs_draft_to_om"));
    odcs.setVersion("1.0.0");
    odcs.setStatus(ODCSDataContract.OdcsStatus.DRAFT);

    DataContract imported =
        SdkClients.adminClient().dataContracts().importFromODCS(odcs, table.getId(), "table");

    DataContract retrieved = SdkClients.adminClient().dataContracts().get(imported.getId());

    assertNotNull(retrieved);
    assertEquals(EntityStatus.DRAFT, retrieved.getEntityStatus());
  }

  @Test
  void testImportODCSV302AndRetrieveAsOpenMetadataFormat(TestNamespace ns) {
    // Create table with columns matching the ODCS schema
    List<Column> tableColumns =
        List.of(
            new Column()
                .withName("legacy_field")
                .withDataType(ColumnDataType.VARCHAR)
                .withDataLength(255));
    Table table = createTestTable(ns, tableColumns);

    ODCSDataContract odcs = new ODCSDataContract();
    odcs.setApiVersion(ODCSDataContract.OdcsApiVersion.V_3_0_2);
    odcs.setKind(ODCSDataContract.OdcsKind.DATA_CONTRACT);
    odcs.setId(UUID.randomUUID().toString());
    odcs.setName(ns.prefix("odcs_v302_to_om"));
    odcs.setVersion("1.0.0");
    odcs.setStatus(ODCSDataContract.OdcsStatus.ACTIVE);

    ODCSDescription desc = new ODCSDescription();
    desc.setPurpose("Testing v3.0.2 backwards compatibility");
    odcs.setDescription(desc);

    List<ODCSSchemaElement> schema = new java.util.ArrayList<>();
    ODCSSchemaElement col1 = new ODCSSchemaElement();
    col1.setName("legacy_field");
    col1.setLogicalType(ODCSSchemaElement.LogicalType.STRING);
    schema.add(col1);
    odcs.setSchema(schema);

    DataContract imported =
        SdkClients.adminClient().dataContracts().importFromODCS(odcs, table.getId(), "table");

    DataContract retrieved =
        SdkClients.adminClient().dataContracts().get(imported.getId().toString(), "schema");

    assertNotNull(retrieved);
    assertEquals(odcs.getName(), retrieved.getName());
    assertNotNull(retrieved.getDescription());
    assertTrue(retrieved.getDescription().contains("Testing v3.0.2 backwards compatibility"));
    assertNotNull(retrieved.getSchema());
    assertEquals(1, retrieved.getSchema().size());
    assertEquals("legacy_field", retrieved.getSchema().get(0).getName());
  }

  // MERGE VS REPLACE MODE TESTS

  @Test
  void testODCSMergeModePreservesIdentity(TestNamespace ns) {
    Table table = createTestTable(ns);

    // Create initial contract with schema
    ODCSDataContract initialOdcs = new ODCSDataContract();
    initialOdcs.setApiVersion(ODCSDataContract.OdcsApiVersion.V_3_1_0);
    initialOdcs.setKind(ODCSDataContract.OdcsKind.DATA_CONTRACT);
    initialOdcs.setId(UUID.randomUUID().toString());
    initialOdcs.setName(ns.prefix("merge_identity_test"));
    initialOdcs.setVersion("1.0.0");
    initialOdcs.setStatus(ODCSDataContract.OdcsStatus.DRAFT);

    ODCSDescription desc = new ODCSDescription();
    desc.setPurpose("Initial description");
    initialOdcs.setDescription(desc);

    List<ODCSSchemaElement> schema = new java.util.ArrayList<>();
    ODCSSchemaElement col = new ODCSSchemaElement();
    col.setName("id");
    col.setLogicalType(ODCSSchemaElement.LogicalType.INTEGER);
    schema.add(col);
    initialOdcs.setSchema(schema);

    DataContract created =
        SdkClients.adminClient()
            .dataContracts()
            .createOrUpdateFromODCS(initialOdcs, table.getId(), "table");

    UUID originalId = created.getId();
    String originalFqn = created.getFullyQualifiedName();
    String originalName = created.getName();

    // Update with merge mode
    ODCSDataContract updateOdcs = new ODCSDataContract();
    updateOdcs.setApiVersion(ODCSDataContract.OdcsApiVersion.V_3_1_0);
    updateOdcs.setKind(ODCSDataContract.OdcsKind.DATA_CONTRACT);
    updateOdcs.setId(UUID.randomUUID().toString());
    updateOdcs.setName(ns.prefix("different_name"));
    updateOdcs.setVersion("2.0.0");
    updateOdcs.setStatus(ODCSDataContract.OdcsStatus.ACTIVE);

    ODCSDescription newDesc = new ODCSDescription();
    newDesc.setPurpose("Updated description via merge");
    updateOdcs.setDescription(newDesc);

    DataContract merged =
        SdkClients.adminClient()
            .dataContracts()
            .createOrUpdateFromODCS(updateOdcs, table.getId(), "table", "merge");

    // Verify ID, FQN, and name are preserved
    assertEquals(originalId, merged.getId());
    assertEquals(originalFqn, merged.getFullyQualifiedName());
    assertEquals(originalName, merged.getName());
    assertEquals(table.getId(), merged.getEntity().getId());

    // Verify other fields are updated
    assertTrue(merged.getDescription().contains("Updated description via merge"));
  }

  @Test
  void testODCSMergeModePreservesExistingFields(TestNamespace ns) {
    Table table = createTestTable(ns);

    // Create initial contract with schema and SLA
    ODCSDataContract initialOdcs = new ODCSDataContract();
    initialOdcs.setApiVersion(ODCSDataContract.OdcsApiVersion.V_3_1_0);
    initialOdcs.setKind(ODCSDataContract.OdcsKind.DATA_CONTRACT);
    initialOdcs.setId(UUID.randomUUID().toString());
    initialOdcs.setName(ns.prefix("merge_preserve_fields"));
    initialOdcs.setVersion("1.0.0");
    initialOdcs.setStatus(ODCSDataContract.OdcsStatus.DRAFT);

    List<ODCSSchemaElement> schema = new java.util.ArrayList<>();
    ODCSSchemaElement col = new ODCSSchemaElement();
    col.setName("id"); // Use column that exists in test table
    col.setLogicalType(ODCSSchemaElement.LogicalType.INTEGER);
    col.setRequired(true);
    schema.add(col);
    initialOdcs.setSchema(schema);

    List<ODCSSlaProperty> slaProps = new java.util.ArrayList<>();
    ODCSSlaProperty freshness = new ODCSSlaProperty();
    freshness.setProperty("freshness");
    freshness.setValue("24");
    freshness.setUnit("hour"); // Use normalized unit value
    slaProps.add(freshness);
    initialOdcs.setSlaProperties(slaProps);

    DataContract created =
        SdkClients.adminClient()
            .dataContracts()
            .createOrUpdateFromODCS(initialOdcs, table.getId(), "table");

    // Update with only description (no schema or SLA)
    ODCSDataContract updateOdcs = new ODCSDataContract();
    updateOdcs.setApiVersion(ODCSDataContract.OdcsApiVersion.V_3_1_0);
    updateOdcs.setKind(ODCSDataContract.OdcsKind.DATA_CONTRACT);
    updateOdcs.setId(UUID.randomUUID().toString());
    updateOdcs.setName(ns.prefix("merge_preserve_fields"));
    updateOdcs.setVersion("1.0.0");
    updateOdcs.setStatus(ODCSDataContract.OdcsStatus.ACTIVE);

    ODCSDescription newDesc = new ODCSDescription();
    newDesc.setPurpose("Updated description only");
    updateOdcs.setDescription(newDesc);

    DataContract merged =
        SdkClients.adminClient()
            .dataContracts()
            .createOrUpdateFromODCS(updateOdcs, table.getId(), "table", "merge");

    DataContract retrieved =
        SdkClients.adminClient().dataContracts().get(merged.getId().toString(), "schema,sla");

    // Verify schema is preserved
    assertNotNull(retrieved.getSchema());
    assertEquals(1, retrieved.getSchema().size());
    assertEquals("id", retrieved.getSchema().get(0).getName());

    // Verify SLA is preserved
    assertNotNull(retrieved.getSla());
    assertNotNull(retrieved.getSla().getRefreshFrequency());
  }

  @Test
  void testODCSReplaceModePreservesIdAndHistory(TestNamespace ns) {
    Table table = createTestTable(ns);

    // Create initial contract with schema and SLA
    ODCSDataContract initialOdcs = new ODCSDataContract();
    initialOdcs.setApiVersion(ODCSDataContract.OdcsApiVersion.V_3_1_0);
    initialOdcs.setKind(ODCSDataContract.OdcsKind.DATA_CONTRACT);
    initialOdcs.setId(UUID.randomUUID().toString());
    initialOdcs.setName(ns.prefix("replace_test"));
    initialOdcs.setVersion("1.0.0");
    initialOdcs.setStatus(ODCSDataContract.OdcsStatus.DRAFT);

    ODCSDescription desc = new ODCSDescription();
    desc.setPurpose("Initial description");
    initialOdcs.setDescription(desc);

    List<ODCSSchemaElement> schema = new java.util.ArrayList<>();
    ODCSSchemaElement col = new ODCSSchemaElement();
    col.setName("name"); // Use column that exists in test table
    col.setLogicalType(ODCSSchemaElement.LogicalType.STRING);
    schema.add(col);
    initialOdcs.setSchema(schema);

    List<ODCSSlaProperty> slaProps = new java.util.ArrayList<>();
    ODCSSlaProperty freshness = new ODCSSlaProperty();
    freshness.setProperty("freshness");
    freshness.setValue("48");
    freshness.setUnit("hour"); // Use normalized unit value
    slaProps.add(freshness);
    initialOdcs.setSlaProperties(slaProps);

    DataContract created =
        SdkClients.adminClient()
            .dataContracts()
            .createOrUpdateFromODCS(initialOdcs, table.getId(), "table");

    UUID originalId = created.getId();
    String originalFqn = created.getFullyQualifiedName();
    String originalName = created.getName();

    // Replace with completely different contract (no schema, no SLA)
    ODCSDataContract replaceOdcs = new ODCSDataContract();
    replaceOdcs.setApiVersion(ODCSDataContract.OdcsApiVersion.V_3_1_0);
    replaceOdcs.setKind(ODCSDataContract.OdcsKind.DATA_CONTRACT);
    replaceOdcs.setId(UUID.randomUUID().toString());
    replaceOdcs.setName(ns.prefix("different_name_replace"));
    replaceOdcs.setVersion("3.0.0");
    replaceOdcs.setStatus(ODCSDataContract.OdcsStatus.ACTIVE);

    ODCSDescription newDesc = new ODCSDescription();
    newDesc.setPurpose("Completely replaced description");
    replaceOdcs.setDescription(newDesc);

    DataContract replaced =
        SdkClients.adminClient()
            .dataContracts()
            .createOrUpdateFromODCS(replaceOdcs, table.getId(), "table", "replace");

    // Verify ID, FQN, name, and entity are preserved
    assertEquals(originalId, replaced.getId());
    assertEquals(originalFqn, replaced.getFullyQualifiedName());
    assertEquals(originalName, replaced.getName());
    assertEquals(table.getId(), replaced.getEntity().getId());

    // Verify description is replaced
    assertTrue(replaced.getDescription().contains("Completely replaced description"));
  }

  @Test
  void testODCSImportWithClassificationPII(TestNamespace ns) {
    // Create table with columns matching the ODCS schema (nested users structure)
    List<Column> childColumns =
        List.of(
            new Column().withName("email").withDataType(ColumnDataType.VARCHAR).withDataLength(255),
            new Column().withName("ssn").withDataType(ColumnDataType.VARCHAR).withDataLength(20),
            new Column()
                .withName("public_id")
                .withDataType(ColumnDataType.VARCHAR)
                .withDataLength(255));
    List<Column> tableColumns =
        List.of(
            new Column()
                .withName("users")
                .withDataType(ColumnDataType.STRUCT)
                .withChildren(childColumns));
    Table table = createTestTable(ns, tableColumns);

    String yamlContent =
        "apiVersion: v3.1.0\n"
            + "kind: DataContract\n"
            + "id: "
            + UUID.randomUUID()
            + "\n"
            + "name: "
            + ns.prefix("classification_pii")
            + "\n"
            + "version: '1.0.0'\n"
            + "status: active\n"
            + "schema:\n"
            + "  - name: users\n"
            + "    properties:\n"
            + "      - name: email\n"
            + "        logicalType: string\n"
            + "        classification: PII\n"
            + "        description: User email address - contains personal information\n"
            + "      - name: ssn\n"
            + "        logicalType: string\n"
            + "        classification: sensitive\n"
            + "        description: Social security number\n"
            + "      - name: public_id\n"
            + "        logicalType: string\n"
            + "        classification: public\n"
            + "        description: Public identifier\n";

    DataContract imported =
        SdkClients.adminClient()
            .dataContracts()
            .importFromODCSYaml(yamlContent, table.getId(), "table");

    assertNotNull(imported);
    assertEquals(ns.prefix("classification_pii"), imported.getName());
  }

  @Test
  void testODCSYamlMergeMode(TestNamespace ns) {
    Table table = createTestTable(ns);

    String initialYaml =
        "apiVersion: v3.1.0\n"
            + "kind: DataContract\n"
            + "id: "
            + UUID.randomUUID()
            + "\n"
            + "name: "
            + ns.prefix("yaml_merge_test")
            + "\n"
            + "version: '1.0.0'\n"
            + "status: draft\n"
            + "description:\n"
            + "  purpose: Initial contract\n"
            + "slaProperties:\n"
            + "  - property: freshness\n"
            + "    value: '12'\n"
            + "    unit: hour\n";

    DataContract created =
        SdkClients.adminClient()
            .dataContracts()
            .createOrUpdateFromODCSYaml(initialYaml, table.getId(), "table");

    UUID originalId = created.getId();
    String originalName = created.getName();

    String updateYaml =
        "apiVersion: v3.1.0\n"
            + "kind: DataContract\n"
            + "id: "
            + UUID.randomUUID()
            + "\n"
            + "name: "
            + ns.prefix("yaml_merge_different_name")
            + "\n"
            + "version: '2.0.0'\n"
            + "status: active\n"
            + "description:\n"
            + "  purpose: Updated via merge mode\n";

    DataContract merged =
        SdkClients.adminClient()
            .dataContracts()
            .createOrUpdateFromODCSYaml(updateYaml, table.getId(), "table", "merge");

    // Verify ID and name preserved
    assertEquals(originalId, merged.getId());
    assertEquals(originalName, merged.getName());

    // Verify description updated
    assertTrue(merged.getDescription().contains("Updated via merge mode"));

    DataContract retrieved =
        SdkClients.adminClient().dataContracts().get(merged.getId().toString(), "sla");

    // Verify SLA preserved (not in update YAML)
    assertNotNull(retrieved.getSla());
    assertNotNull(retrieved.getSla().getRefreshFrequency());
  }

  @Test
  void testODCSYamlReplaceMode(TestNamespace ns) {
    Table table = createTestTable(ns);

    String initialYaml =
        "apiVersion: v3.1.0\n"
            + "kind: DataContract\n"
            + "id: "
            + UUID.randomUUID()
            + "\n"
            + "name: "
            + ns.prefix("yaml_replace_test")
            + "\n"
            + "version: '1.0.0'\n"
            + "status: draft\n"
            + "description:\n"
            + "  purpose: Initial contract\n"
            + "slaProperties:\n"
            + "  - property: freshness\n"
            + "    value: '12'\n"
            + "    unit: hours\n"
            + "schema:\n"
            + "  - name: name\n"
            + "    logicalType: string\n";

    DataContract created =
        SdkClients.adminClient()
            .dataContracts()
            .createOrUpdateFromODCSYaml(initialYaml, table.getId(), "table");

    UUID originalId = created.getId();
    String originalName = created.getName();

    String replaceYaml =
        "apiVersion: v3.1.0\n"
            + "kind: DataContract\n"
            + "id: "
            + UUID.randomUUID()
            + "\n"
            + "name: "
            + ns.prefix("yaml_replace_different_name")
            + "\n"
            + "version: '3.0.0'\n"
            + "status: active\n"
            + "description:\n"
            + "  purpose: Completely replaced via replace mode\n";

    DataContract replaced =
        SdkClients.adminClient()
            .dataContracts()
            .createOrUpdateFromODCSYaml(replaceYaml, table.getId(), "table", "replace");

    // Verify ID and name preserved
    assertEquals(originalId, replaced.getId());
    assertEquals(originalName, replaced.getName());

    // Verify description replaced
    assertTrue(replaced.getDescription().contains("Completely replaced via replace mode"));
  }

  /** Replace mode clears what the new document leaves out: here, the first import's SLA. */
  @Test
  void testODCSYamlReplaceModeDropsTheSla(TestNamespace ns) {
    Table table = createTestTable(ns);
    String withSla =
        "apiVersion: v3.1.0\n"
            + "kind: DataContract\n"
            + "id: sla-contract\n"
            + "name: "
            + ns.prefix("yaml_replace_sla")
            + "\n"
            + "version: '1.0.0'\n"
            + "status: active\n"
            + "slaProperties:\n"
            + "  - property: freshness\n"
            + "    value: '24'\n"
            + "    unit: hour\n";
    DataContract created =
        SdkClients.adminClient()
            .dataContracts()
            .createOrUpdateFromODCSYaml(withSla, table.getId(), "table");
    assertNotNull(
        SdkClients.adminClient().dataContracts().get(created.getId().toString(), "sla").getSla());

    String withoutSla =
        "apiVersion: v3.1.0\n"
            + "kind: DataContract\n"
            + "id: replace-contract\n"
            + "name: Replaced Contract\n"
            + "version: '3.0.0'\n"
            + "status: active\n"
            + "description:\n"
            + "  purpose: Completely replaced via replace mode\n";
    DataContract replaced =
        SdkClients.adminClient()
            .dataContracts()
            .createOrUpdateFromODCSYaml(withoutSla, table.getId(), "table", "replace");

    assertEquals(created.getId(), replaced.getId());
    assertNull(
        SdkClients.adminClient().dataContracts().get(created.getId().toString(), "sla").getSla());
  }

  @Test
  void testODCSImportWithVariousClassifications(TestNamespace ns) {
    // Create table with columns matching the ODCS schema (nested data structure)
    List<Column> childColumns =
        List.of(
            new Column()
                .withName("field_pii")
                .withDataType(ColumnDataType.VARCHAR)
                .withDataLength(255),
            new Column()
                .withName("field_public")
                .withDataType(ColumnDataType.VARCHAR)
                .withDataLength(255),
            new Column()
                .withName("field_internal")
                .withDataType(ColumnDataType.VARCHAR)
                .withDataLength(255),
            new Column()
                .withName("field_confidential")
                .withDataType(ColumnDataType.VARCHAR)
                .withDataLength(255),
            new Column()
                .withName("field_restricted")
                .withDataType(ColumnDataType.VARCHAR)
                .withDataLength(255),
            new Column()
                .withName("field_sensitive")
                .withDataType(ColumnDataType.VARCHAR)
                .withDataLength(255),
            new Column()
                .withName("field_custom")
                .withDataType(ColumnDataType.VARCHAR)
                .withDataLength(255));
    List<Column> tableColumns =
        List.of(
            new Column()
                .withName("data")
                .withDataType(ColumnDataType.STRUCT)
                .withChildren(childColumns));
    Table table = createTestTable(ns, tableColumns);

    String yamlContent =
        "apiVersion: v3.1.0\n"
            + "kind: DataContract\n"
            + "id: "
            + UUID.randomUUID()
            + "\n"
            + "name: "
            + ns.prefix("various_classifications")
            + "\n"
            + "version: '1.0.0'\n"
            + "status: active\n"
            + "schema:\n"
            + "  - name: data\n"
            + "    properties:\n"
            + "      - name: field_pii\n"
            + "        logicalType: string\n"
            + "        classification: PII\n"
            + "      - name: field_public\n"
            + "        logicalType: string\n"
            + "        classification: public\n"
            + "      - name: field_internal\n"
            + "        logicalType: string\n"
            + "        classification: internal\n"
            + "      - name: field_confidential\n"
            + "        logicalType: string\n"
            + "        classification: confidential\n"
            + "      - name: field_restricted\n"
            + "        logicalType: string\n"
            + "        classification: restricted\n"
            + "      - name: field_sensitive\n"
            + "        logicalType: string\n"
            + "        classification: sensitive\n"
            + "      - name: field_custom\n"
            + "        logicalType: string\n"
            + "        classification: CustomClassification\n";

    DataContract imported =
        SdkClients.adminClient()
            .dataContracts()
            .importFromODCSYaml(yamlContent, table.getId(), "table");

    assertNotNull(imported);
    assertEquals(ns.prefix("various_classifications"), imported.getName());
  }

  @Test
  void testODCSImportFullV310Features(TestNamespace ns) {
    // Create table with columns matching the ODCS schema (nested events structure)
    List<Column> childColumns =
        List.of(
            new Column().withName("id").withDataType(ColumnDataType.INT),
            new Column().withName("event_time").withDataType(ColumnDataType.TIMESTAMP),
            new Column().withName("duration").withDataType(ColumnDataType.TIME),
            new Column()
                .withName("user_email")
                .withDataType(ColumnDataType.VARCHAR)
                .withDataLength(255));
    List<Column> tableColumns =
        List.of(
            new Column()
                .withName("events")
                .withDataType(ColumnDataType.STRUCT)
                .withChildren(childColumns));
    Table table = createTestTable(ns, tableColumns);

    String yamlContent =
        "apiVersion: v3.1.0\n"
            + "kind: DataContract\n"
            + "id: "
            + UUID.randomUUID()
            + "\n"
            + "name: "
            + ns.prefix("full_v310")
            + "\n"
            + "version: '1.0.0'\n"
            + "status: active\n"
            + "description:\n"
            + "  purpose: Full v3.1.0 test contract\n"
            + "  limitations: Test only\n"
            + "  usage: Integration testing\n"
            + "schema:\n"
            + "  - name: events\n"
            + "    properties:\n"
            + "      - name: id\n"
            + "        logicalType: integer\n"
            + "        primaryKey: true\n"
            + "        required: true\n"
            + "      - name: event_time\n"
            + "        logicalType: timestamp\n"
            + "        logicalTypeOptions:\n"
            + "          timezone: true\n"
            + "          defaultTimezone: America/New_York\n"
            + "      - name: duration\n"
            + "        logicalType: time\n"
            + "      - name: user_email\n"
            + "        logicalType: string\n"
            + "        classification: PII\n"
            + "        required: true\n"
            + "slaProperties:\n"
            + "  - property: freshness\n"
            + "    value: '1'\n"
            + "    unit: hours\n"
            + "  - property: latency\n"
            + "    value: '30'\n"
            + "    unit: minute\n"
            + "  - property: retention\n"
            + "    value: '90'\n"
            + "    unit: days\n"
            + "roles:\n"
            + "  - role: DataReader\n"
            + "    description: Read-only access\n"
            + "    access: read\n"
            + "  - role: DataWriter\n"
            + "    description: Write access\n"
            + "    access: readWrite\n"
            + "team:\n"
            + "  - username: owner\n"
            + "    role: owner\n"
            + "  - username: developer\n"
            + "    role: developer\n";

    DataContract imported =
        SdkClients.adminClient()
            .dataContracts()
            .importFromODCSYaml(yamlContent, table.getId(), "table");

    assertNotNull(imported);
    assertEquals(ns.prefix("full_v310"), imported.getName());

    DataContract retrieved =
        SdkClients.adminClient().dataContracts().get(imported.getId().toString(), "schema,sla");

    // Verify various fields were imported
    assertNotNull(retrieved.getDescription());
    assertTrue(retrieved.getDescription().contains("Full v3.1.0 test contract"));

    // Verify SLA
    assertNotNull(retrieved.getSla());
    assertNotNull(retrieved.getSla().getRefreshFrequency());
    assertNotNull(retrieved.getSla().getMaxLatency());
    assertNotNull(retrieved.getSla().getRetention());

    // Verify schema
    assertNotNull(retrieved.getSchema());
    assertFalse(retrieved.getSchema().isEmpty());
  }

  // ==================== ODCS Validation Endpoint Tests ====================

  @Test
  void testValidateODCSYamlValidSchema(TestNamespace ns) {
    // Create table with columns matching the ODCS schema
    Table table =
        createTestTable(
            ns,
            List.of(
                new Column().withName("id").withDataType(ColumnDataType.INT),
                new Column()
                    .withName("name")
                    .withDataType(ColumnDataType.VARCHAR)
                    .withDataLength(255),
                new Column()
                    .withName("email")
                    .withDataType(ColumnDataType.VARCHAR)
                    .withDataLength(255)));

    String yamlContent =
        "apiVersion: v3.1.0\n"
            + "kind: DataContract\n"
            + "id: "
            + ns.prefix("validate_valid")
            + "\n"
            + "name: "
            + ns.prefix("validate_valid")
            + "\n"
            + "version: '1.0.0'\n"
            + "status: active\n"
            + "schema:\n"
            + "  - name: id\n"
            + "    logicalType: integer\n"
            + "  - name: name\n"
            + "    logicalType: string\n";

    ContractValidation validation =
        SdkClients.adminClient()
            .dataContracts()
            .validateODCSYaml(yamlContent, table.getId(), "table");

    assertNotNull(validation);
    assertTrue(validation.getValid());
    assertNotNull(validation.getSchemaValidation());
    assertEquals(2, validation.getSchemaValidation().getTotal());
    assertEquals(2, validation.getSchemaValidation().getPassed());
    assertEquals(0, validation.getSchemaValidation().getFailed());
    assertTrue(
        validation.getSchemaValidation().getFailedFields() == null
            || validation.getSchemaValidation().getFailedFields().isEmpty());
  }

  @Test
  void testValidateODCSYamlInvalidSchema(TestNamespace ns) {
    // Create table with columns that DON'T match the ODCS schema
    Table table =
        createTestTable(
            ns,
            List.of(
                new Column().withName("id").withDataType(ColumnDataType.INT),
                new Column()
                    .withName("name")
                    .withDataType(ColumnDataType.VARCHAR)
                    .withDataLength(255)));

    // Schema refers to columns that don't exist in the table
    String yamlContent =
        "apiVersion: v3.1.0\n"
            + "kind: DataContract\n"
            + "id: "
            + ns.prefix("validate_invalid")
            + "\n"
            + "name: "
            + ns.prefix("validate_invalid")
            + "\n"
            + "version: '1.0.0'\n"
            + "status: active\n"
            + "schema:\n"
            + "  - name: customer_id\n"
            + "    logicalType: integer\n"
            + "  - name: order_total\n"
            + "    logicalType: number\n";

    ContractValidation validation =
        SdkClients.adminClient()
            .dataContracts()
            .validateODCSYaml(yamlContent, table.getId(), "table");

    assertNotNull(validation);
    assertFalse(validation.getValid());
    assertNotNull(validation.getSchemaValidation());
    assertEquals(2, validation.getSchemaValidation().getTotal());
    assertEquals(0, validation.getSchemaValidation().getPassed());
    assertEquals(2, validation.getSchemaValidation().getFailed());
    assertNotNull(validation.getSchemaValidation().getFailedFields());
    assertEquals(2, validation.getSchemaValidation().getFailedFields().size());
    assertTrue(validation.getSchemaValidation().getFailedFields().contains("customer_id"));
    assertTrue(validation.getSchemaValidation().getFailedFields().contains("order_total"));
  }

  @Test
  void testValidateODCSYamlPartiallyValidSchema(TestNamespace ns) {
    // Create table with some matching columns
    Table table =
        createTestTable(
            ns,
            List.of(
                new Column().withName("id").withDataType(ColumnDataType.INT),
                new Column()
                    .withName("name")
                    .withDataType(ColumnDataType.VARCHAR)
                    .withDataLength(255),
                new Column()
                    .withName("email")
                    .withDataType(ColumnDataType.VARCHAR)
                    .withDataLength(255)));

    // Schema has some valid and some invalid columns
    String yamlContent =
        "apiVersion: v3.1.0\n"
            + "kind: DataContract\n"
            + "id: "
            + ns.prefix("validate_partial")
            + "\n"
            + "name: "
            + ns.prefix("validate_partial")
            + "\n"
            + "version: '1.0.0'\n"
            + "status: active\n"
            + "schema:\n"
            + "  - name: id\n"
            + "    logicalType: integer\n"
            + "  - name: name\n"
            + "    logicalType: string\n"
            + "  - name: nonexistent_field\n"
            + "    logicalType: string\n";

    ContractValidation validation =
        SdkClients.adminClient()
            .dataContracts()
            .validateODCSYaml(yamlContent, table.getId(), "table");

    assertNotNull(validation);
    assertFalse(validation.getValid());
    assertNotNull(validation.getSchemaValidation());
    assertEquals(3, validation.getSchemaValidation().getTotal());
    assertEquals(2, validation.getSchemaValidation().getPassed());
    assertEquals(1, validation.getSchemaValidation().getFailed());
    assertNotNull(validation.getSchemaValidation().getFailedFields());
    assertEquals(1, validation.getSchemaValidation().getFailedFields().size());
    assertTrue(validation.getSchemaValidation().getFailedFields().contains("nonexistent_field"));
  }

  @Test
  void testValidateODCSYamlNoSchema(TestNamespace ns) {
    Table table = createTestTable(ns);

    // Contract without schema section
    String yamlContent =
        "apiVersion: v3.1.0\n"
            + "kind: DataContract\n"
            + "id: "
            + ns.prefix("validate_no_schema")
            + "\n"
            + "name: "
            + ns.prefix("validate_no_schema")
            + "\n"
            + "version: '1.0.0'\n"
            + "status: active\n";

    ContractValidation validation =
        SdkClients.adminClient()
            .dataContracts()
            .validateODCSYaml(yamlContent, table.getId(), "table");

    assertNotNull(validation);
    assertTrue(validation.getValid());
    assertNotNull(validation.getSchemaValidation());
    assertEquals(0, validation.getSchemaValidation().getTotal());
    assertEquals(0, validation.getSchemaValidation().getPassed());
    assertEquals(0, validation.getSchemaValidation().getFailed());
  }

  @Test
  void testValidateODCSYamlInvalidYamlSyntax(TestNamespace ns) {
    Table table = createTestTable(ns);

    // Invalid YAML syntax
    String invalidYaml = "apiVersion: v3.1.0\n  invalid yaml: [\n";

    assertThrows(
        OpenMetadataException.class,
        () ->
            SdkClients.adminClient()
                .dataContracts()
                .validateODCSYaml(invalidYaml, table.getId(), "table"),
        "Validation should fail for invalid YAML syntax");
  }

  @Test
  void testValidateODCSYamlMissingRequiredFields(TestNamespace ns) {
    Table table = createTestTable(ns);

    // Missing required 'status' field
    String yamlContent =
        "apiVersion: v3.1.0\n" + "kind: DataContract\n" + "id: test\n" + "version: '1.0.0'\n";

    ContractValidation validation =
        SdkClients.adminClient()
            .dataContracts()
            .validateODCSYaml(yamlContent, table.getId(), "table");

    assertFalse(validation.getValid(), "Validation should fail for missing required fields");
    ODCSImportIssue blocking = validation.getOdcsImportReport().getIssues().getFirst();
    assertEquals(ODCSImportIssueSeverity.BLOCKING, blocking.getSeverity());
    assertEquals("status", blocking.getField());
  }

  @Test
  void testValidateODCSYamlValidationDoesNotCreateContract(TestNamespace ns) {
    Table table =
        createTestTable(ns, List.of(new Column().withName("id").withDataType(ColumnDataType.INT)));

    String yamlContent =
        "apiVersion: v3.1.0\n"
            + "kind: DataContract\n"
            + "id: "
            + ns.prefix("validate_no_create")
            + "\n"
            + "name: "
            + ns.prefix("validate_no_create")
            + "\n"
            + "version: '1.0.0'\n"
            + "status: active\n"
            + "schema:\n"
            + "  - name: id\n"
            + "    logicalType: integer\n";

    // Call validation endpoint
    ContractValidation validation =
        SdkClients.adminClient()
            .dataContracts()
            .validateODCSYaml(yamlContent, table.getId(), "table");

    assertNotNull(validation);
    assertTrue(validation.getValid());
    assertNotNull(validation.getSchemaValidation());
    assertEquals(1, validation.getSchemaValidation().getTotal());
    assertEquals(1, validation.getSchemaValidation().getPassed());

    // Verify that no contract was created
    assertThrows(
        OpenMetadataException.class,
        () -> SdkClients.adminClient().dataContracts().getByEntityId(table.getId(), "table"),
        "Contract should not exist after validation-only call");
  }

  // ===================================================================
  // ODCS QUALITY RULES TESTS (v3.1.0 Feature)
  // ===================================================================

  @Test
  void testImportODCSWithQualityRules(TestNamespace ns) {
    Table table = createTestTable(ns);

    ODCSDataContract odcs = new ODCSDataContract();
    odcs.setApiVersion(ODCSDataContract.OdcsApiVersion.V_3_1_0);
    odcs.setKind(ODCSDataContract.OdcsKind.DATA_CONTRACT);
    odcs.setId(UUID.randomUUID().toString());
    odcs.setName(ns.prefix("quality_rules_import"));
    odcs.setVersion("1.0.0");
    odcs.setStatus(ODCSDataContract.OdcsStatus.ACTIVE);

    // Add quality rules
    java.util.List<ODCSQualityRule> qualityRules = new java.util.ArrayList<>();

    ODCSQualityRule sqlRule = new ODCSQualityRule();
    sqlRule.setType(ODCSQualityRule.Type.SQL);
    sqlRule.setName("check_positive_values");
    sqlRule.setDescription("Ensure all values are positive");
    sqlRule.setQuery("SELECT COUNT(*) FROM table WHERE value < 0");
    sqlRule.setDimension(ODCSQualityRule.Dimension.ACCURACY);
    qualityRules.add(sqlRule);

    ODCSQualityRule libraryRule = new ODCSQualityRule();
    libraryRule.setType(ODCSQualityRule.Type.LIBRARY);
    libraryRule.setMetric(ODCSQualityRule.OdcsQualityMetric.NULL_VALUES);
    libraryRule.setColumn("id");
    libraryRule.setDescription("Check for null values in id column");
    qualityRules.add(libraryRule);

    odcs.setQuality(qualityRules);

    DataContract imported =
        SdkClients.adminClient().dataContracts().importFromODCS(odcs, table.getId(), "table");

    assertNotNull(imported);
    assertNotNull(imported.getOdcsQualityRules());
    assertEquals(2, imported.getOdcsQualityRules().size());

    ODCSQualityRule importedSqlRule = imported.getOdcsQualityRules().get(0);
    assertEquals(ODCSQualityRule.Type.SQL, importedSqlRule.getType());
    assertEquals("check_positive_values", importedSqlRule.getName());
    assertEquals("SELECT COUNT(*) FROM table WHERE value < 0", importedSqlRule.getQuery());
    assertEquals(ODCSQualityRule.Dimension.ACCURACY, importedSqlRule.getDimension());

    ODCSQualityRule importedLibraryRule = imported.getOdcsQualityRules().get(1);
    assertEquals(ODCSQualityRule.Type.LIBRARY, importedLibraryRule.getType());
    assertEquals(ODCSQualityRule.OdcsQualityMetric.NULL_VALUES, importedLibraryRule.getMetric());
    assertEquals("id", importedLibraryRule.getColumn());
  }

  @Test
  void testExportODCSWithQualityRules(TestNamespace ns) {
    Table table = createTestTable(ns);

    // Create contract with quality rules
    java.util.List<ODCSQualityRule> qualityRules = new java.util.ArrayList<>();

    ODCSQualityRule rule = new ODCSQualityRule();
    rule.setType(ODCSQualityRule.Type.LIBRARY);
    rule.setMetric(ODCSQualityRule.OdcsQualityMetric.ROW_COUNT);
    rule.setDescription("Check row count");
    rule.setMustBeGreaterThan(0.0);
    qualityRules.add(rule);

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("quality_rules_export"))
            .withEntity(table.getEntityReference())
            .withDescription("Contract with quality rules for export test")
            .withOdcsQualityRules(qualityRules);

    DataContract contract = createEntity(request);

    ODCSDataContract odcs = SdkClients.adminClient().dataContracts().exportToODCS(contract.getId());

    assertNotNull(odcs);
    assertNull(odcs.getQuality());
    assertEquals(1, exportedQualityRules(odcs).size());

    ODCSQualityRule exportedRule = exportedQualityRules(odcs).get(0);
    assertEquals(ODCSQualityRule.Type.LIBRARY, exportedRule.getType());
    assertEquals(ODCSQualityRule.OdcsQualityMetric.ROW_COUNT, exportedRule.getMetric());
    assertEquals(0.0, exportedRule.getMustBeGreaterThan());
  }

  @Test
  void testQualityRulesRoundTrip(TestNamespace ns) {
    Table table = createTestTable(ns);

    // Create ODCS contract with various quality rule types
    ODCSDataContract odcs = new ODCSDataContract();
    odcs.setApiVersion(ODCSDataContract.OdcsApiVersion.V_3_1_0);
    odcs.setKind(ODCSDataContract.OdcsKind.DATA_CONTRACT);
    odcs.setId(UUID.randomUUID().toString());
    odcs.setName(ns.prefix("quality_roundtrip"));
    odcs.setVersion("1.0.0");
    odcs.setStatus(ODCSDataContract.OdcsStatus.ACTIVE);

    java.util.List<ODCSQualityRule> qualityRules = new java.util.ArrayList<>();

    // SQL rule
    ODCSQualityRule sqlRule = new ODCSQualityRule();
    sqlRule.setType(ODCSQualityRule.Type.SQL);
    sqlRule.setName("data_freshness_check");
    sqlRule.setQuery("SELECT MAX(updated_at) FROM data");
    sqlRule.setDimension(ODCSQualityRule.Dimension.TIMELINESS);
    sqlRule.setSeverity("critical");
    sqlRule.setMustBeGreaterThan(0.0);
    qualityRules.add(sqlRule);

    // Library rule with metric
    ODCSQualityRule libraryRule = new ODCSQualityRule();
    libraryRule.setType(ODCSQualityRule.Type.LIBRARY);
    libraryRule.setMetric(ODCSQualityRule.OdcsQualityMetric.DUPLICATE_VALUES);
    libraryRule.setColumn("email");
    libraryRule.setMustBe(0.0);
    libraryRule.setDimension(ODCSQualityRule.Dimension.UNIQUENESS);
    qualityRules.add(libraryRule);

    // Custom rule
    ODCSQualityRule customRule = new ODCSQualityRule();
    customRule.setType(ODCSQualityRule.Type.CUSTOM);
    customRule.setEngine("great_expectations");
    customRule.setImplementation("{\"expectation_type\": \"expect_column_values_to_be_unique\"}");
    qualityRules.add(customRule);

    odcs.setQuality(qualityRules);

    // Import
    DataContract imported =
        SdkClients.adminClient().dataContracts().importFromODCS(odcs, table.getId(), "table");
    assertNotNull(imported.getOdcsQualityRules());
    assertEquals(3, imported.getOdcsQualityRules().size());

    // Export and verify round-trip preservation
    ODCSDataContract exported =
        SdkClients.adminClient().dataContracts().exportToODCS(imported.getId());

    assertNull(exported.getQuality());
    assertEquals(3, exportedQualityRules(exported).size());

    // Verify SQL rule
    ODCSQualityRule exportedSqlRule =
        exportedQualityRules(exported).stream()
            .filter(r -> r.getType() == ODCSQualityRule.Type.SQL)
            .findFirst()
            .orElseThrow();
    assertEquals("data_freshness_check", exportedSqlRule.getName());
    assertEquals("SELECT MAX(updated_at) FROM data", exportedSqlRule.getQuery());
    assertEquals(ODCSQualityRule.Dimension.TIMELINESS, exportedSqlRule.getDimension());

    // Verify library rule
    ODCSQualityRule exportedLibraryRule =
        exportedQualityRules(exported).stream()
            .filter(r -> r.getType() == ODCSQualityRule.Type.LIBRARY)
            .findFirst()
            .orElseThrow();
    assertEquals(
        ODCSQualityRule.OdcsQualityMetric.DUPLICATE_VALUES, exportedLibraryRule.getMetric());
    assertNull(exportedLibraryRule.getColumn());
    assertEquals(
        ODCSQualityRule.OdcsQualityMetric.DUPLICATE_VALUES,
        findExportedProperty(exported, "email").getQuality().getFirst().getMetric());

    // Verify custom rule
    ODCSQualityRule exportedCustomRule =
        exportedQualityRules(exported).stream()
            .filter(r -> r.getType() == ODCSQualityRule.Type.CUSTOM)
            .findFirst()
            .orElseThrow();
    assertEquals("great_expectations", exportedCustomRule.getEngine());
  }

  @Test
  void testMergeModePreservesQualityRules(TestNamespace ns) {
    Table table = createTestTable(ns);

    // Create initial contract with quality rules
    ODCSDataContract initialOdcs = new ODCSDataContract();
    initialOdcs.setApiVersion(ODCSDataContract.OdcsApiVersion.V_3_1_0);
    initialOdcs.setKind(ODCSDataContract.OdcsKind.DATA_CONTRACT);
    initialOdcs.setId(UUID.randomUUID().toString());
    initialOdcs.setName(ns.prefix("merge_quality"));
    initialOdcs.setVersion("1.0.0");
    initialOdcs.setStatus(ODCSDataContract.OdcsStatus.DRAFT);

    java.util.List<ODCSQualityRule> initialRules = new java.util.ArrayList<>();
    ODCSQualityRule rule = new ODCSQualityRule();
    rule.setType(ODCSQualityRule.Type.LIBRARY);
    rule.setMetric(ODCSQualityRule.OdcsQualityMetric.NULL_VALUES);
    rule.setColumn("id");
    initialRules.add(rule);
    initialOdcs.setQuality(initialRules);

    DataContract created =
        SdkClients.adminClient()
            .dataContracts()
            .createOrUpdateFromODCS(initialOdcs, table.getId(), "table");

    assertNotNull(created.getOdcsQualityRules());
    assertEquals(1, created.getOdcsQualityRules().size());

    // Merge with update that has no quality rules
    ODCSDataContract updateOdcs = new ODCSDataContract();
    updateOdcs.setApiVersion(ODCSDataContract.OdcsApiVersion.V_3_1_0);
    updateOdcs.setKind(ODCSDataContract.OdcsKind.DATA_CONTRACT);
    updateOdcs.setId(UUID.randomUUID().toString());
    updateOdcs.setName(ns.prefix("merge_quality"));
    updateOdcs.setVersion("2.0.0");
    updateOdcs.setStatus(ODCSDataContract.OdcsStatus.ACTIVE);

    ODCSDescription desc = new ODCSDescription();
    desc.setPurpose("Updated description");
    updateOdcs.setDescription(desc);

    DataContract merged =
        SdkClients.adminClient()
            .dataContracts()
            .createOrUpdateFromODCS(updateOdcs, table.getId(), "table", "merge");

    // Quality rules should be preserved from original
    assertNotNull(merged.getOdcsQualityRules());
    assertEquals(1, merged.getOdcsQualityRules().size());
    assertEquals(
        ODCSQualityRule.OdcsQualityMetric.NULL_VALUES,
        merged.getOdcsQualityRules().get(0).getMetric());
  }

  @Test
  void testReplaceModeReplacesQualityRules(TestNamespace ns) {
    Table table = createTestTable(ns);

    // Create initial contract with quality rules
    ODCSDataContract initialOdcs = new ODCSDataContract();
    initialOdcs.setApiVersion(ODCSDataContract.OdcsApiVersion.V_3_1_0);
    initialOdcs.setKind(ODCSDataContract.OdcsKind.DATA_CONTRACT);
    initialOdcs.setId(UUID.randomUUID().toString());
    initialOdcs.setName(ns.prefix("replace_quality"));
    initialOdcs.setVersion("1.0.0");
    initialOdcs.setStatus(ODCSDataContract.OdcsStatus.DRAFT);

    java.util.List<ODCSQualityRule> initialRules = new java.util.ArrayList<>();
    ODCSQualityRule rule1 = new ODCSQualityRule();
    rule1.setType(ODCSQualityRule.Type.LIBRARY);
    rule1.setMetric(ODCSQualityRule.OdcsQualityMetric.NULL_VALUES);
    initialRules.add(rule1);
    ODCSQualityRule rule2 = new ODCSQualityRule();
    rule2.setType(ODCSQualityRule.Type.SQL);
    rule2.setQuery("SELECT 1");
    initialRules.add(rule2);
    initialOdcs.setQuality(initialRules);

    DataContract created =
        SdkClients.adminClient()
            .dataContracts()
            .createOrUpdateFromODCS(initialOdcs, table.getId(), "table");

    assertEquals(2, created.getOdcsQualityRules().size());

    // Replace with contract that has no quality rules
    ODCSDataContract replaceOdcs = new ODCSDataContract();
    replaceOdcs.setApiVersion(ODCSDataContract.OdcsApiVersion.V_3_1_0);
    replaceOdcs.setKind(ODCSDataContract.OdcsKind.DATA_CONTRACT);
    replaceOdcs.setId(UUID.randomUUID().toString());
    replaceOdcs.setName(ns.prefix("replace_quality"));
    replaceOdcs.setVersion("2.0.0");
    replaceOdcs.setStatus(ODCSDataContract.OdcsStatus.ACTIVE);

    DataContract replaced =
        SdkClients.adminClient()
            .dataContracts()
            .createOrUpdateFromODCS(replaceOdcs, table.getId(), "table", "replace");

    // Quality rules should be replaced (null since new contract has none)
    assertTrue(replaced.getOdcsQualityRules() == null || replaced.getOdcsQualityRules().isEmpty());
  }

  @Test
  void testImportODCSYamlWithQualityRules(TestNamespace ns) {
    Table table = createTestTable(ns);

    String yamlContent =
        "apiVersion: v3.1.0\n"
            + "kind: DataContract\n"
            + "id: "
            + UUID.randomUUID()
            + "\n"
            + "name: "
            + ns.prefix("yaml_quality")
            + "\n"
            + "version: '1.0.0'\n"
            + "status: active\n"
            + "quality:\n"
            + "  - type: sql\n"
            + "    name: freshness_check\n"
            + "    query: SELECT MAX(updated_at) FROM orders\n"
            + "    dimension: timeliness\n"
            + "  - type: library\n"
            + "    metric: nullValues\n"
            + "    column: customer_id\n"
            + "    description: Customer ID must not be null\n";

    DataContract imported =
        SdkClients.adminClient()
            .dataContracts()
            .importFromODCSYaml(yamlContent, table.getId(), "table");

    assertNotNull(imported);
    assertNotNull(imported.getOdcsQualityRules());
    assertEquals(2, imported.getOdcsQualityRules().size());

    // Verify SQL rule
    ODCSQualityRule sqlRule =
        imported.getOdcsQualityRules().stream()
            .filter(r -> r.getType() == ODCSQualityRule.Type.SQL)
            .findFirst()
            .orElseThrow();
    assertEquals("freshness_check", sqlRule.getName());
    assertEquals("SELECT MAX(updated_at) FROM orders", sqlRule.getQuery());

    // Verify library rule
    ODCSQualityRule libraryRule =
        imported.getOdcsQualityRules().stream()
            .filter(r -> r.getType() == ODCSQualityRule.Type.LIBRARY)
            .findFirst()
            .orElseThrow();
    assertEquals(ODCSQualityRule.OdcsQualityMetric.NULL_VALUES, libraryRule.getMetric());
    assertEquals("customer_id", libraryRule.getColumn());
  }

  @Test
  void testQualityRulesWithSchedule(TestNamespace ns) {
    Table table = createTestTable(ns);

    ODCSDataContract odcs = new ODCSDataContract();
    odcs.setApiVersion(ODCSDataContract.OdcsApiVersion.V_3_1_0);
    odcs.setKind(ODCSDataContract.OdcsKind.DATA_CONTRACT);
    odcs.setId(UUID.randomUUID().toString());
    odcs.setName(ns.prefix("quality_schedule"));
    odcs.setVersion("1.0.0");
    odcs.setStatus(ODCSDataContract.OdcsStatus.ACTIVE);

    java.util.List<ODCSQualityRule> qualityRules = new java.util.ArrayList<>();
    ODCSQualityRule rule = new ODCSQualityRule();
    rule.setType(ODCSQualityRule.Type.LIBRARY);
    rule.setMetric(ODCSQualityRule.OdcsQualityMetric.ROW_COUNT);
    rule.setMustBeGreaterThan(0.0);
    rule.setScheduler("cron");
    rule.setSchedule("0 0 * * *");
    qualityRules.add(rule);

    odcs.setQuality(qualityRules);

    DataContract imported =
        SdkClients.adminClient().dataContracts().importFromODCS(odcs, table.getId(), "table");

    assertNotNull(imported.getOdcsQualityRules());
    assertEquals(1, imported.getOdcsQualityRules().size());

    ODCSQualityRule importedRule = imported.getOdcsQualityRules().get(0);
    assertEquals("cron", importedRule.getScheduler());
    assertEquals("0 0 * * *", importedRule.getSchedule());

    // Export and verify schedule is preserved
    ODCSDataContract exported =
        SdkClients.adminClient().dataContracts().exportToODCS(imported.getId());

    assertNull(exported.getQuality());
    assertEquals("cron", exportedQualityRules(exported).get(0).getScheduler());
    assertEquals("0 0 * * *", exportedQualityRules(exported).get(0).getSchedule());
  }

  @Test
  void testQualityRulesWithMustBeBetween(TestNamespace ns) {
    Table table = createTestTable(ns);

    ODCSDataContract odcs = new ODCSDataContract();
    odcs.setApiVersion(ODCSDataContract.OdcsApiVersion.V_3_1_0);
    odcs.setKind(ODCSDataContract.OdcsKind.DATA_CONTRACT);
    odcs.setId(UUID.randomUUID().toString());
    odcs.setName(ns.prefix("quality_between"));
    odcs.setVersion("1.0.0");
    odcs.setStatus(ODCSDataContract.OdcsStatus.ACTIVE);

    java.util.List<ODCSQualityRule> qualityRules = new java.util.ArrayList<>();

    // Rule with mustBeBetween
    ODCSQualityRule betweenRule = new ODCSQualityRule();
    betweenRule.setType(ODCSQualityRule.Type.LIBRARY);
    betweenRule.setMetric(ODCSQualityRule.OdcsQualityMetric.ROW_COUNT);
    betweenRule.setDescription("Row count must be between 100 and 10000");
    betweenRule.setMustBeBetween(java.util.Arrays.asList(100.0, 10000.0));
    qualityRules.add(betweenRule);

    // Rule with mustNotBeBetween
    ODCSQualityRule notBetweenRule = new ODCSQualityRule();
    notBetweenRule.setType(ODCSQualityRule.Type.LIBRARY);
    notBetweenRule.setMetric(ODCSQualityRule.OdcsQualityMetric.NULL_VALUES);
    notBetweenRule.setColumn("status");
    notBetweenRule.setDescription("Null percentage must not be between 10 and 90");
    notBetweenRule.setMustNotBeBetween(java.util.Arrays.asList(10.0, 90.0));
    qualityRules.add(notBetweenRule);

    // Rule with multiple assertions
    ODCSQualityRule multiAssertRule = new ODCSQualityRule();
    multiAssertRule.setType(ODCSQualityRule.Type.LIBRARY);
    multiAssertRule.setMetric(ODCSQualityRule.OdcsQualityMetric.DUPLICATE_VALUES);
    multiAssertRule.setColumn("id");
    multiAssertRule.setMustBeBetween(List.of(0.0, 1000000.0));
    qualityRules.add(multiAssertRule);

    odcs.setQuality(qualityRules);

    DataContract imported =
        SdkClients.adminClient().dataContracts().importFromODCS(odcs, table.getId(), "table");

    assertNotNull(imported);
    assertNotNull(imported.getOdcsQualityRules());
    assertEquals(3, imported.getOdcsQualityRules().size());

    // Verify mustBeBetween rule
    ODCSQualityRule importedBetweenRule = imported.getOdcsQualityRules().get(0);
    assertNotNull(importedBetweenRule.getMustBeBetween());
    assertEquals(2, importedBetweenRule.getMustBeBetween().size());
    assertEquals(100.0, importedBetweenRule.getMustBeBetween().get(0));
    assertEquals(10000.0, importedBetweenRule.getMustBeBetween().get(1));

    // Verify mustNotBeBetween rule
    ODCSQualityRule importedNotBetweenRule = imported.getOdcsQualityRules().get(1);
    assertNotNull(importedNotBetweenRule.getMustNotBeBetween());
    assertEquals(2, importedNotBetweenRule.getMustNotBeBetween().size());
    assertEquals(10.0, importedNotBetweenRule.getMustNotBeBetween().get(0));
    assertEquals(90.0, importedNotBetweenRule.getMustNotBeBetween().get(1));

    // Export and verify round-trip
    ODCSDataContract exported =
        SdkClients.adminClient().dataContracts().exportToODCS(imported.getId());

    assertNull(exported.getQuality());
    assertEquals(3, exportedQualityRules(exported).size());

    ODCSQualityRule exportedBetweenRule = exportedQualityRules(exported).get(0);
    assertNotNull(exportedBetweenRule.getMustBeBetween());
    assertEquals(100.0, exportedBetweenRule.getMustBeBetween().get(0));
    assertEquals(10000.0, exportedBetweenRule.getMustBeBetween().get(1));

    ODCSQualityRule exportedNotBetweenRule = exportedQualityRules(exported).get(1);
    assertNotNull(exportedNotBetweenRule.getMustNotBeBetween());
    assertEquals(10.0, exportedNotBetweenRule.getMustNotBeBetween().get(0));
    assertEquals(90.0, exportedNotBetweenRule.getMustNotBeBetween().get(1));
  }

  @Test
  void testQualityRulesWithMustBeBetweenYaml(TestNamespace ns) {
    Table table = createTestTable(ns);

    String yamlContent =
        "apiVersion: v3.1.0\n"
            + "kind: DataContract\n"
            + "id: "
            + UUID.randomUUID()
            + "\n"
            + "name: "
            + ns.prefix("yaml_between")
            + "\n"
            + "version: '1.0.0'\n"
            + "status: active\n"
            + "quality:\n"
            + "  - type: library\n"
            + "    metric: rowCount\n"
            + "    mustBeBetween:\n"
            + "      - 100\n"
            + "      - 10000\n"
            + "  - type: library\n"
            + "    metric: nullValues\n"
            + "    column: email\n"
            + "    mustNotBeBetween:\n"
            + "      - 5\n"
            + "      - 95\n";

    DataContract imported =
        SdkClients.adminClient()
            .dataContracts()
            .importFromODCSYaml(yamlContent, table.getId(), "table");

    assertNotNull(imported);
    assertNotNull(imported.getOdcsQualityRules());
    assertEquals(2, imported.getOdcsQualityRules().size());

    // Verify mustBeBetween from YAML
    ODCSQualityRule betweenRule = imported.getOdcsQualityRules().get(0);
    assertNotNull(betweenRule.getMustBeBetween());
    assertEquals(100.0, betweenRule.getMustBeBetween().get(0));
    assertEquals(10000.0, betweenRule.getMustBeBetween().get(1));

    // Verify mustNotBeBetween from YAML
    ODCSQualityRule notBetweenRule = imported.getOdcsQualityRules().get(1);
    assertNotNull(notBetweenRule.getMustNotBeBetween());
    assertEquals(5.0, notBetweenRule.getMustNotBeBetween().get(0));
    assertEquals(95.0, notBetweenRule.getMustNotBeBetween().get(1));
  }

  // ===================================================================
  // ODCS TEAM/OWNER RESOLUTION TESTS
  // ===================================================================

  @Test
  void testImportODCSWithTeamOwner(TestNamespace ns) {
    Table table = createTestTable(ns);

    ODCSDataContract odcs = new ODCSDataContract();
    odcs.setApiVersion(ODCSDataContract.OdcsApiVersion.V_3_1_0);
    odcs.setKind(ODCSDataContract.OdcsKind.DATA_CONTRACT);
    odcs.setId(UUID.randomUUID().toString());
    odcs.setName(ns.prefix("team_owner"));
    odcs.setVersion("1.0.0");
    odcs.setStatus(ODCSDataContract.OdcsStatus.ACTIVE);

    // Add team member with role "owner" using admin user
    java.util.List<ODCSTeamMember> team = new java.util.ArrayList<>();
    ODCSTeamMember owner = new ODCSTeamMember();
    owner.setUsername("admin");
    owner.setName("Admin User");
    owner.setRole("owner");
    team.add(owner);
    odcs.setTeam(new ODCSTeam().withMembers(team));

    DataContract imported =
        SdkClients.adminClient().dataContracts().importFromODCS(odcs, table.getId(), "table");

    assertNotNull(imported);
    assertNotNull(imported.getOwners());
    assertFalse(imported.getOwners().isEmpty());
    assertEquals("admin", imported.getOwners().get(0).getName());
  }

  @Test
  void testImportODCSWithMultipleTeamMembers(TestNamespace ns) {
    Table table = createTestTable(ns);

    ODCSDataContract odcs = new ODCSDataContract();
    odcs.setApiVersion(ODCSDataContract.OdcsApiVersion.V_3_1_0);
    odcs.setKind(ODCSDataContract.OdcsKind.DATA_CONTRACT);
    odcs.setId(UUID.randomUUID().toString());
    odcs.setName(ns.prefix("multi_team"));
    odcs.setVersion("1.0.0");
    odcs.setStatus(ODCSDataContract.OdcsStatus.ACTIVE);

    // Add multiple team members - only "owner" role should be imported
    java.util.List<ODCSTeamMember> team = new java.util.ArrayList<>();

    ODCSTeamMember owner = new ODCSTeamMember();
    owner.setUsername("admin");
    owner.setRole("owner");
    team.add(owner);

    ODCSTeamMember developer = new ODCSTeamMember();
    developer.setUsername("developer1");
    developer.setRole("developer");
    team.add(developer);

    ODCSTeamMember reviewer = new ODCSTeamMember();
    reviewer.setUsername("reviewer1");
    reviewer.setRole("reviewer");
    team.add(reviewer);

    odcs.setTeam(new ODCSTeam().withMembers(team));

    DataContract imported =
        SdkClients.adminClient().dataContracts().importFromODCS(odcs, table.getId(), "table");

    assertNotNull(imported);
    assertNotNull(imported.getOwners());
    // Only the "owner" role member should be imported as owner
    assertEquals(1, imported.getOwners().size());
    assertEquals("admin", imported.getOwners().get(0).getName());
  }

  @Test
  void testExportODCSWithOwners(TestNamespace ns) {
    Table table = createTestTable(ns);

    // Create contract with owners
    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("export_owners"))
            .withEntity(table.getEntityReference())
            .withDescription("Contract with owners for export test");

    DataContract contract = createEntity(request);

    // Update contract to add owner
    ODCSDataContract odcsWithOwner = new ODCSDataContract();
    odcsWithOwner.setApiVersion(ODCSDataContract.OdcsApiVersion.V_3_1_0);
    odcsWithOwner.setKind(ODCSDataContract.OdcsKind.DATA_CONTRACT);
    odcsWithOwner.setId(UUID.randomUUID().toString());
    odcsWithOwner.setName(ns.prefix("export_owners"));
    odcsWithOwner.setVersion("1.0.0");
    odcsWithOwner.setStatus(ODCSDataContract.OdcsStatus.ACTIVE);

    java.util.List<ODCSTeamMember> team = new java.util.ArrayList<>();
    ODCSTeamMember owner = new ODCSTeamMember();
    owner.setUsername("admin");
    owner.setRole("owner");
    team.add(owner);
    odcsWithOwner.setTeam(new ODCSTeam().withMembers(team));

    DataContract updated =
        SdkClients.adminClient()
            .dataContracts()
            .createOrUpdateFromODCS(odcsWithOwner, table.getId(), "table", "replace");

    // Export and verify team is present
    ODCSDataContract exported =
        SdkClients.adminClient().dataContracts().exportToODCS(updated.getId());

    assertNotNull(exported);
    assertNotNull(exported.getTeam());
    assertFalse(exported.getTeam().getMembers().isEmpty());

    ODCSTeamMember exportedOwner = exported.getTeam().getMembers().get(0);
    assertEquals("admin", exportedOwner.getUsername());
    assertEquals("owner", exportedOwner.getRole());
  }

  @Test
  void testTeamOwnerRoundTrip(TestNamespace ns) {
    Table table = createTestTable(ns);

    ODCSDataContract odcs = new ODCSDataContract();
    odcs.setApiVersion(ODCSDataContract.OdcsApiVersion.V_3_1_0);
    odcs.setKind(ODCSDataContract.OdcsKind.DATA_CONTRACT);
    odcs.setId(UUID.randomUUID().toString());
    odcs.setName(ns.prefix("owner_roundtrip"));
    odcs.setVersion("1.0.0");
    odcs.setStatus(ODCSDataContract.OdcsStatus.ACTIVE);

    java.util.List<ODCSTeamMember> team = new java.util.ArrayList<>();
    ODCSTeamMember owner = new ODCSTeamMember();
    owner.setUsername("admin");
    owner.setName("Admin User");
    owner.setRole("owner");
    team.add(owner);
    odcs.setTeam(new ODCSTeam().withMembers(team));

    // Import
    DataContract imported =
        SdkClients.adminClient().dataContracts().importFromODCS(odcs, table.getId(), "table");

    assertNotNull(imported.getOwners());
    assertEquals(1, imported.getOwners().size());

    // Export
    ODCSDataContract exported =
        SdkClients.adminClient().dataContracts().exportToODCS(imported.getId());

    assertNotNull(exported.getTeam());
    assertEquals(1, exported.getTeam().getMembers().size());
    assertEquals("admin", exported.getTeam().getMembers().get(0).getUsername());
    assertEquals("owner", exported.getTeam().getMembers().get(0).getRole());
  }

  @Test
  void testImportODCSYamlWithTeam(TestNamespace ns) {
    Table table = createTestTable(ns);

    String yamlContent =
        "apiVersion: v3.1.0\n"
            + "kind: DataContract\n"
            + "id: "
            + UUID.randomUUID()
            + "\n"
            + "name: "
            + ns.prefix("yaml_team")
            + "\n"
            + "version: '1.0.0'\n"
            + "status: active\n"
            + "team:\n"
            + "  - username: admin\n"
            + "    name: Admin User\n"
            + "    role: owner\n"
            + "  - username: dev1\n"
            + "    name: Developer One\n"
            + "    role: developer\n";

    DataContract imported =
        SdkClients.adminClient()
            .dataContracts()
            .importFromODCSYaml(yamlContent, table.getId(), "table");

    assertNotNull(imported);
    assertNotNull(imported.getOwners());
    // Only owner role should be imported
    assertEquals(1, imported.getOwners().size());
    assertEquals("admin", imported.getOwners().get(0).getName());
  }

  @Test
  void testMergeModePreservesOwners(TestNamespace ns) {
    Table table = createTestTable(ns);

    // Create initial contract with owner
    ODCSDataContract initialOdcs = new ODCSDataContract();
    initialOdcs.setApiVersion(ODCSDataContract.OdcsApiVersion.V_3_1_0);
    initialOdcs.setKind(ODCSDataContract.OdcsKind.DATA_CONTRACT);
    initialOdcs.setId(UUID.randomUUID().toString());
    initialOdcs.setName(ns.prefix("merge_owners"));
    initialOdcs.setVersion("1.0.0");
    initialOdcs.setStatus(ODCSDataContract.OdcsStatus.DRAFT);

    java.util.List<ODCSTeamMember> team = new java.util.ArrayList<>();
    ODCSTeamMember owner = new ODCSTeamMember();
    owner.setUsername("admin");
    owner.setRole("owner");
    team.add(owner);
    initialOdcs.setTeam(new ODCSTeam().withMembers(team));

    DataContract created =
        SdkClients.adminClient()
            .dataContracts()
            .createOrUpdateFromODCS(initialOdcs, table.getId(), "table");

    assertNotNull(created.getOwners());
    assertEquals(1, created.getOwners().size());

    // Merge with update that has no team
    ODCSDataContract updateOdcs = new ODCSDataContract();
    updateOdcs.setApiVersion(ODCSDataContract.OdcsApiVersion.V_3_1_0);
    updateOdcs.setKind(ODCSDataContract.OdcsKind.DATA_CONTRACT);
    updateOdcs.setId(UUID.randomUUID().toString());
    updateOdcs.setName(ns.prefix("merge_owners"));
    updateOdcs.setVersion("2.0.0");
    updateOdcs.setStatus(ODCSDataContract.OdcsStatus.ACTIVE);

    ODCSDescription desc = new ODCSDescription();
    desc.setPurpose("Updated description");
    updateOdcs.setDescription(desc);

    DataContract merged =
        SdkClients.adminClient()
            .dataContracts()
            .createOrUpdateFromODCS(updateOdcs, table.getId(), "table", "merge");

    // Owners should be preserved from original
    assertNotNull(merged.getOwners());
    assertEquals(1, merged.getOwners().size());
    assertEquals("admin", merged.getOwners().get(0).getName());
  }

  // ===================================================================
  // ODCS EDGE CASE TESTS
  // ===================================================================

  @Test
  void testImportODCSWithLargeSchema(TestNamespace ns) {
    // Create table with 150 columns to test large schema handling
    java.util.List<Column> columns = new java.util.ArrayList<>();
    for (int i = 0; i < 150; i++) {
      columns.add(
          new Column()
              .withName("column_" + i)
              .withDataType(ColumnDataType.VARCHAR)
              .withDataLength(255));
    }
    Table table = createTestTable(ns, columns);

    // Create ODCS contract with 150 schema elements
    ODCSDataContract odcs = new ODCSDataContract();
    odcs.setApiVersion(ODCSDataContract.OdcsApiVersion.V_3_1_0);
    odcs.setKind(ODCSDataContract.OdcsKind.DATA_CONTRACT);
    odcs.setId(UUID.randomUUID().toString());
    odcs.setName(ns.prefix("large_schema"));
    odcs.setVersion("1.0.0");
    odcs.setStatus(ODCSDataContract.OdcsStatus.ACTIVE);

    ODCSDescription desc = new ODCSDescription();
    desc.setPurpose("Contract with large schema (150+ columns)");
    odcs.setDescription(desc);

    // Create schema with 150 properties
    ODCSSchemaElement tableObject = new ODCSSchemaElement();
    tableObject.setName(table.getName());
    tableObject.setLogicalType(ODCSSchemaElement.LogicalType.OBJECT);

    java.util.List<ODCSSchemaElement> properties = new java.util.ArrayList<>();
    for (int i = 0; i < 150; i++) {
      ODCSSchemaElement col = new ODCSSchemaElement();
      col.setName("column_" + i);
      col.setLogicalType(ODCSSchemaElement.LogicalType.STRING);
      col.setDescription("Column " + i + " description");
      properties.add(col);
    }
    tableObject.setProperties(properties);
    odcs.setSchema(List.of(tableObject));

    DataContract imported =
        SdkClients.adminClient().dataContracts().importFromODCS(odcs, table.getId(), "table");

    assertNotNull(imported);
    assertNotNull(imported.getId());
    assertEquals(odcs.getName(), imported.getName());
    assertNotNull(imported.getSchema());
    assertEquals(150, imported.getSchema().size());

    // Verify first and last columns
    assertEquals("column_0", imported.getSchema().get(0).getName());
    assertEquals("column_149", imported.getSchema().get(149).getName());
  }

  @Test
  void testImportODCSWithLargeYamlContent(TestNamespace ns) {
    // Create table with 100 columns to test large YAML parsing
    java.util.List<Column> columns = new java.util.ArrayList<>();
    for (int i = 0; i < 100; i++) {
      columns.add(
          new Column()
              .withName("col_" + i)
              .withDataType(ColumnDataType.VARCHAR)
              .withDataLength(255));
    }
    Table table = createTestTable(ns, columns);

    // Build YAML with many schema columns and descriptions
    StringBuilder yamlBuilder = new StringBuilder();
    yamlBuilder.append("apiVersion: v3.1.0\n");
    yamlBuilder.append("kind: DataContract\n");
    yamlBuilder.append("id: ").append(UUID.randomUUID()).append("\n");
    yamlBuilder.append("name: ").append(ns.prefix("large_yaml")).append("\n");
    yamlBuilder.append("version: '1.0.0'\n");
    yamlBuilder.append("status: active\n");
    yamlBuilder.append("description:\n");
    yamlBuilder.append("  purpose: Contract with 100 columns for large YAML test\n");
    yamlBuilder.append("schema:\n");

    // Add 100 columns with descriptions
    for (int i = 0; i < 100; i++) {
      yamlBuilder.append("  - name: col_").append(i).append("\n");
      yamlBuilder.append("    logicalType: string\n");
      yamlBuilder.append("    description: Description for column ").append(i).append("\n");
    }

    String yamlContent = yamlBuilder.toString();

    DataContract imported =
        SdkClients.adminClient()
            .dataContracts()
            .importFromODCSYaml(yamlContent, table.getId(), "table");

    assertNotNull(imported);
    assertNotNull(imported.getId());
    assertNotNull(imported.getSchema());
    assertEquals(100, imported.getSchema().size());

    // Verify first and last columns are correctly imported
    assertEquals("col_0", imported.getSchema().get(0).getName());
    assertEquals("col_99", imported.getSchema().get(99).getName());

    // Verify round-trip by exporting back
    ODCSDataContract exported =
        SdkClients.adminClient().dataContracts().exportToODCS(imported.getId());

    assertNotNull(exported);
    assertNotNull(exported.getSchema());
    assertEquals(1, exported.getSchema().size());
    ODCSSchemaElement tableObject = exported.getSchema().get(0);
    assertNotNull(tableObject.getProperties());
    assertEquals(100, tableObject.getProperties().size());
  }

  @Test
  void testImportODCSWithVeryLongContractName(TestNamespace ns) {
    Table table = createTestTable(ns);

    // Create a contract name longer than 500 characters
    StringBuilder longNameBuilder = new StringBuilder(ns.prefix("long_name_"));
    while (longNameBuilder.length() < 520) {
      longNameBuilder.append("a");
    }
    String longName = longNameBuilder.toString();

    assertTrue(longName.length() > 500, "Contract name should be longer than 500 characters");

    ODCSDataContract odcs = new ODCSDataContract();
    odcs.setApiVersion(ODCSDataContract.OdcsApiVersion.V_3_1_0);
    odcs.setKind(ODCSDataContract.OdcsKind.DATA_CONTRACT);
    odcs.setId(UUID.randomUUID().toString());
    odcs.setName(longName);
    odcs.setVersion("1.0.0");
    odcs.setStatus(ODCSDataContract.OdcsStatus.ACTIVE);

    ODCSDescription desc = new ODCSDescription();
    desc.setPurpose("Contract with very long name exceeding 500 characters");
    odcs.setDescription(desc);

    // This should either succeed or throw an appropriate validation error
    // Depending on the backend validation rules
    try {
      DataContract imported =
          SdkClients.adminClient().dataContracts().importFromODCS(odcs, table.getId(), "table");

      assertNotNull(imported);
      // If import succeeds, verify the name is preserved or truncated appropriately
      assertNotNull(imported.getName());
    } catch (OpenMetadataException e) {
      // Validation for oversized names may surface as a specific field error or as a
      // generic server-side rejection depending on where the constraint is enforced.
      String msg = e.getMessage().toLowerCase();
      assertTrue(
          msg.contains("name")
              || msg.contains("length")
              || msg.contains("character")
              || msg.contains("valid")
              || msg.contains("unexpected")
              || msg.contains("request"),
          "Exception should indicate validation issue: " + e.getMessage());
    }
  }

  @Test
  void testImportODCSWithTypeMismatchStringVsInt(TestNamespace ns) {
    // Create table with INT column
    Table table =
        createTestTable(
            ns,
            List.of(
                new Column().withName("id").withDataType(ColumnDataType.INT),
                new Column().withName("count").withDataType(ColumnDataType.INT),
                new Column().withName("amount").withDataType(ColumnDataType.BIGINT)));

    // ODCS defines STRING type for columns that are INT in the entity
    ODCSDataContract odcs = new ODCSDataContract();
    odcs.setApiVersion(ODCSDataContract.OdcsApiVersion.V_3_1_0);
    odcs.setKind(ODCSDataContract.OdcsKind.DATA_CONTRACT);
    odcs.setId(UUID.randomUUID().toString());
    odcs.setName(ns.prefix("type_mismatch"));
    odcs.setVersion("1.0.0");
    odcs.setStatus(ODCSDataContract.OdcsStatus.ACTIVE);

    ODCSSchemaElement tableObject = new ODCSSchemaElement();
    tableObject.setName(table.getName());
    tableObject.setLogicalType(ODCSSchemaElement.LogicalType.OBJECT);

    java.util.List<ODCSSchemaElement> properties = new java.util.ArrayList<>();

    // Define id as STRING when it's INT in the table
    ODCSSchemaElement idCol = new ODCSSchemaElement();
    idCol.setName("id");
    idCol.setLogicalType(ODCSSchemaElement.LogicalType.STRING);
    idCol.setDescription("ID column defined as string in ODCS but INT in table");
    properties.add(idCol);

    // Define count as STRING when it's INT in the table
    ODCSSchemaElement countCol = new ODCSSchemaElement();
    countCol.setName("count");
    countCol.setLogicalType(ODCSSchemaElement.LogicalType.STRING);
    properties.add(countCol);

    // Define amount as STRING when it's BIGINT in the table
    ODCSSchemaElement amountCol = new ODCSSchemaElement();
    amountCol.setName("amount");
    amountCol.setLogicalType(ODCSSchemaElement.LogicalType.STRING);
    properties.add(amountCol);

    tableObject.setProperties(properties);
    odcs.setSchema(List.of(tableObject));

    // Import should succeed - ODCS schema defines contract expectations,
    // not necessarily matching the physical schema exactly
    DataContract imported =
        SdkClients.adminClient().dataContracts().importFromODCS(odcs, table.getId(), "table");

    assertNotNull(imported);
    assertNotNull(imported.getSchema());
    assertEquals(3, imported.getSchema().size());

    // The contract schema should reflect what was defined in ODCS
    assertEquals("id", imported.getSchema().get(0).getName());
    assertEquals("count", imported.getSchema().get(1).getName());
    assertEquals("amount", imported.getSchema().get(2).getName());
  }

  @Test
  void testValidateODCSWithTypeMismatch(TestNamespace ns) {
    // Create table with INT columns
    Table table =
        createTestTable(
            ns,
            List.of(
                new Column().withName("user_id").withDataType(ColumnDataType.INT),
                new Column().withName("score").withDataType(ColumnDataType.DOUBLE)));

    // ODCS schema references columns with different types
    String yamlContent =
        "apiVersion: v3.1.0\n"
            + "kind: DataContract\n"
            + "id: "
            + ns.prefix("type_mismatch_validate")
            + "\n"
            + "name: "
            + ns.prefix("type_mismatch_validate")
            + "\n"
            + "version: '1.0.0'\n"
            + "status: active\n"
            + "schema:\n"
            + "  - name: user_id\n"
            + "    logicalType: string\n"
            + "  - name: score\n"
            + "    logicalType: string\n";

    // Validation should pass for column existence (type validation is separate concern)
    ContractValidation validation =
        SdkClients.adminClient()
            .dataContracts()
            .validateODCSYaml(yamlContent, table.getId(), "table");

    assertNotNull(validation);
    assertTrue(validation.getValid());
    assertNotNull(validation.getSchemaValidation());
    // Columns exist, so validation passes for field existence
    assertEquals(2, validation.getSchemaValidation().getTotal());
    assertEquals(2, validation.getSchemaValidation().getPassed());
    assertEquals(0, validation.getSchemaValidation().getFailed());
  }

  @Test
  void testImportODCSWithDuplicateColumnNames(TestNamespace ns) {
    Table table =
        createTestTable(
            ns,
            List.of(
                new Column().withName("id").withDataType(ColumnDataType.INT),
                new Column()
                    .withName("name")
                    .withDataType(ColumnDataType.VARCHAR)
                    .withDataLength(255)));

    // ODCS schema with duplicate column names
    ODCSDataContract odcs = new ODCSDataContract();
    odcs.setApiVersion(ODCSDataContract.OdcsApiVersion.V_3_1_0);
    odcs.setKind(ODCSDataContract.OdcsKind.DATA_CONTRACT);
    odcs.setId(UUID.randomUUID().toString());
    odcs.setName(ns.prefix("duplicate_columns"));
    odcs.setVersion("1.0.0");
    odcs.setStatus(ODCSDataContract.OdcsStatus.ACTIVE);

    ODCSSchemaElement tableObject = new ODCSSchemaElement();
    tableObject.setName(table.getName());
    tableObject.setLogicalType(ODCSSchemaElement.LogicalType.OBJECT);

    java.util.List<ODCSSchemaElement> properties = new java.util.ArrayList<>();

    // First 'id' column
    ODCSSchemaElement idCol1 = new ODCSSchemaElement();
    idCol1.setName("id");
    idCol1.setLogicalType(ODCSSchemaElement.LogicalType.INTEGER);
    idCol1.setDescription("First ID column");
    properties.add(idCol1);

    // Duplicate 'id' column with different type
    ODCSSchemaElement idCol2 = new ODCSSchemaElement();
    idCol2.setName("id");
    idCol2.setLogicalType(ODCSSchemaElement.LogicalType.STRING);
    idCol2.setDescription("Duplicate ID column");
    properties.add(idCol2);

    // Normal column
    ODCSSchemaElement nameCol = new ODCSSchemaElement();
    nameCol.setName("name");
    nameCol.setLogicalType(ODCSSchemaElement.LogicalType.STRING);
    properties.add(nameCol);

    tableObject.setProperties(properties);
    odcs.setSchema(List.of(tableObject));

    // Import should either fail with validation error or handle duplicates appropriately
    try {
      DataContract imported =
          SdkClients.adminClient().dataContracts().importFromODCS(odcs, table.getId(), "table");

      // If import succeeds, verify how duplicates were handled
      assertNotNull(imported);
      assertNotNull(imported.getSchema());
      // Should either deduplicate or preserve all entries
      assertTrue(
          imported.getSchema().size() >= 2, "Schema should have at least the unique columns");
    } catch (OpenMetadataException e) {
      // If validation fails for duplicates, that's also acceptable behavior
      assertTrue(
          e.getMessage().toLowerCase().contains("duplicate")
              || e.getMessage().toLowerCase().contains("unique")
              || e.getMessage().toLowerCase().contains("already exists"),
          "Exception should indicate duplicate column issue: " + e.getMessage());
    }
  }

  @Test
  void testValidateODCSWithDuplicateColumnNames(TestNamespace ns) {
    Table table =
        createTestTable(
            ns,
            List.of(
                new Column().withName("id").withDataType(ColumnDataType.INT),
                new Column()
                    .withName("email")
                    .withDataType(ColumnDataType.VARCHAR)
                    .withDataLength(255)));

    // YAML with duplicate column names
    String yamlContent =
        "apiVersion: v3.1.0\n"
            + "kind: DataContract\n"
            + "id: "
            + ns.prefix("dup_col_validate")
            + "\n"
            + "name: "
            + ns.prefix("dup_col_validate")
            + "\n"
            + "version: '1.0.0'\n"
            + "status: active\n"
            + "schema:\n"
            + "  - name: id\n"
            + "    logicalType: integer\n"
            + "  - name: id\n"
            + "    logicalType: string\n"
            + "  - name: email\n"
            + "    logicalType: string\n";

    // Validation should handle duplicate column names
    try {
      ContractValidation validation =
          SdkClients.adminClient()
              .dataContracts()
              .validateODCSYaml(yamlContent, table.getId(), "table");

      assertNotNull(validation);
      assertNotNull(validation.getSchemaValidation());
      // The validation counts may vary based on how duplicates are handled
      assertTrue(
          validation.getSchemaValidation().getTotal() >= 2,
          "Should validate at least the unique columns");
    } catch (OpenMetadataException e) {
      // If validation rejects duplicates, that's acceptable
      assertTrue(
          e.getMessage().toLowerCase().contains("duplicate")
              || e.getMessage().toLowerCase().contains("parse")
              || e.getMessage().toLowerCase().contains("invalid"),
          "Exception should indicate validation issue: " + e.getMessage());
    }
  }

  @Test
  void testImportODCSYamlWithDuplicateColumnsInYaml(TestNamespace ns) {
    Table table =
        createTestTable(
            ns,
            List.of(
                new Column().withName("user_id").withDataType(ColumnDataType.INT),
                new Column()
                    .withName("status")
                    .withDataType(ColumnDataType.VARCHAR)
                    .withDataLength(50)));

    // YAML with repeated column definitions
    String yamlContent =
        "apiVersion: v3.1.0\n"
            + "kind: DataContract\n"
            + "id: "
            + UUID.randomUUID()
            + "\n"
            + "name: "
            + ns.prefix("yaml_dup_cols")
            + "\n"
            + "version: '1.0.0'\n"
            + "status: active\n"
            + "schema:\n"
            + "  - name: user_id\n"
            + "    logicalType: integer\n"
            + "    description: Primary user identifier\n"
            + "  - name: status\n"
            + "    logicalType: string\n"
            + "    description: Status field\n"
            + "  - name: user_id\n"
            + "    logicalType: string\n"
            + "    description: Duplicate user_id with different type\n"
            + "  - name: status\n"
            + "    logicalType: integer\n"
            + "    description: Duplicate status with different type\n";

    try {
      DataContract imported =
          SdkClients.adminClient()
              .dataContracts()
              .importFromODCSYaml(yamlContent, table.getId(), "table");

      assertNotNull(imported);
      // Verify how the system handles YAML with duplicate entries
      assertNotNull(imported.getSchema());
    } catch (OpenMetadataException e) {
      // Duplicate rejection is acceptable
      assertTrue(e.getMessage() != null, "Exception message should not be null");
    }
  }

  @Test
  void testImportModifyExportRoundTrip(TestNamespace ns) {
    List<Column> tableColumns =
        List.of(
            new Column().withName("id").withDataType(ColumnDataType.BIGINT),
            new Column().withName("name").withDataType(ColumnDataType.VARCHAR).withDataLength(255),
            new Column().withName("email").withDataType(ColumnDataType.VARCHAR).withDataLength(255),
            new Column().withName("created_at").withDataType(ColumnDataType.TIMESTAMP));
    Table table = createTestTable(ns, tableColumns);

    String contractName = ns.prefix("import_modify_export");
    String yamlContent =
        "apiVersion: v3.1.0\n"
            + "kind: DataContract\n"
            + "id: "
            + UUID.randomUUID()
            + "\n"
            + "name: "
            + contractName
            + "\n"
            + "version: \"1.0.0\"\n"
            + "status: draft\n"
            + "description:\n"
            + "  purpose: Original purpose from ODCS import\n"
            + "schema:\n"
            + "  - name: "
            + table.getName()
            + "\n"
            + "    logicalType: object\n"
            + "    properties:\n"
            + "      - name: id\n"
            + "        logicalType: long\n"
            + "        description: Primary identifier\n"
            + "      - name: name\n"
            + "        logicalType: string\n"
            + "        description: User name\n";

    DataContract imported =
        SdkClients.adminClient()
            .dataContracts()
            .importFromODCSYaml(yamlContent, table.getId(), "table");

    assertNotNull(imported);
    assertEquals(contractName, imported.getName());
    assertEquals(EntityStatus.DRAFT, imported.getEntityStatus());
    assertEquals(2, imported.getSchema().size());

    imported.setDescription("Updated description via UI");

    imported.setEntityStatus(EntityStatus.APPROVED);

    List<Column> updatedSchema =
        List.of(
            new Column()
                .withName("id")
                .withDataType(ColumnDataType.BIGINT)
                .withDescription("Primary identifier - updated"),
            new Column()
                .withName("name")
                .withDataType(ColumnDataType.VARCHAR)
                .withDataLength(255)
                .withDescription("User name"),
            new Column()
                .withName("email")
                .withDataType(ColumnDataType.VARCHAR)
                .withDataLength(255)
                .withDescription("User email address - added via UI"));
    imported.setSchema(updatedSchema);

    ContractSLA sla = new ContractSLA();
    org.openmetadata.schema.api.data.RefreshFrequency rf =
        new org.openmetadata.schema.api.data.RefreshFrequency();
    rf.setInterval(24);
    rf.setUnit(org.openmetadata.schema.api.data.RefreshFrequency.Unit.HOUR);
    sla.setRefreshFrequency(rf);

    org.openmetadata.schema.api.data.MaxLatency ml =
        new org.openmetadata.schema.api.data.MaxLatency();
    ml.setValue(2);
    ml.setUnit(org.openmetadata.schema.api.data.MaxLatency.Unit.HOUR);
    sla.setMaxLatency(ml);
    imported.setSla(sla);

    DataContract updated = patchEntity(imported.getId().toString(), imported);

    assertNotNull(updated);
    assertEquals("Updated description via UI", updated.getDescription());
    assertEquals(EntityStatus.APPROVED, updated.getEntityStatus());
    assertEquals(3, updated.getSchema().size());
    assertNotNull(updated.getSla());

    String exportedYaml =
        SdkClients.adminClient().dataContracts().exportToODCSYaml(updated.getId());

    assertNotNull(exportedYaml);
    assertTrue(exportedYaml.contains("v3.1.0"));
    assertTrue(exportedYaml.contains(contractName));

    assertTrue(
        exportedYaml.contains("active"), "Export should reflect APPROVED status as 'active'");

    assertTrue(exportedYaml.contains("email"), "Export should contain newly added 'email' column");

    assertTrue(
        exportedYaml.contains("freshness") || exportedYaml.contains("slaProperties"),
        "Export should contain SLA properties added via UI");

    ODCSDataContract exportedOdcs =
        SdkClients.adminClient().dataContracts().exportToODCS(updated.getId());

    assertNotNull(exportedOdcs);
    assertEquals(ODCSDataContract.OdcsStatus.ACTIVE, exportedOdcs.getStatus());

    assertNotNull(exportedOdcs.getSchema());
    assertEquals(1, exportedOdcs.getSchema().size());
    ODCSSchemaElement tableObject = exportedOdcs.getSchema().get(0);
    assertEquals(ODCSSchemaElement.LogicalType.OBJECT, tableObject.getLogicalType());
    assertNotNull(tableObject.getProperties());
    assertEquals(3, tableObject.getProperties().size());

    boolean hasEmail =
        tableObject.getProperties().stream().anyMatch(p -> "email".equals(p.getName()));
    assertTrue(hasEmail, "Exported schema should contain 'email' column added via UI");

    assertNotNull(exportedOdcs.getSlaProperties());
    assertFalse(exportedOdcs.getSlaProperties().isEmpty(), "Export should contain SLA properties");

    boolean hasFreshness =
        exportedOdcs.getSlaProperties().stream().anyMatch(p -> "freshness".equals(p.getProperty()));
    assertTrue(hasFreshness, "Export should contain freshness SLA added via UI");

    boolean hasLatency =
        exportedOdcs.getSlaProperties().stream().anyMatch(p -> "latency".equals(p.getProperty()));
    assertTrue(hasLatency, "Export should contain latency SLA added via UI");
  }

  // ==================== OM Format Validation Endpoint Tests ====================

  @Test
  void testValidateContractRequestValid(TestNamespace ns) {
    Table table =
        createTestTable(
            ns,
            List.of(
                new Column().withName("id").withDataType(ColumnDataType.BIGINT),
                new Column()
                    .withName("name")
                    .withDataType(ColumnDataType.VARCHAR)
                    .withDataLength(255)));

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("validate_valid"))
            .withEntity(table.getEntityReference())
            .withDescription("Test validation")
            .withSchema(
                List.of(
                    new Column().withName("id").withDataType(ColumnDataType.BIGINT),
                    new Column()
                        .withName("name")
                        .withDataType(ColumnDataType.VARCHAR)
                        .withDataLength(255)));

    ContractValidation validation =
        SdkClients.adminClient().dataContracts().validateContract(request);

    assertNotNull(validation);
    assertTrue(validation.getValid());
    assertNotNull(validation.getSchemaValidation());
    assertEquals(2, validation.getSchemaValidation().getTotal());
    assertEquals(2, validation.getSchemaValidation().getPassed());
    assertEquals(0, validation.getSchemaValidation().getFailed());
    // entityErrors/constraintErrors may be null or empty list depending on serialization
    assertTrue(
        validation.getEntityErrors() == null || validation.getEntityErrors().isEmpty(),
        "Expected entityErrors to be null or empty");
    assertTrue(
        validation.getConstraintErrors() == null || validation.getConstraintErrors().isEmpty(),
        "Expected constraintErrors to be null or empty");
  }

  @Test
  void testValidateContractRequestNameTooLong(TestNamespace ns) {
    Table table = createTestTable(ns);

    String longName = "x".repeat(300);
    CreateDataContract request =
        new CreateDataContract()
            .withName(longName)
            .withEntity(table.getEntityReference())
            .withDescription("Test name too long");

    ContractValidation validation =
        SdkClients.adminClient().dataContracts().validateContract(request);

    assertNotNull(validation);
    assertFalse(validation.getValid());
    // Validation error may be in entityErrors or constraintErrors depending on which validation
    // catches it
    boolean hasNameError =
        (validation.getEntityErrors() != null
                && validation.getEntityErrors().stream()
                    .anyMatch(e -> e.contains("256") || e.contains("name")))
            || (validation.getConstraintErrors() != null
                && validation.getConstraintErrors().stream()
                    .anyMatch(e -> e.contains("256") || e.contains("name")));
    assertTrue(hasNameError, "Expected validation error about name length");
  }

  @Test
  void testValidateContractRequestUnsupportedEntityType(TestNamespace ns) {
    Table table = createTestTable(ns);

    EntityReference fakeEntity =
        new EntityReference().withId(table.getId()).withType("unsupportedType");

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("unsupported_type"))
            .withEntity(fakeEntity)
            .withDescription("Test unsupported entity type");

    ContractValidation validation =
        SdkClients.adminClient().dataContracts().validateContract(request);

    assertNotNull(validation);
    assertFalse(validation.getValid());
    assertNotNull(validation.getConstraintErrors());
    assertTrue(
        validation.getConstraintErrors().stream()
            .anyMatch(e -> e.contains("not supported for data contracts")));
  }

  @Test
  void testValidateContractRequestSchemaFieldMismatch(TestNamespace ns) {
    Table table =
        createTestTable(
            ns,
            List.of(
                new Column().withName("id").withDataType(ColumnDataType.BIGINT),
                new Column()
                    .withName("name")
                    .withDataType(ColumnDataType.VARCHAR)
                    .withDataLength(255)));

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("schema_mismatch"))
            .withEntity(table.getEntityReference())
            .withDescription("Test schema field mismatch")
            .withSchema(
                List.of(
                    new Column().withName("nonexistent_column").withDataType(ColumnDataType.BIGINT),
                    new Column()
                        .withName("another_missing")
                        .withDataType(ColumnDataType.VARCHAR)
                        .withDataLength(255)));

    ContractValidation validation =
        SdkClients.adminClient().dataContracts().validateContract(request);

    assertNotNull(validation);
    assertFalse(validation.getValid());
    assertNotNull(validation.getSchemaValidation());
    assertEquals(2, validation.getSchemaValidation().getTotal());
    assertEquals(0, validation.getSchemaValidation().getPassed());
    assertEquals(2, validation.getSchemaValidation().getFailed());
    assertTrue(validation.getSchemaValidation().getFailedFields().contains("nonexistent_column"));
    assertTrue(validation.getSchemaValidation().getFailedFields().contains("another_missing"));
  }

  // Regression for the validate endpoints returning 500/404 instead of a structured
  // ContractValidation. Before the fix, validateContractWithoutThrowing let an unguarded second
  // validateSchemaFieldsAgainstEntity call throw (NPE for null entity, EntityNotFoundException
  // for a missing entity id) and the endpoints returned 500/404. These inputs must now return
  // 200 with a populated ContractValidation (valid=false).

  @Test
  void testValidateContractRequestNullEntityWithSchemaReturnsValidation(TestNamespace ns) {
    // Variant A: entity omitted, non-empty schema -> before the fix: HTTP 500 (NPE).
    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("validate_null_entity"))
            .withSchema(List.of(new Column().withName("a").withDataType(ColumnDataType.STRING)));

    ContractValidation validation =
        SdkClients.adminClient().dataContracts().validateContract(request);

    assertNotNull(validation);
    assertFalse(validation.getValid());
    assertNotNull(validation.getEntityErrors());
    assertTrue(
        validation.getEntityErrors().stream().anyMatch(e -> e.contains("entity")),
        "entityErrors must include the @NotNull violation for the null entity: "
            + validation.getEntityErrors());
    assertNotNull(
        validation.getConstraintErrors(),
        "the previously-unguarded NPE must now be collected as a constraint error");
    assertFalse(validation.getConstraintErrors().isEmpty());
  }

  @Test
  void testValidateContractRequestMissingEntityIdWithSchemaReturnsValidation(TestNamespace ns) {
    // Variant B: entity present but id does not resolve (supported type), non-empty schema ->
    // before the fix: HTTP 404 (EntityNotFoundException). A random UUID of type "table" will not
    // resolve.
    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("validate_missing_entity_id"))
            .withEntity(new EntityReference().withId(UUID.randomUUID()).withType("table"))
            .withSchema(List.of(new Column().withName("a").withDataType(ColumnDataType.STRING)));

    ContractValidation validation =
        SdkClients.adminClient().dataContracts().validateContract(request);

    assertNotNull(validation);
    assertFalse(validation.getValid());
    assertNotNull(validation.getConstraintErrors());
    assertFalse(
        validation.getConstraintErrors().isEmpty(),
        "the EntityNotFoundException must be recorded as a constraint error, not returned as 404");
  }

  @Test
  void testValidateContractRequestYamlNullEntityWithSchemaReturnsValidation(TestNamespace ns) {
    // Variant A through the YAML endpoint (POST /v1/dataContracts/validate/yaml). Before the
    // fix: HTTP 500 (NPE). The YAML body is a CreateDataContract with only name + schema.
    String yaml =
        "name: "
            + ns.prefix("validate_yaml_null_entity")
            + "\nschema:\n  - name: a\n    dataType: STRING\n";

    ContractValidation validation =
        SdkClients.adminClient().dataContracts().validateContractYaml(yaml);

    assertNotNull(validation);
    assertFalse(validation.getValid());
    assertNotNull(validation.getEntityErrors());
    assertTrue(validation.getEntityErrors().stream().anyMatch(e -> e.contains("entity")));
  }

  @Test
  void testValidateContractDoesNotCreateContract(TestNamespace ns) {
    Table table =
        createTestTable(ns, List.of(new Column().withName("id").withDataType(ColumnDataType.INT)));

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("validate_no_create"))
            .withEntity(table.getEntityReference())
            .withDescription("Validation should not create contract")
            .withSchema(List.of(new Column().withName("id").withDataType(ColumnDataType.INT)));

    ContractValidation validation =
        SdkClients.adminClient().dataContracts().validateContract(request);

    assertNotNull(validation);
    assertTrue(validation.getValid());

    // Verify that no contract was actually created
    assertThrows(
        OpenMetadataException.class,
        () -> SdkClients.adminClient().dataContracts().getByEntityId(table.getId(), "table"),
        "Validation should not create a contract");
  }

  @Test
  void testODCSValidationReturnsContractValidation(TestNamespace ns) {
    Table table =
        createTestTable(
            ns,
            List.of(
                new Column().withName("id").withDataType(ColumnDataType.INT),
                new Column()
                    .withName("name")
                    .withDataType(ColumnDataType.VARCHAR)
                    .withDataLength(255)));

    String yamlContent =
        "apiVersion: v3.1.0\n"
            + "kind: DataContract\n"
            + "id: "
            + ns.prefix("odcs_contract_validation")
            + "\n"
            + "name: "
            + ns.prefix("odcs_contract_validation")
            + "\n"
            + "version: '1.0.0'\n"
            + "status: active\n"
            + "schema:\n"
            + "  - name: id\n"
            + "    logicalType: integer\n"
            + "  - name: name\n"
            + "    logicalType: string\n";

    ContractValidation validation =
        SdkClients.adminClient()
            .dataContracts()
            .validateODCSYaml(yamlContent, table.getId(), "table");

    assertNotNull(validation);
    assertTrue(validation.getValid());
    assertNotNull(validation.getSchemaValidation());
    // entityErrors/constraintErrors may be null or empty list depending on serialization
    assertTrue(
        validation.getEntityErrors() == null || validation.getEntityErrors().isEmpty(),
        "Expected entityErrors to be null or empty");
    assertTrue(
        validation.getConstraintErrors() == null || validation.getConstraintErrors().isEmpty(),
        "Expected constraintErrors to be null or empty");
  }

  // ==================== ODCS v3.1.0 Compatibility Tests ====================

  @Test
  void testImportODCSYamlWithElementLevelQuality(TestNamespace ns) {
    Table table = createTestTable(ns);

    String yamlContent =
        "apiVersion: v3.1.0\n"
            + "kind: DataContract\n"
            + "id: "
            + UUID.randomUUID()
            + "\n"
            + "name: "
            + ns.prefix("elem_quality")
            + "\n"
            + "version: '1.0.0'\n"
            + "status: active\n"
            + "quality:\n"
            + "  - type: library\n"
            + "    metric: rowCount\n"
            + "    name: top_level_row_count\n"
            + "    mustBeGreaterThan: 0\n"
            + "schema:\n"
            + "  - name: "
            + table.getName()
            + "\n"
            + "    logicalType: object\n"
            + "    quality:\n"
            + "      - type: library\n"
            + "        metric: freshness\n"
            + "        name: table_freshness\n"
            + "    properties:\n"
            + "      - name: email\n"
            + "        logicalType: string\n"
            + "        quality:\n"
            + "          - type: sql\n"
            + "            name: email_format_check\n"
            + "            query: \"SELECT COUNT(*) FROM ${table} WHERE ${column} NOT LIKE '%@%'\"\n"
            + "            mustBe: 0\n"
            + "      - name: id\n"
            + "        logicalType: integer\n"
            + "      - name: name\n"
            + "        logicalType: string\n";

    DataContract imported =
        SdkClients.adminClient()
            .dataContracts()
            .importFromODCSYaml(yamlContent, table.getId(), "table");

    assertNotNull(imported);
    assertNotNull(imported.getOdcsQualityRules());
    assertEquals(3, imported.getOdcsQualityRules().size());

    ODCSQualityRule topLevelRule =
        imported.getOdcsQualityRules().stream()
            .filter(r -> "top_level_row_count".equals(r.getName()))
            .findFirst()
            .orElseThrow();
    assertEquals(ODCSQualityRule.OdcsQualityMetric.ROW_COUNT, topLevelRule.getMetric());

    ODCSQualityRule tableRule =
        imported.getOdcsQualityRules().stream()
            .filter(r -> "table_freshness".equals(r.getName()))
            .findFirst()
            .orElseThrow();
    assertEquals(table.getName(), tableRule.getColumn());

    ODCSQualityRule emailRule =
        imported.getOdcsQualityRules().stream()
            .filter(r -> "email_format_check".equals(r.getName()))
            .findFirst()
            .orElseThrow();
    assertEquals("email", emailRule.getColumn());
    assertEquals(ODCSQualityRule.Type.SQL, emailRule.getType());
  }

  @Test
  void testImportODCSYamlWithPropertyLevelQualityRoundTrip(TestNamespace ns) {
    Table table = createTestTable(ns);

    String yamlContent =
        "apiVersion: v3.1.0\n"
            + "kind: DataContract\n"
            + "id: "
            + UUID.randomUUID()
            + "\n"
            + "name: "
            + ns.prefix("prop_quality_rt")
            + "\n"
            + "version: '1.0.0'\n"
            + "status: active\n"
            + "schema:\n"
            + "  - name: "
            + table.getName()
            + "\n"
            + "    logicalType: object\n"
            + "    properties:\n"
            + "      - name: email\n"
            + "        logicalType: string\n"
            + "        quality:\n"
            + "          - type: library\n"
            + "            metric: nullValues\n"
            + "            mustBe: 0\n"
            + "            name: email_not_null\n"
            + "      - name: id\n"
            + "        logicalType: integer\n"
            + "      - name: name\n"
            + "        logicalType: string\n";

    DataContract imported =
        SdkClients.adminClient()
            .dataContracts()
            .importFromODCSYaml(yamlContent, table.getId(), "table");

    assertNotNull(imported);
    assertNotNull(imported.getOdcsQualityRules());
    assertEquals(1, imported.getOdcsQualityRules().size());
    assertEquals("email", imported.getOdcsQualityRules().get(0).getColumn());

    ODCSDataContract exported =
        SdkClients.adminClient().dataContracts().exportToODCS(imported.getId());

    assertNotNull(exported);
    assertNotNull(exported.getSchema());
    assertFalse(exported.getSchema().isEmpty());

    ODCSSchemaElement tableObject = exported.getSchema().get(0);
    assertNotNull(tableObject.getProperties());

    ODCSSchemaElement emailProp =
        tableObject.getProperties().stream()
            .filter(p -> "email".equals(p.getName()))
            .findFirst()
            .orElseThrow();
    assertNotNull(emailProp.getQuality());
    assertEquals(1, emailProp.getQuality().size());
    assertEquals("email_not_null", emailProp.getQuality().get(0).getName());

    assertNull(
        exported.getQuality(),
        "Top-level quality should be absent when all rules are column-level");
  }

  @Test
  void testImportODCSYamlWithTeamAsObject(TestNamespace ns) {
    Table table = createTestTable(ns);

    String yamlContent =
        "apiVersion: v3.1.0\n"
            + "kind: DataContract\n"
            + "id: "
            + UUID.randomUUID()
            + "\n"
            + "name: "
            + ns.prefix("team_obj")
            + "\n"
            + "version: '1.0.0'\n"
            + "status: active\n"
            + "team:\n"
            + "  members:\n"
            + "    - username: admin\n"
            + "      role: owner\n";

    DataContract imported =
        SdkClients.adminClient()
            .dataContracts()
            .importFromODCSYaml(yamlContent, table.getId(), "table");

    assertNotNull(imported);
    // admin user exists in the test environment, so it should resolve as owner
    assertNotNull(imported.getOwners());
    assertFalse(imported.getOwners().isEmpty());
  }

  @Test
  void testImportODCSYamlWithTeamAsArray(TestNamespace ns) {
    Table table = createTestTable(ns);

    String yamlContent =
        "apiVersion: v3.1.0\n"
            + "kind: DataContract\n"
            + "id: "
            + UUID.randomUUID()
            + "\n"
            + "name: "
            + ns.prefix("team_arr")
            + "\n"
            + "version: '1.0.0'\n"
            + "status: active\n"
            + "team:\n"
            + "  - username: admin\n"
            + "    role: owner\n";

    DataContract imported =
        SdkClients.adminClient()
            .dataContracts()
            .importFromODCSYaml(yamlContent, table.getId(), "table");

    assertNotNull(imported);
    assertNotNull(imported.getOwners());
    assertFalse(imported.getOwners().isEmpty());
  }

  @Test
  void testImportODCSYamlWithScalarApprovers(TestNamespace ns) {
    Table table = createTestTable(ns);

    String yamlContent =
        "apiVersion: v3.1.0\n"
            + "kind: DataContract\n"
            + "id: "
            + UUID.randomUUID()
            + "\n"
            + "name: "
            + ns.prefix("scalar_approvers")
            + "\n"
            + "version: '1.0.0'\n"
            + "status: active\n"
            + "roles:\n"
            + "  - role: analyst\n"
            + "    access: read\n"
            + "    firstLevelApprovers: manager@company.com\n"
            + "    secondLevelApprovers: director@company.com\n";

    DataContract imported =
        SdkClients.adminClient()
            .dataContracts()
            .importFromODCSYaml(yamlContent, table.getId(), "table");

    assertNotNull(imported);
    assertNotNull(imported.getSecurity());
    assertNotNull(imported.getSecurity().getPolicies());
    assertFalse(imported.getSecurity().getPolicies().isEmpty());
    assertTrue(
        imported
            .getSecurity()
            .getPolicies()
            .get(0)
            .getIdentities()
            .contains("manager@company.com"));
  }

  @Test
  void testImportODCSYamlWithArrayApprovers(TestNamespace ns) {
    Table table = createTestTable(ns);

    String yamlContent =
        "apiVersion: v3.1.0\n"
            + "kind: DataContract\n"
            + "id: "
            + UUID.randomUUID()
            + "\n"
            + "name: "
            + ns.prefix("array_approvers")
            + "\n"
            + "version: '1.0.0'\n"
            + "status: active\n"
            + "roles:\n"
            + "  - role: engineer\n"
            + "    access: readWrite\n"
            + "    firstLevelApprovers:\n"
            + "      - approver1@company.com\n"
            + "      - approver2@company.com\n";

    DataContract imported =
        SdkClients.adminClient()
            .dataContracts()
            .importFromODCSYaml(yamlContent, table.getId(), "table");

    assertNotNull(imported);
    assertNotNull(imported.getSecurity());
    assertNotNull(imported.getSecurity().getPolicies());
    assertEquals(1, imported.getSecurity().getPolicies().size());
    assertEquals(2, imported.getSecurity().getPolicies().get(0).getIdentities().size());
    assertTrue(
        imported
            .getSecurity()
            .getPolicies()
            .get(0)
            .getIdentities()
            .contains("approver1@company.com"));
    assertTrue(
        imported
            .getSecurity()
            .getPolicies()
            .get(0)
            .getIdentities()
            .contains("approver2@company.com"));
  }

  @Test
  void testImportODCSYamlWithAllV310Features(TestNamespace ns) {
    Table table = createTestTable(ns);

    String yamlContent =
        "apiVersion: v3.1.0\n"
            + "kind: DataContract\n"
            + "id: "
            + UUID.randomUUID()
            + "\n"
            + "name: "
            + ns.prefix("all_v310")
            + "\n"
            + "version: '1.0.0'\n"
            + "status: active\n"
            + "team:\n"
            + "  members:\n"
            + "    - username: admin\n"
            + "      role: owner\n"
            + "schema:\n"
            + "  - name: "
            + table.getName()
            + "\n"
            + "    logicalType: object\n"
            + "    quality:\n"
            + "      - type: library\n"
            + "        metric: rowCount\n"
            + "        name: table_row_count\n"
            + "        mustBeGreaterThan: 0\n"
            + "    properties:\n"
            + "      - name: email\n"
            + "        logicalType: string\n"
            + "        quality:\n"
            + "          - type: sql\n"
            + "            name: email_check\n"
            + "            query: \"SELECT COUNT(*) FROM ${table} WHERE ${column} NOT LIKE '%@%'\"\n"
            + "            mustBe: 0\n"
            + "      - name: id\n"
            + "        logicalType: integer\n"
            + "      - name: name\n"
            + "        logicalType: string\n"
            + "roles:\n"
            + "  - role: analyst\n"
            + "    access: read\n"
            + "    firstLevelApprovers: manager@company.com\n";

    DataContract imported =
        SdkClients.adminClient()
            .dataContracts()
            .importFromODCSYaml(yamlContent, table.getId(), "table");

    assertNotNull(imported);

    // Verify team object form was normalized
    assertNotNull(imported.getOwners());
    assertFalse(imported.getOwners().isEmpty());

    // Verify element-level quality rules were collected
    assertNotNull(imported.getOdcsQualityRules());
    assertEquals(2, imported.getOdcsQualityRules().size());

    // Verify scalar approvers were normalized
    assertNotNull(imported.getSecurity());
    assertNotNull(imported.getSecurity().getPolicies());
    assertTrue(
        imported
            .getSecurity()
            .getPolicies()
            .get(0)
            .getIdentities()
            .contains("manager@company.com"));
  }

  @Test
  void testValidateContractWithEmptySemanticsRuleDoesNotThrowNPE(TestNamespace ns) {
    Table table = createTestTable(ns);

    SemanticsRule emptyRule =
        new SemanticsRule()
            .withName("empty_rule")
            .withDescription("Rule with empty expression")
            .withRule("\"\"")
            .withEnabled(true);

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("empty_semantics"))
            .withEntity(table.getEntityReference())
            .withEntityStatus(EntityStatus.APPROVED)
            .withSemantics(List.of(emptyRule))
            .withDescription("Contract with an empty semantics rule");

    DataContract contract = createEntity(request);

    DataContractResult result = SdkClients.adminClient().dataContracts().validate(contract.getId());

    assertNotNull(result);
    assertNotNull(result.getSemanticsValidation());
    assertEquals(
        1,
        result.getSemanticsValidation().getFailed(),
        "Exactly one semantics rule (the empty one) should be marked as failed");
    assertEquals(
        1,
        result.getSemanticsValidation().getTotal(),
        "Total semantics rules evaluated should be exactly one for this contract");
    assertEquals(
        ContractExecutionStatus.Failed,
        result.getContractExecutionStatus(),
        "Empty rule should be treated as a failed semantics check");
  }

  /**
   * Regression guard for the 1.13.0 defect where {@code dataContract} was added to
   * FIELDS_STORED_AS_RELATIONSHIPS on TestSuite but the reverse edge {@code
   * testSuite CONTAINS dataContract} was never persisted on create. Symptom: contract validations
   * with quality expectations stayed at Running forever because
   * TestSuiteRepository.onTestSuiteExecutionComplete guards on testSuite.getDataContract() != null.
   * Fix: DataContractRepository.postCreateOrUpdate now writes the reverse relationship.
   *
   * <p>Assertion: after creating a contract with qualityExpectations, fetching the logical
   * TestSuite with {@code fields=dataContract} must return the DataContract EntityReference.
   */
  @Test
  void testDataContractCreatesReverseTestSuiteRelationship(TestNamespace ns) {
    Table table = createTestTable(ns);

    org.openmetadata.schema.tests.TestCase testCase =
        SdkClients.adminClient()
            .testCases()
            .create(
                new org.openmetadata.schema.api.tests.CreateTestCase()
                    .withName(ns.prefix("qe_tc"))
                    .withEntityLink("<#E::table::" + table.getFullyQualifiedName() + ">")
                    .withTestDefinition("tableRowCountToBeBetween")
                    .withParameterValues(
                        List.of(
                            new org.openmetadata.schema.tests.TestCaseParameterValue()
                                .withName("minValue")
                                .withValue("0"),
                            new org.openmetadata.schema.tests.TestCaseParameterValue()
                                .withName("maxValue")
                                .withValue("100"))));

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("dc_reverse_rel"))
            .withEntity(table.getEntityReference())
            .withEntityStatus(EntityStatus.APPROVED)
            .withQualityExpectations(List.of(testCase.getEntityReference()))
            .withDescription("Guard: reverse testSuite -> dataContract relationship is stored");

    DataContract contract = createEntity(request);
    assertNotNull(
        contract.getTestSuite(), "Contract with qualityExpectations must have a testSuite");

    org.openmetadata.schema.tests.TestSuite testSuite =
        SdkClients.adminClient()
            .testSuites()
            .get(contract.getTestSuite().getId().toString(), "dataContract");

    assertNotNull(
        testSuite.getDataContract(),
        "TestSuite.dataContract must be populated so onTestSuiteExecutionComplete can flip the "
            + "contract status when the pipeline finishes");
    assertEquals(
        contract.getId(),
        testSuite.getDataContract().getId(),
        "TestSuite.dataContract must point back at the owning contract");
  }

  /**
   * The UI's Replace import (#39904) is a single PUT that keeps the contract's name. It is safe
   * only because prepare rejects the contract before anything is written: if the test-suite step
   * ran first, a rejected Replace whose file has no qualityExpectations would drop the suite.
   */
  @Test
  void testRejectedPutUpdateLeavesContractAndTestSuiteUnchanged(TestNamespace ns) {
    Table table = createTestTable(ns);
    TestCase testCase =
        SdkClients.adminClient()
            .testCases()
            .create(
                new CreateTestCase()
                    .withName(ns.prefix("rejected_put_tc"))
                    .withEntityLink("<#E::table::" + table.getFullyQualifiedName() + ">")
                    .withTestDefinition("tableRowCountToBeBetween")
                    .withParameterValues(
                        List.of(
                            new TestCaseParameterValue().withName("minValue").withValue("0"),
                            new TestCaseParameterValue().withName("maxValue").withValue("100"))));
    DataContract contract =
        createEntity(
            new CreateDataContract()
                .withName(ns.prefix("rejected_put"))
                .withEntity(table.getEntityReference())
                .withQualityExpectations(List.of(testCase.getEntityReference())));
    assertNotNull(contract.getTestSuite());

    CreateDataContract rejectedReplace =
        new CreateDataContract()
            .withName(contract.getName())
            .withEntity(table.getEntityReference())
            .withSchema(
                List.of(new Column().withName("not_in_table").withDataType(ColumnDataType.STRING)));
    OpenMetadataException error =
        assertThrows(
            OpenMetadataException.class,
            () -> SdkClients.adminClient().dataContracts().createOrUpdate(rejectedReplace));
    assertEquals(400, error.getStatusCode());

    DataContract stored =
        SdkClients.adminClient()
            .dataContracts()
            .get(contract.getId().toString(), "qualityExpectations");
    assertEquals(contract.getVersion(), stored.getVersion());
    assertEquals(contract.getTestSuite().getId(), stored.getTestSuite().getId());
    assertEquals(1, stored.getQualityExpectations().size());
    assertNotNull(
        SdkClients.adminClient().testSuites().get(contract.getTestSuite().getId().toString()));
  }

  /**
   * Regression guard for the NaN qualityScore bug. When every test case referenced by a contract's
   * qualityExpectations is soft-deleted (without pruning qualityExpectations), the auto-created DQ
   * pipeline completion fires {@code onTestSuiteExecutionComplete -> updateContractDQResults ->
   * validateDQ}. There {@code testSuite.getTests()} is empty (Include.NON_DELETED) but
   * {@code testSuite.getTestCaseResultSummary()} still carries stale result rows (no
   * tc.deleted filter in the SQL), producing an empty post-filter testSummary — a 0/0.0
   * division that previously stored/broadcast "NaN". The fix short-circuits before the division
   * and keeps qualityScore null, matching the existing empty-suite baseline.
   */
  @Test
  void testDataContractDQNoNaNWhenAllReferencedTestsSoftDeleted(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTestTable(ns);

    // Create a test case referenced by the contract's qualityExpectations.
    TestCase tc =
        TestCaseBuilder.create(client)
            .name(ns.prefix("dq_nan_guard_tc"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    // Record a passing result so a row exists in data_quality_data_time_series. After the
    // soft-delete this stale row still surfaces from listLastTestCaseResultsForTestSuite (no
    // tc.deleted filter) while testSuite.getTests() excludes it (Include.NON_DELETED).
    client.testCaseResults().forTestCase(tc.getFullyQualifiedName()).passed().create();

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("dq_nan_guard"))
            .withEntity(table.getEntityReference())
            .withEntityStatus(EntityStatus.APPROVED)
            .withQualityExpectations(List.of(tc.getEntityReference()))
            .withDescription(
                "Guard: qualityScore must not be NaN when all referenced tests are soft-deleted");
    DataContract contract = createEntity(request);
    assertNotNull(
        contract.getTestSuite(), "Contract with qualityExpectations must have a testSuite");

    // Validate to create a Running/initial DataContractResult. Deploy is best-effort; an Airflow
    // outage must not prevent the latest result from existing (updateContractDQResults calls
    // getLatestResult which throws otherwise).
    try {
      client.dataContracts().validate(contract.getId());
    } catch (Exception e) {
      // deployAndTriggerDQValidation may fail without Airflow — the latest result still exists
    }

    // Fetch the contract's test suite + pipeline (created in postCreateOrUpdate)
    TestSuite testSuite =
        client.testSuites().get(contract.getTestSuite().getId().toString(), "pipelines");
    assertNotNull(testSuite.getPipelines(), "Contract test suite must have a pipeline");
    assertFalse(testSuite.getPipelines().isEmpty(), "Contract test suite must have a pipeline");

    IngestionPipeline pipeline =
        client.ingestionPipelines().get(testSuite.getPipelines().get(0).getId().toString());

    // Soft-delete EVERY referenced test case without touching qualityExpectations.
    client.testCases().delete(tc.getId().toString());

    // Trigger pipeline completion — fires onTestSuiteExecutionComplete -> updateContractDQResults
    // -> validateDQ (the buggy method).
    putPipelineStatus(client, pipeline, PipelineStatusType.SUCCESS);

    // Wait for the async DQ update.
    Awaitility.await("contract result reflects DQ validation with all tests soft-deleted")
        .atMost(Duration.ofSeconds(30))
        .pollInterval(Duration.ofSeconds(2))
        .untilAsserted(
            () -> {
              DataContractResult result =
                  SdkClients.adminClient().dataContracts().getLatestResult(contract.getId());
              assertNotNull(result, "Contract must have a latest result after DQ validation");
              QualityValidation qv = result.getQualityValidation();
              assertNotNull(qv, "Quality validation must be populated after DQ update");
              assertNull(
                  qv.getQualityScore(),
                  "qualityScore must be null (not NaN) when all referenced test cases are soft-deleted");
            });
  }

  /**
   * Regression guard for the contract-update NPE that fired when the contract's logical TestSuite
   * was soft-deleted through the Data Quality API. {@code getOrCreateTestSuite} resolved the
   * {@code DataContract.testSuite} reference with {@code Include.NON_DELETED}, got {@code null}
   * for the soft-deleted suite, returned it, and {@code updateTestSuiteTests} dereferenced it — a
   * permanent {@code NullPointerException} / HTTP 500 on every subsequent PUT/PATCH of the
   * contract, even unrelated edits. The fix restores the soft-deleted suite (or re-creates it when
   * the reference is fully dangling) and re-links the contract, so the update succeeds.
   *
   * <p>Reproduces the original trigger: create a contract with qualityExpectations (which mints a
   * logical TestSuite + DQ pipeline), soft-delete that suite directly via the DQ API (which does
   * <em>not</em> clear {@code DataContract.testSuite}), then PATCH the contract's display name.
   * Pre-fix the PATCH returned HTTP 500; with the fix it returns 200 and the suite is restored.
   */
  @Test
  void testUpdateContractAfterTestSuiteSoftDeleted(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTestTable(ns);

    // Create a test case referenced by the contract's qualityExpectations.
    TestCase tc =
        TestCaseBuilder.create(client)
            .name(ns.prefix("qe_dangling_suite"))
            .forTable(table)
            .testDefinition("tableRowCountToBeBetween")
            .parameter("minValue", "0")
            .parameter("maxValue", "100")
            .create();
    TestCase deletedTest =
        TestCaseBuilder.create(client)
            .name(ns.prefix("qe_deleted_before_suite"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    // Create the contract with quality expectations; this mints a logical TestSuite and a DQ
    // ingestion pipeline (postCreateOrUpdate) and links the contract's testSuite reference.
    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("dc_dangling_suite"))
            .withEntity(table.getEntityReference())
            .withEntityStatus(EntityStatus.APPROVED)
            .withQualityExpectations(
                List.of(tc.getEntityReference(), deletedTest.getEntityReference()))
            .withDescription(
                "Guard: contract update must survive its test suite being soft-deleted");
    DataContract contract = createEntity(request);
    assertNotNull(
        contract.getTestSuite(), "Contract with qualityExpectations must have a testSuite");
    UUID suiteId = contract.getTestSuite().getId();

    // Sanity: the suite is live and resolvable before the soft-delete.
    TestSuite suite = client.testSuites().get(suiteId.toString(), "tests,pipelines");
    assertNotNull(suite);
    assertFalse(Boolean.TRUE.equals(suite.getDeleted()), "Suite must start non-deleted");
    assertNotNull(suite.getPipelines());
    assertEquals(1, suite.getPipelines().size());
    UUID pipelineId = suite.getPipelines().getFirst().getId();

    client.testCases().delete(deletedTest.getId().toString());
    assertTrue(
        client
            .testCases()
            .get(deletedTest.getId().toString(), null, Include.ALL.value())
            .getDeleted());

    // Soft-delete the suite through the standard Data Quality DELETE endpoint. This flips
    // deleted=true on the suite (and its DQ pipeline) but leaves DataContract.testSuite pointing
    // at it — the dangling reference the bug turns into a permanent HTTP 500.
    client.testSuites().delete(suiteId.toString());

    // Confirm the suite is now soft-deleted (NON_DELETED no longer finds it), while the contract
    // still carries the reference. This pins the trigger condition the bug relies on.
    OpenMetadataException notFound =
        assertThrows(
            OpenMetadataException.class,
            () -> client.testSuites().get(suiteId.toString(), "tests,pipelines"),
            "Soft-deleted suite must be invisible to the default NON_DELETED fetch");
    assertTrue(
        notFound.getMessage().contains("404") || notFound.getMessage().contains("not found"),
        "Fetch of soft-deleted suite should surface a 404/not-found error, got: " + notFound);
    DataContract preUpdate = getEntity(contract.getId().toString());
    assertNotNull(
        preUpdate.getTestSuite(),
        "Contract must still carry the dangling testSuite reference after the suite is "
            + "soft-deleted (the DELETE endpoint does not clear it)");

    // PATCH the contract on a field unrelated to DQ (display name). Pre-fix this throws because
    // getOrCreateTestSuite returns null into updateTestSuiteTests; with the fix it succeeds and
    // re-links a live suite.
    DataContract toPatch = getEntity(contract.getId().toString());
    toPatch.setDisplayName("Updated after suite soft-delete");
    DataContract updated = patchEntity(contract.getId().toString(), toPatch);
    assertEquals(
        "Updated after suite soft-delete",
        updated.getDisplayName(),
        "The contract PATCH must succeed after its test suite was soft-deleted");
    assertNotNull(
        updated.getTestSuite(),
        "The updated contract must still carry a test suite reference (the fix re-links it)");
    assertEquals(
        suiteId,
        updated.getTestSuite().getId(),
        "The restored suite keeps the same id, so the contract reference stays stable");

    // The suite is back as a live, non-deleted entity (the fix restored it).
    TestSuite restoredSuite = client.testSuites().get(suiteId.toString(), "tests,pipelines");
    assertNotNull(restoredSuite, "Restored suite must be visible again to NON_DELETED fetches");
    assertFalse(
        Boolean.TRUE.equals(restoredSuite.getDeleted()), "Restored suite must have deleted=false");
    assertEquals(
        List.of(pipelineId),
        restoredSuite.getPipelines().stream().map(EntityReference::getId).toList());
    assertFalse(client.ingestionPipelines().get(pipelineId.toString()).getDeleted());
    assertTrue(
        client
            .testCases()
            .get(deletedTest.getId().toString(), null, Include.ALL.value())
            .getDeleted(),
        "Recovering the contract's suite must not restore independently deleted tests");
    assertEquals(
        List.of(tc.getId()),
        restoredSuite.getTests().stream().map(EntityReference::getId).toList());

    // A second update still succeeds — the recovery is not a one-shot side effect that leaves the
    // contract stuck on the next edit.
    DataContract toPatch2 = getEntity(contract.getId().toString());
    toPatch2.setDescription("Second update after suite soft-delete");
    DataContract updated2 = patchEntity(contract.getId().toString(), toPatch2);
    assertEquals("Second update after suite soft-delete", updated2.getDescription());

    // The test case referenced by the contract is still linked to the restored suite, so DQ
    // validation works against the same tests.
    TestSuite suiteWithTests = client.testSuites().get(suiteId.toString(), "tests");
    assertNotNull(
        suiteWithTests.getTests(),
        "Restored suite must retain its test case associations (soft-delete keeps the rows)");
    assertTrue(
        suiteWithTests.getTests().stream().anyMatch(t -> tc.getId().equals(t.getId())),
        "The DQ test case referenced by the contract's qualityExpectations must still be linked "
            + "to the restored suite");

    // Removing the qualityExpectations (the only previously-working escape hatch) must still
    // clean the suite up — guard against a regression that flips the suite back from soft-deleted
    // but then forgets to hard-delete it when the user drops the qualityExpectations.
    DataContract toPatch3 = getEntity(contract.getId().toString());
    toPatch3.setQualityExpectations(List.of());
    DataContract droppedQE = patchEntity(contract.getId().toString(), toPatch3);
    assertNull(
        droppedQE.getTestSuite(),
        "Removing all qualityExpectations must clear DataContract.testSuite");
    OpenMetadataException suiteGone =
        assertThrows(
            OpenMetadataException.class,
            () -> client.testSuites().get(suiteId.toString(), "tests,pipelines"),
            "After dropping the contract's qualityExpectations the contract's suite must be gone");
    assertTrue(
        suiteGone.getMessage().contains("404") || suiteGone.getMessage().contains("not found"),
        "Suite must be unretrievable once the qualityExpectations drop hard-deletes it");
  }

  /**
   * Variant of {@link #testUpdateContractAfterTestSuiteSoftDeleted} for the harder-to-hit case
   * where the suite is hard-deleted out-of-band (e.g. by an admin running a hard-delete on the DQ
   * API), leaving a fully dangling reference. The fix must fall through to mint a brand-new
   * logical suite and re-link the contract, rather than crashing on the missing row.
   */
  @Test
  void testUpdateContractAfterTestSuiteHardDeleted(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTestTable(ns);

    TestCase tc =
        TestCaseBuilder.create(client)
            .name(ns.prefix("qe_dangling_hard_delete"))
            .forTable(table)
            .testDefinition("tableRowCountToBeBetween")
            .parameter("minValue", "0")
            .parameter("maxValue", "100")
            .create();

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("dc_dangling_hard_delete"))
            .withEntity(table.getEntityReference())
            .withEntityStatus(EntityStatus.APPROVED)
            .withQualityExpectations(List.of(tc.getEntityReference()))
            .withDescription(
                "Guard: contract update must survive its test suite being hard-deleted");
    DataContract contract = createEntity(request);
    assertNotNull(contract.getTestSuite());
    UUID suiteId = contract.getTestSuite().getId();

    // Hard-delete the suite through the DQ DELETE endpoint (recursive hard-delete, since a logical
    // suite does not own the test cases it aggregates).
    java.util.Map<String, String> hardDeleteParams = new java.util.HashMap<>();
    hardDeleteParams.put("hardDelete", "true");
    client.testSuites().delete(suiteId.toString(), hardDeleteParams);

    // The row is gone, but the contract still references it.
    assertThrows(
        OpenMetadataException.class,
        () -> client.testSuites().get(suiteId.toString(), "tests,pipelines"),
        "Hard-deleted suite must be gone entirely");
    DataContract preUpdate = getEntity(contract.getId().toString());
    assertNotNull(preUpdate.getTestSuite(), "The contract still carries the dangling reference");

    // The fix must mint a brand-new suite (no fqnHash collision because the row is gone) and
    // re-link the contract to it. Update must not crash.
    DataContract toPatch = getEntity(contract.getId().toString());
    toPatch.setDisplayName("Updated after suite hard-delete");
    DataContract updated = patchEntity(contract.getId().toString(), toPatch);
    assertEquals("Updated after suite hard-delete", updated.getDisplayName());
    assertNotNull(updated.getTestSuite(), "The fix must re-link a new suite to the contract");
    assertNotEquals(
        suiteId,
        updated.getTestSuite().getId(),
        "Hard-deleted suite is gone, so the fix mints a new suite with a different id");

    // The new suite is live and the contract references it consistently.
    TestSuite newSuite =
        client.testSuites().get(updated.getTestSuite().getId().toString(), "tests");
    assertNotNull(newSuite);
    assertFalse(Boolean.TRUE.equals(newSuite.getDeleted()));
  }

  private void putPipelineStatus(
      OpenMetadataClient client, IngestionPipeline pipeline, PipelineStatusType statusType) {
    PipelineStatus status =
        new PipelineStatus()
            .withPipelineState(statusType)
            .withRunId(UUID.randomUUID().toString())
            .withTimestamp(System.currentTimeMillis());
    String path =
        "/v1/services/ingestionPipelines/" + pipeline.getFullyQualifiedName() + "/pipelineStatus";
    client.getHttpClient().execute(HttpMethod.PUT, path, status, PipelineStatus.class);
  }

  // ---------------------------------------------------------------------------------------------
  // ODCS quality rules -> OpenMetadata test cases
  // ---------------------------------------------------------------------------------------------

  private static final List<Column> QUALITY_RULE_COLUMNS =
      List.of(
          new Column().withName("id").withDataType(ColumnDataType.BIGINT),
          new Column().withName("status").withDataType(ColumnDataType.VARCHAR).withDataLength(32),
          new Column().withName("email").withDataType(ColumnDataType.VARCHAR).withDataLength(255),
          new Column().withName("updated_at").withDataType(ColumnDataType.TIMESTAMP));

  private static String odcsWithExportableQualityRules(String contractName, String tableName) {
    return odcsWithQualityRules(contractName, tableName)
            .replace(
                "rule: validValues\n            validValues: [open, closed]",
                "metric: invalidValues\n            arguments:\n              validValues: [open, closed]\n            mustBe: 0")
            .replace(
                "metric: freshness\n            mustBeLessOrEqualTo: 24\n            unit: hours",
                "type: text\n            description: Freshness is defined by the contract SLA")
        + "slaProperties:\n  - property: freshness\n    value: 24\n    unit: h\n    element: updated_at\n";
  }

  private static String odcsWithQualityRules(String contractName, String tableName) {
    return """
        apiVersion: v3.1.0
        kind: DataContract
        id: %s
        name: %s
        version: "1.0.0"
        status: active
        schema:
          - name: %s
            logicalType: object
            quality:
              - name: Row count range
                metric: rowCount
                mustBeBetween: [1, 1000]
              - name: No blank emails
                type: sql
                query: SELECT COUNT(*) FROM ${object} WHERE email = ''
                mustBe: 0
            properties:
              - name: id
                logicalType: integer
                quality:
                  - name: Id is set
                    metric: nullValues
                    mustBe: 0
                  - name: Id is unique
                    metric: duplicateValues
                    mustBe: 0
              - name: status
                logicalType: string
                quality:
                  - name: Known status
                    type: library
                    rule: validValues
                    validValues: [open, closed]
              - name: email
                logicalType: string
                quality:
                  - name: Email format
                    metric: invalidValues
                    arguments:
                      pattern: "^[^@]+@[^@]+$"
                    mustBeLessOrEqualTo: 5
                    unit: percent
              - name: updated_at
                logicalType: timestamp
                quality:
                  - name: Updated recently
                    metric: freshness
                    mustBeLessOrEqualTo: 24
                    unit: hours
        quality:
          - name: Steward review
            type: text
          - name: GX check
            type: custom
            engine: greatExpectations
            implementation: "type: expect_column_values_to_not_be_null"
        """
        .formatted(UUID.randomUUID(), contractName, tableName);
  }

  private static TestCase testCaseNamed(DataContract contract, String name) {
    EntityReference reference =
        contract.getQualityExpectations().stream()
            .filter(candidate -> name.equals(candidate.getName()))
            .findFirst()
            .orElseThrow(() -> new AssertionError("No quality expectation named " + name));
    return SdkClients.adminClient().testCases().get(reference.getId().toString(), "testDefinition");
  }

  private static String parameter(TestCase testCase, String name) {
    return testCase.getParameterValues().stream()
        .filter(parameter -> name.equals(parameter.getName()))
        .map(TestCaseParameterValue::getValue)
        .findFirst()
        .orElse(null);
  }

  private static List<String> qualityExpectationNames(DataContract contract) {
    return contract.getQualityExpectations().stream()
        .map(EntityReference::getName)
        .sorted()
        .toList();
  }

  @Test
  void testODCSImportTurnsQualityRulesIntoTestCases(TestNamespace ns) {
    Table table = createTestTable(ns, QUALITY_RULE_COLUMNS);

    DataContract contract =
        SdkClients.adminClient()
            .dataContracts()
            .importFromODCSYaml(
                odcsWithQualityRules(ns.prefix("odcs_tests"), table.getName()),
                table.getId(),
                "table");

    assertEquals(
        List.of(
            "odcs_email_format",
            "odcs_id_is_set",
            "odcs_id_is_unique",
            "odcs_known_status",
            "odcs_no_blank_emails",
            "odcs_row_count_range"),
        qualityExpectationNames(contract));
    assertNotNull(contract.getTestSuite(), "Linked test cases must get the contract test suite");
    assertEquals(9, contract.getOdcsQualityRules().size(), "Every rule stays on the contract");

    TestCase rowCount = testCaseNamed(contract, "odcs_row_count_range");
    assertEquals("tableRowCountToBeBetween", rowCount.getTestDefinition().getFullyQualifiedName());
    assertEquals("1", parameter(rowCount, "minValue"));
    assertEquals("1000", parameter(rowCount, "maxValue"));

    TestCase knownStatus = testCaseNamed(contract, "odcs_known_status");
    assertEquals(
        "<#E::table::" + table.getFullyQualifiedName() + "::columns::status>",
        knownStatus.getEntityLink());
    assertEquals("true", parameter(knownStatus, "matchEnum"));

    TestCase emailFormat = testCaseNamed(contract, "odcs_email_format");
    assertEquals("5", parameter(emailFormat, "threshold"));
    assertEquals("PERCENTAGE", parameter(emailFormat, "thresholdUnit"));

    TestCase blankEmails = testCaseNamed(contract, "odcs_no_blank_emails");
    assertTrue(
        parameter(blankEmails, "sqlExpression").contains(table.getName()),
        "The ${object} placeholder must be replaced with the table");
  }

  @Test
  void testODCSImportFreshnessRuleSetsContractRefreshFrequency(TestNamespace ns) {
    Table table = createTestTable(ns, QUALITY_RULE_COLUMNS);

    DataContract contract =
        SdkClients.adminClient()
            .dataContracts()
            .importFromODCSYaml(
                odcsWithQualityRules(ns.prefix("odcs_fresh"), table.getName()),
                table.getId(),
                "table");

    assertNotNull(contract.getSla());
    assertEquals(24, contract.getSla().getRefreshFrequency().getInterval());
    assertEquals("hour", contract.getSla().getRefreshFrequency().getUnit().value());
    assertEquals(
        FullyQualifiedName.add(table.getFullyQualifiedName(), "updated_at"),
        contract.getSla().getColumnName());
  }

  @Test
  void testODCSImportPointsTheSlaElementAtTheTableColumn(TestNamespace ns) {
    Table table = createTestTable(ns, QUALITY_RULE_COLUMNS);
    String yaml =
        """
        apiVersion: v3.1.0
        kind: DataContract
        id: %s
        name: %s
        version: "1.0.0"
        status: active
        slaProperties:
          - property: freshness
            value: 1
            unit: d
            element: %s.UPDATED_AT
        """
            .formatted(
                ns.prefix("odcs_sla_element"), ns.prefix("odcs_sla_element"), table.getName());

    DataContract contract =
        SdkClients.adminClient()
            .dataContracts()
            .importFromODCSYaml(yaml, table.getId(), "table", false);

    assertEquals(
        FullyQualifiedName.add(table.getFullyQualifiedName(), "updated_at"),
        contract.getSla().getColumnName());
    ODCSDataContract exported =
        SdkClients.adminClient().dataContracts().exportToODCS(contract.getId());
    assertEquals("updated_at", exported.getSlaProperties().getFirst().getElement());
  }

  @Test
  void testODCSImportCanKeepQualityRulesWithoutCreatingTestCases(TestNamespace ns) {
    Table table = createTestTable(ns, QUALITY_RULE_COLUMNS);

    DataContract contract =
        SdkClients.adminClient()
            .dataContracts()
            .importFromODCSYaml(
                odcsWithQualityRules(ns.prefix("odcs_no_tests"), table.getName()),
                table.getId(),
                "table",
                false);

    assertTrue(nullOrEmpty(contract.getQualityExpectations()));
    assertNull(contract.getTestSuite());
    assertEquals(9, contract.getOdcsQualityRules().size());
  }

  @Test
  void testODCSReimportUpdatesTheSameTestCases(TestNamespace ns) {
    Table table = createTestTable(ns, QUALITY_RULE_COLUMNS);
    String yaml = odcsWithQualityRules(ns.prefix("odcs_reimport"), table.getName());
    DataContract first =
        SdkClients.adminClient()
            .dataContracts()
            .createOrUpdateFromODCSYaml(yaml, table.getId(), "table");

    DataContract second =
        SdkClients.adminClient()
            .dataContracts()
            .createOrUpdateFromODCSYaml(
                yaml.replace("mustBeBetween: [1, 1000]", "mustBeBetween: [1, 5000]"),
                table.getId(),
                "table");

    assertEquals(
        first.getQualityExpectations().stream().map(EntityReference::getId).sorted().toList(),
        second.getQualityExpectations().stream().map(EntityReference::getId).sorted().toList());
    assertEquals("5000", parameter(testCaseNamed(second, "odcs_row_count_range"), "maxValue"));
  }

  @Test
  void testODCSReplaceKeepsATestThatChangedDuringImport(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Table table = createTestTable(ns, QUALITY_RULE_COLUMNS);
    String yaml =
        odcsWithQualityRules(ns.prefix("odcs_replace_conflict"), table.getName())
                .split("\nquality:\n", 2)[0]
            + "\n";
    DataContract first =
        admin.dataContracts().createOrUpdateFromODCSYaml(yaml, table.getId(), "table");
    TestCase existing = testCaseNamed(first, "odcs_row_count_range");
    DataContractResource resource =
        new DataContractResource(
            authorizerWithConcurrentTestEdit(admin, existing), new DefaultLimits());

    UriInfo uriInfo = mock(UriInfo.class);
    when(uriInfo.getBaseUri()).thenReturn(URI.create(SdkClients.baseUrl() + "/api/"));
    try (Response response =
        resource.createOrUpdateFromODCSYaml(
            uriInfo,
            new CatalogSecurityContext(
                () -> "admin", "http", CatalogSecurityContext.OPENID_AUTH, java.util.Set.of()),
            table.getId(),
            "table",
            "replace",
            null,
            true,
            yaml.replace("mustBeBetween: [1, 1000]", "mustBeBetween: [1, 5000]"))) {
      assertEquals(200, response.getStatus());
      assertEquals("1", response.getHeaderString("X-OpenMetadata-Skipped-Quality-Rules"));
    }
    DataContract stored = getEntityByName(first.getFullyQualifiedName());
    TestCase stillLinked = testCaseNamed(stored, "odcs_row_count_range");
    assertEquals(first.getTestSuite().getId(), stored.getTestSuite().getId());
    assertEquals(existing.getId(), stillLinked.getId());
    assertEquals("concurrent edit", stillLinked.getDescription());
    assertEquals("1000", parameter(stillLinked, "maxValue"));
  }

  private static DefaultAuthorizer authorizerWithConcurrentTestEdit(
      OpenMetadataClient admin, TestCase existing) {
    return new DefaultAuthorizer() {
      @Override
      public void authorizeRequests(
          SecurityContext context, List<AuthRequest> requests, AuthorizationLogic logic) {
        super.authorizeRequests(context, requests, logic);
        if (requests.stream()
            .anyMatch(
                request ->
                    Entity.TEST_CASE.equals(request.operationContext().getResource())
                        && existing
                            .getId()
                            .equals(request.resourceContext().getEntity().getId()))) {
          String id = existing.getId().toString();
          admin
              .testCases()
              .update(id, admin.testCases().get(id).withDescription("concurrent edit"));
        }
      }
    };
  }

  @Test
  void testODCSMergeImportKeepsTheContractsOwnTestCases(TestNamespace ns) {
    Table table = createTestTable(ns, QUALITY_RULE_COLUMNS);
    TestCase ownTest =
        TestCaseBuilder.create(SdkClients.adminClient())
            .name(ns.prefix("own_row_count"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();
    DataContract existing =
        createEntity(
            new CreateDataContract()
                .withName(ns.prefix("odcs_merge_keep"))
                .withEntity(table.getEntityReference())
                .withQualityExpectations(List.of(ownTest.getEntityReference())));
    String withoutRules =
        """
        apiVersion: v3.1.0
        kind: DataContract
        id: %s
        name: %s
        version: "1.0.0"
        status: active
        description:
          purpose: Merged from ODCS
        """
            .formatted(UUID.randomUUID(), existing.getName());

    DataContract merged =
        SdkClients.adminClient()
            .dataContracts()
            .createOrUpdateFromODCSYaml(withoutRules, table.getId(), "table", "merge");

    assertEquals(
        List.of(ownTest.getId()),
        merged.getQualityExpectations().stream().map(EntityReference::getId).toList());
    assertEquals(existing.getTestSuite().getId(), merged.getTestSuite().getId());
  }

  @Test
  void testODCSReplaceImportUnlinksRemovedRulesWithoutDeletingTheirTestCases(TestNamespace ns) {
    Table table = createTestTable(ns, QUALITY_RULE_COLUMNS);
    String contractName = ns.prefix("odcs_replace_unlink");
    DataContract first =
        SdkClients.adminClient()
            .dataContracts()
            .createOrUpdateFromODCSYaml(
                odcsWithQualityRules(contractName, table.getName()), table.getId(), "table");
    TestCase dropped = testCaseNamed(first, "odcs_id_is_unique");
    String onlyRowCount =
        """
        apiVersion: v3.1.0
        kind: DataContract
        id: %s
        name: %s
        version: "1.0.0"
        status: active
        schema:
          - name: %s
            logicalType: object
            quality:
              - name: Row count range
                metric: rowCount
                mustBeBetween: [1, 1000]
        """
            .formatted(UUID.randomUUID(), contractName, table.getName());

    DataContract replaced =
        SdkClients.adminClient()
            .dataContracts()
            .createOrUpdateFromODCSYaml(onlyRowCount, table.getId(), "table", "replace");

    assertEquals(List.of("odcs_row_count_range"), qualityExpectationNames(replaced));
    assertEquals(
        dropped.getId(),
        SdkClients.adminClient().testCases().get(dropped.getId().toString()).getId(),
        "Unlinked test cases keep their history");
  }

  @Test
  void testODCSExportIncludesTheContractsOwnTestCasesOnce(TestNamespace ns) {
    Table table = createTestTable(ns, QUALITY_RULE_COLUMNS);
    TestCase ownTest =
        TestCaseBuilder.create(SdkClients.adminClient())
            .name(ns.prefix("own_row_count"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();
    DataContract contract =
        createEntity(
            new CreateDataContract()
                .withName(ns.prefix("odcs_export_native"))
                .withEntity(table.getEntityReference())
                .withQualityExpectations(List.of(ownTest.getEntityReference())));
    contract =
        SdkClients.adminClient()
            .dataContracts()
            .createOrUpdateFromODCSYaml(
                odcsWithExportableQualityRules(contract.getName(), table.getName()),
                table.getId(),
                "table",
                "merge");

    String exported = SdkClients.adminClient().dataContracts().exportToODCSYaml(contract.getId());
    DataContract reimported =
        SdkClients.adminClient()
            .dataContracts()
            .createOrUpdateFromODCSYaml(exported, table.getId(), "table", "merge");

    assertTrue(exported.contains(ownTest.getName()), "The contract's own test case is exported");
    assertEquals(7, contract.getQualityExpectations().size());
    assertEquals(
        contract.getQualityExpectations().stream().map(EntityReference::getId).sorted().toList(),
        reimported.getQualityExpectations().stream().map(EntityReference::getId).sorted().toList(),
        "Re-importing the export must not create duplicate test cases");
  }

  @Test
  void testODCSImportNeedsPermissionToCreateTestCases(TestNamespace ns) {
    Table table = createTestTable(ns, QUALITY_RULE_COLUMNS);
    OpenMetadataClient contractAuthor = contractAuthorWithoutTestPermissions(ns);
    String yaml = odcsWithQualityRules(ns.prefix("odcs_no_permission"), table.getName());

    OpenMetadataException denied =
        assertThrows(
            OpenMetadataException.class,
            () -> contractAuthor.dataContracts().importFromODCSYaml(yaml, table.getId(), "table"));
    DataContract withoutTests =
        contractAuthor.dataContracts().importFromODCSYaml(yaml, table.getId(), "table", false);

    assertEquals(403, denied.getStatusCode());
    assertTrue(nullOrEmpty(withoutTests.getQualityExpectations()));
  }

  @Test
  void testODCSImportWritesNoTestCasesWhenTheTableAlreadyHasAContract(TestNamespace ns) {
    Table table = createTestTable(ns, QUALITY_RULE_COLUMNS);
    String yaml = odcsWithQualityRules(ns.prefix("odcs_second_contract"), table.getName());
    SdkClients.adminClient()
        .dataContracts()
        .importFromODCSYaml(yaml, table.getId(), "table", false);

    OpenMetadataException rejected =
        assertThrows(
            OpenMetadataException.class,
            () ->
                SdkClients.adminClient()
                    .dataContracts()
                    .importFromODCSYaml(yaml, table.getId(), "table"));

    assertEquals(400, rejected.getStatusCode());
    assertNoOdcsTestCasesOn(table);
  }

  @Test
  void testODCSImportWritesNoTestCasesWithoutPermissionForTheContract(TestNamespace ns) {
    Table table = createTestTable(ns, QUALITY_RULE_COLUMNS);
    OpenMetadataClient testAuthor = testAuthorWithoutContractPermissions(ns);
    String yaml = odcsWithQualityRules(ns.prefix("odcs_no_contract_permission"), table.getName());

    OpenMetadataException denied =
        assertThrows(
            OpenMetadataException.class,
            () -> testAuthor.dataContracts().importFromODCSYaml(yaml, table.getId(), "table"));

    assertEquals(403, denied.getStatusCode());
    assertNoOdcsTestCasesOn(table);
  }

  @Test
  void testODCSReplaceImportWithoutCreatingTestCasesKeepsTheContractsTestCases(TestNamespace ns) {
    Table table = createTestTable(ns, QUALITY_RULE_COLUMNS);
    TestCase ownTest =
        TestCaseBuilder.create(SdkClients.adminClient())
            .name(ns.prefix("own_row_count"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();
    DataContract existing =
        createEntity(
            new CreateDataContract()
                .withName(ns.prefix("odcs_replace_keep"))
                .withEntity(table.getEntityReference())
                .withQualityExpectations(List.of(ownTest.getEntityReference())));

    DataContract replaced =
        SdkClients.adminClient()
            .dataContracts()
            .createOrUpdateFromODCSYaml(
                odcsWithQualityRules(existing.getName(), table.getName()),
                table.getId(),
                "table",
                "replace",
                false);

    assertEquals(
        List.of(ownTest.getId()),
        replaced.getQualityExpectations().stream().map(EntityReference::getId).toList());
    assertEquals(existing.getTestSuite().getId(), replaced.getTestSuite().getId());
    assertEquals(9, replaced.getOdcsQualityRules().size());
  }

  @Test
  void testODCSImportLinksAnExistingTestCaseOnlyWhenItRunsTheSameTest(TestNamespace ns) {
    Table table = createTestTable(ns, QUALITY_RULE_COLUMNS);
    TestCase sameTest =
        TestCaseBuilder.create(SdkClients.adminClient())
            .name("exact_rows")
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();
    TestCase otherParameters =
        TestCaseBuilder.create(SdkClients.adminClient())
            .name("row_count_range")
            .forTable(table)
            .testDefinition("tableRowCountToBeBetween")
            .parameter("minValue", "1")
            .parameter("maxValue", "50")
            .create();
    String yaml =
        """
        apiVersion: v3.1.0
        kind: DataContract
        id: %s
        name: %s
        version: "1.0.0"
        status: active
        schema:
          - name: %s
            logicalType: object
            quality:
              - id: exact_rows
                name: Exact rows
                metric: rowCount
                mustBe: 100
              - id: row_count_range
                name: Row count range
                metric: rowCount
                mustBeBetween: [1, 1000]
        """
            .formatted(UUID.randomUUID(), ns.prefix("odcs_link_existing"), table.getName());

    DataContract first =
        SdkClients.adminClient()
            .dataContracts()
            .createOrUpdateFromODCSYaml(yaml, table.getId(), "table");
    DataContract second =
        SdkClients.adminClient()
            .dataContracts()
            .createOrUpdateFromODCSYaml(yaml, table.getId(), "table");

    for (DataContract imported : List.of(first, second)) {
      assertEquals(
          List.of(sameTest.getId()),
          imported.getQualityExpectations().stream().map(EntityReference::getId).toList());
    }
    TestCase untouched =
        SdkClients.adminClient().testCases().get(otherParameters.getId().toString());
    assertEquals("50", parameter(untouched, "maxValue"));
  }

  @Test
  void testODCSReimportUpdatesATestCaseWhoseDefinitionWasDisabled(TestNamespace ns) {
    Table table = createTestTable(ns, QUALITY_RULE_COLUMNS);
    CreateTestDefinition createDefinition = new CreateTestDefinition();
    createDefinition.setName(ns.prefix("odcs_custom_check"));
    createDefinition.setDescription("A check only this test uses");
    createDefinition.setEntityType(TestDefinitionEntityType.TABLE);
    createDefinition.setTestPlatforms(List.of(TestPlatform.OPEN_METADATA));
    TestDefinition definition = SdkClients.adminClient().testDefinitions().create(createDefinition);
    String yaml =
        """
        apiVersion: v3.1.0
        kind: DataContract
        id: %s
        name: %s
        version: "1.0.0"
        status: active
        schema:
          - name: %s
            logicalType: object
            quality:
              - name: Custom check
                description: Checked before release
                type: custom
                engine: openmetadata
                implementation: '{"name":"custom_check","testDefinition":"%s"}'
        """
            .formatted(
                UUID.randomUUID(),
                ns.prefix("odcs_disabled_definition"),
                table.getName(),
                definition.getFullyQualifiedName());
    SdkClients.adminClient()
        .dataContracts()
        .createOrUpdateFromODCSYaml(yaml, table.getId(), "table");
    TestDefinition disabled =
        SdkClients.adminClient().testDefinitions().get(definition.getId().toString());
    disabled.setEnabled(false);
    SdkClients.adminClient().testDefinitions().update(definition.getId().toString(), disabled);

    DataContract reimported =
        SdkClients.adminClient()
            .dataContracts()
            .createOrUpdateFromODCSYaml(
                yaml.replace("Checked before release", "Checked before every release"),
                table.getId(),
                "table");

    assertEquals(
        "Checked before every release",
        testCaseNamed(reimported, "custom_check").getDescription(),
        "Only new test cases need an enabled definition, as with PUT /testCases");
  }

  @Test
  void testODCSReimportKeepsTheReviewStatusOfItsTestCases(TestNamespace ns) {
    Table table = createTestTable(ns, QUALITY_RULE_COLUMNS);
    String yaml = odcsWithQualityRules(ns.prefix("odcs_keep_status"), table.getName());
    DataContract first =
        SdkClients.adminClient()
            .dataContracts()
            .createOrUpdateFromODCSYaml(yaml, table.getId(), "table");
    TestCase approved = testCaseNamed(first, "odcs_row_count_range");
    approved.setEntityStatus(EntityStatus.APPROVED);
    SdkClients.adminClient().testCases().update(approved.getId().toString(), approved);

    DataContract second =
        SdkClients.adminClient()
            .dataContracts()
            .createOrUpdateFromODCSYaml(
                yaml.replace("mustBeBetween: [1, 1000]", "mustBeBetween: [1, 5000]"),
                table.getId(),
                "table");

    TestCase reimported = testCaseNamed(second, "odcs_row_count_range");
    assertEquals("5000", parameter(reimported, "maxValue"));
    assertEquals(EntityStatus.APPROVED, reimported.getEntityStatus());
  }

  @Test
  void testODCSExportKeepsTheSlaFreshnessForAnImportWithoutTestCases(TestNamespace ns) {
    Table table = createTestTable(ns, QUALITY_RULE_COLUMNS);
    DataContract contract =
        SdkClients.adminClient()
            .dataContracts()
            .createOrUpdateFromODCSYaml(
                odcsWithExportableQualityRules(ns.prefix("odcs_fresh_export"), table.getName()),
                table.getId(),
                "table");
    String exported = SdkClients.adminClient().dataContracts().exportToODCSYaml(contract.getId());

    DataContract replaced =
        SdkClients.adminClient()
            .dataContracts()
            .createOrUpdateFromODCSYaml(exported, table.getId(), "table", "replace", false);

    assertNotNull(replaced.getSla(), "The export must carry the SLA the freshness rule set");
    assertEquals(24, replaced.getSla().getRefreshFrequency().getInterval());
    assertEquals("hour", replaced.getSla().getRefreshFrequency().getUnit().value());
    assertEquals(
        FullyQualifiedName.add(table.getFullyQualifiedName(), "updated_at"),
        replaced.getSla().getColumnName());
  }

  private static void assertNoOdcsTestCasesOn(Table table) {
    String tableFqn = table.getFullyQualifiedName();
    for (String testCaseFqn :
        List.of(
            FullyQualifiedName.add(tableFqn, "odcs_row_count_range"),
            FullyQualifiedName.add(FullyQualifiedName.add(tableFqn, "id"), "odcs_id_is_set"))) {
      OpenMetadataException missing =
          assertThrows(
              OpenMetadataException.class,
              () -> SdkClients.adminClient().testCases().getByName(testCaseFqn),
              testCaseFqn);
      assertEquals(404, missing.getStatusCode());
    }
  }

  private static OpenMetadataClient contractAuthorWithoutTestPermissions(TestNamespace ns) {
    return userAllowedTo(
        ns,
        "contract_author",
        allow(
            "contracts",
            Entity.DATA_CONTRACT,
            MetadataOperation.CREATE,
            MetadataOperation.EDIT_ALL,
            MetadataOperation.VIEW_ALL));
  }

  private static OpenMetadataClient testAuthorWithoutContractPermissions(TestNamespace ns) {
    return userAllowedTo(
        ns,
        "test_author",
        allow("tests", Entity.TABLE, MetadataOperation.CREATE_TESTS, MetadataOperation.EDIT_TESTS),
        allow(
            "test_cases", Entity.TEST_CASE, MetadataOperation.CREATE, MetadataOperation.EDIT_ALL));
  }

  private static Rule allow(String name, String resource, MetadataOperation... operations) {
    return new Rule()
        .withName(name)
        .withResources(List.of(resource))
        .withOperations(List.of(operations))
        .withEffect(Rule.Effect.ALLOW);
  }

  /** A user whose only role allows viewing everything plus the given rules. */
  private static OpenMetadataClient userAllowedTo(TestNamespace ns, String kind, Rule... rules) {
    OpenMetadataClient admin = SdkClients.adminClient();
    List<Rule> policyRules = new ArrayList<>(List.of(rules));
    policyRules.add(allow("view", "all", MetadataOperation.VIEW_ALL));
    Policy policy =
        admin
            .policies()
            .create(
                new CreatePolicy().withName(ns.prefix(kind + "_policy")).withRules(policyRules));
    Role role =
        admin
            .roles()
            .create(
                new CreateRole()
                    .withName(ns.prefix(kind + "_role"))
                    .withPolicies(List.of(policy.getFullyQualifiedName())));
    String userName = (kind + "_" + ns.uniqueShortId()).toLowerCase(Locale.ROOT);
    String email = userName + "@test.openmetadata.org";
    admin
        .users()
        .create(
            new CreateUser().withName(userName).withEmail(email).withRoles(List.of(role.getId())));
    return SdkClients.createClient(email, email, new String[] {});
  }

  // ---------------------------------------------------------------------------------------------
  // ODCS import report
  // ---------------------------------------------------------------------------------------------

  @Test
  void testValidateODCSYamlReportsWhatTheImportLeavesOut(TestNamespace ns) {
    Table table = createTestTable(ns, QUALITY_RULE_COLUMNS);
    String yaml =
        odcsWithQualityRules(ns.prefix("odcs_report"), table.getName())
            .replace(
                "      - name: status\n", "      - name: status\n        businessName: Status\n")
            .replace(
                "quality:\n  - name: Steward review",
                "servers:\n  - server: prod\n    type: snowflake\n    account: sample\n    database: ecommerce\n    schema: shopify\nquality:\n  - name: Steward review");

    ContractValidation validation =
        SdkClients.adminClient().dataContracts().validateODCSYaml(yaml, table.getId(), "table");

    ODCSImportReport report = validation.getOdcsImportReport();
    assertTrue(validation.getValid(), () -> report.getIssues().toString());
    assertTrue(report.getCanImport(), () -> report.getIssues().toString());
    assertTrue(report.getCanCreateTestCases());
    assertEquals("v3.1.0", report.getOdcsVersion());
    List<String> reportedFields =
        report.getIssues().stream().map(ODCSImportIssue::getField).toList();
    assertTrue(reportedFields.contains("businessName"));
    assertTrue(reportedFields.contains("servers"));
    ODCSQualityRuleOutcome rowCount =
        report.getQualityRules().stream()
            .filter(rule -> "Row count range".equals(rule.getName()))
            .findFirst()
            .orElseThrow();
    assertEquals(ODCSQualityRuleOutcome.Outcome.TEST_CASE, rowCount.getOutcome());
    assertEquals("tableRowCountToBeBetween", rowCount.getTestDefinition());
    assertEquals(
        ODCSQualityRuleOutcome.Outcome.SLA,
        report.getQualityRules().stream()
            .filter(rule -> "Updated recently".equals(rule.getName()))
            .findFirst()
            .orElseThrow()
            .getOutcome());
    assertThrows(
        OpenMetadataException.class,
        () ->
            SdkClients.adminClient()
                .testCases()
                .getByName(table.getFullyQualifiedName() + ".odcs_row_count_range"),
        "Validating must not create test cases");
  }

  @Test
  void testValidateODCSYamlBlocksAnUnsupportedVersion(TestNamespace ns) {
    Table table = createTestTable(ns, QUALITY_RULE_COLUMNS);
    String yaml =
        odcsWithQualityRules(ns.prefix("odcs_v9"), table.getName())
            .replace("apiVersion: v3.1.0", "apiVersion: v9.0.0");

    ContractValidation validation =
        SdkClients.adminClient().dataContracts().validateODCSYaml(yaml, table.getId(), "table");

    assertFalse(validation.getValid());
    ODCSImportIssue blocking = validation.getOdcsImportReport().getIssues().getFirst();
    assertEquals(ODCSImportIssueSeverity.BLOCKING, blocking.getSeverity());
    assertTrue(blocking.getMessage().contains("v9.0.0"));
  }

  @Test
  void testValidateODCSYamlBlocksColumnsTheTableDoesNotHave(TestNamespace ns) {
    Table table = createTestTable(ns, QUALITY_RULE_COLUMNS);
    String yaml =
        odcsWithQualityRules(ns.prefix("odcs_missing_col"), table.getName())
            .replace("      - name: email\n", "      - name: e_mail\n");

    ContractValidation validation =
        SdkClients.adminClient().dataContracts().validateODCSYaml(yaml, table.getId(), "table");

    assertFalse(validation.getOdcsImportReport().getCanImport());
    assertTrue(
        validation.getOdcsImportReport().getIssues().stream()
            .anyMatch(
                issue ->
                    issue.getSeverity() == ODCSImportIssueSeverity.BLOCKING
                        && issue.getMessage().contains("e_mail")));
  }

  @Test
  void testImportODCSRejectsUnregisteredPublishedProfiles(TestNamespace ns) {
    Table table = createTestTable(ns, QUALITY_RULE_COLUMNS);
    String yaml =
        """
        apiVersion: v3.2.0
        kind: DataContract
        id: %s
        name: %s
        version: "1.0.0"
        status: active
        schema:
          - name: %s
            logicalType: object
            properties:
              - name: id
                logicalType: vector
                physicalType: BIGINT
        slaProperties:
          - property: freshness
            value: 30
            unit: minutes
          - property: latency
            value: 30
            unit: minutes
        """
            .formatted(UUID.randomUUID(), ns.prefix("odcs_v32"), table.getName());

    ContractValidation validation =
        SdkClients.adminClient().dataContracts().validateODCSYaml(yaml, table.getId(), "table");
    assertFalse(validation.getOdcsImportReport().getCanImport());
    assertTrue(
        validation.getOdcsImportReport().getIssues().getFirst().getMessage().contains("v3.2.0"));
    OpenMetadataException error =
        assertThrows(
            OpenMetadataException.class,
            () ->
                SdkClients.adminClient()
                    .dataContracts()
                    .importFromODCSYaml(yaml, table.getId(), "table"));
    assertEquals(400, error.getStatusCode());
    assertThrows(
        OpenMetadataException.class,
        () -> SdkClients.adminClient().dataContracts().getByEntityId(table.getId(), "table"));
  }

  @Test
  void testValidateODCSYamlBlocksWhenTestCasesCannotBeCreated(TestNamespace ns) {
    Table table = createTestTable(ns, QUALITY_RULE_COLUMNS);
    OpenMetadataClient contractAuthor = contractAuthorWithoutTestPermissions(ns);
    String yaml = odcsWithQualityRules(ns.prefix("odcs_report_perm"), table.getName());

    ODCSImportReport withTests =
        contractAuthor
            .dataContracts()
            .validateODCSYaml(yaml, table.getId(), "table")
            .getOdcsImportReport();
    ODCSImportReport withoutTests =
        contractAuthor
            .dataContracts()
            .validateODCSYaml(yaml, table.getId(), "table", false)
            .getOdcsImportReport();

    assertFalse(withTests.getCanCreateTestCases());
    assertFalse(withTests.getCanImport());
    assertEquals(ODCSImportIssueSeverity.BLOCKING, withTests.getIssues().getFirst().getSeverity());
    assertTrue(
        withTests.getQualityRules().stream()
            .noneMatch(rule -> rule.getOutcome() == ODCSQualityRuleOutcome.Outcome.TEST_CASE));
    assertTrue(withoutTests.getCanImport());
  }

  @Test
  void testValidateODCSYamlReportsAMissingTable(TestNamespace ns) {
    UUID missingTable = UUID.randomUUID();

    ContractValidation validation =
        SdkClients.adminClient()
            .dataContracts()
            .validateODCSYaml(
                odcsWithQualityRules(ns.prefix("odcs_missing_table"), "missing"),
                missingTable,
                "table");

    assertFalse(validation.getValid());
    assertFalse(validation.getOdcsImportReport().getCanImport());
    assertTrue(
        validation.getOdcsImportReport().getIssues().stream()
            .anyMatch(
                issue ->
                    issue.getSeverity() == ODCSImportIssueSeverity.BLOCKING
                        && issue.getMessage().contains(missingTable.toString())));
  }

  @Test
  void patchOwners_reindexesContract(TestNamespace ns) throws Exception {
    DataContract contract = createEntity(createMinimalRequest(ns));
    String ownerName = ("dc_owner_" + ns.uniqueShortId()).toLowerCase(Locale.ROOT);
    User owner =
        SdkClients.adminClient()
            .users()
            .create(
                new CreateUser()
                    .withName(ownerName)
                    .withEmail(ownerName + "@test.openmetadata.org"));
    EntityReference ownerRef = owner.getEntityReference();

    contract.setOwners(List.of(ownerRef));
    SdkClients.adminClient().dataContracts().update(contract.getId().toString(), contract);

    String assetFqn = contract.getEntity().getFullyQualifiedName();
    Awaitility.await("contract doc reflects new owner and asset")
        .pollInterval(Duration.ofSeconds(2))
        .atMost(Duration.ofSeconds(120))
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              String response = searchForEntity(contract.getId().toString());
              assertTrue(response.contains(ownerRef.getId().toString()), "owner id indexed");
              assertTrue(response.contains(assetFqn), "entity.fullyQualifiedName indexed");
              assertTrue(response.contains("\"type\":\"table\""), "entity.type indexed");
            });
  }

  @Test
  void addResult_keepsOwnersInSearchDoc(TestNamespace ns) throws Exception {
    DataContract contract = createEntity(createMinimalRequest(ns));
    String ownerName = ("dc_result_owner_" + ns.uniqueShortId()).toLowerCase(Locale.ROOT);
    User owner =
        SdkClients.adminClient()
            .users()
            .create(
                new CreateUser()
                    .withName(ownerName)
                    .withEmail(ownerName + "@test.openmetadata.org"));
    String ownerId = owner.getId().toString();
    contract.setOwners(List.of(owner.getEntityReference()));
    SdkClients.adminClient().dataContracts().update(contract.getId().toString(), contract);

    String marker = "keep-owners-" + ns.uniqueShortId();
    SdkClients.adminClient()
        .dataContracts()
        .addResult(
            contract.getId(),
            new DataContractResult()
                .withDataContractFQN(contract.getFullyQualifiedName())
                .withTimestamp(System.currentTimeMillis())
                .withContractExecutionStatus(ContractExecutionStatus.Failed)
                .withResult(marker)
                .withExecutionTime(1L));

    Awaitility.await("contract doc reflects the new result")
        .pollInterval(Duration.ofSeconds(2))
        .atMost(Duration.ofSeconds(120))
        .ignoreExceptions()
        .untilAsserted(
            () -> assertTrue(searchForEntity(contract.getId().toString()).contains(marker)));
    assertTrue(
        searchForEntity(contract.getId().toString()).contains(ownerId),
        "recording a result must not drop owners from the search doc");
  }

  // ---------------------------------------------------------------------------------------------
  // Contract validation: SLA checks and semantics rule counts
  // ---------------------------------------------------------------------------------------------

  private static final long HOUR_MILLIS = Duration.ofHours(1).toMillis();

  @Test
  void testSLARefreshFrequencyIsCheckedAgainstTheSlaColumnsNewestValue(TestNamespace ns) {
    Table table = createTestTable(ns, QUALITY_RULE_COLUMNS);
    DataContract contract =
        createEntity(
            new CreateDataContract()
                .withName(ns.prefix("sla_refresh"))
                .withEntity(table.getEntityReference())
                .withSla(
                    dailyRefresh()
                        .withColumnName(
                            FullyQualifiedName.add(table.getFullyQualifiedName(), "updated_at"))));
    long now = System.currentTimeMillis();

    addUpdatedAtProfile(
        table, now - HOUR_MILLIS, Instant.ofEpochMilli(now - 2 * HOUR_MILLIS).toString());
    DataContractResult fresh = SdkClients.adminClient().dataContracts().validate(contract.getId());
    addUpdatedAtProfile(table, now, Instant.ofEpochMilli(now - 72 * HOUR_MILLIS).toString());
    DataContractResult stale = SdkClients.adminClient().dataContracts().validate(contract.getId());

    assertEquals(Boolean.TRUE, fresh.getSlaValidation().getRefreshFrequencyMet());
    assertEquals(
        SlaValidation.RefreshedAtSource.SLA_COLUMN_PROFILE,
        fresh.getSlaValidation().getRefreshedAtSource());
    assertEquals(ContractExecutionStatus.Success, fresh.getContractExecutionStatus());
    assertEquals(Boolean.FALSE, stale.getSlaValidation().getRefreshFrequencyMet());
    assertEquals(ContractExecutionStatus.Failed, stale.getContractExecutionStatus());
  }

  @Test
  void testSLAUsesTheLastWriteWhenTheNewestSystemProfileIsADelete(TestNamespace ns) {
    Table table = createTestTable(ns, QUALITY_RULE_COLUMNS);
    DataContract contract =
        createEntity(
            new CreateDataContract()
                .withName(ns.prefix("sla_latest_delete"))
                .withEntity(table.getEntityReference())
                .withSla(dailyRefresh()));
    long now = System.currentTimeMillis();
    long writtenAt = now - HOUR_MILLIS;
    CreateTableProfile profile =
        new CreateTableProfile()
            .withTableProfile(
                new TableProfile().withTimestamp(now).withRowCount(10.0).withColumnCount(4.0))
            .withSystemProfile(
                List.of(
                    new SystemProfile()
                        .withTimestamp(writtenAt)
                        .withOperation(DmlOperationType.INSERT)
                        .withRowsAffected(10),
                    new SystemProfile()
                        .withTimestamp(now)
                        .withOperation(DmlOperationType.DELETE)
                        .withRowsAffected(1)));
    SdkClients.adminClient()
        .getHttpClient()
        .execute(
            HttpMethod.PUT, "/v1/tables/" + table.getId() + "/tableProfile", profile, Table.class);

    DataContractResult result = SdkClients.adminClient().dataContracts().validate(contract.getId());

    assertEquals(
        SlaValidation.RefreshedAtSource.SYSTEM_PROFILE,
        result.getSlaValidation().getRefreshedAtSource());
    assertEquals(writtenAt, result.getSlaValidation().getLastRefreshedAt());
    assertEquals(Boolean.TRUE, result.getSlaValidation().getRefreshFrequencyMet());
    assertEquals(ContractExecutionStatus.Success, result.getContractExecutionStatus());
  }

  @Test
  void testSLAUsesAnEarlierColumnProfileWhenTheLatestMaximumIsUnreadable(TestNamespace ns) {
    Table table = createTestTable(ns, QUALITY_RULE_COLUMNS);
    DataContract contract =
        createEntity(
            new CreateDataContract()
                .withName(ns.prefix("sla_unreadable_max"))
                .withEntity(table.getEntityReference())
                .withSla(dailyRefresh().withColumnName("updated_at")));
    long now = System.currentTimeMillis();
    Instant refreshedAt = Instant.ofEpochMilli(now - 2 * HOUR_MILLIS);
    addUpdatedAtProfile(table, now - HOUR_MILLIS, refreshedAt.toString());
    addUpdatedAtProfile(table, now, "not a time");

    DataContractResult result = SdkClients.adminClient().dataContracts().validate(contract.getId());

    assertEquals(
        SlaValidation.RefreshedAtSource.SLA_COLUMN_PROFILE,
        result.getSlaValidation().getRefreshedAtSource());
    assertEquals(refreshedAt.toEpochMilli(), result.getSlaValidation().getLastRefreshedAt());
    assertEquals(Boolean.TRUE, result.getSlaValidation().getRefreshFrequencyMet());
    assertEquals(ContractExecutionStatus.Success, result.getContractExecutionStatus());
  }

  @Test
  void testSLAIsNotEvaluatedWhenNothingRecordsARefresh(TestNamespace ns) {
    Table table = createTestTable(ns, QUALITY_RULE_COLUMNS);
    DataContract contract =
        createEntity(
            new CreateDataContract()
                .withName(ns.prefix("sla_unknown"))
                .withEntity(table.getEntityReference())
                .withSla(dailyRefresh()));

    DataContractResult result = SdkClients.adminClient().dataContracts().validate(contract.getId());

    assertNull(result.getSlaValidation().getRefreshFrequencyMet());
    assertTrue(result.getSlaValidation().getMessage().startsWith("Not evaluated"));
    assertEquals(ContractExecutionStatus.Success, result.getContractExecutionStatus());
  }

  @Test
  void testDisabledSemanticsRuleIsCountedAsSkippedNotPassed(TestNamespace ns) {
    Table table = createTestTable(ns);
    DataContract contract =
        createEntity(
            new CreateDataContract()
                .withName(ns.prefix("semantics_skipped"))
                .withEntity(table.getEntityReference())
                .withSemantics(
                    List.of(
                        new SemanticsRule()
                            .withName("Has a name")
                            .withDescription("The table has a name")
                            .withRule("{ \"!!\": { \"var\": \"name\" } }")
                            .withEnabled(true),
                        new SemanticsRule()
                            .withName("Has one owner")
                            .withDescription("The table has exactly one owner")
                            .withRule("{\"==\":[{\"size\":{\"var\":\"owners\"}},1]}")
                            .withEnabled(false))));

    SemanticsValidation semantics =
        SdkClients.adminClient()
            .dataContracts()
            .validate(contract.getId())
            .getSemanticsValidation();

    assertEquals(2, semantics.getTotal());
    assertEquals(1, semantics.getPassed());
    assertEquals(0, semantics.getFailed());
    assertEquals(1, semantics.getSkipped());
  }

  /**
   * A contract left pointing at another contract's suite, as a create could store before it cleared
   * the field, gets a suite of its own on its next update. The other suite keeps its tests and
   * stops linking back. ADR:2026-10-26-a-data-contract-only-acts-on-the-test-suite-named-after-it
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

    DataContractResult refused = client.dataContracts().validate(borrower.getId());
    assertEquals(ContractExecutionStatus.Aborted, refused.getContractExecutionStatus());
    assertTrue(
        refused.getResult().contains("does not have a test suite defined"),
        "validating must not run another contract's suite: " + refused.getResult());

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
    assertFalse(
        suiteLinksTo(ownerSuite, borrower),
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
    assertFalse(
        suiteLinksTo(ownerSuite, borrower),
        "the owner's suite must not link back to the deleted contract");
  }

  private static boolean suiteLinksTo(TestSuite suite, DataContract contract) {
    return Entity.getCollectionDAO()
        .relationshipDAO()
        .findTo(suite.getId(), Entity.TEST_SUITE, Relationship.CONTAINS.ordinal())
        .stream()
        .anyMatch(link -> contract.getId().equals(link.getId()));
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
    Entity.getEntityRepository(Entity.DATA_CONTRACT)
        .patch(
            null,
            borrower.getId(),
            "ingestion-bot",
            Json.createPatchBuilder().replace("/description", "unchanged").build());
    DataContract updated =
        client
            .dataContracts()
            .createOrUpdate(
                borrowerRequest.withQualityExpectations(
                    List.of(borrowerTest.getEntityReference())));

    TestSuite suite = client.testSuites().get(updated.getTestSuite().getId().toString(), "");
    assertEquals(borrower.getId().toString(), suite.getName());
  }

  /** A PUT that restores a soft-deleted contract keeps the suite named after that contract. */
  @Test
  void testPutRestoringASoftDeletedContractKeepsItsOwnSuite(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTestTable(ns);
    TestCase test = rowCountTest(client, ns, table, "restored_tc");
    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("restored"))
            .withEntity(table.getEntityReference())
            .withEntityStatus(EntityStatus.APPROVED)
            .withQualityExpectations(List.of(test.getEntityReference()));
    DataContract created = createEntity(request);
    deleteEntity(created.getId().toString());

    DataContract restored = client.dataContracts().createOrUpdate(request);

    assertEquals(created.getId(), restored.getId());
    assertFalse(Boolean.TRUE.equals(restored.getDeleted()));
    TestSuite suite = client.testSuites().get(restored.getTestSuite().getId().toString(), "");
    assertEquals(created.getId().toString(), suite.getName());
  }

  /**
   * A PUT the caller may not make leaves the contract's suite alone. PUT prepares a contract before
   * it authorizes, so the suite is only changed once the update itself runs.
   */
  @Test
  void testForbiddenPutLeavesTheContractsTestSuite(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTestTable(ns);
    TestCase test = rowCountTest(client, ns, table, "forbidden_put_tc");
    DataContract contract = contractWithExpectations(ns, table, "forbidden_put", List.of(test));
    CreateDataContract withoutExpectations =
        new CreateDataContract()
            .withName(contract.getName())
            .withEntity(table.getEntityReference())
            .withEntityStatus(EntityStatus.APPROVED);

    assertThrows(
        ForbiddenException.class,
        () -> SdkClients.user2Client().dataContracts().createOrUpdate(withoutExpectations));

    TestSuite suite = client.testSuites().get(contract.getTestSuite().getId().toString(), "tests");
    assertEquals(
        List.of(test.getId()), suite.getTests().stream().map(EntityReference::getId).toList());
  }

  /** A PUT that may not create a contract does not put its test cases in a new suite. */
  @Test
  void testForbiddenPutCreateLeavesTheTestCasesSuites(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTestTable(ns);
    TestCase test = rowCountTest(client, ns, table, "forbidden_create_tc");
    int suitesBefore = suitesOf(client, test);
    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("forbidden_create"))
            .withEntity(table.getEntityReference())
            .withQualityExpectations(List.of(test.getEntityReference()));

    assertThrows(
        ForbiddenException.class,
        () -> SdkClients.user2Client().dataContracts().createOrUpdate(request));

    assertEquals(suitesBefore, suitesOf(client, test));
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

  private static int suitesOf(OpenMetadataClient client, TestCase test) {
    List<TestSuite> suites =
        client.testCases().get(test.getId().toString(), "testSuites").getTestSuites();
    return suites == null ? 0 : suites.size();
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
   * suite linked back to it. The server runs in-process, so this seeds a state no public API can
   * produce any more.
   */
  private static void pointAtTestSuiteOf(
      DataContract contract, DataContract owner, List<TestCase> expectations) {
    DataContract stored =
        Entity.getCollectionDAO().dataContractDAO().findEntityById(contract.getId());
    Entity.getCollectionDAO()
        .dataContractDAO()
        .update(
            stored
                .withTestSuite(owner.getTestSuite())
                .withQualityExpectations(
                    expectations.stream().map(TestCase::getEntityReference).toList()));
    EntityRepository.invalidateCacheForEntity(
        Entity.DATA_CONTRACT, contract.getId(), contract.getFullyQualifiedName());
    Entity.getEntityRepository(Entity.DATA_CONTRACT)
        .addRelationship(
            owner.getTestSuite().getId(),
            contract.getId(),
            Entity.TEST_SUITE,
            Entity.DATA_CONTRACT,
            Relationship.CONTAINS);
  }

  private static ContractSLA dailyRefresh() {
    return new ContractSLA()
        .withRefreshFrequency(
            new RefreshFrequency().withInterval(1).withUnit(RefreshFrequency.Unit.DAY));
  }

  /** A profile of the table whose {@code updated_at} column's newest value is {@code newest}. */
  private static void addUpdatedAtProfile(Table table, long profiledAt, String newest) {
    CreateTableProfile profile =
        new CreateTableProfile()
            .withTableProfile(
                new TableProfile()
                    .withTimestamp(profiledAt)
                    .withRowCount(10.0)
                    .withColumnCount(4.0))
            .withColumnProfile(
                List.of(
                    new ColumnProfile()
                        .withName("updated_at")
                        .withTimestamp(profiledAt)
                        .withMax(newest)));
    SdkClients.adminClient()
        .getHttpClient()
        .execute(
            HttpMethod.PUT, "/v1/tables/" + table.getId() + "/tableProfile", profile, Table.class);
  }

  // ---------------------------------------------------------------------------------------------
  // ODCS export: dataProduct and domain come from the governed asset (#38981)
  // ---------------------------------------------------------------------------------------------

  private static final List<String> ODCS_EXPORT_VERSIONS = List.of("v3.1.0", "v3.0.2", "v2.2.2");

  private record GovernedTable(
      Domain domain, DataProduct product, DataContract productContract, Table table) {}

  /** A table in one data product and domain whose approved contract has an SLA to inherit. */
  private GovernedTable governedTable(TestNamespace ns, String tag) {
    OpenMetadataClient client = SdkClients.adminClient();
    Domain domain =
        client
            .domains()
            .create(
                new CreateDomain()
                    .withName(ns.prefix("Marketing_" + tag))
                    .withDescription("Marketing domain")
                    .withDomainType(DomainType.AGGREGATE));
    // Domain teardown also deletes its child data product.
    ns.trackRoot(Entity.DOMAIN, domain);
    DataProduct product =
        client
            .dataProducts()
            .create(
                new CreateDataProduct()
                    .withName(ns.prefix("Sales_" + tag))
                    .withDescription("Sales data product")
                    .withDomains(List.of(domain.getFullyQualifiedName())));
    DataContract productContract =
        createEntity(
            new CreateDataContract()
                .withName(ns.prefix("sales_dp_contract_" + tag))
                .withEntity(product.getEntityReference())
                .withEntityStatus(EntityStatus.APPROVED)
                .withSla(hourlyRefresh(24)));
    Table table = createTestTable(ns);
    Table governed = client.tables().get(table.getId().toString(), "domains,dataProducts");
    governed.setDomains(List.of(domain.getEntityReference()));
    governed.setDataProducts(List.of(product.getEntityReference()));
    governed = client.tables().update(table.getId().toString(), governed);
    return new GovernedTable(domain, product, productContract, governed);
  }

  private DataContract ownContract(TestNamespace ns, Table table, String tag) {
    return createEntity(
        new CreateDataContract()
            .withName(ns.prefix("orders_" + tag))
            .withEntity(table.getEntityReference())
            .withEntityStatus(EntityStatus.APPROVED));
  }

  private static ContractSLA hourlyRefresh(int hours) {
    return new ContractSLA()
        .withRefreshFrequency(
            new RefreshFrequency().withInterval(hours).withUnit(RefreshFrequency.Unit.HOUR));
  }

  private static List<String> odcsRoutes(DataContract contract, String version) {
    String encodedFqn =
        URLEncoder.encode(contract.getFullyQualifiedName(), StandardCharsets.UTF_8)
            .replace("+", "%20");
    String query = "?odcsVersion=" + version;
    return List.of(
        "/v1/dataContracts/" + contract.getId() + "/odcs" + query,
        "/v1/dataContracts/" + contract.getId() + "/odcs/yaml" + query,
        "/v1/dataContracts/name/" + encodedFqn + "/odcs" + query,
        "/v1/dataContracts/name/" + encodedFqn + "/odcs/yaml" + query);
  }

  private static JsonNode exportOdcs(OpenMetadataClient client, String path) throws Exception {
    String body = client.getHttpClient().executeForString(HttpMethod.GET, path, null);
    JsonNode document =
        path.contains("/odcs/yaml") ? new YAMLMapper().readTree(body) : JsonUtils.readTree(body);
    String version = path.substring(path.indexOf("odcsVersion=") + "odcsVersion=".length());
    assertEquals(List.of(), ODCSProfiles.validate(version, document), path);
    return document;
  }

  private static JsonNode exportOdcs(String path) throws Exception {
    return exportOdcs(SdkClients.adminClient(), path);
  }

  private static DataContract importOdcs(EntityReference asset, JsonNode document, boolean yaml)
      throws Exception {
    RequestOptions options =
        RequestOptions.builder()
            .queryParam("entityId", asset.getId().toString())
            .queryParam("entityType", asset.getType())
            .queryParam("createTestCases", "false")
            .queryParam("mode", "merge")
            .header("Content-Type", yaml ? "application/yaml" : "application/json")
            .build();
    String body = yaml ? new YAMLMapper().writeValueAsString(document) : document.toString();
    return SdkClients.adminClient()
        .getHttpClient()
        .execute(
            HttpMethod.PUT,
            "/v1/dataContracts/odcs" + (yaml ? "/yaml" : ""),
            body,
            DataContract.class,
            options);
  }

  private static String productLabel(JsonNode document, String version) {
    return document.path(version.startsWith("v2") ? "quantumName" : "dataProduct").asText(null);
  }

  private static String domainLabel(JsonNode document, String version) {
    return document.path(version.startsWith("v2") ? "datasetDomain" : "domain").asText(null);
  }

  private static void assertNoDataProductLabel(
      JsonNode document, String version, DataContract contract, String path) {
    if (version.startsWith("v2")) {
      // v2.2 requires quantumName; the contract's own name stands in for a data product.
      assertEquals(contract.getName(), productLabel(document, version), path);
    } else {
      assertNull(productLabel(document, version), path);
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"v3.1.0", "v3.0.2", "v2.2.2"})
  void testODCSExportLabelsComeFromTheGovernedAsset(String version, TestNamespace ns)
      throws Exception {
    GovernedTable governed = governedTable(ns, "labels_" + version.replace(".", ""));
    DataContract own = ownContract(ns, governed.table(), "labels_" + version.replace(".", ""));

    for (String path : odcsRoutes(own, version)) {
      JsonNode exported = exportOdcs(path);

      assertEquals(governed.product().getName(), productLabel(exported, version), path);
      assertEquals(governed.domain().getName(), domainLabel(exported, version), path);
      assertFalse(exported.has("slaProperties"), "the export is the stored contract: " + path);
    }
  }

  /**
   * The export stays the stored contract, so importing it back never pins what the table inherits:
   * after the data product's SLA changes, the table follows it.
   */
  @Test
  void testODCSExportRoundTripKeepsInheritance(TestNamespace ns) throws Exception {
    GovernedTable governed = governedTable(ns, "round_trip");
    Table table = governed.table();
    DataContract own = ownContract(ns, table, "round_trip");

    for (boolean yaml : List.of(false, true)) {
      String path = odcsRoutes(own, "v3.1.0").get(yaml ? 1 : 0);
      importOdcs(table.getEntityReference(), exportOdcs(path), yaml);

      assertNull(getEntity(own.getId().toString()).getSla(), path);
    }

    DataContract productContract = getEntity(governed.productContract().getId().toString());
    productContract.setSla(hourlyRefresh(48));
    patchEntity(productContract.getId().toString(), productContract);

    DataContract effective =
        SdkClients.adminClient().dataContracts().getByEntityId(table.getId(), Entity.TABLE);
    assertEquals(48, effective.getSla().getRefreshFrequency().getInterval());
    assertEquals(Boolean.TRUE, effective.getSla().getInherited());
  }

  /**
   * Exports before #38981 wrote the table's FQN as dataProduct and service.database as domain.
   * Importing such a file into a table with neither must not bring the labels back.
   */
  @ParameterizedTest
  @ValueSource(strings = {"v3.1.0", "v3.0.2", "v2.2.2"})
  void testODCSExportOmitsLabelsImportedFromAnOlderExport(String version, TestNamespace ns)
      throws Exception {
    Table table = createTestTable(ns);
    String[] fqn = FullyQualifiedName.split(table.getFullyQualifiedName());
    ObjectNode older = JsonUtils.getObjectNode();
    older.put("apiVersion", "v3.1.0");
    older.put("kind", "DataContract");
    older.put("id", UUID.randomUUID().toString());
    older.put("name", ns.prefix("older_export_" + version.replace(".", "")));
    older.put("version", "1.0.0");
    older.put("status", "active");
    older.put("dataProduct", table.getFullyQualifiedName());
    older.put("domain", fqn[0] + "." + fqn[1]);

    DataContract imported = importOdcs(table.getEntityReference(), older, false);

    for (String path : odcsRoutes(imported, version)) {
      JsonNode exported = exportOdcs(path);

      assertNull(domainLabel(exported, version), path);
      assertNoDataProductLabel(exported, version, imported, path);
    }
  }

  @Test
  void testODCSExportOfADataProductContractNamesTheDataProduct(TestNamespace ns) throws Exception {
    GovernedTable governed = governedTable(ns, "product");

    for (String version : ODCS_EXPORT_VERSIONS) {
      for (String path : odcsRoutes(governed.productContract(), version)) {
        JsonNode exported = exportOdcs(path);

        assertEquals(governed.product().getName(), productLabel(exported, version), path);
        assertEquals(governed.domain().getName(), domainLabel(exported, version), path);
      }
    }
  }

  /** ODCS models dataProduct as one string, so several data products are joined in a fixed order. */
  @Test
  void testODCSExportOfATableInTwoDataProducts(TestNamespace ns) throws Exception {
    GovernedTable governed = governedTable(ns, "two_products");
    OpenMetadataClient client = SdkClients.adminClient();
    DataProduct second =
        client
            .dataProducts()
            .create(
                new CreateDataProduct()
                    .withName(ns.prefix("Analytics_two_products"))
                    .withDescription("Second data product")
                    .withDomains(List.of(governed.domain().getFullyQualifiedName())));
    Table table = client.tables().get(governed.table().getId().toString(), "domains,dataProducts");
    table.setDataProducts(
        List.of(governed.product().getEntityReference(), second.getEntityReference()));
    table = client.tables().update(table.getId().toString(), table);
    DataContract own = ownContract(ns, table, "two_products");
    String expected =
        Stream.of(governed.product().getName(), second.getName())
            .sorted()
            .collect(Collectors.joining(", "));

    JsonNode exported = exportOdcs(odcsRoutes(own, "v3.1.0").getFirst());

    assertEquals(expected, exported.path("dataProduct").asText());
  }

  /** Other asset types export too; a container in no data product or domain has neither label. */
  @Test
  void testODCSExportOfAContainerContract(TestNamespace ns) throws Exception {
    StorageService service = StorageServiceTestFactory.createS3(ns);
    Container container =
        SdkClients.adminClient()
            .containers()
            .create(
                new CreateContainer()
                    .withName(ns.prefix("odcs_container"))
                    .withService(service.getFullyQualifiedName()));
    DataContract contract =
        createEntity(
            new CreateDataContract()
                .withName(ns.prefix("odcs_container_contract"))
                .withEntity(container.getEntityReference())
                .withEntityStatus(EntityStatus.APPROVED)
                .withSla(hourlyRefresh(12)));

    for (String version : ODCS_EXPORT_VERSIONS) {
      String path = odcsRoutes(contract, version).getFirst();
      JsonNode exported = exportOdcs(path);

      assertEquals(12, exported.at("/slaProperties/0/value").asInt(), path);
      assertNull(domainLabel(exported, version), path);
      assertNoDataProductLabel(exported, version, contract, path);
    }
  }

  /**
   * Reading the contract is enough to export it. A caller who may not view the governed table gets
   * the document without the table's data product and domain names instead of a 403.
   */
  @Test
  void testODCSExportOmitsLabelsForACallerWhoCannotViewTheAsset(TestNamespace ns) throws Exception {
    GovernedTable governed = governedTable(ns, "authz");
    DataContract own = ownContract(ns, governed.table(), "authz");
    OpenMetadataClient viewer = userAllowedTo(ns, "odcs_viewer");
    OpenMetadataClient tableDenied =
        userAllowedTo(
            ns,
            "odcs_table_denied",
            new Rule()
                .withName("deny_table_view")
                .withResources(List.of(Entity.TABLE))
                .withOperations(List.of(MetadataOperation.VIEW_ALL))
                .withEffect(Rule.Effect.DENY));

    for (String path : odcsRoutes(own, "v3.1.0")) {
      JsonNode visible = exportOdcs(viewer, path);
      JsonNode hidden = exportOdcs(tableDenied, path);

      assertEquals(governed.product().getName(), visible.path("dataProduct").asText(), path);
      assertEquals(governed.domain().getName(), visible.path("domain").asText(), path);
      assertFalse(hidden.has("dataProduct"), path);
      assertFalse(hidden.has("domain"), path);
      assertEquals(own.getId().toString(), hidden.path("id").asText(), path);
    }
  }
}
