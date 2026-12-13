package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.node.ArrayNode;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.factories.UserTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.services.CreateDatabaseService;
import org.openmetadata.schema.api.services.DatabaseConnection;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.automations.CreateWorkflow;
import org.openmetadata.schema.entity.automations.TestServiceConnectionRequest;
import org.openmetadata.schema.entity.automations.Workflow;
import org.openmetadata.schema.entity.automations.WorkflowStatus;
import org.openmetadata.schema.entity.automations.WorkflowType;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.services.ServiceType;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.services.connections.database.MysqlConnection;
import org.openmetadata.schema.services.connections.database.common.basicAuth;
import org.openmetadata.schema.services.connections.pipeline.DatabricksPipelineConnection;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.Permission;
import org.openmetadata.schema.type.PipelineConnection;
import org.openmetadata.schema.type.ResourcePermission;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.ForbiddenException;
import org.openmetadata.sdk.exceptions.InvalidRequestException;
import org.openmetadata.sdk.models.ListParams;
import org.openmetadata.sdk.models.ListResponse;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;
import org.openmetadata.service.fernet.Fernet;
import org.openmetadata.service.secrets.masker.PasswordEntityMasker;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Integration tests for Workflow entity operations.
 *
 * <p>Tests workflow creation, listing, retrieval, and filtering. Workflows are automation units
 * that trigger API calls to the OpenMetadata server.
 *
 * <p>Migrated from: org.openmetadata.service.resources.automations.WorkflowResourceTest
 *
 * <p>Test isolation: Uses TestNamespace for unique entity names Parallelization: Safe for
 * concurrent execution via @Execution(ExecutionMode.CONCURRENT)
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
public class WorkflowResourceIT {

  private static final Logger LOG = LoggerFactory.getLogger(WorkflowResourceIT.class);
  private static final String ATHENA_SECRET = "never-echo-this-secret";
  private static final String SERVICE_PASSWORD = "openmetadata_password";
  private static final String WORKFLOW_PATH = "/v1/automations/workflows";

  private CreateWorkflow createRequest(String name) {
    return new CreateWorkflow()
        .withName(name)
        .withDescription(name)
        .withWorkflowType(WorkflowType.TEST_CONNECTION)
        .withRequest(
            new TestServiceConnectionRequest()
                .withServiceType(ServiceType.DATABASE)
                .withConnectionType("Mysql")
                .withConnection(mysqlConnection(SERVICE_PASSWORD)));
  }

  private DatabaseConnection mysqlConnection(String password) {
    return new DatabaseConnection()
        .withConfig(
            new MysqlConnection()
                .withHostPort("mysql:3306")
                .withUsername("openmetadata_user")
                .withAuthType(new basicAuth().withPassword(password)));
  }

  @ParameterizedTest
  @EnumSource(
      value = HttpMethod.class,
      names = {"POST", "PUT"})
  void testConnectionCreateRequiresServiceEdit(HttpMethod method, TestNamespace ns) {
    final WorkflowOperator operator = workflowOperator(ns);
    final DatabaseService service =
        testConnectionService(ns, UserTestFactory.createUser(ns, "connectionOwner"));
    assertFalse(canEditService(operator.client(), service));
    assertNotNull(operator.client().databaseServices().get(service.getId().toString()));
    final CreateWorkflow newService = createRequest(ns.shortPrefix() + "newServiceTest");
    ((TestServiceConnectionRequest) newService.getRequest())
        .setServiceName(ns.shortPrefix() + "unregisteredService");
    assertNotNull(createWorkflow(operator.client(), newService, method, ns).getId());

    final CreateWorkflow request =
        maskedServiceRequest(ns.shortPrefix() + "existingServiceTest", service);
    assertThrows(
        ForbiddenException.class, () -> createWorkflow(operator.client(), request, method, ns));
  }

