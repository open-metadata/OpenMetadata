package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.bootstrap.SharedEntities;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.GlossaryTermTestFactory;
import org.openmetadata.it.factories.GlossaryTestFactory;
import org.openmetadata.it.factories.PolicyTestFactory;
import org.openmetadata.it.factories.UserTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.policies.ResourcePermissionByName;
import org.openmetadata.schema.api.policies.ResourcePermissionsByName;
import org.openmetadata.schema.api.policies.ResourcePermissionsByNameRequest;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateTeam;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.Paging;
import org.openmetadata.schema.type.Permission;
import org.openmetadata.schema.type.ResourcePermission;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.fluent.builders.ColumnBuilder;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;
import org.openmetadata.service.security.policyevaluator.PermissionDebugInfo;

/**
 * Integration tests for Permissions resource operations.
 *
 * <p>Tests permission operations including: - Getting permissions for logged-in user - Getting
 * permissions for specific resource types - Getting permissions for specific entities - Getting
 * permissions by entity name - Getting permissions for policies - Permission access control (admin
 * vs non-admin)
 *
 * <p>Test isolation: Uses TestNamespace for unique entity names Parallelization: Safe for
 * concurrent execution via @Execution(ExecutionMode.CONCURRENT)
 *
 * <p>Migrated from: org.openmetadata.service.resources.permissions.PermissionsResourceTest
 */
@Execution(ExecutionMode.CONCURRENT)
public class PermissionsResourceIT {

  private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
  private static final List<MetadataOperation> HEADER_FIELD_EDITS =
      List.of(
          MetadataOperation.EDIT_TIER,
          MetadataOperation.EDIT_OWNERS,
          MetadataOperation.EDIT_CERTIFICATION);

  @Test
  void testServiceResourcesExposeTrigger() throws Exception {
    for (String serviceType : Entity.getServiceEntityTypes()) {
      ResourcePermission permission =
          getPermissionForResource(SdkClients.adminClient(), serviceType);
      assertTrue(
          permission.getPermissions().stream()
              .anyMatch(
                  p ->
                      p.getOperation() == MetadataOperation.TRIGGER
                          && p.getAccess() == Permission.Access.ALLOW),
          serviceType);
    }
  }

  @Test
  void testGetPermissionsForLoggedInUser() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    List<ResourcePermission> permissions = getPermissions(client);

    assertNotNull(permissions);
    assertFalse(permissions.isEmpty());

