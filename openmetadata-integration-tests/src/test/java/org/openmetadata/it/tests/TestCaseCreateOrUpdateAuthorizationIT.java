package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.openmetadata.it.auth.JwtAuthProvider;
import org.openmetadata.it.bootstrap.SharedEntities;
import org.openmetadata.it.tests.mcp.McpTestBase;
import org.openmetadata.it.tests.mcp.McpTestUtils;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateDatabase;
import org.openmetadata.schema.api.data.CreateDatabaseSchema;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.api.tests.CreateTestCase;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.ApiException;
import org.openmetadata.sdk.fluent.DatabaseServices;
import org.openmetadata.sdk.fluent.builders.TestCaseBuilder;
import org.openmetadata.service.util.FullyQualifiedName;

/**
 * Authorization of {@code PUT /v1/dataQuality/testCases} for a caller who is not an admin. Admins
 * skip the authorizer, so {@code TestCaseResourceIT} cannot see this path. The PUT is authorized
 * under {@code AuthorizationLogic.ANY}, which evaluates every request: a request whose context has
 * to load the test case must not be built for a test case the PUT is about to create.
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
public class TestCaseCreateOrUpdateAuthorizationIT extends McpTestBase {

  private static final HttpClient HTTP_CLIENT = HttpClient.newHttpClient();
  private static final String TEST_CASES_PATH = "/v1/dataQuality/testCases";
  private static final String COLUMN_NAME = "id";
  private static final String TABLE_RESOURCE = "table";
  private static final String TEST_CASE_RESOURCE = "testCase";

  /**
   * CreateTests on the table alone is enough to create a table and a column test case with PUT, but
   * not to update them.
   */
  @Test
  void tableCreateTestsPermissionCreatesButDoesNotUpdate(TestNamespace ns) throws Exception {
    Table table = createTable(ns);
    List<CreateTestCase> creates =
        List.of(createTestCaseRequest(ns, table), createColumnTestCaseRequest(ns, table));
    Grantee grantee = grant(ns, MetadataOperation.CREATE_TESTS, TABLE_RESOURCE);
    try {
      for (CreateTestCase create : creates) {
        HttpResponse<String> created = putTestCase(create, grantee.token());
        assertEquals(201, created.statusCode(), "Test case must be created: " + created.body());
        HttpResponse<String> updated =
            putTestCase(create.withDescription("updated"), grantee.token());
        assertEquals(403, updated.statusCode(), "Update must be refused: " + updated.body());
      }
    } finally {
      grantee.delete();
    }
  }

  /**
   * EditTests on the table alone is enough to update an existing table and column test case with
   * PUT, but not to create one.
   */
  @Test
  void tableEditTestsPermissionUpdatesButDoesNotCreate(TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    Table table = createTable(ns);
    List<CreateTestCase> existing =
        List.of(createTestCaseRequest(ns, table), createColumnTestCaseRequest(ns, table));
    existing.forEach(create -> admin.testCases().create(create));
    Grantee grantee = grant(ns, MetadataOperation.EDIT_TESTS, TABLE_RESOURCE);
    try {
      for (CreateTestCase create : existing) {
        HttpResponse<String> updated =
            putTestCase(create.withDescription("updated"), grantee.token());
        assertEquals(200, updated.statusCode(), "Test case must be updated: " + updated.body());
      }
      CreateTestCase newTestCase =
          createTestCaseRequest(ns, table).withName(ns.shortPrefix("new_tc"));
      HttpResponse<String> created = putTestCase(newTestCase, grantee.token());
      assertEquals(403, created.statusCode(), "Create must be refused: " + created.body());
    } finally {
      grantee.delete();
    }
  }

  /** Create on test cases alone is enough to create a new test case with PUT. */
  @Test
  void testCaseCreatePermissionCreatesTestCase(TestNamespace ns) throws Exception {
    CreateTestCase create = createTestCaseRequest(ns, createTable(ns));
    Grantee grantee = grant(ns, MetadataOperation.CREATE, TEST_CASE_RESOURCE);
    try {
      HttpResponse<String> created = putTestCase(create, grantee.token());
      assertEquals(201, created.statusCode(), "Test case must be created: " + created.body());
    } finally {
      grantee.delete();
    }
  }

  @ParameterizedTest
  @EnumSource(
      value = MetadataOperation.class,
      names = {"EDIT_OWNERS", "EDIT_TAGS"})
  void mcpOverwriteRespectsAnExplicitFieldDeny(MetadataOperation deniedOperation, TestNamespace ns)
      throws Exception {
    Table table = createTable(ns);
    OpenMetadataClient admin = SdkClients.adminClient();
    var shared = SharedEntities.get();
    EntityReference owner = shared.USER1.getEntityReference();
    TestCase stored =
        admin.testCases().create(createTestCaseRequest(ns, table).withOwners(List.of(owner)));
    Rule allow =
        new Rule()
            .withName("allowCaseWrites")
            .withEffect(Rule.Effect.ALLOW)
            .withOperations(List.of(MetadataOperation.CREATE, MetadataOperation.EDIT_ALL))
            .withResources(List.of(TEST_CASE_RESOURCE));
    Rule deny =
        new Rule()
            .withName("denyFieldEdit")
            .withEffect(Rule.Effect.DENY)
            .withOperations(List.of(deniedOperation))
            .withResources(List.of(TEST_CASE_RESOURCE));
    Grantee grantee = grant(ns, List.of(allow, deny));
    Map<String, Object> arguments = caseToolArguments(table, stored.getName());
    arguments.put("description", "Allowed description update");
    try {
      JsonNode accepted =
          executeMcpRequest(
                  McpTestUtils.createToolCallRequest("create_test_case", arguments),
                  "Bearer " + grantee.token())
              .path("result");
      assertFalse(accepted.path("isError").asBoolean(), accepted::toString);
      assertEquals("updated", accepted.path("structuredContent").path("_operation").asText());
      final String id = stored.getId().toString();
      final TestCase beforeRejection = admin.testCases().get(id, "testSuite");

      if (deniedOperation == MetadataOperation.EDIT_OWNERS) {
        arguments.put("owners", List.of(shared.USER2.getEntityReference()));
      } else {
        arguments.put("tags", List.of(shared.PII_SENSITIVE_TAG_LABEL));
      }
      JsonNode rejected =
          executeMcpRequest(
                  McpTestUtils.createToolCallRequest("create_test_case", arguments),
                  "Bearer " + grantee.token())
              .path("result");
      assertTrue(rejected.path("isError").asBoolean(), rejected::toString);
      assertEquals(403, rejected.path("structuredContent").path("statusCode").asInt());
      TestCase after = admin.testCases().get(id, "owners,tags,testSuite");
      assertEquals(beforeRejection.getVersion(), after.getVersion());
      assertEquals(beforeRejection.getTestSuite().getId(), after.getTestSuite().getId());
      assertEquals(
          List.of(owner.getId()), after.getOwners().stream().map(EntityReference::getId).toList());
      assertTrue(after.getTags() == null || after.getTags().isEmpty());
      assertEquals(grantee.user().getName(), after.getUpdatedBy());
    } finally {
      grantee.delete();
    }
  }

  /** EditAll on test cases updates an existing column test case, found by its stored FQN. */
  @Test
  void testCaseEditAllPermissionUpdatesExistingColumnTestCase(TestNamespace ns) throws Exception {
    CreateTestCase create = createColumnTestCaseRequest(ns, createTable(ns));
    SdkClients.adminClient().testCases().create(create);
    Grantee grantee = grant(ns, MetadataOperation.EDIT_ALL, TEST_CASE_RESOURCE);
    try {
      HttpResponse<String> updated =
          putTestCase(create.withDescription("updated"), grantee.token());
      assertEquals(200, updated.statusCode(), "Test case must be updated: " + updated.body());
    } finally {
      grantee.delete();
    }
  }

  /**
   * A caller with no grant on the table or the test case is refused, not told it is missing, and
   * the refused PUT leaves nothing behind, not even the table's test suite.
   */
  @Test
  void noPermissionReturns403ForNewTestCase(TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    Table table = createTable(ns);
    CreateTestCase create = createTestCaseRequest(ns, table);
    User user = createUser("tcput_du_" + ns.uniqueShortId(), List.of());
    try {
      HttpResponse<String> response = putTestCase(create, tokenFor(user));
      assertEquals(403, response.statusCode(), "PUT must be refused: " + response.body());
    } finally {
      admin.users().delete(user.getId());
    }
    assertNull(
        admin.tables().get(table.getId().toString(), "testSuite").getTestSuite(),
        "A refused PUT must not create the table's test suite");
  }

  @Test
  void mcpDeniedCreateLeavesNoTestCaseOrTestSuite(final TestNamespace ns) throws Exception {
    final OpenMetadataClient admin = SdkClients.adminClient();
    final Table table = createTable(ns);
    final String name = ns.shortPrefix("tc");
    final User user = createUser("tc_mcp_denied_" + ns.uniqueShortId(), List.of());
    try {
      final JsonNode rejected =
          executeMcpRequest(
                  McpTestUtils.createToolCallRequest(
                      "create_test_case", caseToolArguments(table, name)),
                  "Bearer " + tokenFor(user))
              .path("result");
      assertTrue(rejected.path("isError").asBoolean(), rejected::toString);
      assertEquals(403, rejected.path("structuredContent").path("statusCode").asInt());
      final String testCaseFqn = FullyQualifiedName.add(table.getFullyQualifiedName(), name);
      final ApiException missing =
          assertThrows(ApiException.class, () -> admin.testCases().getByName(testCaseFqn));
      assertEquals(404, missing.getStatusCode());
      assertNull(admin.tables().get(table.getId().toString(), "testSuite").getTestSuite());
    } finally {
      admin.users().delete(user.getId());
    }
  }

  private static Map<String, Object> caseToolArguments(final Table table, final String name) {
    return new HashMap<>(
        Map.of(
            "fqn",
            table.getFullyQualifiedName(),
            "name",
            name,
            "testDefinitionName",
            "tableRowCountToEqual",
            "parameterValues",
            List.of(Map.of("name", "value", "value", "100"))));
  }

  private record Grantee(User user, Role role, Policy policy) {
    String token() {
      return tokenFor(user);
    }

    void delete() {
      OpenMetadataClient admin = SdkClients.adminClient();
      admin.users().delete(user.getId());
      admin.roles().delete(role.getId());
      admin.policies().delete(policy.getId());
    }
  }

  /** A user whose only grant is {@code operation} on {@code resource}. */
  private static Grantee grant(TestNamespace ns, MetadataOperation operation, String resource) {
    return grant(
        ns,
        List.of(
            new Rule()
                .withName("allowOne")
                .withEffect(Rule.Effect.ALLOW)
                .withOperations(List.of(operation))
                .withResources(List.of(resource))));
  }

  private static Grantee grant(TestNamespace ns, List<Rule> rules) {
    OpenMetadataClient admin = SdkClients.adminClient();
    String id = ns.uniqueShortId();
    Policy policy =
        admin
            .policies()
            .create(
                new CreatePolicy()
                    .withName("tcput_pol_" + id)
                    .withDescription("Test case write policy")
                    .withRules(rules));
    Role role =
        admin
            .roles()
            .create(
                new CreateRole()
                    .withName("tcput_role_" + id)
                    .withPolicies(List.of(policy.getFullyQualifiedName())));
    return new Grantee(createUser("tcput_u_" + id, List.of(role.getId())), role, policy);
  }

  private static CreateTestCase createColumnTestCaseRequest(TestNamespace ns, Table table) {
    return TestCaseBuilder.create(SdkClients.adminClient())
        .name(ns.shortPrefix("ctc"))
        .forColumn(table, COLUMN_NAME)
        .testDefinition("columnValuesToBeNotNull")
        .build();
  }

  private static CreateTestCase createTestCaseRequest(TestNamespace ns, Table table) {
    return TestCaseBuilder.create(SdkClients.adminClient())
        .name(ns.shortPrefix("tc"))
        .forTable(table)
        .testDefinition("tableRowCountToEqual")
        .parameter("value", "100")
        .build();
  }

  private static User createUser(String userName, List<UUID> roles) {
    return SdkClients.adminClient()
        .users()
        .create(
            new CreateUser()
                .withName(userName)
                .withEmail(userName + "@test.openmetadata.org")
                .withRoles(roles));
  }

  private static String tokenFor(User user) {
    return JwtAuthProvider.tokenFor(user.getEmail(), user.getEmail(), new String[] {}, 3600);
  }

  private static HttpResponse<String> putTestCase(CreateTestCase create, String token)
      throws Exception {
    HttpRequest request =
        HttpRequest.newBuilder()
            .uri(URI.create(SdkClients.getServerUrl() + TEST_CASES_PATH))
            .header("Authorization", "Bearer " + token)
            .header("Content-Type", "application/json")
            .PUT(HttpRequest.BodyPublishers.ofString(JsonUtils.pojoToJson(create)))
            .build();
    return HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
  }

  private static Table createTable(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    String id = ns.uniqueShortId();
    DatabaseService service =
        DatabaseServices.builder()
            .name("pg_" + id)
            .connection(
                DatabaseServices.postgresConnection()
                    .hostPort("localhost:5432")
                    .username("test")
                    .build())
            .description("Test Postgres service")
            .create();
    Database database =
        admin
            .databases()
            .create(
                new CreateDatabase()
                    .withName("db_" + id)
                    .withService(service.getFullyQualifiedName()));
    DatabaseSchema schema =
        admin
            .databaseSchemas()
            .create(
                new CreateDatabaseSchema()
                    .withName("s_" + id)
                    .withDatabase(database.getFullyQualifiedName()));
    return admin
        .tables()
        .create(
            new CreateTable()
                .withName("t_" + id)
                .withDatabaseSchema(schema.getFullyQualifiedName())
                .withColumns(
                    List.of(new Column().withName(COLUMN_NAME).withDataType(ColumnDataType.INT))));
  }
}