  @ParameterizedTest
  @EnumSource(
      value = HttpMethod.class,
      names = {"POST", "PUT"})
  void testConnectionServiceOwnerCanReuseSecrets(HttpMethod method, TestNamespace ns) {
    final WorkflowOperator operator = workflowOperator(ns);
    final DatabaseService service = testConnectionService(ns, operator.user());
    assertTrue(canEditService(operator.client(), service));
    final CreateWorkflow request =
        maskedServiceRequest(ns.shortPrefix() + "ownerServiceTest", service);

    final Workflow created = createWorkflow(operator.client(), request, method, ns);

    assertEquals(PasswordEntityMasker.PASSWORD_MASK, workflowPassword(created));
    final Workflow runnerWorkflow =
        SdkClients.ingestionBotClient().workflows().getByName(created.getFullyQualifiedName());
    assertEquals(SERVICE_PASSWORD, workflowPassword(runnerWorkflow));
    assertEquals(
        service.getName(),
        JsonUtils.valueToTree(runnerWorkflow.getRequest()).get("serviceName").asText());
  }

  @ParameterizedTest
  @EnumSource(
      value = HttpMethod.class,
      names = {"POST", "PUT"})
  void testConnectionAcceptsAnEncryptedPasswordOnlyAsItsServicesStoredValue(
      HttpMethod method, TestNamespace ns) {
    final OpenMetadataClient admin = SdkClients.adminClient();
    final DatabaseService service =
        testConnectionService(ns, UserTestFactory.createUser(ns, "cipherOwner"));
    final String serviceToken = storedServicePassword(service);

    final CreateWorkflow fromService =
        encryptedPasswordRequest(
            ns.shortPrefix() + "cipherFromService", serviceToken, service.getName());
    final Workflow created = createWorkflow(admin, fromService, method, ns);
    assertEquals(
        SERVICE_PASSWORD,
        workflowPassword(
            SdkClients.ingestionBotClient()
                .workflows()
                .getByName(created.getFullyQualifiedName())));

    for (final String serviceName : new String[] {null, ns.shortPrefix() + "unregisteredService"}) {
      final CreateWorkflow copy =
          encryptedPasswordRequest(ns.shortPrefix() + "cipherCopy", serviceToken, serviceName);
      final InvalidRequestException refused =
          assertThrows(
              InvalidRequestException.class, () -> createWorkflow(admin, copy, method, ns));
      assertEquals(400, refused.getStatusCode());
    }
  }

  @Test
  void patchAcceptsAnEncryptedPasswordOnlyAsTheWorkflowsStoredValue(TestNamespace ns) {
    final OpenMetadataClient admin = SdkClients.adminClient();
    final DatabaseService service =
        testConnectionService(ns, UserTestFactory.createUser(ns, "cipherPatchOwner"));
    final String serviceToken = storedServicePassword(service);
    final Workflow workflow =
        createWorkflow(admin, createRequest(ns.shortPrefix() + "cipherPatch"), HttpMethod.POST, ns);
    final String workflowToken = storedWorkflowPassword(workflow);

    final ArrayNode copyToken = JsonUtils.getObjectMapper().createArrayNode();
    copyToken
        .addObject()
        .put("op", "replace")
        .put("path", "/request/connection/config/authType/password")
        .put("value", serviceToken);
    final InvalidRequestException refused =
        assertThrows(
            InvalidRequestException.class,
            () -> admin.workflows().patch(workflow.getId(), copyToken));
    assertEquals(400, refused.getStatusCode());
    assertEquals(workflowToken, storedWorkflowPassword(workflow));

    final ArrayNode status = JsonUtils.getObjectMapper().createArrayNode();
    status
        .addObject()
        .put("op", "add")
        .put("path", "/status")
        .put("value", WorkflowStatus.SUCCESSFUL.value());
    assertEquals(
        WorkflowStatus.SUCCESSFUL, admin.workflows().patch(workflow.getId(), status).getStatus());
    assertEquals(SERVICE_PASSWORD, Fernet.getInstance().decrypt(storedWorkflowPassword(workflow)));
  }

