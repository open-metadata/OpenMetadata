package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import org.apache.commons.lang3.RandomStringUtils;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.DatabaseTestFactory;
import org.openmetadata.it.util.NamespaceCleanup;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.schema.api.data.CreateDatabase;
import org.openmetadata.schema.api.data.CreateDatabaseSchema;
import org.openmetadata.schema.api.data.CreateQuery;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.domains.CreateDomain.DomainType;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Query;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.services.connections.database.PostgresConnection;
import org.openmetadata.schema.type.ApiStatus;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.EntityHistory;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.api.BulkOperationResult;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.fluent.DatabaseServices;
import org.openmetadata.sdk.models.ListParams;
import org.openmetadata.sdk.models.ListResponse;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;
import org.openmetadata.service.resources.query.QueryResource;

/**
 * Integration tests for Query entity operations.
 *
 * <p>Extends BaseEntityIT to inherit common entity tests. Adds query-specific tests for query
 * attributes and usage.
 *
 * <p>Migrated from: org.openmetadata.service.resources.query.QueryResourceTest
 */
@Execution(ExecutionMode.CONCURRENT)
public class QueryResourceIT extends BaseEntityIT<Query, CreateQuery> {

  private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
  // A cursor that stops advancing would page forever; cap it and let the assertion report it.
  private static final int MAX_SAME_NAME_PAGES = 10;

  // Query has special name handling (null names allowed, uses checksum)
  // Query doesn't support dataProducts field
  // Query API doesn't expose include parameter for soft delete operations
  {
    supportsNameLengthValidation = false;
    supportsCreationAudit = true;
    supportsDataProducts = false;
    supportsSoftDelete = false;
    supportsListHistoryByTimestamp = true;
    supportsBulkAPI = true;
  }

  // ===================================================================
  // ABSTRACT METHOD IMPLEMENTATIONS (Required by BaseEntityIT)
  // ===================================================================

  @Override
  protected String getResourcePath() {
    return QueryResource.COLLECTION_PATH;
  }

  private static final TestNamespace CLASS_NAMESPACE = new TestNamespace("QueryResourceIT");
  private static volatile DatabaseService sharedService;
  private static volatile Table sharedTable;

  @BeforeAll
  static void createSharedTable() {
    SdkClients.adminClient();
    final String shortId = CLASS_NAMESPACE.shortPrefix();
    sharedService =
        DatabaseServiceTestFactory.createPostgresWithName("pg_q_" + shortId, CLASS_NAMESPACE);
    final Database database =
        DatabaseTestFactory.createWithName(
            sharedService.getFullyQualifiedName(), "db_q_" + shortId);
    final DatabaseSchema schema =
        DatabaseSchemaTestFactory.create(database.getFullyQualifiedName(), "s_q_" + shortId);
    sharedTable = createSharedTableInSchema(schema, shortId);
  }

  private static Table createSharedTableInSchema(
      final DatabaseSchema schema, final String shortId) {
    final CreateTable tableRequest =
        new CreateTable()
            .withName("t_q_" + shortId)
            .withDatabaseSchema(schema.getFullyQualifiedName())
            .withColumns(
                List.of(
                    new Column().withName("id").withDataType(ColumnDataType.INT),
                    new Column()
                        .withName("name")
                        .withDataType(ColumnDataType.VARCHAR)
                        .withDataLength(255)));
    return SdkClients.adminClient().tables().create(tableRequest);
  }

  @AfterAll
  static void deleteSharedTable() {
    sharedTable = null;
    sharedService = null;
    NamespaceCleanup.deleteRoots(CLASS_NAMESPACE.drainTrackedRoots());
  }

  private Table resolveTable(TestNamespace ns) {
    Table table = sharedTable;
    return table != null && ns.belongsTo(QueryResourceIT.class) ? table : getOrCreateTable(ns);
  }

  private DatabaseService resolveService(TestNamespace ns) {
    DatabaseService service = sharedService;
    return service != null && ns.belongsTo(QueryResourceIT.class)
        ? service
        : getOrCreateDatabaseService(ns);
  }

  @Override
  protected CreateQuery createMinimalRequest(TestNamespace ns) {
    return new CreateQuery()
        .withName(ns.prefix("query"))
        .withDescription("Test query created by integration test")
        .withQuery("SELECT * FROM " + RandomStringUtils.randomAlphabetic(10))
        .withQueryUsedIn(List.of(resolveTable(ns).getEntityReference()))
        .withService(resolveService(ns).getFullyQualifiedName())
        .withDuration(0.0)
        .withQueryDate(System.currentTimeMillis());
  }

  @Override
  protected CreateQuery createRequest(String name, TestNamespace ns) {
    return new CreateQuery()
        .withName(name)
        .withDescription("Test query")
        .withQuery("SELECT * FROM " + RandomStringUtils.randomAlphabetic(10))
        .withQueryUsedIn(List.of(resolveTable(ns).getEntityReference()))
        .withService(resolveService(ns).getFullyQualifiedName())
        .withDuration(0.0)
        .withQueryDate(System.currentTimeMillis());
  }

  private Table getOrCreateTable(TestNamespace ns) {
    String shortId = ns.shortPrefix();
    String tableFqn =
        "pg_q_" + shortId + ".db_q_" + shortId + ".s_q_" + shortId + ".t_q_" + shortId;

    // Try to get existing table first
    try {
      return SdkClients.adminClient().tables().getByName(tableFqn);
    } catch (Exception e) {
      // Table doesn't exist, create hierarchy
    }

    // Create service
    DatabaseService service = getOrCreateDatabaseService(ns);

    // Create database (get or create)
    String dbFqn = service.getFullyQualifiedName() + ".db_q_" + shortId;
    org.openmetadata.schema.entity.data.Database database;
    try {
      database = SdkClients.adminClient().databases().getByName(dbFqn);
    } catch (Exception e) {
      org.openmetadata.schema.api.data.CreateDatabase dbReq =
          new org.openmetadata.schema.api.data.CreateDatabase();
      dbReq.setName("db_q_" + shortId);
      dbReq.setService(service.getFullyQualifiedName());
      database = SdkClients.adminClient().databases().create(dbReq);
    }

    // Create schema (get or create)
    String schemaFqn = database.getFullyQualifiedName() + ".s_q_" + shortId;
    DatabaseSchema schema;
    try {
      schema = SdkClients.adminClient().databaseSchemas().getByName(schemaFqn);
    } catch (Exception e) {
      org.openmetadata.schema.api.data.CreateDatabaseSchema schemaReq =
          new org.openmetadata.schema.api.data.CreateDatabaseSchema();
      schemaReq.setName("s_q_" + shortId);
      schemaReq.setDatabase(database.getFullyQualifiedName());
      schema = SdkClients.adminClient().databaseSchemas().create(schemaReq);
    }

    // Create table
    CreateTable tableRequest = new CreateTable();
    tableRequest.setName("t_q_" + shortId);
    tableRequest.setDatabaseSchema(schema.getFullyQualifiedName());
    tableRequest.setColumns(
        List.of(
            new Column().withName("id").withDataType(ColumnDataType.INT),
            new Column()
                .withName("name")
                .withDataType(ColumnDataType.VARCHAR)
                .withDataLength(255)));

    return SdkClients.adminClient().tables().create(tableRequest);
  }

  private DatabaseService getOrCreateDatabaseService(TestNamespace ns) {
    String shortId = ns.shortPrefix();
    String serviceName = "pg_q_" + shortId;
    DatabaseService service;
    try {
      service = SdkClients.adminClient().databaseServices().getByName(serviceName);
    } catch (Exception e) {
      service = ns.trackRoot(Entity.DATABASE_SERVICE, createDatabaseService(serviceName));
    }
    return service;
  }

  private DatabaseService createDatabaseService(String serviceName) {
    PostgresConnection conn =
        DatabaseServices.postgresConnection().hostPort("localhost:5432").username("test").build();

    return DatabaseServices.builder()
        .name(serviceName)
        .connection(conn)
        .description("Test Postgres service for Query tests")
        .create();
  }

  @Override
  protected Query createEntity(CreateQuery createRequest) {
    return SdkClients.adminClient().queries().create(createRequest);
  }

  @Override
  protected Query getEntity(String id) {
    return SdkClients.adminClient().queries().get(id);
  }

  @Override
  protected Query getEntityByName(String fqn) {
    return SdkClients.adminClient().queries().getByName(fqn);
  }

  @Override
  protected Query patchEntity(String id, Query entity) {
    return SdkClients.adminClient().queries().update(id, entity);
  }