    permissions.forEach(
        rp -> {
          assertNotNull(rp.getResource());
          assertNotNull(rp.getPermissions());
          assertFalse(rp.getPermissions().isEmpty());
        });
  }

  @Test
  void testGetPermissionsForResourceType() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    ResourcePermission permission = getPermissionForResource(client, "table");

    assertNotNull(permission);
    assertEquals("table", permission.getResource());
    assertNotNull(permission.getPermissions());
    assertFalse(permission.getPermissions().isEmpty());

    boolean hasViewOperation =
        permission.getPermissions().stream()
            .anyMatch(p -> p.getOperation() == MetadataOperation.VIEW_ALL);
    assertTrue(hasViewOperation, "Admin should have VIEW_ALL permission on tables");
  }

  @Test
  void testGetPermissionsForSpecificEntity() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    TestNamespace ns = new TestNamespace("PermissionsResourceIT");

    Table table = createTestTable(client, ns, "test_permissions_table");

    ResourcePermission permission = getPermissionForEntity(client, "table", table.getId());

    assertNotNull(permission);
    assertEquals("table", permission.getResource());
    assertNotNull(permission.getPermissions());
    assertFalse(permission.getPermissions().isEmpty());

    boolean hasEditOperation =
        permission.getPermissions().stream()
            .anyMatch(
                p ->
                    p.getOperation() == MetadataOperation.EDIT_ALL
                        && p.getAccess() == Permission.Access.ALLOW);
    assertTrue(hasEditOperation, "Admin should have EDIT_ALL permission on specific table");

    cleanupTable(client, table);
  }

  @Test
  void testGetPermissionsForEntityByName() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    TestNamespace ns = new TestNamespace("PermissionsResourceIT");

    Table table = createTestTable(client, ns, "test_permissions_by_name");

    ResourcePermission permission =
        getPermissionForEntityByName(client, "table", table.getFullyQualifiedName());

    assertNotNull(permission);
    assertEquals("table", permission.getResource());
    assertNotNull(permission.getPermissions());
    assertFalse(permission.getPermissions().isEmpty());

    boolean hasDeleteOperation =
        permission.getPermissions().stream()
            .anyMatch(
                p ->
                    p.getOperation() == MetadataOperation.DELETE
                        && p.getAccess() == Permission.Access.ALLOW);
    assertTrue(hasDeleteOperation, "Admin should have DELETE permission on specific table");

    cleanupTable(client, table);
  }

  @Test
  void testGetPermissionsForPolicies() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    TestNamespace ns = new TestNamespace("PermissionsResourceIT");

    Policy dataConsumerPolicy = PolicyTestFactory.getDataConsumerPolicy(ns);
    assertNotNull(dataConsumerPolicy, "DataConsumer policy should exist");

    List<ResourcePermission> permissions =
        getPermissionsForPolicies(client, List.of(dataConsumerPolicy.getId()));

    assertNotNull(permissions);
    assertFalse(permissions.isEmpty());

    permissions.forEach(
        rp -> {
          assertNotNull(rp.getResource());
          assertNotNull(rp.getPermissions());
        });
  }

  /** OrganizationPolicy's noOwner() rule: anyone may claim an ownerless asset, not an owned one. */
  @Test
  void testDataConsumerMayEditOwnersOfAnOwnerlessTableOnly() throws Exception {
    final OpenMetadataClient adminClient = SdkClients.adminClient();
    final TestNamespace ns = new TestNamespace("PermissionsResourceIT");
    // The client signs in as this user, so it has to exist first.
    UserTestFactory.getDataConsumer(ns);
    final OpenMetadataClient dataConsumerClient = SdkClients.dataConsumerClient();
    final User owner = UserTestFactory.createUser(ns, "table_owner");
    final Table ownerless = createTestTable(adminClient, ns, "ownerless_table");
    final Table owned = createTestTableWithOwner(adminClient, ns, "owned_table", owner);

    assertEquals(Permission.Access.ALLOW, editOwnersAccess(dataConsumerClient, ownerless));
    assertEquals(Permission.Access.NOT_ALLOW, editOwnersAccess(dataConsumerClient, owned));

    cleanupTable(adminClient, ownerless);
    cleanupTable(adminClient, owned);
  }

  private Permission.Access editOwnersAccess(OpenMetadataClient client, Table table)
      throws Exception {
    return getPermissionForEntity(client, "table", table.getId()).getPermissions().stream()
        .filter(permission -> permission.getOperation() == MetadataOperation.EDIT_OWNERS)
        .map(Permission::getAccess)
        .findFirst()
        .orElseThrow();
  }

  @Test
  void testDataConsumerPermissionsOnNonOwnedTable() throws Exception {
    // The client signs in as this user, so it has to exist first.
    UserTestFactory.getDataConsumer(new TestNamespace("PermissionsResourceIT"));
    OpenMetadataClient dataConsumerClient = SdkClients.dataConsumerClient();
    OpenMetadataClient adminClient = SdkClients.adminClient();
    TestNamespace ns = new TestNamespace("PermissionsResourceIT");

    User dataSteward = UserTestFactory.getDataSteward(ns);
    Table table = createTestTableWithOwner(adminClient, ns, "non_owned_table", dataSteward);

    ResourcePermission permission =
        getPermissionForEntity(dataConsumerClient, "table", table.getId());

    assertNotNull(permission);
    assertEquals("table", permission.getResource());

    boolean hasViewPermission =
        permission.getPermissions().stream()
            .anyMatch(
                p ->
                    p.getOperation() == MetadataOperation.VIEW_ALL
                        && p.getAccess() == Permission.Access.ALLOW);
    assertTrue(hasViewPermission, "DataConsumer should have VIEW permission on non-owned table");

    boolean hasEditAllPermission =
        permission.getPermissions().stream()
            .anyMatch(
                p ->
                    p.getOperation() == MetadataOperation.EDIT_ALL
                        && p.getAccess() == Permission.Access.ALLOW);
    assertFalse(
        hasEditAllPermission,
        "DataConsumer should NOT have EDIT_ALL permission on non-owned table");

    cleanupTable(adminClient, table);
  }

  @Test
  void testDataConsumerPermissionsOnOwnedTable() throws Exception {
    // The client signs in as this user, so it has to exist first.
    UserTestFactory.getDataConsumer(new TestNamespace("PermissionsResourceIT"));
    OpenMetadataClient dataConsumerClient = SdkClients.dataConsumerClient();
    OpenMetadataClient adminClient = SdkClients.adminClient();
    TestNamespace ns = new TestNamespace("PermissionsResourceIT");

    User dataConsumer = UserTestFactory.getDataConsumer(ns);
    Table table = createTestTableWithOwner(adminClient, ns, "owned_table", dataConsumer);

    ResourcePermission permission =
        getPermissionForEntity(dataConsumerClient, "table", table.getId());

    assertNotNull(permission);
    assertEquals("table", permission.getResource());

    boolean hasViewPermission =
        permission.getPermissions().stream()
            .anyMatch(
                p ->
                    p.getOperation() == MetadataOperation.VIEW_ALL
                        && p.getAccess() == Permission.Access.ALLOW);
    assertTrue(hasViewPermission, "DataConsumer should have VIEW permission on owned table");

    boolean hasEditDescriptionPermission =
        permission.getPermissions().stream()
            .anyMatch(
                p ->
                    p.getOperation() == MetadataOperation.EDIT_DESCRIPTION
                        && p.getAccess() == Permission.Access.ALLOW);
    assertTrue(
        hasEditDescriptionPermission,
        "DataConsumer should have EDIT_DESCRIPTION permission on owned table");

    cleanupTable(adminClient, table);
  }

  @Test
  void testNonAdminCannotGetAnotherUserPermissions() {
    // The client signs in as this user, so it has to exist first.
    UserTestFactory.getDataConsumer(new TestNamespace("PermissionsResourceIT"));
    OpenMetadataClient dataConsumerClient = SdkClients.dataConsumerClient();
    TestNamespace ns = new TestNamespace("PermissionsResourceIT");

    User dataSteward = UserTestFactory.getDataSteward(ns);

    assertThrows(
        Exception.class,
        () -> getPermissionsForUser(dataConsumerClient, dataSteward.getName()),
        "Non-admin user should not be able to get another user's permissions");
  }

  @Test
  @org.junit.jupiter.api.Disabled("User creation failure - needs UserTestFactory investigation")
  void testAdminCanGetAnotherUserPermissions() throws Exception {
    OpenMetadataClient adminClient = SdkClients.adminClient();
    TestNamespace ns = new TestNamespace("PermissionsResourceIT");

    User dataConsumer = UserTestFactory.getDataConsumer(ns);

    List<ResourcePermission> permissions =
        getPermissionsForUser(adminClient, dataConsumer.getName());

    assertNotNull(permissions);
    assertFalse(permissions.isEmpty());
  }

  @Test
  void testGetPermissionsForMultiplePolicies() throws Exception {
    OpenMetadataClient adminClient = SdkClients.adminClient();
    TestNamespace ns = new TestNamespace("PermissionsResourceIT");

    Policy dataConsumerPolicy = PolicyTestFactory.getDataConsumerPolicy(ns);
    Policy dataStewardPolicy = PolicyTestFactory.getDataStewardPolicy(ns);

    List<ResourcePermission> permissions =
        getPermissionsForPolicies(
            adminClient, List.of(dataConsumerPolicy.getId(), dataStewardPolicy.getId()));

    assertNotNull(permissions);
    assertFalse(permissions.isEmpty());

    permissions.forEach(
        rp -> {
          assertNotNull(rp.getResource());
          assertNotNull(rp.getPermissions());

          List<Permission> allowedPerms =
              rp.getPermissions().stream()
                  .filter(p -> p.getAccess() == Permission.Access.ALLOW)
                  .toList();
          assertFalse(allowedPerms.isEmpty(), "Should have some ALLOW permissions from policies");
        });
  }

  @Test
  void test_debugPermissions_adminCanDebugAnyUser() throws Exception {
    OpenMetadataClient adminClient = SdkClients.adminClient();
    TestNamespace ns = new TestNamespace("PermissionsResourceIT");

    User testUser = UserTestFactory.createUser(ns, "test-debug-user");
    Team testTeam = createTestTeam(adminClient, ns, "test-debug-team");

    addUserToTeam(adminClient, testTeam, testUser);

    PermissionDebugInfo debugInfo = getDebugPermissionsForUser(adminClient, testUser.getName());

    assertEquals(testUser.getName(), debugInfo.getUser().getName());
    assertNotNull(debugInfo.getDirectRoles());
    assertNotNull(debugInfo.getTeamPermissions());
    assertNotNull(debugInfo.getSummary());

    cleanupUser(adminClient, testUser);
    cleanupTeam(adminClient, testTeam);
  }

  @Test
  void test_debugPermissions_userCanDebugOwnPermissions() throws Exception {
    OpenMetadataClient adminClient = SdkClients.adminClient();
    TestNamespace ns = new TestNamespace("PermissionsResourceIT");

    User testUser = UserTestFactory.createUser(ns, "test-debug-own-user");

    PermissionDebugInfo debugInfo = getDebugPermissionsForUser(adminClient, testUser.getName());

    assertEquals(testUser.getName(), debugInfo.getUser().getName());
    assertNotNull(debugInfo.getDirectRoles());
    assertNotNull(debugInfo.getTeamPermissions());
    assertNotNull(debugInfo.getSummary());

    cleanupUser(adminClient, testUser);
  }

  @Test
  void test_debugPermissions_userCannotDebugOtherUserPermissions() throws Exception {
    OpenMetadataClient user1Client = SdkClients.user1Client();
    org.openmetadata.it.bootstrap.SharedEntities shared =
        org.openmetadata.it.bootstrap.SharedEntities.get();

    // user1 tries to debug user2's permissions - should fail
    assertThrows(
        Exception.class,
        () -> getDebugPermissionsForUser(user1Client, shared.USER2.getName()),
        "User should not be able to debug another user's permissions");
  }

  @Test
  void test_debugMyPermissions() throws Exception {
    OpenMetadataClient adminClient = SdkClients.adminClient();

    PermissionDebugInfo debugInfo = getDebugMyPermissions(adminClient);

    assertNotNull(debugInfo.getUser());
    assertNotNull(debugInfo.getUser().getName());
    assertNotNull(debugInfo.getDirectRoles());
    assertNotNull(debugInfo.getTeamPermissions());
    assertNotNull(debugInfo.getSummary());
  }

  @Test
  void testListEntitiesWithPermissions_adminGetsInlinePermissions() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    TestNamespace ns = new TestNamespace("PermissionsResourceIT");

    DatabaseSchema schema = createTestSchema(ns);
    Table table1 = createTableInSchema(client, ns, schema, "perm_list_admin_1");
    Table table2 = createTableInSchema(client, ns, schema, "perm_list_admin_2");

    // Opting in returns each listed entity's permissions inline, keyed by entity id.
    TableListWrapper withPermissions = listTables(client, schema.getFullyQualifiedName(), true);
    assertNotNull(
        withPermissions.entityPermissions,
        "entityPermissions must be present when includePermissions=true");
    assertEquals(2, withPermissions.data.size());
    for (Table table : withPermissions.data) {
      ResourcePermission permission =
          withPermissions.entityPermissions.get(table.getId().toString());
      assertNotNull(permission, "each listed table carries inline permissions");
      assertEquals("table", permission.getResource());
      assertTrue(
          hasAllow(permission, MetadataOperation.EDIT_ALL),
          "admin has EDIT_ALL inline for a listed table");
    }

    // Default listing carries no permissions, so existing endpoints pay nothing.
    TableListWrapper withoutPermissions = listTables(client, schema.getFullyQualifiedName(), false);
    assertNull(
        withoutPermissions.entityPermissions,
        "entityPermissions is omitted unless the request opts in");

    cleanupTable(client, table1);
    cleanupTable(client, table2);
  }

  @Test
  void testListEntitiesWithPermissions_nonAdminGetsReducedPermissions() throws Exception {
    OpenMetadataClient adminClient = SdkClients.adminClient();
    OpenMetadataClient nonAdminClient = SdkClients.user2Client();
    TestNamespace ns = new TestNamespace("PermissionsResourceIT");

    DatabaseSchema schema = createTestSchema(ns);
    Table table = createTableInSchema(adminClient, ns, schema, "perm_list_non_admin");

    TableListWrapper listed = listTables(nonAdminClient, schema.getFullyQualifiedName(), true);
    assertNotNull(listed.entityPermissions);
    ResourcePermission permission = listed.entityPermissions.get(table.getId().toString());
    assertNotNull(permission, "non-admin still gets inline permissions for entities it can view");
    assertFalse(
        hasAllow(permission, MetadataOperation.EDIT_ALL),
        "non-admin has no EDIT_ALL on an admin-owned table");
    assertFalse(
        hasAllow(permission, MetadataOperation.DELETE),
        "non-admin has no DELETE on an admin-owned table");

    // The sidecar describes the page; it must never decide what the page contains. A non-admin has
    // to see the same rows either way, or opting in would silently change the collection.
    TableListWrapper withoutPermissions =
        listTables(nonAdminClient, schema.getFullyQualifiedName(), false);
    assertNull(withoutPermissions.entityPermissions);
    assertEquals(
        idsOf(withoutPermissions),
        idsOf(listed),
        "includePermissions must not change which rows a non-admin sees");

    cleanupTable(adminClient, table);
  }

  private Set<String> idsOf(TableListWrapper page) {
    return page.data.stream().map(table -> table.getId().toString()).collect(Collectors.toSet());
  }

  @Test
  void testListEntitiesWithPermissions_paginationRemainsIntact() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    TestNamespace ns = new TestNamespace("PermissionsResourceIT");

    DatabaseSchema schema = createTestSchema(ns);
    List<Table> created = new ArrayList<>();
    for (int i = 0; i < 5; i++) {
      created.add(createTableInSchema(client, ns, schema, "perm_page_" + i));
    }

    // Walk the whole collection two rows at a time. Opting into the sidecar must leave paging
    // untouched: every row appears exactly once, the sidecar describes exactly the rows on its own
    // page, and the cursor chain terminates on its own.
    Set<String> seen = new LinkedHashSet<>();
    String after = null;
    int pagesFetched = 0;
    do {
      TableListWrapper page = listTablesPaged(client, schema.getFullyQualifiedName(), 2, after);
      assertNotNull(page.entityPermissions, "opted-in page must carry the permission sidecar");
      assertEquals(
          page.data.stream().map(table -> table.getId().toString()).collect(Collectors.toSet()),
          page.entityPermissions.keySet(),
          "sidecar must describe exactly the rows returned on this page");
      for (Table table : page.data) {
        assertTrue(seen.add(table.getId().toString()), "row returned twice: " + table.getName());
      }
      after = page.paging == null ? null : page.paging.getAfter();
      pagesFetched++;
    } while (after != null && pagesFetched < 10);

    assertEquals(created.size(), seen.size(), "paging must surface every row exactly once");

    for (Table table : created) {
      cleanupTable(client, table);
    }
  }

  @Test
  void testListGlossaryTermsWithPermissions_eachRowCarriesItsPermissions() throws Exception {
    TestNamespace ns = new TestNamespace("PermissionsResourceIT");
    Glossary glossary = GlossaryTestFactory.createSimple(ns);
    Set<String> terms =
        Set.of(
            GlossaryTermTestFactory.createWithName(ns, glossary, "perm_list_term_1")
                .getId()
                .toString(),
            GlossaryTermTestFactory.createWithName(ns, glossary, "perm_list_term_2")
                .getId()
                .toString());
    String byGlossary = "limit=50&glossary=" + glossary.getId();

    for (OpenMetadataClient client : List.of(SdkClients.adminClient(), SdkClients.user2Client())) {
      assertSidecarMatchesEntityPermissions(
          client, Entity.GLOSSARY_TERM, "/v1/glossaryTerms?" + byGlossary, terms);
      assertSidecarMatchesEntityPermissions(
          client, Entity.GLOSSARY_TERM, "/v1/glossaryTerms/search?" + byGlossary, terms);
    }
  }

  @Test
  void testListRolesWithPermissions_eachPageCarriesItsRowsPermissions() throws Exception {
    OpenMetadataClient adminClient = SdkClients.adminClient();
    TestNamespace ns = new TestNamespace("PermissionsResourceIT");
    Role role =
        adminClient
            .roles()
            .create(
                new CreateRole()
                    .withName(ns.prefix("perm_list_role"))
                    .withPolicies(List.of("DataConsumerPolicy")));
    try {
      for (OpenMetadataClient client : List.of(adminClient, SdkClients.user2Client())) {
        // Roles are global and other tests add them concurrently, so walk the listing to the
        // created role instead of assuming which page it lands on.
        Map<String, ResourcePermission> sidecars = walkSidecars(client, "/v1/roles?limit=100");
        ResourcePermission listed = sidecars.get(role.getId().toString());
        assertNotNull(listed, "the role listing must carry the created role's permissions");
        assertEquals(
            accessByOperation(getPermissionForEntity(client, Entity.ROLE, role.getId())),
            accessByOperation(listed));
      }
    } finally {
      adminClient.roles().delete(role.getId().toString(), Map.of("hardDelete", "true"));
    }
  }

  /**
   * The page at {@code path} carries exactly {@code expectedRows}, each with the permissions {@code
   * GET /permissions/{resource}/{id}} answers for the same caller, and no map unless asked.
   */
  private void assertSidecarMatchesEntityPermissions(
      OpenMetadataClient client, String resource, String path, Set<String> expectedRows)
      throws Exception {
    EntityListWrapper page = listPage(client, path + "&includePermissions=true");
    assertEquals(expectedRows, rowIds(page), path);
    assertNotNull(page.entityPermissions, path + " must carry entityPermissions when opted in");
    assertEquals(expectedRows, page.entityPermissions.keySet(), path);
    for (String id : expectedRows) {
      assertEquals(
          accessByOperation(getPermissionForEntity(client, resource, UUID.fromString(id))),
          accessByOperation(page.entityPermissions.get(id)),
          path + " row " + id);
    }
    assertNull(listPage(client, path).entityPermissions, path + " omits the map unless opted in");
  }

  /** Follows the cursor listing at {@code path}; each page's map must name exactly its rows. */
  private Map<String, ResourcePermission> walkSidecars(OpenMetadataClient client, String path)
      throws Exception {
    Map<String, ResourcePermission> sidecars = new HashMap<>();
    String after = null;
    int pagesFetched = 0;
    do {
      String pagePath = path + "&includePermissions=true";
      if (after != null) {
        pagePath += "&after=" + URLEncoder.encode(after, StandardCharsets.UTF_8);
      }
      EntityListWrapper page = listPage(client, pagePath);
      assertNotNull(page.entityPermissions, pagePath + " must carry entityPermissions");
      assertEquals(rowIds(page), page.entityPermissions.keySet(), pagePath);
      sidecars.putAll(page.entityPermissions);
      after = page.paging == null ? null : page.paging.getAfter();
      pagesFetched++;
    } while (after != null && pagesFetched < 50);
    return sidecars;
  }

  private EntityListWrapper listPage(OpenMetadataClient client, String path) throws Exception {
    String response = client.getHttpClient().executeForString(HttpMethod.GET, path, null);
    return OBJECT_MAPPER.readValue(response, EntityListWrapper.class);
  }

  private static Set<String> rowIds(EntityListWrapper page) {
    return page.data.stream().map(row -> String.valueOf(row.get("id"))).collect(Collectors.toSet());
  }

  private static Map<MetadataOperation, Permission.Access> accessByOperation(
      ResourcePermission permission) {
    return permission.getPermissions().stream()
        .collect(Collectors.toMap(Permission::getOperation, Permission::getAccess));
  }

  private TableListWrapper listTablesPaged(
      OpenMetadataClient client, String schemaFqn, int limit, String after) throws Exception {
    StringBuilder path =
        new StringBuilder("/v1/tables?includePermissions=true&limit=")
            .append(limit)
            .append("&databaseSchema=")
            .append(URLEncoder.encode(schemaFqn, StandardCharsets.UTF_8));
    if (after != null) {
      path.append("&after=").append(URLEncoder.encode(after, StandardCharsets.UTF_8));
    }
    String response =
        client.getHttpClient().executeForString(HttpMethod.GET, path.toString(), null);
    return OBJECT_MAPPER.readValue(response, TableListWrapper.class);
  }

  private boolean hasAllow(ResourcePermission permission, MetadataOperation operation) {
    return permission.getPermissions().stream()
        .anyMatch(p -> p.getOperation() == operation && p.getAccess() == Permission.Access.ALLOW);
  }

  private DatabaseSchema createTestSchema(TestNamespace ns) throws Exception {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    return DatabaseSchemaTestFactory.createSimple(ns, service);
  }

  private Table createTableInSchema(
      OpenMetadataClient client, TestNamespace ns, DatabaseSchema schema, String tableName)
      throws Exception {
    CreateTable createTable = new CreateTable();
    createTable.setName(ns.prefix(tableName));
    createTable.setDatabaseSchema(schema.getFullyQualifiedName());
    createTable.setColumns(
        List.of(ColumnBuilder.of("id", "BIGINT").primaryKey().notNull().build()));
    return client.tables().create(createTable);
  }

  private TableListWrapper listTables(
      OpenMetadataClient client, String schemaFqn, boolean includePermissions) throws Exception {
    String path =
        "/v1/tables?limit=50&databaseSchema="
            + URLEncoder.encode(schemaFqn, StandardCharsets.UTF_8);
    if (includePermissions) {
      path += "&includePermissions=true";
    }
    String response = client.getHttpClient().executeForString(HttpMethod.GET, path, null);
    return OBJECT_MAPPER.readValue(response, TableListWrapper.class);
  }

  private List<ResourcePermission> getPermissions(OpenMetadataClient client) throws Exception {
    String response =
        client.getHttpClient().executeForString(HttpMethod.GET, "/v1/permissions", null);
    ResourcePermissionListWrapper wrapper =
        OBJECT_MAPPER.readValue(response, ResourcePermissionListWrapper.class);
    return wrapper.getData();
  }

  private List<ResourcePermission> getPermissionsForUser(OpenMetadataClient client, String username)
      throws Exception {
    String response =
        client
            .getHttpClient()
            .executeForString(HttpMethod.GET, "/v1/permissions?user=" + username, null);
    ResourcePermissionListWrapper wrapper =
        OBJECT_MAPPER.readValue(response, ResourcePermissionListWrapper.class);
    return wrapper.getData();
  }

  private ResourcePermission getPermissionForResource(OpenMetadataClient client, String resource)
      throws Exception {
    String response =
        client
            .getHttpClient()
            .executeForString(HttpMethod.GET, "/v1/permissions/" + resource, null);
    return OBJECT_MAPPER.readValue(response, ResourcePermission.class);
  }

  private ResourcePermission getPermissionForEntity(
      OpenMetadataClient client, String resource, UUID entityId) throws Exception {
    String response =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET, "/v1/permissions/" + resource + "/" + entityId.toString(), null);
    return OBJECT_MAPPER.readValue(response, ResourcePermission.class);
  }

  private ResourcePermission getPermissionForEntityByName(
      OpenMetadataClient client, String resource, String entityName) throws Exception {
    String response =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET, "/v1/permissions/" + resource + "/name/" + entityName, null);
    return OBJECT_MAPPER.readValue(response, ResourcePermission.class);
  }

  private List<ResourcePermission> getPermissionsForPolicies(
      OpenMetadataClient client, List<UUID> policyIds) throws Exception {
    StringBuilder queryParams = new StringBuilder();
    for (int i = 0; i < policyIds.size(); i++) {
      if (i > 0) {
        queryParams.append("&");
      }
      queryParams.append("ids=").append(policyIds.get(i).toString());
    }

    String response =
        client
            .getHttpClient()
            .executeForString(HttpMethod.GET, "/v1/permissions/policies?" + queryParams, null);
    ResourcePermissionListWrapper wrapper =
        OBJECT_MAPPER.readValue(response, ResourcePermissionListWrapper.class);
    return wrapper.getData();
  }

  @Test
  void permissionsByName_adminBatchMatchesPerNameAnswers() throws Exception {
    final OpenMetadataClient adminClient = SdkClients.adminClient();
    final TestNamespace ns = new TestNamespace("PermissionsResourceIT");
    final Table first = createTestTable(adminClient, ns, "batch_admin_first");
    final Table second = createTestTable(adminClient, ns, "batch_admin_second");
    try {
      assertBatchMatchesPerNameAnswers(
          adminClient,
          List.of(
              first.getFullyQualifiedName(),
              second.getFullyQualifiedName(),
              ns.prefix("no_such_table")));
    } finally {
      cleanupTable(adminClient, first);
      cleanupTable(adminClient, second);
    }
  }

  /**
   * isOwner() and matchAnyTag() rules decide per row (on operations the default DataConsumer role
   * does not already grant), and an isOwner() deny on an operation an
   * unconditional rule allows denies the owned row only — the row answer a type-level permission
   * cannot give. Each batch entry is the answer the per-name endpoint gives.
   */
  @Test
  void permissionsByName_conditionalRulesMatchPerNameAnswers() throws Exception {
    final OpenMetadataClient adminClient = SdkClients.adminClient();
    final TestNamespace ns = new TestNamespace("PermissionsResourceIT");
    final Principal principal =
        createPrincipalWithRules(
            adminClient,
            ns,
            "batchConditional",
            List.of(
                rule("ownerEditsLineage", Rule.Effect.ALLOW, MetadataOperation.EDIT_LINEAGE)
                    .withCondition("isOwner()"),
                rule(
                        "piiEditsCustomFields",
                        Rule.Effect.ALLOW,
                        MetadataOperation.EDIT_CUSTOM_FIELDS)
                    .withCondition(
                        "matchAnyTag('"
                            + SharedEntities.get().PII_SENSITIVE_TAG_LABEL.getTagFQN()
                            + "')"),
                rule("anyoneRenames", Rule.Effect.ALLOW, MetadataOperation.EDIT_DISPLAY_NAME),
                rule("ownerMayNotRename", Rule.Effect.DENY, MetadataOperation.EDIT_DISPLAY_NAME)
                    .withCondition("isOwner()")));
    final Table owned = createTestTableWithOwner(adminClient, ns, "batch_owned", principal.user());
    // Owned by someone else: OrganizationPolicy's noOwner() would open an ownerless table up.
    final User otherOwner = UserTestFactory.createUser(ns, "batch_other_owner");
    final Table tagged = createTaggedTable(adminClient, ns, "batch_pii", otherOwner);
    final Table plain = createTestTableWithOwner(adminClient, ns, "batch_plain", otherOwner);
    try {
      final Map<String, ResourcePermissionByName> batch =
          assertBatchMatchesPerNameAnswers(
              principal.client(),
              List.of(
                  owned.getFullyQualifiedName(),
                  tagged.getFullyQualifiedName(),
                  plain.getFullyQualifiedName(),
                  ns.prefix("no_such_table")));

      final ResourcePermission ownedPermission =
          batch.get(owned.getFullyQualifiedName()).getPermission();
      final ResourcePermission plainPermission =
          batch.get(plain.getFullyQualifiedName()).getPermission();
      assertTrue(hasAllow(ownedPermission, MetadataOperation.EDIT_LINEAGE));
      assertFalse(hasAllow(plainPermission, MetadataOperation.EDIT_LINEAGE));
      assertEquals(
          Permission.Access.DENY, accessOf(ownedPermission, MetadataOperation.EDIT_DISPLAY_NAME));
      assertTrue(hasAllow(plainPermission, MetadataOperation.EDIT_DISPLAY_NAME));
      assertTrue(
          hasAllow(
              batch.get(tagged.getFullyQualifiedName()).getPermission(),
              MetadataOperation.EDIT_CUSTOM_FIELDS));
      assertFalse(hasAllow(plainPermission, MetadataOperation.EDIT_CUSTOM_FIELDS));
    } finally {
      cleanupTable(adminClient, owned);
      cleanupTable(adminClient, tagged);
      cleanupTable(adminClient, plain);
      cleanupUser(adminClient, otherOwner);
      cleanupPrincipal(adminClient, principal);
    }
  }

  @Test
  void permissionsByName_evaluatesForTheCallerOnly() throws Exception {
    final OpenMetadataClient adminClient = SdkClients.adminClient();
    final TestNamespace ns = new TestNamespace("PermissionsResourceIT");
    UserTestFactory.getDataConsumer(ns);
    final Table table = createTestTable(adminClient, ns, "batch_caller_only");
    try {
      final String response =
          SdkClients.dataConsumerClient()
              .getHttpClient()
              .executeForString(
                  HttpMethod.POST,
                  "/v1/permissions/table/names?user=admin",
                  new ResourcePermissionsByNameRequest()
                      .withNames(List.of(table.getFullyQualifiedName())));
      final ResourcePermission permission =
          OBJECT_MAPPER
              .readValue(response, ResourcePermissionsByName.class)
              .getData()
              .getFirst()
              .getPermission();
      assertFalse(hasAllow(permission, MetadataOperation.EDIT_ALL));
    } finally {
      cleanupTable(adminClient, table);
    }
  }

  /** A task is loaded to evaluate it, so a missing one fails the per-name endpoint: an error entry. */
  @Test
  void permissionsByName_reportsAnEntryThePerNameEndpointFailsFor() throws Exception {
    final OpenMetadataClient adminClient = SdkClients.adminClient();
    final String missingTask = new TestNamespace("PermissionsResourceIT").prefix("no_such_task");
    assertThrows(
        OpenMetadataException.class,
        () -> getPermissionForEntityByName(adminClient, Entity.TASK, missingTask));

    final ResourcePermissionByName entry =
        postPermissionsByName(adminClient, Entity.TASK, List.of(missingTask)).getData().getFirst();

    assertNull(entry.getPermission());
    assertNotNull(entry.getError());
  }

  @Test
  void permissionsByName_emptyListAnswersNoEntries() throws Exception {
    assertTrue(
        postPermissionsByName(SdkClients.adminClient(), Entity.TABLE, List.of())
            .getData()
            .isEmpty());
  }

  @Test
  void permissionsByName_refusesMoreThanOneHundredNames() {
    final List<String> names =
        Stream.iterate(0, index -> index + 1).limit(101).map(index -> "table_" + index).toList();
    final OpenMetadataException error =
        assertThrows(
            OpenMetadataException.class,
            () -> postPermissionsByName(SdkClients.adminClient(), Entity.TABLE, names));
    assertEquals(400, error.getStatusCode());
  }

  /** Each entry carries what the per-name endpoint answers: its permission, or its failure. */
  private Map<String, ResourcePermissionByName> assertBatchMatchesPerNameAnswers(
      OpenMetadataClient client, List<String> names) throws Exception {
    final Map<String, ResourcePermissionByName> batch =
        postPermissionsByName(client, Entity.TABLE, names).getData().stream()
            .collect(Collectors.toMap(ResourcePermissionByName::getName, entry -> entry));
    assertEquals(Set.copyOf(names), batch.keySet());
    for (String name : names) {
      final ResourcePermissionByName entry = batch.get(name);
      final ResourcePermission perName = permissionByNameOrNull(client, name);
      assertEquals(perName, entry.getPermission(), name);
      assertEquals(perName == null, entry.getError() != null, name);
    }
    return batch;
  }

  private ResourcePermission permissionByNameOrNull(OpenMetadataClient client, String name)
      throws Exception {
    ResourcePermission permission;
    try {
      permission =
          getPermissionForEntityByName(
              client, Entity.TABLE, URLEncoder.encode(name, StandardCharsets.UTF_8));
    } catch (OpenMetadataException e) {
      assertEquals(404, e.getStatusCode(), name);
      permission = null;
    }
    return permission;
  }

  private ResourcePermissionsByName postPermissionsByName(
      OpenMetadataClient client, String resource, List<String> names) throws Exception {
    final String response =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST,
                "/v1/permissions/" + resource + "/names",
                new ResourcePermissionsByNameRequest().withNames(names));
    return OBJECT_MAPPER.readValue(response, ResourcePermissionsByName.class);
  }

  private static Permission.Access accessOf(
      ResourcePermission permission, MetadataOperation operation) {
    return permission.getPermissions().stream()
        .filter(candidate -> candidate.getOperation() == operation)
        .map(Permission::getAccess)
        .findFirst()
        .orElseThrow();
  }

  private Table createTaggedTable(
      OpenMetadataClient client, TestNamespace ns, String tableName, User owner) {
    final DatabaseSchema schema =
        DatabaseSchemaTestFactory.createSimple(ns, DatabaseServiceTestFactory.createPostgres(ns));
    return client
        .tables()
        .create(
            new CreateTable()
                .withName(ns.prefix(tableName))
                .withDatabaseSchema(schema.getFullyQualifiedName())
                .withColumns(List.of(ColumnBuilder.of("id", "BIGINT").build()))
                .withOwners(List.of(owner.getEntityReference()))
                .withTags(List.of(SharedEntities.get().PII_SENSITIVE_TAG_LABEL)));
  }

  /** The header's tier, owner and certification edits stay closed when only EditAll is allowed. */
  @Test
  void anExplicitFieldEditDenyBeatsAnEditAllAllow() throws Exception {
    final OpenMetadataClient adminClient = SdkClients.adminClient();
    final TestNamespace ns = new TestNamespace("PermissionsResourceIT");
    final Table table = createTestTable(adminClient, ns, "edit_all_allowed_table");
    try {
      final Principal principal =
          createPrincipalWithRules(
              adminClient,
              ns,
              "editAllAllowed",
              List.of(
                  rule("editAll", Rule.Effect.ALLOW, MetadataOperation.EDIT_ALL),
                  rule("fieldEdits", Rule.Effect.DENY, HEADER_FIELD_EDITS)));
      try {
        final Map<MetadataOperation, Permission.Access> access =
            accessByOperation(principal.client(), table);
        HEADER_FIELD_EDITS.forEach(
            operation ->
                assertEquals(Permission.Access.DENY, access.get(operation), operation.value()));
        assertEquals(Permission.Access.ALLOW, access.get(MetadataOperation.EDIT_DISPLAY_NAME));
      } finally {
        cleanupPrincipal(adminClient, principal);
      }
    } finally {
      cleanupTable(adminClient, table);
    }
  }

  /** Allowing the header's field edits by name does not survive an EditAll deny. */
  @Test
  void anEditAllDenyRefusesFieldEditsAllowedByName() throws Exception {
    final OpenMetadataClient adminClient = SdkClients.adminClient();
    final TestNamespace ns = new TestNamespace("PermissionsResourceIT");
    final Table table = createTestTable(adminClient, ns, "edit_all_denied_table");
    try {
      final Principal principal =
          createPrincipalWithRules(
              adminClient,
              ns,
              "editAllDenied",
              List.of(
                  rule("editAll", Rule.Effect.DENY, MetadataOperation.EDIT_ALL),
                  rule("fieldEdits", Rule.Effect.ALLOW, HEADER_FIELD_EDITS)));
      try {
        final Map<MetadataOperation, Permission.Access> access =
            accessByOperation(principal.client(), table);
        HEADER_FIELD_EDITS.forEach(
            operation ->
                assertEquals(Permission.Access.DENY, access.get(operation), operation.value()));
        // Not a blanket refusal: OrganizationPolicy still lets the user view the table.
        assertEquals(Permission.Access.ALLOW, access.get(MetadataOperation.VIEW_ALL));
      } finally {
        cleanupPrincipal(adminClient, principal);
      }
    } finally {
      cleanupTable(adminClient, table);
    }
  }

  /**
   * What {@code GET /permissions/query} answers for a role's Query rules: the table page reads it
   * to decide whether to show the Queries tab. A Query view deny is DENY; denying only ViewBasic
   * leaves ViewAll allowed; an {@code isOwner()} rule is CONDITIONAL_ALLOW at the resource level.
   */
  @Test
  void queryResourcePermissions_followTheRolesQueryViewRules() throws Exception {
    final OpenMetadataClient adminClient = SdkClients.adminClient();
    final TestNamespace ns = new TestNamespace("PermissionsResourceIT");
    final List<String> dataConsumer = List.of("DataConsumerPolicy");

    assertQueryAccess(
        adminClient,
        createPrincipalWithRules(
            adminClient,
            ns,
            "queryViewDenied",
            List.of(
                queryRule(
                    "denyQueryView",
                    Rule.Effect.DENY,
                    List.of(MetadataOperation.VIEW_ALL, MetadataOperation.VIEW_BASIC))),
            dataConsumer),
        Map.of(MetadataOperation.VIEW_BASIC, Permission.Access.DENY));
    assertQueryAccess(
        adminClient,
        createPrincipalWithRules(
            adminClient,
            ns,
            "queryViewBasicDenied",
            List.of(
                queryRule(
                    "denyQueryViewBasic", Rule.Effect.DENY, List.of(MetadataOperation.VIEW_BASIC))),
            dataConsumer),
        Map.of(
            MetadataOperation.VIEW_BASIC, Permission.Access.DENY,
            MetadataOperation.VIEW_ALL, Permission.Access.ALLOW));
    // Evaluated on its own: a user also inherits OrganizationPolicy, whose unconditional ViewAll
    // rule outranks conditionalAllow, so only the policy's own answer shows the isOwner() rule.
    final Policy ownerOnly =
        adminClient
            .policies()
            .create(
                new CreatePolicy()
                    .withName(ns.prefix("queryViewIfOwner_policy"))
                    .withRules(
                        List.of(
                            new Rule()
                                .withName("allowTableView")
                                .withResources(List.of(Entity.TABLE))
                                .withOperations(List.of(MetadataOperation.VIEW_ALL))
                                .withEffect(Rule.Effect.ALLOW),
                            queryRule(
                                    "allowQueryViewIfOwner",
                                    Rule.Effect.ALLOW,
                                    List.of(
                                        MetadataOperation.VIEW_ALL, MetadataOperation.VIEW_BASIC))
                                .withCondition("isOwner()"))));
    try {
      assertEquals(
          Permission.Access.CONDITIONAL_ALLOW.value(),
          policyQueryAccess(adminClient, ownerOnly.getId(), MetadataOperation.VIEW_BASIC),
          "an isOwner() rule on Query view answers conditionalAllow");
    } finally {
      adminClient.policies().delete(ownerOnly.getId().toString());
    }
  }

  /** What {@code /permissions/policies} answers for {@code operation} on the Query resource. */
  private static String policyQueryAccess(
      OpenMetadataClient adminClient, UUID policyId, MetadataOperation operation) throws Exception {
    final JsonNode resources =
        OBJECT_MAPPER
            .readTree(
                adminClient
                    .getHttpClient()
                    .executeForString(
                        HttpMethod.GET, "/v1/permissions/policies?ids=" + policyId, null))
            .path("data");
    for (JsonNode resource : resources) {
      if (Entity.QUERY.equals(resource.path("resource").asText())) {
        for (JsonNode permission : resource.path("permissions")) {
          if (operation.value().equals(permission.path("operation").asText())) {
            return permission.path("access").asText();
          }
        }
      }
    }
    return null;
  }

  private void assertQueryAccess(
      OpenMetadataClient adminClient,
      Principal principal,
      Map<MetadataOperation, Permission.Access> expected)
      throws Exception {
    try {
      final Map<MetadataOperation, Permission.Access> access =
          getPermissionForResource(principal.client(), Entity.QUERY).getPermissions().stream()
              .collect(Collectors.toMap(Permission::getOperation, Permission::getAccess));
      expected.forEach(
          (operation, want) ->
              assertEquals(
                  want, access.get(operation), principal.role().getName() + " " + operation));
    } finally {
      cleanupPrincipal(adminClient, principal);
    }
  }

  private static Rule queryRule(
      String name, Rule.Effect effect, List<MetadataOperation> operations) {
    return new Rule()
        .withName(name)
        .withResources(List.of(Entity.QUERY))
        .withOperations(operations)
        .withEffect(effect);
  }

  private record Principal(OpenMetadataClient client, User user, Role role, Policy policy) {}

  private static Rule rule(String name, Rule.Effect effect, MetadataOperation operation) {
    return rule(name, effect, List.of(operation));
  }

  private static Rule rule(String name, Rule.Effect effect, List<MetadataOperation> operations) {
    return new Rule()
        .withName(name)
        .withResources(List.of(Entity.ALL_RESOURCES))
        .withOperations(operations)
        .withEffect(effect);
  }

  private static Principal createPrincipalWithRules(
      OpenMetadataClient adminClient, TestNamespace ns, String label, List<Rule> rules) {
    return createPrincipalWithRules(adminClient, ns, label, rules, List.of());
  }

  /** A user whose one role carries a policy of {@code rules} plus {@code otherPolicies}. */
  private static Principal createPrincipalWithRules(
      OpenMetadataClient adminClient,
      TestNamespace ns,
      String label,
      List<Rule> rules,
      List<String> otherPolicies) {
    final String name = ns.prefix(label);
    final Policy policy =
        adminClient
            .policies()
            .create(new CreatePolicy().withName(name + "_policy").withRules(rules));
    final Role role =
        adminClient
            .roles()
            .create(
                new CreateRole()
                    .withName(name + "_role")
                    .withPolicies(
                        Stream.concat(
                                Stream.of(policy.getFullyQualifiedName()), otherPolicies.stream())
                            .toList()));
    final String userName = ns.shortPrefix() + label.toLowerCase();
    final String email = userName + "@test.openmetadata.org";
    final User user =
        adminClient
            .users()
            .create(
                new CreateUser()
                    .withName(userName)
                    .withEmail(email)
                    .withRoles(List.of(role.getId())));
    return new Principal(
        SdkClients.createClient(email, email, new String[] {}), user, role, policy);
  }

  private static void cleanupPrincipal(OpenMetadataClient adminClient, Principal principal) {
    adminClient.users().delete(principal.user().getId().toString());
    adminClient.roles().delete(principal.role().getId().toString());
    adminClient.policies().delete(principal.policy().getId().toString());
  }

  private Map<MetadataOperation, Permission.Access> accessByOperation(
      OpenMetadataClient client, Table table) throws Exception {
    return getPermissionForEntity(client, "table", table.getId()).getPermissions().stream()
        .collect(Collectors.toMap(Permission::getOperation, Permission::getAccess));
  }

  private Table createTestTable(OpenMetadataClient client, TestNamespace ns, String tableName)
      throws Exception {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);

    CreateTable createTable = new CreateTable();
    createTable.setName(ns.prefix(tableName));
    createTable.setDatabaseSchema(schema.getFullyQualifiedName());
    createTable.setDescription("Test table for permissions testing");
    createTable.setColumns(
        List.of(
            ColumnBuilder.of("id", "BIGINT").primaryKey().notNull().build(),
            ColumnBuilder.of("name", "VARCHAR").dataLength(255).build()));

    return client.tables().create(createTable);
  }

  private Table createTestTableWithOwner(
      OpenMetadataClient client, TestNamespace ns, String tableName, User owner) throws Exception {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);

    CreateTable createTable = new CreateTable();
    createTable.setName(ns.prefix(tableName));
    createTable.setDatabaseSchema(schema.getFullyQualifiedName());
    createTable.setDescription("Test table with owner for permissions testing");
    createTable.setColumns(
        List.of(
            ColumnBuilder.of("id", "BIGINT").primaryKey().notNull().build(),
            ColumnBuilder.of("name", "VARCHAR").dataLength(255).build()));
    createTable.setOwners(List.of(owner.getEntityReference()));

    return client.tables().create(createTable);
  }

  private void cleanupTable(OpenMetadataClient client, Table table) throws Exception {
    try {
      client.tables().delete(table.getId().toString());
    } catch (OpenMetadataException e) {
      // Ignore cleanup errors
    }
  }

  private Team createTestTeam(OpenMetadataClient client, TestNamespace ns, String teamName)
      throws Exception {
    CreateTeam createTeam = new CreateTeam();
    createTeam.setName(ns.prefix(teamName));
    createTeam.setDisplayName(ns.prefix(teamName));
    createTeam.setDescription("Test team for permissions testing");
    createTeam.setTeamType(CreateTeam.TeamType.GROUP);
    return client.teams().create(createTeam);
  }

  private void addUserToTeam(OpenMetadataClient client, Team team, User user) throws Exception {
    User fetchedUser = client.users().get(user.getId().toString(), "teams");
    List<EntityReference> teams = new ArrayList<>();
    if (fetchedUser.getTeams() != null) {
      teams.addAll(fetchedUser.getTeams());
    }
    teams.add(team.getEntityReference());
    fetchedUser.setTeams(teams);
    client.users().update(user.getId(), fetchedUser);
  }

  private void cleanupUser(OpenMetadataClient client, User user) throws Exception {
    try {
      client.users().delete(user.getId().toString());
    } catch (OpenMetadataException e) {
      // Ignore cleanup errors
    }
  }

  private void cleanupTeam(OpenMetadataClient client, Team team) throws Exception {
    try {
      client.teams().delete(team.getId().toString());
    } catch (OpenMetadataException e) {
      // Ignore cleanup errors
    }
  }

  private PermissionDebugInfo getDebugPermissionsForUser(OpenMetadataClient client, String username)
      throws Exception {
    String response =
        client
            .getHttpClient()
            .executeForString(HttpMethod.GET, "/v1/permissions/debug/user/" + username, null);
    return OBJECT_MAPPER.readValue(response, PermissionDebugInfo.class);
  }

  private PermissionDebugInfo getDebugMyPermissions(OpenMetadataClient client) throws Exception {
    String response =
        client.getHttpClient().executeForString(HttpMethod.GET, "/v1/permissions/debug/me", null);
    return OBJECT_MAPPER.readValue(response, PermissionDebugInfo.class);
  }

  private static class ResourcePermissionListWrapper {
    private List<ResourcePermission> data;

    public List<ResourcePermission> getData() {
      return data;
    }

    public void setData(List<ResourcePermission> data) {
      this.data = data;
    }
  }

  @JsonIgnoreProperties(ignoreUnknown = true)
  private static class TableListWrapper {
    public List<Table> data;
    public Map<String, ResourcePermission> entityPermissions;
    public Paging paging;
  }

  @JsonIgnoreProperties(ignoreUnknown = true)
  private static class EntityListWrapper {
    public List<Map<String, Object>> data;
    public Map<String, ResourcePermission> entityPermissions;
    public Paging paging;
  }
}