  private static String storedWorkflowPassword(Workflow workflow) {
    final String json =
        TestSuiteBootstrap.getJdbi()
            .withHandle(
                handle ->
                    handle
                        .createQuery("SELECT json FROM automations_workflow WHERE id = :id")
                        .bind("id", workflow.getId().toString())
                        .mapTo(String.class)
                        .one());
    return JsonUtils.readTree(json).at("/request/connection/config/authType/password").asText();
  }

  private CreateWorkflow encryptedPasswordRequest(String name, String token, String serviceName) {
    final CreateWorkflow request = createRequest(name);
    ((TestServiceConnectionRequest) request.getRequest())
        .withServiceName(serviceName)
        .withConnection(mysqlConnection(token));
    return request;
  }

  private static String storedServicePassword(DatabaseService service) {
    final String json =
        TestSuiteBootstrap.getJdbi()
            .withHandle(
                handle ->
                    handle
                        .createQuery("SELECT json FROM dbservice_entity WHERE id = :id")
                        .bind("id", service.getId().toString())
                        .mapTo(String.class)
                        .one());
    return JsonUtils.readTree(json).at("/connection/config/authType/password").asText();
  }

  private WorkflowOperator workflowOperator(TestNamespace ns) {
    final OpenMetadataClient admin = SdkClients.adminClient();
    final Policy policy =
        ns.trackRoot(
            Entity.POLICY,
            admin
                .policies()
                .create(
                    new CreatePolicy()
                        .withName(ns.shortPrefix() + "workflowPolicy")
                        .withRules(
                            List.of(
                                new Rule()
                                    .withName("CreateWorkflows")
                                    .withEffect(Rule.Effect.ALLOW)
                                    .withResources(
                                        List.of(Entity.WORKFLOW, Entity.INGESTION_PIPELINE))
                                    .withOperations(List.of(MetadataOperation.CREATE)),
                                new Rule()
                                    .withName("ViewServicesAndWorkflows")
                                    .withEffect(Rule.Effect.ALLOW)
                                    .withResources(
                                        List.of(Entity.DATABASE_SERVICE, Entity.WORKFLOW))
                                    .withOperations(List.of(MetadataOperation.VIEW_ALL))))));
    final Role role =
        ns.trackRoot(
            Entity.ROLE,
            admin
                .roles()
                .create(
                    new CreateRole()
                        .withName(ns.shortPrefix() + "workflowRole")
                        .withPolicies(List.of(policy.getFullyQualifiedName()))));
    final User user =
        ns.trackRoot(
            Entity.USER,
            admin
                .users()
                .create(
                    new CreateUser()
                        .withName(ns.shortPrefix() + "workflowOperator")
                        .withEmail(ns.shortPrefix() + "workflowOperator@test.openmetadata.org")
                        .withRoles(List.of(role.getId()))));
    return new WorkflowOperator(
        SdkClients.createClient(user.getName(), user.getEmail(), new String[] {}), user);
  }

  private DatabaseService testConnectionService(TestNamespace ns, User owner) {
    return ns.trackRoot(
        Entity.DATABASE_SERVICE,
        SdkClients.adminClient()
            .databaseServices()
            .create(
                new CreateDatabaseService()
                    .withName(ns.shortPrefix() + "connectionService")
                    .withServiceType(CreateDatabaseService.DatabaseServiceType.Mysql)
                    .withConnection(mysqlConnection(SERVICE_PASSWORD))
                    .withOwners(List.of(owner.getEntityReference()))));
  }

  private boolean canEditService(OpenMetadataClient client, DatabaseService service) {
    final ResourcePermission permission =
        client
            .getHttpClient()
            .execute(
                HttpMethod.GET,
                "/v1/permissions/databaseService/" + service.getId(),
                null,
                ResourcePermission.class);
    return permission.getPermissions().stream()
            .filter(operation -> operation.getOperation() == MetadataOperation.EDIT_ALL)
            .findFirst()
            .orElseThrow()
            .getAccess()
        == Permission.Access.ALLOW;
  }