  @Override
  protected void deleteEntity(String id) {
    SdkClients.adminClient().queries().delete(id);
  }

  @Override
  protected void restoreEntity(String id) {
    SdkClients.adminClient().queries().restore(id);
  }

  @Override
  protected void hardDeleteEntity(String id) {
    java.util.Map<String, String> params = new java.util.HashMap<>();
    params.put("hardDelete", "true");
    SdkClients.adminClient().queries().delete(id, params);
  }

  @Override
  protected String getEntityType() {
    return "query";
  }

  @Override
  protected void validateCreatedEntity(Query entity, CreateQuery createRequest) {
    assertEquals(createRequest.getQuery(), entity.getQuery());
    assertNotNull(entity.getChecksum(), "Query must have a checksum");

    if (createRequest.getName() != null) {
      assertEquals(createRequest.getName(), entity.getName());
    }

    if (createRequest.getDescription() != null) {
      assertEquals(createRequest.getDescription(), entity.getDescription());
    }
  }

  @Override
  protected ListResponse<Query> listEntities(ListParams params) {
    return SdkClients.adminClient().queries().list(params);
  }

  @Override
  protected Query getEntityWithFields(String id, String fields) {
    return SdkClients.adminClient().queries().get(id, fields);
  }

  @Override
  protected Query getEntityByNameWithFields(String fqn, String fields) {
    return SdkClients.adminClient().queries().getByName(fqn, fields);
  }

  @Override
  protected Query getEntityIncludeDeleted(String id) {
    return SdkClients.adminClient()
        .queries()
        .get(id, "owners,followers,users,votes,tags,queryUsedIn", "deleted");
  }

  @Override
  protected EntityHistory getVersionHistory(UUID id) {
    return SdkClients.adminClient().queries().getVersionList(id);
  }

  @Override
  protected Query getVersion(UUID id, Double version) {
    return SdkClients.adminClient().queries().getVersion(id.toString(), version);
  }

  // ===================================================================
  // QUERY-SPECIFIC TESTS
  // ===================================================================

  @Test
  void post_validQuery_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = getOrCreateTable(ns);
    DatabaseService service = getOrCreateDatabaseService(ns);

    CreateQuery request =
        new CreateQuery()
            .withName(ns.prefix("valid_query"))
            .withQuery("SELECT * FROM users WHERE active = true")
            .withQueryUsedIn(List.of(table.getEntityReference()))
            .withService(service.getFullyQualifiedName())
            .withDuration(1.5)
            .withQueryDate(System.currentTimeMillis());