  private CreateWorkflow maskedServiceRequest(String name, DatabaseService service) {
    final CreateWorkflow request = createRequest(name);
    ((TestServiceConnectionRequest) request.getRequest())
        .withServiceName(service.getName())
        .withConnection(mysqlConnection(PasswordEntityMasker.PASSWORD_MASK));
    return request;
  }

  private Workflow createWorkflow(
      OpenMetadataClient client, CreateWorkflow request, HttpMethod method, TestNamespace ns) {
    return ns.trackRoot(
        Entity.WORKFLOW,
        client.getHttpClient().execute(method, WORKFLOW_PATH, request, Workflow.class));
  }

  @AfterEach
  void cleanupWorkflows(TestNamespace ns) {
    // Workflows are not included in the generic namespace cleanup mapping.
    for (final TestNamespace.EntityRoot root : ns.drainTrackedRoots().reversed()) {
      if (Entity.WORKFLOW.equals(root.entityType())) {
        SdkClients.adminClient()
            .getHttpClient()
            .executeForString(
                HttpMethod.DELETE, WORKFLOW_PATH + "/" + root.id() + "?hardDelete=true", null);
      } else {
        ns.trackRoot(root.entityType(), root.id());
      }
    }
  }

  private String workflowPassword(Workflow workflow) {
    return JsonUtils.valueToTree(workflow.getRequest())
        .at("/connection/config/authType/password")
        .asText();
  }

  private record WorkflowOperator(OpenMetadataClient client, User user) {}

  /** A raw config map, since a typed AthenaConnection cannot hold an invalid URI. */
  private CreateWorkflow athenaTestConnectionRequest(String name, String s3StagingDir) {
    Map<String, Object> config =
        Map.of(
            "type",
            "Athena",
            "s3StagingDir",
            s3StagingDir,
            "workgroup",
            "primary",
            "awsConfig",
            Map.of(
                "awsRegion", "us-east-1",
                "awsAccessKeyId", "AKIAEXAMPLE",
                "awsSecretAccessKey", ATHENA_SECRET));
    return new CreateWorkflow()
        .withName(name)
        .withWorkflowType(WorkflowType.TEST_CONNECTION)
        .withRequest(
            new TestServiceConnectionRequest()
                .withServiceType(ServiceType.DATABASE)
                .withConnectionType("Athena")
                .withConnection(new DatabaseConnection().withConfig(config)));
  }

  @Test
  void post_workflowCreate_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    String workflowName = ns.prefix("workflow");

    CreateWorkflow createRequest = createRequest(workflowName);
    Workflow workflow = client.workflows().create(createRequest);

    assertNotNull(workflow);
    assertNotNull(workflow.getId());
    assertEquals(workflowName, workflow.getName());
    assertEquals(WorkflowType.TEST_CONNECTION, workflow.getWorkflowType());
    assertNotNull(workflow.getRequest());
    assertNull(
        workflow.getOpenMetadataServerConnection(),
        "SECURITY: Create response must NOT return openMetadataServerConnection to prevent JWT token exposure");
  }

  @Test
  void get_workflowById_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    String workflowName = ns.prefix("getById");

    CreateWorkflow createRequest = createRequest(workflowName);
    Workflow created = client.workflows().create(createRequest);

    Workflow fetched = client.workflows().get(created.getId().toString());
    assertNotNull(fetched);
    assertEquals(created.getId(), fetched.getId());
    assertEquals(created.getName(), fetched.getName());
    assertEquals(created.getWorkflowType(), fetched.getWorkflowType());
  }

  @Test
  void get_workflowByName_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    String workflowName = ns.prefix("getByName");

    CreateWorkflow createRequest = createRequest(workflowName);
    Workflow created = client.workflows().create(createRequest);

    Workflow fetched = client.workflows().getByName(created.getFullyQualifiedName());
    assertNotNull(fetched);
    assertEquals(created.getId(), fetched.getId());
    assertEquals(created.getName(), fetched.getName());
  }

  @Test
  void get_listWorkflows_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    for (int i = 0; i < 3; i++) {
      String workflowName = ns.prefix("listWorkflow" + i);
      CreateWorkflow createRequest = createRequest(workflowName);
      client.workflows().create(createRequest);
    }

    ListParams params = new ListParams();
    params.setLimit(100);
    ListResponse<Workflow> response = client.workflows().list(params);

    assertNotNull(response);
    assertNotNull(response.getData());
    assertTrue(response.getData().size() >= 3);
  }

  @Test
  void get_listWorkflowsFiltered_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    String successfulName = ns.prefix("successfulWorkflow");
    CreateWorkflow successfulRequest =
        createRequest(successfulName).withStatus(WorkflowStatus.SUCCESSFUL);
    Workflow successfulWorkflow = client.workflows().create(successfulRequest);

    String runningName = ns.prefix("runningWorkflow");
    CreateWorkflow runningRequest = createRequest(runningName).withStatus(WorkflowStatus.RUNNING);
    Workflow runningWorkflow = client.workflows().create(runningRequest);

    ListParams successParams = new ListParams();
    successParams.setLimit(100);
    successParams.addFilter("workflowStatus", WorkflowStatus.SUCCESSFUL.value());
    ListResponse<Workflow> successResponse = client.workflows().list(successParams);

    assertNotNull(successResponse);
    assertNotNull(successResponse.getData());
    assertTrue(
        successResponse.getData().stream()
            .anyMatch(w -> w.getId().equals(successfulWorkflow.getId())),
        "Successful workflow should be in filtered list");

    ListParams runningParams = new ListParams();
    runningParams.setLimit(100);
    runningParams.addFilter("workflowStatus", WorkflowStatus.RUNNING.value());
    ListResponse<Workflow> runningResponse = client.workflows().list(runningParams);

    assertNotNull(runningResponse);
    assertNotNull(runningResponse.getData());
    assertTrue(
        runningResponse.getData().stream().anyMatch(w -> w.getId().equals(runningWorkflow.getId())),
        "Running workflow should be in filtered list");
  }

  @Test
  void get_workflowWithFields_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    String workflowName = ns.prefix("withFields");

    CreateWorkflow createRequest = createRequest(workflowName);
    Workflow created = client.workflows().create(createRequest);

    Workflow withoutOwners = client.workflows().get(created.getId().toString(), "");
    assertTrue(withoutOwners.getOwners() == null || withoutOwners.getOwners().isEmpty());

    Workflow withOwners = client.workflows().get(created.getId().toString(), "owners");
    assertNotNull(withOwners.getOwners());
  }

  @Test
  void put_workflowUpdate_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    String workflowName = ns.prefix("updateWorkflow");

    CreateWorkflow createRequest = createRequest(workflowName);
    Workflow created = client.workflows().create(createRequest);

    created.setDescription("Updated description");
    Workflow updated = client.workflows().update(created.getId().toString(), created);

    assertNotNull(updated);
    assertEquals("Updated description", updated.getDescription());
  }

  @Test
  void delete_workflow_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    String workflowName = ns.prefix("deleteWorkflow");

    CreateWorkflow createRequest = createRequest(workflowName);
    Workflow created = client.workflows().create(createRequest);

    client.workflows().delete(created.getId().toString());

    assertThrows(
        Exception.class,
        () -> client.workflows().get(created.getId().toString()),
        "Deleted workflow should not be retrievable");
  }

  @Test
  void post_workflowWithDifferentTypes_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    String workflowName = ns.prefix("testConnectionWorkflow");
    CreateWorkflow createRequest =
        createRequest(workflowName).withWorkflowType(WorkflowType.TEST_CONNECTION);
    Workflow workflow = client.workflows().create(createRequest);

    assertNotNull(workflow);
    assertEquals(WorkflowType.TEST_CONNECTION, workflow.getWorkflowType());
  }

  @Test
  void get_workflowVersion_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    String workflowName = ns.prefix("versionWorkflow");

    CreateWorkflow createRequest = createRequest(workflowName);
    Workflow created = client.workflows().create(createRequest);
    assertEquals(0.1, created.getVersion(), 0.001);

    created.setDescription("Updated description v1");
    Workflow v2 = client.workflows().update(created.getId().toString(), created);
    assertTrue(v2.getVersion() >= 0.1);
  }

  @Test
  void post_workflowWithStatus_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    String workflowName = ns.prefix("statusWorkflow");

    CreateWorkflow createRequest = createRequest(workflowName).withStatus(WorkflowStatus.PENDING);
    Workflow workflow = client.workflows().create(createRequest);

    assertNotNull(workflow);
    assertEquals(WorkflowStatus.PENDING, workflow.getStatus());
  }

  @Test
  void get_listWorkflowsPagination_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    for (int i = 0; i < 5; i++) {
      String workflowName = ns.prefix("paginateWorkflow" + i);
      CreateWorkflow createRequest = createRequest(workflowName);
      client.workflows().create(createRequest);
    }

    ListParams params = new ListParams();
    params.setLimit(2);
    ListResponse<Workflow> page1 = client.workflows().list(params);

    assertNotNull(page1);
    assertNotNull(page1.getData());
    assertEquals(2, page1.getData().size());
    assertNotNull(page1.getPaging());

    if (page1.getPaging().getAfter() != null) {
      params.setAfter(page1.getPaging().getAfter());
      ListResponse<Workflow> page2 = client.workflows().list(params);
      assertNotNull(page2.getData());
      assertTrue(page2.getData().size() > 0);
    }
  }

  @Test
  void post_workflowNameUniqueness_409(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    String workflowName = ns.prefix("uniqueWorkflow");

    CreateWorkflow createRequest = createRequest(workflowName);
    Workflow workflow1 = client.workflows().create(createRequest);
    assertNotNull(workflow1);

    CreateWorkflow duplicateRequest = createRequest(workflowName);
    assertThrows(
        Exception.class,
        () -> client.workflows().create(duplicateRequest),
        "Creating duplicate workflow with same name should fail");
  }

  @Test
  void post_testConnectionWithAuthTypeMatchingNoOption_400(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    String token = "databricks-workflow-token";
    DatabricksPipelineConnection config =
        new DatabricksPipelineConnection()
            .withHostPort("databricks.example:443")
            .withAuthType(Map.of("token", token, "region", "eu"));
    CreateWorkflow createRequest =
        new CreateWorkflow()
            .withName(ns.prefix("databricksUnmatchedAuth"))
            .withWorkflowType(WorkflowType.TEST_CONNECTION)
            .withRequest(
                new TestServiceConnectionRequest()
                    .withServiceType(ServiceType.PIPELINE)
                    .withConnectionType("DatabricksPipeline")
                    .withConnection(new PipelineConnection().withConfig(config)));

    InvalidRequestException error =
        assertThrows(InvalidRequestException.class, () -> client.workflows().create(createRequest));

    assertEquals(400, error.getStatusCode());
    assertTrue(error.getMessage().contains("[authType]"), error.getMessage());
    assertTrue(error.getMessage().contains("[region]"), error.getMessage());
    assertFalse(error.getMessage().contains(token), error.getMessage());
  }

  @Test
  void post_testConnectionWithInvalidConnectionField_400_namesFieldWithoutValues(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    CreateWorkflow createRequest =
        athenaTestConnectionRequest(ns.prefix("athenaBadUri"), "s3://bucket/athena results/");

    InvalidRequestException error =
        assertThrows(InvalidRequestException.class, () -> client.workflows().create(createRequest));

    assertEquals(400, error.getStatusCode());
    assertTrue(
        error
            .getMessage()
            .contains(
                "Invalid Athena connection: 's3StagingDir' must be a valid URI "
                    + "(Illegal character in path at index 18)"),
        error.getMessage());
    assertFalse(error.getMessage().contains("athena results"), error.getMessage());
    assertFalse(error.getMessage().contains(ATHENA_SECRET), error.getMessage());
  }

  @Test
  void post_testConnectionWithValidAthenaConnection_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    Workflow workflow =
        client
            .workflows()
            .create(athenaTestConnectionRequest(ns.prefix("athenaOk"), "s3://bucket/results/"));

    assertEquals(WorkflowType.TEST_CONNECTION, workflow.getWorkflowType());
    assertNotNull(workflow.getRequest());
  }

  @Test
  void get_workflowFQN_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    String workflowName = ns.prefix("fqnWorkflow");

    CreateWorkflow createRequest = createRequest(workflowName);
    Workflow workflow = client.workflows().create(createRequest);

    assertNotNull(workflow.getFullyQualifiedName());
    assertTrue(workflow.getFullyQualifiedName().contains(workflow.getName()));
  }

  @Test
  void get_workflowHref_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    String workflowName = ns.prefix("hrefWorkflow");

    CreateWorkflow createRequest = createRequest(workflowName);
    Workflow workflow = client.workflows().create(createRequest);

    assertNotNull(workflow.getHref());
  }

  @Test
  void get_workflow_doesNotExposeJwtToken_security(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    String workflowName = ns.prefix("securityGetWorkflow");

    Workflow created = client.workflows().create(createRequest(workflowName));

    Workflow fetchedById = client.workflows().get(created.getId().toString());
    assertNull(
        fetchedById.getOpenMetadataServerConnection(),
        "SECURITY: GET by ID must NOT return openMetadataServerConnection to prevent JWT token exposure");

    Workflow fetchedByName = client.workflows().getByName(created.getFullyQualifiedName());
    assertNull(
        fetchedByName.getOpenMetadataServerConnection(),
        "SECURITY: GET by name must NOT return openMetadataServerConnection to prevent JWT token exposure");
  }

  @Test
  void list_workflows_doesNotExposeJwtToken_security(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    for (int i = 0; i < 2; i++) {
      client.workflows().create(createRequest(ns.prefix("securityListWorkflow" + i)));
    }

    ListParams params = new ListParams();
    params.setLimit(100);
    ListResponse<Workflow> response = client.workflows().list(params);
    assertNotNull(response);
    assertNotNull(response.getData());

    for (Workflow workflow : response.getData()) {
      assertNull(
          workflow.getOpenMetadataServerConnection(),
          String.format(
              "SECURITY: LIST must NOT return openMetadataServerConnection for workflow [%s]",
              workflow.getName()));
    }
  }

  @Test
  void put_workflow_doesNotExposeJwtToken_security(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    String workflowName = ns.prefix("securityPutWorkflow");

    Workflow created = client.workflows().create(createRequest(workflowName));
    created.setDescription("Updated description for security test");
    Workflow updated = client.workflows().update(created.getId().toString(), created);

    assertNull(
        updated.getOpenMetadataServerConnection(),
        "SECURITY: PUT response must NOT return openMetadataServerConnection to prevent JWT token exposure");
  }

  @Test
  void get_workflowVersion_doesNotExposeJwtToken_security(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    String workflowName = ns.prefix("securityVersionWorkflow");

    Workflow created = client.workflows().create(createRequest(workflowName));
    Double initialVersion = created.getVersion();

    Workflow version = client.workflows().getVersion(created.getId().toString(), initialVersion);
    assertNull(
        version.getOpenMetadataServerConnection(),
        "SECURITY: GET version must NOT return openMetadataServerConnection to prevent JWT token exposure");
  }
}