    Query query = createEntity(request);
    assertNotNull(query);
    assertEquals("SELECT * FROM users WHERE active = true", query.getQuery());
    assertNotNull(query.getChecksum());
  }

  @Test
  void post_queryWithoutQuery_400(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    DatabaseService service = getOrCreateDatabaseService(ns);

    // Query text is required
    CreateQuery request =
        new CreateQuery()
            .withName(ns.prefix("no_query_text"))
            .withService(service.getFullyQualifiedName())
            .withDuration(0.0)
            .withQueryDate(System.currentTimeMillis());

    assertThrows(
        Exception.class,
        () -> createEntity(request),
        "Creating query without query text should fail");
  }

  @Test
  void put_queryDescription_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = getOrCreateTable(ns);
    DatabaseService service = getOrCreateDatabaseService(ns);

    CreateQuery request =
        new CreateQuery()
            .withName(ns.prefix("query_update_desc"))
            .withDescription("Initial description")
            .withQuery("SELECT COUNT(*) FROM orders")
            .withQueryUsedIn(List.of(table.getEntityReference()))
            .withService(service.getFullyQualifiedName())
            .withDuration(0.0)
            .withQueryDate(System.currentTimeMillis());

    Query query = createEntity(request);
    assertEquals("Initial description", query.getDescription());

    // Update description
    query.setDescription("Updated description");
    Query updated = patchEntity(query.getId().toString(), query);
    assertEquals("Updated description", updated.getDescription());
  }

  @Test
  void post_duplicateQuery_409(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = getOrCreateTable(ns);
    DatabaseService service = getOrCreateDatabaseService(ns);

    String queryName = ns.prefix("dup_query");
    CreateQuery request1 =
        new CreateQuery()
            .withName(queryName)
            .withQuery("SELECT * FROM products")
            .withQueryUsedIn(List.of(table.getEntityReference()))
            .withService(service.getFullyQualifiedName())
            .withDuration(0.0)
            .withQueryDate(System.currentTimeMillis());

    Query query = createEntity(request1);
    assertNotNull(query);

    // Attempt to create duplicate
    CreateQuery request2 =
        new CreateQuery()
            .withName(queryName)
            .withQuery("SELECT * FROM products") // same query text
            .withQueryUsedIn(List.of(table.getEntityReference()))
            .withService(service.getFullyQualifiedName())
            .withDuration(0.0)
            .withQueryDate(System.currentTimeMillis());

    assertThrows(
        Exception.class, () -> createEntity(request2), "Creating duplicate query should fail");
  }

  @Test
  void test_queryWithQueryUsedIn(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = getOrCreateTable(ns);
    DatabaseService service = getOrCreateDatabaseService(ns);

    CreateQuery request =
        new CreateQuery()
            .withName(ns.prefix("query_used_in"))
            .withQuery("SELECT id, name FROM customers LIMIT 100")
            .withQueryUsedIn(List.of(table.getEntityReference()))
            .withService(service.getFullyQualifiedName())
            .withDuration(2.5)
            .withQueryDate(System.currentTimeMillis());

    Query query = createEntity(request);
    assertNotNull(query);

    // Get with fields to verify queryUsedIn
    Query fetched = getEntityWithFields(query.getId().toString(), "queryUsedIn");
    assertNotNull(fetched.getQueryUsedIn());
    assertFalse(fetched.getQueryUsedIn().isEmpty());

    // Verify table reference is present
    List<EntityReference> queryUsedIn = fetched.getQueryUsedIn();
    assertTrue(
        queryUsedIn.stream().anyMatch(ref -> ref.getId().equals(table.getId())),
        "Query should reference the table it was used in");
  }

  @Test
  void queryUsageUpdatesSearchResults(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = getOrCreateTable(ns);
    DatabaseService service = getOrCreateDatabaseService(ns);
    CreateQuery request =
        new CreateQuery()
            .withName(ns.prefix("query_usage_search"))
            .withQuery("SELECT * FROM query_usage_search")
            .withQueryUsedIn(List.of())
            .withService(service.getFullyQualifiedName())
            .withDuration(0.0)
            .withQueryDate(System.currentTimeMillis());

    Query query = createEntity(request);
    EntityReference tableReference = table.getEntityReference();
    String usagePath = "/v1/queries/" + query.getId() + "/usage";

    client.getHttpClient().execute(HttpMethod.PUT, usagePath, List.of(tableReference), Void.class);

    Awaitility.await("Query should appear for the table after usage is added")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(() -> assertQueryListedForTable(client, table, query.getId(), true));

    client
        .getHttpClient()
        .execute(HttpMethod.DELETE, usagePath, List.of(tableReference), Void.class);

    Awaitility.await("Query should disappear for the table after usage is removed")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(() -> assertQueryListedForTable(client, table, query.getId(), false));
  }

  /**
   * A query takes the domain of the assets it is used in, so every write that attaches it to an
   * asset needs EditQueries on that asset: PATCH and bulk PUT as much as create, PUT and /usage. The
   * curator owns the query and one table, so attaching that table proves the query itself may be
   * edited and a denial names the asset, not the query.
   */
  @Test
  void test_queryWritesNeedEditQueriesOnTheAssetsTheyAttach(TestNamespace ns) throws Exception {
    User curator = createCurator(ns);
    OpenMetadataClient curatorClient =
        SdkClients.createClient(curator.getName(), curator.getEmail(), new String[] {});
    Table owned = createTableOwnedBy(ns, "attach_owned", curator);
    Table alsoOwned = createTableOwnedBy(ns, "attach_also_owned", curator);
    Table foreign = createTableOwnedBy(ns, "attach_foreign", null);
    CreateQuery request = curatedQuery(ns, "attach", curator, owned);
    Query query = createEntity(request);

    curatorClient.queries().patch(query.getId(), attachPatch(alsoOwned));
    assertUsedIn(query, owned, alsoOwned);

    assertDeniedEditQueries(
        () -> curatorClient.queries().patch(query.getId(), attachPatch(foreign)));
    assertDeniedEditQueries(
        () ->
            curatorClient
                .queries()
                .update(query.getId(), usedIn(request, owned, alsoOwned, foreign)));
    assertBulkItemDeniedEditQueries(
        curatorClient
            .queries()
            .bulkCreateOrUpdate(List.of(usedIn(request, owned, alsoOwned, foreign))));
    assertUsedIn(query, owned, alsoOwned);
  }

  /** Detaching a query from an asset curates that asset's queries just as attaching does. */
  @Test
  void test_queryWritesNeedEditQueriesOnTheAssetsTheyDetach(TestNamespace ns) throws Exception {
    User curator = createCurator(ns);
    OpenMetadataClient curatorClient =
        SdkClients.createClient(curator.getName(), curator.getEmail(), new String[] {});
    Table owned = createTableOwnedBy(ns, "detach_owned", curator);
    Table foreign = createTableOwnedBy(ns, "detach_foreign", null);
    CreateQuery request = curatedQuery(ns, "detach", curator, owned);
    Query query = createEntity(usedIn(request, owned, foreign));

    JsonNode keepOnlyOwned =
        OBJECT_MAPPER.readTree(
            "[{\"op\":\"replace\",\"path\":\"/queryUsedIn\",\"value\":[{\"id\":\""
                + owned.getId()
                + "\",\"type\":\"table\"}]}]");
    assertDeniedEditQueries(() -> curatorClient.queries().patch(query.getId(), keepOnlyOwned));
    assertDeniedEditQueries(
        () -> curatorClient.queries().update(query.getId(), usedIn(request, owned)));
    assertBulkItemDeniedEditQueries(
        curatorClient.queries().bulkCreateOrUpdate(List.of(usedIn(request, owned))));
    assertUsedIn(query, owned, foreign);
  }

  private User createCurator(TestNamespace ns) {
    String name = "query_curator_" + UUID.randomUUID().toString().substring(0, 8);
    CreateUser createUser = new CreateUser().withName(name).withEmail(name + "@test.om.org");
    return ns.trackRoot(Entity.USER, SdkClients.adminClient().users().create(createUser));
  }

  @ParameterizedTest
  @EnumSource(
      value = HttpMethod.class,
      names = {"POST", "PUT"})
  void queryCreationAllowsTableOwners(HttpMethod method, TestNamespace ns) {
    final User curator = createOwnerRestrictedCurator(ns);
    final Table owned = createTableOwnedBy(ns, "create_owned", curator);
    final CreateQuery request =
        curatedQuery(ns, "owned_create_" + method.name(), curator, owned).withOwners(null);
    final Query created =
        curatorClient(curator).getHttpClient().execute(method, "/v1/queries", request, Query.class);

    assertEquals(request.getName(), created.getName());
    assertUsedIn(created, owned);
  }

  @Test
  void bulkQueryCreationAllowsTableOwners(TestNamespace ns) {
    final User curator = createOwnerRestrictedCurator(ns);
    final Table owned = createTableOwnedBy(ns, "bulk_owned", curator);
    final CreateQuery request = curatedQuery(ns, "owned_bulk", curator, owned).withOwners(null);
    final BulkOperationResult result =
        curatorClient(curator).queries().bulkCreateOrUpdate(List.of(request));

    assertEquals(0, result.getNumberOfRowsFailed(), String.valueOf(result.getFailedRequest()));
    assertEquals(1, result.getNumberOfRowsProcessed());
    final Query created =
        SdkClients.adminClient()
            .queries()
            .getByName(
                getOrCreateDatabaseService(ns).getFullyQualifiedName() + "." + request.getName());
    assertUsedIn(created, owned);
  }

  @ParameterizedTest
  @EnumSource(
      value = HttpMethod.class,
      names = {"POST", "PUT"})
  void queryCreationRejectsSelfAssignedOwners(HttpMethod method, TestNamespace ns) {
    final User curator = createOwnerRestrictedCurator(ns);
    final Table foreign = createTableOwnedBy(ns, "create_foreign", null);
    final CreateQuery request = curatedQuery(ns, "foreign_create", curator, foreign);
    final OpenMetadataException denied =
        assertThrows(
            OpenMetadataException.class,
            () ->
                curatorClient(curator)
                    .getHttpClient()
                    .execute(method, "/v1/queries", request, Query.class));

    assertEquals(403, denied.getStatusCode(), denied.getMessage());
    assertTrue(denied.getMessage().contains("Create"), denied.getMessage());
  }

  @Test
  void queryCreationStillRequiresEditQueriesOnEveryTarget(TestNamespace ns) {
    final User curator = createOwnerRestrictedCurator(ns);
    final Table owned = createTableOwnedBy(ns, "create_allowed", curator);
    final Table foreign = createTableOwnedBy(ns, "create_denied", null);
    final CreateQuery request =
        usedIn(curatedQuery(ns, "mixed_create", curator, owned), owned, foreign).withOwners(null);

    assertDeniedEditQueries(() -> curatorClient(curator).queries().create(request));
  }

  @Test
  void queryCreationAllowsInheritedTableOwners(TestNamespace ns) {
    final User curator = createOwnerRestrictedCurator(ns);
    final Table table = createTableOwnedBy(ns, "inherited_owner", null);
    final DatabaseSchema schema =
        SdkClients.adminClient()
            .databaseSchemas()
            .get(table.getDatabaseSchema().getId().toString(), "owners");
    schema.setOwners(List.of(curator.getEntityReference()));
    SdkClients.adminClient().databaseSchemas().update(schema.getId(), schema);
    final Query created =
        curatorClient(curator)
            .queries()
            .create(curatedQuery(ns, "inherited_create", curator, table).withOwners(null));

    assertUsedIn(created, table);
  }

  @Test
  void queryCreationAllowsServiceOwnersWithoutTableTargets(TestNamespace ns) {
    final User curator = createOwnerRestrictedCurator(ns);
    final DatabaseService service = getOrCreateDatabaseService(ns);
    service.setOwners(List.of(curator.getEntityReference()));
    SdkClients.adminClient().databaseServices().update(service.getId(), service);
    final CreateQuery request =
        new CreateQuery()
            .withName(ns.prefix("service_owned_query"))
            .withQuery("SELECT '" + ns.uniqueShortId() + "'")
            .withService(service.getFullyQualifiedName());
    final Query created = curatorClient(curator).queries().create(request);

    assertEquals(request.getName(), created.getName());
  }

  private User createOwnerRestrictedCurator(TestNamespace ns) {
    ns.trackRoot(Entity.DATABASE_SERVICE, getOrCreateDatabaseService(ns));
    final OpenMetadataClient admin = SdkClients.adminClient();
    final Policy policy =
        ns.trackRoot(
            Entity.POLICY,
            admin
                .policies()
                .create(
                    new CreatePolicy()
                        .withName(ns.shortPrefix("query_owner_policy"))
                        .withRules(
                            List.of(
                                queryCreateRule(Rule.Effect.ALLOW, "isOwner()"),
                                queryCreateRule(Rule.Effect.DENY, "!isOwner()")))));
    final Role role =
        ns.trackRoot(
            Entity.ROLE,
            admin
                .roles()
                .create(
                    new CreateRole()
                        .withName(ns.shortPrefix("query_owner_role"))
                        .withPolicies(List.of(policy.getFullyQualifiedName()))));
    final String name = ns.shortPrefix("query_owner");
    return ns.trackRoot(
        Entity.USER,
        admin
            .users()
            .create(
                new CreateUser()
                    .withName(name)
                    .withEmail(name + "@test.om.org")
                    .withRoles(List.of(role.getId()))));
  }

  private static Rule queryCreateRule(Rule.Effect effect, String condition) {
    return new Rule()
        .withName("queryCreate" + effect)
        .withEffect(effect)
        .withResources(List.of(Entity.QUERY))
        .withOperations(List.of(MetadataOperation.CREATE))
        .withCondition(condition);
  }

  private static OpenMetadataClient curatorClient(User curator) {
    return SdkClients.createClient(curator.getName(), curator.getEmail(), new String[] {});
  }

  private Table createTableOwnedBy(TestNamespace ns, String suffix, User owner) {
    CreateTable request =
        new CreateTable()
            .withName("t_q_" + suffix + "_" + ns.shortPrefix())
            .withDatabaseSchema(getOrCreateTable(ns).getDatabaseSchema().getFullyQualifiedName())
            .withColumns(List.of(new Column().withName("id").withDataType(ColumnDataType.INT)));
    if (owner != null) {
      request.withOwners(List.of(owner.getEntityReference()));
    }
    return SdkClients.adminClient().tables().create(request);
  }

  private CreateQuery curatedQuery(TestNamespace ns, String suffix, User curator, Table usedIn) {
    String name = ns.prefix("curated_" + suffix);
    return new CreateQuery()
        .withName(name)
        .withQuery("SELECT * FROM " + name)
        .withOwners(List.of(curator.getEntityReference()))
        .withQueryUsedIn(List.of(usedIn.getEntityReference()))
        .withService(getOrCreateDatabaseService(ns).getFullyQualifiedName())
        .withQueryDate(System.currentTimeMillis());
  }

  private static CreateQuery usedIn(CreateQuery request, Table... tables) {
    return JsonUtils.deepCopy(request, CreateQuery.class)
        .withQueryUsedIn(Arrays.stream(tables).map(Table::getEntityReference).toList());
  }

  private static JsonNode attachPatch(Table table) throws Exception {
    return OBJECT_MAPPER.readTree(
        "[{\"op\":\"add\",\"path\":\"/queryUsedIn/-\",\"value\":{\"id\":\""
            + table.getId()
            + "\",\"type\":\"table\"}}]");
  }

  private static void assertDeniedEditQueries(Executable write) {
    OpenMetadataException denied = assertThrows(OpenMetadataException.class, write);
    assertEquals(403, denied.getStatusCode(), denied.getMessage());
    assertTrue(denied.getMessage().contains("EditQueries"), denied.getMessage());
  }

  private static void assertBulkItemDeniedEditQueries(BulkOperationResult result) {
    assertEquals(1, result.getNumberOfRowsFailed(), String.valueOf(result.getFailedRequest()));
    assertEquals(403, result.getFailedRequest().getFirst().getStatus());
    assertTrue(
        result.getFailedRequest().getFirst().getMessage().contains("EditQueries"),
        result.getFailedRequest().getFirst().getMessage());
  }

  private void assertUsedIn(Query query, Table... tables) {
    assertEquals(
        Arrays.stream(tables).map(Table::getId).collect(Collectors.toSet()),
        getEntityWithFields(query.getId().toString(), "queryUsedIn").getQueryUsedIn().stream()
            .map(EntityReference::getId)
            .collect(Collectors.toSet()));
  }

  @Test
  void queryInheritsDomainsFromEveryTableUsedIn(TestNamespace ns) {
    final OpenMetadataClient client = SdkClients.adminClient();
    final Domain firstDomain = createDomain(ns, "first");
    final Domain secondDomain = createDomain(ns, "second");
    final Table firstTable = createTableWithInheritedDomain(ns, "first", firstDomain);
    final Table secondTable = createTableWithInheritedDomain(ns, "second", secondDomain);
    final Query query = createQueryUsedIn(ns, List.of(firstTable, secondTable));

    assertInheritedQueryDomains(query.getId(), List.of(firstDomain, secondDomain));
    assertQuerySearchableInDomain(client, query.getId(), firstDomain.getFullyQualifiedName());
    assertQuerySearchableInDomain(client, query.getId(), secondDomain.getFullyQualifiedName());
  }

  @Test
  void querySearchDomainsFollowTableDomainChanges(TestNamespace ns) throws Exception {
    final OpenMetadataClient client = SdkClients.adminClient();
    final Domain originalDomain = createDomain(ns, "original");
    final Domain updatedDomain = createDomain(ns, "updated");
    final Table table = createTableInDomain(ns, "mutable", originalDomain);
    final Query query = createQueryUsedIn(ns, List.of(table));

    replaceTableDomain(client, table, updatedDomain);

    assertInheritedQueryDomains(query.getId(), List.of(updatedDomain));
    assertQuerySearchableInDomain(client, query.getId(), updatedDomain.getFullyQualifiedName());
    assertQueryNotSearchableInDomain(client, query.getId(), originalDomain.getFullyQualifiedName());
  }

  @Test
  void querySearchDomainsFollowDatabaseDomainChanges(TestNamespace ns) throws Exception {
    final OpenMetadataClient client = SdkClients.adminClient();
    final Domain originalDomain = createDomain(ns, "database_original");
    final Domain updatedDomain = createDomain(ns, "database_updated");
    final Database database = createDatabaseInDomain(ns, "mutable", originalDomain);
    final DatabaseSchema schema = createDatabaseSchema(ns, "mutable", database);
    final CreateTable tableRequest =
        new CreateTable()
            .withName("t_q_database_domain_" + ns.shortPrefix())
            .withDatabaseSchema(schema.getFullyQualifiedName())
            .withColumns(List.of(new Column().withName("id").withDataType(ColumnDataType.INT)));
    final Table table = client.tables().create(tableRequest);
    final Query query = createQueryUsedIn(ns, List.of(table));

    replaceDatabaseDomain(client, database, updatedDomain);

    assertInheritedQueryDomains(query.getId(), List.of(updatedDomain));
    assertQuerySearchableInDomain(client, query.getId(), updatedDomain.getFullyQualifiedName());
    assertQueryNotSearchableInDomain(client, query.getId(), originalDomain.getFullyQualifiedName());
  }

  @Test
  void querySearchDomainsFollowQueryUsageChanges(TestNamespace ns) {
    final OpenMetadataClient client = SdkClients.adminClient();
    final Domain originalDomain = createDomain(ns, "usage_original");
    final Domain updatedDomain = createDomain(ns, "usage_updated");
    final Table originalTable = createTableInDomain(ns, "usage_original", originalDomain);
    final Table updatedTable = createTableInDomain(ns, "usage_updated", updatedDomain);
    final Query query = createQueryUsedIn(ns, List.of(originalTable));

    query.setQueryUsedIn(List.of(updatedTable.getEntityReference()));
    patchEntity(query.getId().toString(), query);

    assertInheritedQueryDomains(query.getId(), List.of(updatedDomain));
    assertQuerySearchableInDomain(client, query.getId(), updatedDomain.getFullyQualifiedName());
    assertQueryNotSearchableInDomain(client, query.getId(), originalDomain.getFullyQualifiedName());
  }

  @Test
  void queryStopsInheritingDomainsFromSoftDeletedTables(TestNamespace ns) {
    final OpenMetadataClient client = SdkClients.adminClient();
    final Domain domain = createDomain(ns, "soft_deleted_table");
    final Table table = createTableInDomain(ns, "soft_deleted", domain);
    final Query query = createQueryUsedIn(ns, List.of(table));

    assertInheritedQueryDomains(query.getId(), List.of(domain));

    client.tables().delete(table.getId());

    assertInheritedQueryDomains(query.getId(), List.of());
    assertQueryNotSearchableInDomain(client, query.getId(), domain.getFullyQualifiedName());
  }

  @Test
  void readModifyWriteMultiDomainQueryNotBlockedByRule(TestNamespace ns) {
    // A query inheriting 2 domains (from 2 tables in different domains) must stay updatable.
    // Fetching it WITH its inherited domains and writing the full body back previously tripped the
    // "Multiple Domains are not allowed" rule with a 400. Regression guard for the query exemption.
    final Domain a = createDomain(ns, "rmw_a");
    final Domain b = createDomain(ns, "rmw_b");
    final Table ta = createTableInDomain(ns, "rmw_a", a);
    final Table tb = createTableInDomain(ns, "rmw_b", b);
    final Query query = createQueryUsedIn(ns, List.of(ta, tb));
    assertInheritedQueryDomains(query.getId(), List.of(a, b));

    final Query fetched = getEntityWithFields(query.getId().toString(), "domains,queryUsedIn");
    assertEquals(2, fetched.getDomains().size());
    fetched.setDescription("read-modify-write under multi-domain rule");
    // Must NOT throw a RuleValidationException (400) for the 2 inherited domains.
    patchEntity(fetched.getId().toString(), fetched);

    assertInheritedQueryDomains(query.getId(), List.of(a, b));
  }

  private Query createQueryUsedIn(TestNamespace ns, List<Table> tables) {
    final List<EntityReference> tableReferences =
        tables.stream().map(Table::getEntityReference).toList();
    final String queryName = ns.prefix("multi_table_domain_query_" + UUID.randomUUID());
    return createEntity(
        new CreateQuery()
            .withName(queryName)
            .withQuery("SELECT * FROM " + queryName)
            .withQueryUsedIn(tableReferences)
            .withService(getOrCreateDatabaseService(ns).getFullyQualifiedName())
            .withQueryDate(System.currentTimeMillis()));
  }

  private Domain createDomain(TestNamespace ns, String suffix) {
    CreateDomain request =
        new CreateDomain()
            .withName(ns.prefix("query_domain_" + suffix))
            .withDescription("Domain inherited by a query")
            .withDomainType(DomainType.AGGREGATE);
    return SdkClients.adminClient().domains().create(request);
  }

  private Table createTableInDomain(TestNamespace ns, String suffix, Domain domain) {
    final Table parent = getOrCreateTable(ns);
    final CreateTable request =
        new CreateTable()
            .withName("t_q_domain_" + suffix + "_" + ns.shortPrefix())
            .withDatabaseSchema(parent.getDatabaseSchema().getFullyQualifiedName())
            .withColumns(List.of(new Column().withName("id").withDataType(ColumnDataType.INT)))
            .withDomains(List.of(domain.getFullyQualifiedName()));
    return SdkClients.adminClient().tables().create(request);
  }

  private Table createTableWithInheritedDomain(TestNamespace ns, String suffix, Domain domain) {
    final Database database = createDatabaseInDomain(ns, suffix, domain);
    final DatabaseSchema schema = createDatabaseSchema(ns, suffix, database);
    final CreateTable request =
        new CreateTable()
            .withName("t_q_inherited_domain_" + suffix + "_" + ns.shortPrefix())
            .withDatabaseSchema(schema.getFullyQualifiedName())
            .withColumns(List.of(new Column().withName("id").withDataType(ColumnDataType.INT)));
    return SdkClients.adminClient().tables().create(request);
  }

  private Database createDatabaseInDomain(TestNamespace ns, String suffix, Domain domain) {
    final CreateDatabase request =
        new CreateDatabase()
            .withName("db_q_domain_" + suffix + "_" + ns.shortPrefix())
            .withService(getOrCreateDatabaseService(ns).getFullyQualifiedName())
            .withDomains(List.of(domain.getFullyQualifiedName()));
    return SdkClients.adminClient().databases().create(request);
  }

  private DatabaseSchema createDatabaseSchema(TestNamespace ns, String suffix, Database database) {
    final CreateDatabaseSchema request =
        new CreateDatabaseSchema()
            .withName("schema_q_domain_" + suffix + "_" + ns.shortPrefix())
            .withDatabase(database.getFullyQualifiedName());
    return SdkClients.adminClient().databaseSchemas().create(request);
  }

  private void replaceTableDomain(OpenMetadataClient client, Table table, Domain domain)
      throws Exception {
    final String patch =
        """
        [{"op":"replace","path":"/domains","value":[{"id":"%s","type":"domain"}]}]
        """
            .formatted(domain.getId());
    client.tables().patch(table.getId(), OBJECT_MAPPER.readTree(patch));
  }

  private void replaceDatabaseDomain(OpenMetadataClient client, Database database, Domain domain)
      throws Exception {
    final String patch =
        """
        [{"op":"replace","path":"/domains","value":[{"id":"%s","type":"domain"}]}]
        """
            .formatted(domain.getId());
    client.databases().patch(database.getId(), OBJECT_MAPPER.readTree(patch));
  }

  private void assertInheritedQueryDomains(UUID queryId, List<Domain> expectedDomains) {
    final List<UUID> expectedIds = expectedDomains.stream().map(Domain::getId).sorted().toList();
    Awaitility.await("Query should inherit all associated table domains")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .untilAsserted(() -> assertInheritedQueryDomainIds(queryId, expectedIds));
  }

  private void assertInheritedQueryDomainIds(UUID queryId, List<UUID> expectedIds) {
    final Query fetched = getEntityWithFields(queryId.toString(), "domains");
    final List<UUID> actualIds =
        fetched.getDomains().stream().map(EntityReference::getId).sorted().toList();
    assertEquals(expectedIds, actualIds);
    assertTrue(fetched.getDomains().stream().allMatch(EntityReference::getInherited));
  }

  private void assertQuerySearchableInDomain(
      OpenMetadataClient client, UUID queryId, String domainFqn) {
    assertQuerySearchHitCount(client, queryId, domainFqn, 1);
  }

  private void assertQueryNotSearchableInDomain(
      OpenMetadataClient client, UUID queryId, String domainFqn) {
    assertQuerySearchHitCount(client, queryId, domainFqn, 0);
  }

  private void assertQuerySearchHitCount(
      OpenMetadataClient client, UUID queryId, String domainFqn, int expectedHits) {
    Awaitility.await("Query should be searchable in domain " + domainFqn)
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(
            () ->
                assertEquals(expectedHits, searchQueryInDomain(client, queryId, domainFqn).size()));
  }

  private JsonNode searchQueryInDomain(OpenMetadataClient client, UUID queryId, String domainFqn)
      throws Exception {
    final String filter =
        "{\"query\":{\"term\":{\"domains.fullyQualifiedName\":\"" + domainFqn + "\"}}}";
    final String response =
        client
            .search()
            .query("id:" + queryId)
            .index("query_search_index")
            .queryFilter(filter)
            .size(1)
            .execute();
    return OBJECT_MAPPER.readTree(response).path("hits").path("hits");
  }

  private void assertQueryListedForTable(
      OpenMetadataClient client, Table table, UUID queryId, boolean expected) {
    String response =
        client.search().query("id:" + queryId).index("query_search_index").size(1).execute();
    boolean tableListed = false;
    try {
      JsonNode hits = OBJECT_MAPPER.readTree(response).path("hits").path("hits");
      for (JsonNode hit : hits) {
        JsonNode source = hit.path("_source");
        if (queryId.toString().equals(source.path("id").asText())) {
          for (JsonNode queryUsedIn : source.path("queryUsedIn")) {
            if (table.getId().toString().equals(queryUsedIn.path("id").asText())) {
              tableListed = true;
            }
          }
        }
      }
    } catch (Exception exception) {
      throw new AssertionError("Unable to parse query search response", exception);
    }
    assertEquals(
        expected, tableListed, "Query usage search document should match the relationship");
  }

  @Test
  void test_queryChecksumUpdatesWithQueryText(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = getOrCreateTable(ns);
    DatabaseService service = getOrCreateDatabaseService(ns);

    CreateQuery request =
        new CreateQuery()
            .withName(ns.prefix("query_checksum"))
            .withQuery("SELECT original FROM test")
            .withQueryUsedIn(List.of(table.getEntityReference()))
            .withService(service.getFullyQualifiedName())
            .withDuration(0.0)
            .withQueryDate(System.currentTimeMillis());

    Query query = createEntity(request);
    String originalChecksum = query.getChecksum();
    assertNotNull(originalChecksum);

    // Update query text - checksum should change
    query.setQuery("SELECT updated FROM test");
    Query updated = patchEntity(query.getId().toString(), query);

    assertNotNull(updated.getChecksum());
    assertNotEquals(
        originalChecksum, updated.getChecksum(), "Checksum should change when query text changes");
  }

  @Test
  void search_findsQueryBySqlText(TestNamespace ns) {
    final OpenMetadataClient client = SdkClients.adminClient();
    final String sqlToken = "sqltext" + RandomStringUtils.randomAlphabetic(12).toLowerCase();
    final Query query =
        createEntity(
            new CreateQuery()
                .withName(ns.prefix("query_sql_text_search"))
                .withQuery("SELECT amount FROM " + sqlToken)
                .withQueryUsedIn(List.of(getOrCreateTable(ns).getEntityReference()))
                .withService(getOrCreateDatabaseService(ns).getFullyQualifiedName())
                .withDuration(0.0)
                .withQueryDate(System.currentTimeMillis()));

    Awaitility.await("Query should be found by a word of its SQL text")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(
            () ->
                assertEquals(
                    List.of(query.getId().toString()),
                    OBJECT_MAPPER
                        .readTree(
                            client
                                .search()
                                .query(sqlToken)
                                .index("query_search_index")
                                .size(10)
                                .execute())
                        .path("hits")
                        .path("hits")
                        .valueStream()
                        .map(hit -> hit.path("_source").path("id").asText())
                        .toList()));
  }

  @Test
  void patch_queryAttributes_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = getOrCreateTable(ns);
    DatabaseService service = getOrCreateDatabaseService(ns);

    // Use unique SQL text to avoid checksum conflicts with parallel tests
    String uniqueSql = "SELECT * FROM patch_test_" + RandomStringUtils.randomAlphabetic(10);
    CreateQuery request =
        new CreateQuery()
            .withName(ns.prefix("query_patch"))
            .withQuery(uniqueSql)
            .withQueryUsedIn(List.of(table.getEntityReference()))
            .withService(service.getFullyQualifiedName())
            .withDuration(1.0)
            .withQueryDate(System.currentTimeMillis());

    Query query = createEntity(request);

    // Patch duration
    query.setDuration(5.0);
    Query patched = patchEntity(query.getId().toString(), query);
    assertEquals(5.0, patched.getDuration());

    // Patch description
    patched.setDescription("Patched description");
    Query patched2 = patchEntity(patched.getId().toString(), patched);
    assertEquals("Patched description", patched2.getDescription());
  }

  @Test
  void test_queryVersionHistory(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = getOrCreateTable(ns);
    DatabaseService service = getOrCreateDatabaseService(ns);

    CreateQuery request =
        new CreateQuery()
            .withName(ns.prefix("query_versions"))
            .withQuery("SELECT * FROM version_test")
            .withQueryUsedIn(List.of(table.getEntityReference()))
            .withService(service.getFullyQualifiedName())
            .withDescription("Version 1")
            .withDuration(0.0)
            .withQueryDate(System.currentTimeMillis());

    Query query = createEntity(request);
    Double v1 = query.getVersion();

    // Update description
    query.setDescription("Version 2");
    Query v2Query = patchEntity(query.getId().toString(), query);
    assertTrue(v2Query.getVersion() > v1);

    // Get version history
    EntityHistory history = client.queries().getVersionList(query.getId());
    assertNotNull(history);
    assertNotNull(history.getVersions());
    assertTrue(history.getVersions().size() >= 2);
  }

  @Test
  void test_queryWithOwner(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = getOrCreateTable(ns);
    DatabaseService service = getOrCreateDatabaseService(ns);

    CreateQuery request =
        new CreateQuery()
            .withName(ns.prefix("query_with_owner"))
            .withQuery("SELECT * FROM owner_test")
            .withQueryUsedIn(List.of(table.getEntityReference()))
            .withService(service.getFullyQualifiedName())
            .withOwners(List.of(testUser1().getEntityReference()))
            .withDuration(0.0)
            .withQueryDate(System.currentTimeMillis());

    Query query = createEntity(request);
    assertNotNull(query);

    // Verify owner
    Query fetched = client.queries().get(query.getId().toString(), "owners");
    assertNotNull(fetched.getOwners());
    assertFalse(fetched.getOwners().isEmpty());
    assertTrue(fetched.getOwners().stream().anyMatch(o -> o.getId().equals(testUser1().getId())));
  }

  @Test
  void test_queryHardDelete(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = getOrCreateTable(ns);
    DatabaseService service = getOrCreateDatabaseService(ns);

    CreateQuery request =
        new CreateQuery()
            .withName(ns.prefix("query_hard_delete"))
            .withQuery("SELECT * FROM delete_test")
            .withQueryUsedIn(List.of(table.getEntityReference()))
            .withService(service.getFullyQualifiedName())
            .withDuration(0.0)
            .withQueryDate(System.currentTimeMillis());

    Query query = createEntity(request);
    String queryId = query.getId().toString();

    // Hard delete
    hardDeleteEntity(queryId);

    // Verify completely gone
    assertThrows(
        Exception.class, () -> getEntity(queryId), "Hard deleted query should not be retrievable");
  }

  @Test
  void list_queries(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = getOrCreateTable(ns);
    DatabaseService service = getOrCreateDatabaseService(ns);

    // Create multiple queries
    for (int i = 0; i < 3; i++) {
      CreateQuery request =
          new CreateQuery()
              .withName(ns.prefix("query_list_" + i))
              .withQuery("SELECT " + i + " FROM test_" + i)
              .withQueryUsedIn(List.of(table.getEntityReference()))
              .withService(service.getFullyQualifiedName())
              .withDuration(0.0)
              .withQueryDate(System.currentTimeMillis());
      createEntity(request);
    }

    // List queries
    ListParams params = new ListParams();
    params.setLimit(100);
    ListResponse<Query> response = listEntities(params);

    assertNotNull(response.getData());
    assertTrue(response.getData().size() >= 3);
  }

  /**
   * Query names are unique only within a service, so the queries used in one table can share a
   * name. Paging them by entityId one at a time must fall back to id inside a group of equal names.
   */
  @Test
  void list_queriesOfEntityWithSameNameInSeveralServices(TestNamespace ns) {
    final Table table = getOrCreateTable(ns);
    createSameNamedQueries(ns, table, 3);

    final List<UUID> onePage = ids(listQueriesOf(table, 100, null));
    assertEquals(3, onePage.size());
    assertEquals(
        onePage, pageQueriesOf(table), "pages must not skip or repeat queries with equal names");
  }

  private void createSameNamedQueries(TestNamespace ns, Table table, int count) {
    final String name = ns.prefix("same_name");
    for (int i = 0; i < count; i++) {
      final DatabaseService service =
          ns.trackRoot(
              Entity.DATABASE_SERVICE, createDatabaseService(ns.shortPrefix("pg_q_same_" + i)));
      createEntity(
          new CreateQuery()
              .withName(name)
              .withQuery("SELECT " + i + " FROM same_name_paging")
              .withQueryUsedIn(List.of(table.getEntityReference()))
              .withService(service.getFullyQualifiedName())
              .withDuration(0.0)
              .withQueryDate(System.currentTimeMillis()));
    }
  }

  private List<UUID> pageQueriesOf(Table table) {
    final List<UUID> paged = new ArrayList<>();
    String after = null;
    int pages = 0;
    do {
      final ListResponse<Query> response = listQueriesOf(table, 1, after);
      paged.addAll(ids(response));
      after = response.getPaging().getAfter();
      pages++;
    } while (after != null && pages < MAX_SAME_NAME_PAGES);
    return paged;
  }

  private ListResponse<Query> listQueriesOf(Table table, int limit, String after) {
    return listEntities(
        new ListParams()
            .setLimit(limit)
            .setAfter(after)
            .addQueryParam("entityId", table.getId().toString())
            .addQueryParam("entityType", Entity.TABLE));
  }

  private static List<UUID> ids(ListResponse<Query> response) {
    return response.getData().stream().map(Query::getId).toList();
  }

  @Test
  void test_queryWithDuration(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = getOrCreateTable(ns);
    DatabaseService service = getOrCreateDatabaseService(ns);

    CreateQuery request =
        new CreateQuery()
            .withName(ns.prefix("query_duration"))
            .withQuery("SELECT * FROM duration_test WHERE complex_condition = true")
            .withQueryUsedIn(List.of(table.getEntityReference()))
            .withService(service.getFullyQualifiedName())
            .withDuration(15.75)
            .withQueryDate(System.currentTimeMillis());

    Query query = createEntity(request);
    assertEquals(15.75, query.getDuration());

    // Update duration
    query.setDuration(25.5);
    Query updated = patchEntity(query.getId().toString(), query);
    assertEquals(25.5, updated.getDuration());
  }

  @Test
  void put_vote_queryUsage_update(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = getOrCreateTable(ns);
    DatabaseService service = getOrCreateDatabaseService(ns);

    CreateQuery request =
        new CreateQuery()
            .withName(ns.prefix("query_vote"))
            .withQuery("SELECT * FROM vote_test")
            .withQueryUsedIn(List.of(table.getEntityReference()))
            .withService(service.getFullyQualifiedName())
            .withDuration(0.0)
            .withQueryDate(System.currentTimeMillis());

    Query query = createEntity(request);
    assertNotNull(query);

    Query fetchedWithVotes = getEntityWithFields(query.getId().toString(), "votes");
    assertNotNull(fetchedWithVotes);
  }

  @Test
  void patch_queryUsedIn_200_ok(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table1 = getOrCreateTable(ns);
    DatabaseService service = getOrCreateDatabaseService(ns);

    // Create another table
    String shortId = ns.shortPrefix();
    CreateTable table2Request = new CreateTable();
    table2Request.setName("t_q2_" + shortId);
    table2Request.setDatabaseSchema(table1.getDatabaseSchema().getFullyQualifiedName());
    table2Request.setColumns(
        List.of(
            new Column().withName("id").withDataType(ColumnDataType.INT),
            new Column()
                .withName("description")
                .withDataType(ColumnDataType.VARCHAR)
                .withDataLength(255)));
    Table table2 = SdkClients.adminClient().tables().create(table2Request);

    CreateQuery request =
        new CreateQuery()
            .withName(ns.prefix("query_patch_used_in"))
            .withQuery("SELECT * FROM patch_test")
            .withQueryUsedIn(List.of(table1.getEntityReference()))
            .withService(service.getFullyQualifiedName())
            .withDuration(0.0)
            .withQueryDate(System.currentTimeMillis());

    Query query = createEntity(request);
    assertEquals(1, query.getQueryUsedIn().size());
    assertTrue(query.getQueryUsedIn().stream().anyMatch(ref -> ref.getId().equals(table1.getId())));

    // Update queryUsedIn to table2
    query.setQueryUsedIn(List.of(table2.getEntityReference()));
    Query updated = patchEntity(query.getId().toString(), query);

    Query fetched = getEntityWithFields(updated.getId().toString(), "queryUsedIn");
    assertEquals(1, fetched.getQueryUsedIn().size());
    assertTrue(
        fetched.getQueryUsedIn().stream().anyMatch(ref -> ref.getId().equals(table2.getId())));

    // Update to both tables
    query.setQueryUsedIn(List.of(table1.getEntityReference(), table2.getEntityReference()));
    Query updated2 = patchEntity(query.getId().toString(), query);

    Query fetched2 = getEntityWithFields(updated2.getId().toString(), "queryUsedIn");
    assertEquals(2, fetched2.getQueryUsedIn().size());
  }

  @Test
  void patch_usingFqn_queryUsedIn_200_ok(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table1 = getOrCreateTable(ns);
    DatabaseService service = getOrCreateDatabaseService(ns);

    // Create another table
    String shortId = ns.shortPrefix();
    CreateTable table2Request = new CreateTable();
    table2Request.setName("t_q3_" + shortId);
    table2Request.setDatabaseSchema(table1.getDatabaseSchema().getFullyQualifiedName());
    table2Request.setColumns(
        List.of(
            new Column().withName("id").withDataType(ColumnDataType.INT),
            new Column()
                .withName("email")
                .withDataType(ColumnDataType.VARCHAR)
                .withDataLength(255)));
    Table table2 = SdkClients.adminClient().tables().create(table2Request);

    CreateQuery request =
        new CreateQuery()
            .withName(ns.prefix("query_patch_fqn"))
            .withQuery("SELECT * FROM fqn_patch_test")
            .withQueryUsedIn(List.of(table1.getEntityReference()))
            .withService(service.getFullyQualifiedName())
            .withDuration(0.0)
            .withQueryDate(System.currentTimeMillis());

    Query query = createEntity(request);

    // Patch using FQN - update through ID since SDK doesn't have updateByName yet
    Query toUpdate = getEntityByName(query.getFullyQualifiedName());
    toUpdate.setQueryUsedIn(List.of(table2.getEntityReference()));

    Query updated = patchEntity(toUpdate.getId().toString(), toUpdate);

    Query fetched = getEntityByNameWithFields(updated.getFullyQualifiedName(), "queryUsedIn");
    assertEquals(1, fetched.getQueryUsedIn().size());
    assertTrue(
        fetched.getQueryUsedIn().stream().anyMatch(ref -> ref.getId().equals(table2.getId())));
  }

  @Test
  void test_usingFqn_patchQueryMustUpdateChecksum(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = getOrCreateTable(ns);
    DatabaseService service = getOrCreateDatabaseService(ns);

    String originalQueryText = "SELECT * FROM checksum_test_fqn";
    CreateQuery request =
        new CreateQuery()
            .withName(ns.prefix("query_checksum_fqn"))
            .withQuery(originalQueryText)
            .withQueryUsedIn(List.of(table.getEntityReference()))
            .withService(service.getFullyQualifiedName())
            .withDuration(0.0)
            .withQueryDate(System.currentTimeMillis());

    Query query = createEntity(request);
    String originalChecksum = query.getChecksum();
    assertNotNull(originalChecksum);

    // Update query text using FQN - update through ID since SDK doesn't have updateByName yet
    String newQueryText = "SELECT id, name FROM checksum_test_fqn WHERE active = true";
    Query toUpdate = getEntityByName(query.getFullyQualifiedName());
    toUpdate.setQuery(newQueryText);

    Query updated = patchEntity(toUpdate.getId().toString(), toUpdate);

    assertNotNull(updated.getChecksum());
    assertNotEquals(
        originalChecksum, updated.getChecksum(), "Checksum should change when query text changes");
    assertEquals(newQueryText, updated.getQuery());
  }

  @Test
  void test_patchQueryMustUpdateChecksum(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = getOrCreateTable(ns);
    DatabaseService service = getOrCreateDatabaseService(ns);

    String originalQueryText = "SELECT * FROM checksum_test_id";
    CreateQuery request =
        new CreateQuery()
            .withName(ns.prefix("query_checksum_id"))
            .withQuery(originalQueryText)
            .withQueryUsedIn(List.of(table.getEntityReference()))
            .withService(service.getFullyQualifiedName())
            .withDuration(0.0)
            .withQueryDate(System.currentTimeMillis());

    Query query = createEntity(request);
    String originalChecksum = query.getChecksum();
    assertNotNull(originalChecksum);

    // Update query text using ID
    String newQueryText = "SELECT id, name, created_at FROM checksum_test_id WHERE deleted = false";
    query.setQuery(newQueryText);

    Query updated = patchEntity(query.getId().toString(), query);

    assertNotNull(updated.getChecksum());
    assertNotEquals(
        originalChecksum, updated.getChecksum(), "Checksum should change when query text changes");
    assertEquals(newQueryText, updated.getQuery());
  }

  @Test
  void test_duplicateQueryChecksum(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = getOrCreateTable(ns);
    DatabaseService service = getOrCreateDatabaseService(ns);

    String queryText = "SELECT * FROM duplicate_checksum_test";

    CreateQuery request1 =
        new CreateQuery()
            .withName(ns.prefix("query_dup_1"))
            .withQuery(queryText)
            .withQueryUsedIn(List.of(table.getEntityReference()))
            .withService(service.getFullyQualifiedName())
            .withDuration(0.0)
            .withQueryDate(System.currentTimeMillis());

    Query query1 = createEntity(request1);
    assertNotNull(query1);

    // Create another query with different text
    CreateQuery request2 =
        new CreateQuery()
            .withName(ns.prefix("query_dup_2"))
            .withQuery("SELECT * FROM another_table")
            .withQueryUsedIn(List.of(table.getEntityReference()))
            .withService(service.getFullyQualifiedName())
            .withDuration(0.0)
            .withQueryDate(System.currentTimeMillis());

    Query query2 = createEntity(request2);
    assertNotNull(query2);

    // Attempt to create duplicate with same query text
    CreateQuery duplicateRequest =
        new CreateQuery()
            .withName(ns.prefix("query_dup_3"))
            .withQuery(queryText)
            .withQueryUsedIn(List.of(table.getEntityReference()))
            .withService(service.getFullyQualifiedName())
            .withDuration(0.0)
            .withQueryDate(System.currentTimeMillis());

    assertThrows(
        Exception.class,
        () -> createEntity(duplicateRequest),
        "Creating duplicate query with same text should fail");

    // Attempt to update query2 to same text as query1
    query2.setQuery(queryText);
    assertThrows(
        Exception.class,
        () -> patchEntity(query2.getId().toString(), query2),
        "Updating query to duplicate text should fail");
  }

  @Test
  @Disabled("Query users field not being populated correctly - needs investigation")
  void test_queryWithUsers(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = getOrCreateTable(ns);
    DatabaseService service = getOrCreateDatabaseService(ns);

    CreateQuery request =
        new CreateQuery()
            .withName(ns.prefix("query_with_users"))
            .withQuery("SELECT * FROM users_test")
            .withQueryUsedIn(List.of(table.getEntityReference()))
            .withService(service.getFullyQualifiedName())
            .withUsers(List.of(testUser1().getName(), testUser2().getName()))
            .withDuration(0.0)
            .withQueryDate(System.currentTimeMillis());

    Query query = createEntity(request);
    assertNotNull(query);

    // Verify users
    Query fetched = getEntityWithFields(query.getId().toString(), "users");
    assertNotNull(fetched.getUsers());
    assertEquals(2, fetched.getUsers().size());
    assertTrue(fetched.getUsers().contains(testUser1().getName()), "Query should have user1");
    assertTrue(fetched.getUsers().contains(testUser2().getName()), "Query should have user2");
  }

  @Test
  void test_batchFetchQueryFields(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = getOrCreateTable(ns);
    DatabaseService service = getOrCreateDatabaseService(ns);

    // Create additional table for testing queryUsedIn relationships
    String shortId = ns.shortPrefix();
    CreateTable table2Request = new CreateTable();
    table2Request.setName("t_batch_" + shortId);
    table2Request.setDatabaseSchema(table.getDatabaseSchema().getFullyQualifiedName());
    table2Request.setColumns(
        List.of(
            new Column().withName("id").withDataType(ColumnDataType.INT),
            new Column()
                .withName("data")
                .withDataType(ColumnDataType.VARCHAR)
                .withDataLength(255)));
    Table table2 = SdkClients.adminClient().tables().create(table2Request);

    // Create queries with different relationship patterns
    CreateQuery query1Request =
        new CreateQuery()
            .withName(ns.prefix("batch_query1"))
            .withQuery("SELECT * FROM batch_test1")
            .withQueryUsedIn(List.of(table.getEntityReference(), table2.getEntityReference()))
            .withService(service.getFullyQualifiedName())
            .withUsers(List.of(testUser1().getName(), testUser2().getName()))
            .withDuration(0.0)
            .withQueryDate(System.currentTimeMillis());
    Query query1 = createEntity(query1Request);

    CreateQuery query2Request =
        new CreateQuery()
            .withName(ns.prefix("batch_query2"))
            .withQuery("SELECT * FROM batch_test2")
            .withQueryUsedIn(List.of(table2.getEntityReference()))
            .withService(service.getFullyQualifiedName())
            .withUsers(List.of(testUser1().getName()))
            .withDuration(0.0)
            .withQueryDate(System.currentTimeMillis());
    Query query2 = createEntity(query2Request);

    CreateQuery query3Request =
        new CreateQuery()
            .withName(ns.prefix("batch_query3"))
            .withQuery("SELECT * FROM batch_test3")
            .withQueryUsedIn(List.of())
            .withService(service.getFullyQualifiedName())
            .withUsers(List.of(testUser2().getName()))
            .withDuration(0.0)
            .withQueryDate(System.currentTimeMillis());
    Query query3 = createEntity(query3Request);

    // Test 1: Fetch with all fields
    ListParams allFieldsParams = new ListParams();
    allFieldsParams.setFields("*");
    allFieldsParams.addFilter("include", "all");
    allFieldsParams.setLimit(100);
    ListResponse<Query> allFieldsResult = listEntities(allFieldsParams);

    Query fetchedQuery1 = findQueryInResults(allFieldsResult, query1.getId());
    Query fetchedQuery2 = findQueryInResults(allFieldsResult, query2.getId());
    Query fetchedQuery3 = findQueryInResults(allFieldsResult, query3.getId());

    assertNotNull(fetchedQuery1, "Query1 should be found");
    assertNotNull(fetchedQuery1.getQueryUsedIn());
    assertEquals(2, fetchedQuery1.getQueryUsedIn().size(), "Query1 should have 2 queryUsedIn");
    assertNotNull(fetchedQuery1.getUsers());
    assertEquals(2, fetchedQuery1.getUsers().size(), "Query1 should have 2 users");

    assertNotNull(fetchedQuery2, "Query2 should be found");
    assertNotNull(fetchedQuery2.getQueryUsedIn());
    assertEquals(1, fetchedQuery2.getQueryUsedIn().size(), "Query2 should have 1 queryUsedIn");
    assertNotNull(fetchedQuery2.getUsers());
    assertEquals(1, fetchedQuery2.getUsers().size(), "Query2 should have 1 user");

    assertNotNull(fetchedQuery3, "Query3 should be found");
    assertNotNull(fetchedQuery3.getQueryUsedIn());
    assertEquals(0, fetchedQuery3.getQueryUsedIn().size(), "Query3 should have 0 queryUsedIn");
    assertNotNull(fetchedQuery3.getUsers());
    assertEquals(1, fetchedQuery3.getUsers().size(), "Query3 should have 1 user");

    // Test 2: Fetch only queryUsedIn field
    ListParams queryUsedInParams = new ListParams();
    queryUsedInParams.setFields("queryUsedIn");
    queryUsedInParams.addFilter("include", "all");
    queryUsedInParams.setLimit(100);
    ListResponse<Query> queryUsedInOnly = listEntities(queryUsedInParams);
    Query queryUsedInResult = findQueryInResults(queryUsedInOnly, query1.getId());

    assertNotNull(queryUsedInResult, "Query should be found with queryUsedIn field");
    assertNotNull(queryUsedInResult.getQueryUsedIn());
    assertEquals(2, queryUsedInResult.getQueryUsedIn().size());

    // Test 3: Fetch only users field
    ListParams usersParams = new ListParams();
    usersParams.setFields("users");
    usersParams.addFilter("include", "all");
    usersParams.setLimit(100);
    ListResponse<Query> usersOnly = listEntities(usersParams);
    Query usersResult = findQueryInResults(usersOnly, query1.getId());

    assertNotNull(usersResult, "Query should be found with users field");
    assertNotNull(usersResult.getUsers());
    assertEquals(2, usersResult.getUsers().size());

    // Test 4: Fetch without relationship fields
    ListParams noRelFieldsParams = new ListParams();
    noRelFieldsParams.setFields("name,query");
    noRelFieldsParams.addFilter("include", "all");
    noRelFieldsParams.setLimit(100);
    ListResponse<Query> noRelFields = listEntities(noRelFieldsParams);
    Query noRelResult = findQueryInResults(noRelFields, query1.getId());

    assertNotNull(noRelResult, "Query should be found without relationship fields");
  }

  private Query findQueryInResults(ListResponse<Query> results, UUID queryId) {
    return results.getData().stream()
        .filter(q -> q.getId().equals(queryId))
        .findFirst()
        .orElse(null);
  }

  @Test
  void test_sensitivePIIQuery(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = getOrCreateTable(ns);
    DatabaseService service = getOrCreateDatabaseService(ns);

    String sensitiveQueryText = "SELECT ssn, credit_card FROM sensitive_data";

    CreateQuery request =
        new CreateQuery()
            .withName(ns.prefix("query_pii"))
            .withQuery(sensitiveQueryText)
            .withQueryUsedIn(List.of(table.getEntityReference()))
            .withService(service.getFullyQualifiedName())
            .withOwners(List.of(testUser1().getEntityReference()))
            .withTags(
                List.of(
                    new org.openmetadata.schema.type.TagLabel()
                        .withTagFQN("PII.Sensitive")
                        .withSource(org.openmetadata.schema.type.TagLabel.TagSource.CLASSIFICATION)
                        .withLabelType(org.openmetadata.schema.type.TagLabel.LabelType.MANUAL)))
            .withDuration(0.0)
            .withQueryDate(System.currentTimeMillis());

    Query query = createEntity(request);
    assertNotNull(query);

    // Owner should see the full query
    Query ownerView = client.queries().get(query.getId().toString(), "tags");
    assertEquals(sensitiveQueryText, ownerView.getQuery());

    // Admin should also see the full query
    Query adminView = SdkClients.adminClient().queries().get(query.getId().toString(), "tags");
    assertEquals(sensitiveQueryText, adminView.getQuery());

    // Verify PII tag is present
    assertNotNull(adminView.getTags());
    assertTrue(
        adminView.getTags().stream().anyMatch(tag -> tag.getTagFQN().equals("PII.Sensitive")));
  }

  // ===================================================================
  // BULK API SUPPORT
  // ===================================================================

  @Test
  void test_bulkCreate_duplicateQueryHandledGracefully(TestNamespace ns) {
    CreateQuery request = createRequest(ns.prefix("dup_bulk_q"), ns);
    Query existing = createEntity(request);
    assertNotNull(existing);

    BulkOperationResult result = executeBulkCreate(List.of(request));

    assertNotNull(result);
    assertEquals(1, result.getNumberOfRowsProcessed());
    assertEquals(0, result.getNumberOfRowsFailed());
    assertEquals(ApiStatus.SUCCESS, result.getStatus());
  }

  @Override
  protected BulkOperationResult executeBulkCreate(List<CreateQuery> createRequests) {
    return SdkClients.adminClient().queries().bulkCreateOrUpdate(createRequests);
  }

  @Override
  protected BulkOperationResult executeBulkCreateAsync(List<CreateQuery> createRequests) {
    return SdkClients.adminClient().queries().bulkCreateOrUpdateAsync(createRequests);
  }

  @Override
  protected CreateQuery createInvalidRequestForBulk(TestNamespace ns) {
    CreateQuery request = new CreateQuery();
    request.setName(ns.prefix("invalid_query"));
    return request;
  }
}
